package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Regression guards for Filament native handle lifecycles and camera FOV persistence:
 * 1. Centralizing world skybox ownership in [ReflectionsManager] so Studio Backdrop
 *    never restores a destroyed skybox handle and 1 Hz environment syncs / dynamic-sky
 *    toggles do not overwrite an active Studio Backdrop.
 * 2. Detaching [RefractionPass] `view.renderTarget` before destroying the RenderTarget
 *    and its colour/depth textures.
 * 3. Rebinding replacement GPU buffers via `RenderableManager.setGeometryAt` before
 *    destroying previous vertex/index buffers in [WaterPrimRenderer.syncWall] and
 *    [WaterPrimRenderer.rebuildGeometry].
 * 4. Applying `fovDegrees.toDouble()` and updating `lastAppliedFov` in
 *    [WorldRenderer.surfaceChanged] so custom camera FOV persists across surface resizes.
 */
class FilamentLifecycleAndFovTest {

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    @Test
    fun `reflectionsManager exposes activeSkybox and gates scene skybox attachment on attachToScene`() {
        val src = readWorldFile("ReflectionsManager.kt")
        assertTrue(
            "ReflectionsManager exposes activeSkybox",
            src.contains("val activeSkybox: Skybox? get() = skybox"),
        )

        val updateStart = src.indexOf("fun update(")
        val updateEnd = src.indexOf("fun destroyRetired(")
        assertTrue("update() located", updateStart in 0 until updateEnd)
        val updateBody = src.substring(updateStart, updateEnd)
        assertTrue("update accepts attachToScene = true", updateBody.contains("attachToScene: Boolean = true"))
        val pollStart = src.indexOf("fun pollAndInstall(")
        val pollEnd = src.indexOf("fun destroyRetired(")
        assertTrue("pollAndInstall() located", pollStart in 0 until pollEnd)
        val pollBody = src.substring(pollStart, pollEnd)
        assertTrue("pollAndInstall accepts attachToScene = true", pollBody.contains("attachToScene: Boolean = true"))
        val attachUpdateAt = pollBody.indexOf("if (attachToScene) scene.skybox = newSkybox")
        val retireUpdateAt = pollBody.indexOf("retiredSkybox = oldSkybox")
        assertTrue(
            "pollAndInstall attaches newSkybox (when attachToScene) before retiring oldSkybox",
            attachUpdateAt in 0 until retireUpdateAt,
        )
        // Mirror cycle 575 (Apple D93.2): the replaced skybox is retired, not
        // destroyed on install; destroyRetired flushes the retired pair.
        assertFalse(
            "pollAndInstall must not destroy oldSkybox immediately on install",
            pollBody.contains("oldSkybox?.let { engine.destroySkybox(it) }"),
        )
        val destroyRetiredStart = src.indexOf("fun destroyRetired(")
        val destroyRetiredEnd = src.indexOf("fun uninstall(")
        assertTrue("destroyRetired() located", destroyRetiredStart in 0 until destroyRetiredEnd)
        val destroyRetiredBody = src.substring(destroyRetiredStart, destroyRetiredEnd)
        assertTrue(
            "destroyRetired destroys and clears the retired skybox",
            destroyRetiredBody.contains("retiredSkybox?.let { engine.destroySkybox(it) }") &&
                destroyRetiredBody.contains("retiredSkybox = null"),
        )

        val uninstallStart = src.indexOf("fun uninstall(")
        val uninstallEnd = src.indexOf("private fun buildTexture(")
        assertTrue("uninstall() located", uninstallStart in 0 until uninstallEnd)
        val uninstallBody = src.substring(uninstallStart, uninstallEnd)
        assertTrue("uninstall accepts attachToScene = true", uninstallBody.contains("attachToScene: Boolean = true"))
        val attachUninstallAt = uninstallBody.indexOf("if (attachToScene) scene.skybox = flat")
        val destroyUninstallAt = uninstallBody.indexOf("oldSkybox?.let { engine.destroySkybox(it) }")
        assertTrue(
            "uninstall attaches flat skybox (when attachToScene) before destroying oldSkybox",
            attachUninstallAt in 0 until destroyUninstallAt,
        )
    }

