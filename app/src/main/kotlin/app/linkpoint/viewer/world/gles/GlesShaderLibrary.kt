package app.linkpoint.viewer.world.gles

import android.opengl.GLES20
import android.opengl.GLES30
import android.os.SystemClock
import app.linkpoint.core.diagnostics.MaterialCompileRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Identifier for each shader program in Linkpoint's Lumiya-inspired OpenGL ES pipeline. */
enum class GlesShaderProgramId(
    val programName: String,
) {
    SKY("gles_sky"),
    TERRAIN("gles_terrain"),
    PRIM_LIT("gles_prim_lit"),
    PRIM_UNLIT("gles_prim_unlit"),
    RIGGED_MESH("gles_rigged_mesh"),
    WATER("gles_water"),
    PARTICLE("gles_particle"),
    HUD("gles_hud"),
    GOD_RAYS("gles_god_rays"),
    POST_BLOOM("gles_post_bloom"),
    SHADOW_DEPTH("gles_shadow_depth"),
    SHADOW_RIGGED("gles_shadow_rigged"),
    SHADOW_DEPTH_MASKED("gles_shadow_depth_masked"),
    SHADOW_RIGGED_MASKED("gles_shadow_rigged_masked"),
    WEATHER_PRECIP("gles_weather_precip"),
}

/** One compiled shader source pair targeting either OpenGL ES 3.0 or OpenGL ES 2.0. */
data class GlesShaderPair(
    val glslVersionLabel: String,
    val vertexSource: String,
    val fragmentSource: String,
)

/**
 * Pure-Kotlin catalog of all paired GLSL ES 3.0 (`#version 300 es`) and GLSL ES 2.0 (`#version 100`)
 * shaders used by Linkpoint's OpenGL ES viewer engine.
 *
 * Kept pure-JVM (no Android GL calls) so shader source invariants can be validated in unit tests.
 */
object GlesShaderCatalog {
    const val MAX_POINT_LIGHTS: Int = 8
    const val MAX_GPU_BONES_ES3: Int = 56
    const val MAX_GPU_BONES_ES2: Int = 24

    // Canonical vertex attribute locations bound prior to linking so a single VAO works across programs.
    const val ATTR_POSITION: Int = 0
    const val ATTR_NORMAL: Int = 1
    const val ATTR_COLOR: Int = 1
    const val ATTR_SEED: Int = 1
    const val ATTR_UV: Int = 2
    const val ATTR_JOINTS: Int = 3
    const val ATTR_WEIGHTS: Int = 4

    // Uniform Buffer Object binding points for ES 3.0.
    const val UBO_FRAME_BINDING: Int = 0
    const val UBO_BONE_BINDING: Int = 1
    const val FRAME_UBO_FLOATS: Int = 108 // 27 * 4 floats (432 bytes, std140 mat4/vec4 aligned)

    fun canonicalAttribLocation(name: String): Int = when (name) {
        "aPosition" -> ATTR_POSITION
        "aNormal" -> ATTR_NORMAL
        "aColor" -> ATTR_COLOR
        "aSeed" -> ATTR_SEED
        "aUv" -> ATTR_UV
        "aJoints" -> ATTR_JOINTS
        "aWeights" -> ATTR_WEIGHTS
        else -> -1
    }

    private class GlslDialect(private val isEs3: Boolean) {
        val label: String = if (isEs3) "gles30" else "gles20"
        val header: String = if (isEs3) "#version 300 es" else "#version 100"
        val attr: String = if (isEs3) "in" else "attribute"
        val vOut: String = if (isEs3) "out" else "varying"
        val vIn: String = if (isEs3) "in" else "varying"
        val texFn: String = if (isEs3) "texture" else "texture2D"
        val outDecl: String = if (isEs3) "out vec4 fragColor;" else ""
        val outAssign: String = if (isEs3) "fragColor" else "gl_FragColor"
        val highp: String = if (isEs3) "highp" else "HIGHP"

        fun fragPrecisionPreamble(indent: String): String = if (isEs3) {
            "precision mediump float;"
        } else {
            indentBlock(
                """
                #ifdef GL_FRAGMENT_PRECISION_HIGH
                #define HIGHP highp
                #else
                #define HIGHP mediump
                #endif
                precision mediump float;
                """,
                indent,
            )
        }
    }

    private fun indentBlock(
        block: String,
        indent: String,
    ): String = block.trimIndent().prependIndent(indent).trimStart()

    private fun frameUniformsBlock(indent: String): String = indentBlock(
        """
            layout(std140) uniform FrameUniforms {
                highp mat4 uViewProj;
                highp vec4 uFogColorWater;
                highp vec4 uFogParams;
                highp vec4 uFogInscatterPad;
                highp vec4 uCameraPosCount;
                highp vec4 uLightDirPad;
                highp vec4 uLightColorPad;
                highp vec4 uAmbientColorPad;
                highp vec4 uLightPosRange[$MAX_POINT_LIGHTS];
                highp vec4 uLightColorInt[$MAX_POINT_LIGHTS];
            };
            #define uFogColor uFogColorWater.xyz
            #define uWaterHeight uFogColorWater.w
            #define uFogDensity uFogParams.x
            #define uFogHeightFalloff uFogParams.y
            #define uBloomStrength uFogParams.z
            #define uToneMapEnabled uFogParams.w
            #define uFogInscatterColor uFogInscatterPad.xyz
            #define uCameraPos uCameraPosCount.xyz
            #define uLightCount int(uCameraPosCount.w + 0.5)
            #define uLightDir uLightDirPad.xyz
            #define uLightColor uLightColorPad.xyz
            #define uAmbientColor uAmbientColorPad.xyz
            """,
        indent,
    )

    private fun uvTransformSnippet(indent: String): String = indentBlock(
        """
            vec2 centered = aUv - vec2(0.5);
            vec2 rotated = vec2(
                centered.x * uUvRot.x - centered.y * uUvRot.y,
                centered.x * uUvRot.y + centered.y * uUvRot.x
            );
            vUv = rotated * uUvTransform.xy + vec2(0.5) + uUvTransform.zw;
            """,
        indent,
    )

    private fun acesFilmSnippet(indent: String): String = indentBlock(
        """
            vec3 acesFilm(vec3 x) {
                return clamp((x * (2.51 * x + 0.03)) / (x * (2.43 * x + 0.59) + 0.14), 0.0, 1.0);
            }
            """,
        indent,
    )

    private fun srgbToLinearSnippet(indent: String): String = indentBlock(
        """
            vec3 srgbToLinear(vec3 c) {
                vec3 safeC = max(c, vec3(0.0));
                vec3 low = safeC / vec3(12.92);
                vec3 high = pow((safeC + vec3(0.055)) / vec3(1.055), vec3(2.4));
                return mix(high, low, step(safeC, vec3(0.04045)));
            }
            """,
        indent,
    )

    private fun linearToSrgbSnippet(indent: String): String = indentBlock(
        """
            vec3 linearToSrgb(vec3 c) {
                vec3 clamped = max(c, vec3(0.0));
                vec3 low = clamped * vec3(12.92);
                vec3 high = vec3(1.055) * pow(max(clamped, vec3(1e-6)), vec3(1.0 / 2.4)) - vec3(0.055);
                return mix(high, low, step(clamped, vec3(0.0031308)));
            }
            """,
        indent,
    )

    private fun transformNormalSnippet(indent: String): String = indentBlock(
        """
            vec3 transformNormal(mat4 m, vec3 normal) {
                vec3 x = m[0].xyz;
                vec3 y = m[1].xyz;
                vec3 z = m[2].xyz;
                vec3 rawNrm = cross(y, z) * normal.x + cross(z, x) * normal.y + cross(x, y) * normal.z;
                float transformedLength = length(rawNrm);
                return transformedLength > 1e-5 ? (rawNrm / transformedLength) : vec3(0.0, 0.0, 1.0);
            }
            """,
        indent,
    )

    private fun skinningSnippet(
        maxBones: Int,
        indent: String,
    ): String = indentBlock(
        """
            int j0 = int(clamp(aJoints.x + 0.5, 0.0, ${maxBones - 1}.0));
            int j1 = int(clamp(aJoints.y + 0.5, 0.0, ${maxBones - 1}.0));
            int j2 = int(clamp(aJoints.z + 0.5, 0.0, ${maxBones - 1}.0));
            int j3 = int(clamp(aJoints.w + 0.5, 0.0, ${maxBones - 1}.0));
            float wSum = aWeights.x + aWeights.y + aWeights.z + aWeights.w;
            mat4 skinMat = wSum > 1e-5
                ? (uBones[j0] * aWeights.x +
                   uBones[j1] * aWeights.y +
                   uBones[j2] * aWeights.z +
                   uBones[j3] * aWeights.w) / wSum
                : mat4(1.0);
            vec3 skinnedPos = (skinMat * vec4(aPosition, 1.0)).xyz;
            """,
        indent,
    )

    private fun sampleShadowPcfSnippet(indent: String): String = indentBlock(
        """
            float sampleShadowPcf(highp vec3 worldPos, float ndl) {
                if (uShadowParams.x < 0.5) return 1.0;
                highp vec4 lightClip = uLightViewProj * vec4(worldPos, 1.0);
                highp vec3 proj = (lightClip.xyz / max(lightClip.w, 1e-5)) * 0.5 + 0.5;
                if (proj.x < 0.0 || proj.x > 1.0 || proj.y < 0.0 || proj.y > 1.0 || proj.z < 0.0 || proj.z > 1.0) {
                    return 1.0;
                }
                highp float bias = max(uShadowParams.z * (1.0 - ndl), uShadowParams.z * 0.35);
                highp float t = uShadowParams.y;
                float lit = 0.0;
                lit += (proj.z - bias <= texture(uShadowMap, proj.xy + vec2(-0.5 * t, -0.5 * t)).r) ? 1.0 : 0.0;
                lit += (proj.z - bias <= texture(uShadowMap, proj.xy + vec2( 0.5 * t, -0.5 * t)).r) ? 1.0 : 0.0;
                lit += (proj.z - bias <= texture(uShadowMap, proj.xy + vec2(-0.5 * t,  0.5 * t)).r) ? 1.0 : 0.0;
                lit += (proj.z - bias <= texture(uShadowMap, proj.xy + vec2( 0.5 * t,  0.5 * t)).r) ? 1.0 : 0.0;
                float edge = max(abs(proj.x - 0.5), abs(proj.y - 0.5)) * 2.0;
                float fade = 1.0 - smoothstep(0.85, 1.0, edge);
                return mix(1.0, lit * 0.25, uShadowParams.w * fade);
            }
            """,
        indent,
    )

    private fun blinnPhongPointLightsSnippet(
        highpQualifier: String,
        indent: String,
    ): String = indentBlock(
        """
            for (int i = 0; i < $MAX_POINT_LIGHTS; i++) {
                if (i >= uLightCount) break;
                $highpQualifier vec3 toLight = uLightPosRange[i].xyz - vWorldPos;
                $highpQualifier float radius = max(uLightPosRange[i].w, 0.1);
                $highpQualifier float d = length(toLight);
                if (d < radius) {
                    float att = 1.0 - (d / radius);
                    att = att * att;
                    float pNdl = max(dot(n, toLight / max(d, 0.001)), 0.0);
                    accum += uLightColorInt[i].rgb * (uLightColorInt[i].a * att * (0.25 + 0.75 * pNdl));
                }
            }
            """,
        indent,
    )

    private fun litFogAndToneMapTailSnippet(
        outAssign: String,
        indent: String,
        linearSpace: Boolean = false,
    ): String {
        val fogExpr =
            if (linearSpace) {
                "vec3 fogTint = mix(fogLin, fogInscatterLin, sunScatter);"
            } else {
                "vec3 fogTint = mix(uFogColor, uFogInscatterColor, sunScatter);"
            }
        val toneMapExpr =
            if (linearSpace) {
                "if (uToneMapEnabled > 0.5) outCol = linearToSrgb(acesFilm(outCol));"
            } else {
                "if (uToneMapEnabled > 0.5) outCol = acesFilm(outCol);"
            }
        return indentBlock(
            """
            bool under = uCameraPos.z < uWaterHeight || vWorldPos.z < uWaterHeight;
            float heightAtten = exp(-max(vWorldPos.z - uCameraPos.z, 0.0) * max(uFogHeightFalloff, 0.0));
            float fogFactor = under
                ? 1.0 - exp(-dist * max(uFogDensity * 0.035, 0.01))
                : clamp((1.0 - exp(-max(dist - 36.0, 0.0) * max(uFogDensity, 0.0014))) * heightAtten, 0.0, 0.78);
            float sunScatter = under ? 0.0 : pow(max(dot(-viewDir, lDir), 0.0), 6.0) * 0.32;
            $fogExpr
            vec3 outCol = mix(lit, fogTint, clamp(fogFactor, 0.0, 1.0));
            $toneMapExpr
            $outAssign = vec4(outCol, base.a);
            """,
            indent,
        )
    }

    fun shaderPair(
        id: GlesShaderProgramId,
        useEs3: Boolean,
    ): GlesShaderPair = when (id) {
        GlesShaderProgramId.SKY -> skyShader(useEs3)
        GlesShaderProgramId.TERRAIN -> terrainShader(useEs3)
        GlesShaderProgramId.PRIM_LIT -> primLitShader(useEs3)
        GlesShaderProgramId.PRIM_UNLIT -> primUnlitShader(useEs3)
        GlesShaderProgramId.RIGGED_MESH -> riggedMeshShader(useEs3)
        GlesShaderProgramId.WATER -> waterShader(useEs3)
        GlesShaderProgramId.PARTICLE -> particleShader(useEs3)
        GlesShaderProgramId.HUD -> hudShader(useEs3)
        GlesShaderProgramId.GOD_RAYS -> godRaysShader(useEs3)
        GlesShaderProgramId.POST_BLOOM -> postBloomShader(useEs3)
        GlesShaderProgramId.SHADOW_DEPTH -> shadowDepthShader(useEs3)
        GlesShaderProgramId.SHADOW_RIGGED -> shadowRiggedShader(useEs3)
        GlesShaderProgramId.SHADOW_DEPTH_MASKED -> shadowDepthMaskedShader(useEs3)
        GlesShaderProgramId.SHADOW_RIGGED_MASKED -> shadowRiggedMaskedShader(useEs3)
        GlesShaderProgramId.WEATHER_PRECIP -> weatherPrecipShader(useEs3)
    }

