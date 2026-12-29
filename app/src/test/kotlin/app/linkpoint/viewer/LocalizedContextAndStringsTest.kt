package app.linkpoint.viewer

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import app.linkpoint.core.model.PendingOffer
import app.linkpoint.core.model.ScriptDialog
import app.linkpoint.core.model.ScriptPermissionPrompt
import app.linkpoint.core.tools.PresenceStatus
import app.linkpoint.core.voice.IncomingVoiceCall
import app.linkpoint.viewer.notifications.DirectReplyTarget
import app.linkpoint.viewer.tiles.mapAwayTileState
import app.linkpoint.viewer.tiles.mapVoiceMuteTileState
import app.linkpoint.viewer.voice.VoiceCallNotifications
import app.linkpoint.viewer.widgets.mapWidgetPresentation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.regex.Pattern

class LocalizedContextAndStringsTest {

    private class FakeContext : ContextWrapper(null)

    @Test
    fun localizedContextProviderWrapsOnApi26To32WhenStoredTagsPresent() {
        val base: Context = FakeContext()
        val wrapped: Context = FakeContext()
        var capturedTags: String? = null

        val result = LocalizedContextProvider.wrapInternal(
            context = base,
            sdkInt = Build.VERSION_CODES.S_V2, // API 32
            storedLocaleTagsProvider = { " ja-JP , en-US " },
            createConfigContext = { ctx, tags ->
                assertSame(base, ctx)
                capturedTags = tags
                wrapped
            },
        )

        assertSame(wrapped, result)
        assertEquals("ja-JP,en-US", capturedTags)
    }

    @Test
    fun localizedContextProviderReturnsBaseOnApi26To32WhenStoredTagsBlank() {
        val base: Context = FakeContext()
        var createCalled = false

        val result = LocalizedContextProvider.wrapInternal(
            context = base,
            sdkInt = Build.VERSION_CODES.O, // API 26
            storedLocaleTagsProvider = { "   " },
            createConfigContext = { _, _ ->
                createCalled = true
                FakeContext()
            },
        )

        assertSame(base, result)
        assertFalse(createCalled)
    }

    @Test
    fun localizedContextProviderDelegatesToLocaleManagerOnApi33Plus() {
        val base: Context = FakeContext()
        var createCalled = false

        val result = LocalizedContextProvider.wrapInternal(
            context = base,
            sdkInt = Build.VERSION_CODES.TIRAMISU, // API 33
            storedLocaleTagsProvider = { "fr-FR" },
            createConfigContext = { _, _ ->
                createCalled = true
                FakeContext()
            },
        )

        assertSame(base, result)
        assertFalse(createCalled)
    }

    @Test
    fun activeLocaleTagPrefersLocaleManagerOnApi33AndStoredPrefsOnApi26To32() {
        val api33Tag = LocalizedContextProvider.activeLocaleTagInternal(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            systemLocaleManagerTagsProvider = { "es-ES" },
            storedLocaleTagsProvider = { "de-DE" },
            contextConfigTagsProvider = { "en-US" },
            defaultLocaleTagProvider = { "en-US" },
        )
        assertEquals("es-ES", api33Tag)

        val api32Tag = LocalizedContextProvider.activeLocaleTagInternal(
            sdkInt = Build.VERSION_CODES.S_V2,
            systemLocaleManagerTagsProvider = { "es-ES" },
            storedLocaleTagsProvider = { "de-DE" },
            contextConfigTagsProvider = { "en-US" },
            defaultLocaleTagProvider = { "en-US" },
        )
        assertEquals("de-DE", api32Tag)

        val fallbackTag = LocalizedContextProvider.activeLocaleTagInternal(
            sdkInt = Build.VERSION_CODES.TIRAMISU,
            systemLocaleManagerTagsProvider = { "" },
            storedLocaleTagsProvider = { "" },
            contextConfigTagsProvider = { "pt-BR" },
            defaultLocaleTagProvider = { "en-US" },
        )
        assertEquals("pt-BR", fallbackTag)
    }