    @Test
    fun `worldRenderer centralizes skybox in ReflectionsManager and preserves Studio Backdrop`() {
        val src = readWorldFile("WorldRenderer.kt")
        assertFalse(
            "WorldRenderer must not keep a separate stale skybox field",
            src.contains("private var skybox: Skybox"),
        )
        assertTrue(
            "WorldRenderer.init attaches reflections.activeSkybox",
            src.contains("scene.skybox = reflections.activeSkybox"),
        )

        val applyReadyStart = src.indexOf("private fun applyReadyReflections()")
        val syncEnvStart = src.indexOf("private fun syncEnvironment(")
        val syncEnvEnd = src.indexOf("private fun syncSunShadows(")
        assertTrue("applyReadyReflections located", applyReadyStart in 0 until syncEnvStart)
        val applyReadyBody = src.substring(applyReadyStart, syncEnvStart)
        assertTrue(
            "applyReadyReflections passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to pollAndInstall",
            applyReadyBody.contains("reflections.pollAndInstall(") &&
                applyReadyBody.contains("attachToScene = !appliedStudioBackdrop.overridesWorldSky"),
        )
        assertTrue("syncEnvironment located", syncEnvStart in 0 until syncEnvEnd)
        val syncEnv = src.substring(syncEnvStart, syncEnvEnd)

        val uninstallIdx = syncEnv.indexOf("reflections.uninstall(")
        val updateIdx = syncEnv.indexOf("reflections.update(")
        assertTrue("syncEnvironment calls reflections.uninstall and reflections.update", uninstallIdx >= 0 && updateIdx > uninstallIdx)
        val uninstallCall = syncEnv.substring(uninstallIdx, syncEnv.indexOf(")", uninstallIdx) + 1)
        val updateCall = syncEnv.substring(updateIdx, syncEnv.indexOf(")", updateIdx) + 1)
        assertTrue(
            "syncEnvironment passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to uninstall",
            uninstallCall.contains("attachToScene = !appliedStudioBackdrop.overridesWorldSky"),
        )
        assertTrue(
            "syncEnvironment passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to update",
            updateCall.contains("attachToScene = !appliedStudioBackdrop.overridesWorldSky"),
        )
        assertTrue(
            "syncEnvironment updates flat skybox colour via reflections.activeSkybox",
            syncEnv.contains("reflections.activeSkybox?.setColor("),
        )

        val backdropStart = src.indexOf("private fun syncStudioBackdrop(")
        val backdropEnd = src.indexOf("private fun syncGlow(")
        assertTrue("syncStudioBackdrop located", backdropStart in 0 until backdropEnd)
        val backdropBody = src.substring(backdropStart, backdropEnd)
        val restoreAt = backdropBody.indexOf("scene.skybox = reflections.activeSkybox")
        val destroyPrevAt = backdropBody.lastIndexOf("if (prev != null) engine.destroySkybox(prev)")
        assertTrue(
            "syncStudioBackdrop restores reflections.activeSkybox before destroying previous studioSkybox",
            restoreAt in 0 until destroyPrevAt,
        )

        val destroyStart = src.indexOf("override fun destroy()")
        assertTrue("destroy() located", destroyStart >= 0)
        val destroyBody = src.substring(destroyStart)
        val clearSkyboxAt = destroyBody.indexOf("scene.skybox = null")
        val destroyStudioAt = destroyBody.indexOf("studioSkybox?.let { engine.destroySkybox(it) }")
        assertTrue(
            "destroy() clears scene.skybox = null before destroying studioSkybox",
            clearSkyboxAt in 0 until destroyStudioAt,
        )
    }

    @Test
    fun `refractionPass detaches view renderTarget before destroying target and attachment textures`() {
        val targetSrc = readWorldFile("OffscreenRenderTarget2D.kt")
        val destroyTargetStart = targetSrc.indexOf("fun destroyTarget()")
        assertTrue("OffscreenRenderTarget2D defines destroyTarget()", destroyTargetStart >= 0)
        val body = targetSrc.substring(destroyTargetStart)

        val detachAt = body.indexOf("view.renderTarget = null")
        val destroyRtAt = body.indexOf("engine.destroyRenderTarget(")
        val destroyTexAt = body.indexOf("engine.destroyTexture(")
        assertTrue("destroyTarget sets view.renderTarget = null before destroyRenderTarget", detachAt in 0 until destroyRtAt)
        assertTrue("destroyTarget destroys RenderTarget before destroying textures", destroyRtAt in 0 until destroyTexAt)

        val setSizeStart = targetSrc.indexOf("fun setRequestedSize(")
        val ensureStart = targetSrc.indexOf("fun ensureTarget()")
        assertTrue(
            "setRequestedSize() calls destroyTarget()",
            setSizeStart in 0 until ensureStart && "destroyTarget()" in targetSrc.slice(setSizeStart until ensureStart),
        )

        val passSrc = readWorldFile("RefractionPass.kt")
        val resizeStart = passSrc.indexOf("fun resize(")
        val renderStart = passSrc.indexOf("fun render(")
        val releaseStart = passSrc.indexOf("fun releaseTarget()")
        val destroyStart = passSrc.indexOf("fun destroy()")
        assertTrue(
            "RefractionPass defines resize(), render(), releaseTarget(), and destroy()",
            resizeStart in 0 until renderStart && renderStart < releaseStart && releaseStart < destroyStart,
        )
        assertTrue("resize() delegates to target.setRequestedSize()", "target.setRequestedSize(" in passSrc.slice(resizeStart until renderStart))
        assertTrue("releaseTarget() delegates to target.destroyTarget()", "target.destroyTarget()" in passSrc.slice(releaseStart until destroyStart))
        assertTrue("destroy() delegates to target.destroyTarget()", "target.destroyTarget()" in passSrc.slice(destroyStart until passSrc.length))
    }

