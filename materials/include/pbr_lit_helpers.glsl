    // Second Life TextureEntry transform: rotate about the face centre (0.5, 0.5),
    // scale by repeat, then add offset (identical to prim.mat).
    vec2 teUv(vec2 uv, vec2 repeat, vec2 offset, float rotation) {
        vec2 centered = uv - vec2(0.5);
        float cs = cos(rotation);
        float sn = sin(rotation);
        return vec2(centered.x * cs - centered.y * sn, centered.x * sn + centered.y * cs) * repeat + vec2(0.5) + offset;
    }

    // One slot's KHR_texture_transform (glTF convention: scale, then rotate,
    // then offset), applied after the TE transform — the same stage the
    // base-colour KHR transform uses, factored out so all four channels share it.
    vec2 khrUv(vec2 uv, vec4 xform, float rotation) {
        vec2 kuv = uv * xform.zw;
        float kcs = cos(rotation);
        float ksn = sin(rotation);
        return vec2(kuv.x * kcs + kuv.y * ksn, -kuv.x * ksn + kuv.y * kcs) + xform.xy;
    }
