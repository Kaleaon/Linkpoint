package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MultiHudStateTest {

    @Test
    fun reconcileWornHudsAutoShowsAllNewlyWornHudsSimultaneously() {
        val state = MultiHudState()
        val wornAtLogin = listOf(101L, 102L, 103L)

        assertTrue(state.reconcileWornHuds(wornAtLogin))

        assertEquals(listOf(101L, 102L, 103L), state.visibleHudIds)
        assertEquals(103L, state.activeEditHudId)
        assertEquals(103L, state.displayedHudId)
    }

    @Test
    fun manualHidePersistsAcrossSubsequentReconcileCalls() {
        val state = MultiHudState()
        val initial = listOf(101L, 102L)
        state.reconcileWornHuds(initial)
        assertEquals(listOf(101L, 102L), state.visibleHudIds)

        state.toggleVisible(101L)
        assertEquals(listOf(102L), state.visibleHudIds)
        assertEquals(102L, state.activeEditHudId)

        // Subsequent scene syncs with the same worn HUDs must not re-show the manually hidden HUD,
        // while a newly worn third HUD auto-shows alongside the currently visible HUD.
        state.reconcileWornHuds(listOf(101L, 102L, 103L))
        assertEquals(listOf(102L, 103L), state.visibleHudIds)
        assertFalse(101L in state.visibleHudIds)
    }

    @Test
    fun detachedHudsAreAutoRemovedAndActiveEditFallsBack() {
        val state = MultiHudState()
        state.reconcileWornHuds(listOf(201L, 202L))
        state.focusForEdit(201L)
        state.adjustScale(0.25f)
        assertEquals(201L, state.activeEditHudId)

        // Detach HUD A (201)
        state.reconcileWornHuds(listOf(202L))
        assertEquals(listOf(202L), state.visibleHudIds)
        assertEquals(202L, state.activeEditHudId)
        assertFalse(201L in state.layoutSnapshots())
    }

    @Test
    fun perHudScaleAndOffsetAreIndependent() {
        val state = MultiHudState()
        state.reconcileWornHuds(listOf(301L, 302L))

        state.focusForEdit(301L)
        state.adjustScale(0.30f)
        state.nudgeOffset(0.15f, -0.10f)

        state.focusForEdit(302L)
        state.adjustScale(-0.20f)
        state.nudgeOffset(-0.20f, 0.25f)

        val t1 = state.transformFor(301L)
        val t2 = state.transformFor(302L)
        assertEquals(1.30f, t1.scaleFactor, 1e-4f)
        assertEquals(0.15f, t1.offsetX, 1e-4f)
        assertEquals(-0.10f, t1.offsetY, 1e-4f)

        assertEquals(0.80f, t2.scaleFactor, 1e-4f)
        assertEquals(-0.20f, t2.offsetX, 1e-4f)
        assertEquals(0.25f, t2.offsetY, 1e-4f)

        // Resetting active (302) leaves 301 untouched.
        state.resetActiveLayout()
        assertEquals(HudLayoutTransform(), state.transformFor(302L))
        assertEquals(1.30f, state.transformFor(301L).scaleFactor, 1e-4f)
    }

    @Test
    fun showAllAndHideAllToggleVisibilityCleanly() {
        val state = MultiHudState()
        val worn = listOf(401L, 402L)
        state.reconcileWornHuds(worn)
        assertTrue(state.hideAll())
        assertTrue(state.visibleHudIds.isEmpty())
        assertNull(state.activeEditHudId)
        assertNull(state.displayedHudId)

        assertTrue(state.showAll(worn))
        assertEquals(listOf(401L, 402L), state.visibleHudIds)
        assertEquals(402L, state.activeEditHudId)
    }

    @Test
    fun restorePreservesMultiHudVisibilityAndTransformsAcrossEngineSwaps() {
        val from = MultiHudState()
        val worn = listOf(501L, 502L, 503L)
        from.reconcileWornHuds(worn)
        from.setVisible(502L, false)
        from.focusForEdit(503L)
        from.adjustScale(0.40f)
        from.nudgeOffset(0.12f, 0.08f)

        val to = MultiHudState()
        val active = from.activeTransform()
        to.restore(
            displayedHudId = from.displayedHudId,
            scaleFactor = active.scaleFactor,
            offsetX = active.offsetX,
            offsetY = active.offsetY,
            visibleIds = from.visibleHudIds,
            savedLayouts = from.layoutSnapshots(),
            knownWornIds = worn,
        )
        to.reconcileWornHuds(worn)

        assertEquals(listOf(501L, 503L), to.visibleHudIds)
        assertEquals(503L, to.activeEditHudId)
        assertEquals(1.40f, to.transformFor(503L).scaleFactor, 1e-4f)
        assertEquals(0.12f, to.transformFor(503L).offsetX, 1e-4f)
        assertEquals(0.08f, to.transformFor(503L).offsetY, 1e-4f)
    }

    @Test
    fun stateRevisionIncrementsMonotonicallyOnEveryVisibilityOrderingOrLayoutChange() {
        val state = MultiHudState()
        assertEquals(0L, state.stateRevision)

        // Newly worn HUDs auto-show -> increments revision.
        assertTrue(state.reconcileWornHuds(listOf(10L, 20L)))
        val rev1 = state.stateRevision
        assertTrue(rev1 > 0L)

        // Identical reconcile is a no-op -> revision unchanged.
        assertFalse(state.reconcileWornHuds(listOf(10L, 20L)))
        assertEquals(rev1, state.stateRevision)

        // Scale/offset mutations increment revision; clamped no-ops do not.
        state.adjustScale(0.25f)
        val rev2 = state.stateRevision
        assertTrue(rev2 > rev1)

        state.multiplyScale(1.1f)
        val rev3 = state.stateRevision
        assertTrue(rev3 > rev2)

        state.nudgeOffset(0.1f, -0.05f)
        val rev4 = state.stateRevision
        assertTrue(rev4 > rev3)

        state.nudgeOffset(0f, 0f)
        assertEquals(rev4, state.stateRevision)

        state.resetActiveLayout()
        val rev5 = state.stateRevision
        assertTrue(rev5 > rev4)

        // Resetting an already-default layout is a no-op.
        state.resetActiveLayout()
        assertEquals(rev5, state.stateRevision)

        // Visibility toggles and hideAll/showAll increment revision.
        assertTrue(state.setVisible(10L, false))
        val rev6 = state.stateRevision
        assertTrue(rev6 > rev5)

        assertFalse(state.setVisible(10L, false))
        assertEquals(rev6, state.stateRevision)

        assertTrue(state.hideAll())
        val rev7 = state.stateRevision
        assertTrue(rev7 > rev6)

        assertFalse(state.hideAll())
        assertEquals(rev7, state.stateRevision)

        assertTrue(state.showAll(listOf(10L, 20L)))
        val rev8 = state.stateRevision
        assertTrue(rev8 > rev7)

        // Reordering via hide + re-show changes visible order and increments revision.
        state.setVisible(10L, false)
        state.setVisible(10L, true)
        assertEquals(listOf(20L, 10L), state.visibleHudIds)
        val rev9 = state.stateRevision
        assertTrue(rev9 > rev8)

        // Focusing the already-active HUD is a no-op; focusing a different HUD increments revision.
        state.focusForEdit(20L)
        assertEquals(rev9, state.stateRevision)
        state.focusForEdit(10L)
        val rev10 = state.stateRevision
        assertTrue(rev10 > rev9)

        state.selectHud(null)
        val rev11 = state.stateRevision
        assertTrue(rev11 > rev10)

        state.restore(
            displayedHudId = 10L,
            scaleFactor = 1.2f,
            offsetX = 0.05f,
            offsetY = 0f,
            visibleIds = listOf(10L),
            knownWornIds = listOf(10L),
        )
        assertTrue(state.stateRevision > rev11)
    }

    @Test
    fun worldScreenAndRenderersWireMultiHudControlsAndDragGrabLifecycle() {
        val projectRoot = File(".").canonicalFile
        val appRoot = if (projectRoot.name == "app") projectRoot else File(projectRoot, "app")
        val worldScreen = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val worldRenderer = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt").readText()
        val glesRenderer = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt").readText()
        val sharedControls = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/shared/SharedHudControlCoordinator.kt").readText()

        assertTrue(worldScreen.contains("visibleHudIds = previous.visibleHudIds"))
        assertTrue(worldScreen.contains("layouts = previous.hudLayoutSnapshots()"))
        assertTrue(worldScreen.contains("world_hud_show_all"))
        assertTrue(worldScreen.contains("world_hud_hide_all"))
        assertTrue(worldScreen.contains("renderer.showAllHuds()"))
        assertTrue(worldScreen.contains("renderer.hideAllHuds()"))
        assertTrue(worldScreen.contains("renderer.toggleHudVisibility(option.localId)"))
        assertTrue(worldScreen.contains("renderer.startEditingHud(option.localId)"))
        assertTrue(worldScreen.contains("host.session.detachWornObjectResult("))

        assertTrue(sharedControls.contains("session.beginTouchObject("))
        assertTrue(sharedControls.contains("session.updateTouchObject("))
        assertTrue(sharedControls.contains("session.endTouchObject("))
        assertTrue(sharedControls.contains("cancelActiveHudGrab()"))

        for (source in listOf(worldRenderer, glesRenderer)) {
            assertTrue(source.contains("SharedHudControlCoordinator("))
            assertTrue(source.contains("onHudGrabDown = hudControls::onHudGrabDown"))
            assertTrue(source.contains("onHudGrabMove = hudControls::onHudGrabMove"))
            assertTrue(source.contains("onHudGrabUp = hudControls::onHudGrabUp"))
            assertTrue(source.contains("onHudGrabCancel = hudControls::onHudGrabCancel"))
        }
        assertTrue(worldRenderer.contains("const val HUD_SCALE_MAX = MultiHudState.DEFAULT_HUD_SCALE_MAX"))
    }
}
