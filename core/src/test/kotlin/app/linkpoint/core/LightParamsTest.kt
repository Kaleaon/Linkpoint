package app.linkpoint.core

import app.linkpoint.core.mock.ObjectPackets
import app.linkpoint.core.mock.ObjectSpec
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.LightImageParams
import app.linkpoint.core.scene.LightParams
import app.linkpoint.core.scene.ObjectChange
import app.linkpoint.core.scene.ObjectDecoder
import app.linkpoint.core.scene.PARAMS_LIGHT
import app.linkpoint.core.scene.PARAMS_LIGHT_IMAGE
import app.linkpoint.core.scene.legacyDistanceAttenuation
import app.linkpoint.core.scene.lightSize
import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

/**
 * Punctual light parameters (design §6, E-3): the PARAMS_LIGHT (0x20) and
 * PARAMS_LIGHT_IMAGE (0x40) ExtraParams blocks, the legacy distance
 * attenuation, and the ObjectUpdate decode that carries them.
 */
class LightParamsTest {
    private fun lightPayload(
        r: Int,
        g: Int,
        b: Int,
        a: Int,
        radius: Float,
        cutoff: Float,
        falloff: Float,
    ): ByteArray = WireWriter()
        .u8(r).u8(g).u8(b).u8(a)
        .f32(radius).f32(cutoff).f32(falloff)
        .toByteArray()

    @Test fun paramTypeIs0x20() {
        // Pinned official viewer cf58687, indra/llprimitive/llprimitive.h:194
        // (anonymous enum in LLNetworkData, 1-indexed raw lines).
        assertEquals(0x20, PARAMS_LIGHT)
    }

    @Test fun imageParamTypeIs0x40() {
        // Same enum, llprimitive.h:198.
        assertEquals(0x40, PARAMS_LIGHT_IMAGE)
    }

    @Test fun parsesColourRadiusCutoffFalloffInOrder() {
        // Wire order is colour, radius, CUTOFF, falloff (llprimitive.cpp:3248-3263);
        // cutoff 45 before falloff 0.75 pins the order — swapped, they read back swapped.
        val p = LightParams.parse(lightPayload(255, 128, 64, 204, 10f, 45f, 0.75f))!!
        assertEquals(1f, p.colorR, 0.001f)
        assertEquals(128f / 255f, p.colorG, 0.001f)
        assertEquals(64f / 255f, p.colorB, 0.001f)
        assertEquals(204f / 255f, p.intensity, 0.001f)
        assertEquals(10f, p.radius, 0.001f)
        assertEquals(45f, p.cutoff, 0.001f)
        assertEquals(0.75f, p.falloff, 0.001f)
    }

    @Test fun shortPayloadReturnsNull() {
        assertNull(LightParams.parse(ByteArray(15)))
        assertNull(LightParams.parse(ByteArray(0)))
    }

    @Test fun defaultsAreViewerCtor() {
        // LLLightParams ctor (llprimitive.cpp:3230-3245): white, 1, 10, 0.75, 0.
        assertEquals(LightParams(1f, 1f, 1f, 1f, 10f, 0.75f, 0f), LightParams.DEFAULT)
    }

    @Test fun clampsOutOfRangeScalarsLikeTheSetters() {
        // unpack routes every scalar through its setter (llprimitive.cpp:3267-3300).
        val p = LightParams.parse(lightPayload(255, 255, 255, 255, 25f, 200f, 3f))!!
        assertEquals(20f, p.radius, 0.001f)
        assertEquals(180f, p.cutoff, 0.001f)
        assertEquals(2f, p.falloff, 0.001f)
        val q = LightParams.parse(lightPayload(0, 0, 0, 0, -1f, -5f, -0.5f))!!
        assertEquals(0f, q.radius, 0.001f)
        assertEquals(0f, q.cutoff, 0.001f)
        assertEquals(0f, q.falloff, 0.001f)
    }

    @Test fun encodeRoundTrips() {
        // Named args: the data-class order is radius, falloff, cutoff — the
        // wire order is radius, cutoff, falloff; positional 45f would land in
        // falloff and be clamped to MAX 2 on parse (the original failure).
        val p = LightParams(1f, 128f / 255f, 0f, 204f / 255f, radius = 10f, falloff = 0.75f, cutoff = 45f)
        assertEquals(16, p.encode().size)
        assertEquals(p, LightParams.parse(p.encode()))
    }

