package app.linkpoint.viewer.world

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for [PlanetRenderer] and `PlanetScreen` surface and Filament teardown lifecycle:
 * 1. `PlanetScreen` detaches the [PlanetRenderer] callback from `SurfaceHolder` and clears `sv.tag`
 *    before calling `destroy()` in `AndroidView`'s `onRelease`.
 * 2. [PlanetRenderer] declares `destroyed` as `@Volatile` and guards `surfaceCreated`,
 *    `surfaceChanged`, and `surfaceDestroyed` against destroyed state and invalid surfaces.
 * 3. [PlanetRenderer] calls `engine.flushAndWait()` before destroying `swapChain` in
 *    `surfaceDestroyed` and after removing the `Choreographer` callback / before freeing Filament
 *    resources in `destroy()`.
 */
class PlanetRendererLifecycleTest {

    private fun readAppKotlinFile(relativePath: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/$relativePath"),
            File("app/src/main/kotlin/app/linkpoint/viewer/$relativePath"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$relativePath not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `planetScreen onRelease removes SurfaceHolder callback and clears tag before destroy`() {
        val src = readAppKotlinFile("ui/PlanetScreen.kt")
        val onReleaseStart = src.indexOf("onRelease = {")
        val modifierAfter = src.indexOf("modifier = Modifier", onReleaseStart)
        assertTrue("onRelease block located in PlanetScreen.kt", onReleaseStart in 0 until modifierAfter)

        val onReleaseBody = src.substring(onReleaseStart, modifierAfter)
        val removeCallbackAt = onReleaseBody.indexOf("sv.holder.removeCallback(")
        val clearTagAt = onReleaseBody.indexOf("sv.tag = null")
        val destroyAt = onReleaseBody.indexOf(".destroy()")

        assertTrue(
            "onRelease removes SurfaceHolder callback before clearing tag",
            removeCallbackAt in 0 until clearTagAt,
        )
        assertTrue(
            "onRelease clears sv.tag before invoking destroy()",
            clearTagAt in 0 until destroyAt,
        )
    }

    @Test
    fun `planetRenderer marks destroyed volatile and guards all surface callbacks`() {
        val src = readAppKotlinFile("world/PlanetRenderer.kt")
        assertTrue(
            "PlanetRenderer declares destroyed as @Volatile",
            src.contains("@Volatile private var destroyed = false") ||
                src.contains("@Volatile\n    private var destroyed = false"),
        )

        val createdStart = src.indexOf("override fun surfaceCreated(")
        val changedStart = src.indexOf("override fun surfaceChanged(")
        val destroyedStart = src.indexOf("override fun surfaceDestroyed(")
        val doFrameStart = src.indexOf("override fun doFrame(")
        assertTrue(
            "surface callbacks located in expected order",
            createdStart in 0 until changedStart &&
                changedStart in 0 until destroyedStart &&
                destroyedStart in 0 until doFrameStart,
        )

        val createdBody = src.substring(createdStart, changedStart)
        val createdGuardAt = createdBody.indexOf("if (destroyed || !holder.surface.isValid) return")
        val createSwapChainAt = createdBody.indexOf("engine.createSwapChain(")
        assertTrue(
            "surfaceCreated guards on destroyed and holder.surface.isValid before creating SwapChain",
            createdGuardAt in 0 until createSwapChainAt,
        )

        val changedBody = src.substring(changedStart, destroyedStart)
        val changedGuardAt = changedBody.indexOf("if (destroyed) return")
        val setViewportAt = changedBody.indexOf("view.viewport =")
        assertTrue(
            "surfaceChanged guards on destroyed before updating viewport",
            changedGuardAt in 0 until setViewportAt,
        )

        val destroyedBody = src.substring(destroyedStart, doFrameStart)
        val destroyedGuardAt = destroyedBody.indexOf("if (destroyed) return")
        val removeCallbackAt = destroyedBody.indexOf("Choreographer.getInstance().removeFrameCallback(this)")
        assertTrue(
            "surfaceDestroyed guards on destroyed before removing Choreographer callback",
            destroyedGuardAt in 0 until removeCallbackAt,
        )
    }

    @Test
    fun `planetRenderer flushes GPU work before destroying swapChain and Filament resources`() {
        val src = readAppKotlinFile("world/PlanetRenderer.kt")

        val surfaceDestroyedStart = src.indexOf("override fun surfaceDestroyed(")
        val doFrameStart = src.indexOf("override fun doFrame(")
        assertTrue("surfaceDestroyed located", surfaceDestroyedStart in 0 until doFrameStart)
        val surfaceDestroyedBody = src.substring(surfaceDestroyedStart, doFrameStart)

        val surfaceFlushAt = surfaceDestroyedBody.indexOf("engine.flushAndWait()")
        val surfaceDestroySwapChainAt = surfaceDestroyedBody.indexOf("engine.destroySwapChain(")
        val surfacePostDestroyFlushAt = surfaceDestroyedBody.indexOf("engine.flushAndWait(", startIndex = surfaceDestroySwapChainAt)
        assertTrue(
            "surfaceDestroyed calls engine.flushAndWait() before engine.destroySwapChain()",
            surfaceFlushAt in 0 until surfaceDestroySwapChainAt,
        )
        assertTrue(
            "surfaceDestroyed calls engine.flushAndWait(...) after engine.destroySwapChain() so eglDestroySurface completes before returning",
            surfacePostDestroyFlushAt > surfaceDestroySwapChainAt,
        )

        val destroyStart = src.indexOf("fun destroy()")
        assertTrue("destroy() located", destroyStart >= 0)
        val doFrameBody = src.substring(doFrameStart, destroyStart)
        val doFrameSurfaceGuardAt = doFrameBody.indexOf("attachedHolder?.surface?.isValid != true || width <= 0 || height <= 0")
        val doFrameBeginAt = doFrameBody.indexOf("renderer.beginFrame(sc, frameTimeNs)")
        assertTrue(
            "doFrame verifies attachedHolder surface validity and positive dimensions before renderer.beginFrame(sc, frameTimeNs)",
            doFrameSurfaceGuardAt in 0 until doFrameBeginAt,
        )
        val destroyBody = src.substring(destroyStart)

        val idempotentGuardAt = destroyBody.indexOf("if (destroyed) return")
        val markDestroyedAt = destroyBody.indexOf("destroyed = true")
        val removeCallbackAt = destroyBody.indexOf("Choreographer.getInstance().removeFrameCallback(this)")
        val flushAt = destroyBody.indexOf("engine.flushAndWait()")
        val destroySwapChainAt = destroyBody.indexOf("engine.destroySwapChain(")
        val destroyEntityAt = destroyBody.indexOf("engine.destroyEntity(")
        val destroyVbAt = destroyBody.indexOf("engine.destroyVertexBuffer(")
        val destroyIbAt = destroyBody.indexOf("engine.destroyIndexBuffer(")
        val destroyMaterialsAt = destroyBody.indexOf("materials.destroy()")
        val destroyEngineAt = destroyBody.indexOf("engine.destroy()")

        assertTrue("destroy() checks if (destroyed) return before setting destroyed = true", idempotentGuardAt in 0 until markDestroyedAt)
        assertTrue("destroy() sets destroyed = true before removing Choreographer callback", markDestroyedAt in 0 until removeCallbackAt)
        assertTrue("destroy() removes Choreographer callback before engine.flushAndWait()", removeCallbackAt in 0 until flushAt)
        assertTrue("destroy() calls engine.flushAndWait() before destroying swapChain", flushAt in 0 until destroySwapChainAt)
        assertTrue("destroy() calls engine.flushAndWait() before destroying entities", flushAt in 0 until destroyEntityAt)
        assertTrue("destroy() calls engine.flushAndWait() before destroying vertex buffers", flushAt in 0 until destroyVbAt)
        assertTrue("destroy() calls engine.flushAndWait() before destroying index buffers", flushAt in 0 until destroyIbAt)
        assertTrue("destroy() calls engine.flushAndWait() before destroying materials", flushAt in 0 until destroyMaterialsAt)
        assertTrue("destroy() calls engine.flushAndWait() before engine.destroy()", flushAt in 0 until destroyEngineAt)
    }
}
