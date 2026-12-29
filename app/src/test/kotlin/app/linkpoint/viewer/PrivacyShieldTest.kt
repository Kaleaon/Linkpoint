package app.linkpoint.viewer

import android.os.Build
import android.service.quicksettings.Tile
import app.linkpoint.core.model.ChatEntry
import app.linkpoint.core.model.ChatKind
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.audio.UiSoundEffect
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.data.PrefsKeyRegistry
import app.linkpoint.viewer.tiles.handlePrivacyShieldTileClick
import app.linkpoint.viewer.tiles.mapPrivacyShieldTileState
import app.linkpoint.viewer.ui.formatNearbyChatToastPreview
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
class PrivacyShieldTest {

    @Test
    fun manualAndRecordingStatesCombineAndRestoreWithoutMutatingSavedPrefs() {
        var persistedManual = false
        var savedShowHoverText = true
        var savedShowAvatarNameplates = true
        val stateChanges = mutableListOf<PrivacyShieldState>()

        val controller = PrivacyShieldController(
            initialManualEnabled = persistedManual,
            persistManualEnabled = { persistedManual = it },
            onStateChanged = { stateChanges += it },
        )

        assertFalse(controller.state.value.isActive)
        assertTrue(controller.state.value.effectiveShowHoverText(savedShowHoverText))
        assertTrue(
            controller.state.value.effectiveShowAvatarNameplates(
                savedShowAvatarNameplates = savedShowAvatarNameplates,
                rlvaAllowsNames = true,
            ),
        )

        // Screen recording starts -> auto-activates without mutating persisted manual or label prefs.
        controller.onScreenRecordingStateChanged(true)
        assertTrue(controller.state.value.isActive)
        assertTrue(controller.state.value.screenRecordingActive)
        assertFalse(controller.state.value.manualEnabled)
        assertFalse(persistedManual)
        assertTrue(savedShowHoverText)
        assertTrue(savedShowAvatarNameplates)
        assertFalse(controller.state.value.effectiveShowHoverText(savedShowHoverText))
        assertFalse(
            controller.state.value.effectiveShowAvatarNameplates(
                savedShowAvatarNameplates = savedShowAvatarNameplates,
                rlvaAllowsNames = true,
            ),
        )

        // Screen recording stops -> restores prior manual=false state and label visibility.
        controller.onScreenRecordingStateChanged(false)
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.effectiveShowHoverText(savedShowHoverText))
        assertTrue(
            controller.state.value.effectiveShowAvatarNameplates(
                savedShowAvatarNameplates = savedShowAvatarNameplates,
                rlvaAllowsNames = true,
            ),
        )

