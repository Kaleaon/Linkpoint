package app.linkpoint.core

import app.linkpoint.core.login.GridInfoClient
import app.linkpoint.core.login.SlurlParser
import app.linkpoint.core.model.ParcelAccessEntry
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.MeshSkinner
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.ChatTriggerMatch
import app.linkpoint.core.tools.GestureEngine
import app.linkpoint.core.tools.GestureStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SplashGestureSearchParcelTest {

    @Test
    fun slurlParserHandlesAllStandardSchemes() {
        val sl = SlurlParser.parse("secondlife://Ahern/128/64/25")
        assertNotNull(sl)
        assertEquals("Ahern", sl!!.region)
        assertEquals(128, sl.x)
        assertEquals(64, sl.y)
        assertEquals(25, sl.z)
        assertEquals("uri:Ahern&128&64&25", sl.toStartLocationUri())

        val appTp = SlurlParser.parse("secondlife:///app/teleport/Welcome%20Hub/100/200/35")
        assertNotNull(appTp)
        assertEquals("Welcome Hub", appTp!!.region)
        assertEquals(100, appTp.x)
        assertEquals(200, appTp.y)
        assertEquals(35, appTp.z)

        val maps = SlurlParser.parse("https://maps.secondlife.com/secondlife/Sandbox%20Cordova/42/88/30?title=Sandbox")
        assertNotNull(maps)
        assertEquals("Sandbox Cordova", maps!!.region)
        assertEquals(42, maps.x)
        assertEquals(88, maps.y)
        assertEquals(30, maps.z)

        val hop = SlurlParser.parse("hop://grid.osgrid.org:8002/Wright%20Plaza/128/128/24")
        assertNotNull(hop)
        assertEquals("Wright Plaza", hop!!.region)
        assertEquals(128, hop.x)
        assertEquals(128, hop.y)
        assertEquals(24, hop.z)

        assertNull(SlurlParser.parse("secondlife:///app/agent/1234/about"))
        assertNull(SlurlParser.parse("https://example.com/not-a-slurl"))
        assertNull(SlurlParser.parse(""))
    }

    @Test
    fun gridInfoParsersExtractOpenSimAndStatuspageData() {
        val openSimXml = """
            <gridinfo>
                <gridname>OSGrid</gridname>
                <welcome>http://www.osgrid.org/splash/</welcome>
                <economy>http://www.osgrid.org/economy/</economy>
                <help>http://www.osgrid.org/help/</help>
                <register>http://www.osgrid.org/register/</register>
            </gridinfo>
        """.trimIndent()
        val info = GridInfoClient.parseOpenSimGridInfo(openSimXml, "Fallback")
        assertEquals("OSGrid", info.gridName)
        assertEquals("online", info.statusIndicator)
        assertEquals("http://www.osgrid.org/splash/", info.welcomeUrl)
        assertEquals("http://www.osgrid.org/help/", info.helpUrl)

        val statusJson = """
            {
              "status": {
                "indicator": "minor",
                "description": "Minor Service Outage"
              },
              "incidents": [
                { "id": "1", "name": "Unscheduled Inventory Maintenance" },
                { "id": "2", "name": "Region Rolling Restarts" }
              ],
              "scheduled_maintenances": []
            }
        """.trimIndent()
        val slInfo = GridInfoClient.parseStatusPageSummary(statusJson, "Second Life")
        assertEquals("Second Life", slInfo.gridName)
        assertEquals("minor", slInfo.statusIndicator)
        assertEquals("Minor Service Outage", slInfo.statusDescription)
        assertEquals(2, slInfo.activeIncidents.size)
        assertEquals("Unscheduled Inventory Maintenance", slInfo.activeIncidents[0])
    }

    @Test
    fun gestureEngineParsesV2AssetAndMatchesTriggers() {
        val animId = UUID.randomUUID()
        val soundId = UUID.randomUUID()
        val raw = """
            2
            0
            0
            /wave
            waves warmly
            4
            0
            express_wave
            $animId
            0
            1
            snd_hello
            $soundId
            0
            3
            0.5
            0
            2
            Hello everyone!
            0
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val parsed = GestureEngine.parseAsset(raw)
        assertNotNull(parsed)
        assertEquals(2, parsed!!.version)
        assertEquals("/wave", parsed.trigger)
        assertEquals("waves warmly", parsed.replaceWith)
        assertEquals(4, parsed.steps.size)
        assertTrue(parsed.steps[0] is GestureStep.Animation)
        assertEquals(animId, (parsed.steps[0] as GestureStep.Animation).assetId)
        assertTrue(parsed.steps[1] is GestureStep.Sound)
        assertEquals(soundId, (parsed.steps[1] as GestureStep.Sound).assetId)
        assertTrue(parsed.steps[2] is GestureStep.Wait)
        val parsedWait = parsed.steps[2] as GestureStep.Wait
        assertEquals(0.5f, parsedWait.waitSeconds, 0.001f)
        assertFalse(parsedWait.waitForAnimations)
        assertTrue(parsedWait.waitForTime)
        assertTrue(parsed.steps[3] is GestureStep.Chat)
        assertEquals("Hello everyone!", (parsed.steps[3] as GestureStep.Chat).text)

        // Verify all LLMultiGesture wait flag combinations (0, 1, 2, 3).
        val waitFlagsRaw = """
            2
            0
            0
            /waitcheck

            5
            3
            0.0
            0
            3
            1.25
            0
            3
            0.75
            ${GestureEngine.WAIT_FLAG_TIME}
            3
            2.0
            ${GestureEngine.WAIT_FLAG_ALL_ANIM}
            3
            1.5
            ${GestureEngine.WAIT_FLAG_TIME or GestureEngine.WAIT_FLAG_ALL_ANIM}
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val parsedWaits = GestureEngine.parseAsset(waitFlagsRaw)
        assertNotNull(parsedWaits)
        assertEquals(5, parsedWaits!!.steps.size)

        val waitFlag0Zero = parsedWaits.steps[0] as GestureStep.Wait
        assertEquals(0f, waitFlag0Zero.waitSeconds, 0.001f)
        assertFalse(waitFlag0Zero.waitForTime)
        assertFalse(waitFlag0Zero.waitForAnimations)

        val waitFlag0Positive = parsedWaits.steps[1] as GestureStep.Wait
        assertEquals(1.25f, waitFlag0Positive.waitSeconds, 0.001f)
        assertTrue(waitFlag0Positive.waitForTime)
        assertFalse(waitFlag0Positive.waitForAnimations)

        val waitFlag1 = parsedWaits.steps[2] as GestureStep.Wait
        assertEquals(0.75f, waitFlag1.waitSeconds, 0.001f)
        assertTrue(waitFlag1.waitForTime)
        assertFalse(waitFlag1.waitForAnimations)

        val waitFlag2 = parsedWaits.steps[3] as GestureStep.Wait
        assertEquals(2.0f, waitFlag2.waitSeconds, 0.001f)
        assertFalse(waitFlag2.waitForTime)
        assertTrue(waitFlag2.waitForAnimations)

        val waitFlag3 = parsedWaits.steps[4] as GestureStep.Wait
        assertEquals(1.5f, waitFlag3.waitSeconds, 0.001f)
        assertTrue(waitFlag3.waitForTime)
        assertTrue(waitFlag3.waitForAnimations)

        val active = listOf(
            ActiveGesture(
                itemId = UUID.randomUUID(),
                assetId = UUID.randomUUID(),
                name = "Wave",
                trigger = parsed.trigger,
                replaceWith = parsed.replaceWith,
                steps = parsed.steps,
                loaded = true,
            ),
            ActiveGesture(
                itemId = UUID.randomUUID(),
                assetId = UUID.randomUUID(),
                name = "SilentEmote",
                trigger = "/bow",
                replaceWith = "",
                steps = emptyList(),
                loaded = true,
            ),
        )
        val exact = GestureEngine.matchChatTrigger("/WAVE", active)
        assertNotNull(exact)
        assertEquals("waves warmly", exact!!.second)

        val prefixed = GestureEngine.matchChatTrigger("/wave to the crowd", active)
        assertNotNull(prefixed)
        assertEquals("waves warmly to the crowd", prefixed!!.second)

        val blankExact = GestureEngine.matchChatTrigger("/bow", active)
        assertNotNull(blankExact)
        assertEquals("", blankExact!!.second)

        val blankPrefixed = GestureEngine.matchChatTrigger("/bow good evening everyone", active)
        assertNotNull(blankPrefixed)
        assertEquals("good evening everyone", blankPrefixed!!.second)

        assertNull(GestureEngine.matchChatTrigger("/waving", active))
        assertNull(GestureEngine.matchChatTrigger("just chatting", active))
    }

    @Test
    fun matchChatTriggerPreservesNonSlashBlankReplacementAndMatchesWordBoundaries() {
        val helloGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "StarterHello",
            trigger = "hello",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val lolGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "StarterLol",
            trigger = "lol",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val bowGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "SlashBow",
            trigger = "/bow",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val active = listOf(helloGesture, lolGesture, bowGesture)

        // Non-slash triggers with blank replaceWith preserve the full chat text.
        assertEquals(helloGesture to "hello", GestureEngine.matchChatTrigger("hello", active))
        assertEquals(helloGesture to "hello everyone", GestureEngine.matchChatTrigger("hello everyone", active))
        assertEquals(helloGesture to "Oh hello there!", GestureEngine.matchChatTrigger("Oh hello there!", active))
        assertEquals(helloGesture to "Oh, HELLO!", GestureEngine.matchChatTrigger("Oh, HELLO!", active))
        assertEquals(lolGesture to "That was lol!", GestureEngine.matchChatTrigger("That was lol!", active))
        assertEquals(helloGesture to "(hello)", GestureEngine.matchChatTrigger("(hello)", active))

        // False-positive substring followed by a real word-boundary match still matches.
        assertEquals(helloGesture to "helloworld hello", GestureEngine.matchChatTrigger("helloworld hello", active))

        // Slash trigger with blank replaceWith strips exact, prefix, and mid-sentence occurrences.
        assertEquals(bowGesture to "", GestureEngine.matchChatTrigger("/bow", active))
        assertEquals(bowGesture to "good evening", GestureEngine.matchChatTrigger("/bow good evening", active))
        assertEquals(bowGesture to "say now", GestureEngine.matchChatTrigger("say /bow now", active))

        // Word-boundary enforcement prevents matching inside larger words.
        assertNull(GestureEngine.matchChatTrigger("shell", active))
        assertNull(GestureEngine.matchChatTrigger("helloworld", active))
        assertNull(GestureEngine.matchChatTrigger("lollipops", active))
        assertNull(GestureEngine.matchChatTrigger("/bowing", active))
        assertNull(GestureEngine.matchChatTrigger("foo/bow", active))
        assertNull(GestureEngine.matchChatTrigger("//bow", active))

        // Non-blank replaceWith substitutes the matched mid-sentence trigger span and preserves surrounding text.
        val howdyGesture = helloGesture.copy(replaceWith = "howdy")
        assertEquals(
            howdyGesture to "Oh howdy there!",
            GestureEngine.matchChatTrigger("Oh hello there!", listOf(howdyGesture)),
        )
        assertEquals(
            howdyGesture to "(howdy)!",
            GestureEngine.matchChatTrigger("(HELLO)!", listOf(howdyGesture)),
        )
    }

    @Test
    fun matchChatTriggersMatchesMultipleTriggersDuplicateTriggersAndPreventsCascading() {
        val helloGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "StarterHello",
            trigger = "hello",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val bowGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "SlashBow",
            trigger = "/bow",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val waveGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "SlashWave",
            trigger = "/wave",
            replaceWith = "",
            steps = emptyList(),
            loaded = true,
        )
        val cheerGesture = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "SlashCheer",
            trigger = "/cheer",
            replaceWith = "cheers loudly",
            steps = emptyList(),
            loaded = true,
        )

        // Non-slash + slash trigger in one line: both match, slash trigger is stripped, non-slash text stays.
        assertEquals(
            ChatTriggerMatch(listOf(helloGesture, bowGesture), "hello"),
            GestureEngine.matchChatTriggers("hello /bow", listOf(helloGesture, bowGesture)),
        )

        // Two blank slash triggers in one line strip cleanly to blank or single-spaced surrounding text.
        assertEquals(
            ChatTriggerMatch(listOf(waveGesture, bowGesture), ""),
            GestureEngine.matchChatTriggers("/wave /bow", listOf(waveGesture, bowGesture)),
        )
        assertEquals(
            ChatTriggerMatch(listOf(waveGesture, bowGesture), "say now"),
            GestureEngine.matchChatTriggers("say /wave /bow now", listOf(waveGesture, bowGesture)),
        )

        // Mixed replacement and slash stripping in one line apply right-to-left without corrupting indices.
        val waveReplace = waveGesture.copy(replaceWith = "waves warmly")
        assertEquals(
            ChatTriggerMatch(listOf(waveReplace, bowGesture, cheerGesture), "waves warmly and cheers loudly!"),
            GestureEngine.matchChatTriggers("/wave /bow and /cheer!", listOf(waveReplace, bowGesture, cheerGesture)),
        )

        // Duplicate active triggers both match; first claimed edit wins for the shared span.
        val bowFirst = bowGesture.copy(itemId = UUID.randomUUID(), name = "BowFirst", replaceWith = "bows deeply")
        val bowSecond = bowGesture.copy(itemId = UUID.randomUUID(), name = "BowSecond", replaceWith = "curtsies")
        assertEquals(
            ChatTriggerMatch(listOf(bowFirst, bowSecond), "bows deeply everyone"),
            GestureEngine.matchChatTriggers("/bow everyone", listOf(bowFirst, bowSecond)),
        )

        // Duplicate blank slash triggers both match and strip once cleanly.
        val bowBlankSecond = bowGesture.copy(itemId = UUID.randomUUID(), name = "BowBlankSecond")
        assertEquals(
            ChatTriggerMatch(listOf(bowGesture, bowBlankSecond), "everyone"),
            GestureEngine.matchChatTriggers("/bow everyone", listOf(bowGesture, bowBlankSecond)),
        )

        // Replacement text that equals another gesture's trigger does not cascade-trigger the second gesture.
        val hiToBow = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "HiToBow",
            trigger = "/hi",
            replaceWith = "/bow",
            steps = emptyList(),
            loaded = true,
        )
        val hiToHello = ActiveGesture(
            itemId = UUID.randomUUID(),
            assetId = UUID.randomUUID(),
            name = "HiToHello",
            trigger = "/hi",
            replaceWith = "hello",
            steps = emptyList(),
            loaded = true,
        )
        assertEquals(
            ChatTriggerMatch(listOf(hiToBow), "/bow"),
            GestureEngine.matchChatTriggers("/hi", listOf(hiToBow, bowGesture)),
        )
        assertEquals(
            ChatTriggerMatch(listOf(hiToHello), "hello"),
            GestureEngine.matchChatTriggers("/hi", listOf(hiToHello, helloGesture)),
        )

        // matchChatTrigger wrapper preserves first gesture with cumulative revised text.
        assertEquals(
            helloGesture to "hello",
            GestureEngine.matchChatTrigger("hello /bow", listOf(helloGesture, bowGesture)),
        )
    }

    @Test
    fun meshSkinnerFlattenPaletteCopiesColumnMajorMatrices() {
        val m0 = FloatArray(16) { it.toFloat() }
        val m1 = FloatArray(16) { (100 + it).toFloat() }
        val flat = MeshSkinner.flattenPalette(arrayOf(m0, m1))
        assertEquals(32, flat.size)
        for (i in 0 until 16) {
            assertEquals(i.toFloat(), flat[i], 0.0001f)
            assertEquals((100 + i).toFloat(), flat[16 + i], 0.0001f)
        }
    }

    @Test
    fun directorySearchAndParcelAccessCodecsRoundTrip() {
        val agentId = UUID.randomUUID()
        val sessionId = UUID.randomUUID()
        val queryId = UUID.randomUUID()
        val parcelId = UUID.randomUUID()

        val placesBody = WireWriter()
            .uuid(agentId)
            .u8(1).uuid(queryId)
            .u8(1)
            .uuid(parcelId).str1("Sky Lounge").bool(true).bool(false).f32(125.5f)
            .toByteArray()
        val parsedPlaces = Messages.parse(Msg.DirPlacesReply, placesBody) as Incoming.DirPlacesReply
        assertEquals(queryId, parsedPlaces.queryId)
        assertEquals(1, parsedPlaces.results.size)
        assertEquals("Sky Lounge", parsedPlaces.results[0].name)
        assertTrue(parsedPlaces.results[0].forSale)
        assertEquals(125.5f, parsedPlaces.results[0].dwell, 0.01f)

        val targetAgent = UUID.randomUUID()
        val peopleBody = WireWriter()
            .uuid(agentId).uuid(queryId).u8(1)
            .uuid(targetAgent).str1("Nova").str1("Linden").str1("").bool(true).s32(0)
            .toByteArray()
        val parsedPeople = Messages.parse(Msg.DirPeopleReply, peopleBody) as Incoming.DirPeopleReply
        assertEquals(1, parsedPeople.results.size)
        assertEquals("Nova", parsedPeople.results[0].firstName)
        assertEquals("Linden", parsedPeople.results[0].lastName)
        assertTrue(parsedPeople.results[0].online)

        val accessBody = WireWriter()
            .uuid(agentId).s32(1).u32(1L).s32(42)
            .u8(1).uuid(targetAgent).s32(0).u32(1L)
            .toByteArray()
        val parsedAccess = Messages.parse(Msg.ParcelAccessListReply, accessBody) as Incoming.ParcelAccessListReply
        assertEquals(42, parsedAccess.localId)
        assertEquals(1L, parsedAccess.flags)
        assertEquals(1, parsedAccess.entries.size)
        assertEquals(targetAgent, parsedAccess.entries[0].agentId)

        // Verify outgoing encoders produce valid packets with matching IDs.
        assertEquals(Msg.ActivateGestures, Messages.activateGestures(agentId, sessionId, listOf(UUID.randomUUID() to UUID.randomUUID())).id)
        assertEquals(Msg.DeactivateGestures, Messages.deactivateGestures(agentId, sessionId, listOf(UUID.randomUUID())).id)
        assertEquals(Msg.ParcelPropertiesUpdate, Messages.parcelPropertiesUpdate(agentId, sessionId, 42, 0xFFFFL, ParcelFlags.ALLOW_FLY, 0, "Home", "Desc", "", "").id)
        assertEquals(Msg.ParcelAccessListUpdate, Messages.parcelAccessListUpdate(agentId, sessionId, 42, 1L, listOf(ParcelAccessEntry(targetAgent))).id)
        assertEquals(Msg.ModifyLand, Messages.modifyLand(agentId, sessionId, 42, 1, 1, 0.25f, 20f, 10f, 10f, 14f, 14f).id)
        assertEquals(Msg.CreateInventoryFolder, Messages.createInventoryFolder(agentId, sessionId, UUID.randomUUID(), UUID.randomUUID(), "Outfits").id)
        assertEquals(Msg.PurgeInventoryDescendents, Messages.purgeInventoryDescendents(agentId, sessionId, UUID.randomUUID()).id)
        assertEquals(Msg.TeleportLandmarkRequest, Messages.teleportLandmark(agentId, sessionId, UUID.randomUUID()).id)
        assertEquals(Msg.ParcelInfoRequest, Messages.parcelInfoRequest(agentId, sessionId, parcelId).id)
        assertEquals(Msg.EventInfoRequest, Messages.eventInfoRequest(agentId, sessionId, 4242L).id)
        val groupId = UUID.randomUUID()
        assertEquals(Msg.JoinGroupRequest, Messages.joinGroupRequest(agentId, sessionId, groupId).id)

        val parcelInfoBody = WireWriter()
            .uuid(agentId)
            .uuid(parcelId)
            .uuid(targetAgent)
            .str1("Builders Plaza")
            .str1("Community sandbox")
            .s32(2048)
            .s32(2048)
            .u8(0x01)
            .f32(256_128f)
            .f32(256_064f)
            .f32(24f)
            .str1("BuildersRegion")
            .uuid(UUID.randomUUID())
            .f32(42.5f)
            .s32(0)
            .s32(0)
            .toByteArray()
        val parsedParcelInfo = Messages.parse(Msg.ParcelInfoReply, parcelInfoBody) as Incoming.ParcelInfoReply
        assertEquals(parcelId, parsedParcelInfo.info.parcelId)
        assertEquals("BuildersRegion", parsedParcelInfo.info.simName)
        assertEquals(128f, parsedParcelInfo.info.localX, 0.01f)
        assertEquals(64f, parsedParcelInfo.info.localY, 0.01f)
        assertEquals("Moderate", parsedParcelInfo.info.maturityLabel)

        val eventInfoBody = WireWriter()
            .uuid(agentId)
            .u32(4242L)
            .str1("Host Resident")
            .str1("Mesh Workshop")
            .str1("Education")
            .str2("Hands-on mesh upload workshop")
            .str1("2026-12-11 18:00")
            .u32(1797012000L)
            .u32(90L)
            .u32(0L)
            .u32(0L)
            .str1("BuildersRegion")
            .vec3d(256_140.0, 256_090.0, 26.0)
            .u32(0L)
            .toByteArray()
        val parsedEventInfo = Messages.parse(Msg.EventInfoReply, eventInfoBody) as Incoming.EventInfoReply
        assertEquals(4242L, parsedEventInfo.info.eventId)
        assertEquals("Mesh Workshop", parsedEventInfo.info.name)
        assertEquals(140f, parsedEventInfo.info.localX, 0.01f)
        assertEquals(90f, parsedEventInfo.info.localY, 0.01f)

        val joinGroupBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .bool(true)
            .toByteArray()
        val parsedJoin = Messages.parse(Msg.JoinGroupReply, joinGroupBody) as Incoming.JoinGroupReply
        assertEquals(groupId, parsedJoin.groupId)
        assertTrue(parsedJoin.success)
    }
}
