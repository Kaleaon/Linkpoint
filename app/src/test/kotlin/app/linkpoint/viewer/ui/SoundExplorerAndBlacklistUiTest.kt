package app.linkpoint.viewer.ui

import android.app.Application
import android.content.Context
import android.media.AudioManager
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.audio.SoundHistoryEntry
import app.linkpoint.core.audio.SoundSourceCategory
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.audio.InventorySoundPreviewController
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.LocalUiAudioFeedback
import app.linkpoint.viewer.ui.components.ScopedSoundPreviewEffect
import app.linkpoint.viewer.ui.components.UiInteractionSound
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class SoundExplorerAndBlacklistUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun createHost(prefsName: String): ViewerHost {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sp = app.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
        val _ = sp.edit().clear().commit()
        return ViewerHost(app, Prefs(sp))
    }

    @Test
    fun soundExplorerFiltersDeduplicatesAndDispatchesAllPerEntryActions() {
        val avatarSoundId = UUID.fromString("11111111-2222-4333-8444-555555555555")
        val objectSoundId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val avatarId = UUID.fromString("10000000-0000-4000-8000-000000000001")
        val objectId = UUID.fromString("20000000-0000-4000-8000-000000000002")

        val entries = listOf(
            SoundHistoryEntry(
                id = 1L,
                soundId = avatarSoundId,
                objectId = avatarId,
                ownerId = avatarId,
                label = "Loud Gesture",
                sourceCategory = SoundSourceCategory.AVATAR,
                worldPosition = Vec3(120f, 130f, 25f),
                distanceMeters = 4.2f,
                looping = false,
                active = false,
                timestampMs = 1_700_000_000_000L,
            ),
            SoundHistoryEntry(
                id = 2L,
                soundId = avatarSoundId,
                objectId = avatarId,
                ownerId = avatarId,
                label = "Loud Gesture",
                sourceCategory = SoundSourceCategory.AVATAR,
                worldPosition = Vec3(120f, 130f, 25f),
                distanceMeters = 4.2f,
                looping = false,
                active = false,
                timestampMs = 1_699_999_999_000L,
            ),
            SoundHistoryEntry(
                id = 3L,
                soundId = objectSoundId,
                objectId = objectId,
                ownerId = avatarId,
                label = "Radio Box",
                sourceCategory = SoundSourceCategory.OBJECT,
                worldPosition = Vec3(140f, 150f, 26f),
                distanceMeters = 9.5f,
                looping = true,
                active = true,
                timestampMs = 1_699_999_998_000L,
            ),
        )

        var logPaused by mutableStateOf(false)
        var previewingSoundId by mutableStateOf<UUID?>(null)
        var stopAllClicks = 0
        val playedLocally = mutableListOf<UUID>()
        var stopLocalClicks = 0
        val lookAtEntries = mutableListOf<SoundHistoryEntry>()
        val stoppedSounds = mutableListOf<UUID>()
        val tempBlacklisted = mutableListOf<SoundHistoryEntry>()
        val permBlacklisted = mutableListOf<SoundHistoryEntry>()
        val mutedEntries = mutableListOf<SoundHistoryEntry>()
        val copiedUuids = mutableListOf<UUID>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SoundExplorerSection(
                        entries = entries,
                        activeChannelCount = 1,
                        logPaused = logPaused,
                        previewingSoundId = previewingSoundId,
                        blacklistedSoundIds = emptySet(),
                        permanentBlacklistedSoundIds = emptySet(),
                        selfAvatarId = null,
                        onTogglePauseLog = { logPaused = it },
                        onStopAllSounds = { stopAllClicks++ },
                        onPlayLocally = {
                            playedLocally += it
                            previewingSoundId = it
                        },
                        onStopLocally = {
                            stopLocalClicks++
                            previewingSoundId = null
                        },
                        onLookAt = { lookAtEntries += it },
                        onStopSound = { stoppedSounds += it },
                        onBlacklistTemporary = { tempBlacklisted += it },
                        onBlacklistPermanent = { permBlacklisted += it },
                        onMuteSource = { mutedEntries += it },
                        onCopySoundUuid = { copiedUuids += it },
                    )
                }
            }
        }

        // Toggle Pause Log and click Stop All Sounds.
        val _ = composeRule.onNodeWithTag("sound_explorer_pause_log").performClick()
        assertTrue(logPaused)
        val _ = composeRule.onNodeWithTag("sound_explorer_stop_all").performClick()
        assertEquals(1, stopAllClicks)

        // Filter to Objects -> only row 3 visible.
        val _ = composeRule.onNodeWithTag("sound_explorer_filter_objects").performClick()
        val _ = composeRule.onNodeWithTag("sound_explorer_row_3").assertIsDisplayed()
        composeRule.onNodeWithTag("sound_explorer_row_1").assertDoesNotExist()

        // Filter to All and enable Repeated Asset deduplication -> row 2 collapses into row 1.
        val _ = composeRule.onNodeWithTag("sound_explorer_filter_all").performClick()
        val _ = composeRule.onNodeWithTag("sound_explorer_deduplicate").performClick()
        val _ = composeRule.onNodeWithTag("sound_explorer_row_1").assertIsDisplayed()
        composeRule.onNodeWithTag("sound_explorer_row_2").assertDoesNotExist()

        // Expand row 3 (active object sound) and verify all per-entry actions.
        val _ = composeRule.onNodeWithTag("sound_explorer_row_3").performScrollTo().performClick()
        val _ = composeRule.onNodeWithTag("sound_explorer_play_local_3").performScrollTo().performClick()
        assertEquals(listOf(objectSoundId), playedLocally)
        val _ = composeRule.onNodeWithTag("sound_explorer_stop_local_3").performScrollTo().performClick()
        assertEquals(1, stopLocalClicks)
        val _ = composeRule.onNodeWithTag("sound_explorer_look_at_3").performScrollTo().performClick()
        assertEquals(listOf(entries[2]), lookAtEntries)
        val _ = composeRule.onNodeWithTag("sound_explorer_stop_3").performScrollTo().performClick()
        assertEquals(listOf(objectSoundId), stoppedSounds)
        val _ = composeRule.onNodeWithTag("sound_explorer_blacklist_temp_3").performScrollTo().performClick()
        assertEquals(listOf(entries[2]), tempBlacklisted)
        val _ = composeRule.onNodeWithTag("sound_explorer_blacklist_perm_3").performScrollTo().performClick()
        assertEquals(listOf(entries[2]), permBlacklisted)
        val _ = composeRule.onNodeWithTag("sound_explorer_mute_source_3").performScrollTo().performClick()
        assertEquals(listOf(entries[2]), mutedEntries)
        val _ = composeRule.onNodeWithTag("sound_explorer_copy_uuid_3").performScrollTo().performClick()
        assertEquals(listOf(objectSoundId), copiedUuids)
    }

    @Test
    fun assetBlacklistScreenShowsPlaySoundPreviewAndRestoreForBlacklistedSounds() {
        val host = createHost("asset_blacklist_sound_preview_ui_test")
        val soundId = UUID.fromString("99999999-8888-4777-8666-555555555555")
        val added = host.derenderPermanent(
            id = soundId,
            name = "Annoying Airhorn",
            type = AssetBlacklistType.SOUND,
        )
        assertTrue(added)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                AssetBlacklistScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("blacklist_type_sound").performClick()
        val _ = composeRule.onNodeWithTag("blacklist_play_sound_$soundId").performScrollTo().assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("blacklist_restore_$soundId").performScrollTo().assertIsDisplayed()

        // Restoring removes the sound from the blacklist immediately.
        val _ = composeRule.onNodeWithTag("blacklist_restore_$soundId").performClick()
        composeRule.waitForIdle()
        assertFalse(soundId in host.assetBlacklist.value.soundIds)
    }

    @Test
    fun soundControllerPauseLogAndStopActionsPreserveStateSafely() {
        val host = createHost("sound_controller_explorer_state_test")
        assertFalse(host.soundController.logPaused.value)

        host.soundController.setLogPaused(true)
        assertTrue(host.soundController.logPaused.value)

        host.soundController.stopSound(UUID.randomUUID())
        host.soundController.stopAllSounds()
        assertEquals(0, host.soundController.playing.value)

        host.soundController.setLogPaused(false)
        assertFalse(host.soundController.logPaused.value)
    }

    private class TestLifecycleOwner : LifecycleOwner {
        val registry = LifecycleRegistry(this).apply {
            currentState = Lifecycle.State.RESUMED
        }

        override val lifecycle: Lifecycle
            get() = registry
    }

    private class FakePreviewBridge : InventorySoundPreviewController.SoundPreviewPlayerBridge {
        val activeTokens = LinkedHashSet<Long>()
        val stoppedTokens = mutableListOf<Long>()

        override fun play(
            token: Long,
            soundId: UUID,
            volume: Float,
            onCompleted: () -> Unit,
            onFailed: () -> Unit,
        ): Boolean {
            val _ = activeTokens.add(token)
            return true
        }

        override fun setVolume(
            token: Long,
            volume: Float,
        ) = Unit

        override fun stop(token: Long) {
            stoppedTokens += token
            val _ = activeTokens.remove(token)
        }
    }

    private fun prepareHostForPreview(
        host: ViewerHost,
        soundId: UUID,
        bridge: FakePreviewBridge,
    ): File {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val audioManager = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        audioManager.ringerMode = AudioManager.RINGER_MODE_NORMAL
        host.systemAudioPolicyGate.invalidateCachedState()
        host.systemAudioPolicyGate.warmUpAsync()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            host.systemAudioPolicyGate.allowsTonePreview()
        }
        assertTrue(host.systemAudioPolicyGate.allowsTonePreview())
        host.onActivityStarted()
        host.inventorySoundPreview.setBridgeForTest(bridge)
        val cacheDir = host.soundController.currentCacheDirectory()
        val _ = cacheDir.mkdirs()
        val stagedFile = File(cacheDir, "$soundId.ogg")
        stagedFile.writeBytes(byteArrayOf(0x4F, 0x67, 0x67, 0x53))
        return stagedFile
    }

    @Test
    fun scopedSoundPreviewEffectStopsOnPauseAndDisposeWithoutInterruptingRecomposition() {
        val host = createHost("scoped_sound_preview_effect_test")
        val soundId = UUID.fromString("12345678-1234-4123-8123-1234567890ab")
        val bridge = FakePreviewBridge()
        val stagedFile = prepareHostForPreview(host, soundId, bridge)
        val lifecycleOwner = TestLifecycleOwner()
        var attached by mutableStateOf(true)
        var recompositionTick by mutableIntStateOf(0)

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    Text("tick=$recompositionTick")
                    if (attached) {
                        ScopedSoundPreviewEffect(previewController = host.inventorySoundPreview)
                    }
                }
            }
            composeRule.waitForIdle()

            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)
            assertNull(host.audioFocusCoordinator.acquireUiChimeLease())

            // Routine recomposition must not stop active playback.
            composeRule.runOnUiThread {
                recompositionTick++
            }
            composeRule.waitForIdle()
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Lifecycle ON_PAUSE stops playback and releases tonePreviewFocus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)
            val lease = host.audioFocusCoordinator.acquireUiChimeLease()
            assertNotNull(lease)
            if (lease != null) {
                host.audioFocusCoordinator.releaseUiChimeLease(lease)
            }

            // Resume, start again, then dispose -> stops playback and releases tonePreviewFocus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            composeRule.runOnUiThread {
                attached = false
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)
        } finally {
            host.inventorySoundPreview.setBridgeForTest(null)
            host.onActivityStopped()
            val _ = stagedFile.delete()
        }
    }

    @Test
    fun soundScreenStopsInventorySoundPreviewOnPauseAndExitButNotOnScroll() {
        val host = createHost("sound_screen_preview_lifecycle_test")
        val soundId = UUID.fromString("22222222-3333-4444-8555-666666666666")
        val bridge = FakePreviewBridge()
        val stagedFile = prepareHostForPreview(host, soundId, bridge)
        val lifecycleOwner = TestLifecycleOwner()
        var showScreen by mutableStateOf(true)

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        if (showScreen) {
                            SoundScreen(host = host)
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Scrolling within SoundScreen must not stop an active preview.
            val _ = composeRule.onNodeWithTag("sound_mixer_list").performScrollToIndex(5)
            composeRule.waitForIdle()
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Pausing the lifecycle stops playback and releases tonePreviewFocus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Resuming, starting playback, and leaving SoundScreen stops playback and releases focus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            composeRule.runOnUiThread {
                showScreen = false
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)
        } finally {
            host.inventorySoundPreview.setBridgeForTest(null)
            host.onActivityStopped()
            val _ = stagedFile.delete()
        }
    }

    @Test
    fun assetBlacklistScreenStopsInventorySoundPreviewOnPauseAndExit() {
        val host = createHost("asset_blacklist_preview_lifecycle_test")
        val soundId = UUID.fromString("77777777-8888-4999-8aaa-bbbbbbbbbbbb")
        val bridge = FakePreviewBridge()
        val stagedFile = prepareHostForPreview(host, soundId, bridge)
        val lifecycleOwner = TestLifecycleOwner()
        var showScreen by mutableStateOf(true)
        assertTrue(
            host.derenderPermanent(
                id = soundId,
                name = "Test Alarm",
                type = AssetBlacklistType.SOUND,
            ),
        )

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        if (showScreen) {
                            AssetBlacklistScreen(host = host)
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            // Start preview via the Play button.
            val _ = composeRule.onNodeWithTag("blacklist_play_sound_$soundId").performClick()
            composeRule.waitForIdle()
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)
            val _ = composeRule.onNodeWithTag("blacklist_stop_sound_$soundId").assertIsDisplayed()

            // ON_PAUSE stops preview and releases tonePreviewFocus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Resume, start preview again, and exit screen -> stops preview and releases focus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            val _ = composeRule.onNodeWithTag("blacklist_play_sound_$soundId").performClick()
            composeRule.waitForIdle()
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            composeRule.runOnUiThread {
                showScreen = false
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)
        } finally {
            host.inventorySoundPreview.setBridgeForTest(null)
            host.onActivityStopped()
            val _ = host.removeFromAssetBlacklist(soundId)
            val _ = stagedFile.delete()
        }
    }

    @Test
    fun inventoryMediaPreviewSheetSoundStopsOnPauseAndDispose() {
        val host = createHost("inventory_media_preview_sound_lifecycle_test")
        val soundId = UUID.fromString("33333333-4444-4555-8666-777777777777")
        val bridge = FakePreviewBridge()
        val stagedFile = prepareHostForPreview(host, soundId, bridge)
        val lifecycleOwner = TestLifecycleOwner()
        var showSheet by mutableStateOf(true)
        val soundItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = UUID.randomUUID(),
            name = "Harbor Bell",
            description = "",
            assetId = soundId,
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            flags = 0,
            ownerMask = 0x7FFF_FFFFL,
        )

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                        if (showSheet) {
                            InventoryMediaPreviewSheet(
                                item = soundItem,
                                inv = InventoryState(),
                                host = host,
                                onDismiss = { showSheet = false },
                                onOpenMoreActions = {},
                                onAddAnimationToAo = {},
                            )
                        }
                    }
                }
            }
            composeRule.waitForIdle()

            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            assertTrue(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // ON_PAUSE stops sound preview and releases tonePreviewFocus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)

            // Resume, play again, then dispose sheet -> stops sound preview and releases focus.
            composeRule.runOnUiThread {
                lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
            }
            assertTrue(host.inventorySoundPreview.play(soundId))
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)

            composeRule.runOnUiThread {
                showSheet = false
            }
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertFalse(host.audioFocusCoordinator.isTonePreviewFocusActive)
        } finally {
            host.inventorySoundPreview.setBridgeForTest(null)
            host.onActivityStopped()
            val _ = stagedFile.delete()
        }
    }

    @Test
    fun soundExplorerRowEmitsSelectionTickAndPlayStopSuppressButtonTap() {
        val objectSoundId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val avatarId = UUID.fromString("10000000-0000-4000-8000-000000000001")
        val objectId = UUID.fromString("20000000-0000-4000-8000-000000000002")
        val entry = SoundHistoryEntry(
            id = 3L,
            soundId = objectSoundId,
            objectId = objectId,
            ownerId = avatarId,
            label = "Radio Box",
            sourceCategory = SoundSourceCategory.OBJECT,
            worldPosition = Vec3(140f, 150f, 26f),
            distanceMeters = 9.5f,
            looping = true,
            active = true,
            timestampMs = 1_699_999_998_000L,
        )

        var previewingSoundId by mutableStateOf<UUID?>(null)
        val capturedCues = mutableListOf<UiInteractionSound>()

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                CompositionLocalProvider(LocalUiAudioFeedback provides { capturedCues += it }) {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SoundExplorerSection(
                            entries = listOf(entry),
                            activeChannelCount = 1,
                            logPaused = false,
                            previewingSoundId = previewingSoundId,
                            blacklistedSoundIds = emptySet(),
                            permanentBlacklistedSoundIds = emptySet(),
                            selfAvatarId = null,
                            onTogglePauseLog = {},
                            onStopAllSounds = {},
                            onPlayLocally = { previewingSoundId = it },
                            onStopLocally = { previewingSoundId = null },
                            onLookAt = {},
                            onStopSound = {},
                            onBlacklistTemporary = {},
                            onBlacklistPermanent = {},
                            onMuteSource = {},
                            onCopySoundUuid = {},
                        )
                    }
                }
            }
        }

        // Tapping a Sound Explorer row emits SELECTION_TICK and expands per-entry actions.
        val _ = composeRule.onNodeWithTag("sound_explorer_row_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), capturedCues)
        val _ = composeRule.onNodeWithTag("sound_explorer_actions_3").assertIsDisplayed()

        // Quick-preview icon button and expanded Play/Stop button emit zero BUTTON_TAP cues.
        capturedCues.clear()
        val _ = composeRule.onNodeWithTag("sound_explorer_quick_preview_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("sound_explorer_quick_preview_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("sound_explorer_play_local_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("sound_explorer_stop_local_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(emptyList<UiInteractionSound>(), capturedCues)

        // Non-preview action buttons still emit BUTTON_TAP normally.
        val _ = composeRule.onNodeWithTag("sound_explorer_copy_uuid_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.BUTTON_TAP), capturedCues)

        // Collapsing the row also emits SELECTION_TICK.
        capturedCues.clear()
        val _ = composeRule.onNodeWithTag("sound_explorer_row_3").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(UiInteractionSound.SELECTION_TICK), capturedCues)
        composeRule.onNodeWithTag("sound_explorer_actions_3").assertDoesNotExist()
    }

    @Test
    fun soundExplorerRowExposesButtonRoleClickLabelAndExpandedStateSemantics() {
        val objectSoundId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee")
        val avatarId = UUID.fromString("10000000-0000-4000-8000-000000000001")
        val objectId = UUID.fromString("20000000-0000-4000-8000-000000000002")
        val entry = SoundHistoryEntry(
            id = 42L,
            soundId = objectSoundId,
            objectId = objectId,
            ownerId = avatarId,
            label = "Ambient Fountain",
            sourceCategory = SoundSourceCategory.OBJECT,
            worldPosition = Vec3(128f, 128f, 24f),
            distanceMeters = 6.4f,
            looping = true,
            active = true,
            timestampMs = 1_700_000_000_000L,
        )

        var previewPlayed = false

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.byKey("ink")) {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SoundExplorerSection(
                        entries = listOf(entry),
                        activeChannelCount = 1,
                        logPaused = false,
                        previewingSoundId = null,
                        blacklistedSoundIds = emptySet(),
                        permanentBlacklistedSoundIds = emptySet(),
                        selfAvatarId = null,
                        onTogglePauseLog = {},
                        onStopAllSounds = {},
                        onPlayLocally = { previewPlayed = true },
                        onStopLocally = {},
                        onLookAt = {},
                        onStopSound = {},
                        onBlacklistTemporary = {},
                        onBlacklistPermanent = {},
                        onMuteSource = {},
                        onCopySoundUuid = {},
                    )
                }
            }
        }

        val row = composeRule.onNodeWithTag("sound_explorer_row_42")
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        assertEquals(
            "Expand details",
            row.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        // Nested quick-preview button remains independently accessible despite mergeDescendants = true.
        val _ = composeRule.onNodeWithTag("sound_explorer_quick_preview_42").performScrollTo().performClick()
        composeRule.waitForIdle()
        assertTrue(previewPlayed)

        // Clicking the disclosure row expands it and updates stateDescription and onClickLabel.
        val _ = row.performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        assertEquals(
            "Collapse details",
            row.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        val _ = composeRule.onNodeWithTag("sound_explorer_actions_42").assertIsDisplayed()

        // Clicking again collapses it and restores collapsed semantics.
        val _ = row.performScrollTo().performClick()
        composeRule.waitForIdle()
        val _ = row.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
        assertEquals(
            "Expand details",
            row.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
        composeRule.onNodeWithTag("sound_explorer_actions_42").assertDoesNotExist()
    }

    @Test
    fun assetBlacklistPlayStopSuppressButtonTapWhileRestoreEmitsButtonTap() {
        val host = createHost("asset_blacklist_cue_suppression_test")
        val soundId = UUID.fromString("88888888-7777-4666-8555-444444444444")
        val bridge = FakePreviewBridge()
        val stagedFile = prepareHostForPreview(host, soundId, bridge)
        val capturedCues = mutableListOf<UiInteractionSound>()
        assertTrue(
            host.derenderPermanent(
                id = soundId,
                name = "Loud Siren",
                type = AssetBlacklistType.SOUND,
            ),
        )

        try {
            composeRule.setContent {
                LinkpointTheme(palette = Palettes.byKey("ink")) {
                    CompositionLocalProvider(LocalUiAudioFeedback provides { capturedCues += it }) {
                        AssetBlacklistScreen(host = host)
                    }
                }
            }
            composeRule.waitForIdle()

            // Play and Stop buttons emit zero BUTTON_TAP cues.
            val _ = composeRule.onNodeWithTag("blacklist_play_sound_$soundId").performClick()
            composeRule.waitForIdle()
            assertEquals(soundId, host.inventorySoundPreview.playingSoundId.value)
            val _ = composeRule.onNodeWithTag("blacklist_stop_sound_$soundId").performClick()
            composeRule.waitForIdle()
            assertNull(host.inventorySoundPreview.playingSoundId.value)
            assertEquals(emptyList<UiInteractionSound>(), capturedCues)

            // Restore button still emits BUTTON_TAP normally.
            val _ = composeRule.onNodeWithTag("blacklist_restore_$soundId").performClick()
            composeRule.waitForIdle()
            assertEquals(listOf(UiInteractionSound.BUTTON_TAP), capturedCues)
        } finally {
            host.inventorySoundPreview.setBridgeForTest(null)
            host.onActivityStopped()
            val _ = host.removeFromAssetBlacklist(soundId)
            val _ = stagedFile.delete()
        }
    }
}
