        vec3 worldNormal = getWorldNormalVector();
        vec3 postAdd = vec3(0.0);
        // Spot-light projector postLighting term (design §6, E-3 material
        // pass, session 246; pinned spotLightF.glsl + deferredUtil.glsl at
        // cf58687). Accumulated into postAdd and written to postLightingColor
        // after the lit BRDF and before tone mapping.
        if (materialParams.uUseProjector > 0.5) {
            vec3 projPos = getWorldPosition();
            vec3 projToCenter = projPos - materialParams.uProjCenter;
            float projCenterDist = length(projToCenter);
            vec3 projRel = projPos - materialParams.uProjOrigin;
            float projZ = dot(projRel, materialParams.uProjAxis);
            if (projCenterDist < materialParams.uProjSize && projZ >= materialParams.uProjNear) {
                float projX = dot(projRel, materialParams.uProjRight);
                float projY = dot(projRel, materialParams.uProjUp);
                vec2 projTc = vec2(0.5) + 0.5 * vec2(
                    projX / (projZ * materialParams.uProjTanHalfFov * materialParams.uProjAspect),
                    projY / (projZ * materialParams.uProjTanHalfFov));
                if (all(greaterThan(projTc, vec2(0.0))) && all(lessThan(projTc, vec2(1.0)))) {
                    float projLdist = dot(projPos - materialParams.uProjCenter, materialParams.uProjAxis);
                    float projDiff = clamp((projLdist - materialParams.uProjFocus) / materialParams.uProjRange, 0.0, 1.0);
                    float projLod = projDiff * materialParams.uProjLod;
                    vec4 projPlcol = textureLod(materialParams_uProjMap, projTc, projLod);
                    if (materialParams.uUseProjector > 1.5) {
                        projPlcol.rgb = srgbToLinear(projPlcol.rgb);
                    }
                    float projDet = materialParams.uProjLod > 0.0 ? min(projLod / (materialParams.uProjLod * 0.5), 1.0) : 1.0;
                    float projEdge = 0.25 * projDet;
                    float projDmin = min(0.5 - abs(projTc.x - 0.5), 0.5 - abs(projTc.y - 0.5));
                    float projEdgeFade = projEdge > 0.0 ? clamp(projDmin / projEdge, 0.0, 1.0) : 1.0;
                    vec3 projDlit = materialParams.uProjColor * projPlcol.rgb * projPlcol.a * projEdgeFade;
                    float projDistN = projCenterDist / materialParams.uProjSize;
                    float projAtten = 1.0 - clamp((projDistN + materialParams.uProjFalloff) / (1.0 + materialParams.uProjFalloff), 0.0, 1.0);
                    float projDistAtten = projAtten * projAtten * 2.0;
                    vec3 projL = normalize(materialParams.uProjOrigin - projPos);
                    float projNl = max(dot(worldNormal, projL), 0.0);
                    // Dedicated 512x512 reversed-Z depth shadow map with 2x2 PCF
                    // comparison; falls back to uProjShadow (1.0) when shadows
                    // are disabled or Battery Saver is active.
                    float projShadow = materialParams.uProjShadow;
                    if (materialParams.uUseProjShadowMap > 0.5) {
                        vec4 projClip = materialParams.uProjLightSpaceMatrix * vec4(projPos, 1.0);
                        if (projClip.w > 0.0) {
                            vec3 projNdc = projClip.xyz / projClip.w;
                            vec2 projShadowUv = uvToRenderTargetUV(projNdc.xy * 0.5 + vec2(0.5));
                            if (all(greaterThanEqual(projShadowUv, vec2(0.0))) && all(lessThanEqual(projShadowUv, vec2(1.0)))) {
                                float projBias = max(0.005 * (1.0 - projNl), 0.001) * projNdc.z;
                                float projRefDepth = projNdc.z + projBias;
                                vec2 projTexel = vec2(1.0 / 512.0);
                                float projPcf = 0.0;
                                projPcf += step(texture(materialParams_uProjShadowMap, projShadowUv + vec2(-0.5, -0.5) * projTexel).r, projRefDepth);
                                projPcf += step(texture(materialParams_uProjShadowMap, projShadowUv + vec2( 0.5, -0.5) * projTexel).r, projRefDepth);
                                projPcf += step(texture(materialParams_uProjShadowMap, projShadowUv + vec2(-0.5,  0.5) * projTexel).r, projRefDepth);
                                projPcf += step(texture(materialParams_uProjShadowMap, projShadowUv + vec2( 0.5,  0.5) * projTexel).r, projRefDepth);
                                projShadow = projPcf * 0.25;
                            }
                        }
                    }
                    vec3 projToCam = getWorldCameraPosition() - projPos;
                    vec3 projV = projToCam / max(length(projToCam), 0.001);
                    vec3 projHalfSum = projV + projL;
                    float projHalfLen = length(projHalfSum);
                    vec3 projH = projHalfLen > 1e-4 ? (projHalfSum / projHalfLen) : worldNormal;
                    float projNdotV = max(dot(worldNormal, projV), 0.001);
                    float projNdotH = max(dot(worldNormal, projH), 0.0);
                    float projHdotV = clamp(dot(projH, projV), 0.0, 1.0);
                    float projRoughness = clamp(material.roughness, 0.04, 1.0);
                    vec3 projF0 = mix(vec3(0.04), material.baseColor.rgb, material.metallic);
                    vec3 projF = projF0 + (vec3(1.0) - projF0) * pow(1.0 - projHdotV, 5.0);
                    float projA = projRoughness * projRoughness;
                    float projA2 = max(projA * projA, 0.0001);
                    float projDenomD = projNdotH * projNdotH * (projA2 - 1.0) + 1.0;
                    float projD = projA2 / max(3.14159265 * projDenomD * projDenomD, 0.0001);
                    float projK = (projRoughness + 1.0) * (projRoughness + 1.0) * 0.125;
                    float projGv = projNdotV / (projNdotV * (1.0 - projK) + projK);
                    float projGl = projNl / (projNl * (1.0 - projK) + projK);
                    float projG = projGv * projGl;
                    vec3 projSpecBrdf = (projD * projG * projF) / max(4.0 * projNdotV * projNl, 0.001);
                    vec3 projKd = (vec3(1.0) - projF) * (1.0 - material.metallic);
                    vec3 projRadiance = projDlit * 3.25 * projDistAtten * projShadow * projNl;
                    vec3 projDiffuse = projRadiance * projKd * (material.baseColor.rgb / 3.14159265);
                    vec3 projSpec = projRadiance * projSpecBrdf;
                    vec4 projAmbTex = textureLod(materialParams_uProjMap, projTc, materialParams.uProjLod);
                    if (materialParams.uUseProjector > 1.5) {
                        projAmbTex.rgb = srgbToLinear(projAmbTex.rgb);
                    }
                    vec2 projAmbOff = projTc - vec2(0.5);
                    float projRadial = clamp((0.25 - dot(projAmbOff, projAmbOff)) / 0.25, 0.0, 1.0);
                    vec3 projAmbRgb = projAmbTex.rgb * projAmbTex.a * projRadial;
                    float projAmbDa = materialParams.uProjAmbiance * (1.0 + (projNl * projNl * 0.5 + 0.5));
                    projAmbDa *= projDistAtten;
                    projAmbDa = min(projAmbDa, 1.0 - projNl);
                    vec3 projAmb = projAmbDa * materialParams.uProjColor * projAmbRgb * 3.25
                        * (material.baseColor.rgb / 3.14159265)
                        * (1.0 - material.metallic) * material.ambientOcclusion;
                    postAdd += projDiffuse + projSpec + projAmb;
                }
            }
        }
        // Analytic amblit term (design §6, E-6 remainder, session 262; pinned
        // softenLightF.glsl:174 + atmosphericsFuncs.glsl:137-144, :154-159, :164
        // at cf58687): accumulates into postAdd alongside the projector term
        // using worldNormal before writing postLightingColor.
        float amblitDot = min(abs(dot(worldNormal, materialParams.uAmblitLightDir)), 1.0) * 0.5;
        float amblitFactor = 1.0 - amblitDot * amblitDot;
        vec3 amblitTerm = materialParams.uAmblitGrey * amblitFactor * materialParams.uAmblitWeight
            * (material.baseColor.rgb / 3.14159265)
            * (1.0 - material.metallic) * material.ambientOcclusion;
        postAdd += amblitTerm;
