        // Metallic-roughness and ambient occlusion (glTF 2.0 §3.9.2; design §6, step 5):
        // G is roughness, B is metallic, each MULTIPLIED by its resolved factor.
        // uUseOcclusionMap selects occlusion mode:
        //   0 = none (material.ambientOcclusion = 1.0, preventing blackened non-ORM assets)
        //   1 = packed ORM fast path (reuses mr.r from uMetallicRoughnessMap with zero extra fetches)
        //   2 = separate/standalone uOcclusionMap with uKhrOcclusionXform/uKhrOcclusionRotation.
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
        } else {
            float packedOcc = 1.0;
            if (materialParams.uUseMetallicRoughnessMap > 0.5) {
                vec2 mruv = khrUv(uv, materialParams.uKhrMrXform, materialParams.uKhrMrRotation);
                vec4 mr = texture(materialParams_uMetallicRoughnessMap, mruv);
                material.roughness = mr.g * materialParams.uRoughness;
                material.metallic = mr.b * materialParams.uMetallic;
                packedOcc = mr.r;
            } else {
                material.roughness = materialParams.uRoughness;
                material.metallic = materialParams.uMetallic;
            }
            if (materialParams.uUseOcclusionMap > 1.5) {
                vec2 occUv = khrUv(uv, materialParams.uKhrOcclusionXform, materialParams.uKhrOcclusionRotation);
                float occSample = texture(materialParams_uOcclusionMap, occUv).r;
                material.ambientOcclusion = mix(1.0, occSample, materialParams.uOcclusionStrength);
            } else if (materialParams.uUseOcclusionMap > 0.5 && materialParams.uUseMetallicRoughnessMap > 0.5) {
                material.ambientOcclusion = mix(1.0, packedOcc, materialParams.uOcclusionStrength);
            } else {
                material.ambientOcclusion = 1.0;
            }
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
