package app.linkpoint.core

import app.linkpoint.core.env.CloudBind
import app.linkpoint.core.env.resolveCloudBind
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Cloud noise-texture fetch + bind (design §6, clouds; session 207). Pins the
 * pure bind decision the renderer applies from `GpuTextures` results: the
 * viewer binds both noise textures with the blend unchanged and forces blend
 * 0 when the scroll rate is exactly zero (`lldrawpoolwlsky.cpp:290-342`,
 * cf58687) — and draws nothing at all with a null noise texture, no
 * placeholder. Linkpoint translates that into readiness-gated binds because
 * `GpuTextures` has no bindable object until the upload lands.
 */
class CloudBindTest {

    private val cur = UUID.fromString("1dc1368f-e8fe-f02d-a08d-9d9f11c1af6b")
    private val nxt = UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666")
    private val rate = doubleArrayOf(0.2, 0.01)
    private val zeroRate = doubleArrayOf(0.0, 0.0)

    @Test fun currentNotReadyBindsNothing() {
        assertEquals(CloudBind(false, null, null, 0.0), resolveCloudBind(cur, nxt, false, false, rate, 0.5))
        // The next map alone never enables the layer.
        assertEquals(CloudBind(false, null, null, 0.0), resolveCloudBind(cur, nxt, false, true, rate, 0.5))
    }

    @Test fun bothReadyBindBothWithBracketBlend() {
        assertEquals(CloudBind(true, cur, nxt, 0.5), resolveCloudBind(cur, nxt, true, true, rate, 0.5))
    }

    @Test fun nextPendingBindsCurrentToBothSlots() {
        // mix(current, current, blend) is the current map — pixel-identical to
        // the viewer's equal-ids branch.
        assertEquals(CloudBind(true, cur, cur, 0.5), resolveCloudBind(cur, nxt, true, false, rate, 0.5))
    }

    @Test fun sameIdForBothBindsItToBothSlots() {
        assertEquals(CloudBind(true, cur, cur, 0.5), resolveCloudBind(cur, cur, true, true, rate, 0.5))
        assertEquals(CloudBind(true, cur, cur, 0.5), resolveCloudBind(cur, cur, true, false, rate, 0.5))
    }

    @Test fun exactlyZeroScrollRateForcesBlendZero() {
        // The viewer's crossfade suppression (lldrawpoolwlsky.cpp:314-317).
        assertEquals(CloudBind(true, cur, nxt, 0.0), resolveCloudBind(cur, nxt, true, true, zeroRate, 0.5))
        assertEquals(CloudBind(true, cur, cur, 0.0), resolveCloudBind(cur, nxt, true, false, zeroRate, 0.5))
        // A rate that is merely small is not zero: the bracket blend stands.
        assertEquals(CloudBind(true, cur, nxt, 0.5), resolveCloudBind(cur, nxt, true, true, doubleArrayOf(0.0, 0.01), 0.5))
    }
}
