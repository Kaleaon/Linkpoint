package app.linkpoint.viewer

import android.Manifest
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Rational
import android.view.Display
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.Menu
import android.view.MotionEvent
import android.view.Window
import android.widget.Toast
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.linkpoint.core.DeviceTier
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.PresenceWidgetDeepLink
import app.linkpoint.viewer.widgets.PresenceWidgetDestination
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import app.linkpoint.viewer.ui.LinkpointApp as Root

class MainActivity :
    FragmentActivity(),
    InputManager.InputDeviceListener {
    private val askNotifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (::host.isInitialized) {
            host.onNotificationPermissionResult(granted)
        }
    }
    private lateinit var host: ViewerHost
    private var inputManager: InputManager? = null
    private var screenCaptureProtectionBridge: ScreenCaptureProtectionBridge? = null

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleController.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Leave the splash starting theme before any content is inflated.
        setTheme(R.style.Theme_Linkpoint)
        enableEdgeToEdge()
        host = (application as app.linkpoint.viewer.LinkpointApp).host
        screenCaptureProtectionBridge = ScreenCaptureProtectionBridge(
            activity = this,
            onScreenCaptured = host::onScreenCaptured,
            onScreenRecordingStateChanged = host::onScreenRecordingStateChanged,
        )
        val notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            savedInstanceState == null &&
            shouldAutoRequestNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                isGranted = notificationPermissionGranted,
                alreadyRequested = host.hasRequestedNotificationPermission(),
            )
        ) {
            host.markNotificationPermissionRequested()
            askNotifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        installKeyInterceptingWindowCallback()
        inputManager = getSystemService(InputManager::class.java)
        inputManager?.registerInputDeviceListener(this, null)
        val _ = runCatching { host.worldInput.refreshConnectedGamepads() }
        if (savedInstanceState == null) {
            handleIncomingIntent(host, intent)
        }
        host.setPictureInPictureMode(isInPictureInPictureMode)
        updateWindowColorMode(host.batterySaverEnabled.value)
        observePictureInPictureState()
        observeWindowColorMode()
        observeAppLanguageChanges()
        setContent { Root(host) }
    }

    private fun observeAppLanguageChanges() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        lifecycleScope.launch {
            host.appLanguageTag.drop(1).collect {
                recreate()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        screenCaptureProtectionBridge?.register()
        if (::host.isInitialized) {
            updateWindowColorMode(host.batterySaverEnabled.value)
            host.onActivityStarted()
        }
    }

    override fun onPause() {
        if (::host.isInitialized) handleActivityPaused(host.worldInput, host.worldHaptics)
        super.onPause()
    }

    override fun onStop() {
        screenCaptureProtectionBridge?.unregister()
        // Session stays alive in ViewerService; IMs/groups/local chat/alerts notify from there and
        // AgentPause throttles background simulator traffic after ~10s with no visible activities.
        if (::host.isInitialized) host.onActivityStopped()
        super.onStop()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::host.isInitialized) {
            host.recordUserActivity()
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S &&
            ::host.isInitialized &&
            !isInPictureInPictureMode &&
            isPipEligibleNow()
        ) {
            val _ = runCatching {
                enterPictureInPictureMode(
                    buildPictureInPictureParams(
                        autoEnter = false,
                        voiceMuted = host.session.voice.microphoneMuted.value,
                    ),
                )
            }
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (::host.isInitialized) {
            host.setPictureInPictureMode(isInPictureInPictureMode)
            updatePictureInPictureParams()
        }
    }

    override fun onDestroy() {
        screenCaptureProtectionBridge?.unregister()
        screenCaptureProtectionBridge = null
        if (::host.isInitialized) {
            host.setPictureInPictureMode(false)
        }
        inputManager?.unregisterInputDeviceListener(this)
        super.onDestroy()
    }

    private fun observeWindowColorMode() {
        lifecycleScope.launch {
            host.batterySaverEnabled.collect { batterySaver ->
                updateWindowColorMode(batterySaver)
            }
        }
    }

    private fun isDisplayWideColorGamut(): Boolean {
        val activeDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            runCatching { display }.getOrNull()
        } else {
            null
        } ?: getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
        return runCatching { activeDisplay?.isWideColorGamut == true }.getOrDefault(false)
    }

    private fun updateWindowColorMode(batterySaverEnabled: Boolean) {
        val powerManager = getSystemService(PowerManager::class.java)
        val osPowerSaveMode = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
        val thermalThrottling = runCatching {
            (powerManager?.currentThermalStatus ?: PowerManager.THERMAL_STATUS_NONE) >=
                PowerManager.THERMAL_STATUS_MODERATE
        }.getOrDefault(false)
        val profile = WorldRenderOptimization.resolveColorGradingOutputProfile(
            phototoolsGradingActive = false,
            displayWideColorGamut = isDisplayWideColorGamut(),
            batterySaverEnabled = batterySaverEnabled,
            osPowerSaveMode = osPowerSaveMode,
            thermalThrottling = thermalThrottling,
            deviceTier = if (::host.isInitialized) host.deviceTier else DeviceTier.STANDARD,
        )
        val desiredColorMode = if (profile.wideColorGamutEnabled) {
            ActivityInfo.COLOR_MODE_WIDE_COLOR_GAMUT
        } else {
            ActivityInfo.COLOR_MODE_DEFAULT
        }
        val _ = runCatching {
            if (window.colorMode != desiredColorMode) {
                window.colorMode = desiredColorMode
            }
        }
    }

    private fun isDevicePipSupported(): Boolean = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun isPipEligibleNow(): Boolean = PictureInPicturePolicy.isEligible(
        connectionState = host.session.state.value,
        activeAppTab = host.activeAppTab.value,
        settingEnabled = host.pictureInPictureEnabled.value,
        deviceSupported = isDevicePipSupported(),
    )

    private fun observePictureInPictureState() {
        lifecycleScope.launch {
            combine(
                host.session.state,
                host.activeAppTab,
                host.pictureInPictureEnabled,
                host.session.voice.microphoneMuted,
            ) { connectionState, activeTab, settingEnabled, voiceMuted ->
                val eligible = PictureInPicturePolicy.isEligible(
                    connectionState = connectionState,
                    activeAppTab = activeTab,
                    settingEnabled = settingEnabled,
                    deviceSupported = isDevicePipSupported(),
                )
                eligible to voiceMuted
            }.collect { (eligible, voiceMuted) ->
                if (!isDevicePipSupported()) return@collect
                val _ = runCatching {
                    setPictureInPictureParams(
                        buildPictureInPictureParams(
                            autoEnter = eligible,
                            voiceMuted = voiceMuted,
                        ),
                    )
                }
            }
        }
    }

    private fun updatePictureInPictureParams() {
        if (!::host.isInitialized || !isDevicePipSupported()) return
        val _ = runCatching {
            setPictureInPictureParams(
                buildPictureInPictureParams(
                    autoEnter = isPipEligibleNow(),
                    voiceMuted = host.session.voice.microphoneMuted.value,
                ),
            )
        }
    }

    private fun buildPictureInPictureParams(
        autoEnter: Boolean,
        voiceMuted: Boolean,
    ): PictureInPictureParams {
        val aspectRatio = Rational(
            PictureInPicturePolicy.ASPECT_RATIO_NUMERATOR,
            PictureInPicturePolicy.ASPECT_RATIO_DENOMINATOR,
        )
        val muteLabel = getString(
            if (voiceMuted) R.string.pip_action_unmute else R.string.pip_action_mute,
        )
        val muteIcon = Icon.createWithResource(
            this,
            if (voiceMuted) android.R.drawable.ic_lock_silent_mode_off else android.R.drawable.ic_lock_silent_mode,
        )
        val mutePendingIntent = VoiceCallNotifications.actionBroadcastPendingIntent(
            this,
            VoiceCallNotifications.ACTION_TOGGLE_MUTE,
        )
        val muteAction = RemoteAction(muteIcon, muteLabel, muteLabel, mutePendingIntent)

        val fullscreenLabel = getString(R.string.pip_action_fullscreen)
        val fullscreenDesc = getString(R.string.pip_action_fullscreen_desc)
        val fullscreenIcon = Icon.createWithResource(this, R.drawable.ic_pip_fullscreen)
        val fullscreenIntent = Intent(this, MainActivity::class.java).apply {
            action = PictureInPicturePolicy.ACTION_RESTORE_FULLSCREEN
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        }
        val fullscreenPendingIntent = PendingIntent.getActivity(
            this,
            PictureInPicturePolicy.REQ_PIP_RESTORE_FULLSCREEN,
            fullscreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val fullscreenAction = RemoteAction(
            fullscreenIcon,
            fullscreenLabel,
            fullscreenDesc,
            fullscreenPendingIntent,
        )

        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(aspectRatio)
            .setActions(listOf(muteAction, fullscreenAction))
        val sourceRect = Rect()
        if (window?.decorView?.getGlobalVisibleRect(sourceRect) == true && !sourceRect.isEmpty) {
            builder.setSourceRectHint(sourceRect)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (autoEnter) {
                builder.setAutoEnterEnabled(true)
            } else {
                builder.setAutoEnterEnabled(false)
            }
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onInputDeviceAdded(deviceId: Int) {
        if (::host.isInitialized) host.worldInput.refreshConnectedGamepads()
    }

    override fun onInputDeviceRemoved(deviceId: Int) {
        if (::host.isInitialized) handleInputDeviceRemoved(host.worldInput, deviceId, host.worldHaptics)
    }

    override fun onInputDeviceChanged(deviceId: Int) {
        if (::host.isInitialized) host.worldInput.refreshConnectedGamepads()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (::host.isInitialized) {
            handleWindowFocusChanged(
                hasFocus = hasFocus,
                worldInput = host.worldInput,
                worldHaptics = host.worldHaptics,
                releasePointerCapture = ::releaseWindowPointerCapture,
            )
        }
    }

    private fun releaseWindowPointerCapture() {
        val focused = currentFocus
        if (focused != null && focused.hasPointerCapture()) {
            focused.releasePointerCapture()
        }
        val decor = window?.decorView
        if (decor != null && decor.hasPointerCapture()) {
            decor.releasePointerCapture()
        }
    }

    private fun installKeyInterceptingWindowCallback() {
        val baseCallback = window.callback ?: return
        window.callback = wrapKeyInterceptingWindowCallback(
            baseCallback = baseCallback,
            onPointerCaptureChanged = { hasCapture ->
                if (::host.isInitialized) {
                    host.worldInput.setPointerCaptured(hasCapture)
                }
            },
        ) { event ->
            if (!::host.isInitialized) return@wrapKeyInterceptingWindowCallback false
            if (event.action == KeyEvent.ACTION_DOWN &&
                event.keyCode == KeyEvent.KEYCODE_ESCAPE &&
                host.worldInput.pointerCaptured.value
            ) {
                releaseWindowPointerCapture()
            }
            if (host.worldInput.onKeyEvent(event)) return@wrapKeyInterceptingWindowCallback true
            host.worldInput.tryConsumeGlobalAction(
                event = event,
                targetAction = app.linkpoint.viewer.input.WorldAction.TOGGLE_MASTER_MUTE,
                onTriggered = host::toggleMasterMute,
            )
        }
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (::host.isInitialized) {
            handleActivityTouchEvent(
                actionMasked = ev.actionMasked,
                source = ev.source,
                worldInput = host.worldInput,
            )
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (::host.isInitialized && host.worldInput.onGenericMotionEvent(event)) return true
        return super.dispatchGenericMotionEvent(event)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val h = if (::host.isInitialized) host else (application as app.linkpoint.viewer.LinkpointApp).host
        handleIncomingIntent(h, intent)
    }

    private fun handleIncomingIntent(host: ViewerHost, intent: android.content.Intent?) {
        if (intent == null) return
        if (BuildConfig.DEBUG) handleDebugIntent(host, intent)
        if (app.linkpoint.viewer.update.UpdateNotifications.isInstallReadyIntent(intent)) {
            app.linkpoint.viewer.update.UpdateNotifications.clearFromIntent(intent)
            host.updates.onInstallNotificationTapped()
            return
        }
        if (intent.action == app.linkpoint.viewer.voice.VoiceCallNotifications.ACTION_OPEN_VOICE_UI ||
            intent.getBooleanExtra(app.linkpoint.viewer.voice.VoiceCallNotifications.EXTRA_OPEN_VOICE_UI, false)
        ) {
            host.openVoiceCallUi()
            return
        }
        PresenceWidgetDeepLink.parseFromIntent(intent)?.let { destination ->
            PresenceWidgetDeepLink.clearFromIntent(intent)
            if (destination == PresenceWidgetDestination.PEOPLE) {
                host.peopleHubTab.value = app.linkpoint.viewer.ui.PeopleHubTab.FRIENDS
            }
            host.requestAppNavigation(tab = destination.tabName)
            return
        }
        NotificationDeepLink.parseFromIntent(intent)?.let { deepLink ->
            NotificationDeepLink.clearFromIntent(intent)
            host.handleNotificationDeepLink(deepLink)
        }
        if (intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val mimeType = intent.type
            val parsed = InboundShareParser.parseIntent(
                intent = intent,
                ownPackageName = applicationContext.packageName,
            )
            val sourceAppLabel = resolveReferrerAppLabel()
            InboundShareParser.clearFromIntent(intent)
            when (parsed) {
                is InboundShareResult.SharedImage -> {
                    val sharedUri = runCatching { parsed.uriString.toUri() }.getOrNull()
                    if (sharedUri == null) {
                        Toast.makeText(this, getString(R.string.inbound_share_error_invalid_uri), Toast.LENGTH_SHORT).show()
                        return
                    }
                    lifecycleScope.launch {
                        val staged = withContext(Dispatchers.IO) {
                            InboundShareStager.stageSharedUri(applicationContext, sharedUri)
                        }
                        when (staged) {
                            is StagedShareImageResult.Ready -> {
                                host.handleInboundSharedImage(
                                    filePath = staged.file.absolutePath,
                                    displayName = staged.displayName,
                                    sourceAppLabel = sourceAppLabel,
                                )
                            }

                            is StagedShareImageResult.TooLarge -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.inbound_share_error_too_large, InboundShareParser.MAX_SHARED_IMAGE_MB),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }

                            is StagedShareImageResult.Error -> {
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.inbound_share_error_unreadable),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    }
                }

                is InboundShareResult.SharedImageBatch -> {
                    val uris = parsed.uriStrings.mapNotNull { raw -> runCatching { raw.toUri() }.getOrNull() }
                    if (uris.isEmpty()) {
                        Toast.makeText(this, getString(R.string.inbound_share_error_invalid_uri), Toast.LENGTH_SHORT).show()
                        return
                    }
                    if (parsed.truncatedCount > 0) {
                        Toast.makeText(
                            this,
                            getString(R.string.inbound_share_batch_truncated, InboundShareParser.MAX_SHARED_IMAGE_BATCH_COUNT),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                    lifecycleScope.launch {
                        val stagedBatch = withContext(Dispatchers.IO) {
                            InboundShareStager.stageSharedUris(applicationContext, uris)
                        }
                        if (stagedBatch.oversizedCount > 0) {
                            Toast.makeText(
                                this@MainActivity,
                                resources.getQuantityString(
                                    R.plurals.inbound_share_batch_skipped_oversized,
                                    stagedBatch.oversizedCount,
                                    stagedBatch.oversizedCount,
                                    InboundShareParser.MAX_SHARED_IMAGE_MB,
                                ),
                                Toast.LENGTH_LONG,
                            ).show()
                        }
                        if (stagedBatch.readyItems.isNotEmpty()) {
                            host.handleInboundSharedImageBatch(
                                batchDirPath = stagedBatch.batchDir.absolutePath,
                                items = stagedBatch.readyItems.map { item ->
                                    PendingInboundUpload.StagedImageItem(
                                        filePath = item.file.absolutePath,
                                        displayName = item.displayName,
                                    )
                                },
                                sourceAppLabel = sourceAppLabel,
                            )
                        } else if (stagedBatch.oversizedCount == 0) {
                            Toast.makeText(
                                this@MainActivity,
                                getString(R.string.inbound_share_error_unreadable),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    }
                }

                is InboundShareResult.SharedSlurl -> {
                    val _ = host.handleExternalSlurl(parsed.slurl)
                }

                is InboundShareResult.SharedText -> {
                    val directTarget = parsed.directShareTarget
                    if (directTarget != null) {
                        parsed.shortcutId?.let { id ->
                            val _ = runCatching { ShortcutManagerCompat.reportShortcutUsed(applicationContext, id) }
                        }
                        host.handleDirectShareText(
                            target = directTarget,
                            text = parsed.text,
                            subject = parsed.subject,
                            sourceAppLabel = sourceAppLabel,
                        )
                    } else {
                        host.handleInboundSharedText(
                            text = parsed.text,
                            subject = parsed.subject,
                            sourceAppLabel = sourceAppLabel,
                        )
                    }
                }

                is InboundShareResult.InvalidUri -> {
                    Toast.makeText(this, getString(R.string.inbound_share_error_invalid_uri), Toast.LENGTH_SHORT).show()
                }

                InboundShareResult.Unsupported -> {
                    if (mimeType?.startsWith("text/", ignoreCase = true) == true) {
                        Toast.makeText(this, getString(R.string.inbound_share_error_empty_text), Toast.LENGTH_SHORT).show()
                    }
                }
            }
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let {
                val _ = host.handleExternalSlurl(it)
            }
        }
    }

    private fun resolveReferrerAppLabel(): String? {
        val refPackage = referrer?.takeIf { it.scheme == "android-app" }?.host?.takeIf { it.isNotBlank() }
            ?: return null
        if (refPackage == packageName) return null
        return resolveApplicationLabel(packageManager, refPackage)
    }

    /**
     * Debug builds can be driven from adb for smoke tests:
     * `am start -n app.linkpoint.viewer/.MainActivity --es debug_grid mock --es debug_name "Mock Resident" --es debug_password pw --es debug_tab WORLD`
     */
    private fun handleDebugIntent(host: ViewerHost, i: android.content.Intent) {
        i.getStringExtra("debug_palette")?.let { host.setPalette(it) }
        i.getStringExtra("debug_layout")?.let { host.setLayout(it) }
        i.getStringExtra("debug_tab")?.let { rawTab ->
            if (rawTab.equals("RADAR", ignoreCase = true)) {
                host.peopleHubTab.value = app.linkpoint.viewer.ui.PeopleHubTab.NEARBY
                host.debugTab.value = "PEOPLE"
            } else {
                host.debugTab.value = rawTab
            }
        }
        val grid = i.getStringExtra("debug_grid") ?: return
        host.login(
            app.linkpoint.core.login.Grid.byKey(grid),
            i.getStringExtra("debug_name") ?: return,
            i.getStringExtra("debug_password") ?: return,
            false,
            "last",
            "",
        )
    }
}

internal fun resolveApplicationLabel(
    packageManager: PackageManager,
    packageName: String,
): String? = runCatching {
    val appInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        packageManager.getApplicationInfo(packageName, PackageManager.ApplicationInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        packageManager.getApplicationInfo(packageName, 0)
    }
    packageManager.getApplicationLabel(appInfo).toString().trim().takeIf { it.isNotEmpty() }
}.getOrNull()

internal fun shouldAutoRequestNotificationPermission(
    sdkInt: Int,
    isGranted: Boolean,
    alreadyRequested: Boolean,
): Boolean = sdkInt >= Build.VERSION_CODES.TIRAMISU && !isGranted && !alreadyRequested

internal fun handleActivityTouchEvent(
    actionMasked: Int,
    source: Int,
    worldInput: app.linkpoint.viewer.input.WorldInputController,
) {
    if (actionMasked == MotionEvent.ACTION_DOWN) {
        worldInput.onTouchInteraction(source)
    }
}

internal fun handleActivityPaused(
    worldInput: app.linkpoint.viewer.input.WorldInputController,
    worldHaptics: app.linkpoint.viewer.ui.components.WorldHapticEngine? = null,
) {
    worldInput.clearHeld()
    worldHaptics?.cancelAll()
}

internal fun handleInputDeviceRemoved(
    worldInput: app.linkpoint.viewer.input.WorldInputController,
    deviceId: Int? = null,
    worldHaptics: app.linkpoint.viewer.ui.components.WorldHapticEngine? = null,
) {
    if (deviceId != null) {
        worldHaptics?.cancelGamepad(deviceId)
    } else {
        worldHaptics?.cancelAll()
    }
    worldInput.onHardwareDeviceRemoved(deviceId)
}

internal fun handleWindowFocusChanged(
    hasFocus: Boolean,
    worldInput: app.linkpoint.viewer.input.WorldInputController,
    worldHaptics: app.linkpoint.viewer.ui.components.WorldHapticEngine? = null,
    releasePointerCapture: () -> Unit = {},
) {
    worldInput.setWindowHasFocus(hasFocus)
    if (!hasFocus) {
        releasePointerCapture()
        worldInput.clearHeld()
        worldHaptics?.cancelAll()
    }
}

internal fun wrapKeyInterceptingWindowCallback(
    baseCallback: Window.Callback,
    onGenericMotionEvent: (MotionEvent) -> Boolean = { false },
    onPointerCaptureChanged: (Boolean) -> Unit = {},
    onKeyEvent: (KeyEvent) -> Boolean,
): Window.Callback = object : Window.Callback by baseCallback {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (onKeyEvent(event)) return true
        return baseCallback.dispatchKeyEvent(event)
    }

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (onGenericMotionEvent(event)) return true
        return baseCallback.dispatchGenericMotionEvent(event)
    }

    override fun onPointerCaptureChanged(hasCapture: Boolean) {
        onPointerCaptureChanged(hasCapture)
        baseCallback.onPointerCaptureChanged(hasCapture)
    }

    override fun onProvideKeyboardShortcuts(
        data: MutableList<KeyboardShortcutGroup>?,
        menu: Menu?,
        deviceId: Int,
    ) {
        baseCallback.onProvideKeyboardShortcuts(data, menu, deviceId)
    }
}
