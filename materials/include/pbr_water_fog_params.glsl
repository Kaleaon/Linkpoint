        // Water fog (design §6, underwater bullet; session 247, E-4; pinned
        // waterFogF.glsl at cf58687): the viewer fogs objects in the alpha/masked
        // passes only. The fog colour is the parsed sRGB fog colour (linearised
        // in-shader, as the viewer does); the density is already modified for the
        // underwater state by the renderer; KS is 1 / max(lightDir.z, 0.3).
        { type : float3, name : uWaterFogColor },
        { type : float,  name : uWaterFogDensity },
        { type : float,  name : uWaterFogKS },
        { type : float,  name : uWaterHeight },
