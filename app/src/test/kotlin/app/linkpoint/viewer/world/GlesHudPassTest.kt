package app.linkpoint.viewer.world

import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.viewer.world.gles.GlesHudDrawOps
import app.linkpoint.viewer.world.gles.GlesHudDrawPlanner
import app.linkpoint.viewer.world.gles.GlesHudFaceCandidate
import app.linkpoint.viewer.world.gles.GlesTexture
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GlesHudPassTest {
    private val identityMatrix = floatArrayOf(
        1f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        0f, 0f, 0f, 1f,
    )

    private fun faceApp(textureId: UUID, alpha: Float = 1f): FaceAppearance = FaceAppearance(
        textureId = textureId,
        color = floatArrayOf(1f, 1f, 1f, alpha),
        repeatU = 1f,
        repeatV = 1f,
        glow = 0f,
    )

    @Test
    fun invisibleAndTransparentSentinelTexturesAreSkippedInPreloadAndDrawWithoutBindingWhiteTexture() {
        val visibleTexId = UUID.randomUUID()
        val resolvedIds = ArrayList<UUID>()

        val invisibleApp = faceApp(AvatarTextureSlots.IMG_INVISIBLE)
        val transparentApp = faceApp(AvatarTextureSlots.IMG_TRANSPARENT)
        val visibleApp = faceApp(visibleTexId)

        assertNull(GlesHudDrawPlanner.preloadTextureId(invisibleApp))
        assertNull(GlesHudDrawPlanner.preloadTextureId(transparentApp))
        assertEquals(visibleTexId, GlesHudDrawPlanner.preloadTextureId(visibleApp))

        val whiteTextureId = 999
        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "invisible-click-catcher", invisibleApp),
                GlesHudFaceCandidate(0, 0.0f, identityMatrix, "transparent-click-catcher", transparentApp),
                GlesHudFaceCandidate(0, -0.01f, identityMatrix, "visible-button", visibleApp),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                resolvedIds += id
                if (id == visibleTexId) GlesTexture(glId = 42, hasAlpha = false, width = 64, height = 64) else null
            },
        )

        assertEquals(listOf(visibleTexId), resolvedIds)
        assertEquals(listOf("visible-button"), plan.opaque.map { it.mesh })
        assertTrue(plan.blended.isEmpty())
        assertFalse(plan.opaque.any { it.glTextureId == whiteTextureId })
    }

    @Test
    fun opaqueFacesDrawBeforeBlendedFacesWithDepthMaskDisabledAndStateRestored() {
        val opaqueTexId = UUID.randomUUID()
        val alphaTexId = UUID.randomUUID()
        val whiteTextureId = 77

        val plan = GlesHudDrawPlanner.plan(
            candidates = listOf(
                // Blended face in front layer (submitted first to verify opaque still runs first)
                GlesHudFaceCandidate(
                    orderIndex = 1,
                    viewZ = 0.02f,
                    modelMatrix = identityMatrix,
                    mesh = "front-alpha-overlay",
                    appearance = faceApp(alphaTexId),
                ),
                // Semi-transparent color face in back layer
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = 0.0f,
                    modelMatrix = identityMatrix,
                    mesh = "back-translucent-panel",
                    appearance = faceApp(opaqueTexId, alpha = 0.5f),
                ),
                // Opaque face in back layer
                GlesHudFaceCandidate(
                    orderIndex = 0,
                    viewZ = -0.01f,
                    modelMatrix = identityMatrix,
                    mesh = "back-opaque-panel",
                    appearance = faceApp(opaqueTexId),
                ),
            ),
            whiteTextureId = whiteTextureId,
            resolveTexture = { id ->
                when (id) {
                    opaqueTexId -> GlesTexture(glId = 10, hasAlpha = false, width = 64, height = 64)
                    alphaTexId -> GlesTexture(glId = 20, hasAlpha = true, width = 64, height = 64)
                    else -> null
                }
            },
        )

        assertEquals(listOf("back-opaque-panel"), plan.opaque.map { it.mesh })
        assertEquals(listOf("back-translucent-panel", "front-alpha-overlay"), plan.blended.map { it.mesh })

        val events = ArrayList<String>()
        var depthMask = true
        var blendEnabled = false
        val ops = object : GlesHudDrawOps {
            override fun clearDepthBuffer() {
                events += "clearDepth"
            }
            override fun enableDepthTest() {
                events += "enableDepthTest"
            }
            override fun disableCullFace() {
                events += "disableCullFace"
            }
            override fun depthMask(flag: Boolean) {
                depthMask = flag
                events += "depthMask($flag)"
            }
            override fun enableBlend() {
                blendEnabled = true
                events += "enableBlend"
            }
            override fun disableBlend() {
                blendEnabled = false
                events += "disableBlend"
            }
            override fun blendFuncSrcAlphaOneMinusSrcAlpha() {
                events += "blendFunc"
            }
            override fun bindTexture2d(glTextureId: Int) {
                events += "bindTex($glTextureId)"
            }
        }

        GlesHudDrawPlanner.execute(
            plan = plan,
            ops = ops,
            onPrepareProgram = { events += "prepareProgram" },
            onDrawCommand = { cmd ->
                ops.bindTexture2d(cmd.glTextureId)
                events += "draw(${cmd.mesh},depthMask=$depthMask,blend=$blendEnabled)"
            },
        )

        val opaqueDrawIdx = events.indexOf("draw(back-opaque-panel,depthMask=true,blend=false)")
        val backBlendedDrawIdx = events.indexOf("draw(back-translucent-panel,depthMask=false,blend=true)")
        val frontBlendedDrawIdx = events.indexOf("draw(front-alpha-overlay,depthMask=false,blend=true)")
        assertTrue("Opaque face must draw with depthMask=true and blend=false", opaqueDrawIdx >= 0)
        assertTrue("Back blended face must draw with depthMask=false and blend=true", backBlendedDrawIdx > opaqueDrawIdx)
        assertTrue("Front blended face must draw after back blended face", frontBlendedDrawIdx > backBlendedDrawIdx)

        // State must be restored before returning.
        assertTrue("glDepthMask(true) must be restored before returning", depthMask)
        assertFalse("GL_BLEND must be disabled before returning", blendEnabled)
        assertEquals(listOf("depthMask(true)", "disableBlend"), events.takeLast(2))
    }
}
