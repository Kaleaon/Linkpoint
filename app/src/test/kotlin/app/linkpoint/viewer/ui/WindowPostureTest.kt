package app.linkpoint.viewer.ui

import android.graphics.Rect
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowLayoutInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class WindowPostureTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    private class FakeFoldingFeature(
        override val state: FoldingFeature.State,
        override val orientation: FoldingFeature.Orientation,
        override val isSeparating: Boolean,
        override val occlusionType: FoldingFeature.OcclusionType = FoldingFeature.OcclusionType.NONE,
        override val bounds: Rect = Rect(),
    ) : FoldingFeature

    @Test
    fun classifyFoldingFeature_classifiesFlatTabletopAndBookPostures() {
        val horizontalHinge = HingeBoundsPx(left = 0, top = 1104, right = 1812, bottom = 1104)
        val verticalHinge = HingeBoundsPx(left = 906, top = 0, right = 906, bottom = 2176)

        val flat =
            classifyFoldingFeature(
                isHalfOpened = false,
                isSeparating = false,
                isHorizontal = true,
                bounds = horizontalHinge,
            )
        assertEquals(DevicePostureKind.FLAT, flat.kind)
        assertFalse(flat.isSeparating)
        assertFalse(flat.isTabletop)
        assertFalse(flat.isBook)
        assertNull(flat.hingeBoundsPx)

        val tabletop =
            classifyFoldingFeature(
                isHalfOpened = true,
                isSeparating = true,
                isHorizontal = true,
                bounds = horizontalHinge,
            )
        assertEquals(DevicePostureKind.TABLETOP, tabletop.kind)
        assertTrue(tabletop.isSeparating)
        assertTrue(tabletop.isTabletop)
        assertFalse(tabletop.isBook)
        assertEquals(horizontalHinge, tabletop.hingeBoundsPx)

        val book =
            classifyFoldingFeature(
                isHalfOpened = true,
                isSeparating = true,
                isHorizontal = false,
                bounds = verticalHinge,
            )
        assertEquals(DevicePostureKind.BOOK, book.kind)
        assertTrue(book.isSeparating)
        assertTrue(book.isBook)
        assertFalse(book.isTabletop)
        assertEquals(verticalHinge, book.hingeBoundsPx)
    }

    @Test
    fun classifyWindowLayoutInfo_handlesNonFoldableFlatTabletopAndBookFeatures() {
        val nonFoldable = classifyWindowLayoutInfo(WindowLayoutInfo(emptyList()))
        assertEquals(WindowPostureState.FLAT, nonFoldable)

        val flatLayout =
            WindowLayoutInfo(
                listOf(
                    FakeFoldingFeature(
                        state = FoldingFeature.State.FLAT,
                        orientation = FoldingFeature.Orientation.HORIZONTAL,
                        isSeparating = false,
                    ),
                ),
            )
        assertEquals(WindowPostureState.FLAT, classifyWindowLayoutInfo(flatLayout))

        val tabletopLayout =
            WindowLayoutInfo(
                listOf(
                    FakeFoldingFeature(
                        state = FoldingFeature.State.HALF_OPENED,
                        orientation = FoldingFeature.Orientation.HORIZONTAL,
                        isSeparating = true,
                    ),
                ),
            )
        val tabletop = classifyWindowLayoutInfo(tabletopLayout)
        assertEquals(DevicePostureKind.TABLETOP, tabletop.kind)
        assertTrue(tabletop.isTabletop)
        assertNotNull(tabletop.hingeBoundsPx)

        val bookLayout =
            WindowLayoutInfo(
                listOf(
                    FakeFoldingFeature(
                        state = FoldingFeature.State.HALF_OPENED,
                        orientation = FoldingFeature.Orientation.VERTICAL,
                        isSeparating = true,
                    ),
                ),
            )
        val book = classifyWindowLayoutInfo(bookLayout)
        assertEquals(DevicePostureKind.BOOK, book.kind)
        assertTrue(book.isBook)
        assertNotNull(book.hingeBoundsPx)
    }

    @Test
    fun resolveSplitCockpitMode_preserves840dpRuleForFlatAndEnablesPosturesBelow840dp() {
        assertEquals(SplitCockpitMode.NONE, resolveSplitCockpitMode(412f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.NONE, resolveSplitCockpitMode(839.9f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.WIDE_HORIZONTAL, resolveSplitCockpitMode(840f, WindowPostureState.FLAT))
        assertEquals(SplitCockpitMode.WIDE_HORIZONTAL, resolveSplitCockpitMode(1200f, WindowPostureState.FLAT))

        val tabletop =
            WindowPostureState(
                kind = DevicePostureKind.TABLETOP,
                hingeBoundsPx = HingeBoundsPx(0, 1000, 1800, 1000),
                isSeparating = true,
            )
        assertEquals(SplitCockpitMode.TABLETOP, resolveSplitCockpitMode(600f, tabletop))
        assertEquals(SplitCockpitMode.TABLETOP, resolveSplitCockpitMode(960f, tabletop))

        val book =
            WindowPostureState(
                kind = DevicePostureKind.BOOK,
                hingeBoundsPx = HingeBoundsPx(900, 0, 900, 2100),
                isSeparating = true,
            )
        assertEquals(SplitCockpitMode.BOOK, resolveSplitCockpitMode(600f, book))
        assertEquals(SplitCockpitMode.BOOK, resolveSplitCockpitMode(960f, book))
    }

    @Test
    fun computeHingeSplitGeometry_expandsZeroCreaseAndRespectsPhysicalHingeAndContainerOffset() {
        // Flexible crease (0px) in a container offset by a 160px top bar.
        val crease =
            computeHingeSplitGeometry(
                containerOriginPx = 160f,
                containerSizePx = 2048f,
                hingeStartPx = 1104f,
                hingeEndPx = 1104f,
                minHingeGapPx = 48f,
                minPaneSizePx = 200f,
            )
        assertNotNull(crease)
        assertEquals(920f, crease!!.leadingSizePx, 0.01f)
        assertEquals(48f, crease.hingeGapPx, 0.01f)
        assertEquals(1080f, crease.trailingSizePx, 0.01f)

        // Physical hinge wider than minHingeGapPx is preserved verbatim.
        val physicalHinge =
            computeHingeSplitGeometry(
                containerOriginPx = 0f,
                containerSizePx = 1800f,
                hingeStartPx = 860f,
                hingeEndPx = 940f,
                minHingeGapPx = 48f,
                minPaneSizePx = 200f,
            )
        assertNotNull(physicalHinge)
        assertEquals(860f, physicalHinge!!.leadingSizePx, 0.01f)
        assertEquals(80f, physicalHinge.hingeGapPx, 0.01f)
        assertEquals(860f, physicalHinge.trailingSizePx, 0.01f)

        // Hinge outside container bounds yields null so caller falls back gracefully.
        val outOfBounds =
            computeHingeSplitGeometry(
                containerOriginPx = 0f,
                containerSizePx = 1000f,
                hingeStartPx = 1200f,
                hingeEndPx = 1220f,
                minHingeGapPx = 48f,
                minPaneSizePx = 200f,
            )
        assertNull(outOfBounds)
    }

    @Test
    fun rootAndCockpitWireWindowManagerPostureObserverAndMovableWorldViewport() {
        val postureSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WindowPosture.kt")
        assertTrue(postureSrc.contains("WindowInfoTracker"))
        assertTrue(postureSrc.contains("windowLayoutInfo(activity)"))
        assertTrue(postureSrc.contains("LocalWindowPosture"))

        val rootSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/Root.kt")
        assertTrue(rootSrc.contains("LocalWindowPosture provides windowPosture"))
        assertTrue(rootSrc.contains("resolveSplitCockpitMode("))
        assertTrue(rootSrc.contains("SplitCockpitMode.TABLETOP"))
        assertTrue(rootSrc.contains("SplitCockpitMode.BOOK"))
        assertTrue(rootSrc.contains("posture_hinge_spacer"))
        assertTrue(rootSrc.contains("Alignment.BottomCenter"))
        assertTrue(rootSrc.contains("R.string.shell_root_open_bottom_cockpit"))
        assertTrue(rootSrc.contains("Modifier.weight(0.64f).fillMaxHeight()"))
        assertTrue(rootSrc.contains("Modifier.weight(0.36f).fillMaxHeight()"))

        val cockpitSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/AdaptiveSplitCockpit.kt")
        assertTrue(cockpitSrc.contains("LocalWindowPosture.current"))
        assertTrue(cockpitSrc.contains("R.string.shell_root_collapse_bottom_cockpit"))
        assertTrue(cockpitSrc.contains("R.string.shell_root_collapse_side_cockpit"))
    }
}
