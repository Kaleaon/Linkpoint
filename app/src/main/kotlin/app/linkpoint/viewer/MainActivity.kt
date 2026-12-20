package app.linkpoint.viewer

import android.Manifest
import android.app.HandoffActivityData
import android.app.HandoffActivityDataRequestInfo
import android.app.HandoffActivityParams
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
import android.nfc.NfcAdapter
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
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.net.toUri
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import app.linkpoint.core.DeviceTier
import app.linkpoint.core.DeviceTierDefaults
import app.linkpoint.viewer.calendar.EventReminderNotification
import app.linkpoint.viewer.calendar.EventReminderStore
import app.linkpoint.viewer.handoff.HandoffPayloadCodec
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.theme.enableTransparentEdgeToEdge
import app.linkpoint.viewer.theme.refreshWindowBackgroundForConfigChange
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.PresenceWidgetDeepLink
import app.linkpoint.viewer.widgets.PresenceWidgetDestination
import app.linkpoint.viewer.world.WorldPresentationController
import app.linkpoint.viewer.world.WorldRenderOptimization
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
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
    private val screenCaptureToken = Any()
    private var screenCaptureProtectionBridge: ScreenCaptureProtectionBridge? = null
    private var worldPresentationController: WorldPresentationController? = null
    private var fullyDrawnReported = false

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(AppLocaleController.wrapContext(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Leave the splash starting theme before any content is inflated.
        setTheme(R.style.Theme_Linkpoint)
        enableTransparentEdgeToEdge()
        host = (application as app.linkpoint.viewer.LinkpointApp).host
        EventReminderStore.reconcileBootReceiverOnce(this)
        screenCaptureProtectionBridge = ScreenCaptureProtectionBridge(
            activity = this,
            onScreenCaptured = host::onScreenCaptured,
            onScreenRecordingStateChanged = { active ->
                host.onScreenRecordingStateChanged(screenCaptureToken, active)
            },
        )
        worldPresentationController = WorldPresentationController(
            activity = this,
            resolveDisplay = host.displayPowerMonitor::getPresentationDisplay,
            onSurfaceReadyChanged = host::updateExternalPresentationSurfaceReady,
            onPresentationDismissed = host::onExternalPresentationDismissed,
        )
        val notificationPermissionGranted = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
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
        observeExternalPresentationState()
        syncAndroidHandoffEnabled(host.androidHandoffEnabled.value)
        observeAndroidHandoffState()
        setContent { Root(host, onInitialContentReady = ::reportFullyDrawnOnce) }
    }

    internal fun reportFullyDrawnOnce() {
        if (fullyDrawnReported) return
        fullyDrawnReported = true
        val _ = runCatching { reportFullyDrawn() }
    }

    private fun observeAndroidHandoffState() {
        if (Build.VERSION.SDK_INT < 37) return
        lifecycleScope.launch {
            host.androidHandoffEnabled.collect { enabled ->
                syncAndroidHandoffEnabled(enabled)
            }
        }
    }

    private fun syncAndroidHandoffEnabled(enabled: Boolean) {
        if (Build.VERSION.SDK_INT < 37) return
        val params = HandoffActivityParams.Builder()
            .setAllowHandoffWithoutPackageInstalled(true)
            .build()
        val _ = runCatching { setHandoffEnabled(enabled, params) }
    }

    @RequiresApi(37)
    override fun onHandoffActivityDataRequested(
        requestInfo: HandoffActivityDataRequestInfo,
    ): HandoffActivityData? {
        if (!::host.isInitialized) return null
        val payload = host.buildHandoffPayload(includeLocalRelease = true) ?: return null
        val extras = HandoffPayloadCodec.toPersistableBundle(payload)
        val builder = HandoffActivityData.Builder(componentName)
            .setExtras(extras)
        HandoffPayloadCodec.buildWebFallbackUri(payload)?.let { fallbackUri ->
            val _ = builder.setFallbackUri(fallbackUri)
        }
        return builder.build()
    }

    private fun observeAppLanguageChanges() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
        lifecycleScope.launch {
            host.appLanguageTag.drop(1).collect {
                recreate()
            }
        }
    }

    private fun observeExternalPresentationState() {
        lifecycleScope.launch {
            combine(
                host.externalPresentationState,
                host.activeWorldRenderEngine,
            ) { state, engine ->
                state to engine
            }.collect { (state, engine) ->
                worldPresentationController?.sync(state = state, engine = engine)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        screenCaptureProtectionBridge?.register()
        worldPresentationController?.onActivityStarted()
        if (::host.isInitialized) {
            updateWindowColorMode(host.batterySaverEnabled.value)
            host.onActivityStarted()
            worldPresentationController?.sync(
                state = host.externalPresentationState.value,
                engine = host.activeWorldRenderEngine.value,
            )
        }
    }

    override fun onPause() {
        if (::host.isInitialized) handleActivityPaused(host.worldInput, host.worldHaptics)
        super.onPause()
    }

    override fun onStop() {
        worldPresentationController?.onActivityStopped()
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

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshWindowBackgroundForConfigChange()
        if (::host.isInitialized) {
            updateWindowColorMode(host.batterySaverEnabled.value)
            host.displayPowerMonitor.refresh(displayOverride = resolveActiveDisplay())
            updatePictureInPictureParams()
        }
    }

    override fun onDestroy() {
        worldPresentationController?.destroy()
        worldPresentationController = null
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

    private fun resolveActiveDisplay(): Display? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        runCatching { display }.getOrNull()
    } else {
        null
    } ?: getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)

    private fun isDisplayWideColorGamut(): Boolean = runCatching { resolveActiveDisplay()?.isWideColorGamut == true }.getOrDefault(false)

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
                haltMovement = host.session::haltMovement,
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
            if (
                host.worldInput.tryConsumeGlobalAction(
                    event = event,
                    targetAction = app.linkpoint.viewer.input.WorldAction.TOGGLE_MASTER_MUTE,
                    onTriggered = host::toggleMasterMute,
                )
            ) {
                return@wrapKeyInterceptingWindowCallback true
            }
            host.worldInput.tryConsumeGestureHotkey(
                event = event,
                activeGestures = host.session.activeGestures.value,
                onTriggered = { gesture -> val _ = runCatching { host.session.playGesture(gesture) } },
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
        // Intercept analog joystick/gamepad motion globally; uncaptured mouse ACTION_SCROLL flows
        // through super.dispatchGenericMotionEvent so Compose panels hit-test before WorldSurfaceView.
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
        if (BuildConfig.BUILD_TYPE == "benchmark") handleBenchmarkIntent(host, intent)
        HandoffPayloadCodec.parseFromIntent(intent)?.let { handoffPayload ->
            HandoffPayloadCodec.clearFromIntent(intent)
            host.handleIncomingHandoff(handoffPayload)
            return
        }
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
        if (intent.action == ViewerService.ACTION_OPEN_REGION_RESTART_EVACUATION ||
            intent.getBooleanExtra(ViewerService.EXTRA_OPEN_REGION_RESTART_EVACUATION, false)
        ) {
            intent.removeExtra(ViewerService.EXTRA_OPEN_REGION_RESTART_EVACUATION)
            if (intent.action == ViewerService.ACTION_OPEN_REGION_RESTART_EVACUATION) {
                intent.action = null
            }
            host.openRegionRestartEvacuationUi()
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
                        val tierDefaults = DeviceTierDefaults.forTier(host.deviceTier)
                        val activeUpload = host.pendingInboundUpload.value
                        val keepFilePath = (activeUpload as? PendingInboundUpload.StagedImage)?.filePath
                        val keepDirPath = (activeUpload as? PendingInboundUpload.StagedImageBatch)?.batchDirPath
                        var stagedBatch: StagedShareImageBatchResult? = null
                        var handedOff = false
                        try {
                            val batch = withContext(Dispatchers.IO) {
                                val result = InboundShareStager.stageSharedUris(
                                    context = applicationContext,
                                    uris = uris,
                                    maxTotalBatchBytes = tierDefaults.inboundShareBatchMaxBytes,
                                    keepFilePath = keepFilePath,
                                    keepDirPath = keepDirPath,
                                    checkCancelled = { coroutineContext.ensureActive() },
                                )
                                stagedBatch = result
                                result
                            }
                            ensureActive()
                            if (batch.oversizedCount > 0) {
                                Toast.makeText(
                                    this@MainActivity,
                                    resources.getQuantityString(
                                        R.plurals.inbound_share_batch_skipped_oversized,
                                        batch.oversizedCount,
                                        batch.oversizedCount,
                                        InboundShareParser.MAX_SHARED_IMAGE_MB,
                                    ),
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                            if (batch.readyItems.isNotEmpty()) {
                                host.handleInboundSharedImageBatch(
                                    batchDirPath = batch.batchDir.absolutePath,
                                    items = batch.readyItems.map { item ->
                                        PendingInboundUpload.StagedImageItem(
                                            filePath = item.file.absolutePath,
                                            displayName = item.displayName,
                                        )
                                    },
                                    sourceAppLabel = sourceAppLabel,
                                )
                                handedOff = true
                            } else if (batch.oversizedCount == 0) {
                                Toast.makeText(
                                    this@MainActivity,
                                    getString(R.string.inbound_share_error_unreadable),
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        } finally {
                            val batchToClean = stagedBatch
                            if (!handedOff && batchToClean != null && batchToClean.readyItems.isNotEmpty()) {
                                withContext(NonCancellable + Dispatchers.IO) {
                                    val _ = InboundShareStager.deleteBatchDirectory(batchToClean.batchDir.absolutePath)
                                }
                            }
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
        if (intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
            val _ = host.handleNdefIntent(intent)
            return
        }
        if (intent.action == Intent.ACTION_VIEW) {
            intent.dataString?.let { slurl ->
                val reminderGridScope = intent.getStringExtra(EventReminderNotification.EXTRA_REMINDER_GRID_SCOPE)
                    ?.trim()
                    .orEmpty()
                if (reminderGridScope.isNotEmpty()) {
                    val _ = host.handleReminderSlurl(slurl, reminderGridScope)
                } else {
                    val _ = host.handleExternalSlurl(slurl)
                }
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

    /**
     * Benchmark-only launch hook (`BuildConfig.BUILD_TYPE == "benchmark"`) used by
     * `:macrobenchmark` to select the rendering backend (`filament` / `opengl_es`),
     * choose the initial destination tab (e.g. `WORLD` for viewport benchmarks),
     * connect to a loopback workload server (`127.0.0.1`), or trigger teleport-churn
     * transitions without altering release user behavior.
     */
    internal fun handleBenchmarkIntent(host: ViewerHost, i: android.content.Intent) {
        val rawBackendExtra = i.getStringExtra("benchmark_backend")?.trim()?.takeIf { it.isNotEmpty() }
        val explicitTab = i.getStringExtra("benchmark_tab")?.trim()?.takeIf { it.isNotEmpty() }
        val workloadExtra = i.getStringExtra("benchmark_workload")?.trim()?.takeIf { it.isNotEmpty() }
        val teleportRegion = i.getStringExtra("benchmark_teleport_region")?.trim()?.takeIf { it.isNotEmpty() }
        val loginUrl = i.getStringExtra("benchmark_login_url")?.trim()?.takeIf { it.isNotEmpty() }
        val isBenchmarkLaunch = i.getBooleanExtra("benchmark_mode", false) ||
            rawBackendExtra != null ||
            explicitTab != null ||
            workloadExtra != null ||
            teleportRegion != null ||
            loginUrl != null
        if (isBenchmarkLaunch) {
            host.updates.setAutoCheckSuppressed(true)
        }
        rawBackendExtra?.let { rawBackend ->
            val backend = app.linkpoint.viewer.world.RenderEngineBackend.byKey(rawBackend)
            host.setRenderEngineBackend(backend)
        }
        val resolvedTab = explicitTab ?: if (workloadExtra != null) "WORLD" else null
        if (resolvedTab != null) {
            host.debugTab.value = resolvedTab
        }
        teleportRegion?.let { regionName ->
            host.teleportToLocation(regionName)
            return
        }
        if (loginUrl == null) {
            if (workloadExtra.equals(app.linkpoint.core.login.Grid.LOCAL.key, ignoreCase = true)) {
                host.prefs.gridKey = app.linkpoint.core.login.Grid.LOCAL.key
            }
            return
        }
        if (!app.linkpoint.core.net.EndpointPolicy.isExplicitLocalUrl(loginUrl)) return
        val avatarName = i.getStringExtra("benchmark_avatar_name")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "Benchmark Resident"
        val avatarPassword = i.getStringExtra("benchmark_avatar_password")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "benchmark-pass"
        val workload = workloadExtra ?: "benchmark"
        val loopbackGrid = app.linkpoint.core.login.Grid(
            key = "benchmark_$workload",
            label = "Benchmark ($workload)",
            loginUrl = loginUrl,
        )
        host.login(
            grid = loopbackGrid,
            name = avatarName,
            password = avatarPassword,
            remember = false,
            start = "last",
            mfaToken = "",
            savePassword = false,
            tosAccepted = true,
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
    haltMovement: () -> Unit = {},
) {
    worldInput.setWindowHasFocus(hasFocus)
    if (!hasFocus) {
        releasePointerCapture()
        worldInput.clearHeld()
        worldHaptics?.cancelAll()
        haltMovement()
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
