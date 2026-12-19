package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Contract tests for injecting interior bounce tint into Filament IBL spherical harmonics:
 *
 * 1. `WorldRenderer.syncEnvironment` updates `bounceLight` after `environmentRenderer.update`
 *    and BEFORE `reflections.update` / `ibl.update`.
 * 2. `reflections.update` remains keyed on raw `lighting.ambient` (`EnvSample.ambientColor`)
 *    so bounce smoothing never triggers redundant cubemap rebuilds.
 * 3. `ibl.update` receives the bounce-adjusted SH from `DynamicSH.injectBounceTint` while
 *    keeping `IndirectLight` intensity keyed on raw `lighting.ambient`.
 * 4. `lighting.ambient` is updated with the tinted ambient before `materials.relight(lighting)`
 *    so unlit surfaces match the lit PBR scene.
 * 5. `WorldRenderer.applyReadyReflections` reapplies `DynamicSH.injectBounceTint` with
 *    `bounceLight.currentTint()` when installing an asynchronous cubemap.
 */
class BounceIblWiringTest {

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: error("Could not locate $name from ${File("").absolutePath}")
        return file.readText()
    }

    @Test
    fun `syncEnvironment updates bounceLight before IBL and preserves raw ambient for reflections`() {
        val src = readWorldFile("WorldRenderer.kt")
        val syncStart = src.indexOf("private fun syncEnvironment(")
        val syncEnd = src.indexOf("private fun syncSunShadows(")
        assertTrue("syncEnvironment located", syncStart in 0 until syncEnd)
        val syncBody = src.substring(syncStart, syncEnd)

        val envUpdateIdx = syncBody.indexOf("environmentRenderer.update(")
        val bounceUpdateIdx = syncBody.indexOf("bounceLight.update(")
        val reflectionsUpdateIdx = syncBody.indexOf("reflections.update(")
        val injectShIdx = syncBody.indexOf("DynamicSH.injectBounceTint(sample.shIrradiance, bounceLight.currentTint())")
        val iblUpdateIdx = syncBody.indexOf("ibl.update(engine, scene, bounceSh, lighting.ambient,")
        val assignTintedIdx = syncBody.indexOf("lighting.ambient = tintedAmbient")
        val relightIdx = syncBody.indexOf("materials.relight(lighting)")

        assertTrue("environmentRenderer.update precedes bounceLight.update", envUpdateIdx in 0 until bounceUpdateIdx)
        assertTrue("bounceLight.update precedes reflections.update", bounceUpdateIdx in 0 until reflectionsUpdateIdx)
        assertTrue("reflections.update precedes DynamicSH.injectBounceTint", reflectionsUpdateIdx in 0 until injectShIdx)
        assertTrue("DynamicSH.injectBounceTint precedes ibl.update", injectShIdx in 0 until iblUpdateIdx)
        assertTrue("ibl.update precedes lighting.ambient = tintedAmbient", iblUpdateIdx in 0 until assignTintedIdx)
        assertTrue("lighting.ambient = tintedAmbient precedes materials.relight", assignTintedIdx in 0 until relightIdx)
    }

    @Test
    fun `applyReadyReflections preserves active bounce tint when installing async cubemap`() {
        val src = readWorldFile("WorldRenderer.kt")
        val applyStart = src.indexOf("private fun applyReadyReflections()")
        val syncStart = src.indexOf("private fun syncEnvironment(")
        assertTrue("applyReadyReflections located", applyStart in 0 until syncStart)
        val applyBody = src.substring(applyStart, syncStart)

        val injectIdx = applyBody.indexOf("DynamicSH.injectBounceTint(")
        val currentTintIdx = applyBody.indexOf("bounceLight.currentTint()", injectIdx)
        val iblUpdateIdx = applyBody.indexOf("ibl.update(")
        assertTrue("applyReadyReflections injects bounce tint before ibl.update", injectIdx in 0 until iblUpdateIdx)
        assertTrue("applyReadyReflections reads bounceLight.currentTint()", currentTintIdx in injectIdx until iblUpdateIdx)
        assertTrue("applyReadyReflections passes bounceSh to ibl.update", applyBody.indexOf("bounceSh", iblUpdateIdx) > iblUpdateIdx)
    }
}
