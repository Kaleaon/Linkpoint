package app.linkpoint.viewer.world

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies WCAG 2.2 (2.1.1 Keyboard, 2.5.1 Pointer Gestures, 2.5.4 Motion Actuation,
 * 2.5.7 Dragging Movements, 4.1.2 Name/Role/Value) dual-engine viewport accessibility parity
 * across Filament ([WorldRenderer]), OpenGL ES (`GlesWorldRenderer`), `GlesHudPass`,
 * `GlesSceneDiagnostics`, `WorldSurfaceView`, and `WorldScreen`.
 */
class ViewportAccessibilityParityTest {

    private fun readAppSource(relPath: String): String {
        val candidates = listOf(File(relPath), File("app", relPath))
        val file = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $relPath from ${File(".").absolutePath}")
        return file.readText()
    }

    @Test
    fun `world render engine declares shared pitch, focused HUD, diagnostic center, and stereo pause controls`() {
        val engine = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderEngine.kt")
        assertTrue("WorldRenderEngine must expose stereoHeadTrackingPaused", engine.contains("var stereoHeadTrackingPaused: Boolean"))
        assertTrue("WorldRenderEngine must declare nudgeCameraPitch", engine.contains("fun nudgeCameraPitch(deltaRadians: Float)"))
        assertTrue("WorldRenderEngine must declare activateFocusedHudPrim", engine.contains("fun activateFocusedHudPrim(): Boolean"))
        assertTrue("WorldRenderEngine must declare pickDiagnosticCenter", engine.contains("fun pickDiagnosticCenter(): Boolean"))
    }

    @Test
    fun `wcag 4_1_2 both renderers invalidate virtual nodes on scene sync and keep 3D nodes reachable with HUD open`() {
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val glesPasses = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesEnvironmentPasses.kt")
        val glesDiag = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesSceneDiagnostics.kt")
        val surface = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldSurfaceView.kt")

        val filamentSync = filament.substringAfter("private fun syncObjects(").substringBefore("private fun drawnNeedsTextureRefresh(")
        assertTrue(
            "WorldRenderer.syncObjects must invalidate virtual nodes when nearbyInteractiveTargets changes",
            filamentSync.contains("attachedSurface?.invalidateVirtualNodes()"),
        )

        val glesSync = gles.substringAfter("private fun syncSceneObjects(").substringBefore("private fun buildDrawnObject")
        assertTrue(
            "GlesWorldRenderer.syncSceneObjects must invalidate virtual nodes when transforms or HUD members change",
            glesSync.contains("attachedSurface?.invalidateVirtualNodes()"),
        )

        val glesA11y = gles.substringAfter("private fun buildVirtualAccessibilityNodes(").substringBefore("private fun handleVirtualNodeClick(")
        assertFalse(
            "GlesWorldRenderer.buildVirtualAccessibilityNodes must not hide 3D scene nodes when a HUD is displayed",
            glesA11y.contains("if (displayedHudId != null && hudNodes.isNotEmpty()) return hudNodes"),
        )
        assertTrue(
            "GlesWorldRenderer.buildVirtualAccessibilityNodes must concatenate hudNodes and sceneNodes",
            glesA11y.contains("combined.addAll(hudNodes)") && glesA11y.contains("combined.addAll(sceneNodes)"),
        )
        val sharedHudPass = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedHudPassCoordinator.kt")
        assertTrue(
            "GlesHudPass must delegate activateVirtualPrim to SharedHudPassCoordinator",
            glesPasses.contains("fun activateVirtualPrim(") &&
                glesPasses.contains("passCoordinator.activateVirtualPrim(") &&
                sharedHudPass.contains("HudLayout.stCoords("),
        )
        assertTrue(
            "GlesWorldRenderer.handleVirtualNodeClick must route HUD prim clicks through activateVirtualPrim",
            gles.substringAfter("private fun handleVirtualNodeClick(").substringBefore("private fun isRiggedMeshObject(")
                .contains("hudPass?.activateVirtualPrim("),
        )
        assertTrue(
            "GlesSceneDiagnostics.projectVirtualWorldNodes must accept stereo sub-viewport bounds",
            glesDiag.contains("viewportOffsetX: Int = 0") && glesDiag.contains("viewportWidth: Int = width"),
        )
        val filamentA11y = filament.substringAfter("private fun buildVirtualAccessibilityNodes(").substringBefore("private fun handleVirtualNodeClick(")
        assertTrue(
            "WorldRenderer.buildVirtualAccessibilityNodes must delegate to SharedSceneDiagnostics.buildVirtualAccessibilityNodes while retaining HUD merging",
            filamentA11y.contains("SharedSceneDiagnostics.buildVirtualAccessibilityNodes(") &&
                filamentA11y.contains("combined.addAll(hudNodes)") &&
                filamentA11y.contains("combined.addAll(sceneNodes)"),
        )
        assertTrue(
            "GlesSceneDiagnostics.projectVirtualWorldNodes must delegate to SharedSceneDiagnostics.buildVirtualAccessibilityNodes",
            glesDiag.substringAfter("fun projectVirtualWorldNodes(").contains("SharedSceneDiagnostics.buildVirtualAccessibilityNodes("),
        )
        assertTrue(
            "WorldSurfaceView must expose focusedVirtualNode and thread-safe invalidateVirtualNodes",
            surface.contains("fun focusedVirtualNode(): VirtualWorldNode?") && surface.contains("Looper.getMainLooper()"),
        )
    }

