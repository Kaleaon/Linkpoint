package app.linkpoint.viewer.world

import app.linkpoint.core.env.AvatarLoadingSilhouetteMode
import app.linkpoint.viewer.world.gles.glesDrawCacheHasPendingWork
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import app.linkpoint.viewer.world.shared.AvatarLoadPhase
import app.linkpoint.viewer.world.shared.SharedAvatarRevealCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-JVM behavioral tests for [SharedAvatarRevealCoordinator] covering:
 * - LOADING -> REVEALING -> READY state progression and feet-to-head world Z sweep
 * - Rigged attachment display gating during LOADING and release on REVEALING/READY
 * - Bounded reveal sweep duration (500-700 ms default 600 ms)
 * - Bounded load timeout so stalled/missing assets still reveal into READY
 * - ARC JellyDoll precedence and explicit OFF mode bypass
 * - Automatic lightweight fallback under Battery Saver, CONSERVE tier, and SIMPLE_SILHOUETTE mode
 */
class AvatarRevealCoordinatorTest {

    @Test
    fun `already cached avatar starts directly in READY without flashing silhouette`() {
        val coord = SharedAvatarRevealCoordinator()
        val snap = coord.updateAvatar(
            avatarLocalId = 101L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )

        assertEquals(AvatarLoadPhase.READY, snap.phase)
        assertEquals(1.0f, snap.revealProgress, 1e-4f)
        assertFalse(snap.showSilhouette)
        assertFalse(snap.gateAttachments)
        assertFalse(coord.isAttachmentDisplayGated(101L))
        assertFalse(coord.hasActiveRevealAnimation())
    }

    @Test
    fun `streaming avatar transitions LOADING to REVEALING feet-up sweep to READY within bounded duration`() {
        val coord = SharedAvatarRevealCoordinator(
            revealDurationMs = 600L,
            loadTimeoutMs = 10_000L,
        )

        // Frame 0: body textures or rigged attachments still streaming -> LOADING.
        val loading = coord.updateAvatar(
            avatarLocalId = 202L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.LOADING, loading.phase)
        assertEquals(0.0f, loading.revealProgress, 1e-4f)
        assertEquals(SharedAvatarRevealCoordinator.NO_CLIP_REVEAL_Z, loading.revealWorldZ, 1e-2f)
        assertTrue(loading.showSilhouette)
        assertTrue(loading.gateAttachments)
        assertTrue(coord.isAttachmentDisplayGated(202L))
        assertFalse(loading.useLightweightFallback)
        assertFalse(coord.hasActiveRevealAnimation())

        // Still pending rigged attachments even after body textures finish -> stays LOADING.
        val stillLoading = coord.updateAvatar(
            avatarLocalId = 202L,
            nowMs = 1_500L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.LOADING, stillLoading.phase)
        assertTrue(coord.isAttachmentDisplayGated(202L))

        // Assets ready at t=2000ms -> enters REVEALING at feetZ and ungates attachments.
        val revealStart = coord.updateAvatar(
            avatarLocalId = 202L,
            nowMs = 2_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.REVEALING, revealStart.phase)
        assertEquals(0.0f, revealStart.revealProgress, 1e-4f)
        assertEquals(revealStart.feetWorldZ, revealStart.revealWorldZ, 1e-4f)
        assertTrue(revealStart.showSilhouette)
        assertFalse(revealStart.gateAttachments)
        assertFalse(coord.isAttachmentDisplayGated(202L))
        assertTrue(coord.hasActiveRevealAnimation())

        // Midpoint at t=2300ms (300/600 = 0.5) -> halfway between feet and head.
        val revealMid = coord.updateAvatar(
            avatarLocalId = 202L,
            nowMs = 2_300L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.REVEALING, revealMid.phase)
        assertEquals(0.5f, revealMid.revealProgress, 1e-4f)
        assertEquals(25.0f, revealMid.revealWorldZ, 1e-3f)
        assertTrue(revealMid.revealWorldZ > revealStart.feetWorldZ)
        assertTrue(revealMid.revealWorldZ < revealStart.headWorldZ)

        // Completion at t=2600ms (600/600 = 1.0) -> READY with no silhouette overdraw.
        val ready = coord.updateAvatar(
            avatarLocalId = 202L,
            nowMs = 2_600L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, ready.phase)
        assertEquals(1.0f, ready.revealProgress, 1e-4f)
        assertFalse(ready.showSilhouette)
        assertFalse(ready.gateAttachments)
        assertFalse(coord.hasActiveRevealAnimation())
    }