    @Test
    fun androidBackgroundNotificationPosterReRegistersChannelsOnLocaleChange() {
        var currentLocale = "en-US"
        val deletedLegacyIds = mutableListOf<String>()
        val createdChannels = mutableListOf<BackgroundNotificationChannel>()

        val poster = AndroidBackgroundNotificationPoster(
            context = FakeContext(),
            channelConfigProvider = { BackgroundNotificationChannelConfig() },
            localeTagProvider = { currentLocale },
            deleteChannelOverride = { legacyId -> deletedLegacyIds += legacyId },
            createChannelOverride = { ch -> createdChannels += ch },
        )

        // Initial registration
        poster.ensureChannelsRegistered()
        assertEquals("en-US", poster.registeredLocaleTag)
        assertEquals(BackgroundNotificationManager.LEGACY_CHANNEL_IDS, deletedLegacyIds)
        assertEquals(BackgroundNotificationChannel.entries, createdChannels)

        // Same locale is a no-op
        deletedLegacyIds.clear()
        createdChannels.clear()
        poster.ensureChannelsRegistered()
        assertTrue(deletedLegacyIds.isEmpty())
        assertTrue(createdChannels.isEmpty())

        // Changing locale re-registers all channels and preserves legacy cleanup
        currentLocale = "ja-JP"
        poster.ensureChannelsRegistered()
        assertEquals("ja-JP", poster.registeredLocaleTag)
        assertEquals(BackgroundNotificationManager.LEGACY_CHANNEL_IDS, deletedLegacyIds)
        assertEquals(BackgroundNotificationChannel.entries, createdChannels)
    }

    @Test
    fun localeRefreshCoordinatorInvokesAllTargetsEvenWhenOneFails() {
        val invoked = mutableListOf<String>()

        LocaleRefreshCoordinator.refreshInternal(
            refreshBackgroundNotifications = {
                invoked += "background"
                error("simulated failure")
            },
            refreshVoiceCallNotifications = { invoked += "voice" },
            refreshUpdateNotifications = { invoked += "update_notifications" },
            refreshViewerService = { invoked += "viewer" },
            refreshParcelAudioMedia = { invoked += "parcel_audio_media" },
            refreshVoiceLiveCaptions = { invoked += "voice_live_captions" },
            refreshLocalGridService = { invoked += "local_grid" },
            refreshMcpBridgeService = { invoked += "mcp" },
            refreshPresenceWidget = { invoked += "widget" },
            refreshQuickSettingsTiles = { invoked += "tiles" },
            refreshLauncherShortcuts = { invoked += "shortcuts" },
        )

        assertEquals(
            listOf(
                "background",
                "voice",
                "update_notifications",
                "viewer",
                "parcel_audio_media",
                "voice_live_captions",
                "local_grid",
                "mcp",
                "widget",
                "tiles",
                "shortcuts",
            ),
            invoked,
        )
    }

    @Test
    fun voiceCallNotificationsFormatLocalizedStringsForIncomingAndMissedCalls() {
        val p2pCall = IncomingVoiceCall(
            callId = "call-1",
            sessionId = UUID.randomUUID(),
            callerName = "Alice Resident",
            isGroupCall = false,
        )
        val incomingP2p = VoiceCallNotifications.formatIncomingCallNotificationText(
            call = p2pCall,
            incomingCallTitle = "مكالمة صوتية واردة",
            incomingGroupCallTitle = "مكالمة مجموعة واردة",
        )
        assertEquals("Alice Resident", incomingP2p.title)
        assertEquals("مكالمة صوتية واردة", incomingP2p.subtitle)

        val groupCall = IncomingVoiceCall(
            callId = "call-2",
            sessionId = UUID.randomUUID(),
            callerName = "Bob",
            sessionName = "Builders Guild",
            isGroupCall = true,
        )
        val incomingGroup = VoiceCallNotifications.formatIncomingCallNotificationText(
            call = groupCall,
            incomingCallTitle = "着信音声通話",
            incomingGroupCallTitle = "グループ通話の着信",
        )
        assertEquals("Builders Guild", incomingGroup.title)
        assertEquals("グループ通話の着信 · Bob", incomingGroup.subtitle)

        val unknownCaller = IncomingVoiceCall(
            callId = "call-3",
            sessionId = UUID.randomUUID(),
            callerName = "—",
            sessionName = "",
            isGroupCall = false,
        )
        val missedUnknown = VoiceCallNotifications.formatMissedCallNotificationText(
            call = unknownCaller,
            missedCallTitle = "Llamada perdida",
            missedGroupCallTitle = "Llamada de grupo perdida",
        )
        assertEquals("Llamada perdida", missedUnknown.title)
        assertEquals("Llamada perdida", missedUnknown.subtitle)

        val missedGroup = VoiceCallNotifications.formatMissedCallNotificationText(
            call = groupCall,
            missedCallTitle = "Llamada perdida",
            missedGroupCallTitle = "Llamada de grupo perdida",
        )
        assertEquals("Llamada de grupo perdida", missedGroup.title)
        assertEquals("Builders Guild · Bob", missedGroup.subtitle)
    }