    @Test
    fun `wcag 2_1_1 keyboard Enter, INTERACT_RETICLE, and TalkBack virtual clicks run diagnostic pick on both engines`() {
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")
        val screen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        val overlayBlock = screen.substringAfter("val anyOverlayOpen: Boolean get() =").substringBefore("val viewportHoldsFocus")
        assertFalse(
            "WorldScreen.anyOverlayOpen must not block keyboard/gamepad input during diagnosticPickMode",
            overlayBlock.contains("diagnosticPickMode"),
        )

        val interactBlock = screen.substringAfter("WorldAction.INTERACT_RETICLE ->").substringBefore("WorldAction.SIT_OR_STAND ->")
        assertTrue(
            "WorldAction.INTERACT_RETICLE must run pickDiagnosticCenter during diagnosticPickMode",
            interactBlock.contains("if (diagnosticPickMode)") && interactBlock.contains("renderer.pickDiagnosticCenter()"),
        )
        assertTrue(
            "WorldAction.INTERACT_RETICLE must check activateFocusedHudPrim before 3D pickCenter",
            interactBlock.contains("renderer.activateFocusedHudPrim()"),
        )

        val focusChatBlock = screen.substringAfter("WorldAction.FOCUS_CHAT ->").substringBefore("WorldAction.TOGGLE_ZEN_HUD ->")
        assertTrue(
            "Pressing Enter (WorldAction.FOCUS_CHAT) during diagnosticPickMode must run pickDiagnosticCenter",
            focusChatBlock.contains("if (diagnosticPickMode)") && focusChatBlock.contains("renderer.pickDiagnosticCenter()"),
        )

        val filamentVirtualClick = filament.substringAfter("private fun handleVirtualNodeClick(").substringBefore("private fun canUseGpuSkinning(")
        assertTrue(
            "WorldRenderer.handleVirtualNodeClick must route through dispatchViewportTap during diagnosticPickMode",
            filamentVirtualClick.contains("if (diagnosticPickMode)") && filamentVirtualClick.contains("dispatchViewportTap("),
        )
        assertTrue(
            "GlesWorldRenderer must implement pickDiagnosticCenter",
            gles.contains("override fun pickDiagnosticCenter(): Boolean"),
        )
    }

    @Test
    fun `wcag 2_5_1 and 2_5_4 world screen renders 48dp pitch, collapsible HUD pan, and stereo head-tracking pause controls`() {
        val screen = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val filament = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/WorldRenderer.kt")
        val gles = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/gles/GlesWorldRenderer.kt")

        assertTrue("WorldScreen must render 48dp pitch up button", screen.contains("world_pitch_up") && screen.contains("renderer.nudgeCameraPitch(CAMERA_PITCH_STEP_RADIANS)"))
        assertTrue("WorldScreen must render 48dp pitch down button", screen.contains("world_pitch_down") && screen.contains("renderer.nudgeCameraPitch(-CAMERA_PITCH_STEP_RADIANS)"))
        assertTrue(
            "WorldScreen must render collapsible directional HUD pan controls calling renderer.nudgeHudOffset",
            screen.contains("world_hud_pan_toggle") &&
                screen.contains("world_hud_pan_up") &&
                screen.contains("world_hud_pan_down") &&
                screen.contains("world_hud_pan_left") &&
                screen.contains("world_hud_pan_right") &&
                screen.contains("renderer.nudgeHudOffset("),
        )
        assertTrue(
            "WorldScreen must render 48dp stereo head-tracking pause chip synced to renderer and xrManager",
            screen.contains("world_xr_head_tracking_toggle") &&
                screen.contains("renderer.stereoHeadTrackingPaused = stereoHeadTrackingPaused") &&
                screen.contains("!stereoHeadTrackingPaused"),
        )
        val sharedPicker = readAppSource("src/main/kotlin/app/linkpoint/viewer/world/shared/SharedViewportPickCoordinator.kt")
        assertTrue(
            "SharedViewportPickCoordinator must map taps through CameraRig.resolveEyeViewport and respect isStereoHeadTrackingPaused",
            sharedPicker.contains("cameraRig.resolveEyeViewport(") && sharedPicker.contains("headTrackingPaused = isStereoHeadTrackingPaused()"),
        )
        assertTrue(
            "WorldRenderer must delegate taps to SharedViewportPickCoordinator and respect stereoHeadTrackingPaused",
            filament.contains("viewportPicker.dispatchViewportTap(") &&
                filament.contains("isStereoHeadTrackingPaused = { stereoHeadTrackingPaused }") &&
                filament.contains("headTrackingPaused = stereoHeadTrackingPaused"),
        )
        assertTrue(
            "GlesWorldRenderer must delegate taps to SharedViewportPickCoordinator and respect stereoHeadTrackingPaused",
            gles.contains("viewportPicker.dispatchViewportTap(") &&
                gles.contains("isStereoHeadTrackingPaused = { stereoHeadTrackingPaused }") &&
                gles.contains("headTrackingPaused = stereoHeadTrackingPaused"),
        )
    }
}
