            vec3 eyePos = getWorldCameraPosition();
            vec3 view = normalize(fragPos - eyePos);
            float es = -view.z;
            float e0 = max(materialParams.uWaterHeight - eyePos.z, 0.0);
            // Ray–plane entry: the intersection when the eye is above, the eye
            // itself when below (waterFogF.glsl:91). The denominator is clamped
            // so the below-eye branch — where t is discarded by the mix — can
            // never divide by zero.
            float t = (materialParams.uWaterHeight - eyePos.z) / min(view.z, -1e-6);
            vec3 int_v = mix(eyePos + view * t, eyePos, step(eyePos.z, materialParams.uWaterHeight));
            float depth = length(fragPos - int_v);
            float l = max(depth, 0.1);
            float kd = materialParams.uWaterFogDensity;
            float ks = materialParams.uWaterFogKS;
            float t1 = -kd * pow(0.98, ks * e0);
            float t2 = kd + ks * es;
            float t3 = pow(0.98, t2 * l) - 1.0;
            float inscatter = abs(t2) < 1e-4 ? t1 * l * log(0.98) : t1 / t2 * t3;
            float L = pow(clamp(inscatter, 0.0, 1.0), 1.0 / 1.7);
            float D = pow(0.98, l * kd);
