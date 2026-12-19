package app.linkpoint.viewer

import app.linkpoint.viewer.ui.ActiveWorldTool
import app.linkpoint.viewer.ui.WorldHudOverlayState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit and source-contract tests verifying:
 * - [ViewerHost.switchToSavedAccount] teardown parity with [ViewerHost.logout] via shared
 *   `clearSessionTransientState(userInitiated: Boolean)` helper.
 * - Unexpected `ConnectionState.DISCONNECTED` invokes `clearSessionTransientState(userInitiated = false)`
 *   so incoming voice-call notifications are dismissed without clearing `lastDisconnectNotice`.
 * - `WorldScreen.kt` clears region-scoped overlays on region crossing (without clearing on initial
 *   null-to-first-region login emission), resets all transient overlays on disconnect/logout,
 *   auto-dismisses `captureStatus` after 4 seconds once capture completes, and exposes a 48dp
 *   manual dismiss `IconButton` on `TopCenterBannerKind.CAPTURE_STATUS`.
 */
class SessionTeardownAndWorldLifecycleTest {

    private fun readAppSource(relativePath: String): String {
        val candidates = listOf(
            File("app/src/main/kotlin/$relativePath"),
            File("src/main/kotlin/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $relativePath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun defaultWorldHudOverlayStateClearsAllTransientOverlays() {
        val reset = WorldHudOverlayState()
        assertEquals(ActiveWorldTool.NONE, reset.activeTool)
        assertFalse(reset.hasSelectedPick)
        assertFalse(reset.camControlsExpanded)
        assertFalse(reset.showHoverPopover)
        assertFalse(reset.hudMenuOpen)
        assertFalse(reset.hudEditLayoutMode)
        assertFalse(reset.diagnosticPickMode)
        assertFalse(reset.anyTransientOverlayOpen)
    }

    @Test
    fun switchToSavedAccountHasFullTeardownParityWithLogout() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        val helperStart = hostSrc.indexOf("private fun clearSessionTransientState(userInitiated: Boolean)")
        assertTrue("ViewerHost must define private fun clearSessionTransientState(userInitiated: Boolean)", helperStart >= 0)
        val logoutStart = hostSrc.indexOf("fun logout()", helperStart)
        assertTrue("ViewerHost must define fun logout()", logoutStart > helperStart)
        val helperBody = hostSrc.substring(helperStart, logoutStart)

        assertTrue(
            "clearSessionTransientState must guard userInitiatedLogout and lastDisconnectNotice behind if (userInitiated)",
            listOf(
                "if (userInitiated)",
                "userInitiatedLogout = true",
                "lastDisconnectNotice.value = null",
            ).all { helperBody.contains(it) },
        )
        for (requiredStatement in listOf(
            "activeBeacon.value = null",
            "focusCameraTarget.value = null",
            "paymentTarget.value = null",
            "profileTarget.value = null",
            "imTarget.value = null",
            "pendingInventoryReveal.value = null",
            "abuseReportTarget.value = null",
            "groupTarget.value = null",
            "groupNoticeTarget.value = null",
            "peopleHubTab.value = null",
            "pendingTeleportPrompt.value = null",
            "pendingMapDestination.value = null",
            "pendingChatCommandPrompt.value = null",
            "pendingEepEditorSettingsItem.value = null",
            "pendingOpenEepEditor.value = false",
            "lastCapturedSnapshot.value = null",
            "groupInspectorJob?.cancel()",
            "groupInspectorState.value = null",
            "parcelInspectorJob?.cancel()",
            "parcelInspectorState.value = null",
            "notificationDrawerOpen.value = false",
            "placesDrawerOpen.value = false",
            "clearAccountScopedState()",
            "pendingMapRegionQuery.value = null",
            "notificationPresentation.reset()",
            "backgroundNotifications.cancelAllBackgroundNotifications()",
            "chatTranslationController.resetSessionState()",
            "mcpPolicy.resetSessionState(",
            "mcpApprovalNotifications.cancelForSessionReset()",
            "VoiceCallNotifications.dismissIncomingCall(app)",
            "subViews.reset()",
        )) {
            assertTrue(
                "clearSessionTransientState must execute `$requiredStatement`",
                helperBody.contains(requiredStatement),
            )
        }

        val logoutEnd = hostSrc.indexOf("fun openPaymentModal(", logoutStart)
        val logoutBody = hostSrc.substring(logoutStart, logoutEnd)
        assertTrue(
            "logout() must invoke clearSessionTransientState(userInitiated = true)",
            logoutBody.contains("clearSessionTransientState(userInitiated = true)"),
        )

        val switchStart = hostSrc.indexOf("fun switchToSavedAccount(profile: SavedAccountProfile)")
        assertTrue("ViewerHost must define fun switchToSavedAccount", switchStart >= 0)
        val switchEnd = hostSrc.indexOf("fun dismissUnpackProgress()", switchStart)
        val switchBody = hostSrc.substring(switchStart, switchEnd)
        assertTrue(
            "switchToSavedAccount() must invoke clearSessionTransientState(userInitiated = true)",
            switchBody.contains("clearSessionTransientState(userInitiated = true)"),
        )
        assertTrue(
            "switchToSavedAccount() must call clearSessionTransientState(userInitiated = true) before session.logout()",
            switchBody.indexOf("clearSessionTransientState(userInitiated = true)") <
                switchBody.indexOf("session.logout()"),
        )
    }

    @Test
    fun unexpectedDisconnectDismissesIncomingVoiceCallWhilePreservingDisconnectNotice() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        val disconnectedStart = hostSrc.indexOf("if (st == ConnectionState.DISCONNECTED) {")
        assertTrue("ViewerHost must handle ConnectionState.DISCONNECTED", disconnectedStart >= 0)
        val disconnectedEnd = hostSrc.indexOf("wasConnected = false", disconnectedStart)
        val disconnectedBody = hostSrc.substring(disconnectedStart, disconnectedEnd)

        for (requiredStatement in listOf(
            "VoiceCallNotifications.dismissIncomingCall(app)",
            "mcpPolicy.resetSessionState(",
            "mcpApprovalNotifications.cancelForSessionReset()",
        )) {
            assertTrue(
                "ConnectionState.DISCONNECTED handler must invoke `$requiredStatement`",
                disconnectedBody.contains(requiredStatement),
            )
        }
        assertFalse(
            "ConnectionState.DISCONNECTED handler must not clear lastDisconnectNotice directly",
            disconnectedBody.contains("lastDisconnectNotice.value = null"),
        )
        assertTrue(
            "Unexpected disconnect notice guard must remain gated on !userInitiatedLogout",
            hostSrc.contains("if (!userInitiatedLogout) {\n                            lastDisconnectNotice.value = DisconnectNotice("),
        )
    }

