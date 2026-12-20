package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.InventoryMediaPreviewKind
import app.linkpoint.viewer.ui.WorldCaptureStatusBanner
import app.linkpoint.viewer.ui.WorldQuickTouchBanner
import app.linkpoint.viewer.ui.WorldSoundNoticeAutoClearEffect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/**
 * Behavioral Robolectric Compose UI tests for [AccessibleAutoDismissEffect] and the narrow-viewport
 * reflow of [WorldCaptureStatusBanner] and [WorldQuickTouchBanner] (WCAG 2.2 SC 2.2.1 & SC 1.4.10).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class AccessibleAutoDismissComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class FakeAccessibilityManager(
        private val recommendedMs: Long,
    ) : AccessibilityManager {
        var lastOriginalTimeoutMillis: Long? = null
        var lastContainsIcons: Boolean? = null
        var lastContainsText: Boolean? = null
        var lastContainsControls: Boolean? = null

        override fun calculateRecommendedTimeoutMillis(
            originalTimeoutMillis: Long,
            containsIcons: Boolean,
            containsText: Boolean,
            containsControls: Boolean,
        ): Long {
            lastOriginalTimeoutMillis = originalTimeoutMillis
            lastContainsIcons = containsIcons
            lastContainsText = containsText
            lastContainsControls = containsControls
            return recommendedMs
        }
    }

    @Test
    fun accessibleAutoDismissEffectUsesBaseTimeoutWhenAccessibilityManagerIsNull() {
        composeRule.mainClock.autoAdvance = false
        var dismissed = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides null) {
                AccessibleAutoDismissEffect(
                    key = "notice",
                    baseTimeoutMs = 3_200L,
                    containsText = true,
                    containsControls = true,
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(3_000L)
        composeRule.waitForIdle()
        assertFalse("Must not dismiss before base timeout elapses", dismissed)

        composeRule.mainClock.advanceTimeBy(300L)
        composeRule.waitForIdle()
        assertTrue("Must dismiss once base timeout elapses", dismissed)
    }

    @Test
    fun accessibleAutoDismissEffectScalesTimeoutAndForwardsContentFlags() {
        composeRule.mainClock.autoAdvance = false
        val fakeA11y = FakeAccessibilityManager(recommendedMs = 12_000L)
        var dismissed = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides fakeA11y) {
                AccessibleAutoDismissEffect(
                    key = "copied",
                    baseTimeoutMs = 4_000L,
                    containsIcons = false,
                    containsText = true,
                    containsControls = false,
                    onDismiss = { dismissed = true },
                )
            }
        }

        assertEquals(4_000L, fakeA11y.lastOriginalTimeoutMillis)
        assertEquals(false, fakeA11y.lastContainsIcons)
        assertEquals(true, fakeA11y.lastContainsText)
        assertEquals(false, fakeA11y.lastContainsControls)

        composeRule.mainClock.advanceTimeBy(4_000L)
        composeRule.waitForIdle()
        assertFalse("Must not dismiss at base 4s when OS recommends 12s", dismissed)

        composeRule.mainClock.advanceTimeBy(8_000L)
        composeRule.waitForIdle()
        assertTrue("Must dismiss once OS-recommended 12s timeout elapses", dismissed)
    }

    @Test
    fun accessibleAutoDismissEffectSkipsAutoDismissWhenOsReturnsLongMaxValue() {
        composeRule.mainClock.autoAdvance = false
        val indefiniteA11y = FakeAccessibilityManager(recommendedMs = Long.MAX_VALUE)
        var dismissed = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides indefiniteA11y) {
                AccessibleAutoDismissEffect(
                    key = "persistent",
                    baseTimeoutMs = 4_000L,
                    containsText = true,
                    containsControls = true,
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(3_600_000L)
        composeRule.waitForIdle()
        assertFalse("Must never auto-dismiss when OS recommends Long.MAX_VALUE", dismissed)
    }

    @Test
    fun accessibleAutoDismissEffectWaitsUntilActiveBecomesTrue() {
        composeRule.mainClock.autoAdvance = false
        var active by mutableStateOf(false)
        var dismissed = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides null) {
                AccessibleAutoDismissEffect(
                    key = "capture",
                    active = active,
                    baseTimeoutMs = 4_000L,
                    containsText = true,
                    containsControls = true,
                    onDismiss = { dismissed = true },
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        assertFalse("Must not dismiss while active is false", dismissed)

        active = true
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        composeRule.mainClock.advanceTimeBy(3_000L)
        composeRule.waitForIdle()
        assertFalse("Must not dismiss before timeout after becoming active", dismissed)

        composeRule.mainClock.advanceTimeBy(1_100L)
        composeRule.waitForIdle()
        assertTrue("Must dismiss after timeout once active becomes true", dismissed)
    }

    @Test
    fun worldSoundNoticeAutoClearEffectScalesTimeoutAndForwardsContentFlags() {
        composeRule.mainClock.autoAdvance = false
        val fakeA11y = FakeAccessibilityManager(recommendedMs = 15_000L)
        val soundId = UUID.randomUUID()
        var expired = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides fakeA11y) {
                WorldSoundNoticeAutoClearEffect(
                    kind = InventoryMediaPreviewKind.SOUND,
                    assetId = soundId,
                    triggerNonce = 1,
                    durationMs = 2_500L,
                    onExpire = { expired = true },
                )
            }
        }

        assertEquals(2_500L, fakeA11y.lastOriginalTimeoutMillis)
        assertEquals(false, fakeA11y.lastContainsIcons)
        assertEquals(true, fakeA11y.lastContainsText)
        assertEquals(false, fakeA11y.lastContainsControls)

        composeRule.mainClock.advanceTimeBy(2_500L)
        composeRule.waitForIdle()
        assertFalse("Must not expire at base 2.5s when OS recommends 15s", expired)

        composeRule.mainClock.advanceTimeBy(12_500L)
        composeRule.waitForIdle()
        assertTrue("Must expire once OS-recommended 15s timeout elapses", expired)
    }

    @Test
    fun worldSoundNoticeAutoClearEffectSkipsAutoDismissWhenOsReturnsLongMaxValue() {
        composeRule.mainClock.autoAdvance = false
        val indefiniteA11y = FakeAccessibilityManager(recommendedMs = Long.MAX_VALUE)
        val soundId = UUID.randomUUID()
        var expired = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides indefiniteA11y) {
                WorldSoundNoticeAutoClearEffect(
                    kind = InventoryMediaPreviewKind.SOUND,
                    assetId = soundId,
                    triggerNonce = 1,
                    durationMs = 2_000L,
                    onExpire = { expired = true },
                )
            }
        }

        assertEquals(2_000L, indefiniteA11y.lastOriginalTimeoutMillis)
        assertEquals(false, indefiniteA11y.lastContainsIcons)
        assertEquals(true, indefiniteA11y.lastContainsText)
        assertEquals(false, indefiniteA11y.lastContainsControls)

        composeRule.mainClock.advanceTimeBy(3_600_000L)
        composeRule.waitForIdle()
        assertFalse("Must never auto-dismiss when OS recommends Long.MAX_VALUE", expired)
    }

    @Test
    fun worldSoundNoticeAutoClearEffectDoesNotExpireWhenInactiveOrNonSound() {
        composeRule.mainClock.autoAdvance = false
        val fakeA11y = FakeAccessibilityManager(recommendedMs = 2_000L)
        val assetId = UUID.randomUUID()
        var expired = false

        composeRule.setContent {
            CompositionLocalProvider(LocalAccessibilityManager provides fakeA11y) {
                WorldSoundNoticeAutoClearEffect(
                    kind = InventoryMediaPreviewKind.SOUND,
                    assetId = assetId,
                    triggerNonce = 0,
                    durationMs = 2_000L,
                    onExpire = { expired = true },
                )
                WorldSoundNoticeAutoClearEffect(
                    kind = InventoryMediaPreviewKind.ANIMATION,
                    assetId = assetId,
                    triggerNonce = 1,
                    durationMs = 2_000L,
                    onExpire = { expired = true },
                )
            }
        }

        composeRule.mainClock.advanceTimeBy(10_000L)
        composeRule.waitForIdle()
        assertFalse("Must not expire when triggerNonce is 0 or kind is not SOUND", expired)
    }

    @Test
    fun worldCaptureStatusBannerReflowsAt320DpAnd200PercentFontScaleWithoutClippingDismissButton() {
        var dismissClicks = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(320.dp)) {
                        WorldCaptureStatusBanner(
                            status = "Saved 360° equirectangular panorama photo to Pictures/Linkpoint/2026-12-16_142346.jpg",
                            captureInProgress = false,
                            onDismiss = { dismissClicks++ },
                        )
                    }
                }
            }
        }

        val bannerBounds = composeRule
            .onNodeWithTag("world_capture_status")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Capture status banner width (${bannerBounds.width}) must stay within 320dp viewport",
            bannerBounds.width <= 320.dp,
        )

        val dismissNode = composeRule
            .onNodeWithTag("world_capture_status_dismiss_button")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        val dismissBounds = dismissNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Dismiss button right edge (${dismissBounds.right}) must not clip past 320dp viewport",
            dismissBounds.right <= 320.dp,
        )

        val _ = dismissNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, dismissClicks)
    }

    @Test
    fun worldQuickTouchBannerReflowsAt320DpAnd200PercentFontScaleWithoutClippingMenuButton() {
        var openMenuClicks = 0

        composeRule.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density = 1f, fontScale = 2f)) {
                LinkpointTheme(palette = Palettes.ALL.first()) {
                    Box(modifier = Modifier.width(320.dp)) {
                        WorldQuickTouchBanner(
                            message = "Touched Interactive Scripted Welcome Information Kiosk Terminal",
                            onOpenMenu = { openMenuClicks++ },
                        )
                    }
                }
            }
        }

        val bannerBounds = composeRule
            .onNodeWithTag("world_quick_touch_banner")
            .assertIsDisplayed()
            .getUnclippedBoundsInRoot()
        assertTrue(
            "Quick-touch banner width (${bannerBounds.width}) must stay within 320dp viewport",
            bannerBounds.width <= 320.dp,
        )

        val menuNode = composeRule
            .onNodeWithTag("world_quick_touch_open_sheet")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        val menuBounds = menuNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Menu button right edge (${menuBounds.right}) must not clip past 320dp viewport",
            menuBounds.right <= 320.dp,
        )

        val _ = menuNode.performClick()
        composeRule.waitForIdle()
        assertEquals(1, openMenuClicks)
    }
}