    @Test
    fun connectionNotificationInfoRendersLocalizedStrings() {
        val frStrings = ConnectionNotificationStrings(
            appName = "Linkpoint",
            connectedFallbackTitle = "Linkpoint est connecte",
            titleConnectedGrid = { app, grid -> "$app · $grid" },
            titleConnectingGrid = { app, grid -> "$app · Connexion a $grid" },
            titleConnecting = { app -> "$app · Connexion" },
            titleReconnectingGrid = { app, grid -> "$app · Reconnexion ($grid)" },
            titleReconnecting = { app -> "$app · Reconnexion" },
            titleDisconnecting = { app -> "$app · Deconnexion" },
            statusRegion = { region -> "Region : $region" },
            statusConnected = "Connecte",
            statusConnectingRegion = { region -> "Connexion a $region…" },
            statusConnectingGrid = "Connexion a la grille…",
            statusReconnectingRegion = { region -> "Reconnexion a $region…" },
            statusReconnecting = "Reconnexion…",
            statusDisconnecting = "Deconnexion…",
            statusDisconnected = "Deconnecte",
            statusAudioMuted = "Audio coupe",
            statusVoiceActive = "Voix active",
            statusMusicPlaying = "Musique en cours",
        )

        val connected = ConnectionNotificationInfo(
            connectionState = ConnectionState.CONNECTED,
            gridName = "Second Life",
            regionName = "Ahern",
            voiceActive = true,
            masterMuted = true,
        )
        assertEquals("Linkpoint · Second Life", connected.formatTitle(frStrings))
        assertEquals("Region : Ahern • Audio coupe • Voix active", connected.formatContentText(frStrings))

        val reconnecting = ConnectionNotificationInfo(
            connectionState = ConnectionState.RECONNECTING,
            gridName = "Second Life",
            regionName = "Ahern",
        )
        assertEquals("Linkpoint · Reconnexion (Second Life)", reconnecting.formatTitle(frStrings))
        assertEquals("Reconnexion a Ahern…", reconnecting.formatContentText(frStrings))
    }

    @Test
    fun backgroundNotificationFormattersRenderLocalizedStrings() {
        val esStrings = BackgroundNotificationStrings(
            fallbackResident = "Residente",
            fallbackScriptedObject = "Objeto con script",
            fallbackNearby = "Cerca",
            localChatTitle = "Chat local",
            fallbackGroup = "Grupo",
            fallbackMember = "Miembro",
            worldAlertsTitle = "Alertas del mundo",
            groupNoticeSubject = { subject -> "[Aviso] $subject" },
            groupNoticeEmpty = "[Aviso de grupo]",
            offerLureFallback = "Ofrecio un teletransporte",
            offerLure = { from, text -> "Invitacion de teletransporte de $from: $text" },
            offerTeleportRequestFallback = "Solicito un teletransporte",
            offerTeleportRequest = { from, text -> "Solicitud de teletransporte de $from: $text" },
            offerFriend = { from -> "Solicitud de amistad de $from" },
            offerInventoryItemFallback = "Objeto",
            offerInventory = { type, from, text -> "$type de $from: $text" },
            offerGroupInvite = { group, from -> "Invitacion al grupo $group de $from" },
            dialogMessageFallback = "Menu de script esperando respuesta",
            permissionFallback = "Permiso de script",
            permissionDebit = { obj, perms -> "Aviso de debito L\$ ($obj): $perms" },
            permissionRequest = { obj, perms -> "Solicitud de permiso ($obj): $perms" },
            worldAlertFallback = "Alerta del mundo",
        )

        val notice = GroupNotice(
            id = UUID.randomUUID(),
            groupId = UUID.randomUUID(),
            groupName = "Builders",
            senderName = "Host",
            subject = "Reunion",
            body = "Empieza ahora",
            timestampMs = 1000L,
        )
        assertEquals(
            "[Aviso] Reunion — Empieza ahora",
            BackgroundNotificationManager.formatGroupNoticeLine(notice, esStrings),
        )

        val lure = PendingOffer.Lure(id = UUID.randomUUID(), fromName = "", text = "")
        assertEquals(
            "Invitacion de teletransporte de Residente: Ofrecio un teletransporte",
            BackgroundNotificationManager.formatOfferLine(lure, esStrings),
        )

        val dialog = ScriptDialog(
            objectId = UUID.randomUUID(),
            objectName = "",
            ownerName = "",
            message = "",
            channel = -1,
            imageId = UUID(0L, 0L),
            buttons = emptyList(),
            receivedAt = 1000L,
        )
        assertEquals(
            "Objeto con script: Menu de script esperando respuesta",
            BackgroundNotificationManager.formatDialogLine(dialog, esStrings),
        )

        val perm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "",
            objectOwner = "",
            questions = ScriptPermissionPrompt.PERM_DEBIT,
            receivedAt = 1000L,
        )
        assertTrue(
            BackgroundNotificationManager.formatPermissionLine(perm, esStrings)
                .startsWith("Aviso de debito L\$ (Objeto con script): "),
        )