    @Test
    fun `bounded load timeout forces stalled avatar through reveal sweep into READY`() {
        val coord = SharedAvatarRevealCoordinator(
            revealDurationMs = 600L,
            loadTimeoutMs = 5_000L,
        )

        val initial = coord.updateAvatar(
            avatarLocalId = 303L,
            nowMs = 10_000L,
            worldPosZ = 30.0f,
            avatarScaleZ = 2.0f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.LOADING, initial.phase)

        // Still missing assets after timeout -> transitions into REVEALING rather than hanging forever.
        val timedOut = coord.updateAvatar(
            avatarLocalId = 303L,
            nowMs = 15_000L,
            worldPosZ = 30.0f,
            avatarScaleZ = 2.0f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.REVEALING, timedOut.phase)
        assertFalse(coord.isAttachmentDisplayGated(303L))

        val finished = coord.updateAvatar(
            avatarLocalId = 303L,
            nowMs = 15_600L,
            worldPosZ = 30.0f,
            avatarScaleZ = 2.0f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, finished.phase)
    }

    @Test
    fun `jellyDoll and OFF mode take precedence over silhouette masking`() {
        val coord = SharedAvatarRevealCoordinator()

        val jellySnap = coord.updateAvatar(
            avatarLocalId = 404L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = true,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, jellySnap.phase)
        assertFalse(jellySnap.showSilhouette)
        assertFalse(coord.isAttachmentDisplayGated(404L))

        val offSnap = coord.updateAvatar(
            avatarLocalId = 405L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = true,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.OFF,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, offSnap.phase)
        assertFalse(offSnap.showSilhouette)
        assertFalse(coord.isAttachmentDisplayGated(405L))
    }

