package app.linkpoint.viewer

import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.CacheBucket
import app.linkpoint.core.cache.DiskSpacePolicy
import app.linkpoint.core.diagnostics.MouselookSelfVisibility
import app.linkpoint.core.env.AuroraRenderSettings
import app.linkpoint.core.env.WeatherPreset
import app.linkpoint.core.mcp.McpAccessScope
import app.linkpoint.core.scene.AvatarPoser
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.data.SettingsBackupCodec
import app.linkpoint.viewer.data.SettingsBackupDocument
import app.linkpoint.viewer.data.SettingsCategory
import app.linkpoint.viewer.data.SettingsImportResult
import app.linkpoint.viewer.data.SettingsRollbackSnapshot
import app.linkpoint.viewer.input.InputConfig
import app.linkpoint.viewer.locale.AppLocaleController
import app.linkpoint.viewer.theme.CustomThemeCodec
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.world.FilamentGraphicsApi
import app.linkpoint.viewer.world.FrameRateCap
import app.linkpoint.viewer.world.RenderBackendProbe
import app.linkpoint.viewer.world.RenderEngineBackend
import app.linkpoint.viewer.world.VSyncMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Cohesive feature controller for categorized settings backup, restore, scoped reset,
 * rollback, and live preference store resynchronization, delegated from [ViewerHost].
 */
