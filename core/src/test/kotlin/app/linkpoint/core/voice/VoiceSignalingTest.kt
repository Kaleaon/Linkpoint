package app.linkpoint.core.voice

import app.linkpoint.core.FakeHttp
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.util.UUID

/** The voice caps' wire shapes, the SimulatorFeatures gate, SDP munging and SLData framing. */
class VoiceSignalingTest {

    private fun ok(map: Map<String, Any?>) = HttpResponse(200, Llsd.toXml(map).toByteArray())

    private fun lastBody(http: FakeHttp): Map<String, Any?> = Llsd.parseXml(http.requests.last().second).asLlsdMap()!!

    @Test fun parcelVoiceInfoParsesCredentials() = runBlocking {
        val http = FakeHttp { _, _ ->
            ok(
                mapOf(
                    "parcel_local_id" to 42,
                    "region_name" to "Test Region",
                    "voice_credentials" to mapOf(
                        "channel_uri" to "sip:channel",
                        "channel_credentials" to "secret",
                        "voice_server_type" to "webrtc",
                    ),
                ),
            )
        }
        val info = VoiceSignaling(http).parcelVoiceInfo("https://sim/parcel")!!
        assertEquals(42, info.parcelLocalId)
        assertEquals("Test Region", info.regionName)
        assertEquals("sip:channel", info.channelUri)
        assertEquals("secret", info.channelCredentials)
        assertEquals("webrtc", info.voiceServerType)
        // The request is an empty LLSD map.
        assertEquals(emptyMap<String, Any?>(), lastBody(http))
    }

    @Test fun parcelVoiceInfoIsNullOnHttpError() = runBlocking {
        val http = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        assertNull(VoiceSignaling(http).parcelVoiceInfo("https://sim/parcel"))
    }

    @Test fun provisionParsesAnswerAndIceServers() = runBlocking {
        val http = FakeHttp { _, _ ->
            ok(
                mapOf(
                    "viewer_session" to "vs-1",
                    "jsep" to mapOf("type" to "answer", "sdp" to "ANSWER-SDP"),
                    "ice_servers" to listOf(
                        mapOf("urls" to listOf("stun:a.example:3478", "turn:b.example:3478"), "username" to "u", "credential" to "p"),
                        mapOf("urls" to "stun:c.example:3478"),
                        mapOf("username" to "no-urls-here"),
                    ),
                ),
            )
        }
        val answer = VoiceSignaling(http).provision("https://sim/provision", mapOf("channel_type" to "local"), "OFFER-SDP")!!
        assertEquals("vs-1", answer.viewerSession)
        assertEquals("ANSWER-SDP", answer.answerSdp)
        assertEquals(2, answer.iceServers.size)
        assertEquals(listOf("stun:a.example:3478", "turn:b.example:3478"), answer.iceServers[0].urls)
        assertEquals("u", answer.iceServers[0].username)
        assertEquals("p", answer.iceServers[0].credential)
        assertEquals(listOf("stun:c.example:3478"), answer.iceServers[1].urls)

        val sent = lastBody(http)
        assertEquals("webrtc", sent["voice_server_type"])
        assertEquals("local", sent["channel_type"])
        val jsep = sent["jsep"].asLlsdMap()!!
        assertEquals("offer", jsep["type"])
        assertEquals("OFFER-SDP", jsep["sdp"])
    }

    @Test fun provisionIsNullWithoutJsep() = runBlocking {
        val http = FakeHttp { _, _ -> ok(mapOf("viewer_session" to "vs-1")) }
        assertNull(VoiceSignaling(http).provision("https://sim/provision", emptyMap(), "OFFER"))
    }

