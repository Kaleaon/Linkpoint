package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LegacyAlphaMode
import app.linkpoint.core.scene.LegacyMaterial
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.ResolvedPbr
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.viewer.world.gles.GlesDrawItem
import app.linkpoint.viewer.world.gles.GlesDrawListPlanner
import app.linkpoint.viewer.world.gles.GlesPbrColorSpace
import app.linkpoint.viewer.world.gles.GlesShaderCatalog
import app.linkpoint.viewer.world.gles.GlesShaderProgramId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-Kotlin behavioral tests for Linkpoint's unified linear PBR color pipeline in OpenGL ES:
 * - CPU draw-item color resolution ([GlesPbrColorSpace.resolveDrawColor]) matching [LitMaterial.resolveLitColor]
 * - ES 2.0 vs ES 3.0 uniform upload encoding ([GlesPbrColorSpace.resolveColorUniform], [GlesPbrColorSpace.resolveEmissiveUniform])
 * - Fullbright PBR/emissive program routing and diagnostic shader-path label parity
 */
class GlesPbrColorSpaceTest {
    private fun faceApp(
        r: Float = 1f,
        g: Float = 1f,
        b: Float = 1f,
        a: Float = 1f,
        fullbright: Boolean = false,
    ): FaceAppearance = FaceAppearance(
        textureId = UUID(0, 0),
        color = floatArrayOf(r, g, b, a),
        repeatU = 1f,
        repeatV = 1f,
        glow = 0f,
        fullbright = fullbright,
    )

    private fun drawItem(
        r: Float = 1f,
        g: Float = 1f,
        b: Float = 1f,
        a: Float = 1f,
        isPbr: Boolean = false,
        fullbright: Boolean = false,
        isRigged: Boolean = false,
        boneMatrices: FloatArray? = null,
        emissiveR: Float = 0f,
        emissiveG: Float = 0f,
        emissiveB: Float = 0f,
        hasEmissiveMap: Boolean = false,
        baseKhr: TextureTransform? = null,
        legacySpecularMode: Boolean = false,
        emissiveMask: Boolean = false,
    ): GlesDrawItem<String> = GlesDrawItem(
        localId = 1L,
        mesh = "mesh",
        modelMatrix = FloatArray(16),
        textureGlId = 1,
        colorR = r,
        colorG = g,
        colorB = b,
        colorA = a,
        fullbright = fullbright,
        isRigged = isRigged,
        boneMatrices = boneMatrices,
        boneCount = if (boneMatrices != null) 1 else 0,
        isPbr = isPbr,
        emissiveR = emissiveR,
        emissiveG = emissiveG,
        emissiveB = emissiveB,
        hasEmissiveMap = hasEmissiveMap,
        baseKhr = baseKhr,
        legacySpecularMode = legacySpecularMode,
        emissiveMask = emissiveMask,
    )

    @Test
    fun pbrDrawColorMatchesLitMaterialResolveLitColorAndPreservesLinearAlpha() {
        val app = faceApp(r = 0.8f, g = 0.5f, b = 0.25f, a = 0.7f)
        val pbr =
            ResolvedPbr.resolve(
                base = null,
                override =
                MaterialOverride(
                    baseColor = floatArrayOf(0.5f, 0.4f, 0.9f, 0.6f),
                    alphaMode = AlphaMode.BLEND,
                ),
            )

        val expected = LitMaterial.resolveLitColor(app, pbr)
        val actual = GlesPbrColorSpace.resolveDrawColor(app = app, pbr = pbr, isJelly = false)

        assertEquals(expected[0], actual[0], 1e-6f)
        assertEquals(expected[1], actual[1], 1e-6f)
        assertEquals(expected[2], actual[2], 1e-6f)
        assertEquals(expected[3], actual[3], 1e-6f)
        assertEquals(0.42f, actual[3], 1e-6f)
    }

    @Test
    fun pbrDrawColorWithoutFaceAppearanceUsesLinearBaseColorFactor() {
        val pbr =
            ResolvedPbr.resolve(
                base = null,
                override = MaterialOverride(baseColor = floatArrayOf(0.5f, 0.5f, 0.5f, 0.8f)),
            )

        val actual = GlesPbrColorSpace.resolveDrawColor(app = null, pbr = pbr, isJelly = false)

        assertEquals(0.5f, actual[0], 1e-6f)
        assertEquals(0.5f, actual[1], 1e-6f)
        assertEquals(0.5f, actual[2], 1e-6f)
        assertEquals(0.8f, actual[3], 1e-6f)
    }