internal class ViewerHostSettingsBackupController(
    private val host: ViewerHost,
) {
    fun reloadPreferencesFromStore(syncActiveGrid: Boolean = false) {
        val prefs = host.prefs

        // Resolve custom grids and active grid scope before loading any grid-scoped preferences
        // (including avatarOverrides, contacts, maturity, translation threads, RLVa, Lovense, and automation).
        host.customGrids.value = prefs.loadCustomGrids()
        val effectiveGridKey = if (syncActiveGrid) {
            host.syncActiveGridStateInMemory(clearUntilRelogGroupSnoozes = false).key
        } else {
            host.activeGrid.value.key
        }
        val activeGridScope = prefs.activeGridCacheKey

        // Appearance & UI
        val resolvedPalette = Palettes.byKey(prefs.paletteKey).key
        val resolvedPack = LayoutPacks.byKey(prefs.layoutKey)
        host.palette.value = resolvedPalette
        host.customTheme.value = CustomThemeCodec.parsePersistedOrNull(prefs.customThemeJson)
        host.layout.value = resolvedPack.key
        host._activeLayoutPack.value = resolvedPack
        val _ = host.layoutPackController.reloadFromStore(resolvedPack.key, resolvedPalette)
        host.crtEffectsEnabled.value = prefs.crtEffectsEnabled
        host.glassEffectsEnabled.value = prefs.glassEffectsEnabled
        host.largeTypeEnabled.value = prefs.largeTypeEnabled
        host.reduceMotionEnabled.value = prefs.reduceMotionEnabled
        host.showFavoritesBar.value = prefs.showFavoritesBar
        host.miniMapState.value = host.miniMapState.value.copy(
            visible = prefs.miniMapVisible,
            autoCenter = prefs.miniMapAutoCenter,
            showChatRings = prefs.miniMapShowChatRings,
            showWhisperRing = prefs.miniMapShowWhisperRing,
            showChatRing = prefs.miniMapShowChatRing,
            showShoutRing = prefs.miniMapShowShoutRing,
            showObjects = prefs.miniMapShowObjects,
            showPropertyLines = prefs.miniMapShowPropertyLines,
            showParcelsForSale = prefs.miniMapShowParcelsForSale,
        )
        host.session.setDisplayNameFormat(prefs.displayNameFormat)
        val restoredLanguageTag = AppLocaleController.readStoredTag(prefs)
        host.appLanguageTag.value = restoredLanguageTag
        AppLocaleController.applyAppLocaleAndRefresh(host.app, restoredLanguageTag)

        // Graphics & Phototools
        val nextBackend = RenderEngineBackend.byKey(prefs.renderEngineBackendKey)
        val nextFilamentApi = FilamentGraphicsApi.byKey(prefs.filamentGraphicsApiKey)
        host.renderEngineBackend.value = nextBackend
        host.filamentGraphicsApi.value = nextFilamentApi
        val cachedVulkanCapability = RenderBackendProbe.detectDeviceVulkanCapability(host.app, allowEglProbe = false)
        host.renderBackendStatus.value = RenderBackendProbe.detectDeviceGlEsVersion(host.app).let { (major, minor) ->
            RenderBackendProbe.evaluatePreFlight(
                requested = nextBackend,
                glesMajor = major,
                glesMinor = minor,
                filamentApiPreference = nextFilamentApi,
                vulkanCapability = cachedVulkanCapability,
            )
        }
        if (cachedVulkanCapability.gpuRenderer.isBlank()) {
            host.refreshRenderBackendCapabilityAsync()
        }
        host.dynamicSkyIbl.value = prefs.dynamicSkyIbl
        host.pbrMaterialsEnabled.value = prefs.pbrMaterialsEnabled
        host.shadowDetail.value = prefs.shadowDetail
        host.shadowResolutionScale.value = prefs.shadowResolutionScale
        host.glowOn.value = prefs.glowOn
        host.showHoverText.value = prefs.showHoverText
        host.showAvatarNameplates.value = prefs.showAvatarNameplates
        host.showPropertyLines.value = prefs.showPropertyLines
        host.showLandOwners.value = prefs.showLandOwners
        host.banLineMode.value = prefs.banLineMode
        host.renderDebugFilter.value = host.renderDebugFilter.value.copy(
            showPropertyLines = prefs.showPropertyLines,
            showLandOwners = prefs.showLandOwners,
            banLineMode = prefs.banLineMode,
        )
        host.syncPrivacyShieldFromPrefs()
        host.antiAliasingMode.value = prefs.antiAliasingMode
        host.ssaoQuality.value = prefs.ssaoQuality
        host.ssrEnabled.value = prefs.ssrEnabled
        host.vramBudgetMb.value = prefs.vramBudgetMb
        host.applyRenderMemoryBudget(prefs.vramBudgetMb)
        host.applyMaxTextureDimension(prefs.maxTextureDimension)
        host.maxAvatarComplexity.value = prefs.maxAvatarComplexity
        host.avatarOverrides.value = prefs.loadAvatarOverrides(activeGridScope)
        host.stereoPreviewEnabled.value = prefs.stereoPreviewEnabled
        host.gpuSkinningEnabled.value = prefs.gpuSkinningEnabled
        host.drawDistanceMeters.value = prefs.drawDistanceMeters
        host.maxDrawnObjects.value = prefs.maxDrawnObjects
        host.lodFactor.value = prefs.lodFactor
        host.dynamicResolutionEnabled.value = prefs.dynamicResolutionEnabled
        host.batterySaverEnabled.value = prefs.batterySaverEnabled
        host.displayPowerMonitor.updateAppBatterySaver(prefs.batterySaverEnabled)
        host.vsyncMode.value = VSyncMode.byKey(prefs.vsyncModeKey)
        host._frameRateCap.value = FrameRateCap.byKey(prefs.frameRateCapKey)
        host.predictiveTexturePreloading.value = prefs.predictiveTexturePreloading
        host.predictivePreloader.enabled = prefs.predictiveTexturePreloading
        host.keepWorldSceneInBackground.value = prefs.keepWorldSceneInBackground
        host.pictureInPictureEnabled.value = prefs.pictureInPictureEnabled
        host.showRenderStats.value = prefs.showRenderStats
        host.showLagMeter.value = prefs.showLagMeter
        host.xrIpdMm.value = prefs.xrIpdMm
        host.xrHeadTrackingEnabled.value = prefs.xrHeadTrackingEnabled
        host.savedGraphicsPresets.value = prefs.loadSavedGraphicsPresets()
        host.cameraBookmarks.value = prefs.loadCameraBookmarks()
        host.cameraRails.value = prefs.loadCameraRails()
        host.auroraSettings.value = AuroraRenderSettings(
            godRaysEnabled = prefs.auroraGodRaysEnabled,
            godRaysIntensity = prefs.auroraGodRaysIntensity,
            skyAuroraEnabled = prefs.auroraSkyEnabled,
            skyAuroraIntensity = prefs.auroraSkyIntensity,
            skyAuroraForcePreview = host.auroraSettings.value.skyAuroraForcePreview,
            fogDensityMultiplier = prefs.auroraFogDensityMultiplier,
            bloomStrength = prefs.auroraBloomStrength,
            progressiveAvatarStreaming = prefs.auroraProgressiveAvatarStreaming,
            avatarLoadingSilhouetteMode = prefs.auroraAvatarLoadingSilhouetteMode,
        ).normalized()
        host.weatherSettings.value = WeatherPreset.fromKey(prefs.weatherPresetKey).toSettings()
        host.cinematicLook.value = prefs.loadCinematicLook()
        host.savedLookPresets.value = prefs.loadSavedLookPresets()
        host.customPosePresets.value = AvatarPoser.parsePresets(prefs.savedPosePresetsJson)

        // Controls & Audio
        host.worldInput.updateConfig(InputConfig.parse(prefs.inputConfigRaw))
        host.movementControlStyle.value = prefs.movementControlStyle
        host.joystickHorizontalMode.value = prefs.joystickHorizontalMode
        host.thumbstickPlacement.value = prefs.thumbstickPlacement
        host.doubleTapLandAction.value = prefs.doubleTapLandAction
        host.hudOverlayLayoutSettings.value = prefs.hudOverlayLayoutSettings
        host.quickTouchEnabled.value = prefs.quickTouchEnabled
        host.radialPieMenuEnabled.value = prefs.radialPieMenuEnabled
        host.hapticFeedbackEnabled.value = prefs.hapticFeedbackEnabled
        host.worldHapticsEnabled.value = prefs.worldHapticsEnabled
        host.gamepadRumbleEnabled.value = prefs.gamepadRumbleEnabled
        host.worldHapticsIntensity.value = prefs.worldHapticsIntensity
        host.worldHapticsQuietMode.value = prefs.worldHapticsQuietMode
        if (!prefs.hapticFeedbackEnabled || !prefs.worldHapticsEnabled || prefs.worldHapticsQuietMode || prefs.worldHapticsIntensity <= 0f) {
            host.worldHaptics.cancelAll()
        }
        host.autoSendDictatedChat.value = prefs.autoSendDictatedChat
        host.chatBarCommandLineEnabled.value = prefs.chatBarCommandLineEnabled
        host.chatAutoReplaceEnabled.value = prefs.chatAutoReplaceEnabled
        host.chatAutoReplaceLists.value = prefs.loadChatAutoReplaceLists()
        val reloadedMouselookVis = prefs.mouselookSelfVisibility
        host.mouselookSelfVisibility.value = reloadedMouselookVis
        host.hideSelfInMouselook.value = reloadedMouselookVis != MouselookSelfVisibility.SHOW_ALL
        host.renderDebugFilter.value = host.renderDebugFilter.value.copy(
            mouselookSelfVisibility = reloadedMouselookVis,
        )
        host._handheldGyroEnabled.value = prefs.handheldGyroEnabled
        host._disableCameraConstraints.value = prefs.disableCameraConstraints
        host.audioSettings.value = AudioSettings.load(prefs)
        host.session.updateVoiceProcessingSettings(prefs.loadVoiceProcessingSettings())

        // Grids & Navigation
        host.savedAccounts.value = prefs.loadSavedAccounts()
        host.autoReconnect.value = prefs.autoReconnect
        host.keepWifiOn.value = prefs.keepWifiOn
        host.recentTeleportLocations.value = prefs.loadRecentTeleportLocations(effectiveGridKey)
        host.lastSyncedMaturityRating.value = prefs.loadLastSyncedMaturityRating(activeGridScope)

        // Social & AO
        host.contacts.value = prefs.loadContacts(activeGridScope)
        host.chatLogsEnabled.value = prefs.chatLogsEnabled
        host.serverDmHistorySyncEnabled.value = prefs.serverDmHistorySyncEnabled
        host.session.setServerDmSyncEnabled(prefs.serverDmHistorySyncEnabled)
        host.chatTranslationTargetLanguage.value = prefs.chatTranslationTargetLanguage
        host.chatTranslationLocalAuto.value = prefs.chatTranslationLocalAuto
        host.chatTranslationAutoThreadIds.value = prefs.loadChatTranslationAutoThreadIds(activeGridScope)
        host.reloadPersistedGroupChatSilence(activeGridScope, clearUntilRelog = false)
        host.chatTranslationWifiOnly.value = prefs.chatTranslationWifiOnly
        host.chatAiDigestEnabled.value = prefs.chatAiDigestEnabled
        host.chatAiSmartReplyEnabled.value = prefs.chatAiSmartReplyEnabled
        host.chatAiSmartReplyAutoSend.value = prefs.chatAiSmartReplyAutoSend
        host.chatAiDigestUnreadThreshold.value = prefs.chatAiDigestUnreadThreshold
        host.chatAiWifiOnly.value = prefs.chatAiWifiOnly
        host.chatAiOptOutThreadIds.value = prefs.loadChatAiOptOutThreadIds(activeGridScope)
        host.notifyPrivateIm.value = prefs.notifyPrivateIm
        host.notifyGroupChat.value = prefs.notifyGroupChat
        host.notifyLocalChat.value = prefs.notifyLocalChat
        host.notifyInventoryOffers.value = prefs.notifyInventoryOffers
        host.notifyWorldAlerts.value = prefs.notifyWorldAlerts
        host.notifyRadarAlerts.value = prefs.notifyRadarAlerts
        host.notifyMcpApprovals.value = prefs.notifyMcpApprovals
        host.notifyEventReminders.value = prefs.notifyEventReminders
        host.radarAlertChatRange.value = prefs.radarAlertChatRange
        host.radarAlertDrawDistance.value = prefs.radarAlertDrawDistance
        host.radarAlertRegion.value = prefs.radarAlertRegion
        host.radarAlertLocalChat.value = prefs.radarAlertLocalChat
        host.radarAlertToast.value = prefs.radarAlertToast
        host.radarAlertSound.value = prefs.radarAlertSound
        host.notifyIncomingVoiceCalls.value = prefs.notifyIncomingVoiceCalls
        host.notifyMissedVoiceCalls.value = prefs.notifyMissedVoiceCalls
        host.notifyAppUpdates.value = prefs.notifyAppUpdates
        host.keywordAlertConfig.value = prefs.loadKeywordAlertConfig()
        syncNotificationTonesFromPrefs()
        host.rlvaEnabled.value = prefs.rlvaEnabled
        host.rlvaOwnerVerificationMode.value = prefs.rlvaOwnerVerificationMode
        val reloadedRlvaOwners = prefs.loadRlvaTrustedOwners(activeGridScope)
        host.rlvaTrustedOwners.value = reloadedRlvaOwners
        host.session.setRlvaEnabled(prefs.rlvaEnabled)
        host.session.setRlvaOwnerVerificationMode(prefs.rlvaOwnerVerificationMode)
        host.session.setRlvaTrustedOwners(reloadedRlvaOwners)
        val reloadedLovenseConfig = prefs.loadLovenseConfig(activeGridScope)
        host.lovenseConfig.value = reloadedLovenseConfig
        host.session.configureLovense(reloadedLovenseConfig)
        host.reloadAutomationPrefs(activeGridScope, cancelPendingTriggers = true)
        host.reloadAccountScopedPreferencesFromStore()
        host.session.updatePresenceConfig(
            host.session.presenceConfig.value.copy(
                awayMessage = prefs.awayMessage,
                busyMessage = prefs.busyMessage,
                busyAutoDeclineTp = prefs.busyAutoDeclineTp,
                autoAcceptFriendTp = prefs.autoAcceptFriendTp,
                busyExemptFriendsFromTpDecline = prefs.busyExemptFriendsFromTpDecline,
                busyAutoDeclineInventory = prefs.busyAutoDeclineInventory,
                autoAwayTimeoutSeconds = prefs.autoAwayTimeoutSeconds,
                autoAwayOnBackground = prefs.autoAwayOnBackground,
                autoResponseEnabled = prefs.autoResponseEnabled,
                autoResponseMessage = prefs.autoResponseMessage,
                autoResponseNonFriendsEnabled = prefs.autoResponseNonFriendsEnabled,
                autoResponseNonFriendsMessage = prefs.autoResponseNonFriendsMessage,
                autoResponseMutedEnabled = prefs.autoResponseMutedEnabled,
                autoResponseMutedMessage = prefs.autoResponseMutedMessage,
            ),
        )

        // Advanced & Storage (preserves disk caches and Keystore secrets)
        host.developerModeEnabled.value = prefs.developerModeEnabled
        host.performanceMonitorEnabled.value = prefs.performanceMonitorEnabled
        host.biometricPaymentConfirmEnabled.value = prefs.biometricPaymentConfirmEnabled
        host.biometricPaymentThresholdLinden.value = prefs.biometricPaymentThresholdLinden
        host.biometricSavedAccountUnlockEnabled.value = prefs.biometricSavedAccountUnlockEnabled
        host.autoBackupSettingsEnabled.value = prefs.autoBackupSettingsEnabled
        host.bugReporter.reloadPreferences()
        val scopePref = prefs.mcpAccessScope
        host.mcpAccessScope.value = scopePref
        host.mcpLanEnabled.value =
            scopePref == McpAccessScope.LAN || scopePref == McpAccessScope.REMOTE_PUBLIC
        host.mcpPublicEndpointUrl.value = prefs.mcpPublicEndpointUrl
        host.mcpRelayUrl.value = prefs.mcpRelayUrl
        host.mcpPort.value = prefs.mcpPort
        host.mcpPolicy.reloadPersistedPermissions(prefs.loadMcpToolPermissions())
        host.mcpAppFunctionsEnabled.value = prefs.mcpAppFunctionsEnabled
        host.syncAppFunctions(forcePushAll = true)

        val requestedExternal = prefs.cacheLocationExternal
        val effectiveExternal = requestedExternal && host.hasExternalCacheDir
        if (effectiveExternal != requestedExternal) {
            prefs.cacheLocationExternal = effectiveExternal
        }
        val targetLimitMb = prefs.cacheTotalLimitMb
        val targetAutoPurge = prefs.cacheAutoPurgeEnabled
        val targetMinFreeMb = prefs.cacheMinFreeDiskMb
        val bucketStates = CacheBucket.entries.associateWith { prefs.isCacheBucketEnabled(it) }
        host.cacheTotalLimitMb.value = targetLimitMb
        host.cacheAutoPurgeEnabled.value = targetAutoPurge
        host.cacheMinFreeDiskMb.value = targetMinFreeMb
        host.trackGridCacheJob(
            host.scope.launch(Dispatchers.IO) {
                host.withGridCacheLock {
                    if (syncActiveGrid) {
                        val switchedGrid = host.switchActiveGridCacheForResolvedGridLocked(
                            clearUntilRelogGroupSnoozes = false,
                        )
                        if (switchedGrid) {
                            host.reloadAccountScopedPreferencesFromStore()
                        }
                    }
                    try {
                        val _ = host.applyCacheLocationLocked(
                            requestedExternal = effectiveExternal,
                            updateOverview = false,
                        )
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        prefs.cacheLocationExternal = host.caches.overview().externalLocation
                        host.bugReporter.recordBreadcrumb(
                            "settings",
                            "Cache location migration skipped during settings reload: ${t.message ?: t::class.simpleName}",
                        )
                    }
                    host.caches.setTotalLimitMb(targetLimitMb)
                    host.caches.setDiskSpacePolicy(
                        DiskSpacePolicy(
                            minFreeDiskBytes = targetMinFreeMb.toLong() * AssetCacheManager.BYTES_PER_MIB,
                            autoPurgeEnabled = targetAutoPurge,
                        ),
                    )
                    for ((bucket, enabled) in bucketStates) {
                        host.caches.setBucketEnabled(bucket, enabled)
                    }
                    val newRoot = host.caches.rootDirectory()
                    val newStreamingEnabled = host.caches.isBucketEnabled(CacheBucket.STREAMING)
                    val newStreamingLimitBytes = host.caches.bucketLimitBytes(CacheBucket.STREAMING)
                    val needsStreamReset = host.streamingCache.willResetStreamingCache(
                        newRootDir = newRoot,
                        newStreamingLimitBytes = newStreamingLimitBytes,
                        newStreamingEnabled = newStreamingEnabled,
                    )
                    host.withStreamingCacheResetLocked(resetStreamingCache = needsStreamReset) {
                        host.streamingCache.reconfigure(
                            newRootDir = newRoot,
                            newStreamingLimitBytes = newStreamingLimitBytes,
                            newDownloadsLimitBytes = host.caches.bucketLimitBytes(CacheBucket.DOWNLOADS),
                            newStreamingEnabled = newStreamingEnabled,
                            newDownloadsEnabled = host.caches.isBucketEnabled(CacheBucket.DOWNLOADS),
                        )
                        host.caches.enforceGlobalBudget()
                        host.cacheOverview.value = host.caches.overview()
                    }
                }
            },
        )
    }

    private fun syncNotificationTonesFromPrefs() {
        val prefs = host.prefs
        val defaultNotificationConstant = android.provider.Settings.System.DEFAULT_NOTIFICATION_URI?.toString()
        val defaultRingtoneConstant = android.provider.Settings.System.DEFAULT_RINGTONE_URI?.toString()

        val previousTones = host.notificationToneUris.value
        val rawReloadedTones = BackgroundNotificationChannel.entries.associateWith { ch ->
            prefs.notificationToneUri(ch.channelId)
        }
        val optimisticReloadedTones = BackgroundNotificationChannel.entries.associateWith { ch ->
            normalizeNotificationToneUri(
                toneUri = rawReloadedTones[ch],
                systemDefaultUri = defaultNotificationConstant,
            )
        }
        host.notificationToneUris.value = optimisticReloadedTones
        for (channel in BackgroundNotificationChannel.entries) {
            val previousTone = normalizeNotificationToneUri(
                toneUri = previousTones[channel],
                systemDefaultUri = defaultNotificationConstant,
            )
            val optimisticNext = optimisticReloadedTones[channel]
            if (previousTone != optimisticNext) {
                val channelKey = channel.channelId
                val rawTargetTone = rawReloadedTones[channel]
                val seq = host.nextToneRequestSeq(channelKey)
                host.enqueueToneRotation(channelKey) {
                    val defaultNotificationUri = runCatching {
                        android.media.RingtoneManager.getDefaultUri(
                            android.media.RingtoneManager.TYPE_NOTIFICATION,
                        )?.toString()
                    }.getOrNull()
                    val cleanPrevious = normalizeNotificationToneUri(
                        toneUri = previousTone,
                        systemDefaultUri = defaultNotificationUri,
                    )
                    val cleanNext = normalizeNotificationToneUri(
                        toneUri = rawTargetTone,
                        systemDefaultUri = defaultNotificationUri,
                    )
                    if (cleanPrevious == cleanNext) {
                        if (host.isLatestToneRequest(channelKey, seq)) {
                            host.notificationToneUris.update { it + (channel to cleanNext) }
                        }
                        return@enqueueToneRotation
                    }
                    val previousRevision = (
                        host.notificationChannelRevisions.value[channel]
                            ?: prefs.notificationChannelRevision(channel.channelId)
                        ).coerceAtLeast(1)
                    val nextRevision = previousRevision + 1
                    host.withToneRotationLock {
                        if (host.isLatestToneRequest(channelKey, seq)) {
                            prefs.setNotificationToneUri(channel.channelId, cleanNext)
                            host.notificationToneUris.update { it + (channel to cleanNext) }
                        }
                    }
                    prefs.setNotificationChannelRevision(channel.channelId, nextRevision)
                    host.notificationChannelRevisions.update { it + (channel to nextRevision) }
                    host.backgroundNotifications.rotateChannelTone(
                        channel = channel,
                        previousRevision = previousRevision,
                        newRevision = nextRevision,
                        toneUri = cleanNext,
                    )
                }
            }
        }

        val previousVoiceTone = normalizeNotificationToneUri(
            toneUri = host.incomingVoiceCallRingtoneUri.value,
            systemDefaultUri = defaultRingtoneConstant,
        )
        val rawReloadedVoiceTone = prefs.incomingVoiceCallRingtoneUri
        val optimisticVoiceTone = normalizeNotificationToneUri(
            toneUri = rawReloadedVoiceTone,
            systemDefaultUri = defaultRingtoneConstant,
        )
        host.incomingVoiceCallRingtoneUri.value = optimisticVoiceTone
        if (previousVoiceTone != optimisticVoiceTone) {
            val channelKey = app.linkpoint.viewer.data.Prefs.INCOMING_VOICE_CALL_TONE_CHANNEL_ID
            val seq = host.nextToneRequestSeq(channelKey)
            host.enqueueToneRotation(channelKey) {
                val defaultRingtoneUri = runCatching {
                    android.media.RingtoneManager.getDefaultUri(
                        android.media.RingtoneManager.TYPE_RINGTONE,
                    )?.toString()
                }.getOrNull()
                val cleanPrevious = normalizeNotificationToneUri(
                    toneUri = previousVoiceTone,
                    systemDefaultUri = defaultRingtoneUri,
                )
                val cleanNext = normalizeNotificationToneUri(
                    toneUri = rawReloadedVoiceTone,
                    systemDefaultUri = defaultRingtoneUri,
                )
                if (cleanPrevious == cleanNext) {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        host.incomingVoiceCallRingtoneUri.value = cleanNext
                    }
                    return@enqueueToneRotation
                }
                val previousRevision = host.incomingVoiceCallChannelRevision.value
                    .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_INCOMING_CALL_CHANNEL_REVISION)
                val nextRevision = previousRevision + 1
                host.withToneRotationLock {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        prefs.incomingVoiceCallRingtoneUri = cleanNext
                        host.incomingVoiceCallRingtoneUri.value = cleanNext
                    }
                }
                prefs.incomingVoiceCallChannelRevision = nextRevision
                host.incomingVoiceCallChannelRevision.value = nextRevision
                val _ = app.linkpoint.viewer.voice.VoiceCallNotifications.rotateIncomingCallChannel(
                    context = host.app,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = cleanNext,
                )
            }
        }

        val previousMissedVoiceTone = normalizeNotificationToneUri(
            toneUri = host.missedVoiceCallToneUri.value,
            systemDefaultUri = defaultNotificationConstant,
        )
        val rawReloadedMissedVoiceTone = prefs.missedVoiceCallToneUri
        val optimisticMissedVoiceTone = normalizeNotificationToneUri(
            toneUri = rawReloadedMissedVoiceTone,
            systemDefaultUri = defaultNotificationConstant,
        )
        host.missedVoiceCallToneUri.value = optimisticMissedVoiceTone
        if (previousMissedVoiceTone != optimisticMissedVoiceTone) {
            val channelKey = app.linkpoint.viewer.data.Prefs.MISSED_VOICE_CALL_TONE_CHANNEL_ID
            val seq = host.nextToneRequestSeq(channelKey)
            host.enqueueToneRotation(channelKey) {
                val defaultNotificationUri = runCatching {
                    android.media.RingtoneManager.getDefaultUri(
                        android.media.RingtoneManager.TYPE_NOTIFICATION,
                    )?.toString()
                }.getOrNull()
                val cleanPrevious = normalizeNotificationToneUri(
                    toneUri = previousMissedVoiceTone,
                    systemDefaultUri = defaultNotificationUri,
                )
                val cleanNext = normalizeNotificationToneUri(
                    toneUri = rawReloadedMissedVoiceTone,
                    systemDefaultUri = defaultNotificationUri,
                )
                if (cleanPrevious == cleanNext) {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        host.missedVoiceCallToneUri.value = cleanNext
                    }
                    return@enqueueToneRotation
                }
                val previousRevision = host.missedVoiceCallChannelRevision.value
                    .coerceAtLeast(app.linkpoint.viewer.voice.VoiceCallNotifications.DEFAULT_MISSED_CALL_CHANNEL_REVISION)
                val nextRevision = previousRevision + 1
                host.withToneRotationLock {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        prefs.missedVoiceCallToneUri = cleanNext
                        host.missedVoiceCallToneUri.value = cleanNext
                    }
                }
                prefs.missedVoiceCallChannelRevision = nextRevision
                host.missedVoiceCallChannelRevision.value = nextRevision
                val _ = app.linkpoint.viewer.voice.VoiceCallNotifications.rotateMissedCallChannel(
                    context = host.app,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = cleanNext,
                )
            }
        }

        val previousAppUpdatesTone = normalizeNotificationToneUri(
            toneUri = host.appUpdatesToneUri.value,
            systemDefaultUri = defaultNotificationConstant,
        )
        val rawReloadedAppUpdatesTone = prefs.appUpdatesToneUri
        val optimisticAppUpdatesTone = normalizeNotificationToneUri(
            toneUri = rawReloadedAppUpdatesTone,
            systemDefaultUri = defaultNotificationConstant,
        )
        host.appUpdatesToneUri.value = optimisticAppUpdatesTone
        if (previousAppUpdatesTone != optimisticAppUpdatesTone) {
            val channelKey = app.linkpoint.viewer.data.Prefs.APP_UPDATES_TONE_CHANNEL_ID
            val seq = host.nextToneRequestSeq(channelKey)
            host.enqueueToneRotation(channelKey) {
                val defaultNotificationUri = runCatching {
                    android.media.RingtoneManager.getDefaultUri(
                        android.media.RingtoneManager.TYPE_NOTIFICATION,
                    )?.toString()
                }.getOrNull()
                val cleanPrevious = normalizeNotificationToneUri(
                    toneUri = previousAppUpdatesTone,
                    systemDefaultUri = defaultNotificationUri,
                )
                val cleanNext = normalizeNotificationToneUri(
                    toneUri = rawReloadedAppUpdatesTone,
                    systemDefaultUri = defaultNotificationUri,
                )
                if (cleanPrevious == cleanNext) {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        host.appUpdatesToneUri.value = cleanNext
                    }
                    return@enqueueToneRotation
                }
                val previousRevision = host.appUpdatesChannelRevision.value
                    .coerceAtLeast(app.linkpoint.viewer.update.UpdateNotifications.DEFAULT_CHANNEL_REVISION)
                val nextRevision = previousRevision + 1
                host.withToneRotationLock {
                    if (host.isLatestToneRequest(channelKey, seq)) {
                        prefs.appUpdatesToneUri = cleanNext
                        host.appUpdatesToneUri.value = cleanNext
                    }
                }
                prefs.appUpdatesChannelRevision = nextRevision
                host.appUpdatesChannelRevision.value = nextRevision
                val _ = app.linkpoint.viewer.update.UpdateNotifications.rotateChannel(
                    context = host.app,
                    previousRevision = previousRevision,
                    newRevision = nextRevision,
                    toneUri = cleanNext,
                )
            }
        }
    }

    fun exportSettingsBackupJson(
        categories: Set<SettingsCategory> = SettingsCategory.entries.toSet(),
    ): String {
        val doc = host.prefs.exportSettingsBackup(
            appVersion = AppVersion.read(host.app).versionName,
            categories = categories,
        )
        return SettingsBackupCodec.encode(doc)
    }

    fun importSettingsBackup(
        document: SettingsBackupDocument,
        selectedCategories: Set<SettingsCategory>,
    ): SettingsImportResult {
        host.advanceAllToneRequestSeqs()
        val result = host.prefs.importSettingsBackup(
            document = document,
            selectedCategories = selectedCategories,
            syncActiveGridCacheKey = !host.isAnySessionActiveOrReconnecting(),
        )
        reloadPreferencesFromStore(
            syncActiveGrid = SettingsCategory.GRIDS_NAVIGATION in result.appliedCategories,
        )
        host.bugReporter.recordBreadcrumb(
            "settings",
            "Restored ${result.appliedEntryCount} settings across ${result.appliedCategories.size} categories",
        )
        return result
    }

    fun resetSettingsCategories(categories: Set<SettingsCategory>): SettingsRollbackSnapshot {
        host.advanceAllToneRequestSeqs()
        val rollback = host.prefs.resetSettingsCategories(
            categories = categories,
            syncActiveGridCacheKey = !host.isAnySessionActiveOrReconnecting(),
        )
        reloadPreferencesFromStore(
            syncActiveGrid = SettingsCategory.GRIDS_NAVIGATION in categories,
        )
        host.bugReporter.recordBreadcrumb(
            "settings",
            "Reset ${categories.size} settings categories (${rollback.totalAffectedEntries} stored entries)",
        )
        return rollback
    }

    fun restoreSettingsRollback(snapshot: SettingsRollbackSnapshot) {
        host.advanceAllToneRequestSeqs()
        host.prefs.restoreSettingsRollback(
            snapshot = snapshot,
            syncActiveGridCacheKey = !host.isAnySessionActiveOrReconnecting(),
        )
        reloadPreferencesFromStore(
            syncActiveGrid = SettingsCategory.GRIDS_NAVIGATION in snapshot.categories,
        )
        host.bugReporter.recordBreadcrumb(
            "settings",
            "Undid settings change across ${snapshot.categories.size} categories",
        )
    }
}