    @Test fun provisionResultClassifiesTransientAndPermanentOutcomes() = runBlocking {
        for (transientCode in listOf(408, 429, 500, 502, 503, 504)) {
            val http = FakeHttp { _, _ -> HttpResponse(transientCode, ByteArray(0)) }
            val result = VoiceSignaling(http).provisionResult("https://sim/provision", emptyMap(), "OFFER")
            assertTrue("HTTP $transientCode should be Failure", result is VoiceSignaling.ProvisionResult.Failure)
            val failure = result as VoiceSignaling.ProvisionResult.Failure
            assertEquals(transientCode, failure.httpCode)
            assertTrue("HTTP $transientCode should be retryable", failure.retryable)
        }

        for (permanentCode in listOf(400, 401, 403, 404)) {
            val http = FakeHttp { _, _ -> HttpResponse(permanentCode, ByteArray(0)) }
            val result = VoiceSignaling(http).provisionResult("https://sim/provision", emptyMap(), "OFFER")
            assertTrue("HTTP $permanentCode should be Failure", result is VoiceSignaling.ProvisionResult.Failure)
            val failure = result as VoiceSignaling.ProvisionResult.Failure
            assertEquals(permanentCode, failure.httpCode)
            assertFalse("HTTP $permanentCode should be permanent", failure.retryable)
        }

        val missingJsep = FakeHttp { _, _ -> ok(mapOf("viewer_session" to "vs-1")) }
        val malformedResult = VoiceSignaling(missingJsep).provisionResult("https://sim/provision", emptyMap(), "OFFER")
        assertTrue(malformedResult is VoiceSignaling.ProvisionResult.Failure)
        assertFalse((malformedResult as VoiceSignaling.ProvisionResult.Failure).retryable)

        val transportHttp = FakeHttp { _, _ -> throw IOException("connection reset") }
        try {
            val _ = VoiceSignaling(transportHttp).provisionResult("https://sim/provision", emptyMap(), "OFFER")
            fail("Expected IOException to propagate")
        } catch (e: IOException) {
            assertEquals("connection reset", e.message)
        }
    }

    @Test fun trickleSendsCandidatesXorCompletedNeverBoth() = runBlocking {
        val http = FakeHttp { _, _ -> ok(emptyMap()) }
        val signaling = VoiceSignaling(http)

        assertTrue(signaling.trickle("https://sim/sig", "vs-1", listOf(VoiceCandidate("candidate:1", "0", 0)), completed = false))
        var sent = lastBody(http)
        assertEquals("vs-1", sent["viewer_session"])
        assertEquals("webrtc", sent["voice_server_type"])
        assertTrue(sent.containsKey("candidates"))
        assertFalse(sent.containsKey("candidate"))
        val candidates = sent["candidates"].asLlsdList()!!
        val first = candidates[0].asLlsdMap()!!
        assertEquals("candidate:1", first["candidate"])
        assertEquals("0", first["sdpMid"])
        assertEquals(0, first["sdpMLineIndex"])

        assertTrue(signaling.trickle("https://sim/sig", "vs-1", candidates = null, completed = true))
        sent = lastBody(http)
        assertFalse(sent.containsKey("candidates"))
        assertEquals(true, sent["candidate"].asLlsdMap()!!["completed"])

        // Neither form: nothing legal to send, and nothing is sent.
        val before = http.requests.size
        assertFalse(signaling.trickle("https://sim/sig", "vs-1", candidates = null, completed = false))
        assertEquals(before, http.requests.size)
    }

    @Test fun logoutTreats404AsBenign() = runBlocking {
        val gone = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        assertTrue(VoiceSignaling(gone).logout("https://sim/provision", "vs-1"))
        val sent = lastBody(gone)
        assertEquals(true, sent["logout"])
        assertEquals("vs-1", sent["viewer_session"])
        assertEquals("webrtc", sent["voice_server_type"])

        val broken = FakeHttp { _, _ -> HttpResponse(500, ByteArray(0)) }
        assertFalse(VoiceSignaling(broken).logout("https://sim/provision", "vs-1"))
    }

