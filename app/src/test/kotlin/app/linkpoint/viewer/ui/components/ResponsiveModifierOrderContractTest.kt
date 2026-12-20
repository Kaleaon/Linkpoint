package app.linkpoint.viewer.ui.components

import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.linkpoint.viewer.theme.CardStyle
import app.linkpoint.viewer.theme.LayoutPacks
import app.linkpoint.viewer.theme.LookResolver
import app.linkpoint.viewer.ui.DevicePostureKind
import app.linkpoint.viewer.ui.HingeBoundsPx
import app.linkpoint.viewer.ui.NavDestination
import app.linkpoint.viewer.ui.PersistentSidePaneMode
import app.linkpoint.viewer.ui.SplitCockpitMode
import app.linkpoint.viewer.ui.WindowPostureState
import app.linkpoint.viewer.ui.isDetailSplitDestination
import app.linkpoint.viewer.ui.resolveNonWorldSplitMode
import app.linkpoint.viewer.ui.shouldCyclePersistentPaneOnKeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic contract tests for responsive layout primitives:
 * verifies [effectiveResponsiveMaxWidth], [resolveAdaptiveSheetSpec], [resolveNonWorldSplitMode],
 * [PersistentSidePaneMode], [NavDestination.isDetailSplitDestination], and
 * [shouldCyclePersistentPaneOnKeyEvent].
 *
 * The static modifier-order check (`fillMaxSize`/`fillMaxWidth` before `widthIn(max = ...)`)
 * is enforced in CI preflight by `tools/ci/check_kotlin_source_invariants.py`.
 */
class ResponsiveModifierOrderContractTest {

    @Test
    fun effectiveResponsiveMaxWidthHonorsSmallerOfCapAndLookMeasure() {
        assertEquals(520.dp, effectiveResponsiveMaxWidth(maxWidth = 760.dp, lookMeasure = 520.dp))
        assertEquals(480.dp, effectiveResponsiveMaxWidth(maxWidth = 480.dp, lookMeasure = 520.dp))
        assertEquals(520.dp, effectiveResponsiveMaxWidth(maxWidth = Dp.Unspecified, lookMeasure = 520.dp))
        assertEquals(760.dp, effectiveResponsiveMaxWidth(maxWidth = 760.dp, lookMeasure = null))
        assertEquals(Dp.Unspecified, effectiveResponsiveMaxWidth(maxWidth = Dp.Unspecified, lookMeasure = null))
    }

    @Test
    fun adaptiveSheetBreakpointsMatchReaderAndStudioSpecs() {
        // Phone (< 600.dp)
        assertEquals(
            AdaptiveSheetPresentation.BOTTOM_SHEET,
            resolveAdaptiveSheetSpec(412.dp, AdaptiveSheetArchetype.CONTENT_READER).presentation,
        )
        assertEquals(
            AdaptiveSheetPresentation.BOTTOM_SHEET,
            resolveAdaptiveSheetSpec(412.dp, AdaptiveSheetArchetype.CREATIVE_STUDIO).presentation,
        )

        // Tablet (600..1023.dp)
        val tabletReader = resolveAdaptiveSheetSpec(720.dp, AdaptiveSheetArchetype.CONTENT_READER)
        assertEquals(AdaptiveSheetPresentation.TRAILING_SIDE_SHEET, tabletReader.presentation)
        assertEquals(480.dp, tabletReader.maxWidth)
        assertFalse(tabletReader.twoColumn)

        val tabletStudio = resolveAdaptiveSheetSpec(720.dp, AdaptiveSheetArchetype.CREATIVE_STUDIO)
        assertEquals(AdaptiveSheetPresentation.TRAILING_SIDE_SHEET, tabletStudio.presentation)
        assertEquals(720.dp, tabletStudio.maxWidth)
        assertTrue(tabletStudio.twoColumn)

        // Desktop (>= 1024.dp)
        val desktopReader = resolveAdaptiveSheetSpec(1024.dp, AdaptiveSheetArchetype.CONTENT_READER)
        assertEquals(AdaptiveSheetPresentation.CENTERED_MODAL, desktopReader.presentation)
        assertEquals(560.dp, desktopReader.maxWidth)

        val desktopStudio = resolveAdaptiveSheetSpec(1024.dp, AdaptiveSheetArchetype.CREATIVE_STUDIO)
        assertEquals(AdaptiveSheetPresentation.CENTERED_MODAL, desktopStudio.presentation)
        assertEquals(860.dp, desktopStudio.maxWidth)
        assertTrue(desktopStudio.twoColumn)

        // Default archetype preserves bottom sheet at all sizes
        assertEquals(
            AdaptiveSheetPresentation.BOTTOM_SHEET,
            resolveAdaptiveSheetSpec(1280.dp, AdaptiveSheetArchetype.DEFAULT).presentation,
        )
    }