    fun requiredUniforms(id: GlesShaderProgramId): List<String> = when (id) {
        GlesShaderProgramId.SKY -> {
            listOf(
                "uViewProj",
                "uHorizonColor",
                "uZenithColor",
                "uSunDir",
                "uSunColor",
                "uMoonDir",
                "uCloudTint",
                "uStarIntensity",
                "uTime",
                "uAuroraStrength",
                "uAuroraPhase",
                "uAuroraPrimary",
                "uAuroraSecondary",
            )
        }

        GlesShaderProgramId.TERRAIN -> {
            listOf(
                "uViewProj",
                "uComposition",
                "uDetail0",
                "uDetail1",
                "uDetail2",
                "uDetail3",
                "uDetailUse",
                "uDetailFlipY",
                "uTileScale",
                "uLightDir",
                "uLightColor",
                "uAmbientColor",
                "uFogColor",
                "uFogDensity",
                "uFogHeightFalloff",
                "uFogInscatterColor",
                "uWaterHeight",
                "uCameraPos",
            )
        }

        GlesShaderProgramId.PRIM_LIT -> {
            listOf(
                "uViewProj",
                "uModel",
                "uTex",
                "uTexFlipY",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uAlphaCutoff",
                "uGlow",
                "uFullbright",
                "uEmissiveFactor",
                "uEmissiveMask",
                "uLightDir",
                "uLightColor",
                "uAmbientColor",
                "uLightCount",
                "uFogColor",
                "uFogDensity",
                "uFogHeightFalloff",
                "uFogInscatterColor",
                "uBloomStrength",
                "uToneMapEnabled",
                "uWaterHeight",
                "uCameraPos",
            )
        }

        GlesShaderProgramId.PRIM_UNLIT -> {
            listOf(
                "uViewProj",
                "uModel",
                "uTex",
                "uTexFlipY",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uAlphaCutoff",
                "uGlow",
                "uFogColor",
                "uFogDensity",
                "uFogHeightFalloff",
                "uBloomStrength",
                "uToneMapEnabled",
                "uWaterHeight",
                "uCameraPos",
            )
        }

        GlesShaderProgramId.RIGGED_MESH -> {
            listOf(
                "uViewProj",
                "uModel",
                "uBones",
                "uTex",
                "uTexFlipY",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uAlphaCutoff",
                "uGlow",
                "uFullbright",
                "uEmissiveFactor",
                "uEmissiveMask",
                "uLightDir",
                "uLightColor",
                "uAmbientColor",
                "uLightCount",
                "uFogColor",
                "uFogDensity",
                "uFogHeightFalloff",
                "uFogInscatterColor",
                "uBloomStrength",
                "uToneMapEnabled",
                "uWaterHeight",
                "uCameraPos",
            )
        }

        GlesShaderProgramId.WATER -> {
            listOf(
                "uViewProj",
                "uModel",
                "uNormalMap",
                "uUseNormalMap",
                "uNormalMapFlipY",
                "uTime",
                "uCameraPos",
                "uWaterHeight",
                "uFogColor",
                "uFogDensity",
                "uSkyColor",
                "uLightDir",
                "uLightColor",
                "uFresnelParams",
                "uWaveDirs",
            )
        }

        GlesShaderProgramId.PARTICLE -> {
            listOf("uViewProj", "uTex", "uTexFlipY")
        }

        GlesShaderProgramId.HUD -> {
            listOf(
                "uOrthoProj",
                "uModel",
                "uTex",
                "uTexFlipY",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uAlphaCutoff",
                "uKhrBaseXform",
                "uKhrBaseRot",
            )
        }

        GlesShaderProgramId.GOD_RAYS -> {
            listOf("uSunScreenPos", "uRayColor", "uRayStrength", "uTime", "uAspect")
        }

        GlesShaderProgramId.POST_BLOOM -> {
            listOf(
                "uSceneTex",
                "uBloomTex",
                "uDepthTex",
                "uDofTex",
                "uTexelSize",
                "uPassMode",
                "uBloomThreshold",
                "uBloomStrength",
                "uExposure",
                "uToneMapper",
                "uGradeExposureEv",
                "uContrast",
                "uSaturation",
                "uWhiteBalance",
                "uShadowsBalance",
                "uMidtonesBalance",
                "uHighlightsBalance",
                "uThreeWayRanges",
                "uDofEnabled",
                "uDofFocusDistance",
                "uDofCocScale",
                "uCameraNearFar",
            )
        }

        GlesShaderProgramId.SHADOW_DEPTH -> {
            listOf("uLightViewProj", "uModel")
        }

        GlesShaderProgramId.SHADOW_RIGGED -> {
            listOf("uLightViewProj", "uModel", "uBones")
        }

        GlesShaderProgramId.SHADOW_DEPTH_MASKED -> {
            listOf(
                "uLightViewProj",
                "uModel",
                "uUvTransform",
                "uUvRot",
                "uTex",
                "uColor",
                "uTexFlipY",
                "uAlphaCutoff",
            )
        }

        GlesShaderProgramId.SHADOW_RIGGED_MASKED -> {
            listOf(
                "uLightViewProj",
                "uModel",
                "uBones",
                "uUvTransform",
                "uUvRot",
                "uTex",
                "uColor",
                "uTexFlipY",
                "uAlphaCutoff",
            )
        }

        GlesShaderProgramId.WEATHER_PRECIP -> {
            listOf(
                "uViewProj",
                "uCameraPos",
                "uVolumeSize",
                "uTime",
                "uDensity",
                "uKind",
                "uFallSpeed",
                "uWindDrift",
                "uDropSize",
                "uSwayAmp",
                "uTint",
                "uLightningBoost",
            )
        }
    }

    /** Additional uniforms required only on OpenGL ES 3.0 (PBR maps, KHR transforms, shadow PCF, and linear HDR routing). */
    fun requiredEs3Uniforms(id: GlesShaderProgramId): List<String> = when (id) {
        GlesShaderProgramId.SKY,
        GlesShaderProgramId.WATER,
        GlesShaderProgramId.PARTICLE,
        GlesShaderProgramId.WEATHER_PRECIP,
        GlesShaderProgramId.GOD_RAYS,
        -> {
            listOf("uLinearOutput")
        }

        GlesShaderProgramId.TERRAIN -> {
            listOf("uLightViewProj", "uShadowMap", "uShadowParams", "uLinearOutput")
        }

        GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.RIGGED_MESH -> {
            listOf(
                "uNormalMap",
                "uMetallicRoughnessMap",
                "uEmissiveMap",
                "uPbrParams",
                "uPbrMapFlags",
                "uPbrMapFlipY",
                "uNormalScale",
                "uOcclusionStrength",
                "uKhrBaseXform",
                "uKhrBaseRot",
                "uKhrNormalXform",
                "uKhrNormalRot",
                "uKhrMrXform",
                "uKhrMrRot",
                "uKhrEmissiveXform",
                "uKhrEmissiveRot",
                "uLegacyNormalUv",
                "uLegacySpecularMode",
                "uSpecColor",
                "uSpecExp",
                "uEnvIntensity",
                "uLightViewProj",
                "uShadowMap",
                "uShadowParams",
            )
        }

        GlesShaderProgramId.SHADOW_DEPTH_MASKED, GlesShaderProgramId.SHADOW_RIGGED_MASKED -> {
            listOf("uKhrBaseXform", "uKhrBaseRot")
        }

        else -> {
            emptyList()
        }
    }

    fun requiredAttributes(id: GlesShaderProgramId): List<String> = when (id) {
        GlesShaderProgramId.SKY -> {
            listOf("aPosition")
        }

        GlesShaderProgramId.TERRAIN -> {
            listOf("aPosition", "aNormal", "aUv")
        }

        GlesShaderProgramId.PRIM_LIT, GlesShaderProgramId.PRIM_UNLIT, GlesShaderProgramId.HUD -> {
            listOf("aPosition", "aNormal", "aUv")
        }

        GlesShaderProgramId.RIGGED_MESH -> {
            listOf("aPosition", "aNormal", "aUv", "aJoints", "aWeights")
        }

        GlesShaderProgramId.WATER -> {
            listOf("aPosition", "aUv")
        }

        GlesShaderProgramId.PARTICLE -> {
            listOf("aPosition", "aColor", "aUv")
        }

        GlesShaderProgramId.GOD_RAYS, GlesShaderProgramId.POST_BLOOM -> {
            listOf("aPosition", "aUv")
        }

        GlesShaderProgramId.SHADOW_DEPTH -> {
            listOf("aPosition")
        }

        GlesShaderProgramId.SHADOW_RIGGED -> {
            listOf("aPosition", "aJoints", "aWeights")
        }

        GlesShaderProgramId.SHADOW_DEPTH_MASKED -> {
            listOf("aPosition", "aUv")
        }

        GlesShaderProgramId.SHADOW_RIGGED_MASKED -> {
            listOf("aPosition", "aUv", "aJoints", "aWeights")
        }

        GlesShaderProgramId.WEATHER_PRECIP -> {
            listOf("aPosition", "aUv", "aSeed")
        }
    }