    @Test fun simulatorFeaturesParsesNestedAndFlat() = runBlocking {
        val nested = FakeHttp { _, _ -> ok(mapOf("SimulatorFeatures" to mapOf("VoiceServerType" to "webrtc"))) }
        assertEquals("webrtc", VoiceSignaling(nested).simulatorFeatures("https://sim/seed")!!["VoiceServerType"])

        val flat = FakeHttp { _, _ -> ok(mapOf("VoiceServerType" to "vivox")) }
        assertEquals("vivox", VoiceSignaling(flat).simulatorFeatures("https://sim/seed")!!["VoiceServerType"])

        val silent = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }
        assertNull(VoiceSignaling(silent).simulatorFeatures("https://sim/seed"))
    }

    @Test fun theGateDefaultsToWebRtcLikeTheViewer() {
        // Official viewer 26.5.1 (Vivox fully removed): the one voice
        // module is WebRTC, an empty/absent VoiceServerType defaults to
        // it (getVoiceModule / handleSimulatorFeaturesReceived), and a
        // legacy value has no second stack left to select.
        assertEquals(VoiceAvailability.WebRtc, VoiceAvailability.fromFeatures(mapOf("VoiceServerType" to "webrtc")))
        assertEquals(VoiceAvailability.WebRtc, VoiceAvailability.fromFeatures(mapOf("VoiceServerType" to "vivox")))
        assertEquals(VoiceAvailability.WebRtc, VoiceAvailability.fromFeatures(mapOf("VoiceServerType" to "")))
        assertEquals(VoiceAvailability.WebRtc, VoiceAvailability.fromFeatures(emptyMap()))
        assertEquals(VoiceAvailability.Unknown, VoiceAvailability.fromFeatures(null))
    }

    @Test fun defaultStunServersFollowTheGrid() {
        val agni = IceServerConfig.defaultStunServers("agni")
        assertEquals(3, agni.size)
        assertEquals("stun:stun1.agni.secondlife.io:3478", agni[0].urls[0])
        assertEquals("stun:stun3.agni.secondlife.io:3478", agni[2].urls[0])
        assertEquals(2, IceServerConfig.defaultStunServers("aditi").size)
        assertTrue(IceServerConfig.defaultStunServers(null).isEmpty())
        assertTrue(IceServerConfig.defaultStunServers("  ").isEmpty())
    }

    @Test fun sdpMungeForcesOpusStereo48k() {
        val offer = listOf(
            "v=0",
            "o=- 1 1 IN IP4 127.0.0.1",
            "s=-",
            "t=0 0",
            "m=audio 9 UDP/TLS/RTP/SAVPF 111 126",
            "a=rtpmap:111 opus/48000/1",
            "a=fmtp:111 minptime=10;useinbandfec=1",
            "a=rtpmap:126 telephone-event/8000",
            "m=application 9 DTLS/SCTP 5000",
            "a=sctp-port:5000",
        ).joinToString("\r\n")
        val munged = SdpMunger.mungeSecondLifeOpusSdp(offer)
        assertTrue(munged.contains("a=rtpmap:111 opus/48000/2"))
        assertTrue(munged.contains("a=fmtp:111 ${SdpMunger.SL_OPUS_FMTP}"))
        assertFalse(munged.contains("opus/48000/1"))
        // The data channel's m-line survives untouched.
        assertTrue(munged.contains("m=application 9 DTLS/SCTP 5000"))
    }

    @Test fun sdpMungeAddsFmtpWhenTheOfferOmitsIt() {
        val offer = "v=0\r\nm=audio 9 UDP/TLS/RTP/SAVPF 111\r\na=rtpmap:111 opus/48000\r\n"
        val munged = SdpMunger.mungeSecondLifeOpusSdp(offer)
        assertTrue(munged.contains("a=rtpmap:111 opus/48000/2"))
        assertTrue(munged.contains("a=fmtp:111 ${SdpMunger.SL_OPUS_FMTP}"))
    }

    @Test fun slDataFramesHaveTheWireShapes() {
        assertEquals("{\"j\":{\"p\":true}}", SlData.joinFrame(true))
        assertEquals("{\"j\":{\"p\":false}}", SlData.joinFrame(false))
        assertEquals("{\"l\":true}", SlData.leaveFrame())

        val id = UUID(1, 2)
        assertEquals("{\"m\":{\"$id\":true}}", SlData.muteFrame(id, true))
        // The viewer's gain quirk: x200 on join, x220 from the slider.
        assertEquals("{\"ug\":{\"$id\":100}}", SlData.gainFrame(id, 0.5f, initialJoin = true))
        assertEquals("{\"ug\":{\"$id\":110}}", SlData.gainFrame(id, 0.5f, initialJoin = false))

        val pos = SlData.GlobalPos.fromLocal(256000.0, 256256.0, floatArrayOf(10.5f, 20.25f, 30f))
        assertEquals(SlData.GlobalPos(25601050, 25627625, 3000), pos)
        val frame = SlData.spatialFrame(pos, SlData.Heading(0, 0, 0, 100), pos, SlData.Heading(0, 0, 0, 100))
        assertEquals(
            "{\"sp\":{\"x\":25601050,\"y\":25627625,\"z\":3000},\"sh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100}," +
                "\"lp\":{\"x\":25601050,\"y\":25627625,\"z\":3000},\"lh\":{\"x\":0,\"y\":0,\"z\":0,\"w\":100}}",
            frame,
        )
    }

    @Test fun slDataInboundParsesPeersLevelsAndModeration() {
        val peer = UUID(3, 4)
        val events = SlData.parseInbound("{\"$peer\":{\"j\":{\"p\":true}}}")
        assertEquals(listOf(SlData.Inbound.PeerJoined(peer, true)), events)

        val level = SlData.parseInbound("{\"$peer\":{\"p\":40.0,\"V\":true}}")
        val pl = level.single() as SlData.Inbound.PeerLevel
        assertEquals(peer, pl.agentId)
        assertEquals(0.38f, pl.level, 0.001f) // 0.18 + 40 * 0.005, the viewer's curve
        assertTrue(pl.speaking)

        assertEquals(listOf(SlData.Inbound.PeerLeft(peer)), SlData.parseInbound("{\"$peer\":{\"l\":true}}"))

        val mod = SlData.parseInbound("{\"m\":{\"$peer\":true},\"ug\":{\"$peer\":150}}")
        assertTrue(mod.contains(SlData.Inbound.ModeratorMute(peer, true)))
        assertTrue(mod.contains(SlData.Inbound.ModeratorGain(peer, 150)))

        // Silence and garbage never throw and never produce events.
        assertTrue(
            SlData.parseInbound("{\"$peer\":{\"p\":0.0,\"V\":false}}").let {
                it.single() is SlData.Inbound.PeerLevel && !(it.single() as SlData.Inbound.PeerLevel).speaking
            },
        )
        assertTrue(SlData.parseInbound("not json").isEmpty())
        assertTrue(SlData.parseInbound("{\"unknown\":{}}").isEmpty())
    }

    // ---- U-62 moderation POST shapes (llnearbyvoicemoderation.cpp @ cf586871) ----

    @Test fun moderateIndividualPostsOperandAndAgentId() = runBlocking {
        val http = FakeHttp { _, _ -> ok(emptyMap()) }
        val target = UUID(9, 10)
        val reply = VoiceSignaling(http).moderate("https://sim/moderate", VoiceModeration.Operand.MUTE, target)
        assertTrue(reply.successful)
        val sent = lastBody(http)
        assertEquals("mute", sent["operand"])
        assertEquals(target, sent["agent_id"])
    }

    @Test fun moderateAllOmitsAgentId() = runBlocking {
        val http = FakeHttp { _, _ -> ok(emptyMap()) }
        val reply = VoiceSignaling(http).moderate("https://sim/moderate", VoiceModeration.Operand.MUTE_ALL, null)
        assertTrue(reply.successful)
        val sent = lastBody(http)
        assertEquals("mute_all", sent["operand"])
        assertFalse(sent.containsKey("agent_id"))
    }

    @Test fun moderateUnmuteAllPostsUnmuteAll() = runBlocking {
        val http = FakeHttp { _, _ -> ok(emptyMap()) }
        assertTrue(VoiceSignaling(http).moderate("https://sim/moderate", VoiceModeration.Operand.UNMUTE_ALL, null).successful)
        assertEquals("unmute_all", lastBody(http)["operand"])
    }

    @Test fun moderateReportsHttpFailure() = runBlocking {
        val http = FakeHttp { _, _ -> HttpResponse(500, ByteArray(0)) }
        val reply = VoiceSignaling(http).moderate("https://sim/moderate", VoiceModeration.Operand.MUTE, UUID(1, 2))
        assertFalse(reply.successful)
        assertEquals(500, reply.httpCode)
    }

    @Test fun reofferPostsJsepOfferAndParsesRemoteAnswer() = runBlocking {
        val http = FakeHttp { _, _ ->
            ok(mapOf("jsep" to mapOf("type" to "answer", "sdp" to "REOFFER-ANSWER-SDP")))
        }
        val answer = VoiceSignaling(http).reoffer("https://sim/sig", "vs-42", "RESTART-OFFER-SDP")
        assertEquals("REOFFER-ANSWER-SDP", answer)

        val sent = lastBody(http)
        assertEquals("vs-42", sent["viewer_session"])
        assertEquals("webrtc", sent["voice_server_type"])
        val jsep = sent["jsep"].asLlsdMap()!!
        assertEquals("offer", jsep["type"])
        assertEquals("RESTART-OFFER-SDP", jsep["sdp"])
    }

    @Test fun reofferReturnsNullOnRejectionOrMissingSdp() = runBlocking {
        val httpError = FakeHttp { _, _ -> HttpResponse(500, ByteArray(0)) }
        assertNull(VoiceSignaling(httpError).reoffer("https://sim/sig", "vs-42", "OFFER"))

        val missingJsep = FakeHttp { _, _ -> ok(emptyMap()) }
        assertNull(VoiceSignaling(missingJsep).reoffer("https://sim/sig", "vs-42", "OFFER"))

        val blankSdp = FakeHttp { _, _ -> ok(mapOf("jsep" to mapOf("type" to "answer", "sdp" to "   "))) }
        assertNull(VoiceSignaling(blankSdp).reoffer("https://sim/sig", "vs-42", "OFFER"))
    }
}