#ifndef TERRAIN_SKIP_LOCAL_BOX_PROBE
        // Oriented box-projected local reflection probe parallax:
        // When an enclosing box probe (probe.isBox) is active, intersect the reflection
        // ray with the oriented probe box in local coordinates, sample the prefiltered
        // local probe cubemap at roughness-mapped mip LOD, and attenuate Filament's
        // infinite-distance IBL specular to preserve energy balance.
        if (materialParams.uLocalProbeWeight > 0.001) {
            vec3 probeFragPos = getWorldPosition();
            vec3 probeRelPos = probeFragPos - materialParams.uLocalProbeCenter;
            vec3 probeLocalPos = vec3(
                dot(probeRelPos, materialParams.uLocalProbeAxisX),
                dot(probeRelPos, materialParams.uLocalProbeAxisY),
                dot(probeRelPos, materialParams.uLocalProbeAxisZ)
            );
            vec3 probeHalfExt = max(materialParams.uLocalProbeHalfExtents, vec3(0.01));
            vec3 probeNormPos = abs(probeLocalPos) / probeHalfExt;
            float probeMaxNorm = max(probeNormPos.x, max(probeNormPos.y, probeNormPos.z));
            float probeBoxFade = 1.0 - smoothstep(0.85, 1.0, probeMaxNorm);
            float probeBlend = clamp(materialParams.uLocalProbeWeight * probeBoxFade, 0.0, 1.0);
            if (probeBlend > 0.001) {
                vec3 probeToCam = getWorldCameraPosition() - probeFragPos;
                vec3 probeV = probeToCam / max(length(probeToCam), 0.001);
                vec3 probeR = reflect(-probeV, worldNormal);
                vec3 probeLocalR = vec3(
                    dot(probeR, materialParams.uLocalProbeAxisX),
                    dot(probeR, materialParams.uLocalProbeAxisY),
                    dot(probeR, materialParams.uLocalProbeAxisZ)
                );
                vec3 probeSafeR = vec3(
                    abs(probeLocalR.x) > 1e-4 ? probeLocalR.x : (probeLocalR.x >= 0.0 ? 1e-4 : -1e-4),
                    abs(probeLocalR.y) > 1e-4 ? probeLocalR.y : (probeLocalR.y >= 0.0 ? 1e-4 : -1e-4),
                    abs(probeLocalR.z) > 1e-4 ? probeLocalR.z : (probeLocalR.z >= 0.0 ? 1e-4 : -1e-4)
                );
                vec3 probeTMax = (probeHalfExt - probeLocalPos) / probeSafeR;
                vec3 probeTMin = (-probeHalfExt - probeLocalPos) / probeSafeR;
                vec3 probeTLargest = max(probeTMax, probeTMin);
                float probeTHit = max(min(min(probeTLargest.x, probeTLargest.y), probeTLargest.z), 0.0);
                vec3 probeHitWorld = probeFragPos + probeR * probeTHit;
                vec3 probeBoxDir = normalize(probeHitWorld - materialParams.uLocalProbeCenter);
                float probeRoughness = clamp(material.roughness, 0.04, 1.0);
                float probeLod = probeRoughness * max(materialParams.uLocalProbeParams.x, 0.0);
                vec3 probeBoxRadiance = textureLod(materialParams_uLocalProbeMap, probeBoxDir, probeLod).rgb;
                float probeNdotV = max(dot(worldNormal, probeV), 0.001);
                float probeDielectricF0 = 0.16 * material.reflectance * material.reflectance;
                vec3 probeF0 = mix(vec3(probeDielectricF0), material.baseColor.rgb, material.metallic);
                vec3 probeFresnel = probeF0 + (max(vec3(1.0 - probeRoughness), probeF0) - probeF0) * pow(1.0 - probeNdotV, 5.0);
                float probeIblIntensity = max(materialParams.uLocalProbeParams.y, 0.0);
                postAdd += probeBoxRadiance * probeFresnel * probeIblIntensity * material.ambientOcclusion * probeBlend;
                // Attenuate infinite-distance IBL specular to preserve energy balance
                // without darkening dielectric diffuse irradiance.
                material.reflectance *= sqrt(max(1.0 - probeBlend, 0.0));
                material.ambientOcclusion *= mix(1.0, max(1.0 - 0.85 * probeBlend, 0.15), material.metallic);
            }
        }
#endif