    private fun skyShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val skyLinearDecl = if (isEs3) "uniform float uLinearOutput;" else ""
        val starHashHelper =
            if (isEs3) {
                indentBlock(
                    """
                    ${srgbToLinearSnippet("                    ")}
                    float hash21(vec2 p) {
                        p = fract(p * vec2(123.34, 456.21));
                        p += dot(p, p + 45.32);
                        return fract(p.x * p.y);
                    }
                    """,
                    "                ",
                )
            } else {
                ""
            }
        val skyAtmosphereBody =
            if (isEs3) {
                indentBlock(
                    """
                    float sunHalo = (pow(sunDot, 28.0) * 0.45 + pow(sunDot, 6.0) * 0.14) * horizonMask;
                    col += uSunColor * (sunDisc * 1.45 + sunHalo);

                    float moonDot = max(dot(d, normalize(uMoonDir)), 0.0);
                    float moonDisc = smoothstep(0.9986, 0.9996, moonDot) * horizonMask;
                    vec3 moonTint = (uLinearOutput > 0.5) ? srgbToLinear(vec3(0.75, 0.82, 0.95)) : vec3(0.75, 0.82, 0.95);
                    col += moonTint * (moonDisc * 0.90 + pow(moonDot, 48.0) * 0.18 * horizonMask);

                    // Aurora-Viewer inspired flowing northern lights curtains
                    if (elev > 0.05 && uAuroraStrength > 0.005) {
                        vec2 auv = d.xy / (elev + 0.32);
                        float wave1 = sin(auv.x * 2.4 + uAuroraPhase + sin(auv.y * 1.8 - uAuroraPhase * 0.6));
                        float wave2 = cos(auv.y * 3.1 - uAuroraPhase * 0.85 + sin(auv.x * 2.1 + uAuroraPhase * 0.4));
                        float curtainA = exp(-abs(auv.y * 1.15 - 0.35 * wave1 - 0.18 * wave2) * 3.4);
                        float curtainB = exp(-abs(auv.x * 0.95 + 0.42 * wave2 - 0.25 * wave1) * 3.8);
                        float shimmer = 0.68 + 0.32 * sin(auv.x * 11.0 + auv.y * 7.0 + uTime * 0.9);
                        float bandMask = smoothstep(0.06, 0.28, elev) * (1.0 - smoothstep(0.55, 0.96, elev));
                        float auroraAmt = clamp((curtainA * 0.72 + curtainB * 0.55) * shimmer * bandMask, 0.0, 1.0);
                        vec3 auroraCol = mix(uAuroraPrimary, uAuroraSecondary, smoothstep(0.14, 0.62, elev));
                        if (uLinearOutput > 0.5) auroraCol = srgbToLinear(auroraCol);
                        col += auroraCol * (auroraAmt * uAuroraStrength * 0.82);
                    }

                    if (elev > 0.04 && uCloudTint.a > 0.01) {
                        ${d.highp} vec2 cuv = d.xy / (elev + 0.25) * 1.8 + vec2(uTime * 0.008, uTime * 0.004);
                        float c1 = sin(cuv.x * 2.1 + sin(cuv.y * 1.7)) * 0.5 + 0.5;
                        float c2 = cos(cuv.y * 3.3 - sin(cuv.x * 2.5)) * 0.5 + 0.5;
                        float cloud = smoothstep(0.42, 0.85, c1 * 0.6 + c2 * 0.4) * smoothstep(0.04, 0.28, elev);
                        vec3 cloudCol = (uLinearOutput > 0.5) ? srgbToLinear(uCloudTint.rgb) : uCloudTint.rgb;
                        col = mix(col, cloudCol, cloud * uCloudTint.a * 0.65);
                    }
                    if (elev > 0.06 && uStarIntensity > 0.01) {
                        vec2 grid = floor(d.xy / (elev + 0.35) * 140.0);
                        float h = hash21(grid);
                        if (h > 0.994) {
                            float twinkle = 0.65 + 0.35 * sin(uTime * 2.5 + h * 100.0);
                            vec3 starTint = (uLinearOutput > 0.5) ? srgbToLinear(vec3(0.9, 0.94, 1.0)) : vec3(0.9, 0.94, 1.0);
                            col += starTint * uStarIntensity * twinkle * smoothstep(0.06, 0.35, elev);
                        }
                    }
                    ${d.outAssign} = vec4(col, 1.0);
                    """,
                    "                    ",
                )
            } else {
                indentBlock(
                    """
                    float sunHalo = (pow(sunDot, 24.0) * 0.42 + pow(sunDot, 6.0) * 0.12) * horizonMask;
                    col += uSunColor * (sunDisc * 1.45 + sunHalo);
                    float moonDot = max(dot(d, normalize(uMoonDir)), 0.0);
                    float moonDisc = smoothstep(0.9986, 0.9996, moonDot) * horizonMask;
                    col += vec3(0.75, 0.82, 0.95) * (moonDisc * 0.85 + pow(moonDot, 40.0) * 0.16 * horizonMask);
                    if (elev > 0.05 && uAuroraStrength > 0.005) {
                        vec2 auv = d.xy / (elev + 0.32);
                        float wave1 = sin(auv.x * 2.4 + uAuroraPhase + sin(auv.y * 1.8 - uAuroraPhase * 0.6));
                        float curtain = exp(-abs(auv.y * 1.15 - 0.35 * wave1) * 3.5);
                        float bandMask = smoothstep(0.06, 0.28, elev) * (1.0 - smoothstep(0.55, 0.96, elev));
                        vec3 auroraCol = mix(uAuroraPrimary, uAuroraSecondary, smoothstep(0.14, 0.62, elev));
                        col += auroraCol * (curtain * bandMask * uAuroraStrength * 0.78);
                    }
                    if (elev > 0.04 && uCloudTint.a > 0.01) {
                        ${d.highp} vec2 cuv = d.xy / (elev + 0.25) * 1.8 + vec2(uTime * 0.008, uTime * 0.004);
                        float c = (sin(cuv.x * 2.1) * cos(cuv.y * 2.3)) * 0.5 + 0.5;
                        col = mix(col, uCloudTint.rgb, smoothstep(0.48, 0.86, c) * uCloudTint.a * 0.6);
                    }
                    ${d.outAssign} = vec4(col + vec3(uStarIntensity * 0.02 * elev), 1.0);
                    """,
                    "                    ",
                )
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                uniform mat4 uViewProj;
                ${d.vOut} vec3 vDir;
                void main() {
                    vDir = normalize(aPosition);
                    vec4 clip = uViewProj * vec4(aPosition, 1.0);
                    gl_Position = clip.xyww;
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} vec3 vDir;
                uniform vec3 uHorizonColor;
                uniform vec3 uZenithColor;
                uniform vec3 uSunDir;
                uniform vec3 uSunColor;
                uniform vec3 uMoonDir;
                uniform vec4 uCloudTint;
                uniform float uStarIntensity;
                uniform ${d.highp} float uTime;
                uniform float uAuroraStrength;
                uniform ${d.highp} float uAuroraPhase;
                uniform vec3 uAuroraPrimary;
                uniform vec3 uAuroraSecondary;
                $skyLinearDecl
                ${d.outDecl}
                $starHashHelper
                void main() {
                    vec3 d = normalize(vDir);
                    float elev = clamp(d.z, 0.0, 1.0);
                    vec3 col = mix(uHorizonColor, uZenithColor, pow(elev, 0.55));
                    float horizonMask = smoothstep(0.0, 0.04, d.z);
                    float sunDot = max(dot(d, normalize(uSunDir)), 0.0);
                    float sunDisc = smoothstep(0.9982, 0.9994, sunDot) * horizonMask;
                    $skyAtmosphereBody
                }
            """.trimIndent(),
        )
    }

    private fun terrainShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val shadowDecls =
            if (isEs3) {
                indentBlock(
                    """
                    uniform highp mat4 uLightViewProj;
                    uniform highp sampler2D uShadowMap;
                    uniform highp vec4 uShadowParams;
                    uniform float uLinearOutput;
                    """,
                    "                ",
                )
            } else {
                ""
            }
        val shadowHelper =
            if (isEs3) {
                indentBlock(
                    """
                    ${acesFilmSnippet("                    ")}
                    ${srgbToLinearSnippet("                    ")}
                    ${linearToSrgbSnippet("                    ")}
                    ${sampleShadowPcfSnippet("                    ")}
                    """,
                    "                ",
                )
            } else {
                ""
            }
        val lightingBlock =
            if (isEs3) {
                indentBlock(
                    """
                    vec3 albedoLin = srgbToLinear(albedo);
                    vec3 n = normalize(vNormal);
                    vec3 lDir = normalize(uLightDir);
                    float ndl = max(dot(n, lDir), 0.0);
                    float shadow = sampleShadowPcf(vWorldPos, ndl);
                    float hemi = 0.5 + 0.5 * n.z;
                    vec3 lit = albedoLin * (uAmbientColor * mix(0.78, 1.12, hemi) + uLightColor * (ndl * shadow));
                    """,
                    "                    ",
                )
            } else {
                indentBlock(
                    """
                    vec3 lDir = normalize(uLightDir);
                    float ndl = max(dot(normalize(vNormal), lDir), 0.0);
                    vec3 lit = albedo * (uAmbientColor + uLightColor * ndl);
                    """,
                    "                    ",
                )
            }
        val terrainFogAndOutput =
            if (isEs3) {
                indentBlock(
                    """
                    vec3 fogTint = mix(srgbToLinear(uFogColor), srgbToLinear(uFogInscatterColor), sunScatter);
                    vec3 finalCol = mix(lit, fogTint, clamp(fogFactor, 0.0, 1.0));
                    if (uLinearOutput < 0.5) finalCol = linearToSrgb(acesFilm(finalCol));
                    ${d.outAssign} = vec4(finalCol, 1.0);
                    """,
                    "                    ",
                )
            } else {
                indentBlock(
                    """
                    vec3 fogTint = mix(uFogColor, uFogInscatterColor, sunScatter);
                    vec3 finalCol = mix(lit, fogTint, clamp(fogFactor, 0.0, 1.0));
                    ${d.outAssign} = vec4(finalCol, 1.0);
                    """,
                    "                    ",
                )
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec3 aNormal;
                ${d.attr} vec2 aUv;
                uniform mat4 uViewProj;
                ${d.vOut} vec3 vWorldPos;
                ${d.vOut} vec3 vNormal;
                ${d.vOut} vec2 vUv;
                void main() {
                    vWorldPos = aPosition;
                    vNormal = normalize(aNormal);
                    vUv = aUv;
                    gl_Position = uViewProj * vec4(aPosition, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} ${d.highp} vec3 vWorldPos;
                ${d.vIn} vec3 vNormal;
                ${d.vIn} vec2 vUv;
                uniform sampler2D uComposition;
                uniform sampler2D uDetail0;
                uniform sampler2D uDetail1;
                uniform sampler2D uDetail2;
                uniform sampler2D uDetail3;
                uniform vec4 uDetailUse;
                uniform vec4 uDetailFlipY;
                uniform vec3 uFallback0;
                uniform vec3 uFallback1;
                uniform vec3 uFallback2;
                uniform vec3 uFallback3;
                uniform float uTileScale;
                uniform vec3 uLightDir;
                uniform vec3 uLightColor;
                uniform vec3 uAmbientColor;
                uniform vec3 uFogColor;
                uniform float uFogDensity;
                uniform float uFogHeightFalloff;
                uniform vec3 uFogInscatterColor;
                uniform float uWaterHeight;
                uniform ${d.highp} vec3 uCameraPos;
                $shadowDecls
                ${d.outDecl}
                $shadowHelper
                void main() {
                    float comp = ${d.texFn}(uComposition, vUv).r * 3.0;
                    vec2 tuv = vUv * uTileScale;
                    vec2 tuv0 = vec2(tuv.x, mix(tuv.y, 1.0 - tuv.y, uDetailFlipY.x));
                    vec2 tuv1 = vec2(tuv.x, mix(tuv.y, 1.0 - tuv.y, uDetailFlipY.y));
                    vec2 tuv2 = vec2(tuv.x, mix(tuv.y, 1.0 - tuv.y, uDetailFlipY.z));
                    vec2 tuv3 = vec2(tuv.x, mix(tuv.y, 1.0 - tuv.y, uDetailFlipY.w));
                    vec3 d0 = mix(uFallback0, ${d.texFn}(uDetail0, tuv0).rgb, uDetailUse.x);
                    vec3 d1 = mix(uFallback1, ${d.texFn}(uDetail1, tuv1).rgb, uDetailUse.y);
                    vec3 d2 = mix(uFallback2, ${d.texFn}(uDetail2, tuv2).rgb, uDetailUse.z);
                    vec3 d3 = mix(uFallback3, ${d.texFn}(uDetail3, tuv3).rgb, uDetailUse.w);
                    vec3 albedo;
                    if (comp < 1.0) {
                        albedo = mix(d0, d1, clamp(comp, 0.0, 1.0));
                    } else if (comp < 2.0) {
                        albedo = mix(d1, d2, clamp(comp - 1.0, 0.0, 1.0));
                    } else {
                        albedo = mix(d2, d3, clamp(comp - 2.0, 0.0, 1.0));
                    }
                    $lightingBlock

                    ${d.highp} vec3 toFrag = vWorldPos - uCameraPos;
                    ${d.highp} float dist = length(toFrag);
                    vec3 viewRay = toFrag / max(dist, 0.001);
                    bool under = uCameraPos.z < uWaterHeight || vWorldPos.z < uWaterHeight;
                    float heightAtten = exp(-max(vWorldPos.z - uCameraPos.z, 0.0) * max(uFogHeightFalloff, 0.0));
                    float fogFactor = under
                        ? 1.0 - exp(-dist * max(uFogDensity * 0.035, 0.01))
                        : clamp((1.0 - exp(-max(dist - 28.0, 0.0) * max(uFogDensity, 0.0015))) * heightAtten, 0.0, 0.82);
                    float sunScatter = under ? 0.0 : pow(max(dot(viewRay, lDir), 0.0), 6.0) * 0.35;
                    $terrainFogAndOutput
                }
            """.trimIndent(),
        )
    }

    private fun primLitShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val viewProjDecl = if (isEs3) frameUniformsBlock("                ") else "uniform mat4 uViewProj;"
        val rawUvDecl = if (isEs3) "\n                ${d.vOut} vec2 vRawUv;" else ""
        val rawUvAssign = if (isEs3) "\n                    vRawUv = aUv;" else ""
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec3 aNormal;
                ${d.attr} vec2 aUv;
                $viewProjDecl
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec3 vWorldPos;
                ${d.vOut} vec3 vNormal;
                ${d.vOut} vec2 vUv;$rawUvDecl
                ${transformNormalSnippet("                ")}
                void main() {
                    vec4 wp = uModel * vec4(aPosition, 1.0);
                    vWorldPos = wp.xyz;
                    vNormal = transformNormal(uModel, aNormal);
                    ${uvTransformSnippet("                    ")}$rawUvAssign
                    gl_Position = uViewProj * wp;
                }
            """.trimIndent(),
            fragmentSource = litFragmentShader(isEs3 = isEs3),
        )
    }

    private fun primUnlitShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val vsViewProjDecl = if (isEs3) frameUniformsBlock("                ") else "uniform mat4 uViewProj;"
        val fsFrameDecls =
            if (isEs3) {
                frameUniformsBlock("                ")
            } else {
                indentBlock(
                    """
                    uniform vec3 uFogColor;
                    uniform float uFogDensity;
                    uniform float uFogHeightFalloff;
                    uniform float uBloomStrength;
                    uniform float uToneMapEnabled;
                    uniform float uWaterHeight;
                    uniform ${d.highp} vec3 uCameraPos;
                    """,
                    "                ",
                )
            }
        val unlitColorHelpers =
            if (isEs3) {
                indentBlock(
                    """
                    ${srgbToLinearSnippet("                    ")}
                    ${linearToSrgbSnippet("                    ")}
                    """,
                    "                ",
                )
            } else {
                ""
            }
        val unlitColorBody =
            if (isEs3) {
                indentBlock(
                    """
                    vec3 baseLin = srgbToLinear(tex.rgb) * srgbToLinear(uColor.rgb);
                    vec3 col = baseLin * (1.0 + uGlow * (0.65 + uBloomStrength * 0.55));
                    ${d.highp} float dist = length(vWorldPos - uCameraPos);
                    bool under = uCameraPos.z < uWaterHeight || vWorldPos.z < uWaterHeight;
                    float heightAtten = exp(-max(vWorldPos.z - uCameraPos.z, 0.0) * max(uFogHeightFalloff, 0.0));
                    float fogFactor = under
                        ? 1.0 - exp(-dist * max(uFogDensity * 0.035, 0.01))
                        : clamp((1.0 - exp(-max(dist - 44.0, 0.0) * max(uFogDensity * 0.8, 0.0012))) * heightAtten, 0.0, 0.65);
                    col = mix(col, srgbToLinear(uFogColor), clamp(fogFactor, 0.0, 1.0));
                    if (uToneMapEnabled > 0.5) col = linearToSrgb(acesFilm(col));
                    ${d.outAssign} = vec4(col, base.a);
                    """,
                    "                    ",
                )
            } else {
                indentBlock(
                    """
                    vec3 col = base.rgb * (1.0 + uGlow * (0.65 + uBloomStrength * 0.55));
                    ${d.highp} float dist = length(vWorldPos - uCameraPos);
                    bool under = uCameraPos.z < uWaterHeight || vWorldPos.z < uWaterHeight;
                    float heightAtten = exp(-max(vWorldPos.z - uCameraPos.z, 0.0) * max(uFogHeightFalloff, 0.0));
                    float fogFactor = under
                        ? 1.0 - exp(-dist * max(uFogDensity * 0.035, 0.01))
                        : clamp((1.0 - exp(-max(dist - 44.0, 0.0) * max(uFogDensity * 0.8, 0.0012))) * heightAtten, 0.0, 0.65);
                    col = mix(col, uFogColor, clamp(fogFactor, 0.0, 1.0));
                    if (uToneMapEnabled > 0.5) col = acesFilm(col);
                    ${d.outAssign} = vec4(col, base.a);
                    """,
                    "                    ",
                )
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec3 aNormal;
                ${d.attr} vec2 aUv;
                $vsViewProjDecl
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec3 vWorldPos;
                ${d.vOut} vec2 vUv;
                void main() {
                    vec4 wp = uModel * vec4(aPosition, 1.0);
                    vWorldPos = wp.xyz;
                    ${uvTransformSnippet("                    ")}
                    gl_Position = uViewProj * wp;
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} ${d.highp} vec3 vWorldPos;
                ${d.vIn} vec2 vUv;
                $fsFrameDecls
                uniform sampler2D uTex;
                uniform float uTexFlipY;
                uniform vec4 uColor;
                uniform float uAlphaCutoff;
                uniform float uGlow;
                ${d.outDecl}
                ${acesFilmSnippet("                ")}
                $unlitColorHelpers
                void main() {
                    vec2 sampleUv = vec2(vUv.x, mix(vUv.y, 1.0 - vUv.y, uTexFlipY));
                    vec4 tex = ${d.texFn}(uTex, sampleUv);
                    vec4 base = tex * uColor;
                    if (uAlphaCutoff > 0.0 && base.a < uAlphaCutoff) discard;
                    $unlitColorBody
                }
            """.trimIndent(),
        )
    }

    private fun riggedMeshShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val maxBones = if (isEs3) MAX_GPU_BONES_ES3 else MAX_GPU_BONES_ES2
        val viewProjAndBoneDecls =
            if (isEs3) {
                indentBlock(
                    """
                    ${frameUniformsBlock("                    ")}
                    layout(std140) uniform BoneUniforms {
                        highp mat4 uBones[$maxBones];
                    };
                    """,
                    "                ",
                )
            } else {
                indentBlock(
                    """
                    uniform mat4 uViewProj;
                    uniform mat4 uBones[$maxBones];
                    """,
                    "                ",
                )
            }
        val rawUvDecl = if (isEs3) "\n                ${d.vOut} vec2 vRawUv;" else ""
        val rawUvAssign = if (isEs3) "\n                    vRawUv = aUv;" else ""
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec3 aNormal;
                ${d.attr} vec2 aUv;
                ${d.attr} vec4 aJoints;
                ${d.attr} vec4 aWeights;
                $viewProjAndBoneDecls
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec3 vWorldPos;
                ${d.vOut} vec3 vNormal;
                ${d.vOut} vec2 vUv;$rawUvDecl
                ${transformNormalSnippet("                ")}
                void main() {
                    ${skinningSnippet(maxBones, "                    ")}
                    vec3 skinnedNrm = transformNormal(skinMat, aNormal);
                    vec4 wp = uModel * vec4(skinnedPos, 1.0);
                    vWorldPos = wp.xyz;
                    vNormal = transformNormal(uModel, skinnedNrm);
                    ${uvTransformSnippet("                    ")}$rawUvAssign
                    gl_Position = uViewProj * wp;
                }
            """.trimIndent(),
            fragmentSource = litFragmentShader(isEs3 = isEs3),
        )
    }

    private fun waterShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val proceduralWaves =
            if (isEs3) {
                indentBlock(
                    """
                    float wx = sin(p.x * 5.2 + uTime * 1.4) * 0.055 + cos(p.y * 4.1 - uTime * 1.1) * 0.045;
                    float wy = cos(p.y * 5.7 + uTime * 1.2) * 0.055 + sin(p.x * 3.7 + uTime * 0.9) * 0.045;
                    n = normalize(vec3(wx, wy, 1.0));
                    """,
                    "                        ",
                )
            } else {
                indentBlock(
                    """
                    float wx = sin(p.x * 5.2 + uTime * 1.4) * 0.055;
                    float wy = cos(p.y * 5.7 + uTime * 1.2) * 0.055;
                    n = normalize(vec3(wx, wy, 1.0));
                    """,
                    "                        ",
                )
            }
        val specExpr =
            if (isEs3) {
                "float spec = pow(max(dot(n, halfVec), 0.0), 96.0) * 0.95;"
            } else {
                "float spec = pow(max(dot(n, halfVec), 0.0), 64.0) * 0.85;"
            }
        val waterLinearDecl = if (isEs3) "uniform float uLinearOutput;" else ""
        val waterColorHelpers =
            if (isEs3) {
                indentBlock(
                    """
                    ${acesFilmSnippet("                    ")}
                    ${srgbToLinearSnippet("                    ")}
                    ${linearToSrgbSnippet("                    ")}
                    """,
                    "                ",
                )
            } else {
                ""
            }
        val waterColorBody =
            if (isEs3) {
                indentBlock(
                    """
                    vec3 fogLin = srgbToLinear(uFogColor);
                    vec3 skyLin = (uLinearOutput > 0.5) ? max(uSkyColor, vec3(0.0)) : srgbToLinear(uSkyColor);
                    vec3 waterCol = mix(fogLin, skyLin, fresnel) + uLightColor * spec;
                    ${d.highp} float dist = length(vWorldPos - uCameraPos);
                    float fog = clamp(1.0 - exp(-dist * max(uFogDensity * 0.004, 0.0015)), 0.0, 0.85);
                    waterCol = mix(waterCol, skyLin, fog);
                    if (uLinearOutput < 0.5) waterCol = linearToSrgb(acesFilm(waterCol));
                    """,
                    "                    ",
                )
            } else {
                indentBlock(
                    """
                    vec3 waterCol = mix(uFogColor, uSkyColor, fresnel) + uLightColor * spec;
                    ${d.highp} float dist = length(vWorldPos - uCameraPos);
                    float fog = clamp(1.0 - exp(-dist * max(uFogDensity * 0.004, 0.0015)), 0.0, 0.85);
                    waterCol = mix(waterCol, uSkyColor, fog);
                    """,
                    "                    ",
                )
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec2 aUv;
                uniform mat4 uViewProj;
                uniform mat4 uModel;
                ${d.vOut} vec3 vWorldPos;
                ${d.vOut} vec2 vUv;
                void main() {
                    vec4 wp = uModel * vec4(aPosition, 1.0);
                    vWorldPos = wp.xyz;
                    vUv = aUv;
                    gl_Position = uViewProj * wp;
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} ${d.highp} vec3 vWorldPos;
                ${d.vIn} vec2 vUv;
                uniform sampler2D uNormalMap;
                uniform float uUseNormalMap;
                uniform float uNormalMapFlipY;
                uniform ${d.highp} float uTime;
                uniform ${d.highp} vec3 uCameraPos;
                uniform float uWaterHeight;
                uniform vec3 uFogColor;
                uniform float uFogDensity;
                uniform vec3 uSkyColor;
                uniform vec3 uLightDir;
                uniform vec3 uLightColor;
                uniform vec2 uFresnelParams;
                uniform vec4 uWaveDirs;
                $waterLinearDecl
                ${d.outDecl}
                $waterColorHelpers
                void main() {
                    ${d.highp} vec2 p = vWorldPos.xy * 0.085;
                    ${d.highp} vec2 uv1 = p + uWaveDirs.xy * (uTime * 0.08);
                    ${d.highp} vec2 uv2 = p * 1.45 + uWaveDirs.zw * (uTime * 0.06);
                    vec3 n;
                    if (uUseNormalMap > 0.5) {
                        ${d.highp} vec2 nuv1 = vec2(uv1.x, mix(uv1.y, 1.0 - uv1.y, uNormalMapFlipY));
                        ${d.highp} vec2 nuv2 = vec2(uv2.x, mix(uv2.y, 1.0 - uv2.y, uNormalMapFlipY));
                        vec3 n1 = ${d.texFn}(uNormalMap, nuv1).xyz * 2.0 - 1.0;
                        vec3 n2 = ${d.texFn}(uNormalMap, nuv2).xyz * 2.0 - 1.0;
                        n = normalize(vec3((n1.xy + n2.xy) * 0.35, 1.0));
                    } else {
                        $proceduralWaves
                    }
                    vec3 viewDir = normalize(uCameraPos - vWorldPos);
                    if (uCameraPos.z < uWaterHeight) n = -n;
                    float ndv = clamp(abs(dot(n, viewDir)), 0.0, 1.0);
                    float fresnel = clamp(uFresnelParams.y + uFresnelParams.x * pow(1.0 - ndv, 4.0), 0.08, 0.95);
                    vec3 halfVec = normalize(normalize(uLightDir) + viewDir);
                    $specExpr
                    $waterColorBody
                    float alpha = clamp(0.62 + fresnel * 0.34, 0.55, 0.94);
                    ${d.outAssign} = vec4(waterCol, alpha);
                }
            """.trimIndent(),
        )
    }

    private fun particleShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val linearDecl = if (isEs3) "uniform float uLinearOutput;" else ""
        val linearHelper = if (isEs3) srgbToLinearSnippet("                ") else ""
        val linearDecode =
            if (isEs3) {
                "if (uLinearOutput > 0.5) outCol.rgb = srgbToLinear(tex.rgb) * srgbToLinear(vColor.rgb);"
            } else {
                ""
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec4 aColor;
                ${d.attr} vec2 aUv;
                uniform mat4 uViewProj;
                ${d.vOut} vec4 vColor;
                ${d.vOut} vec2 vUv;
                void main() {
                    vColor = aColor;
                    vUv = aUv;
                    gl_Position = uViewProj * vec4(aPosition, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                precision mediump float;
                ${d.vIn} vec4 vColor;
                ${d.vIn} vec2 vUv;
                uniform sampler2D uTex;
                uniform float uTexFlipY;
                $linearDecl
                ${d.outDecl}
                $linearHelper
                void main() {
                    vec2 sampleUv = vec2(vUv.x, mix(vUv.y, 1.0 - vUv.y, uTexFlipY));
                    vec4 tex = ${d.texFn}(uTex, sampleUv);
                    vec4 outCol = tex * vColor;
                    if (outCol.a < 0.02) discard;
                    $linearDecode
                    ${d.outAssign} = outCol;
                }
            """.trimIndent(),
        )
    }

    private fun hudShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec3 aNormal;
                ${d.attr} vec2 aUv;
                uniform mat4 uOrthoProj;
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec2 vUv;
                void main() {
                    ${uvTransformSnippet("                    ")}
                    gl_Position = uOrthoProj * uModel * vec4(aPosition, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                precision mediump float;
                ${d.vIn} vec2 vUv;
                uniform sampler2D uTex;
                uniform float uTexFlipY;
                uniform vec4 uColor;
                uniform float uAlphaCutoff;
                uniform vec4 uKhrBaseXform;
                uniform vec2 uKhrBaseRot;
                ${d.outDecl}
                vec2 khrUv(vec2 uv, vec4 xform, vec2 rot) {
                    vec2 kuv = uv * xform.zw;
                    return vec2(kuv.x * rot.x + kuv.y * rot.y, -kuv.x * rot.y + kuv.y * rot.x) + xform.xy;
                }
                void main() {
                    vec2 baseUv = khrUv(vUv, uKhrBaseXform, uKhrBaseRot);
                    vec2 sampleUv = vec2(baseUv.x, mix(baseUv.y, 1.0 - baseUv.y, uTexFlipY));
                    vec4 base = ${d.texFn}(uTex, sampleUv) * uColor;
                    if (uAlphaCutoff > 0.0 && base.a < uAlphaCutoff) discard;
                    ${d.outAssign} = vec4(base.rgb, uAlphaCutoff > 0.0 ? base.a : 1.0);
                }
            """.trimIndent(),
        )
    }

    private fun shadowDepthShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                uniform mat4 uLightViewProj;
                uniform mat4 uModel;
                void main() {
                    gl_Position = uLightViewProj * (uModel * vec4(aPosition, 1.0));
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                precision mediump float;
                ${d.outDecl}
                void main() {
                    ${d.outAssign} = vec4(1.0);
                }
            """.trimIndent(),
        )
    }

    private fun shadowRiggedShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val maxBones = if (isEs3) MAX_GPU_BONES_ES3 else MAX_GPU_BONES_ES2
        val boneDecl =
            if (isEs3) {
                "layout(std140) uniform BoneUniforms { highp mat4 uBones[$maxBones]; };"
            } else {
                "uniform mat4 uBones[$maxBones];"
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec4 aJoints;
                ${d.attr} vec4 aWeights;
                $boneDecl
                uniform mat4 uLightViewProj;
                uniform mat4 uModel;
                void main() {
                    ${skinningSnippet(maxBones, "                    ")}
                    gl_Position = uLightViewProj * (uModel * vec4(skinnedPos, 1.0));
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                precision mediump float;
                ${d.outDecl}
                void main() {
                    ${d.outAssign} = vec4(1.0);
                }
            """.trimIndent(),
        )
    }

    private fun shadowMaskedFragmentShader(
        d: GlslDialect,
        isEs3: Boolean,
    ): String {
        val khrDeclsAndHelper =
            if (isEs3) {
                indentBlock(
                    """
                    uniform vec4 uKhrBaseXform;
                    uniform vec2 uKhrBaseRot;
                    vec2 khrUv(vec2 uv, vec4 xform, vec2 rot) {
                        vec2 kuv = uv * xform.zw;
                        return vec2(kuv.x * rot.x + kuv.y * rot.y, -kuv.x * rot.y + kuv.y * rot.x) + xform.xy;
                    }
                    """,
                    "            ",
                )
            } else {
                ""
            }
        val baseUvExpr = if (isEs3) "khrUv(vUv, uKhrBaseXform, uKhrBaseRot)" else "vUv"
        return """
            ${d.header}
            precision mediump float;
            ${d.vIn} vec2 vUv;
            uniform sampler2D uTex;
            uniform vec4 uColor;
            uniform float uTexFlipY;
            uniform float uAlphaCutoff;
            $khrDeclsAndHelper
            ${d.outDecl}
            void main() {
                vec2 baseUv = $baseUvExpr;
                vec2 sampleUv = vec2(baseUv.x, mix(baseUv.y, 1.0 - baseUv.y, uTexFlipY));
                vec4 tex = ${d.texFn}(uTex, sampleUv);
                if (tex.a * uColor.a < uAlphaCutoff) discard;
                ${d.outAssign} = vec4(1.0);
            }
        """.trimIndent()
    }

    private fun shadowDepthMaskedShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec2 aUv;
                uniform mat4 uLightViewProj;
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec2 vUv;
                void main() {
                    ${uvTransformSnippet("                    ")}
                    gl_Position = uLightViewProj * (uModel * vec4(aPosition, 1.0));
                }
            """.trimIndent(),
            fragmentSource = shadowMaskedFragmentShader(d, isEs3),
        )
    }

    private fun shadowRiggedMaskedShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val maxBones = if (isEs3) MAX_GPU_BONES_ES3 else MAX_GPU_BONES_ES2
        val boneDecl =
            if (isEs3) {
                "layout(std140) uniform BoneUniforms { highp mat4 uBones[$maxBones]; };"
            } else {
                "uniform mat4 uBones[$maxBones];"
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec2 aUv;
                ${d.attr} vec4 aJoints;
                ${d.attr} vec4 aWeights;
                $boneDecl
                uniform mat4 uLightViewProj;
                uniform mat4 uModel;
                uniform vec4 uUvTransform;
                uniform vec2 uUvRot;
                ${d.vOut} vec2 vUv;
                void main() {
                    ${skinningSnippet(maxBones, "                    ")}
                    ${uvTransformSnippet("                    ")}
                    gl_Position = uLightViewProj * (uModel * vec4(skinnedPos, 1.0));
                }
            """.trimIndent(),
            fragmentSource = shadowMaskedFragmentShader(d, isEs3),
        )
    }

    private fun godRaysShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val linearDecl = if (isEs3) "uniform float uLinearOutput;" else ""
        val linearHelper = if (isEs3) srgbToLinearSnippet("                ") else ""
        val rayColorExpr =
            if (isEs3) {
                "vec3 rayCol = (uLinearOutput > 0.5) ? srgbToLinear(uRayColor) : uRayColor;"
            } else {
                "vec3 rayCol = uRayColor;"
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec2 aPosition;
                ${d.attr} vec2 aUv;
                ${d.vOut} vec2 vUv;
                void main() {
                    vUv = aUv;
                    gl_Position = vec4(aPosition, 0.0, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} vec2 vUv;
                uniform vec2 uSunScreenPos;
                uniform vec3 uRayColor;
                uniform float uRayStrength;
                uniform ${d.highp} float uTime;
                uniform float uAspect;
                $linearDecl
                ${d.outDecl}
                $linearHelper
                void main() {
                    vec2 delta = vUv - uSunScreenPos;
                    vec2 aspectDelta = vec2(delta.x * uAspect, delta.y);
                    float dist = length(aspectDelta);
                    float angle = atan(aspectDelta.y, aspectDelta.x);
                    // Layered crepuscular light shafts rotating gently with atmospheric drift
                    ${d.highp} float phase1 = angle * 11.0 + uTime * 0.22;
                    ${d.highp} float phase2 = angle * 23.0 - uTime * 0.15 + 1.3;
                    ${d.highp} float phase3 = angle * 7.0 + uTime * 0.09;
                    float shafts1 = sin(phase1) * 0.5 + 0.5;
                    float shafts2 = sin(phase2) * 0.5 + 0.5;
                    float shafts3 = cos(phase3) * 0.5 + 0.5;
                    float rayPattern = pow(shafts1 * 0.45 + shafts2 * 0.35 + shafts3 * 0.20, 2.2);
                    float radialDecay = exp(-dist * 2.15) * (0.45 + 0.95 * rayPattern);
                    float coreGlow = exp(-dist * 7.5) * 0.42;
                    float verticalMask = smoothstep(0.0, 0.28, vUv.y + 0.15);
                    float intensity = clamp((radialDecay + coreGlow) * verticalMask * uRayStrength * 0.52, 0.0, 0.85);
                    $rayColorExpr
                    ${d.outAssign} = vec4(rayCol * intensity, intensity);
                }
            """.trimIndent(),
        )
    }

    private fun postBloomShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec2 aPosition;
                ${d.attr} vec2 aUv;
                ${d.vOut} vec2 vUv;
                void main() {
                    vUv = aUv;
                    gl_Position = vec4(aPosition, 0.0, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} vec2 vUv;
                uniform sampler2D uSceneTex;
                uniform sampler2D uBloomTex;
                uniform ${d.highp} sampler2D uDepthTex;
                uniform sampler2D uDofTex;
                uniform vec2 uTexelSize;
                uniform int uPassMode;
                uniform float uBloomThreshold;
                uniform float uBloomStrength;
                uniform float uExposure;
                uniform int uToneMapper;
                uniform float uGradeExposureEv;
                uniform float uContrast;
                uniform float uSaturation;
                uniform vec2 uWhiteBalance;
                uniform vec4 uShadowsBalance;
                uniform vec4 uMidtonesBalance;
                uniform vec4 uHighlightsBalance;
                uniform vec4 uThreeWayRanges;
                uniform float uDofEnabled;
                uniform ${d.highp} float uDofFocusDistance;
                uniform float uDofCocScale;
                uniform ${d.highp} vec2 uCameraNearFar;
                ${d.outDecl}

                ${acesFilmSnippet("                ")}

                ${linearToSrgbSnippet("                ")}

                vec3 filmicCurve(vec3 x) {
                    vec3 a = x * (0.15 * x + 0.05) + 0.004;
                    vec3 b = x * (0.15 * x + 0.50) + 0.06;
                    vec3 raw = (a / max(b, vec3(0.0001))) - (0.02 / 0.30);
                    float w = ((11.2 * (0.15 * 11.2 + 0.05) + 0.004) / (11.2 * (0.15 * 11.2 + 0.50) + 0.06)) - (0.02 / 0.30);
                    return clamp(raw / max(w, 0.0001), 0.0, 1.0);
                }

                vec3 neutralTone(vec3 x) {
                    vec3 safeX = max(x, vec3(0.0));
                    return clamp(safeX / (vec3(1.0) + safeX * 0.65) * 1.18, 0.0, 1.0);
                }

                vec3 applyToneMap(vec3 x, int curve) {
                    if (curve == 1) return acesFilm(x);
                    if (curve == 2) return filmicCurve(x);
                    if (curve == 3) return clamp(x, 0.0, 1.0);
                    return neutralTone(x);
                }

                ${d.highp} float linearizeDepth(${d.highp} float rawDepth) {
                    ${d.highp} float zNdc = rawDepth * 2.0 - 1.0;
                    ${d.highp} float n = uCameraNearFar.x;
                    ${d.highp} float f = uCameraNearFar.y;
                    return (2.0 * n * f) / max(f + n - zNdc * (f - n), 0.001);
                }

                float computeCoc(vec2 uv) {
                    ${d.highp} float rawDepth = ${d.texFn}(uDepthTex, uv).r;
                    ${d.highp} float linearD = linearizeDepth(rawDepth);
                    ${d.highp} float distDelta = abs(linearD - uDofFocusDistance);
                    return clamp((distDelta / max(uDofFocusDistance, 0.5)) * uDofCocScale, 0.0, 1.0);
                }

                vec3 applyCinematicGrade(vec3 hdr) {
                    vec3 col = max(hdr * uExposure * exp2(uGradeExposureEv), vec3(0.0));
                    float temp = uWhiteBalance.x * 0.22;
                    float tint = uWhiteBalance.y * 0.18;
                    col *= vec3(1.0 + temp + tint * 0.5, 1.0 - tint, 1.0 - temp + tint * 0.5);
                    col = max(col, vec3(0.0));

                    float luma = dot(col, vec3(0.2126, 0.7152, 0.0722));
                    float sWeight = 1.0 - smoothstep(uThreeWayRanges.x, uThreeWayRanges.y, luma);
                    float hWeight = smoothstep(uThreeWayRanges.z, uThreeWayRanges.w, luma);
                    float mWeight = max(0.0, 1.0 - sWeight - hWeight);
                    vec3 sCol = col * uShadowsBalance.rgb + vec3(uShadowsBalance.w * 0.18);
                    vec3 mCol = col * uMidtonesBalance.rgb + vec3(uMidtonesBalance.w * 0.18);
                    vec3 hCol = col * uHighlightsBalance.rgb + vec3(uHighlightsBalance.w * 0.18);
                    col = max(sCol * sWeight + mCol * mWeight + hCol * hWeight, vec3(0.0));

                    vec3 mapped = linearToSrgb(applyToneMap(col, uToneMapper));
                    vec3 contrasted = clamp((mapped - vec3(0.5)) * uContrast + vec3(0.5), 0.0, 1.0);
                    float outLuma = dot(contrasted, vec3(0.2126, 0.7152, 0.0722));
                    return clamp(mix(vec3(outLuma), contrasted, uSaturation), 0.0, 1.0);
                }

                void main() {
                    if (uPassMode == 0) {
                        vec3 c = ${d.texFn}(uSceneTex, vUv).rgb;
                        float luma = dot(c, vec3(0.2126, 0.7152, 0.0722));
                        float soft = clamp((luma - uBloomThreshold * 0.72) / max(0.35, 1.0 - uBloomThreshold * 0.5), 0.0, 1.0);
                        ${d.outAssign} = vec4(c * soft * soft, 1.0);
                    } else if (uPassMode == 1) {
                        vec3 sum = ${d.texFn}(uSceneTex, vUv).rgb * 0.227027;
                        sum += ${d.texFn}(uSceneTex, vUv + uTexelSize * 1.3846).rgb * 0.316216;
                        sum += ${d.texFn}(uSceneTex, vUv - uTexelSize * 1.3846).rgb * 0.316216;
                        sum += ${d.texFn}(uSceneTex, vUv + uTexelSize * 3.2308).rgb * 0.070270;
                        sum += ${d.texFn}(uSceneTex, vUv - uTexelSize * 3.2308).rgb * 0.070270;
                        ${d.outAssign} = vec4(sum, 1.0);
                    } else if (uPassMode == 3 || uPassMode == 4) {
                        float centerCoc = computeCoc(vUv);
                        vec2 stepVec = uTexelSize * (0.65 + centerCoc * 2.6);
                        vec3 sum = ${d.texFn}(uSceneTex, vUv).rgb * 0.227027;
                        sum += ${d.texFn}(uSceneTex, clamp(vUv + stepVec * 1.3846, vec2(0.001), vec2(0.999))).rgb * 0.316216;
                        sum += ${d.texFn}(uSceneTex, clamp(vUv - stepVec * 1.3846, vec2(0.001), vec2(0.999))).rgb * 0.316216;
                        sum += ${d.texFn}(uSceneTex, clamp(vUv + stepVec * 3.2308, vec2(0.001), vec2(0.999))).rgb * 0.070270;
                        sum += ${d.texFn}(uSceneTex, clamp(vUv - stepVec * 3.2308, vec2(0.001), vec2(0.999))).rgb * 0.070270;
                        ${d.outAssign} = vec4(sum, 1.0);
                    } else {
                        vec3 sceneCol = ${d.texFn}(uSceneTex, vUv).rgb;
                        if (uDofEnabled > 0.5) {
                            float coc = computeCoc(vUv);
                            vec3 dofCol = ${d.texFn}(uDofTex, vUv).rgb;
                            sceneCol = mix(sceneCol, dofCol, smoothstep(0.06, 0.85, coc));
                        }
                        vec3 hdr = sceneCol;
                        if (uBloomStrength > 0.001) {
                            vec3 bloomCol = ${d.texFn}(uBloomTex, vUv).rgb;
                            hdr += bloomCol * (uBloomStrength * 0.78);
                        }
                        ${d.outAssign} = vec4(applyCinematicGrade(hdr), 1.0);
                    }
                }
            """.trimIndent(),
        )
    }

    private fun weatherPrecipShader(isEs3: Boolean): GlesShaderPair {
        val d = GlslDialect(isEs3)
        val linearDecl = if (isEs3) "uniform float uLinearOutput;" else ""
        val linearHelper = if (isEs3) srgbToLinearSnippet("                ") else ""
        val tintExpr =
            if (isEs3) {
                "vec3 baseTint = (uLinearOutput > 0.5) ? srgbToLinear(uTint) : uTint;"
            } else {
                "vec3 baseTint = uTint;"
            }
        return GlesShaderPair(
            glslVersionLabel = d.label,
            vertexSource =
            """
                ${d.header}
                precision highp float;
                ${d.attr} vec3 aPosition;
                ${d.attr} vec2 aUv;
                ${d.attr} vec2 aSeed;
                uniform mat4 uViewProj;
                uniform vec3 uCameraPos;
                uniform vec3 uVolumeSize;
                uniform float uTime;
                uniform float uDensity;
                uniform float uFallSpeed;
                uniform vec2 uWindDrift;
                uniform vec2 uDropSize;
                uniform float uSwayAmp;
                ${d.vOut} vec2 vUv;
                ${d.vOut} vec2 vSeed;
                ${d.vOut} vec3 vWorldPos;
                void main() {
                    vUv = aUv;
                    vSeed = aSeed;
                    float dropActive = step(aSeed.x, clamp(uDensity, 0.0, 1.0));
                    vec3 vol = max(uVolumeSize, vec3(4.0));
                    float speedVar = 0.80 + 0.40 * aSeed.y;
                    vec3 baseWorld = aPosition * vol;
                    baseWorld.x += uWindDrift.x * uTime * speedVar;
                    baseWorld.y += uWindDrift.y * uTime * speedVar;
                    baseWorld.z -= uFallSpeed * uTime * speedVar;

                    vec3 rel = mod(baseWorld - uCameraPos + vol * 0.5, vol) - vol * 0.5;
                    float swayPhase = uTime * (1.8 + aSeed.y * 1.4) + aSeed.x * 6.283185;
                    rel.x += sin(swayPhase) * uSwayAmp;
                    rel.y += cos(swayPhase * 0.83) * uSwayAmp;

                    vec3 dropWorld = uCameraPos + rel;
                    vec3 toCam = uCameraPos - dropWorld;
                    float dist = length(toCam);
                    vec3 horizDir = vec3(-toCam.y, toCam.x, 0.0);
                    float hLen = length(horizDir);
                    vec3 rightAxis = (hLen > 0.0001) ? (horizDir / hLen) : vec3(1.0, 0.0, 0.0);
                    vec3 fallVec = vec3(-uWindDrift.x * 0.16, -uWindDrift.y * 0.16, max(uFallSpeed, 1.5));
                    vec3 upAxis = normalize(fallVec);

                    float sizeScale = (0.75 + 0.55 * aSeed.y) * dropActive;
                    float nearKeep = smoothstep(0.65, 1.45, dist);
                    vec3 offset = rightAxis * (aUv.x * uDropSize.x * sizeScale)
                                + upAxis * (aUv.y * uDropSize.y * sizeScale);
                    vec3 finalWorld = dropWorld + offset * nearKeep;
                    vWorldPos = finalWorld;
                    gl_Position = uViewProj * vec4(finalWorld, 1.0);
                }
            """.trimIndent(),
            fragmentSource =
            """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} vec2 vUv;
                ${d.vIn} vec2 vSeed;
                ${d.vIn} ${d.highp} vec3 vWorldPos;
                uniform ${d.highp} vec3 uCameraPos;
                uniform float uDensity;
                uniform float uKind;
                uniform vec3 uTint;
                uniform float uLightningBoost;
                $linearDecl
                ${d.outDecl}
                $linearHelper
                void main() {
                    vec2 c = vUv * 2.0;
                    float dropActive = step(vSeed.x, clamp(uDensity, 0.0, 1.0));
                    float alpha = 0.0;
                    if (uKind < 1.5) {
                        float core = 1.0 - smoothstep(0.15, 0.95, abs(c.x));
                        float tail = 1.0 - smoothstep(0.25, 1.0, abs(c.y));
                        alpha = core * tail * 0.42;
                    } else if (uKind < 2.5) {
                        float r = length(c);
                        alpha = (1.0 - smoothstep(0.15, 0.95, r)) * 0.76;
                    } else {
                        float r = length(vec2(c.x * 1.25, c.y * 0.85));
                        alpha = (1.0 - smoothstep(0.15, 0.95, r)) * 0.52;
                    }
                    ${d.highp} float dist = length(vWorldPos - uCameraPos);
                    float nearFade = smoothstep(0.85, 2.1, dist);
                    float farFade = 1.0 - smoothstep(10.0, 16.5, dist);
                    float finalAlpha = clamp(alpha * dropActive * nearFade * farFade * (0.45 + 0.55 * uDensity), 0.0, 0.85);
                    if (finalAlpha < 0.004) discard;
                    $tintExpr
                    vec3 litTint = baseTint * (1.0 + uLightningBoost * 0.65);
                    ${d.outAssign} = vec4(litTint * finalAlpha, finalAlpha);
                }
            """.trimIndent(),
        )
    }

    private fun litFragmentShader(isEs3: Boolean): String {
        val d = GlslDialect(isEs3)
        if (!isEs3) {
            return """
                ${d.header}
                ${d.fragPrecisionPreamble("                ")}
                ${d.vIn} ${d.highp} vec3 vWorldPos;
                ${d.vIn} vec3 vNormal;
                ${d.vIn} vec2 vUv;
                uniform vec3 uLightDir;
                uniform vec3 uLightColor;
                uniform vec3 uAmbientColor;
                uniform int uLightCount;
                uniform ${d.highp} vec4 uLightPosRange[$MAX_POINT_LIGHTS];
                uniform vec4 uLightColorInt[$MAX_POINT_LIGHTS];
                uniform vec3 uFogColor;
                uniform float uFogDensity;
                uniform float uFogHeightFalloff;
                uniform vec3 uFogInscatterColor;
                uniform float uBloomStrength;
                uniform float uToneMapEnabled;
                uniform float uWaterHeight;
                uniform ${d.highp} vec3 uCameraPos;
                uniform sampler2D uTex;
                uniform float uTexFlipY;
                uniform vec4 uColor;
                uniform float uAlphaCutoff;
                uniform float uGlow;
                uniform float uFullbright;
                uniform vec3 uEmissiveFactor;
                uniform float uEmissiveMask;
                ${acesFilmSnippet("                ")}
                void main() {
                    vec2 sampleUv = vec2(vUv.x, mix(vUv.y, 1.0 - vUv.y, uTexFlipY));
                    vec4 tex = ${d.texFn}(uTex, sampleUv);
                    vec4 base = tex * uColor;
                    if (uAlphaCutoff > 0.0 && base.a < uAlphaCutoff) discard;
                    vec3 n = normalize(vNormal);
                    vec3 lDir = normalize(uLightDir);
                    ${d.highp} vec3 toCam = uCameraPos - vWorldPos;
                    ${d.highp} float dist = length(toCam);
                    vec3 viewDir = toCam / max(dist, 0.001);
                    float ndl = max(dot(n, lDir), 0.0);
                    float hemi = 0.5 + 0.5 * n.z;
                    vec3 halfVec = normalize(lDir + viewDir);
                    float spec = pow(max(dot(n, halfVec), 0.0), 48.0) * (0.16 + 0.12 * ndl);
                    float rim = pow(1.0 - max(dot(n, viewDir), 0.0), 3.0) * 0.11;
                    vec3 accum = uAmbientColor * mix(0.74, 1.14, hemi) + uLightColor * ndl;
                    ${blinnPhongPointLightsSnippet(d.highp, "                    ")}
                    vec3 shaded = base.rgb * accum + uLightColor * spec + uFogColor * rim;
                    vec3 emissive = uEmissiveFactor;
                    if (uEmissiveMask > 0.5) {
                        emissive += base.rgb * tex.a;
                    }
                    vec3 lit = mix(shaded, base.rgb, clamp(uFullbright, 0.0, 1.0)) + emissive + base.rgb * (uGlow * (0.85 + uBloomStrength * 0.55));
                    ${litFogAndToneMapTailSnippet(d.outAssign, "                    ")}
                }
            """.trimIndent()
        }
        return """
            ${d.header}
            ${d.fragPrecisionPreamble("            ")}
            ${d.vIn} ${d.highp} vec3 vWorldPos;
            ${d.vIn} vec3 vNormal;
            ${d.vIn} vec2 vUv;
            ${d.vIn} vec2 vRawUv;
            ${frameUniformsBlock("            ")}
            uniform sampler2D uTex;
            uniform float uTexFlipY;
            uniform sampler2D uNormalMap;
            uniform sampler2D uMetallicRoughnessMap;
            uniform sampler2D uEmissiveMap;
            uniform highp sampler2D uShadowMap;
            uniform highp mat4 uLightViewProj;
            uniform highp vec4 uShadowParams;
            uniform vec4 uColor;
            uniform float uAlphaCutoff;
            uniform float uGlow;
            uniform float uFullbright;
            uniform vec4 uPbrParams;
            uniform vec4 uPbrMapFlags;
            uniform vec4 uPbrMapFlipY;
            uniform float uNormalScale;
            uniform float uOcclusionStrength;
            uniform vec3 uEmissiveFactor;
            uniform float uEmissiveMask;
            uniform float uLegacyNormalUv;
            uniform float uLegacySpecularMode;
            uniform vec3 uSpecColor;
            uniform float uSpecExp;
            uniform float uEnvIntensity;
            uniform vec4 uKhrBaseXform;
            uniform vec2 uKhrBaseRot;
            uniform vec4 uKhrNormalXform;
            uniform vec2 uKhrNormalRot;
            uniform vec4 uKhrMrXform;
            uniform vec2 uKhrMrRot;
            uniform vec4 uKhrEmissiveXform;
            uniform vec2 uKhrEmissiveRot;
            ${d.outDecl}

            ${acesFilmSnippet("            ")}

            vec2 teUv(vec2 uv, vec2 repeat, vec2 offset, vec2 rot) {
                vec2 centered = uv - vec2(0.5);
                return vec2(centered.x * rot.x - centered.y * rot.y, centered.x * rot.y + centered.y * rot.x) * repeat + vec2(0.5) + offset;
            }

            vec2 khrUv(vec2 uv, vec4 xform, vec2 rot) {
                vec2 kuv = uv * xform.zw;
                return vec2(kuv.x * rot.x + kuv.y * rot.y, -kuv.x * rot.y + kuv.y * rot.x) + xform.xy;
            }

            ${srgbToLinearSnippet("            ")}

            ${linearToSrgbSnippet("            ")}

            mat3 cotangentFrame(vec3 N, highp vec3 p, highp vec2 uv) {
                highp vec3 dp1 = dFdx(p);
                highp vec3 dp2 = dFdy(p);
                highp vec2 duv1 = dFdx(uv);
                highp vec2 duv2 = dFdy(uv);
                highp vec3 dp2perp = cross(dp2, N);
                highp vec3 dp1perp = cross(N, dp1);
                highp vec3 T = dp2perp * duv1.x + dp1perp * duv2.x;
                highp vec3 B = dp2perp * duv1.y + dp1perp * duv2.y;
                highp float invmax = inversesqrt(max(dot(T, T), dot(B, B)) + 1e-8);
                return mat3(T * invmax, B * invmax, N);
            }

            ${sampleShadowPcfSnippet("            ")}

            vec3 evalPbrLightF0(vec3 N, vec3 V, vec3 L, vec3 radiance, vec3 albedo, float metallic, float roughness, vec3 F0) {
                float NdotL = max(dot(N, L), 0.0);
                if (NdotL <= 0.0) return vec3(0.0);
                vec3 H = normalize(V + L);
                float NdotV = max(dot(N, V), 0.001);
                float NdotH = max(dot(N, H), 0.0);
                float HdotV = max(dot(H, V), 0.0);
                vec3 F = F0 + (vec3(1.0) - F0) * pow(1.0 - HdotV, 5.0);
                float a = roughness * roughness;
                float a2 = max(a * a, 0.0001);
                float denomD = NdotH * NdotH * (a2 - 1.0) + 1.0;
                float D = a2 / max(3.14159265 * denomD * denomD, 0.0001);
                float k = (roughness + 1.0) * (roughness + 1.0) * 0.125;
                float gV = NdotV / (NdotV * (1.0 - k) + k);
                float gL = NdotL / (NdotL * (1.0 - k) + k);
                float G = gV * gL;
                vec3 spec = (D * G * F) / max(4.0 * NdotV * NdotL, 0.001);
                vec3 kD = (vec3(1.0) - F) * (1.0 - metallic);
                return (kD * albedo / 3.14159265 + spec) * radiance * NdotL;
            }

            vec3 evalPbrLight(vec3 N, vec3 V, vec3 L, vec3 radiance, vec3 albedo, float metallic, float roughness) {
                return evalPbrLightF0(N, V, L, radiance, albedo, metallic, roughness, mix(vec3(0.04), albedo, metallic));
            }

            void main() {
                vec2 baseUv = (uPbrParams.z > 0.5) ? khrUv(vUv, uKhrBaseXform, uKhrBaseRot) : vUv;
                vec2 baseSampleUv = vec2(baseUv.x, mix(baseUv.y, 1.0 - baseUv.y, uTexFlipY));
                vec4 tex = ${d.texFn}(uTex, baseSampleUv);
                vec4 base = tex * uColor;
                if (uAlphaCutoff > 0.0 && base.a < uAlphaCutoff) discard;
                vec3 geomN = normalize(vNormal);
                if (!gl_FrontFacing) geomN = -geomN;
                vec3 n = geomN;
                float normalAlpha = 1.0;
                if (uPbrMapFlags.x > 0.5) {
                    vec2 normUv = (uLegacyNormalUv > 0.5)
                        ? teUv(vRawUv, uKhrNormalXform.zw, uKhrNormalXform.xy, uKhrNormalRot)
                        : khrUv(vUv, uKhrNormalXform, uKhrNormalRot);
                    vec2 normSampleUv = vec2(normUv.x, mix(normUv.y, 1.0 - normUv.y, uPbrMapFlipY.x));
                    vec4 normalSample = ${d.texFn}(uNormalMap, normSampleUv);
                    normalAlpha = normalSample.a;
                    vec3 mapN = normalSample.xyz * 2.0 - 1.0;
                    mapN.xy *= uNormalScale;
                    mat3 tbn = cotangentFrame(geomN, vWorldPos, normUv);
                    n = normalize(tbn * mapN);
                }
                vec3 lDir = normalize(uLightDir);
                highp vec3 toCam = uCameraPos - vWorldPos;
                highp float dist = length(toCam);
                vec3 viewDir = toCam / max(dist, 0.001);
                float ndl = max(dot(n, lDir), 0.0);
                float shadow = sampleShadowPcf(vWorldPos, ndl);
                float hemi = 0.5 + 0.5 * n.z;

                vec3 emissive = uEmissiveFactor;
                if (uPbrMapFlags.z > 0.5) {
                    vec2 emUv = khrUv(vUv, uKhrEmissiveXform, uKhrEmissiveRot);
                    vec2 emSampleUv = vec2(emUv.x, mix(emUv.y, 1.0 - emUv.y, uPbrMapFlipY.z));
                    emissive *= srgbToLinear(${d.texFn}(uEmissiveMap, emSampleUv).rgb);
                }

                vec3 fogLin = srgbToLinear(uFogColor);
                vec3 fogInscatterLin = srgbToLinear(uFogInscatterColor);

                vec3 lit;
                if (uPbrParams.z > 0.5) {
                    float ao = 1.0;
                    float roughness = clamp(uPbrParams.y, 0.04, 1.0);
                    float metallic = clamp(uPbrParams.x, 0.0, 1.0);
                    vec3 albedoLin = srgbToLinear(clamp(tex.rgb, 0.0, 1.0)) * uColor.rgb;
                    vec3 F0 = mix(vec3(0.04), albedoLin, metallic);
                    if (uLegacySpecularMode > 0.5) {
                        vec4 specSample = vec4(1.0);
                        if (uPbrMapFlags.y > 0.5) {
                            vec2 specUv = teUv(vRawUv, uKhrMrXform.zw, uKhrMrXform.xy, uKhrMrRot);
                            vec2 specSampleUv = vec2(specUv.x, mix(specUv.y, 1.0 - specUv.y, uPbrMapFlipY.y));
                            specSample = ${d.texFn}(uMetallicRoughnessMap, specSampleUv);
                        }
                        vec3 specTint = specSample.rgb * uSpecColor;
                        float specPeak = clamp(max(specTint.r, max(specTint.g, specTint.b)), 0.0, 1.0);
                        float gloss = clamp(uSpecExp * normalAlpha * specPeak, 0.0, 1.0);
                        float env = clamp(uEnvIntensity * specSample.a, 0.0, 1.0);
                        roughness = clamp((1.0 - gloss) * (1.0 - 0.5 * env), 0.08, 1.0);
                        metallic = 0.0;
                        float reflectance = clamp(0.5 * specPeak + 0.5 * env, 0.0, 1.0);
                        float f0Scalar = 0.16 * reflectance * reflectance;
                        vec3 specChroma = (specPeak > 0.001) ? (specTint / specPeak) : vec3(1.0);
                        F0 = vec3(f0Scalar) * srgbToLinear(clamp(specChroma, 0.0, 1.0));
                    } else if (uPbrMapFlags.y > 0.5) {
                        vec2 mrUv = khrUv(vUv, uKhrMrXform, uKhrMrRot);
                        vec2 mrSampleUv = vec2(mrUv.x, mix(mrUv.y, 1.0 - mrUv.y, uPbrMapFlipY.y));
                        vec3 mr = ${d.texFn}(uMetallicRoughnessMap, mrSampleUv).rgb;
                        ao = mix(1.0, mr.r, uOcclusionStrength);
                        roughness = clamp(mr.g * uPbrParams.y, 0.04, 1.0);
                        metallic = clamp(mr.b * uPbrParams.x, 0.0, 1.0);
                        F0 = mix(vec3(0.04), albedoLin, metallic);
                    }
                    if (uEmissiveMask > 0.5) {
                        emissive += albedoLin * tex.a;
                    }
                    vec3 direct = evalPbrLightF0(n, viewDir, lDir, uLightColor * (2.2 * shadow), albedoLin, metallic, roughness, F0);
                    for (int i = 0; i < $MAX_POINT_LIGHTS; i++) {
                        if (i >= uLightCount) break;
                        highp vec3 toLight = uLightPosRange[i].xyz - vWorldPos;
                        highp float radius = max(uLightPosRange[i].w, 0.1);
                        highp float d = length(toLight);
                        if (d < radius) {
                            float att = 1.0 - (d / radius);
                            att = att * att;
                            vec3 pDir = toLight / max(d, 0.001);
                            direct += evalPbrLightF0(n, viewDir, pDir, uLightColorInt[i].rgb * (uLightColorInt[i].a * att * 2.2), albedoLin, metallic, roughness, F0);
                        }
                    }
                    vec3 ambEnv = uAmbientColor * mix(0.68, 1.18, hemi) * ao;
                    float ndv = max(dot(n, viewDir), 0.0);
                    vec3 Fenv = F0 + (max(vec3(1.0 - roughness), F0) - F0) * pow(1.0 - ndv, 5.0);
                    vec3 envDiff = (vec3(1.0) - Fenv) * (1.0 - metallic) * albedoLin * ambEnv;
                    vec3 envSpec = Fenv * mix(uAmbientColor, fogLin, 0.45) * (1.0 - roughness * 0.7) * ao;
                    vec3 pbrLin = envDiff + envSpec + direct;
                    lit = mix(pbrLin, albedoLin, clamp(uFullbright, 0.0, 1.0)) + emissive + albedoLin * (uGlow * (0.85 + uBloomStrength * 0.55));
                } else {
                    base.rgb = srgbToLinear(tex.rgb) * srgbToLinear(uColor.rgb);
                    if (uEmissiveMask > 0.5) {
                        emissive += base.rgb * tex.a;
                    }
                    vec3 halfVec = normalize(lDir + viewDir);
                    float spec = pow(max(dot(n, halfVec), 0.0), 48.0) * (0.16 + 0.12 * ndl) * shadow;
                    float rim = pow(1.0 - max(dot(n, viewDir), 0.0), 3.0) * 0.11;
                    vec3 accum = uAmbientColor * mix(0.74, 1.14, hemi) + uLightColor * (ndl * shadow);
                    ${blinnPhongPointLightsSnippet(d.highp, "                    ")}
                    vec3 shaded = base.rgb * accum + uLightColor * spec + fogLin * rim;
                    lit = mix(shaded, base.rgb, clamp(uFullbright, 0.0, 1.0)) + emissive + base.rgb * (uGlow * (0.85 + uBloomStrength * 0.55));
                }
                ${litFogAndToneMapTailSnippet(d.outAssign, "                ", linearSpace = true)}
            }
        """.trimIndent()
    }
}