    @Test
    fun nonPbrAndJellyDrawColorsStayInDisplaySrgbSpace() {
        val app = faceApp(r = 0.5f, g = 0.25f, b = 0.75f, a = 0.6f)

        val nonPbr = GlesPbrColorSpace.resolveDrawColor(app = app, pbr = null, isJelly = false)
        assertEquals(0.5f, nonPbr[0], 1e-6f)
        assertEquals(0.25f, nonPbr[1], 1e-6f)
        assertEquals(0.75f, nonPbr[2], 1e-6f)
        assertEquals(0.6f, nonPbr[3], 1e-6f)

        val pbr = ResolvedPbr.resolve(null, MaterialOverride(baseColor = floatArrayOf(0.5f, 0.5f, 0.5f, 1f)))
        val jelly = GlesPbrColorSpace.resolveDrawColor(app = app, pbr = pbr, isJelly = true)
        assertEquals(0.55f, jelly[0], 1e-6f)
        assertEquals(0.62f, jelly[1], 1e-6f)
        assertEquals(0.72f, jelly[2], 1e-6f)
    }

    @Test
    fun es2UniformPreparationEncodesLinearPbrColorAndEmissiveWhileLeavingNonPbrAndAlphaUnchanged() {
        val pbrItem =
            drawItem(
                r = 0.5f,
                g = 0.2f,
                b = 0.002f,
                a = 0.4f,
                isPbr = true,
                emissiveR = 0.2f,
                emissiveG = 0.0f,
                emissiveB = 0.5f,
            )
        val nonPbrItem =
            drawItem(
                r = 0.5f,
                g = 0.25f,
                b = 0.75f,
                a = 0.4f,
                isPbr = false,
                emissiveR = 0f,
                emissiveG = 0f,
                emissiveB = 0f,
            )

        val colorBuf = FloatArray(4)
        val emissiveBuf = FloatArray(3)

        // ES 3.0 passes linear PBR uniforms through verbatim.
        GlesPbrColorSpace.resolveColorUniform(pbrItem, isEs3Shader = true, outRgba = colorBuf)
        assertEquals(0.5f, colorBuf[0], 1e-6f)
        assertEquals(0.2f, colorBuf[1], 1e-6f)
        assertEquals(0.002f, colorBuf[2], 1e-6f)
        assertEquals(0.4f, colorBuf[3], 1e-6f)

        GlesPbrColorSpace.resolveEmissiveUniform(pbrItem, isEs3Shader = true, outRgb = emissiveBuf)
        assertEquals(0.2f, emissiveBuf[0], 1e-6f)
        assertEquals(0.0f, emissiveBuf[1], 1e-6f)
        assertEquals(0.5f, emissiveBuf[2], 1e-6f)

        // ES 2.0 encodes linear PBR uColor RGB and non-zero uEmissiveFactor RGB to display sRGB.
        GlesPbrColorSpace.resolveColorUniform(pbrItem, isEs3Shader = false, outRgba = colorBuf)
        assertEquals(DynamicSH.linearToSrgb(0.5).toFloat(), colorBuf[0], 1e-6f)
        assertEquals(DynamicSH.linearToSrgb(0.2).toFloat(), colorBuf[1], 1e-6f)
        assertEquals(DynamicSH.linearToSrgb(0.002).toFloat(), colorBuf[2], 1e-6f)
        assertEquals(0.4f, colorBuf[3], 1e-6f)

        GlesPbrColorSpace.resolveEmissiveUniform(pbrItem, isEs3Shader = false, outRgb = emissiveBuf)
        assertEquals(DynamicSH.linearToSrgb(0.2).toFloat(), emissiveBuf[0], 1e-6f)
        assertEquals(0.0f, emissiveBuf[1], 1e-6f)
        assertEquals(DynamicSH.linearToSrgb(0.5).toFloat(), emissiveBuf[2], 1e-6f)

        // Non-PBR items keep display-sRGB uColor unchanged on ES 2.0.
        GlesPbrColorSpace.resolveColorUniform(nonPbrItem, isEs3Shader = false, outRgba = colorBuf)
        assertEquals(0.5f, colorBuf[0], 1e-6f)
        assertEquals(0.25f, colorBuf[1], 1e-6f)
        assertEquals(0.75f, colorBuf[2], 1e-6f)
        assertEquals(0.4f, colorBuf[3], 1e-6f)

        GlesPbrColorSpace.resolveEmissiveUniform(nonPbrItem, isEs3Shader = false, outRgb = emissiveBuf)
        assertEquals(0f, emissiveBuf[0], 1e-6f)
        assertEquals(0f, emissiveBuf[1], 1e-6f)
        assertEquals(0f, emissiveBuf[2], 1e-6f)
    }

