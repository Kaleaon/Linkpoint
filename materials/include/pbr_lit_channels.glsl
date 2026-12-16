        // Metallic-roughness map (design §6, step 5; pinned pbropaqueF.glsl:93-101):
        // G is roughness, B is metallic, each MULTIPLIED by its resolved factor;
        // R is occlusion, blended with 1.0 by glTF occlusionTexture.strength
        // (uOcclusionStrength) into Filament's material.ambientOcclusion.
        // Without the map occlusion stays 1.0.
        // When uLegacySpecularMode > 0.5 (legacy RenderMaterials without a glTF
        // PBR override), reuse uMetallicRoughnessMap + uKhrMrXform/Rotation for
        // SpecMap (sampled with Second Life teUv math) and derive per-texel
        // dielectric roughness and reflectance from normalAlpha, SpecMap RGBA,
        // uSpecColor, uSpecExp, and uEnvIntensity.
        if (materialParams.uLegacySpecularMode > 0.5) {
            vec4 specSample = vec4(1.0);
            if (materialParams.uUseMetallicRoughnessMap > 0.5) {
                vec2 specUv = teUv(rawUv, materialParams.uKhrMrXform.zw, materialParams.uKhrMrXform.xy, materialParams.uKhrMrRotation);
                specSample = texture(materialParams_uMetallicRoughnessMap, specUv);
            }
            vec3 specTint = specSample.rgb * materialParams.uSpecColor;
            float specPeak = clamp(max(specTint.r, max(specTint.g, specTint.b)), 0.0, 1.0);
            float gloss = clamp(materialParams.uSpecExp * normalAlpha * specPeak, 0.0, 1.0);
            float env = clamp(materialParams.uEnvIntensity * specSample.a, 0.0, 1.0);
            material.roughness = clamp((1.0 - gloss) * (1.0 - 0.5 * env), 0.08, 1.0);
            material.metallic = 0.0;
            material.reflectance = clamp(0.5 * specPeak + 0.5 * env, 0.0, 1.0);
            material.ambientOcclusion = 1.0;
        } else if (materialParams.uUseMetallicRoughnessMap > 0.5) {
            vec2 mruv = khrUv(uv, materialParams.uKhrMrXform, materialParams.uKhrMrRotation);
            vec4 mr = texture(materialParams_uMetallicRoughnessMap, mruv);
            material.roughness = mr.g * materialParams.uRoughness;
            material.metallic = mr.b * materialParams.uMetallic;
            material.ambientOcclusion = mix(1.0, mr.r, materialParams.uOcclusionStrength);
        } else {
            material.roughness = materialParams.uRoughness;
            material.metallic = materialParams.uMetallic;
            material.ambientOcclusion = 1.0;
        }
        // Emissive (design §6, step 5): the resolved emissive factor times the
        // sRGB emissive texture sample (hardware-decoded via SRGB8_A8 when
        // uUseEmissiveMap == 1.0, or shader-decoded from compacted RGB565 when
        // uUseEmissiveMap > 1.5); without the map the factor stands alone.
        // Normal and metallic-roughness textures stay linear.
        vec3 emissive = materialParams.uEmissive;
        if (materialParams.uUseEmissiveMap > 0.5) {
            vec2 euv = khrUv(uv, materialParams.uKhrEmissiveXform, materialParams.uKhrEmissiveRotation);
            vec3 emissiveTex = texture(materialParams_uEmissiveMap, euv).rgb;
            if (materialParams.uUseEmissiveMap > 1.5) {
                emissiveTex = srgbToLinear(emissiveTex);
            }
            emissive *= emissiveTex;
        }