/** One linked GLES program with cached attribute, uniform, and ES 3.0 UBO binding metadata. */
internal class GlesProgram(
    val id: GlesShaderProgramId,
    val handle: Int,
    val glslVersionLabel: String,
    val maxBones: Int,
    val usesFrameUbo: Boolean = false,
    val usesBoneUbo: Boolean = false,
) {
    private val uniformCache = HashMap<String, Int>()
    private val attribCache = HashMap<String, Int>()

    // Cached per-draw uniform locations (populated once after linking via resolveDrawLocations()).
    var uBonesLoc: Int = -1
        private set
    var uPbrParamsLoc: Int = -1
        private set
    var uPbrMapFlagsLoc: Int = -1
        private set
    var uPbrMapFlipYLoc: Int = -1
        private set
    var uNormalScaleLoc: Int = -1
        private set
    var uOcclusionStrengthLoc: Int = -1
        private set
    var uKhrBaseXformLoc: Int = -1
        private set
    var uKhrBaseRotLoc: Int = -1
        private set
    var uKhrNormalXformLoc: Int = -1
        private set
    var uKhrNormalRotLoc: Int = -1
        private set
    var uKhrMrXformLoc: Int = -1
        private set
    var uKhrMrRotLoc: Int = -1
        private set
    var uKhrEmissiveXformLoc: Int = -1
        private set
    var uKhrEmissiveRotLoc: Int = -1
        private set
    var uEmissiveFactorLoc: Int = -1
        private set
    var uEmissiveMaskLoc: Int = -1
        private set
    var uLegacyNormalUvLoc: Int = -1
        private set
    var uLegacySpecularModeLoc: Int = -1
        private set
    var uSpecColorLoc: Int = -1
        private set
    var uSpecExpLoc: Int = -1
        private set
    var uEnvIntensityLoc: Int = -1
        private set
    var uModelLoc: Int = -1
        private set
    var uColorLoc: Int = -1
        private set
    var uUvTransformLoc: Int = -1
        private set
    var uUvRotLoc: Int = -1
        private set
    var uTexFlipYLoc: Int = -1
        private set
    var uAlphaCutoffLoc: Int = -1
        private set
    var uGlowLoc: Int = -1
        private set
    var uFullbrightLoc: Int = -1
        private set

    // Cached vertex attribute locations for the ES 2.0 VBO fallback path.
    var aPositionLoc: Int = -1
        private set
    var aNormalLoc: Int = -1
        private set
    var aUvLoc: Int = -1
        private set
    var aJointsLoc: Int = -1
        private set
    var aWeightsLoc: Int = -1
        private set

    /**
     * Resolve and cache all per-draw uniform and vertex attribute locations once after linking.
     * Kept out of the constructor so JVM unit tests can construct [GlesProgram] without an EGL context.
     */
    fun resolveDrawLocations(
        uniformLookup: (String) -> Int = ::uniform,
        attribLookup: (String) -> Int = ::attrib,
    ) {
        uBonesLoc = uniformLookup("uBones")
        uPbrParamsLoc = uniformLookup("uPbrParams")
        uPbrMapFlagsLoc = uniformLookup("uPbrMapFlags")
        uPbrMapFlipYLoc = uniformLookup("uPbrMapFlipY")
        uNormalScaleLoc = uniformLookup("uNormalScale")
        uOcclusionStrengthLoc = uniformLookup("uOcclusionStrength")
        uKhrBaseXformLoc = uniformLookup("uKhrBaseXform")
        uKhrBaseRotLoc = uniformLookup("uKhrBaseRot")
        uKhrNormalXformLoc = uniformLookup("uKhrNormalXform")
        uKhrNormalRotLoc = uniformLookup("uKhrNormalRot")
        uKhrMrXformLoc = uniformLookup("uKhrMrXform")
        uKhrMrRotLoc = uniformLookup("uKhrMrRot")
        uKhrEmissiveXformLoc = uniformLookup("uKhrEmissiveXform")
        uKhrEmissiveRotLoc = uniformLookup("uKhrEmissiveRot")
        uEmissiveFactorLoc = uniformLookup("uEmissiveFactor")
        uEmissiveMaskLoc = uniformLookup("uEmissiveMask")
        uLegacyNormalUvLoc = uniformLookup("uLegacyNormalUv")
        uLegacySpecularModeLoc = uniformLookup("uLegacySpecularMode")
        uSpecColorLoc = uniformLookup("uSpecColor")
        uSpecExpLoc = uniformLookup("uSpecExp")
        uEnvIntensityLoc = uniformLookup("uEnvIntensity")
        uModelLoc = uniformLookup("uModel")
        uColorLoc = uniformLookup("uColor")
        uUvTransformLoc = uniformLookup("uUvTransform")
        uUvRotLoc = uniformLookup("uUvRot")
        uTexFlipYLoc = uniformLookup("uTexFlipY")
        uAlphaCutoffLoc = uniformLookup("uAlphaCutoff")
        uGlowLoc = uniformLookup("uGlow")
        uFullbrightLoc = uniformLookup("uFullbright")

        aPositionLoc = attribLookup("aPosition")
        aNormalLoc = attribLookup("aNormal")
        aUvLoc = attribLookup("aUv")
        aJointsLoc = attribLookup("aJoints")
        aWeightsLoc = attribLookup("aWeights")
    }

    fun use() {
        GLES20.glUseProgram(handle)
    }

    fun uniform(name: String): Int = uniformCache.getOrPut(name) {
        val direct = GLES20.glGetUniformLocation(handle, name)
        if (direct >= 0) direct else GLES20.glGetUniformLocation(handle, "$name[0]")
    }

    fun attrib(name: String): Int = attribCache.getOrPut(name) { GLES20.glGetAttribLocation(handle, name) }

    fun destroy() {
        if (handle != 0) GLES20.glDeleteProgram(handle)
        uniformCache.clear()
        attribCache.clear()
        uBonesLoc = -1
        uPbrParamsLoc = -1
        uPbrMapFlagsLoc = -1
        uPbrMapFlipYLoc = -1
        uNormalScaleLoc = -1
        uOcclusionStrengthLoc = -1
        uKhrBaseXformLoc = -1
        uKhrBaseRotLoc = -1
        uKhrNormalXformLoc = -1
        uKhrNormalRotLoc = -1
        uKhrMrXformLoc = -1
        uKhrMrRotLoc = -1
        uKhrEmissiveXformLoc = -1
        uKhrEmissiveRotLoc = -1
        uEmissiveFactorLoc = -1
        uEmissiveMaskLoc = -1
        uLegacyNormalUvLoc = -1
        uLegacySpecularModeLoc = -1
        uSpecColorLoc = -1
        uSpecExpLoc = -1
        uEnvIntensityLoc = -1
        uModelLoc = -1
        uColorLoc = -1
        uUvTransformLoc = -1
        uUvRotLoc = -1
        uTexFlipYLoc = -1
        uAlphaCutoffLoc = -1
        uGlowLoc = -1
        uFullbrightLoc = -1
        aPositionLoc = -1
        aNormalLoc = -1
        aUvLoc = -1
        aJointsLoc = -1
        aWeightsLoc = -1
    }
}

