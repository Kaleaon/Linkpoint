package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.core.model.LandStatEntry
import app.linkpoint.core.model.LandStatReportState
import app.linkpoint.core.model.LandStatReportType
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.WorldBeacon
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.DensityProfile
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedToolPanel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.Locale
import java.util.UUID

/**
 * Behavioral pure-Kotlin and Robolectric Compose UI tests for [EstateTopObjectsContent],
 * [EstateTopObjectsState], and the shared [EstateCovenantViewer].
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h891dp", application = TestLinkpointApp::class)
class EstateTopObjectsComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val sampleEntries = listOf(
        LandStatEntry(
            taskLocalId = 101L,
            taskId = UUID.fromString("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"),
            locationX = 128.4f,
            locationY = 94.2f,
            locationZ = 24.1f,
            score = 0.842f,
            taskName = "Dance Floor Controller",
            ownerName = "Maya Chen",
        ),
        LandStatEntry(
            taskLocalId = 102L,
            taskId = UUID.fromString("bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"),
            locationX = 64.0f,
            locationY = 182.0f,
            locationZ = 22.0f,
            score = 0.519f,
            taskName = "Vendor Terminal v4",
            ownerName = "Liam Voss",
        ),
        LandStatEntry(
            taskLocalId = 103L,
            taskId = UUID.fromString("cccccccc-cccc-cccc-cccc-cccccccccccc"),
            locationX = 201.0f,
            locationY = 45.0f,
            locationZ = 31.0f,
            score = 0.314f,
            taskName = "Alpha Security Orb",
            ownerName = "Aria Linden",
        ),
    )

    @Test
    fun filterAndSortMatchesObjectAndOwnerAndSortsByScoreOrName() {
        val byScore = EstateTopObjectsState.filterAndSort(sampleEntries, "", LandStatSortOrder.SCORE_DESC)
        assertEquals(listOf("Dance Floor Controller", "Vendor Terminal v4", "Alpha Security Orb"), byScore.map { it.taskName })

        val byName = EstateTopObjectsState.filterAndSort(sampleEntries, "", LandStatSortOrder.NAME_ASC)
        assertEquals(listOf("Alpha Security Orb", "Dance Floor Controller", "Vendor Terminal v4"), byName.map { it.taskName })

        val ownerFiltered = EstateTopObjectsState.filterAndSort(sampleEntries, "voss", LandStatSortOrder.SCORE_DESC)
        assertEquals(listOf("Vendor Terminal v4"), ownerFiltered.map { it.taskName })

        assertEquals("0.842 ms", EstateTopObjectsState.formatScore(0.842f, "%1\$s ms", Locale.ENGLISH))
        assertEquals("(128, 94, 24)", EstateTopObjectsState.formatCoordinates(128.4f, 94.2f, 24.1f))
        assertTrue(
            EstateTopObjectsState.matchesBeacon(
                sampleEntries.first(),
                WorldBeacon("Dance Floor Controller", Vec3(128f, 94f, 24f), localId = 101L),
            ),
        )
        assertFalse(EstateTopObjectsState.matchesBeacon(sampleEntries.first(), null))
    }

    @Test
    fun estateTopObjectsContentSupportsModeSwitchingFilteringTouchTargetsAndActions() {
        var currentType by mutableStateOf(LandStatReportType.TOP_SCRIPTS)
        var filterText by mutableStateOf("")
        var sortOrder by mutableStateOf(LandStatSortOrder.SCORE_DESC)
        var beaconTarget: LandStatEntry? = null
        var teleportTarget: LandStatEntry? = null
        var returnTarget: LandStatEntry? = null

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EstateTopObjectsContent(
                    reportType = currentType,
                    reportState = LandStatReportState(
                        reportType = currentType,
                        entries = sampleEntries,
                        totalObjectCount = sampleEntries.size,
                        isLoading = false,
                        hasReceivedReply = true,
                    ),
                    isConnected = true,
                    filterText = filterText,
                    sortOrder = sortOrder,
                    activeBeacon = null,
                    onSelectReportType = { currentType = it },
                    onFilterChange = { filterText = it },
                    onToggleSortOrder = {
                        sortOrder = if (sortOrder == LandStatSortOrder.SCORE_DESC) {
                            LandStatSortOrder.NAME_ASC
                        } else {
                            LandStatSortOrder.SCORE_DESC
                        }
                    },
                    onToggleBeacon = { beaconTarget = it },
                    onTeleport = { teleportTarget = it },
                    onRequestReturn = { returnTarget = it },
                )
            }
        }

        val _ = composeRule.onNodeWithText("Dance Floor Controller").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_top_objects_sort_btn").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_top_object_101_beacon_btn").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_top_object_101_teleport_btn").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_top_object_101_return_btn").assertHeightIsAtLeast(48.dp)

        // Switch mode to Top Colliders
        val _ = composeRule.onNodeWithTag("estate_top_objects_tab_top_colliders").performClick()
        composeRule.waitForIdle()
        assertEquals(LandStatReportType.TOP_COLLIDERS, currentType)

        // Trigger row actions
        val _ = composeRule.onNodeWithTag("estate_top_object_101_beacon_btn").performClick()
        val _ = composeRule.onNodeWithTag("estate_top_object_101_teleport_btn").performClick()
        val _ = composeRule.onNodeWithTag("estate_top_object_101_return_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(101L, beaconTarget?.taskLocalId)
        assertEquals(101L, teleportTarget?.taskLocalId)
        assertEquals(101L, returnTarget?.taskLocalId)

        // Filter to Liam Voss
        composeRule.onNodeWithTag("estate_top_objects_filter_input").performTextInput("Liam")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithText("Vendor Terminal v4").assertIsDisplayed()
        composeRule.onNodeWithTag("estate_top_object_101").assertDoesNotExist()
    }

    @Test
    fun estateTopObjectsContentDisablesSimulatorActionsWhenDisconnected() {
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EstateTopObjectsContent(
                    reportType = LandStatReportType.TOP_SCRIPTS,
                    reportState = LandStatReportState(
                        reportType = LandStatReportType.TOP_SCRIPTS,
                        entries = listOf(sampleEntries.first()),
                        totalObjectCount = 1,
                        isLoading = false,
                        hasReceivedReply = true,
                    ),
                    isConnected = false,
                    filterText = "",
                    sortOrder = LandStatSortOrder.SCORE_DESC,
                    activeBeacon = null,
                    onSelectReportType = {},
                    onFilterChange = {},
                    onToggleSortOrder = {},
                    onToggleBeacon = {},
                    onTeleport = {},
                    onRequestReturn = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("estate_top_objects_reconnecting_banner").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_top_object_101_teleport_btn").assertIsNotEnabled()
        val _ = composeRule.onNodeWithTag("estate_top_object_101_return_btn").assertIsNotEnabled()
    }

    @Test
    fun estateCovenantViewerRendersLoadingEmptyErrorRetryAndLoadedStates() {
        var state by mutableStateOf<CovenantLoadState>(CovenantLoadState.Loading)
        var retries = 0

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                EstateCovenantViewer(
                    state = state,
                    onRetry = { retries++ },
                )
            }
        }
        composeRule.mainClock.advanceTimeByFrame()

        val _ = composeRule.onNodeWithTag("estate_covenant_loading").assertIsDisplayed()

        state = CovenantLoadState.NoCovenant
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_covenant_none").assertIsDisplayed()

        state = CovenantLoadState.Failed("Timed out")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_covenant_error").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("estate_covenant_retry_btn").assertHeightIsAtLeast(48.dp)
        val _ = composeRule.onNodeWithTag("estate_covenant_retry_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(1, retries)

        state = CovenantLoadState.Loaded("1. Keep skyboxes above 500m.")
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("estate_covenant_text_box").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("1. Keep skyboxes above 500m.").assertIsDisplayed()
    }

    @Test
    fun compact360DpSheetChromeHasNoActionLabelOverflowAcrossAllDensitiesAt100And130PercentFontScale() {
        var activeProfile by mutableStateOf(DensityProfile.COMPACT)
        var activeFontScale by mutableStateOf(1.0f)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.densityProfile == activeProfile }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                EstateTopObjectsSheetChromeContainer(
                    width = 360.dp,
                    fontScale = activeFontScale,
                )
            }
        }

        for (fontScale in listOf(1.0f, 1.3f)) {
            activeFontScale = fontScale
            for (profile in DensityProfile.entries) {
                activeProfile = profile
                composeRule.waitForIdle()

                assertActionButtonsReadableAndAccessible(
                    contextLabel = "en w360dp density=$profile fontScale=$fontScale",
                )
            }
        }
    }

    @Test
    @Config(qualifiers = "es-w360dp-h891dp")
    fun compact360DpSpanishLabelsWrapCleanlyWithoutTruncationAcrossDensities() {
        var activeProfile by mutableStateOf(DensityProfile.COMPACT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.densityProfile == activeProfile }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                EstateTopObjectsSheetChromeContainer(
                    width = 360.dp,
                    fontScale = 1.0f,
                )
            }
        }

        for (profile in DensityProfile.entries) {
            activeProfile = profile
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithText("Teletransportar").assertIsDisplayed()
            assertActionButtonsReadableAndAccessible(
                contextLabel = "es w360dp density=$profile",
            )
            assertButtonsFitWithinWidthWithoutOverlap(
                maxWidth = 360.dp,
                requireWrap = profile == DensityProfile.COMFORTABLE,
            )
        }
    }

    @Test
    @Config(qualifiers = "de-w360dp-h891dp")
    fun compact360DpGermanLabelsWrapCleanlyWithoutTruncationAcrossDensities() {
        var activeProfile by mutableStateOf(DensityProfile.COMPACT)

        composeRule.setContent {
            val layout = LayoutPacks.ALL.first { it.densityProfile == activeProfile }
            LinkpointTheme(palette = Palettes.ALL.first(), layout = layout) {
                EstateTopObjectsSheetChromeContainer(
                    width = 360.dp,
                    fontScale = 1.0f,
                )
            }
        }

        for (profile in DensityProfile.entries) {
            activeProfile = profile
            composeRule.waitForIdle()

            val _ = composeRule.onNodeWithText("Teleportieren").assertIsDisplayed()
            val _ = composeRule.onNodeWithText("Zurückgeben").assertIsDisplayed()
            assertActionButtonsReadableAndAccessible(
                contextLabel = "de w360dp density=$profile",
            )
            assertButtonsFitWithinWidthWithoutOverlap(
                maxWidth = 360.dp,
                requireWrap = profile == DensityProfile.COMFORTABLE,
            )
        }
    }

    @Composable
    private fun EstateTopObjectsSheetChromeContainer(
        width: Dp,
        fontScale: Float,
    ) {
        val baseDensity = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density = baseDensity.density, fontScale = fontScale),
        ) {
            Box(modifier = Modifier.width(width)) {
                ThemedToolPanel(
                    title = "Top Objects",
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    EstateTopObjectsContent(
                        reportType = LandStatReportType.TOP_SCRIPTS,
                        reportState = LandStatReportState(
                            reportType = LandStatReportType.TOP_SCRIPTS,
                            entries = listOf(sampleEntries.first()),
                            totalObjectCount = 1,
                            isLoading = false,
                            hasReceivedReply = true,
                        ),
                        isConnected = true,
                        filterText = "",
                        sortOrder = LandStatSortOrder.SCORE_DESC,
                        activeBeacon = null,
                        onSelectReportType = {},
                        onFilterChange = {},
                        onToggleSortOrder = {},
                        onToggleBeacon = {},
                        onTeleport = {},
                        onRequestReturn = {},
                    )
                }
            }
        }
    }

    private fun assertActionButtonsReadableAndAccessible(contextLabel: String) {
        val tags = listOf(
            "estate_top_object_101_beacon_btn",
            "estate_top_object_101_teleport_btn",
            "estate_top_object_101_return_btn",
        )
        for (tag in tags) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertIsDisplayed()
            val _ = node.assertHeightIsAtLeast(48.dp)
            assertButtonLabelHasNoVisualOverflow("$tag ($contextLabel)", node)
        }
    }

    private fun assertButtonsFitWithinWidthWithoutOverlap(
        maxWidth: Dp,
        requireWrap: Boolean,
    ) {
        val beaconBounds = composeRule.onNodeWithTag("estate_top_object_101_beacon_btn").getUnclippedBoundsInRoot()
        val teleportBounds = composeRule.onNodeWithTag("estate_top_object_101_teleport_btn").getUnclippedBoundsInRoot()
        val returnBounds = composeRule.onNodeWithTag("estate_top_object_101_return_btn").getUnclippedBoundsInRoot()

        assertTrue("Beacon button should stay within $maxWidth", beaconBounds.right <= maxWidth)
        assertTrue("Teleport button should stay within $maxWidth", teleportBounds.right <= maxWidth)
        assertTrue("Return button should stay within $maxWidth", returnBounds.right <= maxWidth)

        val pairs = listOf(
            "beacon vs teleport" to (beaconBounds to teleportBounds),
            "beacon vs return" to (beaconBounds to returnBounds),
            "teleport vs return" to (teleportBounds to returnBounds),
        )
        for ((name, boundsPair) in pairs) {
            val (a, b) = boundsPair
            val horizontalOverlap = a.left < b.right - 0.5.dp && b.left < a.right - 0.5.dp
            val verticalOverlap = a.top < b.bottom - 0.5.dp && b.top < a.bottom - 0.5.dp
            assertFalse("Expected no overlap for $name: a=$a, b=$b", horizontalOverlap && verticalOverlap)
        }

        if (requireWrap) {
            assertTrue(
                "Long localized buttons should wrap onto a second line in COMFORTABLE density",
                returnBounds.top >= beaconBounds.bottom || teleportBounds.top >= beaconBounds.bottom,
            )
        }
    }

    private fun assertButtonLabelHasNoVisualOverflow(
        label: String,
        node: SemanticsNodeInteraction,
    ) {
        val results = mutableListOf<TextLayoutResult>()
        val action = node.fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action
        val invoked = action?.invoke(results) == true
        assertTrue("Expected GetTextLayoutResult action on $label", invoked)
        assertTrue("Expected TextLayoutResult on $label", results.isNotEmpty())
        val layout = results.first()
        val lastLine = layout.lineCount - 1
        assertFalse(
            "Expected $label not to ellipsize or clip horizontally " +
                "(lines=${layout.lineCount}, size=${layout.size}, " +
                "lineRight=${layout.getLineRight(lastLine)}, " +
                "didOverflowHeight=${layout.didOverflowHeight}, " +
                "ellipsized=${layout.isLineEllipsized(lastLine)})",
            layout.isLineEllipsized(lastLine) ||
                layout.didOverflowHeight ||
                layout.getLineRight(lastLine) > layout.size.width.toFloat() + 0.5f,
        )
    }
}