    @Test
    fun worldScreenClearsRegionOverlaysOnRegionChangeAndAllTransientOverlaysOnDisconnect() {
        val worldSrc = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue(
            "WorldScreen must collect host.session.region",
            worldSrc.contains("host.session.region.collectAsState()"),
        )
        assertTrue(
            "WorldScreen must key region-crossing LaunchedEffect on regionId and handle",
            worldSrc.contains("LaunchedEffect(currentRegion?.regionId, currentRegion?.handle)"),
        )

        val regionEffectStart = worldSrc.indexOf("LaunchedEffect(currentRegion?.regionId, currentRegion?.handle)")
        val disconnectEffectStart = worldSrc.indexOf("LaunchedEffect(connectionState)", regionEffectStart)
        val regionEffectBody = worldSrc.substring(regionEffectStart, disconnectEffectStart)

        assertTrue(
            "Region-crossing effect must ignore initial null-to-first-region emission",
            regionEffectBody.contains("previous != null"),
        )
        for (reset in listOf(
            "selectedPick = null",
            "sharedMediaTarget = null",
            "buildStudioTarget = null",
            "buildMultiSelectMode = false",
            "buildMultiSelectedIds = emptyList()",
            "quickTouchBanner = null",
            "activeTool == ActiveWorldTool.BUILD_STUDIO",
        )) {
            assertTrue("Region-crossing effect must clear `$reset`", regionEffectBody.contains(reset))
        }

        val captureEffectStart = worldSrc.indexOf("LaunchedEffect(captureStatus, capturingPhoto, capturing360)", disconnectEffectStart)
        assertTrue("WorldScreen must define captureStatus auto-dismiss LaunchedEffect", captureEffectStart > disconnectEffectStart)
        val disconnectEffectBody = worldSrc.substring(disconnectEffectStart, captureEffectStart)

        for (reset in listOf(
            "ConnectionState.DISCONNECTED || connectionState == ConnectionState.LOGGING_OUT",
            "applyOverlayState(WorldHudOverlayState(), nextPick = null)",
            "buildStudioTarget = null",
            "buildMultiSelectMode = false",
            "buildMultiSelectedIds = emptyList()",
            "sharedMediaTarget = null",
            "quickTouchBanner = null",
            "hudPanExpanded = false",
            "showSnapshotPreview = false",
            "snapshotPreviewBitmap = null",
            "captureStatus = null",
            "movementPadRevealed = false",
        )) {
            assertTrue("Disconnect/logout effect must reset `$reset`", disconnectEffectBody.contains(reset))
        }
    }

