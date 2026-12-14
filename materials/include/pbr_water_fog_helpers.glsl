    // sRGB→linear EOTF (design §6, E-4 water fog; pinned srgbF.glsl:26-42):
    // used strictly for uWaterFogColor in postLighting; texture samplers
    // (uTexture, uEmissiveMap, uProjMap) are hardware-decoded via SRGB8_A8.
    vec3 srgbToLinear(vec3 c) {
        vec3 low = c / vec3(12.92);
        vec3 high = pow((c + vec3(0.055)) / vec3(1.055), vec3(2.4));
        return mix(high, low, lessThanEqual(c, vec3(0.04045)));
    }
