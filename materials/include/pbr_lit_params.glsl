        { type : float4, name : uColor },
        { type : float,  name : uRoughness },
        { type : float,  name : uMetallic },
        { type : float3, name : uEmissive },
        // TE glow (design §6, E-5 emissive-alpha + PASS_GLOW, session 258;
        // pinned llvovolume.cpp:6940-6950): the per-face glow as an emissive
        // additive on lit faces, so the fragment exceeds 1.0 and the Filament
        // bloom threshold fires. Zero on non-glowing faces.
        { type : float,  name : uGlow },
        // Legacy RenderMaterials PRIM_ALPHA_MODE_EMISSIVE: when > 0.5, the diffuse
        // texture alpha channel drives an emissive additive (`c.rgb * tex.a`) while
        // the face remains opaque.
        { type : float,  name : uEmissiveMask },
        { type : float,  name : uUseTexture },
        { type : float4, name : uUvXform },
        { type : float,  name : uRotation },
        // KHR_texture_transform for the material's base-colour texture (design §6,
        // step 4; pinned textureUtilV.glsl:51-73 — the TE matrix applies first, the
        // KHR transform second). Identity by default (offset 0,0 / scale 1,1 /
        // rotation 0), so faces without a material texture are unaffected. The
        // glTF KHR convention: scale, then rotate, then offset.
        { type : float4, name : uKhrXform },
        { type : float,  name : uKhrRotation },
        { type : sampler2d, name : uTexture },
        // The other three PBR channels (design §6, step 5; pinned
        // llfetchedgltfmaterial.cpp bind + pbropaqueV.glsl: one KHR transform
        // uniform per channel, applied after the TE transform like the base
        // colour). Each sampler binds white when the material supplies no
        // texture for the slot, and its use-flag stays 0.
        { type : float,  name : uUseNormalMap },
        { type : float,  name : uNormalScale },
        { type : float,  name : uLegacyNormalUv },
        { type : float4, name : uKhrNormalXform },
        { type : float,  name : uKhrNormalRotation },
        { type : sampler2d, name : uNormalMap },
        { type : float,  name : uUseMetallicRoughnessMap },
        { type : float,  name : uUseOcclusionMap },
        { type : float,  name : uOcclusionStrength },
        { type : float,  name : uLegacySpecularMode },
        { type : float3, name : uSpecColor },
        { type : float,  name : uSpecExp },
        { type : float,  name : uEnvIntensity },
        { type : float4, name : uKhrMrXform },
        { type : float,  name : uKhrMrRotation },
        { type : sampler2d, name : uMetallicRoughnessMap },
        { type : float4, name : uKhrOcclusionXform },
        { type : float,  name : uKhrOcclusionRotation },
        { type : sampler2d, name : uOcclusionMap },
        { type : float,  name : uUseEmissiveMap },
        { type : float4, name : uKhrEmissiveXform },
        { type : float,  name : uKhrEmissiveRotation },
        { type : sampler2d, name : uEmissiveMap },
        // Spot-light projector (design §6, E-3 material pass, session 246;
        // pinned spotLightF.glsl + deferredUtil.glsl at cf58687): the single
        // bound textured spot's frustum, resolved by SpotProjector.kt.
        { type : float,  name : uUseProjector },
        { type : float3, name : uProjOrigin },
        { type : float3, name : uProjAxis },
        { type : float3, name : uProjRight },
        { type : float3, name : uProjUp },
        { type : float,  name : uProjTanHalfFov },
        { type : float,  name : uProjAspect },
        { type : float,  name : uProjNear },
        { type : float,  name : uProjRange },
        { type : float,  name : uProjFocus },
        { type : float,  name : uProjAmbiance },
        { type : float,  name : uProjLod },
        { type : float3, name : uProjColor },
        { type : float,  name : uProjFalloff },
        { type : float,  name : uProjSize },
        { type : float3, name : uProjCenter },
        // Shadow factor fallback for the diffuse term only (spotLightF:319
        // multiplies the diffuse by shadow; :330 leaves the ambiance
        // unshadowed). Used as 1.0 when uUseProjShadowMap is 0 (shadows
        // disabled or Battery Saver active).
        { type : float,  name : uProjShadow },
        { type : float,  name : uUseProjShadowMap },
        { type : mat4,   name : uProjLightSpaceMatrix },
        { type : sampler2d, name : uProjShadowMap },
        { type : sampler2d, name : uProjMap },
        // Analytic amblit term (design §6, E-6 remainder, session 262; pinned
        // softenLightF.glsl:174 + atmosphericsFuncs.glsl at cf58687): the
        // per-frame grey scalar (uAmblitGrey), the light direction for the
        // per-fragment normal factor (uAmblitLightDir), and the precomputed
        // mix weight (uAmblitWeight = 1 - s, 0 at the default probe scale).
        { type : float,  name : uAmblitGrey },
        { type : float3, name : uAmblitLightDir },
        { type : float,  name : uAmblitWeight },
        // Oriented box reflection probe parallax (box-projected IBL):
        // uLocalProbeWeight > 0.001 enables box-projected sampling of
        // uLocalProbeMap using orthonormal local box axes (uLocalProbeAxisX/Y/Z),
        // positive half-extents (uLocalProbeHalfExtents), world center
        // (uLocalProbeCenter), and uLocalProbeParams = (maxMipLevel, iblIntensity, 0, 0).
        { type : float,  name : uLocalProbeWeight },
        { type : float3, name : uLocalProbeCenter },
        { type : float3, name : uLocalProbeAxisX },
        { type : float3, name : uLocalProbeAxisY },
        { type : float3, name : uLocalProbeAxisZ },
        { type : float3, name : uLocalProbeHalfExtents },
        { type : float4, name : uLocalProbeParams },
        { type : samplerCubemap, name : uLocalProbeMap }