    @Test
    fun shaderPathLabelMatchesResolveProgramIdForFullbrightPbrEmissiveAndUnlitItems() {
        val fullbrightPbr = drawItem(isPbr = true, fullbright = true)
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(fullbrightPbr))
        assertEquals("gles_prim_pbr", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightPbr))

        val fullbrightEmissiveNonPbr = drawItem(isPbr = false, fullbright = true, emissiveR = 0.2f)
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(fullbrightEmissiveNonPbr))
        assertEquals("gles_prim_lit", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightEmissiveNonPbr))

        val fullbrightKhrNonPbr =
            drawItem(
                isPbr = false,
                fullbright = true,
                baseKhr = TextureTransform(offsetU = 0.1f),
            )
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(fullbrightKhrNonPbr))
        assertEquals("gles_prim_lit", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightKhrNonPbr))

        val fullbrightRiggedPbr =
            drawItem(
                isPbr = true,
                fullbright = true,
                isRigged = true,
                boneMatrices = FloatArray(16),
            )
        assertEquals(GlesShaderProgramId.RIGGED_MESH, GlesDrawListPlanner.resolveProgramId(fullbrightRiggedPbr))
        assertEquals("gles_rigged_mesh", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightRiggedPbr))

        val fullbrightPlainNonPbr = drawItem(isPbr = false, fullbright = true)
        assertEquals(GlesShaderProgramId.PRIM_UNLIT, GlesDrawListPlanner.resolveProgramId(fullbrightPlainNonPbr))
        assertEquals("gles_prim_unlit", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightPlainNonPbr))

        val fullbrightEmissiveMask = drawItem(isPbr = false, fullbright = true, emissiveMask = true)
        assertEquals(GlesShaderProgramId.PRIM_LIT, GlesDrawListPlanner.resolveProgramId(fullbrightEmissiveMask))
        assertEquals("gles_prim_lit", GlesDrawListPlanner.resolveShaderPathLabel(fullbrightEmissiveMask))
    }

    @Test
    fun legacyMaterialDrawColorUsesLinearSpaceWhileJellyAndPlainStaySrgb() {
        val app = faceApp(r = 0.6f, g = 0.4f, b = 0.2f, a = 0.85f)
        val legacy = LegacyMaterial(diffuseAlphaMode = LegacyAlphaMode.EMISSIVE, specExp = 128)
        val expectedLinear = LitMaterial.resolveLitColor(app, legacy.toDielectricPbr())

        val actualLegacy =
            GlesPbrColorSpace.resolveDrawColor(
                app = app,
                pbr = null,
                isJelly = false,
                legacyMaterial = legacy,
            )
        assertEquals(expectedLinear[0], actualLegacy[0], 1e-6f)
        assertEquals(expectedLinear[1], actualLegacy[1], 1e-6f)
        assertEquals(expectedLinear[2], actualLegacy[2], 1e-6f)
        assertEquals(0.85f, actualLegacy[3], 1e-6f)

        val jellyLegacy =
            GlesPbrColorSpace.resolveDrawColor(
                app = app,
                pbr = null,
                isJelly = true,
                legacyMaterial = legacy,
            )
        assertEquals(0.55f, jellyLegacy[0], 1e-6f)
        assertEquals(0.62f, jellyLegacy[1], 1e-6f)
        assertEquals(0.72f, jellyLegacy[2], 1e-6f)

        val legacyItem =
            drawItem(
                r = actualLegacy[0],
                g = actualLegacy[1],
                b = actualLegacy[2],
                a = actualLegacy[3],
                isPbr = false,
                legacySpecularMode = true,
            )
        val outEs3 = FloatArray(4)
        val outEs2 = FloatArray(4)
        GlesPbrColorSpace.resolveColorUniform(legacyItem, isEs3Shader = true, outRgba = outEs3)
        assertEquals(actualLegacy[0], outEs3[0], 1e-6f)
        assertEquals(actualLegacy[1], outEs3[1], 1e-6f)
        assertEquals(actualLegacy[2], outEs3[2], 1e-6f)

        GlesPbrColorSpace.resolveColorUniform(legacyItem, isEs3Shader = false, outRgba = outEs2)
        assertEquals(0.6f, outEs2[0], 1e-4f)
        assertEquals(0.4f, outEs2[1], 1e-4f)
        assertEquals(0.2f, outEs2[2], 1e-4f)
        assertEquals(0.85f, outEs2[3], 1e-6f)
    }

    @Test
    fun es3LitShadersKeepLinearHdrOffscreenAndToneMapBeforeLinearToSrgbOnDirectPath() {
        for (id in listOf(GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH)) {
            val es3Fs = GlesShaderCatalog.shaderPair(id, useEs3 = true).fragmentSource
            assertFalse(
                "${id.name} ES3 PBR branch must not call linearToSrgb before fog/tone-map",
                es3Fs.contains("lit = linearToSrgb(litLin);"),
            )
            assertTrue(
                "${id.name} ES3 non-PBR branch must decode sRGB texture and color to linear",
                es3Fs.contains("base.rgb = srgbToLinear(tex.rgb) * srgbToLinear(uColor.rgb);"),
            )
            assertTrue(
                "${id.name} ES3 must apply acesFilm in linear space before linearToSrgb on direct path",
                es3Fs.contains("if (uToneMapEnabled > 0.5) outCol = linearToSrgb(acesFilm(outCol));"),
            )
            val fogMixIdx = es3Fs.indexOf("outCol = mix(lit, fogTint")
            val toneMapIdx = es3Fs.indexOf("linearToSrgb(acesFilm(outCol))")
            assertTrue("${id.name} ES3 must mix linear fog before direct tone-map + sRGB encode", fogMixIdx in 1 until toneMapIdx)

            val es2Fs = GlesShaderCatalog.shaderPair(id, useEs3 = false).fragmentSource
            assertFalse("${id.name} ES2 must remain display-sRGB without linearToSrgb", es2Fs.contains("linearToSrgb("))
            assertTrue("${id.name} ES2 must preserve direct acesFilm tail", es2Fs.contains("if (uToneMapEnabled > 0.5) outCol = acesFilm(outCol);"))
        }
    }

    @Test
    fun es3SceneShadersDecodeSrgbInputsAndGateLinearOutputWhileEs2StaysDisplaySrgb() {
        val unlitEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_UNLIT, useEs3 = true).fragmentSource
        assertTrue(unlitEs3.contains("vec3 baseLin = srgbToLinear(tex.rgb) * srgbToLinear(uColor.rgb);"))
        assertTrue(unlitEs3.contains("if (uToneMapEnabled > 0.5) col = linearToSrgb(acesFilm(col));"))
        val unlitEs2 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PRIM_UNLIT, useEs3 = false).fragmentSource
        assertFalse(unlitEs2.contains("srgbToLinear("))
        assertFalse(unlitEs2.contains("linearToSrgb("))

        val terrainEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.TERRAIN, useEs3 = true).fragmentSource
        assertTrue(terrainEs3.contains("uniform float uLinearOutput;"))
        assertTrue(terrainEs3.contains("vec3 albedoLin = srgbToLinear(albedo);"))
        assertTrue(terrainEs3.contains("if (uLinearOutput < 0.5) finalCol = linearToSrgb(acesFilm(finalCol));"))

        val waterEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WATER, useEs3 = true).fragmentSource
        assertTrue(waterEs3.contains("uniform float uLinearOutput;"))
        assertTrue(waterEs3.contains("vec3 fogLin = srgbToLinear(uFogColor);"))
        assertTrue(waterEs3.contains("if (uLinearOutput < 0.5) waterCol = linearToSrgb(acesFilm(waterCol));"))

        val particleEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.PARTICLE, useEs3 = true).fragmentSource
        assertTrue(particleEs3.contains("uniform float uLinearOutput;"))
        assertTrue(particleEs3.contains("if (uLinearOutput > 0.5) outCol.rgb = srgbToLinear(tex.rgb) * srgbToLinear(vColor.rgb);"))

        val skyEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.SKY, useEs3 = true).fragmentSource
        assertTrue(skyEs3.contains("uniform float uLinearOutput;"))
        assertTrue(skyEs3.contains("srgbToLinear(uCloudTint.rgb)"))

        val precipEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.WEATHER_PRECIP, useEs3 = true).fragmentSource
        assertTrue(precipEs3.contains("uniform float uLinearOutput;"))
        assertTrue(precipEs3.contains("srgbToLinear(uTint)"))

        val godRaysEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.GOD_RAYS, useEs3 = true).fragmentSource
        assertTrue(godRaysEs3.contains("uniform float uLinearOutput;"))
        assertTrue(godRaysEs3.contains("srgbToLinear(uRayColor)"))

        val silhouetteEs3 = GlesShaderCatalog.shaderPair(GlesShaderProgramId.AVATAR_SILHOUETTE, useEs3 = true).fragmentSource
        assertTrue(silhouetteEs3.contains("uniform float uLinearOutput;"))
        assertTrue(silhouetteEs3.contains("srgbToLinear(uFillColor.rgb)"))
        assertTrue(silhouetteEs3.contains("srgbToLinear(uSilhouetteColor.rgb)"))

        for (id in listOf(
            GlesShaderProgramId.SKY,
            GlesShaderProgramId.TERRAIN,
            GlesShaderProgramId.WATER,
            GlesShaderProgramId.PARTICLE,
            GlesShaderProgramId.WEATHER_PRECIP,
            GlesShaderProgramId.GOD_RAYS,
            GlesShaderProgramId.AVATAR_SILHOUETTE,
        )) {
            val es2Fs = GlesShaderCatalog.shaderPair(id, useEs3 = false).fragmentSource
            assertFalse("${id.name} ES2 must not declare uLinearOutput", es2Fs.contains("uLinearOutput"))
        }
    }
}
