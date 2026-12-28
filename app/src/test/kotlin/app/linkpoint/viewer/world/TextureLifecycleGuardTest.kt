package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for Filament 1.81's strict texture-destruction precondition
 * (`Precondition in commit:232 — Invalid texture still bound to MaterialInstance`).
 *
 * Ensures every Filament `Texture` destroyed during runtime (preview-mip promotion,
 * media texture resize, media pruning, VRAM LRU eviction, IBL/reflection toggle,
 * terrain composition rebuild, and engine teardown) is rebound to a valid placeholder
 * or replacement across all live MaterialInstances BEFORE `engine.destroyTexture(...)`.
 */
class TextureLifecycleGuardTest {

    private fun worldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val f = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return f.readText()
    }

    @Test
    fun gpuTexturesNotifiesBeforeEveryRuntimeDestroy() {
        val src = worldFile("GpuTextures.kt")
        assertTrue("onBeforeDestroyTexture hook declared", src.contains("var onBeforeDestroyTexture:"))
        val hookMatches = Regex("""onBeforeDestroyTexture\?\.invoke\(""").findAll(src).map { it.range.first }.toList()
        val destroyMatches = Regex("""engine\.destroyTexture\(""").findAll(src).map { it.range.first }.toList()
        // GpuTextures has 4 runtime destroy sites (preview upgrade, media recreate, media prune, LRU evict)
        // plus teardown destroy() where all MaterialInstances are already destroyed.
        assertTrue("Expected at least 4 pre-destroy notifications, found ${hookMatches.size}", hookMatches.size >= 4)
        assertTrue("Expected at least 4 destroyTexture calls, found ${destroyMatches.size}", destroyMatches.size >= 4)
        for (i in 0 until 4) {
            assertTrue(
                "Pre-destroy notification #$i must precede engine.destroyTexture #$i",
                hookMatches[i] < destroyMatches[i],
            )
        }
    }

    @Test
    fun materialsTracksBindingsAndRebindsOnDestroyAndProjectorUnbind() {
        val src = worldFile("Materials.kt")
        assertTrue("Materials tracks textureBindings map", src.contains("IdentityHashMap<Texture, ArrayList<BoundTextureSlot>>"))
        assertTrue("Materials exposes onBeforeDestroyTexture", src.contains("fun onBeforeDestroyTexture(oldTexture: Texture, replacement: Texture?)"))
        assertTrue("Materials initializes uProjMap to white", src.contains("mi.setParameter(\"uProjMap\", white, sampler)"))
        val reprojectStart = src.indexOf("fun reproject(")
        val reprojectEnd = src.indexOf("fun reamblit(")
        assertTrue("reproject located before reamblit", reprojectStart in 0 until reprojectEnd)
        val reprojectBody = src.substring(reprojectStart, reprojectEnd)
        assertTrue(
            "reproject always binds uProjMap to white when projector is cleared",
            reprojectBody.contains("if (projector == null || texture == null)") &&
                reprojectBody.contains("mi.setParameter(\"uProjMap\", white, sampler)"),
        )
    }

    @Test
    fun worldRendererWiresCallbackUnbindsReflectionsFirstAndDestroysGpuTexturesAfterMaterials() {
        val src = worldFile("WorldRenderer.kt")
        assertTrue("WorldRenderer wires gpuTextures.onBeforeDestroyTexture", src.contains("gpuTextures.onBeforeDestroyTexture ="))
        assertTrue("WorldRenderer forwards to materials.onBeforeDestroyTexture", src.contains("materials.onBeforeDestroyTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode)"))
        assertTrue("WorldRenderer forwards to environmentRenderer.onBeforeDestroyTexture", src.contains("environmentRenderer.onBeforeDestroyTexture(oldTexture, replacement, replacementRequiresShaderSrgbDecode)"))
        assertTrue("WorldRenderer forwards to waterPrimRenderer.onBeforeDestroyTexture", src.contains("waterPrimRenderer.onBeforeDestroyTexture(oldTexture, replacement)"))
        assertTrue("WorldRenderer forwards to terrain.onBeforeDestroyTexture", src.contains("terrain.onBeforeDestroyTexture(oldTexture, replacement)"))

        // Reflections uninstall must happen AFTER water renderers unbind uEnvironmentMap.
        assertTrue(
            "bindWaterEnvironmentMap forwards to environmentRenderer",
            src.contains("environmentRenderer.bindEnvironmentMap(texture)"),
        )
        assertTrue(
            "bindWaterEnvironmentMap forwards to waterPrimRenderer",
            src.contains("waterPrimRenderer.bindEnvironmentMap(texture)"),
        )
        val syncEnvStart = src.indexOf("private fun syncEnvironment(")
        val syncEnvEnd = src.indexOf("private fun syncSunShadows(")
        assertTrue("syncEnvironment located", syncEnvStart in 0 until syncEnvEnd)
        val syncEnv = src.substring(syncEnvStart, syncEnvEnd)
        val unbindEnvAt = syncEnv.indexOf("bindWaterEnvironmentMap(null)")
        val uninstallReflAt = syncEnv.indexOf("reflections.uninstall(")
        assertTrue("water renderers unbind cubemap before reflections.uninstall", unbindEnvAt in 0 until uninstallReflAt)

        // Engine teardown must destroy all MaterialInstances BEFORE gpuTextures.destroy().
        val destroyStart = src.indexOf("fun destroy()")
        assertTrue("destroy() located", destroyStart >= 0)
        val destroyBody = src.substring(destroyStart)
        val terrainDestroy = destroyBody.indexOf("\n        terrain.destroy()")
        val envDestroy = destroyBody.indexOf("\n        environmentRenderer.destroy()")
        val waterDestroy = destroyBody.indexOf("\n        waterPrimRenderer.destroy()")
        val matsDestroy = destroyBody.indexOf("\n        materials.destroy()")
        val gpuTexDestroy = destroyBody.indexOf("\n        gpuTextures.destroy()")
        assertTrue("terrain destroyed before gpuTextures", terrainDestroy in 0 until gpuTexDestroy)
        assertTrue("environmentRenderer destroyed before gpuTextures", envDestroy in 0 until gpuTexDestroy)
        assertTrue("waterPrimRenderer destroyed before gpuTextures", waterDestroy in 0 until gpuTexDestroy)
        assertTrue("materials destroyed before gpuTextures", matsDestroy in 0 until gpuTexDestroy)
    }

    @Test
    fun terrainReusesCompositionTextureAndDestroysInstanceFirst() {
        val src = worldFile("Terrain.kt")
        val updateStart = src.indexOf("fun update(")
        val destroyStart = src.indexOf("fun destroy()")
        assertTrue("Terrain.update() located", updateStart >= 0)
        assertTrue("Terrain.destroy() located", destroyStart > updateStart)

        val updateBody = src.substring(updateStart, destroyStart)
        assertTrue(
            "Terrain binds uComposition on persistent composition texture creation",
            updateBody.contains("instance.setParameter(\"uComposition\", created, clampSampler)"),
        )
        assertFalse(
            "Terrain.update() must reuse composition texture in place instead of destroying it",
            updateBody.contains("engine.destroyTexture("),
        )

        val destroyBody = src.substring(destroyStart)
        val destroyInstMatch = Regex(
            """materialOwnership\.destroy\([\s\S]*?destroyInstance\s*=\s*\{\s*engine\.destroyMaterialInstance\(""",
        ).find(destroyBody)
        val destroyCompAt = destroyBody.indexOf("composition?.let { engine.destroyTexture(it) }")
        assertTrue(
            "Terrain destroys MaterialInstance before composition texture",
            destroyInstMatch != null && destroyInstMatch.range.last < destroyCompAt,
        )
    }

    @Test
    fun worldRendererWiresLazyActiveTextureCollectorAndTouchesUnboundTextures() {
        val src = worldFile("WorldRenderer.kt")
        assertTrue(
            "WorldRenderer wires gpuTextures.collectActiveTextureIds",
            src.contains("gpuTextures.collectActiveTextureIds = ::collectActiveTextureIds"),
        )
        val collectorStart = src.indexOf("private fun collectActiveTextureIds(): Set<UUID>")
        assertTrue("collectActiveTextureIds located", collectorStart >= 0)
        val collectorEnd = src.indexOf("private fun reclaimRetiredGeometry()", collectorStart)
        assertTrue("reclaimRetiredGeometry located after collectActiveTextureIds", collectorEnd > collectorStart)
        val collectorBody = src.substring(collectorStart, collectorEnd)
        assertTrue("collector gathers drawn.applied", collectorBody.contains("d.applied"))
        assertTrue("collector gathers drawn.appliedNormal", collectorBody.contains("d.appliedNormal"))
        assertTrue("collector gathers drawn.appliedMr", collectorBody.contains("d.appliedMr"))
        assertTrue("collector gathers drawn.appliedEmissive", collectorBody.contains("d.appliedEmissive"))
        assertTrue("collector gathers staticInstancePool", collectorBody.contains("staticInstancePool.collectActiveTextures(active)"))
        assertTrue("collector gathers hudRenderer", collectorBody.contains("hudRenderer.collectActiveTextures(active)"))
        assertTrue("collector gathers terrain", collectorBody.contains("terrain.collectActiveTextures(active)"))
        assertTrue("collector gathers environmentRenderer", collectorBody.contains("environmentRenderer.collectActiveTextures(active)"))
        assertTrue("collector gathers waterPrimRenderer", collectorBody.contains("waterPrimRenderer.collectActiveTextures(active)"))
        assertTrue("collector gathers particleBatchTextures", collectorBody.contains("particleBatchTextures.keys"))

        val destroyDrawnStart = src.indexOf("internal fun destroyDrawn(d: Drawn)")
        assertTrue("destroyDrawn located", destroyDrawnStart >= 0)
        val destroyDrawnBody = src.substring(destroyDrawnStart, destroyDrawnStart + 200)
        assertTrue("destroyDrawn touches bound textures before removal", destroyDrawnBody.contains("touchDrawnTextures(d)"))
    }
}
