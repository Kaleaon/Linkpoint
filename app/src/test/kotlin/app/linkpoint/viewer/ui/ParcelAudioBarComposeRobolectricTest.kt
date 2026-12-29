package app.linkpoint.viewer.ui

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.audio.AudioSettings
import app.linkpoint.viewer.audio.ParcelAudioState
import app.linkpoint.viewer.audio.StreamMeta
import app.linkpoint.viewer.audio.StreamStatus
import app.linkpoint.viewer.layout.LpLayoutModel
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.NavChrome
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ParcelAudioBar
import app.linkpoint.viewer.ui.components.ParcelAudioBarContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class ParcelAudioBarComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun rendersAllStreamStatesAndInvokesTransportAndMuteCallbacks() {
        var state by mutableStateOf(
            ParcelAudioState(
                activeMusicUrl = "https://radio.example.com/live",
                music = StreamStatus.PLAYING,
                musicMeta = StreamMeta(nowPlaying = "Synthwave - Night Drive", station = "Neon FM"),
            ),
        )
        var settings by mutableStateOf(AudioSettings(musicOn = true, musicVolume = 0.65f))
        var primaryClicks = 0
        var muteClicks = 0

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAudioBarContent(
                    audioState = state,
                    audioSettings = settings,
                    compact = false,
                    onPrimaryAction = { primaryClicks++ },
                    onToggleMusicMute = {
                        muteClicks++
                        settings = settings.copy(musicOn = !settings.musicOn)
                    },
                    onVolumeChange = { v -> settings = settings.copy(musicVolume = v) },
                )
            }
        }

        // PLAYING -> LIVE badge, title, 48dp touch targets, semantics
        val _ = composeRule.onNodeWithTag("parcel_audio_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_title").assertTextEquals("Synthwave - Night Drive")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("LIVE")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_volume_percent").assertTextEquals("65%")
        composeRule.onNodeWithTag("parcel_audio_bar_alert").assertDoesNotExist()

        val primaryBtn = composeRule.onNodeWithTag("parcel_audio_bar_primary_button")
        val _ = primaryBtn
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertContentDescriptionContains("Pause parcel music")
            .performClick()

        val muteBtn = composeRule.onNodeWithTag("parcel_audio_bar_mute_button")
        val _ = muteBtn
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
            .assertContentDescriptionContains("Mute parcel music")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Unmuted"))
            .performClick()

        composeRule.waitForIdle()
        assertEquals(1, primaryClicks)
        assertEquals(1, muteClicks)
        assertFalse(settings.musicOn)
        assertEquals(0.65f, settings.musicVolume, 0.001f)
        val _ = muteBtn.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Muted"))

        // PREPARING -> BUFFERING badge
        composeRule.runOnUiThread {
            settings = settings.copy(musicOn = true)
            state = state.copy(music = StreamStatus.PREPARING, musicMeta = StreamMeta(station = "Neon FM"))
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_title").assertTextEquals("Neon FM")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("BUFFERING")

        // PAUSED -> PAUSED badge
        composeRule.runOnUiThread {
            state = state.copy(music = StreamStatus.PAUSED, musicMeta = StreamMeta())
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_title").assertTextEquals("radio.example.com")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("PAUSED")
        val _ = primaryBtn.assertContentDescriptionContains("Play parcel music")

        // ERROR -> ERROR badge + inline alert + Retry button
        composeRule.runOnUiThread {
            state = state.copy(music = StreamStatus.ERROR, musicMessage = "Connection timed out")
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("ERROR")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_alert")
            .assertIsDisplayed()
            .assertTextContains("Connection timed out")
        val _ = primaryBtn
            .assertContentDescriptionContains("Retry parcel music stream")
            .performClick()
        assertEquals(2, primaryClicks)

        // meteredPaused -> PAUSED badge + inline metered alert + Allow metered button
        composeRule.runOnUiThread {
            state = state.copy(music = StreamStatus.IDLE, musicMessage = null, meteredPaused = true)
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("PAUSED")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_alert").assertIsDisplayed()
        val _ = primaryBtn
            .assertContentDescriptionContains("Allow parcel audio on metered network")
            .performClick()
        assertEquals(3, primaryClicks)

        // IDLE with no URL -> STOPPED badge + fallback label + disabled primary button
        composeRule.runOnUiThread {
            state = ParcelAudioState()
        }
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_badge").assertTextContains("STOPPED")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_title")
            .assertTextEquals("No parcel music stream configured")
        val _ = primaryBtn.assertIsNotEnabled()
    }

    @Test
    fun compactModeStartsCollapsedAndExpandsToRevealMuteAndVolumeSlider() {
        val state = ParcelAudioState(
            activeMusicUrl = "https://radio.example.com/live",
            music = StreamStatus.PLAYING,
            musicMeta = StreamMeta(station = "Flip Radio"),
        )
        val settings = AudioSettings(musicOn = true, musicVolume = 0.5f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.5f)) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(Modifier.size(width = 320.dp, height = 240.dp)) {
                        ParcelAudioBarContent(
                            audioState = state,
                            audioSettings = settings,
                            compact = true,
                            onPrimaryAction = {},
                            onToggleMusicMute = {},
                            onVolumeChange = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_audio_bar").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_title").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_primary_button").assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("parcel_audio_bar_volume_slider").assertDoesNotExist()
        composeRule.onNodeWithTag("parcel_audio_bar_mute_button").assertDoesNotExist()

        val expandToggle = composeRule.onNodeWithTag("parcel_audio_bar_expand_toggle")
        val _ = expandToggle
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .performClick()
        composeRule.waitForIdle()

        val _ = expandToggle.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_mute_button")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_volume_slider").assertIsDisplayed()
    }

    @Test
    fun hostWiredParcelAudioBarUpdatesAudioSettingsAndSynchronizesState() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        host.setAudio { it.copy(musicOn = true, musicVolume = 0.42f, masterMuted = false) }

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                ParcelAudioBar(host = host, compactOverride = false)
            }
        }

        val _ = composeRule.onNodeWithTag("parcel_audio_bar_volume_percent").assertTextEquals("42%")
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_mute_button").performClick()
        composeRule.waitForIdle()

        assertFalse(host.audioSettings.value.musicOn)
        assertEquals(0.42f, host.audioSettings.value.musicVolume, 0.001f)

        composeRule.runOnUiThread {
            host.setAudio { it.copy(musicOn = true, musicVolume = 0.8f) }
        }
        composeRule.waitForIdle()

        assertTrue(host.audioSettings.value.musicOn)
        val _ = composeRule.onNodeWithTag("parcel_audio_bar_volume_percent").assertTextEquals("80%")
    }

    @Test
    fun disconnectedLoginScreenOmitsParcelAudioBar() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()

        composeRule.setContent {
            LinkpointApp(app.host)
        }

        val _ = composeRule.onNodeWithTag("login_grid_selector").assertExists()
        composeRule.onNodeWithTag("parcel_audio_bar").assertDoesNotExist()
    }

    @Test
    fun navChromeShellMountsParcelAudioBarAlongsideMasterAudioMuteButton() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        var activeChrome by mutableStateOf(NavChrome.BOTTOM_DOCK)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.navChrome == activeChrome }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                LinkpointNavChromeShell(
                    navChrome = activeChrome,
                    state = ShellChromeState(
                        title = "Local Chat",
                        subtitle = "Welcome Island",
                        balance = "L$1,000",
                        isWide = false,
                        snack = SnackbarHostState(),
                        host = host,
                        onOpenBalance = {},
                        onOpenMyProfile = {},
                        onOpenAppearance = {},
                        onLogout = {},
                        selectedDestination = NavDestination.CHAT,
                        onSelectDestination = {},
                    ),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        ParcelAudioBar(host = host, modifier = Modifier.fillMaxWidth())
                        Box(Modifier.weight(1f).fillMaxWidth()) {
                            Text("Authenticated Screen Body")
                        }
                    }
                }
            }
        }

        for (chrome in listOf(
            NavChrome.BOTTOM_DOCK,
            NavChrome.TOP_PIVOT,
            NavChrome.LCARS_SPLIT_FRAME,
            NavChrome.LEFT_RAIL,
            NavChrome.PIP_BOY,
        )) {
            composeRule.runOnUiThread { activeChrome = chrome }
            composeRule.waitForIdle()
            val _ = composeRule.onNodeWithTag("topbar_master_mute_button").assertExists()
            val _ = composeRule.onNodeWithTag("parcel_audio_bar").assertIsDisplayed()
        }
    }

    @Test
    fun parcelAudioBarHonorsPackTokensAcrossSurfaceTreatmentsAndDensities() {
        val samplePackIds = listOf(
            "brutalist",
            "win95",
            "frutiger_aero",
            "liquid_glass",
            "metro",
            "swiss",
        )
        var activePackId by mutableStateOf(samplePackIds.first())
        val state = ParcelAudioState(
            activeMusicUrl = "https://radio.example.com/live",
            music = StreamStatus.PLAYING,
            musicMeta = StreamMeta(nowPlaying = "Pack Token Suite", station = "Grid FM"),
        )
        val settings = AudioSettings(musicOn = true, musicVolume = 0.72f)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.key == activePackId }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                ParcelAudioBarContent(
                    audioState = state,
                    audioSettings = settings,
                    compact = false,
                    onPrimaryAction = {},
                    onToggleMusicMute = {},
                    onVolumeChange = {},
                )
            }
        }

        for (packId in samplePackIds) {
            composeRule.runOnUiThread { activePackId = packId }
            composeRule.waitForIdle()
            val expectedToolbarHeight = LpLayoutModel.geometryFor(packId).toolbarHeightDp.dp
            val _ = composeRule.onNodeWithTag("parcel_audio_bar")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(expectedToolbarHeight)
            val _ = composeRule.onNodeWithTag("parcel_audio_bar_primary_button")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
            val _ = composeRule.onNodeWithTag("parcel_audio_bar_mute_button")
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun shellBottomBarContainerPreservesFullDockBarHeightAboveGestureNavInset() {
        lateinit var hostView: View
        val dockBarHeight = 60.dp

        composeRule.setContent {
            hostView = LocalView.current
            LinkpointTheme(palette = Palettes.ALL.first()) {
                Box(Modifier.size(width = 400.dp, height = 600.dp)) {
                    ShellBottomBarContainer(
                        minHeight = dockBarHeight,
                        color = Color.DarkGray,
                        modifier = Modifier.testTag("test_bottom_bar_inner"),
                    ) {
                        Text("Tab Bar Content")
                    }
                }
            }
        }

        composeRule.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 24))
                .build()
            val _ = ViewCompat.dispatchApplyWindowInsets(hostView, insets)
        }
        composeRule.waitForIdle()

        // Inner bar must keep its full dockBarHeight above the 24dp gesture navigation inset.
        val bounds = composeRule.onNodeWithTag("test_bottom_bar_inner").getUnclippedBoundsInRoot()
        val innerHeightDp = bounds.bottom - bounds.top
        assertTrue(
            "Expected inner bar height ($innerHeightDp) to be >= $dockBarHeight above 24dp bottom nav inset",
            innerHeightDp >= dockBarHeight - 0.5.dp,
        )
    }
}