        // Manual toggle persists and survives recording stop.
        controller.setManualEnabled(true)
        assertTrue(persistedManual)
        assertTrue(controller.state.value.isActive)
        controller.onScreenRecordingStateChanged(true)
        controller.onScreenRecordingStateChanged(false)
        assertTrue(controller.state.value.isActive)
        assertTrue(controller.state.value.manualEnabled)
        assertEquals(5, stateChanges.size)
    }

    @Test
    fun rlvaPrecedenceEnforcedWhenPrivacyShieldIsInactive() {
        val shieldOff = PrivacyShieldState(manualEnabled = false, screenRecordingActive = false)
        assertTrue(shieldOff.effectiveHideLocation(rlvaHidesLocation = true))
        assertFalse(shieldOff.effectiveHideLocation(rlvaHidesLocation = false))
        assertFalse(
            shieldOff.effectiveShowAvatarNameplates(
                savedShowAvatarNameplates = true,
                rlvaAllowsNames = false,
            ),
        )

        val shieldOn = PrivacyShieldState(manualEnabled = true, screenRecordingActive = false)
        assertTrue(shieldOn.effectiveHideLocation(rlvaHidesLocation = false))
        assertFalse(
            shieldOn.effectiveShowAvatarNameplates(
                savedShowAvatarNameplates = true,
                rlvaAllowsNames = true,
            ),
        )
    }

    @Test
    fun balanceMaskingAndNearbyChatRedactionReflectShieldState() {
        val shieldOff = PrivacyShieldState(manualEnabled = false)
        val shieldOn = PrivacyShieldState(manualEnabled = true)

        assertEquals("L$ 4,250", shieldOff.formatBalance(4250, "L$ ••••", java.util.Locale.US))
        assertEquals("L$ 4.250", shieldOff.formatBalance(4250, "L$ ••••", java.util.Locale.GERMANY))
        val arabicLocale = java.util.Locale.forLanguageTag("ar-EG")
        val arabicBalance = shieldOff.formatBalance(4250, "L$ ••••", arabicLocale)
        assertTrue(
            "Arabic RTL balance should be wrapped in Unicode LRI/PDI isolation: $arabicBalance",
            arabicBalance.startsWith("\u2066") && arabicBalance.endsWith("\u2069"),
        )
        assertTrue(
            "Arabic RTL balance should preserve L$ token and grouped digits: $arabicBalance",
            arabicBalance.contains("L$ "),
        )
        val arabicNullBalance = shieldOff.formatBalance(null, "L$ ••••", arabicLocale)
        assertEquals("\u2066L$ —\u2069", arabicNullBalance)
        assertEquals("L$ —", shieldOff.formatBalance(null, "L$ ••••", java.util.Locale.US))
        assertEquals("L$ ••••", shieldOn.formatBalance(4250, "L$ ••••", java.util.Locale.US))
        assertEquals("L$ ••••", shieldOn.formatBalance(null, "L$ ••••", java.util.Locale.US))

        val entry = ChatEntry(
            id = 42L,
            kind = ChatKind.LOCAL,
            fromName = "Alice Resident",
            fromId = UUID.randomUUID(),
            text = "Meet me at my secret skybox",
            timestampMs = 1_000L,
            outgoing = false,
        )
        val (plainSender, plainBody) = formatNearbyChatToastPreview(
            entry = entry,
            translatedBody = null,
            privacyShieldActive = false,
            redactedSender = "Private chat",
            redactedBody = "Message hidden",
        )
        assertTrue(plainSender.contains("Alice"))
        assertEquals("Meet me at my secret skybox", plainBody)

        val (redactedSender, redactedBody) = formatNearbyChatToastPreview(
            entry = entry,
            translatedBody = null,
            privacyShieldActive = true,
            redactedSender = "Private chat",
            redactedBody = "Message hidden",
        )
        assertEquals("Private chat", redactedSender)
        assertEquals("Message hidden", redactedBody)
    }

    @Test
    fun screenshotNoticeOnlyAppearsWhenShieldIsInactiveAndClearsOnEnableOrDismiss() {
        val controller = PrivacyShieldController(
            initialManualEnabled = false,
            persistManualEnabled = {},
        )

        controller.onScreenCaptured()
        assertTrue(controller.state.value.screenshotNoticeVisible)

        controller.dismissScreenshotNotice()
        assertFalse(controller.state.value.screenshotNoticeVisible)

        controller.onScreenCaptured()
        assertTrue(controller.state.value.screenshotNoticeVisible)
        controller.setManualEnabled(true)
        assertFalse(controller.state.value.screenshotNoticeVisible)

        // Screenshot while shield is already active should not show the reminder banner.
        controller.onScreenCaptured()
        assertFalse(controller.state.value.screenshotNoticeVisible)
    }

    @Test
    fun apiLevelGuardsMaintainMinSdk29Compatibility() {
        assertFalse(ScreenCaptureProtectionBridge.isScreenCaptureDetectionSupported(Build.VERSION_CODES.Q))
        assertFalse(ScreenCaptureProtectionBridge.isScreenCaptureDetectionSupported(Build.VERSION_CODES.TIRAMISU))
        assertTrue(ScreenCaptureProtectionBridge.isScreenCaptureDetectionSupported(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
        assertTrue(ScreenCaptureProtectionBridge.isScreenCaptureDetectionSupported(Build.VERSION_CODES.VANILLA_ICE_CREAM))

        assertFalse(ScreenCaptureProtectionBridge.isScreenRecordingDetectionSupported(Build.VERSION_CODES.Q))
        assertFalse(ScreenCaptureProtectionBridge.isScreenRecordingDetectionSupported(Build.VERSION_CODES.UPSIDE_DOWN_CAKE))
        assertTrue(ScreenCaptureProtectionBridge.isScreenRecordingDetectionSupported(Build.VERSION_CODES.VANILLA_ICE_CREAM))

        assertTrue(
            ScreenCaptureProtectionBridge.isScreenRecordingVisibleState(
                ScreenCaptureProtectionBridge.SCREEN_RECORDING_STATE_VISIBLE_COMPAT,
            ),
        )
        assertFalse(
            ScreenCaptureProtectionBridge.isScreenRecordingVisibleState(
                ScreenCaptureProtectionBridge.SCREEN_RECORDING_STATE_NOT_VISIBLE_COMPAT,
            ),
        )
    }

    @Test
    fun foregroundAlertRouterSuppressesPaymentAndImChimesWhilePrivacyShieldIsActive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val routerScope = TestScope(dispatcher)
        val chatFlow = MutableStateFlow<List<ChatEntry>>(emptyList())
        val paymentFlow = MutableStateFlow<List<PaymentNotice>>(emptyList())
        val playedEffects = mutableListOf<UiSoundEffect>()
        var privacyActive = true

        val router = ForegroundAlertRouter(
            scope = routerScope,
            chat = chatFlow,
            groupChat = MutableStateFlow(emptyMap()),
            conferenceChat = MutableStateFlow(emptyMap()),
            offers = MutableStateFlow(emptyList()),
            dialogs = MutableStateFlow(emptyList()),
            scriptPermissions = MutableStateFlow(emptyList()),
            paymentNotices = paymentFlow,
            groupNotices = MutableStateFlow(emptyList()),
            playSound = { effect, _, _, _, _ -> playedEffects += effect },
            isPrivacyShieldActive = { privacyActive },
        )
        router.start()
        routerScope.advanceUntilIdle()

        // While Privacy Shield is active, IM and payment chimes are suppressed.
        chatFlow.value = listOf(
            ChatEntry(
                id = 1L,
                kind = ChatKind.IM,
                fromName = "Bob",
                fromId = UUID.randomUUID(),
                text = "Secret IM",
                timestampMs = 1_000L,
                outgoing = false,
            ),
        )
        paymentFlow.value = listOf(
            PaymentNotice(
                id = 1L,
                direction = PaymentDirection.INCOMING,
                status = PaymentStatus.RECEIVED,
                amount = 500,
                targetName = "Bob",
                targetId = UUID.randomUUID(),
                isResident = true,
                description = "Bob paid you L$500",
                timestampMs = 1_000L,
            ),
        )
        routerScope.advanceUntilIdle()
        assertTrue("Expected IM and payment chimes to be suppressed, got $playedEffects", playedEffects.isEmpty())

        // Once Privacy Shield is disabled, new IM and payment chimes resume normally.
        privacyActive = false
        chatFlow.value = chatFlow.value + ChatEntry(
            id = 2L,
            kind = ChatKind.IM,
            fromName = "Bob",
            fromId = UUID.randomUUID(),
            text = "Visible IM",
            timestampMs = 2_000L,
            outgoing = false,
        )
        paymentFlow.value = paymentFlow.value + PaymentNotice(
            id = 2L,
            direction = PaymentDirection.INCOMING,
            status = PaymentStatus.RECEIVED,
            amount = 250,
            targetName = "Bob",
            targetId = UUID.randomUUID(),
            isResident = true,
            description = "Bob paid you L$250",
            timestampMs = 2_000L,
        )
        routerScope.advanceUntilIdle()
        assertTrue(UiSoundEffect.IM_RECEIVED in playedEffects)
        assertTrue(UiSoundEffect.PAYMENT in playedEffects)
    }

    @Test
    fun notificationPresentationCoordinatorRedactsToastsAndSuppressesSoundWhenShieldActive() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordScope = TestScope(dispatcher)
        val sounded = mutableListOf<NotificationRecord>()
        var privacyActive = true

        val coordinator = NotificationPresentationCoordinator(
            scope = coordScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { sounded += it },
            onMarkNotificationRead = {},
            clockMs = { 10_000L },
            isPrivacyShieldActive = { privacyActive },
        )

        val secretRecord = NotificationRecord(
            id = "notice-1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.GROUP_NOTICE,
            title = "Secret Group Announcement",
            subtitle = "VIP Club",
            body = "Meet at private sim coordinates 128, 128",
            senderName = "Alice Resident",
            senderId = UUID.randomUUID().toString(),
            timestampMs = 10_000L,
        )
        coordinator.onLiveNotification(secretRecord)

        val toasts = coordinator.activeAlertToasts.value
        assertEquals(1, toasts.size)
        val toast = toasts.single()
        assertEquals(PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_TITLE, toast.title)
        assertEquals("", toast.subtitle)
        assertEquals(PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_BODY, toast.body)
        assertNull(toast.senderName)
        assertNull(toast.senderId)
        assertTrue("Expected toast sound to be suppressed under Privacy Shield", sounded.isEmpty())

        val friendPresenceRecord = NotificationRecord(
            id = "friend-1",
            category = NotificationCategory.ALERTS,
            kind = NotificationKind.FRIEND_PRESENCE,
            title = "Alice Resident is online",
            subtitle = "Friend",
            body = "Alice Resident signed in",
            senderName = "Alice Resident",
            senderId = UUID.randomUUID().toString(),
            timestampMs = 10_500L,
        )
        coordinator.onLiveNotification(friendPresenceRecord)

        val friendToast = coordinator.activeAlertToasts.value.last()
        assertEquals(PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_TITLE, friendToast.title)
        assertEquals("", friendToast.subtitle)
        assertEquals(PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_BODY, friendToast.body)
        assertNull(friendToast.senderName)
        assertNull(friendToast.senderId)
        assertTrue("Expected friend presence toast sound to be suppressed under Privacy Shield", sounded.isEmpty())
    }

    @Test
    fun shouldSuppressAlertSoundCoversPaymentImKeywordAlertAndGroupNotice() {
        assertTrue(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.PAYMENT, privacyShieldActive = true))
        assertTrue(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.IM_RECEIVED, privacyShieldActive = true))
        assertTrue(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.KEYWORD_ALERT, privacyShieldActive = true))
        assertTrue(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.GROUP_NOTICE, privacyShieldActive = true))

        assertFalse(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.PAYMENT, privacyShieldActive = false))
        assertFalse(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.IM_RECEIVED, privacyShieldActive = false))
        assertFalse(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.KEYWORD_ALERT, privacyShieldActive = false))
        assertFalse(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.GROUP_NOTICE, privacyShieldActive = false))
        assertFalse(PrivacyShieldPolicy.shouldSuppressAlertSound(UiSoundEffect.ALERT, privacyShieldActive = true))
    }

    @Test
    fun enqueueAlertToastSnapshotsPrivacyShieldOncePerToast() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val coordScope = TestScope(dispatcher)
        val sounded = mutableListOf<NotificationRecord>()
        var privacyChecks = 0

        val coordinator = NotificationPresentationCoordinator(
            scope = coordScope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { sounded += it },
            onMarkNotificationRead = {},
            clockMs = { 10_000L },
            isPrivacyShieldActive = {
                privacyChecks += 1
                privacyChecks == 1
            },
        )

        coordinator.onLiveNotification(
            NotificationRecord(
                id = "snapshot-1",
                category = NotificationCategory.ALERTS,
                kind = NotificationKind.SIMULATOR_ALERT,
                title = "Private alert",
                body = "Sensitive body",
                timestampMs = 10_000L,
            ),
        )

        assertEquals(1, privacyChecks)
        val toast = coordinator.activeAlertToasts.value.single()
        assertEquals(PrivacyShieldPolicy.DEFAULT_REDACTED_NOTIFICATION_TITLE, toast.title)
        assertTrue("Sound suppression must match the same privacy snapshot as toast redaction", sounded.isEmpty())
    }

    @Test
    fun quickSettingsTileMapsStatesAndTogglesManualShield() {
        val inactiveTile = mapPrivacyShieldTileState(PrivacyShieldState())
        assertEquals(Tile.STATE_INACTIVE, inactiveTile.state)
        assertEquals(R.string.qs_tile_privacy_shield_off, inactiveTile.subtitleRes)

        val manualTile = mapPrivacyShieldTileState(PrivacyShieldState(manualEnabled = true))
        assertEquals(Tile.STATE_ACTIVE, manualTile.state)
        assertEquals(R.string.qs_tile_privacy_shield_on, manualTile.subtitleRes)

        val recordingTile = mapPrivacyShieldTileState(PrivacyShieldState(screenRecordingActive = true))
        assertEquals(Tile.STATE_ACTIVE, recordingTile.state)
        assertEquals(R.string.qs_tile_privacy_shield_recording, recordingTile.subtitleRes)

        var applied: Boolean? = null
        val toggled = handlePrivacyShieldTileClick(PrivacyShieldState(manualEnabled = false)) {
            applied = it
        }
        assertEquals(true, applied)
        assertTrue(toggled.manualEnabled)
        assertTrue(toggled.isActive)

        // While screen recording is active, tapping the Quick Settings tile is a no-op so
        // manualEnabled is not flipped and persisted behind the scenes.
        var recordingClickInvoked = false
        val recordingState = PrivacyShieldState(manualEnabled = false, screenRecordingActive = true)
        val afterRecordingTap = handlePrivacyShieldTileClick(recordingState) {
            recordingClickInvoked = true
        }
        assertFalse(recordingClickInvoked)
        assertEquals(recordingState, afterRecordingTap)
        assertFalse(afterRecordingTap.manualEnabled)
        assertTrue(afterRecordingTap.screenRecordingActive)
        assertTrue(afterRecordingTap.isActive)
    }

    @Test
    fun perWindowRecordingTokensKeepShieldActiveAcrossMainStopAndMultipleBubbles() {
        val stateChanges = mutableListOf<PrivacyShieldState>()
        val controller = PrivacyShieldController(
            initialManualEnabled = false,
            persistManualEnabled = {},
            onStateChanged = { stateChanges += it },
        )
        val mainToken = Any()
        val bubbleOneToken = Any()
        val bubbleTwoToken = Any()

        // MainActivity starts recording -> shield activates once.
        controller.onScreenRecordingStateChanged(mainToken, true)
        assertTrue(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.isActive)
        assertEquals(1, stateChanges.size)

        // Bubble 1 and Bubble 2 also report recording -> no redundant state emissions.
        controller.onScreenRecordingStateChanged(bubbleOneToken, true)
        controller.onScreenRecordingStateChanged(bubbleTwoToken, true)
        assertTrue(controller.state.value.screenRecordingActive)
        assertEquals(1, stateChanges.size)

        // MainActivity stops and unregisters its bridge -> protection stays active for open bubbles.
        controller.onScreenRecordingStateChanged(mainToken, false)
        assertTrue(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.isActive)
        assertEquals(1, stateChanges.size)

        // Closing Bubble 1 keeps protection active while Bubble 2 remains visible.
        controller.onScreenRecordingStateChanged(bubbleOneToken, false)
        assertTrue(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.isActive)
        assertEquals(1, stateChanges.size)

        // Closing the last active window clears automatic recording protection.
        controller.onScreenRecordingStateChanged(bubbleTwoToken, false)
        assertFalse(controller.state.value.screenRecordingActive)
        assertFalse(controller.state.value.isActive)
        assertEquals(2, stateChanges.size)

        // Removing an already-removed or unknown token is a no-op.
        controller.onScreenRecordingStateChanged(bubbleTwoToken, false)
        controller.onScreenRecordingStateChanged(Any(), false)
        assertFalse(controller.state.value.screenRecordingActive)
        assertEquals(2, stateChanges.size)
    }

    @Test
    fun lastWindowStopRestoresManualPrivacyShieldPreference() {
        var persistedManual = true
        val controller = PrivacyShieldController(
            initialManualEnabled = persistedManual,
            persistManualEnabled = { persistedManual = it },
        )
        val mainToken = Any()
        val bubbleToken = Any()

        controller.onScreenRecordingStateChanged(mainToken, true)
        controller.onScreenRecordingStateChanged(bubbleToken, true)
        controller.onScreenRecordingStateChanged(mainToken, false)
        assertTrue(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.isActive)

        // Last window stops recording -> manualEnabled stays true and shield remains active.
        controller.onScreenRecordingStateChanged(bubbleToken, false)
        assertFalse(controller.state.value.screenRecordingActive)
        assertTrue(controller.state.value.manualEnabled)
        assertTrue(controller.state.value.isActive)
        assertTrue(persistedManual)
    }

    @Test
    fun screenshotNoticeIsSuppressedWhileBubbleRecordingRemainsActive() {
        val controller = PrivacyShieldController(
            initialManualEnabled = false,
            persistManualEnabled = {},
        )
        val mainToken = Any()
        val bubbleToken = Any()

        // Screenshot while inactive shows the reminder banner.
        controller.onScreenCaptured()
        assertTrue(controller.state.value.screenshotNoticeVisible)

        // Bubble reporting active recording clears any pending screenshot banner.
        controller.onScreenRecordingStateChanged(bubbleToken, true)
        assertTrue(controller.state.value.screenRecordingActive)
        assertFalse(controller.state.value.screenshotNoticeVisible)

        // MainActivity stopping does not clear bubble recording, so screenshots stay suppressed.
        controller.onScreenRecordingStateChanged(mainToken, true)
        controller.onScreenRecordingStateChanged(mainToken, false)
        controller.onScreenCaptured()
        assertTrue(controller.state.value.screenRecordingActive)
        assertFalse(controller.state.value.screenshotNoticeVisible)

        // Once the bubble stops recording, a new screenshot surfaces the notice again.
        controller.onScreenRecordingStateChanged(bubbleToken, false)
        assertFalse(controller.state.value.screenRecordingActive)
        controller.onScreenCaptured()
        assertTrue(controller.state.value.screenshotNoticeVisible)
    }

    @Test
    fun privacyShieldManualPrefKeyIsAllowlistedInPrefsKeyRegistry() {
        assertFalse(PrefsKeyRegistry.isExcludedKey(Prefs.KEY_PRIVACY_SHIELD_MANUAL_ENABLED))
        assertNotNull(PrefsKeyRegistry.resolve(Prefs.KEY_PRIVACY_SHIELD_MANUAL_ENABLED))
    }

    @Test
    fun headerPillTapDisablesManualShieldOnlyWhenScreenRecordingIsInactive() {
        var disableCalls = 0

        // Inactive shield -> no-op.
        assertEquals(
            PrivacyShieldPolicy.HeaderTapOutcome.NO_OP,
            PrivacyShieldPolicy.handleHeaderPillTap(PrivacyShieldState()) {
                disableCalls += 1
            },
        )
        assertEquals(0, disableCalls)

        // Manual shield without screen recording -> disables manual shield.
        assertEquals(
            PrivacyShieldPolicy.HeaderTapOutcome.DISABLED_MANUAL,
            PrivacyShieldPolicy.handleHeaderPillTap(
                PrivacyShieldState(manualEnabled = true, screenRecordingActive = false),
            ) {
                disableCalls += 1
            },
        )
        assertEquals(1, disableCalls)

        // Automatic screen recording protection -> stays active, shows notice, does not disable.
        assertEquals(
            PrivacyShieldPolicy.HeaderTapOutcome.SHOW_RECORDING_LOCKED_NOTICE,
            PrivacyShieldPolicy.handleHeaderPillTap(
                PrivacyShieldState(manualEnabled = false, screenRecordingActive = true),
            ) {
                disableCalls += 1
            },
        )
        assertEquals(1, disableCalls)

        // Both manual and screen recording active -> keeps manual untouched while recording is active.
        assertEquals(
            PrivacyShieldPolicy.HeaderTapOutcome.SHOW_RECORDING_LOCKED_NOTICE,
            PrivacyShieldPolicy.handleHeaderPillTap(
                PrivacyShieldState(manualEnabled = true, screenRecordingActive = true),
            ) {
                disableCalls += 1
            },
        )
        assertEquals(1, disableCalls)
    }
}