        val nonDebitPerm = ScriptPermissionPrompt(
            taskId = UUID.randomUUID(),
            itemId = UUID.randomUUID(),
            objectName = "",
            objectOwner = "",
            questions = ScriptPermissionPrompt.PERM_TRIGGER_ANIMATION,
            receivedAt = 1000L,
        )
        assertTrue(
            BackgroundNotificationManager.formatPermissionLine(nonDebitPerm, esStrings)
                .startsWith("Solicitud de permiso (Objeto con script): "),
        )

        val record = NotificationRecord(
            id = "n1",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.SIMULATOR_ALERT,
            title = "",
            body = "",
            timestampMs = 1000L,
            status = NotificationStatus.UNREAD,
        )
        assertEquals(
            "Alerta del mundo",
            BackgroundNotificationManager.formatNotificationRecordLine(record, esStrings),
        )
    }

    @Test
    fun widgetAndQuickSettingsTileMappersRenderLocalizedStrings() {
        val presentation = mapWidgetPresentation(
            SessionPresenceSnapshot(
                connected = true,
                regionName = "Ahern",
                onlineFriendsCount = 3,
                unreadImCount = 2,
                presenceStatus = PresenceStatus.AWAY,
            ),
        )
        assertEquals("Ahern", presentation.regionName)
        assertEquals(R.string.presence_status_away, presentation.statusBadgeRes)
        assertEquals(3, presentation.onlineFriendsCount)

        val voiceState = mapVoiceMuteTileState(
            SessionPresenceSnapshot(connected = true, voiceActive = true, voiceMuted = true),
        )
        assertEquals(R.string.qs_tile_voice_mute_label, voiceState.labelRes)
        assertEquals(R.string.voice_status_muted, voiceState.subtitleRes)

        val awayState = mapAwayTileState(
            SessionPresenceSnapshot(connected = true, presenceStatus = PresenceStatus.ONLINE),
        )
        assertEquals(R.string.qs_tile_away_label, awayState.labelRes)
        assertEquals(R.string.presence_status_online, awayState.subtitleRes)
    }

    @Test
    fun directReplyTargetUsesLocalizedFallbackTitle() {
        val privateTarget = DirectReplyTarget.PrivateIm(
            peerId = UUID.randomUUID(),
            sessionId = null,
            peerName = "   ",
        )
        assertEquals("Privater Chat", privateTarget.resolveConversationTitle("Privater Chat", "Gruppenchat"))

        val groupTarget = DirectReplyTarget.GroupChat(
            groupId = UUID.randomUUID(),
            groupName = "",
        )
        assertEquals("Gruppenchat", groupTarget.resolveConversationTitle("Privater Chat", "Gruppenchat"))
    }

    @Test
    fun xmlResourcesAndChannelIdsMatchRequirements() {
        val repoRoot = resolveRepoRoot()
        val mainSrc = File(repoRoot, "app/src/main/kotlin/app/linkpoint/viewer")
        val resValues = File(repoRoot, "app/src/main/res/values")

        // Verify all required channel IDs remain intact.
        val allSources = listOf(
            "ViewerService.kt",
            "LocalGridService.kt",
            "McpBridgeService.kt",
            "BackgroundNotificationManager.kt",
            "update/UpdateNotifications.kt",
        ).joinToString("\n") { readSource(File(mainSrc, it)) }

        listOf(
            "\"connection\"",
            "\"local_grid\"",
            "\"mcp_bridge\"",
            "\"private_im\"",
            "\"group_chat\"",
            "\"local_chat\"",
            "\"world_alerts\"",
            "\"app_updates\"",
        ).forEach { expectedId ->
            assertTrue("Missing preserved channel ID $expectedId", expectedId in allSources)
        }

        // Verify MainActivity and BubbleChatActivity do not migrate to AppCompatActivity and appcompat is not added.
        val mainActivitySrc = readSource(File(mainSrc, "MainActivity.kt"))
        assertTrue("ComponentActivity" in mainActivitySrc || "FragmentActivity" in mainActivitySrc)
        assertFalse("AppCompatActivity" in mainActivitySrc)
        val bubbleActivitySrc = readSource(File(mainSrc, "BubbleChatActivity.kt"))
        assertFalse("AppCompatActivity" in bubbleActivitySrc)
        listOf(
            "ComponentActivity",
            "override fun attachBaseContext",
            "host.appLanguageTag.drop(1)",
            "LocalLayoutDirection provides resolvedLayoutDirection",
        ).forEach { token ->
            assertTrue("Missing $token in BubbleChatActivity.kt", token in bubbleActivitySrc)
        }
        val appBuildGradle = readSource(File(repoRoot, "app/build.gradle.kts"))
        assertFalse("appcompat" in appBuildGradle)

        // Verify every target Android surface uses LocalizedContextProvider or AppLocaleController.wrapContext.
        val targetFiles = listOf(
            "BubbleChatActivity.kt",
            "LauncherShortcutPublisher.kt",
            "LocalGridService.kt",
            "McpBridgeService.kt",
            "ViewerService.kt",
            "SessionServiceSupport.kt",
            "BackgroundNotificationManager.kt",
            "voice/VoiceCallNotifications.kt",
            "update/UpdateNotifications.kt",
            "widgets/PresenceGlanceWidget.kt",
            "tiles/LinkpointQuickSettingsTiles.kt",
            "notifications/ChatDirectReplyReceiver.kt",
        )
        targetFiles.forEach { relPath ->
            val src = readSource(File(mainSrc, relPath))
            assertTrue(
                "Expected $relPath to resolve localized resources via LocalizedContextProvider or AppLocaleController.wrapContext",
                "LocalizedContextProvider" in src || "AppLocaleController.wrapContext" in src,
            )
        }

        // Verify all 11 supported locale resource files define dynamic shortcut long labels.
        val resDir = File(repoRoot, "app/src/main/res")
        SUPPORTED_LOCALE_FOLDERS.forEach { folder ->
            val xml = readSource(File(resDir, "$folder/strings.xml"))
            listOf("shortcut_switch_account_long", "shortcut_teleport_landmark_long").forEach { key ->
                assertTrue(
                    "Missing $key in $folder/strings.xml",
                    """name="$key"""" in xml,
                )
            }
        }

        // Verify all R.string.* and R.plurals.* referenced in modified files exist in values XML.
        val allXml = loadLocaleStringsXml(resValues)
        val declaredStrings = extractMatches(DECLARED_STRING_PATTERN, allXml)
        val declaredPlurals = extractMatches(DECLARED_PLURAL_PATTERN, allXml)

        for (relPath in targetFiles) {
            val src = readSource(File(mainSrc, relPath))
            for (key in extractMatches(STRING_REF_PATTERN, src)) {
                assertTrue("Missing <string name=\"$key\"> referenced in $relPath", key in declaredStrings)
            }
            for (key in extractMatches(PLURALS_REF_PATTERN, src)) {
                assertTrue("Missing <plurals name=\"$key\"> referenced in $relPath", key in declaredPlurals)
            }
        }
    }

    @Test
    fun uiScreensContainNoHardcodedLiteralsInTrackedComposeApis() {
        val repoRoot = resolveRepoRoot()
        val uiDir = File(repoRoot, "app/src/main/kotlin/app/linkpoint/viewer/ui")
        val violations = mutableListOf<String>()

        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .sortedBy { it.path }
            .forEach { file ->
                val relPath = file.relativeTo(repoRoot).path
                val found = findHardcodedUiApiLiterals(readSource(file))
                found.forEach { detail ->
                    violations += "$relPath: $detail"
                }
            }

        assertTrue(
            "Found hardcoded UI literals in tracked Compose APIs:\n${violations.joinToString("\n")}",
            violations.isEmpty(),
        )
    }

    @Test
    fun hardcodedUiApiLiteralScannerFlagsViolationsInFixtures() {
        val badFixture = """
            val actions = listOf(
                OverflowMenuAction(
                    label = "Notifications",
                    testTag = "top_bar_notifications",
                    onClick = { doSomething("internal_tag") },
                ),
            )
            LinkpointStateBlock(
                title = "Empty list",
                message = "No contacts yet",
            )
            RlvaLockedScreenPlaceholder(
                title = "World Map",
                message = "World map is locked by RLVa (@showworldmap).",
                testTag = "rlva_map_lock",
            )
            statusMsg = "Teleport offer sent"
            statusMessage = error.message ?: "Discarded unsaved changes"
            setStatus(err.message ?: "Failed to update profile")
            val state = ResourceLoadState.Error(err.message ?: "Request failed")
        """.trimIndent()

        val violations = findHardcodedUiApiLiterals(badFixture)
        val expectedLiterals = listOf(
            "Notifications",
            "Empty list",
            "No contacts yet",
            "World Map",
            "World map is locked by RLVa (@showworldmap).",
            "Teleport offer sent",
            "Discarded unsaved changes",
            "Failed to update profile",
            "Request failed",
        )
        expectedLiterals.forEach { expected ->
            assertTrue(
                "Expected scanner to flag \"$expected\" but got: $violations",
                violations.any { expected in it },
            )
        }
        assertFalse(
            "Scanner must not flag testTag literals: $violations",
            violations.any { "top_bar_notifications" in it || "rlva_map_lock" in it },
        )
        assertFalse(
            "Scanner must not flag lambda body strings: $violations",
            violations.any { "internal_tag" in it },
        )

        val goodFixture = """
            val actions = listOf(
                OverflowMenuAction(
                    label = stringResource(R.string.shell_notification_center_notifications),
                    testTag = "top_bar_notifications",
                    onClick = { doSomething("internal_tag") },
                ),
            )
            LinkpointStateBlock(
                message = stringResource(
                    if (activeTab == "online") R.string.people_empty_online else R.string.people_empty_offline,
                ),
                modifier = Modifier.testTag("people_empty_state"),
            )
            RlvaLockedScreenPlaceholder(
                title = stringResource(R.string.world_minimap_world_map),
                message = stringResource(R.string.world_map_rlva_locked_map_message, "@showworldmap"),
                testTag = "rlva_map_lock",
            )
            statusMsg = context.getString(R.string.world_action_teleport_offer_sent)
            statusMessage = ""
            statusMessage = null
            setStatus(err.message ?: context.getString(R.string.social_profile_update_failed))
            val state = ResourceLoadState.Error(err.message ?: context.getString(R.string.world_action_request_failed))
        """.trimIndent()

        val goodViolations = findHardcodedUiApiLiterals(goodFixture)
        assertTrue("Expected zero violations for localized fixture, got: $goodViolations", goodViolations.isEmpty())
    }

    @Test
    fun auditedUiScreenStringKeysExistInAllSupportedLocales() {
        val repoRoot = resolveRepoRoot()
        val mainSrc = File(repoRoot, "app/src/main/kotlin/app/linkpoint/viewer")
        val resDir = File(repoRoot, "app/src/main/res")

        val baseXml = loadLocaleStringsXml(File(resDir, "values"))
        val nonTranslatableKeys = extractMatches(NON_TRANSLATABLE_STRING_PATTERN, baseXml)

        val localeKeys = SUPPORTED_LOCALE_FOLDERS.associateWith { folder ->
            extractMatches(DECLARED_STRING_PATTERN, loadLocaleStringsXml(File(resDir, folder)))
        }

        val missing = mutableListOf<String>()
        for (relPath in AUDITED_UI_SCREEN_FILES) {
            val src = readSource(File(mainSrc, relPath))
            val referencedKeys = extractMatches(STRING_REF_PATTERN, src)
            for (key in referencedKeys) {
                for (folder in SUPPORTED_LOCALE_FOLDERS) {
                    if (folder != "values" && key in nonTranslatableKeys) continue
                    val declared = localeKeys[folder].orEmpty()
                    if (key !in declared) {
                        missing += "$folder missing <string name=\"$key\"> (referenced in $relPath)"
                    }
                }
            }
        }

        assertTrue(
            "Missing localized string keys across supported locales:\n${missing.joinToString("\n")}",
            missing.isEmpty(),
        )
    }

    internal fun findHardcodedUiApiLiterals(source: String): List<String> {
        val cleaned = stripComments(source)
        val violations = mutableListOf<String>()

        // 1. Scan call-site APIs: OverflowMenuAction, LinkpointStateBlock, RlvaLockedScreenPlaceholder,
        //    setStatus, and ResourceLoadState.Error
        val callMatcher = TRACKED_CALL_PATTERN.matcher(cleaned)
        while (callMatcher.find()) {
            val apiName = callMatcher.group(1)
            val openParenIdx = callMatcher.end() - 1
            val closeParenIdx = findMatchingClose(cleaned, openParenIdx, '(', ')') ?: continue
            val argsSlice = cleaned.slice((openParenIdx + 1) until closeParenIdx)
            val lineNumber = countLinesBefore(cleaned, callMatcher.start())
            val sanitizedArgs = stripNonUiCallArguments(argsSlice)
            for (literal in extractSuspiciousStringLiterals(sanitizedArgs)) {
                violations += "L$lineNumber $apiName: \"$literal\""
            }
        }

        // 2. Scan statusMsg / statusMessage assignments
        val assignMatcher = STATUS_ASSIGN_PATTERN.matcher(cleaned)
        while (assignMatcher.find()) {
            val varName = assignMatcher.group(1)
            val rhsStart = assignMatcher.end()
            val rhsEnd = findStatementEnd(cleaned, rhsStart)
            val rhsSlice = cleaned.slice(rhsStart until rhsEnd)
            val lineNumber = countLinesBefore(cleaned, assignMatcher.start())
            val sanitizedRhs = stripNonUiCallArguments(rhsSlice)
            for (literal in extractSuspiciousStringLiterals(sanitizedRhs)) {
                violations += "L$lineNumber $varName: \"$literal\""
            }
        }

        return violations
    }

    private fun stripNonUiCallArguments(snippet: String): String {
        var result = stripBalancedBlocks(snippet, '{', '}')
        // Remove stringResource(...), pluralStringResource(...), getString(...) calls (their format args may be tokens like "@showinv")
        var changed = true
        while (changed) {
            changed = false
            val m = LOCALIZED_LOOKUP_PATTERN.matcher(result)
            if (m.find()) {
                val openIdx = m.end() - 1
                val closeIdx = findMatchingClose(result, openIdx, '(', ')')
                if (closeIdx != null) {
                    result = result.removeRange(m.start(), closeIdx + 1)
                    changed = true
                }
            }
        }
        // Remove testTag = "...", Modifier.testTag("..."), and equality/inequality comparison operands (e.g. tab == "online")
        result = TEST_TAG_ARG_PATTERN.matcher(result).replaceAll("")
        result = DOT_TEST_TAG_PATTERN.matcher(result).replaceAll("")
        result = COMPARISON_LITERAL_PATTERN.matcher(result).replaceAll("")
        return result
    }

    private fun extractSuspiciousStringLiterals(snippet: String): List<String> {
        val found = mutableListOf<String>()
        val m = DOUBLE_QUOTED_LITERAL_PATTERN.matcher(snippet)
        while (m.find()) {
            val raw = m.group(1) ?: continue
            // Strip Kotlin string template interpolations like ${foo} or $bar before checking for hardcoded prose
            val staticText = TEMPLATE_INTERPOLATION_PATTERN.matcher(raw).replaceAll("").trim()
            if (staticText.isEmpty()) continue
            if (LETTER_PATTERN.matcher(staticText).find()) {
                found += raw
            }
        }
        return found
    }

    private fun stripComments(source: String): String {
        val out = StringBuilder(source.length)
        var i = 0
        var inString = false
        while (i < source.length) {
            val c = source[i]
            if (inString) {
                out.append(c)
                if (c == '\\' && i + 1 < source.length) {
                    out.append(source[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
                continue
            }
            if (c == '/' && i + 1 < source.length && source[i + 1] == '/') {
                while (i < source.length && source[i] != '\n') i++
                continue
            }
            if (c == '/' && i + 1 < source.length && source[i + 1] == '*') {
                i += 2
                while (i + 1 < source.length && !(source[i] == '*' && source[i + 1] == '/')) {
                    if (source[i] == '\n') out.append('\n')
                    i++
                }
                i += 2
                continue
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun stripBalancedBlocks(text: String, openChar: Char, closeChar: Char): String {
        val out = StringBuilder(text.length)
        var i = 0
        var inString = false
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                out.append(c)
                if (c == '\\' && i + 1 < text.length) {
                    out.append(text[i + 1])
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
                continue
            }
            if (c == openChar) {
                val endIdx = findMatchingClose(text, i, openChar, closeChar)
                if (endIdx != null) {
                    i = endIdx + 1
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun findMatchingClose(text: String, openIdx: Int, openChar: Char, closeChar: Char): Int? {
        var depth = 0
        var inString = false
        var i = openIdx
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\' && i + 1 < text.length) {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') {
                inString = true
            } else if (c == openChar) {
                depth++
            } else if (c == closeChar) {
                depth--
                if (depth == 0) return i
            }
            i++
        }
        return null
    }

    private fun findStatementEnd(text: String, startIdx: Int): Int {
        var parenDepth = 0
        var braceDepth = 0
        var bracketDepth = 0
        var inString = false
        var i = startIdx
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                if (c == '\\' && i + 1 < text.length) {
                    i += 2
                    continue
                }
                if (c == '"') inString = false
                i++
                continue
            }
            when (c) {
                '"' -> inString = true

                '(' -> parenDepth++

                ')' -> if (parenDepth > 0) parenDepth-- else return i

                '{' -> braceDepth++

                '}' -> if (braceDepth > 0) braceDepth-- else return i

                '[' -> bracketDepth++

                ']' -> if (bracketDepth > 0) bracketDepth-- else return i

                '\n', ';' -> if (parenDepth == 0 && braceDepth == 0 && bracketDepth == 0) {
                    // Continue across lines if the next non-blank line continues an expression (e.g. `?:` or `+`)
                    val trimmedBefore = text.slice(startIdx until i).trimEnd()
                    if (trimmedBefore.endsWith("?:") || trimmedBefore.endsWith("+") || trimmedBefore.endsWith("=")) {
                        i++
                        continue
                    }
                    return i
                }
            }
            i++
        }
        return text.length
    }

    private fun countLinesBefore(text: String, offset: Int): Int {
        var lines = 1
        for (i in 0 until offset.coerceAtMost(text.length)) {
            if (text[i] == '\n') lines++
        }
        return lines
    }

    private fun loadLocaleStringsXml(localeDir: File): String = localeDir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }
        .orEmpty()
        .sortedBy { it.name }
        .joinToString("\n") { readSource(it) }

    private fun extractMatches(pattern: Pattern, input: String): Set<String> {
        val result = linkedSetOf<String>()
        val m = pattern.matcher(input)
        while (m.find()) {
            for (g in 1..m.groupCount()) {
                val value = m.group(g)
                if (value != null) {
                    result += value
                    break
                }
            }
        }
        return result
    }

    private fun readSource(file: File): String = file.readText()

    private fun resolveRepoRoot(): File {
        var dir = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(4) {
            if (File(dir, "app/src/main/res/values").isDirectory) return dir
            dir = dir.parentFile ?: return dir
        }
        return File("/app/Linkpoint-Android")
    }

    companion object {
        private val SUPPORTED_LOCALE_FOLDERS = listOf(
            "values",
            "values-ar",
            "values-de",
            "values-es",
            "values-fr",
            "values-it",
            "values-ja",
            "values-ko",
            "values-pt-rBR",
            "values-ru",
            "values-zh-rCN",
        )

        private val AUDITED_UI_SCREEN_FILES = listOf(
            "ui/Root.kt",
            "ui/ChatScreen.kt",
            "ui/components/AccessibleControls.kt",
            "ui/WorldActionSheet.kt",
            "ui/OutfitsAppearanceScreen.kt",
            "ui/InfoScreens.kt",
            "ui/ProfileExtrasDialog.kt",
            "ui/MapScreen.kt",
            "ui/ContactsScreen.kt",
            "ui/WorldChatBar.kt",
            "ui/AvatarHealthSheet.kt",
            "ui/BlockedListScreen.kt",
            "ui/BuildStudioSheet.kt",
            "ui/PeopleScreens.kt",
            "ui/PresenceAndLogsUi.kt",
            "ui/ResourceInfoComponents.kt",
        )

        private val DECLARED_STRING_PATTERN = Pattern.compile("""<string\s+[^>]*name="([^"]+)"""")
        private val NON_TRANSLATABLE_STRING_PATTERN =
            Pattern.compile("""<string\s+[^>]*name="([^"]+)"[^>]*translatable="false"|<string\s+[^>]*translatable="false"[^>]*name="([^"]+)"""")
        private val DECLARED_PLURAL_PATTERN = Pattern.compile("""<plurals\s+[^>]*name="([^"]+)"""")
        private val STRING_REF_PATTERN = Pattern.compile("""R\.string\.([a-zA-Z0-9_]+)""")
        private val PLURALS_REF_PATTERN = Pattern.compile("""R\.plurals\.([a-zA-Z0-9_]+)""")
        private val TRACKED_CALL_PATTERN = Pattern.compile(
            """\b(OverflowMenuAction|LinkpointStateBlock|RlvaLockedScreenPlaceholder|setStatus|ResourceLoadState\.Error)\s*\(""",
        )
        private val STATUS_ASSIGN_PATTERN = Pattern.compile("""\b(statusMsg|statusMessage)\s*=(?!=)""")
        private val LOCALIZED_LOOKUP_PATTERN = Pattern.compile(
            """\b(?:stringResource|pluralStringResource|getString|getQuantityString)\s*\(""",
        )
        private val TEST_TAG_ARG_PATTERN = Pattern.compile("""\btestTag\s*=\s*"(?:\\.|[^"\\])*"""")
        private val DOT_TEST_TAG_PATTERN = Pattern.compile("""\.testTag\s*\(\s*"(?:\\.|[^"\\])*"\s*\)""")
        private val COMPARISON_LITERAL_PATTERN = Pattern.compile("""(?:==|!=)\s*"(?:\\.|[^"\\])*"""")
        private val DOUBLE_QUOTED_LITERAL_PATTERN = Pattern.compile(""""((?:\\.|[^"\\])*)"""")
        private val TEMPLATE_INTERPOLATION_PATTERN = Pattern.compile("""\$\{[^}]*\}|\$[a-zA-Z_][a-zA-Z0-9_]*""")
        private val LETTER_PATTERN = Pattern.compile("""[A-Za-z]{2,}""")
    }
}
