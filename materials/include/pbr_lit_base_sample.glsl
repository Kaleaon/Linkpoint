        // Texture-entry transform: rotate about the face centre, repeat, then offset
        // (identical to prim.mat, so a face looks the same whichever path serves it).
        vec2 uv = getUV0() - vec2(0.5);
        float cs = cos(materialParams.uRotation);
        float sn = sin(materialParams.uRotation);
        uv = vec2(uv.x * cs - uv.y * sn, uv.x * sn + uv.y * cs) * materialParams.uUvXform.xy + vec2(0.5) + materialParams.uUvXform.zw;
        // Normal map (design §6, step 5; pinned pbropaqueF.glsl:85 — decode
        // * 2.0 - 1.0, tangent space). Assigned before prepareMaterial so
        // Filament transforms material.normal into world space for shading.
        // Without the map material.normal stays at the geometric normal, which
        // is what the viewer's flat-normal fallback decodes to.
        if (materialParams.uUseNormalMap > 0.5) {
            vec2 nuv = khrUv(uv, materialParams.uKhrNormalXform, materialParams.uKhrNormalRotation);
            material.normal = normalize(texture(materialParams_uNormalMap, nuv).rgb * 2.0 - 1.0);
        }
        prepareMaterial(material);
        // Material KHR_texture_transform, applied after the TE transform (design §6,
        // step 4; pinned textureUtilV.glsl — TE matrix first, KHR second). Identity
        // when no material texture supplies one.
        vec2 baseUv = khrUv(uv, materialParams.uKhrXform, materialParams.uKhrRotation);
        // Base-colour texture is uploaded with hardware sRGB decoding (SRGB8_A8)
        // so mipmap generation filters in linear space and RGB arrives already linear;
        // alpha stays untouched.
        vec4 tex = texture(materialParams_uTexture, baseUv);
        vec4 base = materialParams.uUseTexture > 0.5 ? tex : vec4(1.0);
        vec4 c = base * materialParams.uColor;
