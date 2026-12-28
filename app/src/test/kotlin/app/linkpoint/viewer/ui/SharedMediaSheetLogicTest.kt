package app.linkpoint.viewer.ui

import androidx.media3.common.PlaybackException
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.HudLayout
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlaybackState
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaPlugin
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.R
import app.linkpoint.viewer.net.ParcelMediaHttpGuard
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.UUID

class SharedMediaSheetLogicTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/$relativePath"),
            File("app/src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun resolveMediaFacePrefersPickedFaceAndFallsBackToFirstMediaFace() {
        val face0 = MediaEntry(homeUrl = "https://example.com/kiosk", currentUrl = "https://example.com/exhibit")
        val face2 = MediaEntry(homeUrl = "https://example.com/video.mp4")
        val obj = SimObject(
            localId = 42L,
            fullId = UUID(1, 42),
            mediaEntries = listOf(face0, null, face2),
        )

        val picked0 = SharedMediaLogic.resolveMediaFace(obj, pickedFaceIndex = 0)
        assertNotNull(picked0)
        assertEquals(0, picked0!!.faceIndex)
        assertTrue(picked0.isPickedFace)
        assertEquals(face0, picked0.entry)

        val picked2 = SharedMediaLogic.resolveMediaFace(obj, pickedFaceIndex = 2)
        assertNotNull(picked2)
        assertEquals(2, picked2!!.faceIndex)
        assertTrue(picked2.isPickedFace)
        assertEquals(face2, picked2.entry)

        // Face 1 has no media -> falls back to face 0
        val picked1 = SharedMediaLogic.resolveMediaFace(obj, pickedFaceIndex = 1)
        assertNotNull(picked1)
        assertEquals(0, picked1!!.faceIndex)
        assertFalse(picked1.isPickedFace)

        // Object with no media entries returns null
        val bare = SimObject(localId = 43L, fullId = UUID(1, 43))
        assertNull(SharedMediaLogic.resolveMediaFace(bare, pickedFaceIndex = 0))
    }

    @Test
    fun listMediaFacesReturnsAllNonNullFacesInOrder() {
        val face1 = MediaEntry(homeUrl = "https://example.com/1")
        val face3 = MediaEntry(homeUrl = "https://example.com/3")
        val obj = SimObject(localId = 10L, mediaEntries = listOf(null, face1, null, face3))
        assertEquals(listOf(1 to face1, 3 to face3), SharedMediaLogic.listMediaFaces(obj))
    }

    @Test
    fun shouldOpenSharedMediaOnFirstClickRespectsFirstClickInteractAndFocus() {
        val firstClickEntry = MediaEntry(homeUrl = "https://example.com/kiosk", firstClickInteract = true)
        val nonFirstClickEntry = MediaEntry(homeUrl = "https://example.com/board", firstClickInteract = false)
        val obj = SimObject(
            localId = 50L,
            fullId = UUID(2, 50),
            mediaEntries = listOf(firstClickEntry, nonFirstClickEntry),
        )

        // Unfocused face with firstClickInteract = true opens when settingAllows = true
        val hitFirstClick = SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(obj, 0, mediaImpl = null, settingAllows = true)
        assertNotNull(hitFirstClick)
        assertEquals(0, hitFirstClick!!.faceIndex)

        // Setting disallows first click -> null
        assertNull(SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(obj, 0, mediaImpl = null, settingAllows = false))

        // Unfocused face with firstClickInteract = false -> null
        assertNull(SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(obj, 1, mediaImpl = null, settingAllows = true))

        // Focused face interacts when settingAllows = true even if firstClickInteract = false
        val focusedImpl = ObjectMediaPlayback.focus(
            ObjectMediaPlayback.newImpl(UUID(2, 50), 1, UUID(9, 1), nonFirstClickEntry),
        )
        val hitFocused = SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(obj, 1, mediaImpl = focusedImpl, settingAllows = true)
        assertNotNull(hitFocused)
        assertEquals(1, hitFocused!!.faceIndex)

        // Disabled media setting blocks opens even when a stale impl was previously focused
        assertNull(SharedMediaLogic.shouldOpenSharedMediaOnFirstClick(obj, 1, mediaImpl = focusedImpl, settingAllows = false))
    }

    @Test
    fun shouldFocusSharedMediaOnFirstClickHandlesTwoTapTransitionsAndMediaOff() {
        val firstClickEntry = MediaEntry(homeUrl = "https://example.com/kiosk", firstClickInteract = true)
        val nonFirstClickEntry = MediaEntry(homeUrl = "https://example.com/board", firstClickInteract = false)
        val obj = SimObject(
            localId = 51L,
            fullId = UUID(2, 51),
            mediaEntries = listOf(firstClickEntry, nonFirstClickEntry, null),
        )

        // Unfocused firstClickInteract = false face should focus on first tap when media is enabled
        val focusCandidate = SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(obj, 1, mediaImpl = null, settingAllows = true)
        assertNotNull(focusCandidate)
        assertEquals(1, focusCandidate!!.faceIndex)

        // When media is disabled, first tap must not focus
        assertNull(SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(obj, 1, mediaImpl = null, settingAllows = false))

        // Already focused face opens instead of re-focusing
        val focusedImpl = ObjectMediaPlayback.focus(ObjectMediaPlayback.newImpl(UUID(2, 51), 1, UUID(9, 2), nonFirstClickEntry))
        assertNull(SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(obj, 1, mediaImpl = focusedImpl, settingAllows = true))

        // firstClickInteract = true face opens immediately rather than focusing
        assertNull(SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(obj, 0, mediaImpl = null, settingAllows = true))

        // Non-media face never focuses
        assertNull(SharedMediaLogic.shouldFocusSharedMediaOnFirstClick(obj, 2, mediaImpl = null, settingAllows = true))
    }

    @Test
    fun evaluateMediaTapHandlesMediaDisabledAndTwoTapFocusTransitions() {
        val firstClickEntry = MediaEntry(homeUrl = "https://example.com/kiosk", firstClickInteract = true)
        val manualEntry = MediaEntry(homeUrl = "https://example.com/board", firstClickInteract = false)
        val obj = SimObject(
            localId = 51L,
            fullId = UUID(2, 51),
            mediaEntries = listOf(firstClickEntry, manualEntry, null),
        )
        val focusedManual = ObjectMediaPlayback.focus(
            ObjectMediaPlayback.newImpl(UUID(2, 51), 1, UUID(9, 2), manualEntry),
        )

        // Media disabled: every face falls through, even firstClickInteract = true or stale focused
        assertEquals(
            SharedMediaLogic.SharedMediaTapDecision.Fallthrough,
            SharedMediaLogic.evaluateMediaTap(obj, 0, mediaImpl = null, mediaEnabled = false),
        )
        assertEquals(
            SharedMediaLogic.SharedMediaTapDecision.Fallthrough,
            SharedMediaLogic.evaluateMediaTap(obj, 1, mediaImpl = focusedManual, mediaEnabled = false),
        )

        // Media enabled + firstClickInteract = true -> immediate OpenSheet
        val openImmediate = SharedMediaLogic.evaluateMediaTap(obj, 0, mediaImpl = null, mediaEnabled = true)
        assertTrue(openImmediate is SharedMediaLogic.SharedMediaTapDecision.OpenSheet)
        assertEquals(0, (openImmediate as SharedMediaLogic.SharedMediaTapDecision.OpenSheet).face.faceIndex)

        // Media enabled + unfocused firstClickInteract = false -> FocusFace
        val focusFirst = SharedMediaLogic.evaluateMediaTap(obj, 1, mediaImpl = null, mediaEnabled = true)
        assertTrue(focusFirst is SharedMediaLogic.SharedMediaTapDecision.FocusFace)
        assertEquals(1, (focusFirst as SharedMediaLogic.SharedMediaTapDecision.FocusFace).faceIndex)

        // Media enabled + focused firstClickInteract = false -> OpenSheet
        val openSecond = SharedMediaLogic.evaluateMediaTap(obj, 1, mediaImpl = focusedManual, mediaEnabled = true)
        assertTrue(openSecond is SharedMediaLogic.SharedMediaTapDecision.OpenSheet)
        assertEquals(1, (openSecond as SharedMediaLogic.SharedMediaTapDecision.OpenSheet).face.faceIndex)

        // Non-media face -> Fallthrough
        assertEquals(
            SharedMediaLogic.SharedMediaTapDecision.Fallthrough,
            SharedMediaLogic.evaluateMediaTap(obj, 2, mediaImpl = null, mediaEnabled = true),
        )
    }

    @Test
    fun controlsAndPermsControlGateUrlEditingAndNavigation() {
        val standardAll = MediaEntry(controls = SharedMediaLogic.CONTROLS_STANDARD, permsControl = ObjectMediaPlayback.PERM_ALL)
        val miniAll = MediaEntry(controls = SharedMediaLogic.CONTROLS_MINI, permsControl = ObjectMediaPlayback.PERM_ALL)
        val standardOwnerOnly = MediaEntry(controls = SharedMediaLogic.CONTROLS_STANDARD, permsControl = ObjectMediaPlayback.PERM_OWNER)
        val standardGroupOnly = MediaEntry(controls = SharedMediaLogic.CONTROLS_STANDARD, permsControl = ObjectMediaPlayback.PERM_GROUP)
        val standardNone = MediaEntry(controls = SharedMediaLogic.CONTROLS_STANDARD, permsControl = 0)

        assertTrue(SharedMediaLogic.canEditUrlOrNavigate(standardAll, isOwner = false, isGroupMember = false))
        assertTrue(SharedMediaLogic.canControlMedia(miniAll, isOwner = false, isGroupMember = false))
        assertFalse(SharedMediaLogic.canEditUrlOrNavigate(miniAll, isOwner = true, isGroupMember = true))

        assertTrue(SharedMediaLogic.canEditUrlOrNavigate(standardOwnerOnly, isOwner = true, isGroupMember = false))
        assertFalse(SharedMediaLogic.canEditUrlOrNavigate(standardOwnerOnly, isOwner = false, isGroupMember = true))

        assertTrue(SharedMediaLogic.canEditUrlOrNavigate(standardGroupOnly, isOwner = false, isGroupMember = true))
        assertFalse(SharedMediaLogic.canEditUrlOrNavigate(standardGroupOnly, isOwner = false, isGroupMember = false))

        assertFalse(SharedMediaLogic.canControlMedia(standardNone, isOwner = true, isGroupMember = true))
        assertFalse(SharedMediaLogic.canEditUrlOrNavigate(standardNone, isOwner = true, isGroupMember = true))
    }

    @Test
    fun resolvePluginWithFallbackMapsWebVideoAudioAndHls() {
        assertEquals(
            MediaPlugin.WEB,
            SharedMediaLogic.resolvePluginWithFallback("https://example.com/kiosk", "text/html; charset=utf-8").first,
        )
        assertEquals(
            MediaPlugin.VIDEO,
            SharedMediaLogic.resolvePluginWithFallback("https://cdn.example.com/movie.mp4", "video/mp4").first,
        )
        assertEquals(
            MediaPlugin.VIDEO,
            SharedMediaLogic.resolvePluginWithFallback("https://cdn.example.com/radio", "audio/mpeg").first,
        )
        assertEquals(
            MediaPlugin.VIDEO,
            SharedMediaLogic.resolvePluginWithFallback("https://cdn.example.com/live.m3u8", "application/vnd.apple.mpegurl").first,
        )
        assertEquals(
            MediaPlugin.VIDEO,
            SharedMediaLogic.resolvePluginWithFallback("https://cdn.example.com/live.m3u8", null).first,
        )
        assertEquals(
            MediaPlugin.WEB,
            SharedMediaLogic.resolvePluginWithFallback("https://example.com/no-head", null).first,
        )
        assertEquals(
            MediaPlugin.WEB,
            SharedMediaLogic.resolvePluginWithFallback("about:blank", null).first,
        )
    }

    @Test
    fun urlNormalizationFormattingAndSchemeGuardsWork() {
        assertEquals("https://example.com/exhibit", SharedMediaLogic.normalizeUserUrl("example.com/exhibit"))
        assertEquals("http://example.com/a", SharedMediaLogic.normalizeUserUrl("  http://example.com/a  "))
        assertEquals("", SharedMediaLogic.normalizeUserUrl("   "))

        assertEquals("example.com/exhibit", SharedMediaLogic.formatDisplayUrl("https://example.com/exhibit"))
        assertEquals("—", SharedMediaLogic.formatDisplayUrl(""))

        assertEquals("Idle", SharedMediaLogic.formatPlaybackState(null))
        assertEquals("Playing", SharedMediaLogic.formatPlaybackState(MediaPlaybackState.PLAYING))
        assertEquals("Paused", SharedMediaLogic.formatPlaybackState(MediaPlaybackState.PAUSED))
        assertEquals("Stopped", SharedMediaLogic.formatPlaybackState(MediaPlaybackState.STOPPED))
        assertEquals("Loading", SharedMediaLogic.formatPlaybackState(MediaPlaybackState.LOADING))

        assertEquals("01:14", SharedMediaLogic.formatMediaTimestamp(74_000L))
        assertEquals("1:02:05", SharedMediaLogic.formatMediaTimestamp(3_725_000L))

        assertTrue(SharedMediaLogic.isAllowedWebViewScheme("https://example.com"))
        assertTrue(SharedMediaLogic.isAllowedWebViewScheme("http://example.com"))
        assertTrue(SharedMediaLogic.isAllowedWebViewScheme("about:blank"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("about:srcdoc"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("data:text/html,<script>alert(1)</script>"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("file:///etc/passwd"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("javascript:alert(1)"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("content://com.android.contacts/data"))
        assertFalse(SharedMediaLogic.isAllowedWebViewScheme("intent://scan/#Intent;end"))
    }

    @Test
    fun proberAndWebViewGuardRejectDataFileAndNonPublicTargets() = runBlocking {
        val fakeRecords = mapOf(
            "loopback4.example" to listOf(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))),
            "rfc1918.example" to listOf(InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 10))),
            "linklocal.example" to listOf(InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte()))),
            "cgnat.example" to listOf(InetAddress.getByAddress(byteArrayOf(100, 64, 0, 1))),
            "ula6.example" to listOf(InetAddress.getByAddress(byteArrayOf(0xFD.toByte(), 0x12, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1))),
            "multicast4.example" to listOf(InetAddress.getByAddress(byteArrayOf(224.toByte(), 0, 0, 1))),
            "mixed.example" to listOf(
                InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34)),
                InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5)),
            ),
            "public4.example" to listOf(InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))),
        )
        val dns = ParcelMediaHttpGuard.PublicOnlyDns(
            delegate = Dns { host -> fakeRecords[host] ?: throw UnknownHostException(host) },
        )

        val blockedUrls = listOf(
            "data:text/html,<script>fetch('http://127.0.0.1')</script>",
            "file:///etc/passwd",
            "about:srcdoc",
            "http://127.0.0.1/secret",
            "http://localhost/admin",
            "http://10.0.0.1/router",
            "http://172.16.0.1/internal",
            "http://192.168.1.1/status",
            "http://169.254.169.254/latest/meta-data/",
            "http://100.64.0.1/cgnat",
            "http://[::1]/",
            "http://[fd12::1]/ula",
            "http://224.0.0.1/multicast",
            "https://loopback4.example/page",
            "https://rfc1918.example/page",
            "https://linklocal.example/page",
            "https://cgnat.example/page",
            "https://ula6.example/page",
            "https://multicast4.example/page",
            "https://mixed.example/page",
        )
        for (url in blockedUrls) {
            val result = SharedMediaProber.probe(url, dns = dns)
            assertTrue("Expected probe to block $url", result.blockedByGuard)
            assertEquals("Expected UNKNOWN plugin for blocked $url", MediaPlugin.UNKNOWN, result.plugin)
            assertFalse("Expected intercept guard to reject $url", SharedMediaWebViewGuard.isAllowedInterceptRequestUrl(url, dns))
        }

        val blankResult = SharedMediaProber.probe("about:blank", dns = dns)
        assertFalse(blankResult.blockedByGuard)
        assertEquals(MediaPlugin.WEB, blankResult.plugin)

        assertTrue(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("about:blank"))
        assertTrue(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("https://public4.example/kiosk"))
        assertFalse(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("data:text/html,hi"))
        assertFalse(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("file:///etc/passwd"))
        assertFalse(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("http://127.0.0.1/"))
        assertFalse(SharedMediaWebViewGuard.isSyntacticallyAllowedNavigationUrl("http://192.168.0.1/"))

        assertTrue(SharedMediaWebViewGuard.isAllowedInterceptRequestUrl("https://public4.example/script.js", dns))
        assertFalse(SharedMediaWebViewGuard.isAllowedInterceptRequestUrl("about:blank", dns))
    }

    @Test
    fun webViewAutoplayGateAndMuteFallbackScriptRespectNativeMuteSupport() {
        assertFalse(SharedMediaLogic.mediaPlaybackRequiresUserGesture(supportsNativeMute = true))
        assertTrue(SharedMediaLogic.mediaPlaybackRequiresUserGesture(supportsNativeMute = false))

        assertEquals(
            "(function(){try{document.querySelectorAll('audio,video').forEach(function(el){el.muted=true;});}catch(e){}})();",
            SharedMediaLogic.buildWebViewMuteFallbackScript(muted = true),
        )
        assertEquals(
            "(function(){try{document.querySelectorAll('audio,video').forEach(function(el){el.muted=false;});}catch(e){}})();",
            SharedMediaLogic.buildWebViewMuteFallbackScript(muted = false),
        )
    }

    @Test
    fun sharedMediaUiWiringAndGuardrailsArePresent() {
        val worldScreenSrc = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        val actionSheetSrc = readAppSource("app/linkpoint/viewer/ui/WorldActionSheet.kt")
        val mediaSheetSrc = readAppSource("app/linkpoint/viewer/ui/SharedMediaSheet.kt")

        assertTrue("WorldScreen must check firstClickShouldInteract via SharedMediaLogic", worldScreenSrc.contains("SharedMediaLogic.shouldOpenSharedMediaOnFirstClick"))
        assertTrue("WorldScreen must host SharedMediaSheet", worldScreenSrc.contains("SharedMediaSheet("))

        assertTrue("WorldActionSheet must expose Media chip", actionSheetSrc.contains("world_action_media"))
        assertTrue("WorldActionSheet must expose active URL badge", actionSheetSrc.contains("world_action_media_url_badge"))
        assertTrue("ObjectDetailsSummary must list Media Face", actionSheetSrc.contains("DetailRow(stringResource(R.string.world_shared_media_detail_face)"))
        assertTrue("ObjectDetailsSummary must list Media URL", actionSheetSrc.contains("DetailRow(stringResource(R.string.world_shared_media_url_label)"))
        assertTrue("ObjectDetailsSummary must list Home URL", actionSheetSrc.contains("DetailRow(stringResource(R.string.world_shared_media_detail_home_url)"))
        assertTrue("ObjectDetailsSummary must list Media State", actionSheetSrc.contains("DetailRow(stringResource(R.string.world_shared_media_detail_state)"))

        assertTrue("SharedMediaSheet must wire playObjectMedia", mediaSheetSrc.contains("session.playObjectMedia("))
        assertTrue("SharedMediaSheet must wire pauseObjectMedia", mediaSheetSrc.contains("session.pauseObjectMedia("))
        assertTrue("SharedMediaSheet must wire stopObjectMedia", mediaSheetSrc.contains("session.stopObjectMedia("))
        assertTrue("SharedMediaSheet must wire seekObjectMedia", mediaSheetSrc.contains("session.seekObjectMedia("))
        assertTrue("SharedMediaSheet must wire navigateObjectMedia", mediaSheetSrc.contains("session.navigateObjectMedia("))
        assertTrue("SharedMediaSheet must wire onMediaLocationChanged", mediaSheetSrc.contains("session.onMediaLocationChanged("))
        assertTrue("SharedMediaSheet must handle BounceBack", mediaSheetSrc.contains("MediaNavigateResult.BounceBack"))
        assertTrue("SharedMediaSheet must release ExoPlayer", mediaSheetSrc.contains("exo.release()"))
        assertTrue("SharedMediaSheet must destroy WebView", mediaSheetSrc.contains("wv.destroy()"))
        assertTrue("SharedMediaSheet must use OkHttp HEAD probe", mediaSheetSrc.contains(".head()"))
    }

    private fun extractBracedBlock(source: String, anchor: String, startIndex: Int = 0): Pair<String, Int> {
        val anchorIdx = source.indexOf(anchor, startIndex)
        assertTrue("Expected anchor '$anchor' in WorldScreen.kt", anchorIdx >= 0)
        val openBraceIdx = source.indexOf('{', anchorIdx)
        assertTrue("Expected opening brace after '$anchor'", openBraceIdx >= 0)
        var depth = 0
        var i = openBraceIdx
        while (i < source.length) {
            when (source[i]) {
                '{' -> depth++

                '}' -> {
                    depth--
                    if (depth == 0) {
                        return source.substring(anchorIdx, i + 1) to (i + 1)
                    }
                }
            }
            i++
        }
        error("Unclosed brace block starting at '$anchor'")
    }

    @Test
    fun sharedMediaSheetMountsOutsideBottomCenterContainerAndGatesOnZenMode() {
        val worldScreenSrc = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")
        val bottomCenterGate = "if (!zenMode && (isSeated || banner != null || pick != null || dockedViewportHostActive))"

        val (bottomCenterBlock, afterBottomCenterIdx) = extractBracedBlock(worldScreenSrc, bottomCenterGate)
        assertFalse(
            "SharedMediaSheet must not be nested inside the bottom-center container gate",
            bottomCenterBlock.contains("SharedMediaSheet("),
        )
        assertFalse(
            "sharedMediaTarget?.let must not be nested inside the bottom-center container gate",
            bottomCenterBlock.contains("sharedMediaTarget?.let"),
        )

        val minimapIdx = worldScreenSrc.indexOf("WorldMinimapHud(", afterBottomCenterIdx)
        assertTrue("WorldMinimapHud must follow the bottom-center container", minimapIdx > afterBottomCenterIdx)
        val betweenContainerAndMinimap = worldScreenSrc.substring(afterBottomCenterIdx, minimapIdx)

        val (zenGatedMediaBlock, _) = extractBracedBlock(betweenContainerAndMinimap, "if (!zenMode)")
        assertTrue(
            "SharedMediaSheet must be gated on !zenMode outside the bottom-center container",
            zenGatedMediaBlock.contains("sharedMediaTarget?.let") && zenGatedMediaBlock.contains("SharedMediaSheet("),
        )
    }

    @Test
    fun buildHudMenuMediaPickHitComputesTransformedCenterUvFromTextureEntry() {
        val identityFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
        )
        val transformedFace = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2.5f,
            repeatV = 0.5f,
            glow = 0f,
            offsetU = 0.25f,
            offsetV = -0.15f,
            rotation = 0.7f,
        )
        val noTextureObj = SimObject(localId = 100L, fullId = UUID(5, 100))
        val identityObj = SimObject(
            localId = 101L,
            fullId = UUID(5, 101),
            textures = TextureEntry(default = identityFace, faces = emptyMap()),
        )
        val transformedObj = SimObject(
            localId = 102L,
            fullId = UUID(5, 102),
            textures = TextureEntry(default = identityFace, faces = mapOf(2 to transformedFace)),
        )

        val noTexHit = SharedMediaLogic.buildHudMenuMediaPickHit(noTextureObj, faceIndex = 0)
        assertEquals(Vec3(0.5f, 0.5f, 0f), noTexHit.st)
        assertEquals(Vec3(0.5f, 0.5f, 0f), noTexHit.uv)

        val identityHit = SharedMediaLogic.buildHudMenuMediaPickHit(identityObj, faceIndex = 1)
        assertEquals(Vec3(0.5f, 0.5f, 0f), identityHit.st)
        assertEquals(Vec3(0.5f, 0.5f, 0f), identityHit.uv)

        val transformedHit = SharedMediaLogic.buildHudMenuMediaPickHit(transformedObj, faceIndex = 2)
        val expectedUv = HudLayout.stCoords(0.5f, 0.5f, transformedFace)
        assertEquals(2, transformedHit.faceIndex)
        assertEquals(transformedObj.fullId, transformedHit.fullId)
        assertEquals(Vec3(0.5f, 0.5f, 0f), transformedHit.st)
        assertEquals(expectedUv.x, transformedHit.uv.x, 1e-6f)
        assertEquals(expectedUv.y, transformedHit.uv.y, 1e-6f)
        assertEquals(expectedUv.z, transformedHit.uv.z, 1e-6f)
        assertEquals(0.75f, transformedHit.uv.x, 1e-6f)
        assertEquals(0.35f, transformedHit.uv.y, 1e-6f)
    }

    @Test
    fun recoveryClassifierMapsHttpStatusGroupsTimeoutNetworkAndUnsupportedFormat() {
        val auth403 = SharedMediaRecovery.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403)
        assertEquals(SharedMediaStatusKind.FATAL_CANVAS_RECOVERY, auth403.kind)
        assertEquals(SharedMediaRecoveryTarget.EXOPLAYER_RECREATE, auth403.recoveryTarget)
        assertEquals(R.string.world_shared_media_error_video_http_auth, auth403.message.resId)
        assertEquals(listOf(403), auth403.message.formatArgs)
        assertTrue(auth403.isFatalCanvas && auth403.isRetryable && auth403.isError)

        val notFound404 = SharedMediaRecovery.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404)
        assertEquals(R.string.world_shared_media_error_video_http_not_found, notFound404.message.resId)
        assertEquals(listOf(404), notFound404.message.formatArgs)

        val server503 = SharedMediaRecovery.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503)
        assertEquals(R.string.world_shared_media_error_video_http_server, server503.message.resId)
        assertEquals(listOf(503), server503.message.formatArgs)

        val other429 = SharedMediaRecovery.classifyPlaybackError(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 429)
        assertEquals(R.string.world_shared_media_error_video_http_other, other429.message.resId)
        assertEquals(listOf(429), other429.message.formatArgs)

        val timeout = SharedMediaRecovery.classifyPlaybackError(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            null,
        )
        assertEquals(R.string.world_shared_media_error_video_timeout, timeout.message.resId)

        val network = SharedMediaRecovery.classifyPlaybackError(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            null,
        )
        assertEquals(R.string.world_shared_media_error_video_network, network.message.resId)

        val unsupported = SharedMediaRecovery.classifyPlaybackError(
            PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
            null,
        )
        assertEquals(R.string.world_shared_media_error_video_unsupported_format, unsupported.message.resId)

        val generic = SharedMediaRecovery.classifyPlaybackError(PlaybackException.ERROR_CODE_UNSPECIFIED, null)
        assertEquals(R.string.world_shared_media_error_video_generic, generic.message.resId)
    }

    @Test
    fun touchBlockedNoticeKeepsUnknownDistanceDistinctFromZero() {
        val known = SharedMediaRecovery.touchBlockedNotice(2.5f)
        assertEquals(R.string.world_shared_media_error_touch_rlva, known.message.resId)
        assertEquals(listOf<Any>(2.5f), known.message.formatArgs)
        assertEquals(SharedMediaStatusKind.POLICY_NOTICE, known.kind)
        assertFalse(known.isRetryable)

        // A genuinely known zero limit is still shown as zero.
        val zero = SharedMediaRecovery.touchBlockedNotice(0f)
        assertEquals(R.string.world_shared_media_error_touch_rlva, zero.message.resId)
        assertEquals(listOf<Any>(0f), zero.message.formatArgs)

        // Unknown / unusable limits never render as a fabricated 0 m.
        for (unknown in listOf<Float?>(null, Float.NaN, Float.POSITIVE_INFINITY, -1f)) {
            val notice = SharedMediaRecovery.touchBlockedNotice(unknown)
            assertEquals(
                R.string.world_shared_media_error_touch_rlva_unknown_distance,
                notice.message.resId,
            )
            assertTrue(notice.message.formatArgs.isEmpty())
            assertEquals(SharedMediaStatusKind.POLICY_NOTICE, notice.kind)
            assertFalse(notice.isRetryable)
        }
    }

    @Test
    fun recoveryStatusKindsExposeExpectedSeverityAndRetrySemantics() {
        val policy = SharedMediaRecovery.policyNotice(R.string.world_shared_media_error_whitelist_bounce)
        assertTrue(policy.isError)
        assertFalse(policy.isRetryable)
        assertFalse(policy.isFatalCanvas)

        val polite = SharedMediaRecovery.politeInfo(R.string.world_shared_media_status_touched_face, 1)
        assertFalse(polite.isError)
        assertFalse(polite.isRetryable)
        assertFalse(polite.isFatalCanvas)

        val retryableBanner = SharedMediaRecovery.pageLoadError()
        assertTrue(retryableBanner.isError)
        assertTrue(retryableBanner.isRetryable)
        assertFalse(retryableBanner.isFatalCanvas)

        val webCrash = SharedMediaRecovery.webViewCrash()
        assertTrue(webCrash.isError)
        assertTrue(webCrash.isRetryable)
        assertTrue(webCrash.isFatalCanvas)
        assertEquals(SharedMediaRecoveryTarget.WEBVIEW_REMOUNT, webCrash.recoveryTarget)
    }
}
