package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdMap
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.ParcelCategory
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelMedia
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelAdminMediaAndGatesComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val ownerId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa")
    private val visitorId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb")
    private val groupId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc")
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null
    private var originalHttp: Http? = null

    @After
    fun tearDown() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        originalHttp?.let { restoreHttp(app.host.session, it) }
        originalHttp = null
        setCapabilities(app.host.session, emptyMap())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "general")
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureSession(
        session: ViewerSession,
        parcel: ParcelInfo,
        selfId: UUID = ownerId,
        capabilities: Map<String, String> = emptyMap(),
        fakeHttp: Http? = null,
    ) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, selfId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val parcelField = ViewerSession::class.java.getDeclaredField("_parcel")
        parcelField.isAccessible = true
        (parcelField.get(session) as MutableStateFlow<ParcelInfo?>).value = parcel

        setCapabilities(session, capabilities)

        if (fakeHttp != null) {
            val httpField = ViewerSession::class.java.getDeclaredField("http")
            httpField.isAccessible = true
            if (originalHttp == null) {
                originalHttp = httpField.get(session) as Http
            }
            httpField.set(session, fakeHttp)
        }

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9002),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)
    }

    private fun restoreHttp(session: ViewerSession, http: Http) {
        val httpField = ViewerSession::class.java.getDeclaredField("http")
        httpField.isAccessible = true
        httpField.set(session, http)
    }

    @Suppress("UNCHECKED_CAST")
    private fun setCapabilities(session: ViewerSession, caps: Map<String, String>) {
        val capsField = ViewerSession::class.java.getDeclaredField("_capabilities")
        capsField.isAccessible = true
        (capsField.get(session) as MutableStateFlow<Map<String, String>>).value = caps
    }

    private fun decodeBigEndianU32(bytes: ByteArray): Long = ((bytes[0].toLong() and 0xFFL) shl 24) or
        ((bytes[1].toLong() and 0xFFL) shl 16) or
        ((bytes[2].toLong() and 0xFFL) shl 8) or
        (bytes[3].toLong() and 0xFFL)

    @Test
    fun mediaTabRendersAndSavesAllFourAudioPrivacySwitches() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val postedBody = CompletableDeferred<ByteArray>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postedBody.complete(body)
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
        val parcel = ParcelInfo(
            localId = 21,
            name = "Sunset Jazz Club",
            description = "Live club",
            areaSqm = 4096,
            ownerId = ownerId,
            maxPrims = 937,
            totalPrims = 120,
            musicUrl = "https://stream.sunsetjazz.example/live",
            mediaUrl = "https://sunsetjazz.example/stage",
            parcelFlags = ParcelFlags.ALLOW_VOICE_CHAT or ParcelFlags.USE_ESTATE_VOICE_CHAN,
            obscureMusic = false,
            obscureMedia = false,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
            fakeHttp = fakeHttp,
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "media")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_audio_privacy_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("parcel_obscure_cap_unsupported_note").assertDoesNotExist()

        val _ = composeRule
            .onNodeWithTag("parcel_obscure_music_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_obscure_media_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_sound_local_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_voice_restrict_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()

        val _ = composeRule.onNodeWithTag("parcel_save_media").performScrollTo().performClick()
        composeRule.waitForIdle()

        val payload = Llsd.parseXml(withTimeout(5_000L) { postedBody.await() }).asLlsdMap()
        assertNotNull(payload)
        assertEquals(true, payload!!["obscure_music"])
        assertEquals(true, payload["obscure_media"])
        val sentFlags = decodeBigEndianU32(payload["parcel_flags"] as ByteArray)
        assertTrue((sentFlags and ParcelFlags.SOUND_LOCAL) != 0L)
        assertTrue((sentFlags and ParcelFlags.ALLOW_VOICE_CHAT) != 0L)
        assertEquals(0L, sentFlags and ParcelFlags.USE_ESTATE_VOICE_CHAN)
        val sentUpdateFlags = decodeBigEndianU32(payload["flags"] as ByteArray)
        assertEquals(
            ParcelUpdateFlags.MUSIC_URL or
                ParcelUpdateFlags.MEDIA_URL or
                ParcelUpdateFlags.MEDIA_ID or
                ParcelUpdateFlags.MEDIA_AUTO_SCALE or
                ParcelUpdateFlags.PARCEL_FLAGS,
            sentUpdateFlags,
        )
    }

    @Test
    fun mediaTabEditsAndSavesFullMediaConfigurationWithDimensionClamping() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val postedBody = CompletableDeferred<ByteArray>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postedBody.complete(body)
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
        val initialTextureId = UUID.fromString("12345678-1234-1234-1234-1234567890ab")
        val parcel = ParcelInfo(
            localId = 25,
            name = "Cinema Lot",
            description = "Media editing test",
            areaSqm = 4096,
            ownerId = ownerId,
            maxPrims = 937,
            totalPrims = 120,
            musicUrl = "https://stream.cinema.example/lofi",
            mediaUrl = "https://media.cinema.example/screen.mp4",
            media = ParcelMedia(
                url = "https://media.cinema.example/screen.mp4",
                mediaId = initialTextureId,
                autoScale = true,
                type = "video/mp4",
                description = "Old desc",
                width = 640,
                height = 480,
                loop = false,
            ),
            parcelFlags = ParcelFlags.ALLOW_FLY,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
            fakeHttp = fakeHttp,
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "media")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_media_config_card").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("parcel_media_cap_unsupported_note").assertDoesNotExist()

        // Clear Replace Texture
        val _ = composeRule.onNodeWithTag("parcel_media_texture_clear").performScrollTo().assertIsEnabled().performClick()

        // Select MIME Type -> video/webm
        val _ = composeRule.onNodeWithTag("parcel_media_mime_dropdown").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_media_mime_option_video_webm").performClick()

        // Edit Media Description
        val _ = composeRule.onNodeWithTag("parcel_media_desc_input").performScrollTo()
        composeRule.onNodeWithTag("parcel_media_desc_input").performTextClearance()
        composeRule.onNodeWithTag("parcel_media_desc_input").performTextInput("Main stage backdrop")

        // Toggle Auto-Scale OFF and Loop ON
        val _ = composeRule.onNodeWithTag("parcel_media_auto_scale_switch").performScrollTo().assertIsOn().performClick().assertIsOff()
        val _ = composeRule.onNodeWithTag("parcel_media_loop_switch").performScrollTo().assertIsOff().performClick().assertIsOn()

        // Enter out-of-range width (4096 -> clamps to 2048) and invalid height ("abc" -> coerces to 0)
        val _ = composeRule.onNodeWithTag("parcel_media_width_input").performScrollTo()
        composeRule.onNodeWithTag("parcel_media_width_input").performTextClearance()
        composeRule.onNodeWithTag("parcel_media_width_input").performTextInput("4096")
        val _ = composeRule.onNodeWithTag("parcel_media_height_input").performScrollTo()
        composeRule.onNodeWithTag("parcel_media_height_input").performTextClearance()
        composeRule.onNodeWithTag("parcel_media_height_input").performTextInput("abc")

        val _ = composeRule.onNodeWithTag("parcel_save_media").performScrollTo().performClick()
        composeRule.waitForIdle()

        val payload = Llsd.parseXml(withTimeout(5_000L) { postedBody.await() }).asLlsdMap()
        assertNotNull(payload)
        assertEquals(Messages.NULL_UUID, payload!!["media_id"])
        assertEquals(false, payload["auto_scale"])
        assertEquals(false, payload.containsKey("media_auto_scale"))
        assertEquals(true, payload["media_loop"])
        assertEquals("video/webm", payload["media_type"])
        assertEquals("Main stage backdrop", payload["media_desc"])
        assertEquals(2048, payload["media_width"])
        assertEquals(0, payload["media_height"])
    }

    @Test
    fun mediaTabDisablesCapOnlyMediaFieldsWithoutCapWhileKeepingUdpFieldsEditable() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val parcel = ParcelInfo(
            localId = 26,
            name = "UDP Parcel",
            description = "No capability",
            areaSqm = 512,
            ownerId = ownerId,
            maxPrims = 117,
            totalPrims = 10,
            musicUrl = "",
            mediaUrl = "",
            parcelFlags = ParcelFlags.ALLOW_FLY,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = emptyMap(),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "media")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_media_cap_unsupported_note").performScrollTo().assertIsDisplayed()
        // UDP-supported controls stay enabled
        val _ = composeRule.onNodeWithTag("parcel_media_texture_choose").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("parcel_media_auto_scale_switch").performScrollTo().assertIsEnabled()
        // Capability-only controls are disabled
        val _ = composeRule.onNodeWithTag("parcel_media_mime_dropdown").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_media_desc_input").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_media_loop_switch").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_media_width_input").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_media_height_input").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun permissionsTabEditsAndSavesSearchListingCategorySnapshotAndShowDirectory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val postedBody = CompletableDeferred<ByteArray>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postedBody.complete(body)
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
        val initialSnapshot = UUID.fromString("99999999-9999-9999-9999-999999999999")
        val parcel = ParcelInfo(
            localId = 27,
            name = "Art Gallery",
            description = "Search listing test",
            areaSqm = 2048,
            ownerId = ownerId,
            maxPrims = 500,
            totalPrims = 50,
            musicUrl = "",
            mediaUrl = "",
            parcelFlags = ParcelFlags.ALLOW_FLY,
            category = ParcelCategory.NONE.code,
            snapshotId = initialSnapshot,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
            fakeHttp = fakeHttp,
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "permissions")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_search_listing_card").performScrollTo().assertIsDisplayed()
        val _ = composeRule
            .onNodeWithTag("parcel_search_show_directory_switch")
            .performScrollTo()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        val _ = composeRule.onNodeWithTag("parcel_search_category_dropdown").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_search_category_option_${ParcelCategory.ARTS.code}").performClick()
        val _ = composeRule.onNodeWithTag("parcel_search_snapshot_clear").performScrollTo().assertIsEnabled().performClick()

        val _ = composeRule.onNodeWithTag("parcel_save_flags").performScrollTo().performClick()
        composeRule.waitForIdle()

        val payload = Llsd.parseXml(withTimeout(5_000L) { postedBody.await() }).asLlsdMap()
        assertNotNull(payload)
        assertEquals(ParcelCategory.ARTS.code, payload!!["category"])
        assertEquals(Messages.NULL_UUID, payload["snapshot_id"])
        val sentFlags = decodeBigEndianU32(payload["parcel_flags"] as ByteArray)
        assertTrue((sentFlags and ParcelFlags.SHOW_DIRECTORY) != 0L)
        assertEquals(
            ParcelUpdateFlags.OPTIONS_FLAGS or ParcelUpdateFlags.CATEGORY or ParcelUpdateFlags.SNAPSHOT_ID,
            decodeBigEndianU32(payload["flags"] as ByteArray),
        )
    }

    @Test
    fun mediaTabDisablesVoiceRestrictWhenVoiceOffAndDisablesObscureWithoutCap() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val parcel = ParcelInfo(
            localId = 22,
            name = "Legacy Quiet Parcel",
            description = "Voice disabled and no HTTP cap",
            areaSqm = 512,
            ownerId = ownerId,
            maxPrims = 117,
            totalPrims = 10,
            musicUrl = "",
            mediaUrl = "",
            parcelFlags = ParcelFlags.ALLOW_FLY, // ALLOW_VOICE_CHAT is OFF
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = emptyMap(), // ParcelPropertiesUpdate absent
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "media")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_obscure_cap_unsupported_note").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_obscure_music_switch").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_obscure_media_switch").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_sound_local_switch").performScrollTo().assertIsEnabled()
        val _ = composeRule.onNodeWithTag("parcel_voice_restrict_switch").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun accessTabSavesAccountVerificationGatesWithoutClobberingPassOrGroupBits() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val postedBody = CompletableDeferred<ByteArray>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postedBody.complete(body)
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
        val parcel = ParcelInfo(
            localId = 23,
            name = "Protected Store",
            description = "Payment and age gated",
            areaSqm = 2048,
            ownerId = ownerId,
            maxPrims = 500,
            totalPrims = 40,
            musicUrl = "",
            mediaUrl = "",
            groupId = groupId,
            parcelFlags = ParcelFlags.USE_PASS_LIST or ParcelFlags.USE_ACCESS_GROUP,
            passPrice = 50,
            passHours = 2f,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
            fakeHttp = fakeHttp,
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_access_gates_card").performScrollTo().assertIsDisplayed()
        val _ = composeRule
            .onNodeWithTag("parcel_access_deny_anonymous_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()
        val _ = composeRule
            .onNodeWithTag("parcel_access_deny_age_switch")
            .performScrollTo()
            .assertIsEnabled()
            .assertIsOff()
            .performClick()
            .assertIsOn()

        val _ = composeRule.onNodeWithTag("parcel_access_gates_apply").performScrollTo().performClick()
        composeRule.waitForIdle()

        val payload = Llsd.parseXml(withTimeout(5_000L) { postedBody.await() }).asLlsdMap()
        assertNotNull(payload)
        val sentFlags = decodeBigEndianU32(payload!!["parcel_flags"] as ByteArray)
        assertTrue((sentFlags and ParcelFlags.DENY_ANONYMOUS) != 0L)
        assertTrue((sentFlags and ParcelFlags.DENY_AGEUNVERIFIED) != 0L)
        assertTrue("USE_PASS_LIST must not be clobbered", (sentFlags and ParcelFlags.USE_PASS_LIST) != 0L)
        assertTrue("USE_ACCESS_GROUP must not be clobbered", (sentFlags and ParcelFlags.USE_ACCESS_GROUP) != 0L)
        assertEquals(ParcelUpdateFlags.ACCESS, decodeBigEndianU32(payload["flags"] as ByteArray))
    }

    @Test
    fun readOnlyVisitorSeesAllNewSwitchesAndApplyButtonDisabled() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val parcel = ParcelInfo(
            localId = 24,
            name = "Someone Else's Club",
            description = "Read-only check",
            areaSqm = 1024,
            ownerId = ownerId,
            maxPrims = 351,
            totalPrims = 50,
            musicUrl = "",
            mediaUrl = "",
            parcelFlags = ParcelFlags.ALLOW_VOICE_CHAT,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            selfId = visitorId,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "access")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_access_deny_anonymous_switch").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_access_deny_age_switch").performScrollTo().assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("parcel_access_gates_apply").performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun nonMediaSaveDoesNotSendUnsavedMediaDraftFields() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val postedBody = CompletableDeferred<ByteArray>()
        val fakeHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                val _ = postedBody.complete(body)
                return HttpResponse(200, Llsd.toXml(emptyMap<String, Any>()).toByteArray())
            }
        }
        val liveTextureId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val parcel = ParcelInfo(
            localId = 28,
            name = "Live Media Lot",
            description = "Original description",
            areaSqm = 2048,
            ownerId = ownerId,
            maxPrims = 500,
            totalPrims = 50,
            musicUrl = "https://stream.live.example/music",
            mediaUrl = "https://media.live.example/video.mp4",
            obscureMusic = false,
            obscureMedia = false,
            media = ParcelMedia(
                url = "https://media.live.example/video.mp4",
                mediaId = liveTextureId,
                autoScale = true,
                type = "video/mp4",
                description = "Live media desc",
                width = 800,
                height = 600,
                loop = false,
            ),
            parcelFlags = ParcelFlags.ALLOW_FLY,
            category = ParcelCategory.NONE.code,
        )
        configureSession(
            session = host.session,
            parcel = parcel,
            capabilities = mapOf("ParcelPropertiesUpdate" to "http://cap.test/parcel-update"),
            fakeHttp = fakeHttp,
        )
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "media")

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAdminScreen(host = host)
            }
        }

        // Make unsaved edits on the Media tab
        val _ = composeRule.onNodeWithTag("parcel_media_texture_clear").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_media_auto_scale_switch").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_media_loop_switch").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_media_desc_input").performScrollTo()
        composeRule.onNodeWithTag("parcel_media_desc_input").performTextClearance()
        composeRule.onNodeWithTag("parcel_media_desc_input").performTextInput("Unsaved media draft")
        val _ = composeRule.onNodeWithTag("parcel_media_width_input").performScrollTo()
        composeRule.onNodeWithTag("parcel_media_width_input").performTextClearance()
        composeRule.onNodeWithTag("parcel_media_width_input").performTextInput("1920")

        // Switch to Permissions tab without saving Media, and save Permissions
        host.subViews.select(ScreenSubViewRegistry.SCREEN_PARCEL, "permissions")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_search_category_dropdown").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("parcel_search_category_option_${ParcelCategory.ARTS.code}").performClick()
        val _ = composeRule.onNodeWithTag("parcel_save_flags").performScrollTo().performClick()
        composeRule.waitForIdle()

        val payload = Llsd.parseXml(withTimeout(5_000L) { postedBody.await() }).asLlsdMap()
        assertNotNull(payload)
        assertEquals(ParcelCategory.ARTS.code, payload!!["category"])
        // Unsaved media draft edits must NOT leak into the non-Media save payload
        assertEquals(liveTextureId, payload["media_id"])
        assertEquals(true, payload["auto_scale"])
        assertEquals(false, payload["media_loop"])
        assertEquals("video/mp4", payload["media_type"])
        assertEquals("Live media desc", payload["media_desc"])
        assertEquals(800, payload["media_width"])
        assertEquals(600, payload["media_height"])
        assertEquals(false, payload["obscure_media"])
        assertEquals(false, payload["obscure_music"])
    }
}