    @Test
    fun worldScreenCaptureStatusAutoDismissesAfterFourSecondsAndSupportsManualDismiss() {
        val worldSrc = readAppSource("app/linkpoint/viewer/ui/WorldScreen.kt")

        val captureEffectStart = worldSrc.indexOf("LaunchedEffect(captureStatus, capturingPhoto, capturing360)")
        val rlvaEffectStart = worldSrc.indexOf("LaunchedEffect(rlvaEnabled, rlvaRestrictions)", captureEffectStart)
        val captureEffectBody = worldSrc.substring(captureEffectStart, rlvaEffectStart)

        assertTrue(
            "Capture status auto-dismiss must guard on !captureStatus.isNullOrBlank() && !capturingPhoto && !capturing360",
            captureEffectBody.contains("!captureStatus.isNullOrBlank() && !capturingPhoto && !capturing360"),
        )
        assertTrue(
            "Capture status auto-dismiss must wait 4 seconds before clearing",
            captureEffectBody.contains("delay(4_000L)") && captureEffectBody.contains("captureStatus = null"),
        )

        val bannerStart = worldSrc.indexOf("TopCenterBannerKind.CAPTURE_STATUS ->")
        val bannerEnd = worldSrc.indexOf("Slot 4 (Bottom Thumb-Zone)", bannerStart)
        val bannerBody = worldSrc.substring(bannerStart, bannerEnd)

        assertTrue(
            "CAPTURE_STATUS banner must include an IconButton that clears captureStatus when capture is not in progress",
            listOf(
                "if (!captureInProgress)",
                "IconButton(",
                "onClick = { captureStatus = null }",
            ).all { bannerBody.contains(it) },
        )
        assertTrue(
            "CAPTURE_STATUS dismiss IconButton must have at least a 48dp by 48dp touch target",
            bannerBody.contains(".defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)"),
        )
        assertTrue(
            "CAPTURE_STATUS dismiss IconButton must expose world_capture_status_dismiss_button testTag",
            bannerBody.contains(".testTag(\"world_capture_status_dismiss_button\")"),
        )
    }

    @Test
    fun deleteCustomGridSwitchesActiveCacheToAgniBeforeClearingDirectory() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        assertTrue(
            "ViewerHost must declare gridCacheMutex = Mutex() to serialize cache transitions",
            hostSrc.contains("private val gridCacheMutex = Mutex()"),
        )

        val deleteStart = hostSrc.indexOf("fun deleteCustomGrid(key: String)")
        assertTrue("ViewerHost must define fun deleteCustomGrid(key: String)", deleteStart >= 0)
        val deleteEnd = hostSrc.indexOf("fun setActiveBeacon(", deleteStart)
        assertTrue("Could not locate end of deleteCustomGrid", deleteEnd > deleteStart)
        val deleteBody = hostSrc.substring(deleteStart, deleteEnd)

        assertTrue(
            "deleteCustomGrid must serialize cache transitions with gridCacheMutex.withLock",
            deleteBody.contains("gridCacheMutex.withLock"),
        )
        for (activeCheck in listOf(
            "removedCacheKey == caches.activeGridKey()",
            "removedCacheKey == activeGridCacheKey.value",
            "removedCacheKey == prefs.activeGridCacheKey",
        )) {
            assertTrue(
                "deleteCustomGrid must check `$activeCheck` before deleting",
                deleteBody.contains(activeCheck),
            )
        }