/** Manages ES 3.0 std140 UBO buffers for per-frame camera/lighting/fog and bone palettes. */
internal class GlesUniformBuffers {
    private var frameUbo = 0
    private var boneUbo = 0
    private val frameArray = FloatArray(GlesShaderCatalog.FRAME_UBO_FLOATS)
    private val frameBuf =
        ByteBuffer
            .allocateDirect(GlesShaderCatalog.FRAME_UBO_FLOATS * 4)
            .order(ByteOrder.nativeOrder())
    private val boneBuf =
        ByteBuffer
            .allocateDirect(GlesShaderCatalog.MAX_GPU_BONES_ES3 * 64)
            .order(ByteOrder.nativeOrder())

    val isReady: Boolean get() = frameUbo != 0 && boneUbo != 0

    fun init() {
        if (frameUbo != 0) return
        val ids = IntArray(2)
        GLES20.glGenBuffers(2, ids, 0)
        frameUbo = ids[0]
        boneUbo = ids[1]
        if (frameUbo != 0) {
            GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, frameUbo)
            GLES20.glBufferData(
                GLES30.GL_UNIFORM_BUFFER,
                GlesShaderCatalog.FRAME_UBO_FLOATS * 4,
                null,
                GLES30.GL_DYNAMIC_DRAW,
            )
        }
        if (boneUbo != 0) {
            GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, boneUbo)
            GLES20.glBufferData(
                GLES30.GL_UNIFORM_BUFFER,
                GlesShaderCatalog.MAX_GPU_BONES_ES3 * 64,
                null,
                GLES30.GL_DYNAMIC_DRAW,
            )
        }
        GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, 0)
    }

    fun uploadFrame(
        viewProj: FloatArray,
        fogColor: FloatArray,
        waterHeight: Float,
        fogDensity: Float,
        fogHeightFalloff: Float,
        bloomStrength: Float,
        toneMapEnabled: Float,
        fogInscatter: FloatArray,
        camPos: FloatArray,
        lightCount: Int,
        lightDir: FloatArray,
        lightColor: FloatArray,
        ambientColor: FloatArray,
        lightPosRange: FloatArray,
        lightColorInt: FloatArray,
    ) {
        if (frameUbo == 0) return
        System.arraycopy(viewProj, 0, frameArray, 0, 16)
        frameArray[16] = fogColor[0]
        frameArray[17] = fogColor[1]
        frameArray[18] = fogColor[2]
        frameArray[19] =
            waterHeight
        frameArray[20] = fogDensity
        frameArray[21] = fogHeightFalloff
        frameArray[22] = bloomStrength
        frameArray[23] =
            toneMapEnabled
        frameArray[24] = fogInscatter[0]
        frameArray[25] = fogInscatter[1]
        frameArray[26] = fogInscatter[2]
        frameArray[27] =
            0f
        frameArray[28] = camPos[0]
        frameArray[29] = camPos[1]
        frameArray[30] = camPos[2]
        frameArray[31] =
            lightCount.toFloat()
        frameArray[32] = lightDir[0]
        frameArray[33] = lightDir[1]
        frameArray[34] = lightDir[2]
        frameArray[35] = 0f
        frameArray[36] = lightColor[0]
        frameArray[37] = lightColor[1]
        frameArray[38] = lightColor[2]
        frameArray[39] =
            0f
        frameArray[40] = ambientColor[0]
        frameArray[41] = ambientColor[1]
        frameArray[42] = ambientColor[2]
        frameArray[43] =
            0f
        val posCount = minOf(lightPosRange.size, GlesShaderCatalog.MAX_POINT_LIGHTS * 4)
        System.arraycopy(lightPosRange, 0, frameArray, 44, posCount)
        val colCount = minOf(lightColorInt.size, GlesShaderCatalog.MAX_POINT_LIGHTS * 4)
        System.arraycopy(lightColorInt, 0, frameArray, 76, colCount)

        frameBuf.clear()
        frameBuf.asFloatBuffer().put(frameArray)
        frameBuf.limit(GlesShaderCatalog.FRAME_UBO_FLOATS * 4)
        GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, frameUbo)
        GLES20.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, GlesShaderCatalog.FRAME_UBO_FLOATS * 4, frameBuf)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, GlesShaderCatalog.UBO_FRAME_BINDING, frameUbo)
        GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, 0)
    }

    fun uploadBones(
        boneMatrices: FloatArray,
        boneCount: Int,
    ) {
        if (boneUbo == 0 || boneCount <= 0) return
        val clampedBones = boneCount.coerceAtMost(GlesShaderCatalog.MAX_GPU_BONES_ES3)
        val floatCount = minOf(clampedBones * 16, boneMatrices.size)
        val byteCount = floatCount * 4
        boneBuf.clear()
        boneBuf.asFloatBuffer().put(boneMatrices, 0, floatCount)
        boneBuf.limit(byteCount)
        GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, boneUbo)
        GLES20.glBufferSubData(GLES30.GL_UNIFORM_BUFFER, 0, byteCount, boneBuf)
        GLES30.glBindBufferBase(GLES30.GL_UNIFORM_BUFFER, GlesShaderCatalog.UBO_BONE_BINDING, boneUbo)
        GLES20.glBindBuffer(GLES30.GL_UNIFORM_BUFFER, 0)
    }

    fun resetAfterContextLoss() {
        frameUbo = 0
        boneUbo = 0
    }

    fun destroy() {
        if (frameUbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(frameUbo), 0)
        if (boneUbo != 0) GLES20.glDeleteBuffers(1, intArrayOf(boneUbo), 0)
        frameUbo = 0
        boneUbo = 0
    }
}

