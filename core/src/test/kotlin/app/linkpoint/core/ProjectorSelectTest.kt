package app.linkpoint.core

import app.linkpoint.core.scene.FilamentLightSpec
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.ProjectorCandidate
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.selectBoundProjector
import java.util.UUID
import kotlin.math.PI
import org.junit.Assert.*
import org.junit.Test

/**
 * The bound-projector selection (design §6, E-3 material pass; session 246):
 * the FIRST textured spot in selection (closest-first) order whose projection
 * texture is resident. A forward material carries one projector, so only the
 * nearest textured spot gets the texture-modulated `postLighting` term; the
 * others keep their Filament spot entities (plain cone). Hand-built specs —
 * not from the trunk's own selection code, so a wrong rule fails.
 */
class ProjectorSelectTest {

    private val texA = UUID(0xAAAA0000L, 1L)
    private val texB = UUID(0xBBBB0000L, 2L)

    private fun spec(localId: Long, isSpot: Boolean, texture: UUID?) = FilamentLightSpec(
        localId = localId,
        isSpot = isSpot,
        position = Vec3(0f, 0f, 0f),
        direction = if (isSpot) Vec3(0f, 0f, -1f) else null,
        colorR = 1f, colorG = 1f, colorB = 1f,
        colorA = 1f,
        intensityCandela = 10f,
        falloff = 15f,
        lightFalloff = 0.375f,
        radius = 10f,
        spotInner = 0.7853982f,
        spotOuter = 0.7853982f,
        projectionTexture = texture,
    )

    private fun image(texture: UUID) = LightImageParams(texture, (PI / 2).toFloat(), 2f, 0.25f)

    private fun candidate(localId: Long, isSpot: Boolean, texture: UUID?) =
        ProjectorCandidate(spec(localId, isSpot, texture), image(texture ?: UUID(0, 0)), Quat.IDENTITY, Vec3(2f, 4f, 6f))

    @Test fun `first resident textured spot wins`() {
        val out = selectBoundProjector(
            listOf(candidate(1L, true, texA), candidate(2L, true, texB)),
        ) { if (it == texA) 256 else 128 }
        assertNotNull(out)
        assertEquals(1L, out!!.localId)
        assertEquals(texA, out.texture)
        // projLod = log2(256) = 8 for the first spot's width, not the second's.
        assertEquals(8f, out.projLod, 1e-5f)
    }

    @Test fun `non resident first spot is skipped`() {
        val out = selectBoundProjector(
            listOf(candidate(1L, true, texA), candidate(2L, true, texB)),
        ) { if (it == texB) 128 else null }
        assertNotNull(out)
        assertEquals(2L, out!!.localId)
        assertEquals(texB, out.texture)
        assertEquals(7f, out.projLod, 1e-5f)
    }

    @Test fun `point lights and textureless spots are skipped`() {
        val out = selectBoundProjector(
            listOf(
                candidate(1L, false, null),
                candidate(2L, true, null),
                candidate(3L, true, texB),
            ),
        ) { 64 }
        assertNotNull(out)
        assertEquals(3L, out!!.localId)
        assertEquals(6f, out.projLod, 1e-5f)
    }

    @Test fun `no resident texture means no projector`() {
        assertNull(selectBoundProjector(listOf(candidate(1L, true, texA))) { null })
        assertNull(selectBoundProjector(listOf(candidate(1L, true, texA), candidate(2L, true, texB))) { null })
    }

    @Test fun `empty list means no projector`() {
        assertNull(selectBoundProjector(emptyList()) { 256 })
    }

    @Test fun `resolved projector carries the viewer frustum`() {
        // Identity rotation, scale (2,4,6), fov π/2: the s244 identity case —
        // origin (0,0,−1), axis (0,0,−1), near 2, range radius×1.5 − scaleZ = 9.
        val out = selectBoundProjector(listOf(candidate(1L, true, texA))) { 256 }
        assertNotNull(out)
        assertEquals(0f, out!!.origin.x, 1e-5f)
        assertEquals(0f, out.origin.y, 1e-5f)
        assertEquals(-1f, out.origin.z, 1e-5f)
        assertEquals(0f, out.axis.x, 1e-5f)
        assertEquals(0f, out.axis.y, 1e-5f)
        assertEquals(-1f, out.axis.z, 1e-5f)
        assertEquals(2f, out.near, 1e-5f)
        assertEquals(9f, out.range, 1e-5f)
        assertEquals(15f, out.size, 1e-5f)
        assertEquals(2f, out.focus, 1e-5f)
        assertEquals(0.25f, out.ambiance, 1e-5f)
    }
}
