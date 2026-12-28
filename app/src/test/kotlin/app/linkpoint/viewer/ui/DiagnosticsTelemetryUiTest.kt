package app.linkpoint.viewer.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyChild
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.linkpoint.core.model.SimTelemetry
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class DiagnosticsTelemetryUiTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun packetLossHelpersRenderEmDashWhenAbsentAndNeverMarkNullHealthy() {
        val empty = SimTelemetry()
        assertNull(resolveLivePacketLoss(empty, circuitPacketLossRatio = null))
        assertEquals("—", formatPacketLoss(null, Locale.US))
        assertFalse(isPacketLossHealthy(isLive = true, packetLossRatio = null))
        assertFalse(isPacketLossHealthy(isLive = false, packetLossRatio = null))

        // Active circuit with no SimStats sample shows circuit loss, but stays non-healthy.
        assertEquals(0.015f, resolveLivePacketLoss(empty, circuitPacketLossRatio = 0.015f))
        assertEquals("1.5%", formatPacketLoss(0.015f, Locale.US))
        assertFalse(isPacketLossHealthy(isLive = false, packetLossRatio = 0.015f))

        // Live sample uses threshold <= 2% for healthy status.
        val live = SimTelemetry(packetLossRatio = 0.012f, updatedAtMs = 10_000L)
        assertEquals(0.012f, resolveLivePacketLoss(live, circuitPacketLossRatio = 0.25f))
        assertTrue(isPacketLossHealthy(isLive = true, packetLossRatio = 0.012f))
        assertFalse(isPacketLossHealthy(isLive = true, packetLossRatio = 0.05f))
    }

    @Test
    fun noSampleWithoutCircuitRendersEmDashPacketLossAndNoStaleBlock() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LiveSimulatorTelemetryPanel(
                    simTelemetry = SimTelemetry(),
                    circuitPingRttMs = null,
                    circuitPacketLossRatio = null,
                    regionName = null,
                    nowMs = 100_000L,
                    onCopySnapshot = {},
                )
            }
        }

        val _ = composeRule.onNode(hasTestTag("diagnostics_metric_loss") and hasAnyChild(hasText("—"))).assertIsDisplayed()
        composeRule.onNode(hasTestTag("diagnostics_metric_loss") and hasAnyChild(hasText("0.0%"))).assertDoesNotExist()
        val _ = composeRule.onNodeWithText("Waiting for simulator telemetry").assertIsDisplayed()
        composeRule.onNodeWithText("SIMSTATS", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("linkpoint_state_block_stale").assertDoesNotExist()
    }

    @Test
    fun noSampleWithActiveCircuitShowsCircuitLossWhileKeepingNoSampleSubtitle() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LiveSimulatorTelemetryPanel(
                    simTelemetry = SimTelemetry(),
                    circuitPingRttMs = 48L,
                    circuitPacketLossRatio = 0.015f,
                    regionName = "Sandbox",
                    nowMs = 100_000L,
                    onCopySnapshot = {},
                )
            }
        }

        val _ = composeRule.onNode(hasTestTag("diagnostics_metric_loss") and hasAnyChild(hasText("1.5%"))).assertIsDisplayed()
        val _ = composeRule.onNode(hasTestTag("diagnostics_metric_ping") and hasAnyChild(hasText("48 ms"))).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Waiting for simulator telemetry").assertIsDisplayed()
        composeRule.onNodeWithTag("linkpoint_state_block_stale").assertDoesNotExist()
    }

    @Test
    fun liveTelemetryShowsLocalizedSubtitleAndHidesStaleBlock() {
        val sample = SimTelemetry(
            simFps = 44.8f,
            timeDilation = 0.99f,
            pingRttMs = 42L,
            packetLossRatio = 0.005f,
            updatedAtMs = 100_000L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LiveSimulatorTelemetryPanel(
                    simTelemetry = sample,
                    circuitPingRttMs = null,
                    circuitPacketLossRatio = null,
                    regionName = "Sandbox",
                    nowMs = 102_000L,
                    onCopySnapshot = {},
                )
            }
        }

        val _ = composeRule.onNodeWithText("Live · Updated 2s ago · Sandbox").assertIsDisplayed()
        composeRule.onNodeWithText("SIMSTATS", substring = true).assertDoesNotExist()
        composeRule.onNodeWithTag("linkpoint_state_block_stale").assertDoesNotExist()
    }

    @Test
    fun staleTelemetryRendersStateBlockInsideLazyColumnWithLocalizedCopy() {
        val sample = SimTelemetry(
            simFps = 44.8f,
            timeDilation = 0.99f,
            pingRttMs = 42L,
            packetLossRatio = 0.0f,
            updatedAtMs = 1_700_000_000_000L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LazyColumn {
                    item {
                        LiveSimulatorTelemetryPanel(
                            simTelemetry = sample,
                            circuitPingRttMs = null,
                            circuitPacketLossRatio = null,
                            regionName = "Sandbox",
                            nowMs = 1_700_000_045_000L,
                            onCopySnapshot = {},
                        )
                    }
                }
            }
        }

        val _ = composeRule.onNodeWithTag("linkpoint_state_block_stale").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Telemetry paused").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(
            "Showing last known readings from Sandbox (45s ago). Threshold colors pause until live updates resume.",
        ).assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Stale (last known) · Updated ", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("SIMSTATS", substring = true).assertDoesNotExist()
    }

    @Test
    fun staleTelemetryWithFutureTimestampShowsLocalizedUnknownAgeInSubtitleAndStateBlock() {
        val futureSample = SimTelemetry(
            simFps = 45.0f,
            timeDilation = 1.0f,
            updatedAtMs = 200_000L,
        )

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                LiveSimulatorTelemetryPanel(
                    simTelemetry = futureSample,
                    circuitPingRttMs = null,
                    circuitPacketLossRatio = null,
                    regionName = null,
                    nowMs = 100_000L,
                    onCopySnapshot = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("linkpoint_state_block_stale").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Stale (last known) · age unknown · Unknown region").assertIsDisplayed()
        val _ = composeRule.onNodeWithText(
            "Showing last known readings from Unknown region (age unknown). Threshold colors pause until live updates resume.",
        ).assertIsDisplayed()
    }

    @Test
    fun localizedTelemetryAgeLabelFormatsSecondsMinutesHoursDaysAndUnknown() {
        val results = mutableListOf<String>()
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                results.clear()
                results += localizedTelemetryAgeLabel(null)
                results += localizedTelemetryAgeLabel(5_000L)
                results += localizedTelemetryAgeLabel(125_000L)
                results += localizedTelemetryAgeLabel(7_200_000L)
                results += localizedTelemetryAgeLabel(172_800_000L)
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            listOf("age unknown", "5s ago", "2m ago", "2h ago", "2d ago"),
            results,
        )
    }
}