/**
 * Compiles, links, and caches all OpenGL ES shader programs with automatic ES 3.0 -> ES 2.0
 * per-program fallback, canonical attribute slot binding, ES 3.0 UBO binding, staged core vs.
 * deferred compilation, and [MaterialCompileRecord] diagnostics tracking.
 */
internal class GlesShaderLibrary(
    private val preferEs3: Boolean,
    private val compilerDelegate: ((GlesShaderProgramId) -> Pair<GlesProgram?, MaterialCompileRecord>)? = null,
) {
    private val programs = HashMap<GlesShaderProgramId, GlesProgram>()
    private val attempted = HashSet<GlesShaderProgramId>()
    private val records = LinkedHashMap<GlesShaderProgramId, MaterialCompileRecord>()
    private var frameCompileBudget: Int = Int.MAX_VALUE
    private var compilesThisFrame: Int = 0

    /** True while any deferred shader program has not yet been compiled or attempted. */
    val hasPendingDeferredPrograms: Boolean
        get() = DEFERRED_PROGRAMS.any { it !in attempted }

    /**
     * Compile only the 4 core first-frame shaders (`SKY`, `TERRAIN`, `PRIM_LIT`, `PRIM_UNLIT`)
     * during `surfaceCreated` so GL initialization completes without multi-shader frame stalls.
     */
    fun compileCore() {
        for (id in CORE_PROGRAMS) {
            if (id !in attempted) {
                compileProgram(id)
            }
        }
    }

    /** Eagerly compile any remaining unattempted shader programs. */
    fun compileAll() {
        for (id in GlesShaderProgramId.entries) {
            if (id !in attempted) {
                compileProgram(id)
            }
        }
    }

    /**
     * Reset the per-frame lazy compilation budget at the start of a GL frame.
     * Limits on-demand + warmup compiles to [maxCompilesPerFrame] (default 2) so deferred
     * shaders stream in smoothly without dropping frames.
     */
    fun beginFrame(maxCompilesPerFrame: Int = DEFAULT_FRAME_COMPILE_BUDGET) {
        frameCompileBudget = maxCompilesPerFrame.coerceAtLeast(0)
        compilesThisFrame = 0
    }

    /**
     * Compile up to [maxPrograms] unattempted deferred shaders within the current frame's
     * compile budget. Returns the number of programs compiled in this call.
     */
    fun warmUpNext(maxPrograms: Int = DEFAULT_WARMUP_PER_FRAME): Int {
        if (!hasPendingDeferredPrograms || maxPrograms <= 0) return 0
        val remainingBudget = (frameCompileBudget - compilesThisFrame).coerceAtLeast(0)
        val limit = minOf(maxPrograms, remainingBudget)
        if (limit <= 0) return 0
        var compiled = 0
        for (id in DEFERRED_PROGRAMS) {
            if (compiled >= limit) break
            if (id !in attempted) {
                compileProgram(id)
                compilesThisFrame++
                compiled++
            }
        }
        return compiled
    }

    /** Non-compiling lookup for capability checks or diagnostics. */
    fun peek(id: GlesShaderProgramId): GlesProgram? = programs[id]

    /** Expected max bone count for GPU skinning without forcing premature shader compilation. */
    fun maxBonesForRiggedMesh(): Int = programs[GlesShaderProgramId.RIGGED_MESH]?.maxBones
        ?: if (preferEs3) GlesShaderCatalog.MAX_GPU_BONES_ES3 else GlesShaderCatalog.MAX_GPU_BONES_ES2

    /**
     * Return the compiled program for [id], compiling it lazily on demand if it has not yet
     * been attempted and the current frame's compile budget allows.
     */
    operator fun get(id: GlesShaderProgramId): GlesProgram? {
        programs[id]?.let { return it }
        if (id in attempted) return null
        if (compilesThisFrame < frameCompileBudget) {
            compileProgram(id)
            compilesThisFrame++
        }
        return programs[id]
    }

    fun compileRecords(): List<MaterialCompileRecord> = records.values.toList()

    fun destroy() {
        for (p in programs.values) p.destroy()
        programs.clear()
        attempted.clear()
        records.clear()
    }

    private fun compileProgram(id: GlesShaderProgramId) {
        attempted += id
        val delegate = compilerDelegate
        if (delegate != null) {
            val (program, record) = delegate(id)
            if (program != null) {
                programs[id] = program
            }
            records[id] = record
            return
        }

        val t0 = SystemClock.elapsedRealtime()
        if (preferEs3) {
            val es3 = GlesShaderCatalog.shaderPair(id, useEs3 = true)
            val (handle, err) = linkPair(id, es3)
            if (handle != 0) {
                var usesFrameUbo = false
                var usesBoneUbo = false
                val frameBlock = GLES30.glGetUniformBlockIndex(handle, "FrameUniforms")
                if (frameBlock >= 0 && frameBlock != GLES30.GL_INVALID_INDEX) {
                    GLES30.glUniformBlockBinding(handle, frameBlock, GlesShaderCatalog.UBO_FRAME_BINDING)
                    usesFrameUbo = true
                }
                val boneBlock = GLES30.glGetUniformBlockIndex(handle, "BoneUniforms")
                if (boneBlock >= 0 && boneBlock != GLES30.GL_INVALID_INDEX) {
                    GLES30.glUniformBlockBinding(handle, boneBlock, GlesShaderCatalog.UBO_BONE_BINDING)
                    usesBoneUbo = true
                }
                val program =
                    GlesProgram(
                        id = id,
                        handle = handle,
                        glslVersionLabel = es3.glslVersionLabel,
                        maxBones = GlesShaderCatalog.MAX_GPU_BONES_ES3,
                        usesFrameUbo = usesFrameUbo,
                        usesBoneUbo = usesBoneUbo,
                    )
                program.resolveDrawLocations()
                programs[id] = program
                records[id] =
                    MaterialCompileRecord(
                        name = id.programName,
                        source = es3.glslVersionLabel,
                        sizeBytes = es3.vertexSource.length + es3.fragmentSource.length,
                        compileMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L),
                        error = null,
                    )
                return
            }
            // Fall back cleanly to GLSL ES 2.0 on drivers that reject an ES 3.0 shader.
            val es2 = GlesShaderCatalog.shaderPair(id, useEs3 = false)
            val (fallbackHandle, fallbackErr) = linkPair(id, es2)
            if (fallbackHandle != 0) {
                val fallbackProgram =
                    GlesProgram(
                        id,
                        fallbackHandle,
                        "${es2.glslVersionLabel}_fallback",
                        GlesShaderCatalog.MAX_GPU_BONES_ES2,
                    )
                fallbackProgram.resolveDrawLocations()
                programs[id] = fallbackProgram
                records[id] =
                    MaterialCompileRecord(
                        name = id.programName,
                        source = "${es2.glslVersionLabel}_fallback",
                        sizeBytes = es2.vertexSource.length + es2.fragmentSource.length,
                        compileMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L),
                        error = err?.let { "ES3 fallback: $it" },
                    )
                return
            }
            records[id] =
                MaterialCompileRecord(
                    name = id.programName,
                    source = es2.glslVersionLabel,
                    sizeBytes = es2.vertexSource.length + es2.fragmentSource.length,
                    compileMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L),
                    error = fallbackErr ?: err ?: "Unknown link failure",
                )
            return
        }

        val es2 = GlesShaderCatalog.shaderPair(id, useEs3 = false)
        val (handle, err) = linkPair(id, es2)
        if (handle != 0) {
            val program = GlesProgram(id, handle, es2.glslVersionLabel, GlesShaderCatalog.MAX_GPU_BONES_ES2)
            program.resolveDrawLocations()
            programs[id] = program
        }
        records[id] =
            MaterialCompileRecord(
                name = id.programName,
                source = es2.glslVersionLabel,
                sizeBytes = es2.vertexSource.length + es2.fragmentSource.length,
                compileMs = (SystemClock.elapsedRealtime() - t0).coerceAtLeast(0L),
                error = err,
            )
    }

    companion object {
        const val DEFAULT_FRAME_COMPILE_BUDGET: Int = 2
        const val DEFAULT_WARMUP_PER_FRAME: Int = 1

        /** Core shaders compiled synchronously in `surfaceCreated` for immediate first-frame geometry. */
        val CORE_PROGRAMS: List<GlesShaderProgramId> =
            listOf(
                GlesShaderProgramId.SKY,
                GlesShaderProgramId.TERRAIN,
                GlesShaderProgramId.PRIM_LIT,
                GlesShaderProgramId.PRIM_UNLIT,
            )

        /** Remaining deferred shaders compiled lazily on demand or budgeted across early frames. */
        val DEFERRED_PROGRAMS: List<GlesShaderProgramId> =
            listOf(
                GlesShaderProgramId.WATER,
                GlesShaderProgramId.RIGGED_MESH,
                GlesShaderProgramId.HUD,
                GlesShaderProgramId.PARTICLE,
                GlesShaderProgramId.SHADOW_DEPTH,
                GlesShaderProgramId.SHADOW_RIGGED,
                GlesShaderProgramId.SHADOW_DEPTH_MASKED,
                GlesShaderProgramId.SHADOW_RIGGED_MASKED,
                GlesShaderProgramId.POST_BLOOM,
                GlesShaderProgramId.GOD_RAYS,
                GlesShaderProgramId.WEATHER_PRECIP,
            )
    }

    private fun linkPair(
        id: GlesShaderProgramId,
        pair: GlesShaderPair,
    ): Pair<Int, String?> {
        val vs = compileStage(GLES20.GL_VERTEX_SHADER, pair.vertexSource)
        if (vs.first == 0) return 0 to "VS: ${vs.second}"
        val fs = compileStage(GLES20.GL_FRAGMENT_SHADER, pair.fragmentSource)
        if (fs.first == 0) {
            GLES20.glDeleteShader(vs.first)
            return 0 to "FS: ${fs.second}"
        }
        val prog = GLES20.glCreateProgram()
        if (prog == 0) {
            GLES20.glDeleteShader(vs.first)
            GLES20.glDeleteShader(fs.first)
            return 0 to "glCreateProgram returned 0"
        }
        GLES20.glAttachShader(prog, vs.first)
        GLES20.glAttachShader(prog, fs.first)
        for (attr in GlesShaderCatalog.requiredAttributes(id)) {
            val loc = GlesShaderCatalog.canonicalAttribLocation(attr)
            if (loc >= 0) GLES20.glBindAttribLocation(prog, loc, attr)
        }
        GLES20.glLinkProgram(prog)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        GLES20.glDeleteShader(vs.first)
        GLES20.glDeleteShader(fs.first)
        if (status[0] == 0) {
            val log = GLES20.glGetProgramInfoLog(prog)
            GLES20.glDeleteProgram(prog)
            return 0 to "Link: $log"
        }
        return prog to null
    }

    private fun compileStage(
        stage: Int,
        source: String,
    ): Pair<Int, String?> {
        val shader = GLES20.glCreateShader(stage)
        if (shader == 0) return 0 to "glCreateShader returned 0"
        GLES20.glShaderSource(shader, source)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            val log = GLES20.glGetShaderInfoLog(shader)
            GLES20.glDeleteShader(shader)
            return 0 to log
        }
        return shader to null
    }
}