    @Test
    fun `battery saver, CONSERVE tier, and SIMPLE_SILHOUETTE downgrade to lightweight fallback and skip dual-pass sweep`() {
        val coord = SharedAvatarRevealCoordinator()

        // Battery saver active during LOADING -> lightweight fallback enabled.
        val batteryLoading = coord.updateAvatar(
            avatarLocalId = 505L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = true,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.LOADING, batteryLoading.phase)
        assertTrue(batteryLoading.useLightweightFallback)

        // When assets complete under Battery Saver -> directly READY (no dual-pass sweep overdraw).
        val batteryDone = coord.updateAvatar(
            avatarLocalId = 505L,
            nowMs = 1_500L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = true,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, batteryDone.phase)

        // CONSERVE budget tier also triggers lightweight fallback.
        val conserveLoading = coord.updateAvatar(
            avatarLocalId = 506L,
            nowMs = 2_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.CONSERVE,
        )
        assertTrue(conserveLoading.useLightweightFallback)

        // SIMPLE_SILHOUETTE mode triggers lightweight fallback even on FULL tier without Battery Saver.
        val simpleLoading = coord.updateAvatar(
            avatarLocalId = 507L,
            nowMs = 2_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.SIMPLE_SILHOUETTE,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue(simpleLoading.useLightweightFallback)
    }

    @Test
    fun `hasLoadingOrRevealingAvatars tracks LOADING and REVEALING until READY`() {
        val coord = SharedAvatarRevealCoordinator(revealDurationMs = 600L, loadTimeoutMs = 10_000L)
        assertFalse(coord.hasLoadingOrRevealingAvatars())

        fun update(nowMs: Long, pending: Boolean) = coord.updateAvatar(
            avatarLocalId = 801L,
            nowMs = nowMs,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = pending,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )

        assertEquals(AvatarLoadPhase.LOADING, update(1_000L, pending = true).phase)
        assertTrue(coord.hasLoadingOrRevealingAvatars())

        // Assets never arrive: the bounded load timeout must still advance the
        // avatar out of LOADING when updateAvatar keeps being re-evaluated.
        assertEquals(AvatarLoadPhase.REVEALING, update(11_000L, pending = true).phase)
        assertTrue(coord.hasLoadingOrRevealingAvatars())

        assertEquals(AvatarLoadPhase.READY, update(11_600L, pending = true).phase)
        assertFalse(coord.hasLoadingOrRevealingAvatars())
    }

    @Test
    fun `pruneAbsent removes departed avatars`() {
        val coord = SharedAvatarRevealCoordinator()
        val _ = coord.updateAvatar(
            avatarLocalId = 701L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue(coord.isAttachmentDisplayGated(701L))

        coord.pruneAbsent(emptySet())
        assertFalse(coord.isAttachmentDisplayGated(701L))
        assertEquals(AvatarLoadPhase.READY, coord.snapshotFor(701L).phase)
    }

    @Test
    fun `pruneAbsent clears hasLoadingOrRevealingAvatars and glesDrawCacheHasPendingWork when loading avatar departs`() {
        val coord = SharedAvatarRevealCoordinator()
        val _ = coord.updateAvatar(
            avatarLocalId = 710L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertTrue(coord.hasLoadingOrRevealingAvatars())
        assertTrue(
            glesDrawCacheHasPendingWork(
                hasPendingDrawTextures = false,
                hasLoadingOrRevealingAvatars = coord.hasLoadingOrRevealingAvatars(),
            ),
        )

        // Simulate scene sync where avatar 710 departed and only non-avatar prim IDs remain in drawn.keys.
        coord.pruneAbsent(setOf(10_001L, 10_002L))

        assertFalse(coord.hasLoadingOrRevealingAvatars())
        assertFalse(
            glesDrawCacheHasPendingWork(
                hasPendingDrawTextures = false,
                hasLoadingOrRevealingAvatars = coord.hasLoadingOrRevealingAvatars(),
            ),
        )
        assertFalse(coord.isAttachmentDisplayGated(710L))
    }

    @Test
    fun `pruneAbsent preserves other active loading avatars`() {
        val coord = SharedAvatarRevealCoordinator()
        for (avatarId in listOf(720L, 721L)) {
            val _ = coord.updateAvatar(
                avatarLocalId = avatarId,
                nowMs = 1_000L,
                worldPosZ = 25.0f,
                avatarScaleZ = 1.8f,
                hasPendingBodyTextures = true,
                hasPendingRiggedAttachments = true,
                isJellyDolled = false,
                mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
                batterySaverEnabled = false,
                governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
            )
        }
        assertTrue(coord.hasLoadingOrRevealingAvatars())
        assertTrue(coord.isAttachmentDisplayGated(720L))
        assertTrue(coord.isAttachmentDisplayGated(721L))

        // Avatar 720 departs while avatar 721 remains in drawn.keys.
        coord.pruneAbsent(setOf(721L, 20_001L))

        assertFalse(coord.isAttachmentDisplayGated(720L))
        assertTrue(coord.isAttachmentDisplayGated(721L))
        assertEquals(AvatarLoadPhase.LOADING, coord.snapshotFor(721L).phase)
        assertTrue(coord.hasLoadingOrRevealingAvatars())
        assertTrue(
            glesDrawCacheHasPendingWork(
                hasPendingDrawTextures = false,
                hasLoadingOrRevealingAvatars = coord.hasLoadingOrRevealingAvatars(),
            ),
        )
    }

    @Test
    fun `pruned avatar re-entering view with cached assets starts in READY without flashing silhouette`() {
        val coord = SharedAvatarRevealCoordinator()
        val loading = coord.updateAvatar(
            avatarLocalId = 730L,
            nowMs = 1_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = true,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.LOADING, loading.phase)
        assertTrue(coord.hasLoadingOrRevealingAvatars())

        // Avatar is culled from view.
        coord.pruneAbsent(emptySet())
        assertFalse(coord.hasLoadingOrRevealingAvatars())

        // Textures finished downloading while culled; avatar re-enters view fully cached.
        val reentered = coord.updateAvatar(
            avatarLocalId = 730L,
            nowMs = 2_000L,
            worldPosZ = 25.0f,
            avatarScaleZ = 1.8f,
            hasPendingBodyTextures = false,
            hasPendingRiggedAttachments = false,
            isJellyDolled = false,
            mode = AvatarLoadingSilhouetteMode.FRESNEL_REVEAL,
            batterySaverEnabled = false,
            governorTier = AdaptiveFrameGovernor.BudgetTier.FULL,
        )
        assertEquals(AvatarLoadPhase.READY, reentered.phase)
        assertFalse(reentered.showSilhouette)
        assertFalse(reentered.gateAttachments)
        assertFalse(coord.isAttachmentDisplayGated(730L))
        assertFalse(coord.hasLoadingOrRevealingAvatars())
    }
}
