    // One slot's KHR_texture_transform (glTF convention: scale, then rotate,
    // then offset), applied after the TE transform — the same stage the
    // base-colour KHR transform uses, factored out so all four channels share it.
    vec2 khrUv(vec2 uv, vec4 xform, float rotation) {
        vec2 kuv = uv * xform.zw;
        float kcs = cos(rotation);
        float ksn = sin(rotation);
        return vec2(kuv.x * kcs + kuv.y * ksn, -kuv.x * ksn + kuv.y * kcs) + xform.xy;
    }
