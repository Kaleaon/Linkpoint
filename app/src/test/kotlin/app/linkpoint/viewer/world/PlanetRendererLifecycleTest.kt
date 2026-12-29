package app.linkpoint.viewer.world

import android.view.Display
import android.view.SurfaceView
import app.linkpoint.viewer.world.gles.GlesPlanetRenderer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for [PlanetRenderer] and `PlanetScreen` surface and Filament teardown lifecycle:
 * 1. `PlanetScreen` detaches the [PlanetRenderer] callback from `SurfaceHolder` and clears `sv.tag`
 *    before calling `destroy()` in `AndroidView`'s `onRelease`.
 * 2. [PlanetRenderer] declares `destroyed` as `@Volatile` and guards `surfaceCreated`,
 *    `surfaceChanged`, and `surfaceDestroyed` against destroyed state and invalid surfaces.
 * 3. [PlanetRenderer] delegates `surfaceDestroyed` to `swapChainCoordinator.onSurfaceDestroyed()`,
 *    bounds `engine.flushAndWait(...)` calls (no zero-argument `engine.flushAndWait()`), and tears
 *    down swap chains via `swapChainCoordinator.destroyAll()` before `engine.destroy()`.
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

        assertTrue(
            "surfaceDestroyed delegates swap-chain teardown to swapChainCoordinator.onSurfaceDestroyed()",
            surfaceDestroyedBody.contains("swapChainCoordinator.onSurfaceDestroyed()"),
        )
        assertFalse(
            "surfaceDestroyed must not call engine.destroySwapChain directly",
            surfaceDestroyedBody.contains("engine.destroySwapChain("),
        )
        assertFalse(
            "PlanetRenderer must not call unbounded zero-argument engine.flushAndWait()",
            src.contains("engine.flushAndWait()"),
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
        val flushAt = destroyBody.indexOf("engine.flushAndWait(")
        val destroySwapChainAt = destroyBody.indexOf("swapChainCoordinator.destroyAll()")
        val destroyEntityAt = destroyBody.indexOf("engine.destroyEntity(")
        val destroyVbAt = destroyBody.indexOf("engine.destroyVertexBuffer(")
        val destroyIbAt = destroyBody.indexOf("engine.destroyIndexBuffer(")
        val destroyMaterialsAt = destroyBody.indexOf("materials.destroy()")
        val destroyEngineAt = destroyBody.indexOf("engine.destroy()")

        assertTrue("destroy() checks if (destroyed) return before setting destroyed = true", idempotentGuardAt in 0 until markDestroyedAt)
        assertTrue("destroy() sets destroyed = true before removing Choreographer callback", markDestroyedAt in 0 until removeCallbackAt)
        assertTrue("destroy() removes Choreographer callback before bounded engine.flushAndWait(", removeCallbackAt in 0 until flushAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before swapChainCoordinator.destroyAll()", flushAt in 0 until destroySwapChainAt)
        assertTrue("destroy() calls swapChainCoordinator.destroyAll() before engine.destroy()", destroySwapChainAt in 0 until destroyEngineAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before destroying entities", flushAt in 0 until destroyEntityAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before destroying vertex buffers", flushAt in 0 until destroyVbAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before destroying index buffers", flushAt in 0 until destroyIbAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before destroying materials", flushAt in 0 until destroyMaterialsAt)
        assertTrue("destroy() calls bounded engine.flushAndWait( before engine.destroy()", flushAt in 0 until destroyEngineAt)
    }

    @Test
    fun `planetRenderSurface contract and both backends declare attachSurface and updateDisplay`() {
        val contractTypes = listOf(
            PlanetRenderSurface::class.java,
            PlanetRenderer::class.java,
            GlesPlanetRenderer::class.java,
        )
        for (type in contractTypes) {
            val attachMethod = type.getMethod("attachSurface", SurfaceView::class.java)
            assertEquals("${type.simpleName}.attachSurface returns Unit", Void.TYPE, attachMethod.returnType)

            val updateDisplayMethod = type.getMethod("updateDisplay", Display::class.java)
            assertEquals("${type.simpleName}.updateDisplay returns Unit", Void.TYPE, updateDisplayMethod.returnType)
        }
        assertTrue(
            "PlanetRenderer implements PlanetRenderSurface",
            PlanetRenderSurface::class.java.isAssignableFrom(PlanetRenderer::class.java),
        )
        assertTrue(
            "GlesPlanetRenderer implements PlanetRenderSurface",
            PlanetRenderSurface::class.java.isAssignableFrom(GlesPlanetRenderer::class.java),
        )
    }
}
