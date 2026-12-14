package app.linkpoint.core

import app.linkpoint.core.env.EnvironmentMapBind
import app.linkpoint.core.env.resolveEnvironmentMapBind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reflections-cubemap bind decisions (design §6, W-3; Killer Frost
 * water prims, Phase 5 track, step (c)+(d)): the pure resolver behind
 * [app.linkpoint.viewer.world.WaterPrimRenderer.bindEnvironmentMap]
 * (and the same policy [app.linkpoint.viewer.world.EnvironmentRenderer]
 * applies inline to the region water). Textures are stand-in strings
 * here — the resolver is generic so :core stays Filament-free.
 */
class EnvironmentMapBindTest {

    @Test fun sameTextureIsNoChange() {
        val tex = "cubemap-A"
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind(tex, tex)
        assertFalse("same identity must not rebind", bind.changed)
    }

    @Test fun nullToNullIsNoChange() {
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind(null, null)
        assertFalse("null-to-null must not rebind", bind.changed)
    }

    @Test fun nullToTextureBindsAndEnables() {
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind("cubemap-A", null)
        assertTrue("first cubemap must bind", bind.changed)
        assertEquals("cubemap-A", bind.texture)
        assertTrue("flag must flip to 1", bind.useEnvironmentMap)
    }

    @Test fun textureToOtherTextureRebinds() {
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind("cubemap-B", "cubemap-A")
        assertTrue("rebuilt cubemap must rebind", bind.changed)
        assertEquals("cubemap-B", bind.texture)
        assertTrue(bind.useEnvironmentMap)
    }

    @Test fun textureToNullUnbindsToPlaceholder() {
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind(null, "cubemap-A")
        assertTrue("teardown must unbind", bind.changed)
        assertEquals("unbind binds no texture (white placeholder)", null, bind.texture)
        assertFalse("flag must flip back to 0", bind.useEnvironmentMap)
    }

    @Test fun freshInstanceTakesAlreadyBoundCubemap() {
        // A prim that appears after the cubemap landed resolves against
        // "nothing applied" and takes the cubemap at once — it must not
        // sit on the analytic path until a rebind that may never come.
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind("cubemap-A", null)
        assertTrue(bind.changed)
        assertEquals("cubemap-A", bind.texture)
        assertTrue(bind.useEnvironmentMap)
    }

    @Test fun freshInstanceWithNoCubemapStaysAnalytic() {
        val bind: EnvironmentMapBind<String> = resolveEnvironmentMapBind(null, null)
        assertFalse("no cubemap anywhere: nothing to write, white+0 defaults stand", bind.changed)
    }
}