    @Test
    fun `waterPrimRenderer swaps geometry before destroying old buffers in syncWall and rebuildGeometry`() {
        val src = readWorldFile("WaterPrimRenderer.kt")

        val syncWallStart = src.indexOf("private fun syncWall(")
        val createWallStart = src.indexOf("private fun createWall(")
        assertTrue("syncWall() located", syncWallStart in 0 until createWallStart)
        val syncWallBody = src.substring(syncWallStart, createWallStart)
        val uploadWallsAt = syncWallBody.indexOf("val newFace = uploadWalls(walls)")
        val wallSetGeomAt = syncWallBody.indexOf("engine.renderableManager.setGeometryAt(")
        val wallAssignAt = syncWallBody.indexOf("wall.gpuFace = newFace")
        val wallDestroyOldAt = syncWallBody.indexOf("oldFace.destroy(engine)")
        assertTrue("syncWall uploads newFace before setGeometryAt", uploadWallsAt in 0 until wallSetGeomAt)
        assertTrue("syncWall calls setGeometryAt before assigning wall.gpuFace", wallSetGeomAt in 0 until wallAssignAt)
        assertTrue("syncWall assigns wall.gpuFace before destroying oldFace", wallAssignAt in 0 until wallDestroyOldAt)

        val rebuildStart = src.indexOf("private fun rebuildGeometry(")
        val buildBuffersStart = src.indexOf("private fun buildBuffers(")
        assertTrue("rebuildGeometry() located", rebuildStart in 0 until buildBuffersStart)
        val rebuildBody = src.substring(rebuildStart, buildBuffersStart)
        val buildAt = rebuildBody.indexOf("val (vb, ib) = buildBuffers(geometry)")
        val rebuildSetGeomAt = rebuildBody.indexOf("engine.renderableManager.setGeometryAt(")
        val assignVbAt = rebuildBody.indexOf("pw.vb = vb")
        val destroyOldVbAt = rebuildBody.indexOf("oldVb?.let { engine.destroyVertexBuffer(it) }")
        val destroyOldIbAt = rebuildBody.indexOf("oldIb?.let { engine.destroyIndexBuffer(it) }")
        assertTrue("rebuildGeometry builds replacement buffers before setGeometryAt", buildAt in 0 until rebuildSetGeomAt)
        assertTrue("rebuildGeometry calls setGeometryAt before assigning pw.vb", rebuildSetGeomAt in 0 until assignVbAt)
        assertTrue("rebuildGeometry assigns pw.vb before destroying oldVb", assignVbAt in 0 until destroyOldVbAt)
        assertTrue("rebuildGeometry assigns pw.vb before destroying oldIb", assignVbAt in 0 until destroyOldIbAt)
    }

    @Test
    fun `worldRenderer surfaceChanged applies current fovDegrees and updates lastAppliedFov`() {
        val src = readWorldFile("WorldRenderer.kt")
        val start = src.indexOf("override fun surfaceChanged(")
        val end = src.indexOf("override fun surfaceDestroyed(")
        assertTrue("surfaceChanged located", start in 0 until end)
        val body = src.substring(start, end)

        assertFalse(
            "surfaceChanged must not hardcode 60.0 in camera.setProjection",
            body.contains("camera.setProjection(60.0"),
        )
        assertTrue(
            "surfaceChanged reads fovDegrees.toDouble()",
            body.contains("fovDegrees.toDouble()"),
        )
        val setProjAt = body.indexOf("camera.setProjection(")
        val updateLastFovAt = body.indexOf("lastAppliedFov =")
        assertTrue(
            "surfaceChanged updates lastAppliedFov right after camera.setProjection",
            setProjAt in 0 until updateLastFovAt,
        )
    }
}
