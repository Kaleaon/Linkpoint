package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.tools.ActiveGesture
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import app.linkpoint.viewer.ui.components.ThemedButton
import app.linkpoint.viewer.ui.components.ThemedButtonVariant
import app.linkpoint.viewer.ui.components.ThemedFlowActionRow
import app.linkpoint.viewer.ui.components.ThemedSelectionActionBar
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

/**
 * Behavioral Robolectric Compose layout tests verifying [ThemedSelectionActionBar],
 * [ThemedFlowActionRow] (`fillMaxWidth = false`), compact [ThemedButtonVariant.TEXT] padding,
 * `build_multiselect_bar`, and `gestures_bulk_action_bar` at 360dp and 600dp viewports across
 * Compact, Standard, and Comfortable densities, 200% font scale, and long locales (German, Russian).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w600dp-h1200dp", application = TestLinkpointApp::class)
class SelectionActionBarLayoutComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val filterDispatcher = UnconfinedTestDispatcher()
    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null

    private val densityPacks = listOf(
        LayoutPacks.CYBERPUNK, // COMPACT
        LayoutPacks.TERMINAL, // STANDARD
        LayoutPacks.M3_EXPRESSIVE, // COMFORTABLE
    )

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun configureConnectedSession(session: ViewerSession, agentId: UUID = UUID.randomUUID()) {
        val stateField = ViewerSession::class.java.getDeclaredField("_state")
        stateField.isAccessible = true
        (stateField.get(session) as MutableStateFlow<ConnectionState>).value = ConnectionState.CONNECTED

        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, agentId)

        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())

        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)
    }

    private fun prim(localId: Long): SimObject = SimObject(
        localId = localId,
        fullId = UUID(0L, localId),
        parentId = 0L,
        position = Vec3(100f, 100f, 25f),
        scale = Vec3(2f, 2f, 2f),
        rotation = Quat.IDENTITY,
        textures = TextureEntry(
            FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
            emptyMap(),
        ),
    )

    private fun sampleGestures(): Pair<List<ActiveGesture>, List<InventoryItem>> {
        val waveId = UUID.randomUUID()
        val spinId = UUID.randomUUID()
        val clapId = UUID.randomUUID()
        val active = listOf(
            ActiveGesture(
                itemId = waveId,
                assetId = UUID.randomUUID(),
                name = "Dance Wave",
                trigger = "/wave",
                steps = listOf(GestureStep.Chat("Hi!")),
                loaded = true,
            ),
            ActiveGesture(
                itemId = spinId,
                assetId = UUID.randomUUID(),
                name = "Dance Spin",
                trigger = "/spin",
                steps = listOf(GestureStep.Chat("Spinning!")),
                loaded = true,
            ),
        )
        val inv = listOf(
            InventoryItem(
                id = waveId,
                parentId = UUID.randomUUID(),
                name = "Dance Wave",
                assetType = InventoryActionLogic.ASSET_GESTURE,
                invType = 20,
                description = "",
                assetId = active[0].assetId,
            ),
            InventoryItem(
                id = clapId,
                parentId = UUID.randomUUID(),
                name = "Quiet Clap",
                assetType = InventoryActionLogic.ASSET_GESTURE,
                invType = 20,
                description = "",
                assetId = UUID.randomUUID(),
            ),
        )
        return active to inv
    }

    private fun assertNoOverlap(labelA: String, a: DpRect, labelB: String, b: DpRect) {
        val tolerance = 1.dp
        val horizontalOverlap = a.left + tolerance < b.right && b.left + tolerance < a.right
        val verticalOverlap = a.top + tolerance < b.bottom && b.top + tolerance < a.bottom
        assertTrue(
            "$labelA ($a) should not overlap $labelB ($b)",
            !(horizontalOverlap && verticalOverlap),
        )
    }

    private fun assertAllNonOverlapping(boundsByTag: Map<String, DpRect>) {
        val entries = boundsByTag.entries.toList()
        for (i in entries.indices) {
            for (j in i + 1 until entries.size) {
                assertNoOverlap(entries[i].key, entries[i].value, entries[j].key, entries[j].value)
            }
        }
    }

    @Test
    fun themedSelectionActionBarAdaptsBetweenCompactStackedAndWideSingleRow() {
        var containerWidth by mutableStateOf(360.dp)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.M3_EXPRESSIVE,
            ) {
                Box(modifier = Modifier.width(containerWidth)) {
                    ThemedSelectionActionBar(
                        modifier = Modifier.testTag("adaptive_bar"),
                        summary = {
                            Text(
                                text = "3 prims selected (root #203)",
                                modifier = Modifier.testTag("adaptive_summary"),
                            )
                        },
                        actions = {
                            ThemedButton(
                                onClick = {},
                                variant = ThemedButtonVariant.TONAL,
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("adaptive_act_1"),
                            ) { Text("Align") }
                            ThemedButton(
                                onClick = {},
                                modifier = Modifier.defaultMinSize(minHeight = 48.dp).testTag("adaptive_act_2"),
                            ) { Text("Link") }
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // 360dp: stacked two-tier layout (actions placed below summary)
        val compactSummary = composeRule.onNodeWithTag("adaptive_summary").getUnclippedBoundsInRoot()
        val compactAct1 = composeRule.onNodeWithTag("adaptive_act_1").getUnclippedBoundsInRoot()
        val compactAct2 = composeRule.onNodeWithTag("adaptive_act_2").getUnclippedBoundsInRoot()
        assertTrue("Compact summary width (${compactSummary.width}) must be non-zero", compactSummary.width > 0.dp)
        assertTrue(
            "Compact actions top (${compactAct1.top}) should stack below summary bottom (${compactSummary.bottom})",
            compactAct1.top >= compactSummary.bottom,
        )
        assertTrue("Compact action 1 height >= 48dp", compactAct1.height >= 48.dp)
        assertTrue("Compact action 2 height >= 48dp", compactAct2.height >= 48.dp)
        assertNoOverlap("adaptive_act_1", compactAct1, "adaptive_act_2", compactAct2)

        // 600dp: single horizontal row without starving summary
        containerWidth = 600.dp
        composeRule.waitForIdle()
        val wideSummary = composeRule.onNodeWithTag("adaptive_summary").getUnclippedBoundsInRoot()
        val wideAct1 = composeRule.onNodeWithTag("adaptive_act_1").getUnclippedBoundsInRoot()
        val wideAct2 = composeRule.onNodeWithTag("adaptive_act_2").getUnclippedBoundsInRoot()
        assertTrue("Wide summary width (${wideSummary.width}) must be non-zero", wideSummary.width > 0.dp)
        assertTrue(
            "Wide actions (${wideAct1.left}) should sit to the right of summary (${wideSummary.right})",
            wideAct1.left >= wideSummary.right - 1.dp,
        )
        assertTrue(
            "Wide summary (${wideSummary.top}..${wideSummary.bottom}) and action (${wideAct1.top}..${wideAct1.bottom}) should share one horizontal row",
            wideSummary.top < wideAct1.bottom && wideAct1.top < wideSummary.bottom,
        )
        assertNoOverlap("adaptive_summary", wideSummary, "adaptive_act_1", wideAct1)
        assertNoOverlap("adaptive_act_1", wideAct1, "adaptive_act_2", wideAct2)
    }

    @Test
    fun themedFlowActionRowFillMaxWidthFalsePreservesWeightedRowSibling() {
        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = LayoutPacks.TERMINAL,
            ) {
                Row(
                    modifier = Modifier.width(360.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Weighted summary",
                        modifier = Modifier.weight(1f).testTag("weighted_summary"),
                    )
                    ThemedFlowActionRow(
                        fillMaxWidth = false,
                        horizontalSpacing = 6.dp,
                    ) {
                        ThemedButton(
                            onClick = {},
                            modifier = Modifier.testTag("inline_flow_btn"),
                        ) { Text("Action") }
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val summaryBounds = composeRule.onNodeWithTag("weighted_summary").getUnclippedBoundsInRoot()
        val buttonBounds = composeRule.onNodeWithTag("inline_flow_btn").getUnclippedBoundsInRoot()
        assertTrue(
            "Weighted sibling width (${summaryBounds.width}) should not be starved when fillMaxWidth = false",
            summaryBounds.width >= 100.dp,
        )
        assertTrue("Flow button width (${buttonBounds.width}) should be non-zero", buttonBounds.width >= 48.dp)
        assertNoOverlap("weighted_summary", summaryBounds, "inline_flow_btn", buttonBounds)
    }

    @Test
    fun themedTextButtonUsesCompactHorizontalPaddingWith48DpTouchTarget() {
        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK)

        composeRule.setContent {
            LinkpointTheme(
                palette = Palettes.ALL.first(),
                layout = activePack,
            ) {
                Column(modifier = Modifier.width(360.dp)) {
                    ThemedButton(
                        onClick = {},
                        variant = ThemedButtonVariant.TEXT,
                        modifier = Modifier.testTag("compact_text_btn"),
                    ) {
                        Spacer(Modifier.width(60.dp))
                        Text("Deselect all")
                    }
                    ThemedButton(
                        onClick = {},
                        variant = ThemedButtonVariant.OUTLINED,
                        modifier = Modifier.testTag("standard_outlined_btn"),
                    ) {
                        Spacer(Modifier.width(60.dp))
                        Text("Deselect all")
                    }
                }
            }
        }

        for (pack in densityPacks) {
            activePack = pack
            composeRule.waitForIdle()
            val textBounds = composeRule.onNodeWithTag("compact_text_btn").getUnclippedBoundsInRoot()
            val outlinedBounds = composeRule.onNodeWithTag("standard_outlined_btn").getUnclippedBoundsInRoot()
            assertTrue(
                "${pack.densityProfile}: TEXT button width (${textBounds.width}) should be narrower than OUTLINED (${outlinedBounds.width})",
                textBounds.width < outlinedBounds.width,
            )
            assertTrue(
                "${pack.densityProfile}: TEXT button height (${textBounds.height}) must be >= 48dp",
                textBounds.height >= 48.dp,
            )
            assertTrue(
                "${pack.densityProfile}: OUTLINED button height (${outlinedBounds.height}) must be >= 48dp",
                outlinedBounds.height >= 48.dp,
            )
        }
    }

    @Test
    fun buildMultiselectBarRendersReadableBoundsAt360DpAcrossDensitiesAnd200PercentFontScale() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        configureConnectedSession(app.host.session)
        val p1 = prim(localId = 201L)
        val p2 = prim(localId = 202L)
        val p3 = prim(localId = 203L)
        app.host.session.scene.putForTest(p1)
        app.host.session.scene.putForTest(p2)
        app.host.session.scene.putForTest(p3)

        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK)
        var fontScale by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = activePack,
                ) {
                    Box(modifier = Modifier.width(360.dp)) {
                        BuildStudioSheet(
                            host = app.host,
                            selectedObject = p3,
                            selectedLocalIds = listOf(201L, 202L, 203L),
                            initialTab = BuildStudioTab.OBJECT,
                            onClose = {},
                        )
                    }
                }
            }
        }

        val scenarios = densityPacks.map { it to 1.0f } + listOf(LayoutPacks.M3_EXPRESSIVE to 2.0f)
        for ((pack, scale) in scenarios) {
            activePack = pack
            fontScale = scale
            composeRule.waitForIdle()

            val tag = "${pack.densityProfile}@${(scale * 100).toInt()}%"
            val _ = composeRule.onNodeWithTag("build_multiselect_bar").assertIsDisplayed()

            val landImpact = composeRule.onNodeWithTag("build_selection_land_impact").getUnclippedBoundsInRoot()
            val moreInfo = composeRule.onNodeWithTag("build_weights_more_info").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val align = composeRule.onNodeWithTag("build_bar_align").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val link = composeRule.onNodeWithTag("build_bar_link").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val delink = composeRule.onNodeWithTag("build_bar_delink").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()

            assertTrue("$tag landImpact width (${landImpact.width}) must be non-zero", landImpact.width > 0.dp)
            assertTrue("$tag moreInfo width (${moreInfo.width}) must be readable", moreInfo.width >= 48.dp)
            assertTrue("$tag align width (${align.width}) must be readable", align.width >= 48.dp)
            assertTrue("$tag link width (${link.width}) must be readable", link.width >= 48.dp)
            assertTrue("$tag delink width (${delink.width}) must be readable", delink.width >= 48.dp)

            assertAllNonOverlapping(
                mapOf(
                    "$tag/landImpact" to landImpact,
                    "$tag/moreInfo" to moreInfo,
                    "$tag/align" to align,
                    "$tag/link" to link,
                    "$tag/delink" to delink,
                ),
            )
        }
    }

    @Test
    fun gesturesBulkActionBarRendersReadableBoundsAt360DpAcrossDensitiesAnd200PercentFontScale() {
        verifyGesturesBulkBarAt360Dp(includeDoubleFontScale = true)
    }

    @Test
    @Config(sdk = [35], qualifiers = "de-w360dp-h900dp", application = TestLinkpointApp::class)
    fun gesturesBulkActionBarRendersReadableBoundsInGermanAt360Dp() {
        verifyGesturesBulkBarAt360Dp(includeDoubleFontScale = false)
    }

    @Test
    @Config(sdk = [35], qualifiers = "ru-w360dp-h900dp", application = TestLinkpointApp::class)
    fun gesturesBulkActionBarRendersReadableBoundsInRussianAt360Dp() {
        verifyGesturesBulkBarAt360Dp(includeDoubleFontScale = false)
    }

    private fun verifyGesturesBulkBarAt360Dp(includeDoubleFontScale: Boolean) {
        val (active, inv) = sampleGestures()
        var activePack by mutableStateOf(LayoutPacks.CYBERPUNK)
        var fontScale by mutableFloatStateOf(1.0f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                LinkpointTheme(
                    palette = Palettes.ALL.first(),
                    layout = activePack,
                ) {
                    Box(modifier = Modifier.width(360.dp)) {
                        GesturesScreenContent(
                            activeGestures = active,
                            inventoryGestures = inv,
                            filterDispatcher = filterDispatcher,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Enter selection mode via header toggle and select all so the longer "Deselect all" label is displayed
        val _ = composeRule.onNodeWithTag("gestures_select_toggle_button").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("gestures_bulk_select_all").performClick()
        composeRule.waitForIdle()

        val scenarios = buildList {
            for (pack in densityPacks) {
                add(pack to 1.0f)
            }
            if (includeDoubleFontScale) {
                add(LayoutPacks.M3_EXPRESSIVE to 2.0f)
            }
        }

        for ((pack, scale) in scenarios) {
            activePack = pack
            fontScale = scale
            composeRule.waitForIdle()

            val tag = "${pack.densityProfile}@${(scale * 100).toInt()}%"
            val _ = composeRule.onNodeWithTag("gestures_bulk_action_bar").assertIsDisplayed()

            val count = composeRule.onNodeWithTag("gestures_bulk_selected_count").getUnclippedBoundsInRoot()
            val selectAll = composeRule.onNodeWithTag("gestures_bulk_select_all").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val activate = composeRule.onNodeWithTag("gestures_bulk_activate").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()
            val deactivate = composeRule.onNodeWithTag("gestures_bulk_deactivate").assertHeightIsAtLeast(48.dp).getUnclippedBoundsInRoot()

            assertTrue("$tag count width (${count.width}) must be non-zero", count.width > 0.dp)
            assertTrue("$tag selectAll width (${selectAll.width}) must be readable", selectAll.width >= 48.dp)
            assertTrue("$tag activate width (${activate.width}) must be readable", activate.width >= 48.dp)
            assertTrue("$tag deactivate width (${deactivate.width}) must be readable", deactivate.width >= 48.dp)

            assertAllNonOverlapping(
                mapOf(
                    "$tag/count" to count,
                    "$tag/selectAll" to selectAll,
                    "$tag/activate" to activate,
                    "$tag/deactivate" to deactivate,
                ),
            )
        }
    }
}