        val switchIdx = deleteBody.indexOf("switchActiveGridCacheLocked(Grid.AGNI)")
        val clearIdx = deleteBody.indexOf("caches.clearGrid(removedCacheKey)")
        val overviewIdx = deleteBody.indexOf("cacheOverview.value = caches.overview()")
        assertTrue("deleteCustomGrid must switch active cache to Grid.AGNI", switchIdx >= 0)
        assertTrue("deleteCustomGrid must call caches.clearGrid(removedCacheKey)", clearIdx > switchIdx)
        assertTrue("deleteCustomGrid must refresh cacheOverview after clearing", overviewIdx > clearIdx)
    }

    @Test
    fun enterWorldSynchronizesGridCacheWithoutTouchingSecondLifeSessionState() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")

        val enterWorldStart = hostSrc.indexOf("fun enterWorld(grid: Grid, displayName: String)")
        assertTrue("ViewerHost must define fun enterWorld(grid: Grid, displayName: String)", enterWorldStart >= 0)
        val leaveWorldStart = hostSrc.indexOf("fun leaveWorld()", enterWorldStart)
        assertTrue("ViewerHost must define fun leaveWorld()", leaveWorldStart > enterWorldStart)
        val enterWorldBody = hostSrc.substring(enterWorldStart, leaveWorldStart)

        assertTrue(
            "enterWorld must switch active grid cache with updateLindenSession = false",
            enterWorldBody.contains("switchActiveGridCache(grid, updateLindenSession = false)"),
        )
        for (forbiddenSlTouch in listOf(
            "session.setActiveGrid",
            "session.connect",
            "savedAccounts",
            "savePassword",
            "loginUi",
        )) {
            assertFalse(
                "enterWorld must preserve Worlds TPV isolation and not touch `$forbiddenSlTouch`",
                enterWorldBody.contains(forbiddenSlTouch),
            )
        }

        val switchStart = hostSrc.indexOf("internal suspend fun switchActiveGridCache(")
        assertTrue("ViewerHost must define switchActiveGridCache", switchStart >= 0)
        val clearMemStart = hostSrc.indexOf("private fun clearInMemoryAssetCaches(", switchStart)
        assertTrue("Could not locate clearInMemoryAssetCaches after switchActiveGridCache", clearMemStart > switchStart)
        val switchBody = hostSrc.substring(switchStart, clearMemStart)

        assertTrue(
            "switchActiveGridCache must serialize transitions with gridCacheMutex.withLock",
            switchBody.contains("gridCacheMutex.withLock"),
        )
        assertTrue(
            "switchActiveGridCache must default updateLindenSession to grid.kind != DestinationKind.LINKPOINT_WORLD",
            switchBody.contains("updateLindenSession: Boolean = grid.kind != DestinationKind.LINKPOINT_WORLD"),
        )
        assertTrue(
            "switchActiveGridCacheLocked must guard session.setActiveGrid(grid) behind if (updateLindenSession)",
            switchBody.contains("if (updateLindenSession) {\n            session.setActiveGrid(grid)\n        }"),
        )
        for (requiredSync in listOf(
            "backgroundCache.resetPendingWrites()",
            "chatTranslationController.resetSessionState()",
            "mcpPolicy.resetSessionState(reason = \"grid_switch\", clearAuditLog = true)",
            "mcpApprovalNotifications.cancelForSessionReset()",
            "clearInMemoryAssetCaches(clearStagedSoundFiles = false)",
            "caches.switchGrid(targetKey)",
            "soundController.switchCacheDirectory(",
            "streamingCache.reconfigure(",
            "prefs.activeGridCacheKey = targetKey",
            "activeGridCacheKey.value = targetKey",
            "activeGridDisplayLabel.value = grid.label",
            "cacheOverview.value = caches.overview()",
        )) {
            assertTrue(
                "switchActiveGridCacheLocked must execute `$requiredSync`",
                switchBody.contains(requiredSync),
            )
        }
    }

    private fun sliceBetween(source: String, startMarker: String, endMarker: String): String {
        val start = source.indexOf(startMarker)
        assertTrue("Expected `$startMarker` in source", start >= 0)
        val end = source.indexOf(endMarker, start)
        assertTrue("Expected `$endMarker` after `$startMarker` in source", end > start)
        return source.substring(start, end)
    }

    @Test
    fun assetCacheClearsInvokeLandmarkAssetCacheClear() {
        val hostSrc = readAppSource("app/linkpoint/viewer/ViewerHost.kt")
        val blocks = listOf(
            "clearInMemoryAssetCaches" to sliceBetween(
                hostSrc,
                "private fun clearInMemoryAssetCaches(",
                "fun setCacheLocationExternal(",
            ),
            "clearCacheBucket(CacheBucket.MESHES_ASSETS)" to sliceBetween(
                hostSrc,
                "CacheBucket.MESHES_ASSETS ->",
                "CacheBucket.GLTF_ASSETS ->",
            ),
        )
        for ((label, body) in blocks) {
            assertTrue(
                "$label must invoke session.clearLandmarkAssetCache()",
                body.contains("session.clearLandmarkAssetCache()"),
            )
        }
    }
}