    @Test fun imageParsesTextureThenFovFocusAmbiance() {
        val tex = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val payload = WireWriter().uuid(tex).f32(1.2f).f32(-0.5f).f32(0.25f).toByteArray()
        val img = LightImageParams.parse(payload)!!
        assertEquals(tex, img.texture)
        assertEquals(1.2f, img.fov, 0.001f)
        assertEquals(-0.5f, img.focus, 0.001f)
        assertEquals(0.25f, img.ambiance, 0.001f)
        assertTrue(img.isSpotlight)
    }

    @Test fun imageWithNullTextureIsNotASpot() {
        val img = LightImageParams.parse(
            WireWriter().uuid(UUID(0, 0)).f32(1f).f32(0f).f32(0f).toByteArray(),
        )!!
        assertFalse(img.isSpotlight)
    }

    @Test fun imageShortPayloadReturnsNull() {
        assertNull(LightImageParams.parse(ByteArray(27)))
    }

    @Test fun imageDefaultsAreViewerCtor() {
        // LLLightImageParams ctor (llprimitive.cpp:4108-4116): fov π/2, focus 0, ambiance 0.
        assertEquals(Math.PI.toFloat() / 2f, LightImageParams.DEFAULT.fov, 0.001f)
        assertEquals(0f, LightImageParams.DEFAULT.focus, 0.001f)
        assertEquals(0f, LightImageParams.DEFAULT.ambiance, 0.001f)
    }

    @Test fun imageEncodeRoundTrips() {
        val tex = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")
        val img = LightImageParams(tex, 1.2f, -0.5f, 0.25f)
        assertEquals(28, img.encode().size)
        assertEquals(img, LightImageParams.parse(img.encode()))
    }

    @Test fun legacyDistanceAttenuationMatchesTheShader() {
        // calcLegacyDistanceAttenuation (deferredUtil.glsl:173): 1 - clamp((d+f)/(1+f)),
        // squared, x2. At distance 0 with no falloff the light is at full strength x2.
        assertEquals(2f, legacyDistanceAttenuation(0f, 0f), 0.001f)
        assertEquals(0.5f, legacyDistanceAttenuation(0.5f, 0f), 0.001f)
        assertEquals(0f, legacyDistanceAttenuation(1f, 0f), 0.001f)
        assertEquals(0f, legacyDistanceAttenuation(2f, 0f), 0.001f)
        assertEquals(0.653f, legacyDistanceAttenuation(0f, 0.75f), 0.001f)
        assertEquals(0.5f, legacyDistanceAttenuation(0.25f, 0.5f), 0.001f)
    }

    @Test fun lightSizeScalesOnlyWhenDeferred() {
        // Deferred size = radius x 1.5; forward path size = radius.
        assertEquals(15f, lightSize(10f, true), 0.001f)
        assertEquals(10f, lightSize(10f, false), 0.001f)
    }

    @Test fun fullAndCompressedUpdatesCarryLightParams() {
        val tex = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val spec = ObjectSpec(
            87,
            fullId = UUID(5, 87),
            position = app.linkpoint.core.scene.Vec3(10f, 20f, 30f),
            light = LightParams(1f, 128f / 255f, 0f, 204f / 255f, radius = 10f, falloff = 0.75f, cutoff = 45f),
            lightImage = LightImageParams(tex, 1.2f, -0.5f, 0.25f),
        )
        for ((id, body) in listOf(Msg.ObjectUpdate to ObjectPackets.full(spec), Msg.ObjectUpdateCompressed to ObjectPackets.compressed(spec))) {
            val o = (ObjectDecoder.decode(id, body).single() as ObjectChange.Full).obj
            assertTrue(o.isLight)
            assertTrue(o.isSpotlight)
            assertEquals(1f, o.light!!.colorR, 0.001f)
            assertEquals(128f / 255f, o.light.colorG, 0.001f)
            assertEquals(204f / 255f, o.light.intensity, 0.001f)
            assertEquals(10f, o.light.radius, 0.001f)
            assertEquals(45f, o.light.cutoff, 0.001f)
            assertEquals(0.75f, o.light.falloff, 0.001f)
            assertEquals(tex, o.lightImage!!.texture)
            assertEquals(1.2f, o.lightImage.fov, 0.001f)
        }
    }

    @Test fun objectsWithoutTheBlockHaveNoLight() {
        val spec = ObjectSpec(88, fullId = UUID(5, 88), position = app.linkpoint.core.scene.Vec3(0f, 0f, 0f))
        val o = (ObjectDecoder.decode(Msg.ObjectUpdate, ObjectPackets.full(spec)).single() as ObjectChange.Full).obj
        assertNull(o.light)
        assertNull(o.lightImage)
        assertFalse(o.isLight)
        assertFalse(o.isSpotlight)
    }
}
