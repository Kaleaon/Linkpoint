        // Texture-entry transform: rotate about the face centre, repeat, then offset
        // (identical to prim.mat, so a face looks the same whichever path serves it).
        vec2 rawUv = getUV0();
        vec2 uv = teUv(rawUv, materialParams.uUvXform.xy, materialParams.uUvXform.zw, materialParams.uRotation);
        // Normal map (design §6, step 5; pinned pbropaqueF.glsl:85 — decode
        // * 2.0 - 1.0, tangent space). Assigned before prepareMaterial so
        // Filament transforms material.normal into world space for shading.
        // Without the map material.normal stays at the geometric normal, which
        // is what the viewer's flat-normal fallback decodes to.
        // Legacy Blinn-Phong RenderMaterials normal maps transform raw UV0 with
        // Second Life TextureEntry math instead of composing over diffuse TE.
        float normalAlpha = 1.0;
        if (materialParams.uUseNormalMap > 0.5) {
            vec2 nuv = materialParams.uLegacyNormalUv > 0.5
                ? teUv(rawUv, materialParams.uKhrNormalXform.zw, materialParams.uKhrNormalXform.xy, materialParams.uKhrNormalRotation)
                : khrUv(uv, materialParams.uKhrNormalXform, materialParams.uKhrNormalRotation);
            vec4 normalSample = texture(materialParams_uNormalMap, nuv);
            vec3 n;
            if (materialParams.uUseNormalMap > 1.5) {
                vec2 xy = normalSample.rg * 2.0 - 1.0;
                float z = sqrt(max(1.0 - dot(xy, xy), 0.0));
                n = vec3(xy, z);
            } else {
                normalAlpha = normalSample.a;
                n = normalSample.rgb * 2.0 - 1.0;
            }
            n.xy *= materialParams.uNormalScale;
            material.normal = normalize(n);
        }
        prepareMaterial(material);
        // Material KHR_texture_transform, applied after the TE transform (design §6,
        // step 4; pinned textureUtilV.glsl — TE matrix first, KHR second). Identity
        // when no material texture supplies one.
        vec2 baseUv = khrUv(uv, materialParams.uKhrXform, materialParams.uKhrRotation);
        // Base-colour texture is uploaded with hardware sRGB decoding (SRGB8_A8)
        // when uUseTexture == 1.0, or compacted RGB565 requiring shader sRGB decode
        // when uUseTexture > 1.5; alpha stays untouched.
        vec4 tex = texture(materialParams_uTexture, baseUv);
        if (materialParams.uUseTexture > 1.5) {
            tex.rgb = srgbToLinear(tex.rgb);
        }
        vec4 base = materialParams.uUseTexture > 0.5 ? tex : vec4(1.0);
        vec4 c = base * materialParams.uColor;
