package app.linkpoint.core

import app.linkpoint.core.env.WaterNormalBind
import app.linkpoint.core.env.resolveWaterNormalBind
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Water normal-map fetch + bind (design §6, water normal maps; session 202).
 * Pins the pure bind decision the renderer applies from `GpuTextures` results:
 * the viewer binds both maps with the blend unchanged and forces blend 0 when
 * the two are the same object (`lldrawpoolwater.cpp:200-227`, cf58687), with no
 * load-state check — Linkpoint translates that into readiness-gated binds
 * because `GpuTextures` has no bindable object until the upload lands.
 */
class WaterNormalBindTest {

    private val cur = UUID.fromString("822ded49-9a6c-f61c-cb89-6df54f42cdf4")
    private val nxt = UUID.fromString("2bfd3884-7e27-69b9-ba3a-3e673f680004")

    @Test fun currentNotReadyKeepsTheAnalyticFallback() {
        assertEquals(WaterNormalBind(false, null, null), resolveWaterNormalBind(cur, nxt, false, false))
        // The next map alone never enables the map path.
        assertEquals(WaterNormalBind(false, null, null), resolveWaterNormalBind(cur, nxt, false, true))
    }

    @Test fun bothReadyBindBothWithBlendUnchanged() {
        assertEquals(WaterNormalBind(true, cur, nxt), resolveWaterNormalBind(cur, nxt, true, true))
    }

    @Test fun nextPendingBindsCurrentToBothSlots() {
        // mix(current, current, blend) is the current map — pixel-identical to
        // the viewer's equal-ids branch (bind one, blend 0).
        assertEquals(WaterNormalBind(true, cur, cur), resolveWaterNormalBind(cur, nxt, true, false))
    }

    @Test fun sameIdForBothBindsItToBothSlots() {
        assertEquals(WaterNormalBind(true, cur, cur), resolveWaterNormalBind(cur, cur, true, true))
        assertEquals(WaterNormalBind(true, cur, cur), resolveWaterNormalBind(cur, cur, true, false))
    }
}