    @Test
    fun adaptiveSheetShapeForMatchesEveryLayoutPackAndPresentation() {
        val density = Density(1f)
        val probeSize = Size(400f, 600f)
        val dialogShape = RoundedCornerShape(18.dp)

        assertEquals(21, LayoutPacks.ALL.size)
        for (pack in LayoutPacks.ALL) {
            assertEquals(
                "${pack.key} BOTTOM_SHEET must reuse sheetTopShapeFor(pack)",
                sheetTopShapeFor(pack),
                adaptiveSheetShapeFor(pack, AdaptiveSheetPresentation.BOTTOM_SHEET, dialogShape),
            )
            assertEquals(
                "${pack.key} CENTERED_MODAL must reuse dialogShape",
                dialogShape,
                adaptiveSheetShapeFor(pack, AdaptiveSheetPresentation.CENTERED_MODAL, dialogShape),
            )

            val sideShape = adaptiveSheetShapeFor(
                pack,
                AdaptiveSheetPresentation.TRAILING_SIDE_SHEET,
                dialogShape,
            )
            val isSharp = pack.look.card == CardStyle.FLAT ||
                ((pack.look.card == CardStyle.BOX || pack.look.card == CardStyle.CRT) && pack.cornerSmall == 0.dp) ||
                (pack.look.card == CardStyle.BEVEL && LookResolver.isSharpBevel(pack))

            if (isSharp) {
                assertEquals(
                    "${pack.key} sharp TRAILING_SIDE_SHEET must use RectangleShape",
                    RectangleShape,
                    sideShape,
                )
            } else {
                if (pack.look.card == CardStyle.CHAMFER) {
                    assertTrue("${pack.key} TRAILING_SIDE_SHEET must use CutCornerShape", sideShape is CutCornerShape)
                } else {
                    assertTrue("${pack.key} TRAILING_SIDE_SHEET must use RoundedCornerShape", sideShape is RoundedCornerShape)
                }
                val cornerShape = sideShape as CornerBasedShape
                assertEquals(
                    "${pack.key} TRAILING_SIDE_SHEET topEnd must be 0.dp",
                    0f,
                    cornerShape.topEnd.toPx(probeSize, density),
                    0.01f,
                )
                assertEquals(
                    "${pack.key} TRAILING_SIDE_SHEET bottomEnd must be 0.dp",
                    0f,
                    cornerShape.bottomEnd.toPx(probeSize, density),
                    0.01f,
                )
                assertTrue(
                    "${pack.key} TRAILING_SIDE_SHEET topStart must be >= 0.dp",
                    cornerShape.topStart.toPx(probeSize, density) >= 0f,
                )
                assertTrue(
                    "${pack.key} TRAILING_SIDE_SHEET bottomStart must be >= 0.dp",
                    cornerShape.bottomStart.toPx(probeSize, density) >= 0f,
                )
                if (pack.look.card == CardStyle.CAP || pack.look.card == CardStyle.CHAMFER) {
                    assertTrue(
                        "${pack.key} TRAILING_SIDE_SHEET leading corners must be > 0.dp",
                        cornerShape.topStart.toPx(probeSize, density) > 0f &&
                            cornerShape.bottomStart.toPx(probeSize, density) > 0f,
                    )
                }
            }
        }
    }

    @Test
    fun nonWorldSplitModeAndDetailDestinationsAndCtrlKGuards() {
        val bookPosture = WindowPostureState(
            kind = DevicePostureKind.BOOK,
            hingeBoundsPx = HingeBoundsPx(350, 0, 370, 800),
            isSeparating = true,
        )
        assertEquals(SplitCockpitMode.NONE, resolveNonWorldSplitMode(412f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.NONE, resolveNonWorldSplitMode(720f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.WIDE_HORIZONTAL, resolveNonWorldSplitMode(840f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.BOOK, resolveNonWorldSplitMode(720f, bookPosture))

        // Detail destinations
        val expectedDetail = setOf(
            NavDestination.CHAT,
            NavDestination.INVENTORY,
            NavDestination.RADAR,
            NavDestination.OUTFITS,
            NavDestination.OBJECTS,
            NavDestination.PARCEL,
            NavDestination.TRANSACTIONS,
            NavDestination.MUTE_LIST,
        )
        for (dest in NavDestination.entries) {
            assertEquals(dest in expectedDetail, dest.isDetailSplitDestination())
        }

        // Mode cycling
        assertEquals(PersistentSidePaneMode.RADAR, PersistentSidePaneMode.BOTH.next())
        assertEquals(PersistentSidePaneMode.MAP, PersistentSidePaneMode.RADAR.next())
        assertEquals(PersistentSidePaneMode.BOTH, PersistentSidePaneMode.MAP.next())

        // Ctrl+K guards
        assertTrue(
            shouldCyclePersistentPaneOnKeyEvent(
                key = Key.K,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                textInputFocused = false,
                hasOpenModal = false,
                isPersistentRadarMapVisible = true,
            ),
        )
        assertFalse(
            shouldCyclePersistentPaneOnKeyEvent(
                key = Key.K,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                textInputFocused = true,
                hasOpenModal = false,
                isPersistentRadarMapVisible = true,
            ),
        )
        assertFalse(
            shouldCyclePersistentPaneOnKeyEvent(
                key = Key.K,
                type = KeyEventType.KeyDown,
                isCtrlPressed = true,
                textInputFocused = false,
                hasOpenModal = true,
                isPersistentRadarMapVisible = true,
            ),
        )
        assertFalse(
            shouldCyclePersistentPaneOnKeyEvent(
                key = Key.K,
                type = KeyEventType.KeyDown,
                isCtrlPressed = false,
                textInputFocused = false,
                hasOpenModal = false,
                isPersistentRadarMapVisible = true,
            ),
        )
    }
}
