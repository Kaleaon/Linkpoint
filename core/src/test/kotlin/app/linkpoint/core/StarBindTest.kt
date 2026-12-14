package app.linkpoint.core

import app.linkpoint.core.env.STAR_ALPHA_MIN
import app.linkpoint.core.env.StarBind
import app.linkpoint.core.env.resolveStarBind
import app.linkpoint.core.env.starAlpha
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Bloom-texture fetch + bind for the star field (design §6, stars — W-1,
 * session 211). Pins the pure bind decision the renderer applies from
 * `GpuTextures` results: the viewer binds the current bloom texture and the
 * next one with `blend_factor` left at 0.0 and returns early when
 * `star_alpha < 0.001` (`lldrawpoolwlsky.cpp:219-282`, cf58687) — and draws
 * nothing at all with a null texture, no placeholder. Linkpoint translates
 * that into readiness-gated binds because `GpuTextures` has no bindable
 * object until the upload lands.
 */
class StarBindTest {

    private val cur = UUID.fromString("3c59f7fe-9dc8-47f9-8aaf-a9dd1fbc3bef")
    private val nxt = UUID.fromString("9b8c7d6e-1111-2222-3333-444455556666")

    @Test fun starAlphaIsBrightnessOverFiveHundred() {
        // The viewer default 250.0 gives 0.5; 500.0 is the validation ceiling.
        assertEquals(0.5, starAlpha(250.0), 1e-12)
        assertEquals(1.0, starAlpha(500.0), 1e-12)
        assertEquals(0.0, starAlpha(0.0), 1e-12)
    }

    @Test fun belowThresholdBindsNothing() {
        // renderStarsDeferred returns when star_alpha < 0.001 — a day sky
        // (star_brightness near 0) draws no stars at all.
        assertEquals(StarBind(false, null, null, 0.0), resolveStarBind(cur, nxt, true, true, 0.0))
        assertEquals(StarBind(false, null, null, 0.0), resolveStarBind(cur, nxt, true, true, STAR_ALPHA_MIN - 1e-9))
        // Exactly at the threshold draws.
        assertEquals(StarBind(true, cur, nxt, 0.0), resolveStarBind(cur, nxt, true, true, STAR_ALPHA_MIN))
    }

    @Test fun currentNotReadyBindsNothing() {
        assertEquals(StarBind(false, null, null, 0.0), resolveStarBind(cur, nxt, false, false, 0.5))
        // The next map alone never enables the layer.
        assertEquals(StarBind(false, null, null, 0.0), resolveStarBind(cur, nxt, false, true, 0.5))
    }

    @Test fun bothReadyBindBothWithBlendZero() {
        // The viewer's blend_factor is only ever 0.0 in renderStarsDeferred —
        // the shader's mix always yields the current texture.
        assertEquals(StarBind(true, cur, nxt, 0.0), resolveStarBind(cur, nxt, true, true, 0.5))
    }

    @Test fun nextPendingBindsCurrentToBothSlots() {
        // mix(current, current, 0) is the current map — pixel-identical to
        // the viewer's equal-ids branch.
        assertEquals(StarBind(true, cur, cur, 0.0), resolveStarBind(cur, nxt, true, false, 0.5))
    }

    @Test fun sameIdForBothBindsItToBothSlots() {
        assertEquals(StarBind(true, cur, cur, 0.0), resolveStarBind(cur, cur, true, true, 0.5))
        assertEquals(StarBind(true, cur, cur, 0.0), resolveStarBind(cur, cur, true, false, 0.5))
    }
}
