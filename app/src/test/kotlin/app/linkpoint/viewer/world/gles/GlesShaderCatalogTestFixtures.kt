package app.linkpoint.viewer.world.gles

internal object GlesShaderCatalogTestFixtures {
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
                "uLightCount",
                "uFogColor",
                "uFogDensity",
                "uFogHeightFalloff",
                "uFogInscatterColor",
                "uWaterHeight",
                "uWaterFogColor",
                "uWaterFogDensity",
                "uWaterFogKS",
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
                "uWaterFogColor",
                "uWaterFogDensity",
                "uWaterFogKS",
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
                "uWaterFogColor",
                "uWaterFogDensity",
                "uWaterFogKS",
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
                "uWaterFogColor",
                "uWaterFogDensity",
                "uWaterFogKS",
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
            listOf(
                "uViewProj",
                "uTex",
                "uTexFlipY",
                "uLightDir",
                "uLightColor",
                "uAmbientColor",
                "uBloomStrength",
            )
        }

        GlesShaderProgramId.HUD -> {
            listOf(
                "uOrthoProj",
                "uModel",
                "uTex",
                "uTexFlipY",
                "uEmissiveMap",
                "uPbrMapFlipY",
                "uColor",
                "uUvTransform",
                "uUvRot",
                "uAlphaCutoff",
                "uKhrBaseXform",
                "uKhrBaseRot",
                "uEmissiveFactor",
                "uKhrEmissiveXform",
                "uKhrEmissiveRot",
                "uGlow",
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

        GlesShaderProgramId.AVATAR_SILHOUETTE -> {
            listOf(
                "uViewProj",
                "uModel",
                "uBones",
                "uCameraPos",
                "uSilhouetteColor",
                "uFillColor",
                "uSilhouetteParams",
                "uRevealParams",
            )
        }
    }

    /** Additional uniforms required only on OpenGL ES 3.0 (PBR maps, KHR transforms, shadow PCF, and linear HDR routing). */
    fun requiredEs3Uniforms(id: GlesShaderProgramId): List<String> = when (id) {
        GlesShaderProgramId.SKY,
        GlesShaderProgramId.WATER,
        GlesShaderProgramId.WEATHER_PRECIP,
        GlesShaderProgramId.GOD_RAYS,
        GlesShaderProgramId.AVATAR_SILHOUETTE,
        -> {
            listOf("uLinearOutput")
        }

        GlesShaderProgramId.PARTICLE -> {
            listOf("uLinearOutput", "uLightCount", "uLightPosRange", "uLightColorInt")
        }

        GlesShaderProgramId.TERRAIN -> {
            listOf("uLightViewProj", "uShadowMap", "uShadowParams", "uLinearOutput", "uProjCount", "uProjMap0", "uProjMap1")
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
                "uProjCount",
                "uProjMap0",
                "uProjMap1",
            )
        }

        GlesShaderProgramId.SHADOW_DEPTH_MASKED, GlesShaderProgramId.SHADOW_RIGGED_MASKED -> {
            listOf("uKhrBaseXform", "uKhrBaseRot")
        }

        else -> {
            emptyList()
        }
    }
}
