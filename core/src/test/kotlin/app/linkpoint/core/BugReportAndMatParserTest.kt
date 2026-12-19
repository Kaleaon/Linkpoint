package app.linkpoint.core

import app.linkpoint.core.diagnostics.BugBreadcrumb
import app.linkpoint.core.diagnostics.BugReport
import app.linkpoint.core.diagnostics.BugReportFormatter
import app.linkpoint.core.diagnostics.BugReportSanitizer
import app.linkpoint.core.diagnostics.BugReportSeverity
import app.linkpoint.core.diagnostics.GitHubBugReportBuilder
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import app.linkpoint.core.scene.MatFileParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

class BugReportAndMatParserTest {

    @Test
    fun sanitizerRedactsSecretsTokensEmailsAndPublicIps() {
        val raw = "Login failed for alice@example.com at https://user:supersecret@grid.example.com " +
            "with password=myPass123 token=abcdef123456 Bearer eyJhbGciOiJIUzI1NiJ9.payload " +
            "from 203.0.113.42 (local 127.0.0.1)"
        val clean = BugReportSanitizer.sanitize(raw)

        assertFalse(clean.contains("alice@example.com"))
        assertFalse(clean.contains("supersecret"))
        assertFalse(clean.contains("myPass123"))
        assertFalse(clean.contains("abcdef123456"))
        assertFalse(clean.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertFalse(clean.contains("203.0.113.42"))
        assertTrue(clean.contains("[REDACTED]"))
        assertTrue(clean.contains("[REDACTED_EMAIL]"))
        assertTrue(clean.contains("[REDACTED_IP]"))
        assertTrue("Loopback IP should remain readable for local diagnostics", clean.contains("127.0.0.1"))
    }

    @Test
    fun sanitizerRedactsCapabilityUrlsSessionIdsJsonSecretsAndXmlRpcCredentials() {
        val capUrl1 = "https://simhost-01.agni.lindenlab.com:12043/cap/9a8b7c6d-1111-2222-3333-444455556666/EventQueueGet"
        val capUrl2 = "http://grid.opensim.example.org:9000/CAPS/secret-seed-token-998877/"
        val raw = """
            POST $capUrl1 failed; fallback seed=$capUrl2
            query=https://login.agni.lindenlab.com/cgi-bin/login.cgi?session_id=sec_sess_999&auth_token=tok_xyz_777
            json={"password": "JsonSecretPassword!", "secure_session_id": "deadbeef-cafe-1234", "agent_access_token": "agt_secret_42"}
            xml=<member><name>passwd</name><value><string>${'$'}1${'$'}md5secretvalue</string></value></member>
            llsd=<key>session_id</key><string>llsd-secret-session-uuid</string>
        """.trimIndent()

        val clean = BugReportSanitizer.sanitize(raw)

        assertFalse("Capability UUID path must be redacted: $clean", clean.contains("9a8b7c6d-1111-2222-3333-444455556666"))
        assertFalse("OpenSim CAPS path must be redacted: $clean", clean.contains("secret-seed-token-998877"))
        assertFalse("Query session_id must be redacted: $clean", clean.contains("sec_sess_999"))
        assertFalse("Query auth_token must be redacted: $clean", clean.contains("tok_xyz_777"))
        assertFalse("JSON password must be redacted: $clean", clean.contains("JsonSecretPassword!"))
        assertFalse("JSON secure_session_id must be redacted: $clean", clean.contains("deadbeef-cafe-1234"))
        assertFalse("JSON agent_access_token must be redacted: $clean", clean.contains("agt_secret_42"))
        assertFalse("XML-RPC passwd value must be redacted: $clean", clean.contains("md5secretvalue"))
        assertFalse("LLSD session_id value must be redacted: $clean", clean.contains("llsd-secret-session-uuid"))
        assertTrue(clean.contains("[REDACTED_CAP_URL]"))
    }

    @Test
    fun sanitizerRedactsVoiceCredentialsBareXmlValuesCdataMd5HashesAisv3AndEncodedCapUrls() {
        val aisAgentUrl = "https://ais.agni.lindenlab.com:12043/agent/11112222-3333-4444-5555-666677778888/inventory"
        val aisCategoryUrl = "https://ais.agni.lindenlab.com:12043/category/aaaabbbb-cccc-dddd-eeee-ffff00001111/items"
        val encodedCapUrl1 = "https://simhost-02.agni.lindenlab.com:12043/%63ap/encoded-cap-secret-111"
        val encodedCapUrl2 = "https://simhost-02.agni.lindenlab.com:12043%2Fcap%2Fencoded-slash-secret-222"
        val encodedCapUrl3 = "https%3A%2F%2Fsimhost-02.agni.lindenlab.com%2Fcaps%2Ffull-encoded-secret-333"
        val md5Digest = "${'$'}1${'$'}0123456789abcdef0123456789abcdef"

        val raw = """
            voice={"viewer_session": "vs-marker-secret-01", "channel_credentials": "cc-marker-secret-02", "credential": "turn-cred-secret-03"}
            kv viewer_session=vs-kv-secret-04 channel_credentials=cc-kv-secret-05 credential=turn-kv-secret-06
            bareXml=<member><name>passwd</name><value>bare-xml-secret-07</value></member>
            bareCdata=<member><name>passwd</name><value><![CDATA[cdata-bare-secret-08]]></value></member>
            llsdCdata=<key>channel_credentials</key><string><![CDATA[cdata-llsd-secret-09]]></string>
            standaloneHash=digest $md5Digest failed
            aisAgent=$aisAgentUrl
            aisCategory=$aisCategoryUrl
            enc1=$encodedCapUrl1 enc2=$encodedCapUrl2 enc3=$encodedCapUrl3
            safe fingerprint=abcd1234ef56 region_name=Ahern connectionState=CONNECTED status=503 host=127.0.0.1
        """.trimIndent()

        val clean = BugReportSanitizer.sanitize(raw)

        // All sensitive markers must be completely removed
        assertFalse("viewer_session JSON must be redacted: $clean", clean.contains("vs-marker-secret-01"))
        assertFalse("channel_credentials JSON must be redacted: $clean", clean.contains("cc-marker-secret-02"))
        assertFalse("credential JSON must be redacted: $clean", clean.contains("turn-cred-secret-03"))
        assertFalse("viewer_session kv must be redacted: $clean", clean.contains("vs-kv-secret-04"))
        assertFalse("channel_credentials kv must be redacted: $clean", clean.contains("cc-kv-secret-05"))
        assertFalse("credential kv must be redacted: $clean", clean.contains("turn-kv-secret-06"))
        assertFalse("bare XML-RPC <value> must be redacted: $clean", clean.contains("bare-xml-secret-07"))
        assertFalse("bare XML-RPC CDATA must be redacted: $clean", clean.contains("cdata-bare-secret-08"))
        assertFalse("LLSD CDATA must be redacted: $clean", clean.contains("cdata-llsd-secret-09"))
        assertFalse("standalone MD5 digest must be redacted: $clean", clean.contains("0123456789abcdef0123456789abcdef"))
        assertFalse("AISv3 /agent/<uuid> must be redacted: $clean", clean.contains("11112222-3333-4444-5555-666677778888"))
        assertFalse("AISv3 /category/<uuid> must be redacted: $clean", clean.contains("aaaabbbb-cccc-dddd-eeee-ffff00001111"))
        assertFalse("percent-encoded /%63ap/ must be redacted: $clean", clean.contains("encoded-cap-secret-111"))
        assertFalse("percent-encoded %2Fcap%2F must be redacted: $clean", clean.contains("encoded-slash-secret-222"))
        assertFalse("fully percent-encoded cap URL must be redacted: $clean", clean.contains("full-encoded-secret-333"))

        assertTrue("bare XML-RPC <value> must become [REDACTED]: $clean", clean.contains("<name>passwd</name><value>[REDACTED]</value>"))
        assertTrue("standalone MD5 digest must become [REDACTED]: $clean", clean.contains("digest [REDACTED] failed"))
        assertTrue("capability URLs must become [REDACTED_CAP_URL]: $clean", clean.contains("[REDACTED_CAP_URL]"))

        // Non-sensitive diagnostic fields must be preserved
        assertTrue("fingerprint must be preserved", clean.contains("fingerprint=abcd1234ef56"))
        assertTrue("region_name must be preserved", clean.contains("region_name=Ahern"))
        assertTrue("connectionState must be preserved", clean.contains("connectionState=CONNECTED"))
        assertTrue("HTTP status code must be preserved", clean.contains("status=503"))
        assertTrue("loopback IP must be preserved", clean.contains("127.0.0.1"))

        // Verify BugReportFormatter.toEndpointV1Json inherits all new redactions automatically
        val report = BugReport(
            fingerprint = "abcd1234ef56",
            severity = BugReportSeverity.NETWORK_ERROR,
            title = "Voice signaling error",
            message = raw,
            regionName = "Ahern",
            connectionState = "CONNECTED",
        )
        val endpointJson = BugReportFormatter.toEndpointV1Json(report)
        assertFalse(endpointJson.contains("vs-marker-secret-01"))
        assertFalse(endpointJson.contains("cc-marker-secret-02"))
        assertFalse(endpointJson.contains("turn-cred-secret-03"))
        assertFalse(endpointJson.contains("bare-xml-secret-07"))
        assertFalse(endpointJson.contains("0123456789abcdef0123456789abcdef"))
        assertFalse(endpointJson.contains("11112222-3333-4444-5555-666677778888"))
        assertTrue(endpointJson.contains("abcd1234ef56"))
        assertTrue(endpointJson.contains("Ahern"))
    }

    @Test
    fun githubBugReportBuilderGeneratesValidUrlEncodedIssueAndTruncatesHugeStackTracesSafely() {
        val shortReport = BugReport(
            fingerprint = "abcd1234ef56",
            severity = BugReportSeverity.FATAL_CRASH,
            title = "Fatal crash on main: NullPointerException & <special> #chars?",
            exceptionClass = "java.lang.NullPointerException",
            message = "Attempt to read field on https://sim.agni.lindenlab.com:12043/cap/secret-cap-token with session_id=mySecretSession",
            stackTrace = """
                java.lang.NullPointerException: password=superSecretPassword
                    at app.linkpoint.viewer.ui.LoginScreenKt.LoginScreen(LoginScreen.kt:120)
                    at app.linkpoint.viewer.MainActivity.onCreate(MainActivity.kt:42)
            """.trimIndent(),
            threadName = "main",
            appVersion = "2.0.0 (1)",
            filamentVersion = "1.70.0",
            androidVersion = "15 (API 35)",
            deviceModel = "Google Pixel 9",
            abi = "arm64-v8a",
            regionName = "Ahern",
            connectionState = "DISCONNECTED",
            layoutPack = "polished",
            palette = "aurora",
            breadcrumbs = listOf(BugBreadcrumb(1_700_000_000_000L, "auth", "Tried cap https://sim.example.com/cap/hidden-cap-999")),
        )

        val payload = GitHubBugReportBuilder.build(
            report = shortReport,
            additionalNotes = "Tapped Log in with password=userNoteSecret & special=100%!",
        )

        assertTrue(
            "Issue URL must target Kaleaon/Linkpoint-Android/issues/new",
            payload.issueUrl.startsWith("https://github.com/Kaleaon/Linkpoint-Android/issues/new?title="),
        )
        assertFalse("Short stack trace should not be truncated", payload.isTruncated)
        // Must parse cleanly as a valid RFC 2396 / 3986 URI (no unescaped spaces, #, <, >, quotes, newlines)
        val parsedUri = URI(payload.issueUrl)
        assertEquals("github.com", parsedUri.host)
        assertEquals("/Kaleaon/Linkpoint-Android/issues/new", parsedUri.path)

        val rawQuery = parsedUri.rawQuery
        assertFalse("Spaces must be %20 encoded", rawQuery.contains(" "))
        val params = rawQuery.split("&").associate { part ->
            val idx = part.indexOf('=')
            val k = part.substring(0, idx)
            val v = URLDecoder.decode(part.substring(idx + 1).replace("+", "%2B"), StandardCharsets.UTF_8.name())
            k to v
        }
        val decodedTitle = params.getValue("title")
        val decodedBody = params.getValue("body")

        assertTrue(decodedTitle.startsWith("[Fatal Crash]"))
        assertTrue(decodedTitle.contains("& <special> #chars?"))
        assertTrue(decodedBody.contains("2.0.0 (1)"))
        assertTrue(decodedBody.contains("Google Pixel 9"))
        assertTrue(decodedBody.contains("15 (API 35)"))
        assertTrue(decodedBody.contains("LoginScreen.kt:120"))
        assertFalse(decodedBody.contains("secret-cap-token"))
        assertFalse(decodedBody.contains("mySecretSession"))
        assertFalse(decodedBody.contains("superSecretPassword"))
        assertFalse(decodedBody.contains("hidden-cap-999"))
        assertFalse(decodedBody.contains("userNoteSecret"))

        // Huge stack trace with multi-byte UTF-8 emoji/surrogates to verify safe URL truncation
        val hugeFrames = buildString {
            appendLine("java.lang.RuntimeException: Deep recursion crash 🔥")
            repeat(350) { idx ->
                appendLine("    at app.linkpoint.viewer.world.WorldRenderer.renderFrame_${idx}_🌍(WorldRenderer.kt:${100 + idx})")
            }
        }
        val hugeReport = shortReport.copy(stackTrace = hugeFrames)
        val maxLen = 3_500
        val truncatedPayload = GitHubBugReportBuilder.build(
            report = hugeReport,
            additionalNotes = "Reproduced on region crossing",
            maxEncodedUrlLength = maxLen,
        )

        assertTrue("Huge stack trace must set isTruncated=true", truncatedPayload.isTruncated)
        assertTrue(
            "Encoded URL (${truncatedPayload.issueUrl.length}) must stay <= $maxLen",
            truncatedPayload.issueUrl.length <= maxLen,
        )
        val truncUri = URI(truncatedPayload.issueUrl)
        val truncParams = truncUri.rawQuery.split("&").associate { part ->
            val idx = part.indexOf('=')
            part.substring(0, idx) to URLDecoder.decode(
                part.substring(idx + 1).replace("+", "%2B"),
                StandardCharsets.UTF_8.name(),
            )
        }
        val truncBody = truncParams.getValue("body")
        assertTrue("Truncated body must mention stack trace truncation", truncBody.contains("Stack trace truncated"))
        val fenceCount = Regex("```").findAll(truncBody).count()
        assertEquals("Markdown code fences must remain balanced after truncation", 0, fenceCount % 2)
        assertTrue("Full Markdown for clipboard must retain final stack frames", truncatedPayload.fullMarkdown.contains("renderFrame_349"))
    }

    @Test
    fun bugReportFingerprintJsonAndMarkdownRoundTrip() {
        val trace = """
            java.lang.IllegalStateException: Texture upload failed
                at app.linkpoint.viewer.world.GpuTextures.upload(GpuTextures.kt:120)
                at app.linkpoint.viewer.world.WorldRenderer.syncObjects(WorldRenderer.kt:420)
        """.trimIndent()
        val fp1 = BugReportSanitizer.fingerprint(
            BugReportSeverity.FATAL_CRASH,
            "java.lang.IllegalStateException",
            "Texture upload failed",
            trace,
        )
        val fp2 = BugReportSanitizer.fingerprint(
            BugReportSeverity.FATAL_CRASH,
            "java.lang.IllegalStateException",
            "Different message same stack",
            trace,
        )
        assertEquals(fp1, fp2)

        val report = BugReport(
            fingerprint = fp1,
            occurrenceCount = 3,
            severity = BugReportSeverity.RENDERER_ERROR,
            title = "Shader compile test",
            exceptionClass = "java.lang.IllegalStateException",
            message = "Test error",
            stackTrace = trace,
            threadName = "main",
            appVersion = "2.0.0 (1)",
            deviceModel = "Pixel 9",
            androidVersion = "15 (API 35)",
            abi = "arm64-v8a",
            regionName = "Ahern",
            connectionState = "CONNECTED",
            layoutPack = "lcars",
            palette = "ink",
            materialStatuses = listOf(
                MaterialCompileRecord("beacon", "Mobile Compiled (filamat-android)", 14_336, 42L),
            ),
            breadcrumbs = listOf(
                BugBreadcrumb(1_700_000_000_000L, "region", "Entered Ahern"),
            ),
        )

        val json = BugReportFormatter.toJson(report)
        val parsed = BugReportFormatter.fromJson(json)
        assertNotNull(parsed)
        assertEquals(report.fingerprint, parsed!!.fingerprint)
        assertEquals(3, parsed.occurrenceCount)
        assertEquals(1, parsed.materialStatuses.size)

        val md = BugReportFormatter.toMarkdown(report)
        assertTrue(md.contains("# Linkpoint Bug Report"))
        assertTrue(md.contains("Mobile Compiled (filamat-android)"))
        assertTrue(md.contains("Entered Ahern"))

        val ghUrl = BugReportFormatter.toGitHubIssueUrl(
            report.copy(severity = BugReportSeverity.FATAL_CRASH, userNotes = "Crashed while teleporting"),
        )
        assertTrue(ghUrl.startsWith("https://github.com/Kaleaon/Linkpoint-Android/issues/new?title="))
        assertTrue(ghUrl.contains("labels=bug%2Ccrash-report"))
        assertTrue(ghUrl.contains("Crashed+while+teleporting"))
    }

    @Test
    fun schemaV1EndpointSerializationRedactsSecretsAndCapsPayloadSize() {
        val rawSecret = "ghp_1234567890abcdef1234567890abcdef"
        val bigStack = buildString {
            appendLine("java.lang.IllegalStateException: password: leaked_secret_value")
            repeat(6000) { idx ->
                appendLine("    at app.linkpoint.viewer.world.WorldRenderer.renderFrame_$idx(WorldRenderer.kt:${100 + idx})")
            }
        }
        val crumbs = (1..120).map { i ->
            BugBreadcrumb(
                timestampMs = 1_796_413_000_000L + i,
                category = "net",
                message = "Step $i token=secretTok$i email=user$i@example.com",
            )
        }
        val base = BugReport(
            id = "1796413000000-android-1-a1b2c3",
            timestampMs = 1_796_413_000_000L,
            fingerprint = "deadbeef1234",
            occurrenceCount = 2,
            severity = BugReportSeverity.FATAL_CRASH,
            title = "Crash with $rawSecret",
            exceptionClass = "java.lang.IllegalStateException",
            message = "password: should_redact apiKey=AIzaSyDummyKeyValueForTesting1234567890",
            stackTrace = bigStack,
            threadName = "RenderThread",
            appVersion = "2.0.0.84",
            deviceModel = "Pixel 9",
            androidVersion = "15 (API 35)",
            abi = "arm64-v8a",
            gridName = "Second Life Main Grid (Agni)",
            avatarName = "Test Resident",
            regionName = "Ahern",
            connectionState = "CONNECTED",
            layoutPack = "polished",
            palette = "ink",
            breadcrumbs = crumbs,
            telemetryLines = listOf("[401] auth: Rejected Bearer abcdef12345678"),
        )

        val wireText = BugReportFormatter.toEndpointV1Json(base)
        val wireBytes = wireText.toByteArray(StandardCharsets.UTF_8)
        assertTrue(
            "Wire payload (${wireBytes.size} B) must stay <= ${BugReportFormatter.MAX_ENDPOINT_PAYLOAD_BYTES} B",
            wireBytes.size <= BugReportFormatter.MAX_ENDPOINT_PAYLOAD_BYTES,
        )
        assertFalse(wireText.contains(rawSecret))
        assertFalse(wireText.contains("leaked_secret_value"))
        assertFalse(wireText.contains("should_redact"))
        assertFalse(wireText.contains("AIzaSyDummyKeyValueForTesting1234567890"))
        assertFalse(wireText.contains("abcdef12345678"))
        assertFalse(wireText.contains("secretTok"))
        assertFalse(wireText.contains("example.com"))

        val parsed = BugReportFormatter.json.decodeFromString<app.linkpoint.core.diagnostics.BugReportEndpointPayload>(wireText)
        assertEquals(1, parsed.schema)
        assertEquals("1796413000000-android-1-a1b2c3", parsed.id)
        assertEquals(1_796_413_000_000L, parsed.epochMs)
        assertEquals("android", parsed.platform)
        assertEquals("2.0.0.84", parsed.appVersion)
        assertEquals("CRASH", parsed.kind)
        assertEquals("Linkpoint", parsed.context["app"])
        assertEquals("Second Life Main Grid (Agni)", parsed.context["grid"])
        assertEquals("Ahern", parsed.context["region"])
        assertEquals("Test Resident", parsed.context["avatar"])
        assertTrue("logTail must be a non-empty list of strings", parsed.logTail.isNotEmpty())

        // Verify kind mappings & 413 smaller retry cap
        val manualText = BugReportFormatter.toEndpointV1Json(
            base.copy(severity = BugReportSeverity.USER_FEEDBACK),
            maxBytes = BugReportFormatter.RETRY_413_PAYLOAD_BYTES,
            maxLogTailLines = 15,
        )
        assertTrue(manualText.toByteArray(StandardCharsets.UTF_8).size <= BugReportFormatter.RETRY_413_PAYLOAD_BYTES)
        val manualParsed = BugReportFormatter.json.decodeFromString<app.linkpoint.core.diagnostics.BugReportEndpointPayload>(manualText)
        assertEquals("MANUAL", manualParsed.kind)

        val errParsed = BugReportFormatter.json.decodeFromString<app.linkpoint.core.diagnostics.BugReportEndpointPayload>(
            BugReportFormatter.toEndpointV1Json(base.copy(severity = BugReportSeverity.NETWORK_ERROR, stackTrace = "")),
        )
        assertEquals("ERROR", errParsed.kind)
    }

    @Test
    fun fullSceneAndSnapshotThumbnailSerializeSafelyAndRespectEndpointBudget() {
        val sampleJpegB64 = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAEBAQEBAQEBAQEBAQEBAQEBAQEBAQ=="
        val dataUri = "data:image/jpeg;base64,$sampleJpegB64"
        val bigScene = buildString {
            appendLine("# Linkpoint Full 3D Scene Diagnostic Report")
            appendLine("- **Region:** Ahern (secret token=sceneSecret999 pilot@example.com)")
            repeat(3500) { idx ->
                appendLine("- #${idx + 1} SceneMesh_$idx · pos=(128.0, ${idx % 256}.0, 25.0) · DRAWN")
            }
        }
        val report = BugReport(
            id = "scene-snap-test-1",
            fingerprint = "scene1234",
            severity = BugReportSeverity.USER_FEEDBACK,
            title = "Full 3D scene test",
            message = "Scene rendering issue",
            userNotes = "Attached scene & viewport snapshot",
            appVersion = "2.0.0.99",
            regionName = "Ahern",
            sceneReportMarkdown = bigScene,
            sceneObjectCount = 3500,
            sceneDrawnCount = 420,
            snapshotFileName = "../../unsafe/../../snap.jpg",
            snapshotWidthPx = 1280,
            snapshotHeightPx = 720,
            snapshotMimeType = "image/jpeg",
            snapshotThumbnailDataUri = dataUri,
        )

        val sanitized = BugReportSanitizer.sanitizeReport(report)
        assertFalse(sanitized.sceneReportMarkdown.contains("sceneSecret999"))
        assertFalse(sanitized.sceneReportMarkdown.contains("pilot@example.com"))
        assertEquals("unsafe_snap.jpg", sanitized.snapshotFileName)
        assertEquals(dataUri, sanitized.snapshotThumbnailDataUri)

        // Invalid non-image data URIs must be rejected by sanitizer
        val rejected = BugReportSanitizer.sanitizeReport(report.copy(snapshotThumbnailDataUri = "data:text/html;base64,PHNjcmlwdD4="))
        assertNull(rejected.snapshotThumbnailDataUri)

        val roundTrip = BugReportFormatter.fromJson(BugReportFormatter.toJson(sanitized))
        assertNotNull(roundTrip)
        assertEquals(3500, roundTrip!!.sceneObjectCount)
        assertEquals(420, roundTrip.sceneDrawnCount)
        assertEquals(dataUri, roundTrip.snapshotThumbnailDataUri)

        val md = BugReportFormatter.toMarkdown(sanitized)
        // NOTE: toMarkdown (shipped in v2.0.0.84) renders one combined attachments
        // section — "## 3D Scene & Snapshot Attachments" with a "3D Scene Scope" line —
        // not the separate "## Attached 3D Viewport Snapshot" heading this test
        // originally pinned (0f7a047 added code + test with mismatched literals;
        // no consumer parses the heading, so the test follows the shipped format).
        assertTrue(md.contains("## 3D Scene & Snapshot Attachments"))
        assertTrue(md.contains("1280x720"))
        assertTrue(md.contains("## Full 3D Scene Report"))
        assertTrue(md.contains("**3D Scene Scope:** 420 drawn / 3500 scene objects captured"))

        val v1Text = BugReportFormatter.toEndpointV1Json(sanitized)
        assertTrue(
            "V1 payload with huge scene + snapshot (${v1Text.toByteArray().size} B) must stay <= 240 KB",
            v1Text.toByteArray(StandardCharsets.UTF_8).size <= BugReportFormatter.MAX_ENDPOINT_PAYLOAD_BYTES,
        )
        val parsed = BugReportFormatter.json.decodeFromString<app.linkpoint.core.diagnostics.BugReportEndpointPayload>(v1Text)
        assertEquals("true", parsed.context["hasSceneReport"])
        assertEquals("3500", parsed.context["sceneObjects"])
        assertEquals("420", parsed.context["sceneDrawn"])
        assertEquals("true", parsed.context["hasSnapshot"])
        assertEquals("1280x720", parsed.context["snapshotDimensions"])
        assertTrue("Endpoint detail must keep intact snapshot data URI", parsed.detail.contains(dataUri))
        assertTrue("Endpoint detail must include 3D scene header", parsed.detail.contains("Full 3D Scene Report"))
        assertFalse(parsed.detail.contains("sceneSecret999"))

        // Retry 413 smaller payload must also stay <= 96 KB and keep snapshot intact
        val retryText = BugReportFormatter.toEndpointV1Json(
            sanitized,
            maxBytes = BugReportFormatter.RETRY_413_PAYLOAD_BYTES,
            maxLogTailLines = 15,
        )
        assertTrue(retryText.toByteArray(StandardCharsets.UTF_8).size <= BugReportFormatter.RETRY_413_PAYLOAD_BYTES)
        val retryParsed = BugReportFormatter.json.decodeFromString<app.linkpoint.core.diagnostics.BugReportEndpointPayload>(retryText)
        assertTrue(retryParsed.detail.contains(dataUri))
    }

    @Test
    fun matFileParserParsesBeaconAndPrimLitSkinnedShaders() {
        val beaconSrc = """
            material {
                name : beacon,
                shadingModel : unlit,
                blending : add,
                depthWrite : false,
                doubleSided : true,
                requires : [
                    uv0
                ],
                parameters : [
                    { type : float4, name : beamColor },
                    { type : float,  name : timeSeconds }
                ]
            }

            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = materialParams.beamColor;
                }
            }
        """.trimIndent()

        val beacon = MatFileParser.parse(beaconSrc)
        assertEquals("beacon", beacon.name)
        assertEquals("unlit", beacon.shadingModel)
        assertEquals("add", beacon.blending)
        assertEquals(false, beacon.depthWrite)
        assertTrue(beacon.doubleSided)
        assertEquals(listOf("uv0"), beacon.requires)
        assertEquals(2, beacon.parameters.size)
        assertEquals("float4", beacon.parameters[0].type)
        assertEquals("beamColor", beacon.parameters[0].name)
        assertNull(beacon.vertexCode)
        assertTrue(beacon.fragmentCode.contains("prepareMaterial"))

        val skinnedSrc = """
            material {
                name : prim_lit_skinned,
                shadingModel : lit,
                blending : opaque,
                doubleSided : true,
                vertexDomain : object,
                requires : [
                    uv0,
                    tangents,
                    boneIndices,
                    boneWeights
                ],
                parameters : [
                    { type : sampler2d, name : baseColorMap },
                    { type : float4,    name : baseColorFactor },
                    { type : float,     name : metallicFactor },
                    { type : float,     name : roughnessFactor },
                    { type : float3,    name : emissiveFactor },
                    { type : float,     name : glowStrength },
                    { type : float4,    name : uvTransform }
                ]
            }

            vertex {
                void materialVertex(inout MaterialVertexInputs material) {
                    // Comment inside vertex shader
                    material.uv0 = material.uv0 * materialParams.uvTransform.xy + materialParams.uvTransform.zw;
                }
            }

            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    vec4 tex = texture(materialParams_baseColorMap, getUV0());
                    material.baseColor = tex * materialParams.baseColorFactor;
                }
            }
        """.trimIndent()

        val skinned = MatFileParser.parse(skinnedSrc)
        assertEquals("prim_lit_skinned", skinned.name)
        assertEquals("lit", skinned.shadingModel)
        assertEquals("opaque", skinned.blending)
        assertEquals("object", skinned.vertexDomain)
        assertEquals(listOf("uv0", "tangents", "boneIndices", "boneWeights"), skinned.requires)
        assertEquals(7, skinned.parameters.size)
        assertEquals("sampler2d", skinned.parameters[0].type)
        assertEquals("baseColorMap", skinned.parameters[0].name)
        assertNotNull(skinned.vertexCode)
        assertTrue(skinned.vertexCode!!.contains("materialVertex"))
        assertTrue(skinned.fragmentCode.contains("materialParams_baseColorMap"))
    }

    @Test
    fun matFileParserExtractsCustomVariablesAndTransparentBlendSettings() {
        val primBlendSrc = """
            material {
                name : prim_blend,
                shadingModel : unlit,
                blending : transparent,
                transparency : twoPassesTwoSides,
                depthWrite : false,
                doubleSided : true,
                requires : [ uv0, tangents ],
                variables : [ worldNrm ],
                parameters : [
                    { type : float4, name : uColor },
                    { type : sampler2d, name : uTex }
                ]
            }
            vertex {
                void materialVertex(inout MaterialVertexInputs material) {
                    material.worldNrm = vec4(0.0, 0.0, 1.0, 0.0);
                }
            }
            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    vec4 c = texture(materialParams_uTex, getUV0()) * materialParams.uColor;
                    material.baseColor = vec4(c.rgb * c.a, c.a);
                }
            }
        """.trimIndent()

        val parsed = MatFileParser.parse(primBlendSrc)
        assertEquals("prim_blend", parsed.name)
        assertEquals("unlit", parsed.shadingModel)
        assertEquals("transparent", parsed.blending)
        assertEquals("twoPassesTwoSides", parsed.transparency)
        assertEquals(false, parsed.depthWrite)
        assertTrue(parsed.doubleSided)
        assertEquals(listOf("uv0", "tangents"), parsed.requires)
        assertEquals(listOf("worldNrm"), parsed.variables)
        assertEquals(2, parsed.parameters.size)
        assertNotNull(parsed.vertexCode)
        assertTrue(parsed.fragmentCode.contains("c.rgb * c.a"))
    }

    @Test
    fun matFileParserExpandsIncludeDirectivesAndRejectsMissingIncludes() {
        val root = """
            material {
                name : test_inc,
                parameters : [
                    //!include "include/params.glsl"
                ]
            }
            fragment {
                //!include "include/helpers.glsl"
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = helperColor();
                }
            }
        """.trimIndent()
        val includes = mapOf(
            "include/params.glsl" to "{ type : float4, name : uColor }",
            "include/helpers.glsl" to "vec4 helperColor() { return materialParams.uColor; }",
        )
        val expanded = MatFileParser.expandIncludes(root) { includes[it] }
        assertTrue(expanded.contains("{ type : float4, name : uColor }"))
        assertTrue(expanded.contains("vec4 helperColor()"))
        val parsed = MatFileParser.parse(expanded)
        assertEquals("test_inc", parsed.name)
        assertEquals(1, parsed.parameters.size)
        assertEquals("uColor", parsed.parameters[0].name)

        var threw = false
        try {
            val _ = MatFileParser.expandIncludes("//!include \"include/missing.glsl\"") { null }
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Missing include must throw IllegalArgumentException", threw)
    }

    @Test
    fun matFileParserExtractsVariantFilterEntries() {
        val filteredSrc = """
            material {
                name : terrain,
                shadingModel : lit,
                blending : opaque,
                variantFilter : [ skinning, vsm, stereo ],
                requires : [ uv0, tangents ],
                parameters : [
                    { type : float, name : uTileScale }
                ]
            }
            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = vec4(1.0);
                }
            }
        """.trimIndent()

        val parsed = MatFileParser.parse(filteredSrc)
        assertEquals("terrain", parsed.name)
        assertEquals(listOf("skinning", "vsm", "stereo"), parsed.variantFilter)
        assertEquals(listOf("uv0", "tangents"), parsed.requires)

        val unfilteredSrc = """
            material {
                name : plain,
                shadingModel : unlit
            }
            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = vec4(1.0);
                }
            }
        """.trimIndent()
        val unfiltered = MatFileParser.parse(unfilteredSrc)
        assertEquals(emptyList<String>(), unfiltered.variantFilter)
    }

    @Test
    fun matFileParserExtractsPostLightingBlendingAndSpecularAaAoProperties() {
        val litSrc = """
            material {
                name : prim_lit_blend,
                shadingModel : lit,
                blending : transparent,
                postLightingBlending : add,
                specularAntiAliasing : true,
                specularAntiAliasingVariance : 0.15,
                specularAntiAliasingThreshold : 0.2,
                specularAmbientOcclusion : bentNormals,
                multiBounceAmbientOcclusion : true,
                requires : [ uv0, tangents ]
            }
            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = vec4(1.0);
                }
            }
        """.trimIndent()

        val parsed = MatFileParser.parse(litSrc)
        assertEquals("prim_lit_blend", parsed.name)
        assertEquals("add", parsed.postLightingBlending)
        assertTrue(parsed.specularAntiAliasing)
        assertEquals(0.15f, parsed.specularAntiAliasingVariance!!, 1e-6f)
        assertEquals(0.2f, parsed.specularAntiAliasingThreshold!!, 1e-6f)
        assertEquals("bentNormals", parsed.specularAmbientOcclusion)
        assertTrue(parsed.multiBounceAmbientOcclusion)

        val defaultsSrc = """
            material {
                name : unlit_plain,
                shadingModel : unlit
            }
            fragment {
                void material(inout MaterialInputs material) {
                    prepareMaterial(material);
                    material.baseColor = vec4(1.0);
                }
            }
        """.trimIndent()

        val defaults = MatFileParser.parse(defaultsSrc)
        assertNull(defaults.postLightingBlending)
        assertFalse(defaults.specularAntiAliasing)
        assertNull(defaults.specularAntiAliasingVariance)
        assertNull(defaults.specularAntiAliasingThreshold)
        assertNull(defaults.specularAmbientOcclusion)
        assertFalse(defaults.multiBounceAmbientOcclusion)
    }
}
