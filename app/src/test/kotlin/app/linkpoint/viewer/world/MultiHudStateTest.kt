package app.linkpoint.viewer.world

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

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
    fun repeatedRestoreCyclesWithGlobalScaleDoNotSquareScaleForDefaultOrCustomHuds() {
        val worn = listOf(601L, 602L)
        for (globalScale in listOf(1.5f, 0.6f)) {
            var current = MultiHudState()
            assertTrue(current.setGlobalLayout(globalScale, 0.05f, 0.10f, 0.08f))
            assertTrue(current.reconcileWornHuds(worn))
            // Customize 601L, leave 602L at default raw transform (1f, 0f, 0f) and active.
            current.focusForEdit(601L)
            assertNotNull(current.adjustScale(0.20f))
            current.nudgeOffset(0.10f, -0.05f)
            current.focusForEdit(602L)

            val expected601 = (1.20f * globalScale).coerceIn(
                MultiHudState.DEFAULT_HUD_SCALE_MIN,
                MultiHudState.DEFAULT_HUD_SCALE_MAX,
            )
            val expected602 = (1.00f * globalScale).coerceIn(
                MultiHudState.DEFAULT_HUD_SCALE_MIN,
                MultiHudState.DEFAULT_HUD_SCALE_MAX,
            )
            assertEquals(expected601, current.transformFor(601L).scaleFactor, 1e-4f)
            assertEquals(expected602, current.transformFor(602L).scaleFactor, 1e-4f)

            // Simulate 3 consecutive backend swaps using raw snapshots, mirroring WorldScreen.
            repeat(3) {
                val next = MultiHudState()
                assertTrue(next.setGlobalLayout(globalScale, 0.05f, 0.10f, 0.08f))
                val snapshots = current.layoutSnapshots()
                val rawActive = current.displayedHudId?.let(snapshots::get) ?: HudLayoutTransform()
                next.restore(
                    displayedHudId = current.displayedHudId,
                    scaleFactor = rawActive.scaleFactor,
                    offsetX = rawActive.offsetX,
                    offsetY = rawActive.offsetY,
                    visibleIds = current.visibleHudIds,
                    savedLayouts = snapshots,
                    knownWornIds = worn,
                )
                assertFalse(next.reconcileWornHuds(worn))
                assertEquals(expected601, next.transformFor(601L).scaleFactor, 1e-4f)
                assertEquals(expected602, next.transformFor(602L).scaleFactor, 1e-4f)
                assertFalse("Default displayed HUD must not be written into layouts", 602L in next.layoutSnapshots())
                current = next
            }
        }
    }

    @Test
    fun clearWornTrackingClearsActiveVisibilityAndPreservesManualHidesAcrossAvatarAbsence() {
        val state = MultiHudState()
        val worn = listOf(701L, 702L, 703L)
        assertTrue(state.reconcileWornHuds(worn))
        assertTrue(state.setVisible(702L, false))
        assertEquals(listOf(701L, 703L), state.visibleHudIds)

        val revBeforeClear = state.stateRevision
        assertTrue(state.clearWornTracking())
        assertTrue(state.visibleHudIds.isEmpty())
        assertNull(state.activeEditHudId)
        assertNull(state.displayedHudId)
        assertTrue(state.stateRevision > revBeforeClear)

        // Second clear while already empty is a no-op and does not bump stateRevision.
        val revAfterClear = state.stateRevision
        assertFalse(state.clearWornTracking())
        assertEquals(revAfterClear, state.stateRevision)

        // When avatar returns with the same worn HUDs, previously visible HUDs return and 702L stays hidden.
        assertTrue(state.reconcileWornHuds(worn))
        assertEquals(listOf(701L, 703L), state.visibleHudIds)
        assertFalse(702L in state.visibleHudIds)

        // Detaching a manually hidden HUD clears its manual-hide memory so re-wearing it later auto-shows.
        assertFalse(state.reconcileWornHuds(listOf(701L, 703L)))
        assertTrue(state.reconcileWornHuds(listOf(701L, 702L, 703L)))
        assertTrue(702L in state.visibleHudIds)
    }

    @Test
    fun regionTransitionWithReassignedLocalIdsEarlyEmptyFrameAndStaggeredArrivalPreservesPreferences() {
        val state = MultiHudState()
        val hudAAttach = UUID.randomUUID()
        val hudBAttach = UUID.randomUUID()
        val hudCFullId = UUID.randomUUID()

        val sourceRegionHuds = listOf(
            WornHudIdentity(localId = 101L, attachItemId = hudAAttach, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 102L, attachItemId = hudBAttach, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 103L, attachItemId = null, fullId = hudCFullId),
        )
        assertTrue(state.reconcileWornHuds(sourceRegionHuds))
        assertEquals(listOf(101L, 102L, 103L), state.visibleHudIds)

        // Customize HUD A layout, manually hide HUD B, customize HUD C layout (fullId fallback).
        state.focusForEdit(101L)
        assertNotNull(state.adjustScale(0.35f))
        state.nudgeOffset(0.12f, -0.08f)
        assertTrue(state.setVisible(102L, false))
        state.focusForEdit(103L)
        assertNotNull(state.adjustScale(-0.20f))
        state.nudgeOffset(-0.05f, 0.10f)

        // Region clear when avatar leaves source region.
        assertTrue(state.clearWornTracking())
        assertTrue(state.visibleHudIds.isEmpty())

        // Early empty frame in destination region before HUD ObjectUpdates arrive must NOT wipe preferences.
        assertFalse(state.reconcileWornHuds(emptyList<WornHudIdentity>()))

        // Staggered arrival: HUD A arrives first with a fresh simulator localId.
        val destHudA = WornHudIdentity(localId = 501L, attachItemId = hudAAttach, fullId = UUID.randomUUID())
        assertTrue(state.reconcileWornHuds(listOf(destHudA)))
        assertEquals(listOf(501L), state.visibleHudIds)
        assertEquals(1.35f, state.transformFor(501L).scaleFactor, 1e-4f)
        assertEquals(0.12f, state.transformFor(501L).offsetX, 1e-4f)
        assertEquals(-0.08f, state.transformFor(501L).offsetY, 1e-4f)

        // HUD B (manually hidden) and HUD C (fullId fallback) arrive in a subsequent frame with new localIds.
        val destHudB = WornHudIdentity(localId = 502L, attachItemId = hudBAttach, fullId = UUID.randomUUID())
        val destHudC = WornHudIdentity(localId = 503L, attachItemId = null, fullId = hudCFullId)
        assertTrue(state.reconcileWornHuds(listOf(destHudA, destHudB, destHudC)))
        assertEquals(listOf(501L, 503L), state.visibleHudIds)
        assertFalse("Manually hidden HUD B must stay hidden across teleport", 502L in state.visibleHudIds)
        assertEquals(0.80f, state.transformFor(503L).scaleFactor, 1e-4f)
        assertEquals(-0.05f, state.transformFor(503L).offsetX, 1e-4f)
        assertEquals(0.10f, state.transformFor(503L).offsetY, 1e-4f)

        // Temporary detach of HUD A and HUD B during an outfit swap removes them from active
        // visibility while retaining their durable AttachItem overrides for when they are re-worn.
        assertTrue(state.reconcileWornHuds(listOf(destHudC)))
        assertEquals(listOf(503L), state.visibleHudIds)
        assertFalse(501L in state.layoutSnapshots())

        // Re-wearing HUD A and HUD B restores HUD A's saved layout and keeps HUD B manually hidden.
        val rewornA = WornHudIdentity(localId = 601L, attachItemId = hudAAttach, fullId = UUID.randomUUID())
        val rewornB = WornHudIdentity(localId = 602L, attachItemId = hudBAttach, fullId = UUID.randomUUID())
        assertTrue(state.reconcileWornHuds(listOf(destHudC, rewornA, rewornB)))
        assertEquals(listOf(503L, 601L), state.visibleHudIds)
        assertFalse("Manually hidden durable HUD B must remain hidden on re-wear", 602L in state.visibleHudIds)
        assertEquals(1.35f, state.transformFor(601L).scaleFactor, 1e-4f)
        assertEquals(0.12f, state.transformFor(601L).offsetX, 1e-4f)
        assertEquals(-0.08f, state.transformFor(601L).offsetY, 1e-4f)
    }

    @Test
    fun keyUpgradeFromObjectUuidOrLocalToAttachItemMigratesLayoutAndManualHide() {
        val state = MultiHudState()
        val objUuidA = UUID.randomUUID()
        val attachUuidA = UUID.randomUUID()
        val objUuidB = UUID.randomUUID()
        val attachUuidB = UUID.randomUUID()

        // HUD A starts with only fullId (ObjectUuid); HUD B starts with only localId (Local).
        assertTrue(
            state.reconcileWornHuds(
                listOf(
                    WornHudIdentity(localId = 201L, attachItemId = null, fullId = objUuidA),
                    WornHudIdentity(localId = 202L, attachItemId = null, fullId = null),
                ),
            ),
        )
        state.focusForEdit(201L)
        assertNotNull(state.adjustScale(0.25f))
        state.nudgeOffset(0.10f, 0.05f)
        assertTrue(state.setVisible(202L, false))

        // Late AttachItemID arrives on both active localIds -> migrate layouts, hides, and worn tracking.
        assertFalse(
            state.reconcileWornHuds(
                listOf(
                    WornHudIdentity(localId = 201L, attachItemId = attachUuidA, fullId = objUuidA),
                    WornHudIdentity(localId = 202L, attachItemId = attachUuidB, fullId = objUuidB),
                ),
            ),
        )
        assertEquals(listOf(201L), state.visibleHudIds)
        assertEquals(1.25f, state.transformFor(201L).scaleFactor, 1e-4f)
        assertEquals(0.10f, state.transformFor(201L).offsetX, 1e-4f)

        // Teleport to a new region with new localIds and new fullIds: upgraded AttachItem keys survive!
        assertTrue(state.clearWornTracking())
        assertTrue(
            state.reconcileWornHuds(
                listOf(
                    WornHudIdentity(localId = 901L, attachItemId = attachUuidA, fullId = UUID.randomUUID()),
                    WornHudIdentity(localId = 902L, attachItemId = attachUuidB, fullId = UUID.randomUUID()),
                ),
            ),
        )
        assertEquals(listOf(901L), state.visibleHudIds)
        assertFalse(902L in state.visibleHudIds)
        assertEquals(1.25f, state.transformFor(901L).scaleFactor, 1e-4f)
        assertEquals(0.10f, state.transformFor(901L).offsetX, 1e-4f)
        assertEquals(0.05f, state.transformFor(901L).offsetY, 1e-4f)
    }

    @Test
    fun lateAttachItemArrivalAfterTeleportRestoresPreExistingManualHide() {
        val state = MultiHudState()
        val attachUuid = UUID.randomUUID()

        assertTrue(
            state.reconcileWornHuds(
                listOf(WornHudIdentity(localId = 301L, attachItemId = attachUuid, fullId = UUID.randomUUID())),
            ),
        )
        assertTrue(state.setVisible(301L, false))
        assertTrue(state.visibleHudIds.isEmpty())

        // Teleport: destination packet first arrives without AttachItemID (only fullId), then AttachItemID arrives.
        assertFalse(state.clearWornTracking())
        val destFullId = UUID.randomUUID()
        assertTrue(
            state.reconcileWornHuds(
                listOf(WornHudIdentity(localId = 801L, attachItemId = null, fullId = destFullId)),
            ),
        )
        assertEquals(listOf(801L), state.visibleHudIds)

        // Once AttachItemID arrives on 801L, the saved manual hide for attachUuid takes effect.
        assertTrue(
            state.reconcileWornHuds(
                listOf(WornHudIdentity(localId = 801L, attachItemId = attachUuid, fullId = destFullId)),
            ),
        )
        assertTrue(state.visibleHudIds.isEmpty())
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
    fun temporarySuppressionHidesAllVisibleHudsAndRestoresExactOrderAndActiveWithoutMutatingManualHides() {
        val state = MultiHudState()
        val worn = listOf(901L, 902L, 903L, 904L)
        assertTrue(state.reconcileWornHuds(worn))
        // Manually hide 902L and focus 901L (leaving [901, 903, 904] visible, active = 901).
        assertTrue(state.setVisible(902L, false))
        state.focusForEdit(901L)
        assertEquals(listOf(901L, 903L, 904L), state.visibleHudIds)
        assertEquals(901L, state.activeEditHudId)

        val revBeforeSuppress = state.stateRevision
        val snapshot = state.suppressAllTemporarily()
        assertEquals(listOf(901L, 903L, 904L), snapshot.visibleIds)
        assertEquals(901L, snapshot.activeEditHudId)
        assertTrue(state.visibleHudIds.isEmpty())
        assertNull(state.activeEditHudId)
        assertNull(state.displayedHudId)
        assertTrue(state.stateRevision > revBeforeSuppress)

        // A reconcile during suppression must not re-show any HUD or lose manual-hide state.
        assertFalse(state.reconcileWornHuds(worn))
        assertTrue(state.visibleHudIds.isEmpty())

        // Restoring brings back exact visibility order and active HUD while keeping 902L manually hidden.
        val revBeforeRestore = state.stateRevision
        assertTrue(state.restoreTemporarySuppression(snapshot))
        assertEquals(listOf(901L, 903L, 904L), state.visibleHudIds)
        assertEquals(901L, state.activeEditHudId)
        assertEquals(901L, state.displayedHudId)
        assertTrue(state.stateRevision > revBeforeRestore)

        // Subsequent reconcile confirms 902L is still manually hidden and 901/903/904 were NOT added to manuallyHiddenIds.
        assertFalse(state.reconcileWornHuds(worn))
        assertEquals(listOf(901L, 903L, 904L), state.visibleHudIds)
        assertTrue(state.clearWornTracking())
        assertTrue(state.reconcileWornHuds(worn))
        assertEquals(listOf(901L, 903L, 904L), state.visibleHudIds)
        assertFalse("Manually hidden HUD 902L must remain hidden", 902L in state.visibleHudIds)
    }

    @Test
    fun bringToFrontPromotesVisibleBackgroundHudWithoutMutatingDurableStateOrManualHides() {
        val state = MultiHudState()
        val attachA = UUID.randomUUID()
        val attachB = UUID.randomUUID()
        val attachC = UUID.randomUUID()
        val attachHidden = UUID.randomUUID()
        val worn = listOf(
            WornHudIdentity(localId = 101L, attachItemId = attachA, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 102L, attachItemId = attachB, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 103L, attachItemId = attachC, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 104L, attachItemId = attachHidden, fullId = UUID.randomUUID()),
        )
        assertTrue(state.reconcileWornHuds(worn))
        assertTrue(state.setVisible(104L, false))
        assertEquals(listOf(101L, 102L, 103L), state.visibleHudIds)

        val revBefore = state.stateRevision
        val durableRevBefore = state.durableStateRevision

        // Promoting a background visible HUD moves it to the tail and increments stateRevision only.
        assertTrue(state.bringToFront(101L))
        assertEquals(listOf(102L, 103L, 101L), state.visibleHudIds)
        assertEquals(revBefore + 1L, state.stateRevision)
        assertEquals(durableRevBefore, state.durableStateRevision)

        // Boundary no-ops: already front-most, hidden, and unknown IDs return false without bumping stateRevision.
        val revAfterPromote = state.stateRevision
        assertFalse(state.bringToFront(101L))
        assertFalse(state.bringToFront(104L))
        assertFalse(state.bringToFront(999L))
        assertEquals(listOf(102L, 103L, 101L), state.visibleHudIds)
        assertEquals(revAfterPromote, state.stateRevision)
        assertEquals(durableRevBefore, state.durableStateRevision)

        // Promoted order survives reconcileWornHuds with remapped localIds (region crossing) while keeping 104L hidden.
        val remappedWorn = listOf(
            WornHudIdentity(localId = 201L, attachItemId = attachA, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 202L, attachItemId = attachB, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 203L, attachItemId = attachC, fullId = UUID.randomUUID()),
            WornHudIdentity(localId = 204L, attachItemId = attachHidden, fullId = UUID.randomUUID()),
        )
        assertTrue(state.reconcileWornHuds(remappedWorn))
        assertEquals(listOf(202L, 203L, 201L), state.visibleHudIds)
        assertFalse(204L in state.visibleHudIds)

        // Promoted order survives temporary suppression and restore.
        val snapshot = state.suppressAllTemporarily()
        assertTrue(state.visibleHudIds.isEmpty())
        assertTrue(state.restoreTemporarySuppression(snapshot))
        assertEquals(listOf(202L, 203L, 201L), state.visibleHudIds)

        // Promoted order survives engine-swap restore().
        val swapped = MultiHudState()
        swapped.restore(
            displayedHudId = state.displayedHudId,
            scaleFactor = 1f,
            offsetX = 0f,
            offsetY = 0f,
            visibleIds = state.visibleHudIds,
            savedLayouts = state.layoutSnapshots(),
            knownWornIds = listOf(201L, 202L, 203L, 204L),
        )
        assertEquals(listOf(202L, 203L, 201L), swapped.visibleHudIds)
    }

    @Test
    fun focusForEditWithPromoteToFrontRaisesBackgroundHudToTail() {
        val state = MultiHudState()
        assertTrue(state.reconcileWornHuds(listOf(11L, 22L, 33L)))
        assertEquals(listOf(11L, 22L, 33L), state.visibleHudIds)

        val revBefore = state.stateRevision
        state.focusForEdit(11L, promoteToFront = true)
        assertEquals(listOf(22L, 33L, 11L), state.visibleHudIds)
        assertEquals(11L, state.activeEditHudId)
        assertEquals(revBefore + 1L, state.stateRevision)

        // Calling again when already active and front-most is a no-op.
        val revAfter = state.stateRevision
        state.focusForEdit(11L, promoteToFront = true)
        assertEquals(revAfter, state.stateRevision)
    }

    @Test
    fun worldScreenAndRenderersWireMultiHudControlsAndDragGrabLifecycle() {
        val projectRoot = File(".").canonicalFile
        val appRoot = if (projectRoot.name == "app") projectRoot else File(projectRoot, "app")
        val worldScreen = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt").readText()
        val worldRenderer = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt").readText()
        val glesRenderer = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt").readText()
        val sharedControls = File(appRoot, "src/main/kotlin/app/linkpoint/viewer/world/shared/SharedHudControlCoordinator.kt").readText()

        assertTrue(worldScreen.contains("multiHudState = host.multiHudState"))
        assertTrue(worldScreen.contains("onHudStateMutated = host::onMultiHudStateMutated"))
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
