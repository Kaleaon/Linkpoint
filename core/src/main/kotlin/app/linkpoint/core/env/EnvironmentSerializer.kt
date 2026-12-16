package app.linkpoint.core.env

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.llsd.asLlsdList
import app.linkpoint.core.llsd.asLlsdMap
import kotlin.math.asin
import kotlin.math.atan2

/** Kind of EEP Settings asset (`AssetType = 56`). */
enum class EnvironmentSettingsKind {
    SKY,
    WATER,
    DAY_CYCLE,
}

/** Typed result of parsing an EEP Settings LLSD XML asset (`LLSettingsSky`, `LLSettingsWater`, or `LLSettingsDayCycle`). */
sealed interface ParsedEnvironmentSettings {
    val name: String
    val kind: EnvironmentSettingsKind

    data class SkySettings(
        override val name: String,
        val sky: Sky,
    ) : ParsedEnvironmentSettings {
        override val kind: EnvironmentSettingsKind get() = EnvironmentSettingsKind.SKY
    }

    data class WaterSettings(
        override val name: String,
        val water: Water,
    ) : ParsedEnvironmentSettings {
        override val kind: EnvironmentSettingsKind get() = EnvironmentSettingsKind.WATER
    }

    data class DayCycleSettings(
        override val name: String,
        val dayCycle: Map<String, Any?>,
        val dayLength: Double = 14400.0,
        val dayOffset: Double = 57600.0,
    ) : ParsedEnvironmentSettings {
        override val kind: EnvironmentSettingsKind get() = EnvironmentSettingsKind.DAY_CYCLE
    }
}

/**
 * Parses Second Life / OpenSim EEP Settings LLSD XML (`AssetType = 56`) into typed
 * [ParsedEnvironmentSettings] models using [Env.normalizeSky] and [Env.normalizeWater].
 */
object EnvironmentSettingsParser {

    fun parse(bytes: ByteArray): ParsedEnvironmentSettings {
        if (bytes.isEmpty()) throw IllegalArgumentException("EEP settings payload is empty")
        return parseXml(bytes.toString(Charsets.UTF_8))
    }

    fun parseXml(xml: String): ParsedEnvironmentSettings {
        val trimmed = xml.trim()
        if (trimmed.isEmpty() || !trimmed.startsWith("<")) {
            throw IllegalArgumentException("Invalid EEP settings XML")
        }
        val parsed = try {
            Llsd.parseXml(trimmed)
        } catch (e: Exception) {
            throw IllegalArgumentException("Malformed EEP settings XML: ${e.message ?: "parse error"}", e)
        }
        val root = parsed.asLlsdMap()
            ?: throw IllegalArgumentException("EEP settings XML must contain a top-level LLSD map")
        if (root.isEmpty()) {
            throw IllegalArgumentException("EEP settings LLSD map is empty")
        }

        // Unwrap ExtEnvironment envelope if present (`environment` -> `day_cycle`).
        val envEnvelope = root["environment"].asLlsdMap()
        if (envEnvelope != null && envEnvelope["day_cycle"].asLlsdMap() != null) {
            val cycle = envEnvelope["day_cycle"].asLlsdMap()!!
            val dayLength = positiveFinite(envEnvelope["day_length"], 14400.0)
            val dayOffset = finiteOrDefault(envEnvelope["day_offset"], 57600.0)
            return parseDayCycle(cycle, dayLength = dayLength, dayOffset = dayOffset)
        }

        val rawType = (root["type"] as? String)?.trim()?.lowercase()
        val inferredType = rawType ?: inferType(root)
            ?: throw IllegalArgumentException("Unrecognized EEP settings payload (missing type and known keys)")

        return when (inferredType) {
            "sky" -> {
                if (rawType == "sky" && root.size == 1) {
                    throw IllegalArgumentException("EEP sky settings payload has no parameters")
                }
                val name = (root["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Sky"
                ParsedEnvironmentSettings.SkySettings(name = name, sky = Env.normalizeSky(root))
            }

            "water" -> {
                if (rawType == "water" && root.size == 1) {
                    throw IllegalArgumentException("EEP water settings payload has no parameters")
                }
                val name = (root["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Water"
                ParsedEnvironmentSettings.WaterSettings(name = name, water = Env.normalizeWater(root))
            }

            "daycycle", "day_cycle" -> {
                val dayLength = positiveFinite(root["day_length"], 14400.0)
                val dayOffset = finiteOrDefault(root["day_offset"], 57600.0)
                parseDayCycle(root, dayLength = dayLength, dayOffset = dayOffset)
            }

            else -> throw IllegalArgumentException("Unsupported EEP settings type: $inferredType")
        }
    }

    private fun parseDayCycle(
        cycle: Map<String, Any?>,
        dayLength: Double,
        dayOffset: Double,
    ): ParsedEnvironmentSettings.DayCycleSettings {
        val frames = cycle["frames"].asLlsdMap()
        val tracks = cycle["tracks"].asLlsdList()
        val hasFrames = frames != null && frames.isNotEmpty()
        val hasTrackEntries = tracks != null && tracks.any { track ->
            track.asLlsdList()?.isNotEmpty() == true
        }
        if (!hasFrames && !hasTrackEntries) {
            throw IllegalArgumentException("EEP day cycle settings payload has no frames or tracks")
        }
        val name = (cycle["name"] as? String)?.takeIf { it.isNotBlank() } ?: "Linkpoint Day Cycle"
        return ParsedEnvironmentSettings.DayCycleSettings(
            name = name,
            dayCycle = cycle,
            dayLength = dayLength,
            dayOffset = dayOffset,
        )
    }

    private fun inferType(root: Map<String, Any?>): String? = when {
        root["tracks"].asLlsdList() != null && root["frames"].asLlsdMap() != null -> "daycycle"
        root.containsKey("water_fog_color") || root.containsKey("waterFogColor") || root.containsKey("water_fog_density") -> "water"
        root.containsKey("sunlight_color") || root.containsKey("sunlightColor") || root.containsKey("blue_horizon") || root.containsKey("blueHorizon") -> "sky"
        else -> null
    }

    private fun positiveFinite(value: Any?, fallback: Double): Double {
        val d = (value as? Number)?.toDouble() ?: (value as? String)?.toDoubleOrNull()
        return if (d != null && d.isFinite() && d > 0.0) d else fallback
    }

    private fun finiteOrDefault(value: Any?, fallback: Double): Double {
        val d = (value as? Number)?.toDouble() ?: (value as? String)?.toDoubleOrNull()
        return if (d != null && d.isFinite()) d else fallback
    }
}

/**
 * Serializes [Sky], [Water], and day cycles to LLSD XML (`LLSettingsSky` / `LLSettingsWater` /
 * `LLSettingsDayCycle`) for inventory settings assets (`AssetType = 56`) and `ExtEnvironment`
 * parcel/region updates.
 */
object EnvironmentSerializer {

    fun skyToLlsd(sky: Sky, name: String = "Linkpoint Sky"): Map<String, Any?> = linkedMapOf(
        "type" to "sky",
        "name" to name.ifBlank { "Linkpoint Sky" },
        "sunlight_color" to sky.sunlightColor.toList(),
        "ambient" to sky.ambient.toList(),
        "blue_horizon" to sky.blueHorizon.toList(),
        "blue_density" to sky.blueDensity.toList(),
        "haze_horizon" to sky.hazeHorizon,
        "haze_density" to sky.hazeDensity,
        "density_multiplier" to sky.densityMultiplier,
        "distance_multiplier" to sky.distanceMultiplier,
        "max_y" to sky.maxY,
        "glow" to sky.glow.toList(),
        "cloud_shadow" to sky.cloudShadow,
        "gamma" to sky.gamma,
        "sun_rotation" to sky.sunRotation.toList(),
        "moon_rotation" to sky.moonRotation.toList(),
        "moon_brightness" to sky.moonBrightness,
        "star_brightness" to sky.starBrightness,
        "sun_scale" to sky.sunScale,
        "moon_scale" to sky.moonScale,
        "cloud_color" to sky.cloudColor.toList(),
        "cloud_pos_density1" to sky.cloudPosDensity1.toList(),
        "cloud_pos_density2" to sky.cloudPosDensity2.toList(),
        "cloud_scale" to sky.cloudScale,
        "cloud_scroll_rate" to sky.cloudScrollRate.toList(),
        "cloud_variance" to sky.cloudVariance,
        "cloud_id" to sky.cloudId,
        "bloom_id" to sky.bloomId,
        "sun_id" to (sky.sunId ?: Llsd.NIL_UUID),
        "moon_id" to sky.moonId,
        "moisture_level" to sky.moistureLevel,
        "droplet_radius" to sky.dropletRadius,
        "ice_level" to sky.iceLevel,
        "rainbow_id" to sky.rainbowId,
        "halo_id" to sky.haloId,
        "reflection_probe_ambiance" to sky.reflectionProbeAmbiance,
    )

    fun waterToLlsd(water: Water, name: String = "Linkpoint Water"): Map<String, Any?> = linkedMapOf(
        "type" to "water",
        "name" to name.ifBlank { "Linkpoint Water" },
        "water_fog_color" to water.fogColor.toList(),
        "water_fog_density" to water.fogDensity,
        "underwater_fog_mod" to water.fogMod,
        "fresnel_offset" to water.fresnelOffset,
        "fresnel_scale" to water.fresnelScale,
        "blur_multiplier" to water.blurMultiplier,
        "normal_scale" to water.normalScale.toList(),
        "scale_above" to water.scaleAbove,
        "scale_below" to water.scaleBelow,
        "wave1_direction" to water.wave1Direction.toList(),
        "wave2_direction" to water.wave2Direction.toList(),
        "normal_map" to water.normalMap,
        "transparent_texture" to water.transparentTexture,
    )

    fun singleFrameDayCycle(
        sky: Sky,
        water: Water,
        name: String = "Linkpoint Fixed Day",
    ): Map<String, Any?> = dayCycleToLlsd(
        skyFrames = listOf(0.0 to sky),
        waterFrames = listOf(0.0 to water),
        name = name,
    )

    fun dayCycleToLlsd(
        skyFrames: List<Pair<Double, Sky>>,
        waterFrames: List<Pair<Double, Water>>,
        name: String = "Linkpoint Day Cycle",
    ): Map<String, Any?> {
        val frames = LinkedHashMap<String, Any?>()
        val waterTrack = ArrayList<Map<String, Any?>>()
        val skyTrack = ArrayList<Map<String, Any?>>()

        val sortedWater = waterFrames.sortedBy { it.first }
        for ((idx, pair) in sortedWater.withIndex()) {
            val frameKey = "water_$idx"
            frames[frameKey] = waterToLlsd(pair.second, frameKey)
            waterTrack += mapOf(
                "key_keyframe" to pair.first.coerceIn(0.0, 1.0),
                "key_name" to frameKey,
            )
        }

        val sortedSky = skyFrames.sortedBy { it.first }
        for ((idx, pair) in sortedSky.withIndex()) {
            val frameKey = "sky_$idx"
            frames[frameKey] = skyToLlsd(pair.second, frameKey)
            skyTrack += mapOf(
                "key_keyframe" to pair.first.coerceIn(0.0, 1.0),
                "key_name" to frameKey,
            )
        }

        val tracks: List<List<Map<String, Any?>>> = listOf(
            waterTrack,
            skyTrack,
            emptyList(),
            emptyList(),
            emptyList(),
        )
        return linkedMapOf(
            "type" to "daycycle",
            "name" to name.ifBlank { "Linkpoint Day Cycle" },
            "frames" to frames,
            "tracks" to tracks,
        )
    }

    /** Build a balanced 4-keyframe day cycle (Midnight 0.0, Sunrise 0.25, Midday 0.5, Sunset 0.75). */
    fun presetFourPointDayCycle(
        baseSky: Sky,
        water: Water,
        name: String = "4-Phase Day Cycle",
    ): Map<String, Any?> {
        val midnight = withSunAngles(
            base = baseSky,
            azimuthDeg = 180.0,
            elevationDeg = -28.0,
            sunlight = doubleArrayOf(0.10, 0.12, 0.20),
            ambient = doubleArrayOf(0.09, 0.11, 0.18),
            blueHorizon = doubleArrayOf(0.07, 0.10, 0.20),
            starBrightness = 420.0,
        )
        val sunrise = withSunAngles(
            base = baseSky,
            azimuthDeg = 85.0,
            elevationDeg = 10.0,
            sunlight = doubleArrayOf(0.96, 0.62, 0.40),
            ambient = doubleArrayOf(0.26, 0.22, 0.22),
            blueHorizon = doubleArrayOf(0.76, 0.50, 0.44),
            starBrightness = 40.0,
        )
        val midday = withSunAngles(
            base = baseSky,
            azimuthDeg = 20.0,
            elevationDeg = 76.0,
            sunlight = baseSky.sunlightColor,
            ambient = baseSky.ambient,
            blueHorizon = baseSky.blueHorizon,
            starBrightness = 0.0,
        )
        val sunset = withSunAngles(
            base = baseSky,
            azimuthDeg = 265.0,
            elevationDeg = 6.0,
            sunlight = doubleArrayOf(0.98, 0.44, 0.24),
            ambient = doubleArrayOf(0.22, 0.16, 0.22),
            blueHorizon = doubleArrayOf(0.84, 0.34, 0.28),
            starBrightness = 120.0,
        )
        return dayCycleToLlsd(
            skyFrames = listOf(0.0 to midnight, 0.25 to sunrise, 0.5 to midday, 0.75 to sunset),
            waterFrames = listOf(0.0 to water),
            name = name,
        )
    }

    fun extEnvironmentPayload(
        dayCycle: Map<String, Any?>,
        dayLength: Double = 14400.0,
        dayOffset: Double = 57600.0,
        trackAltitudes: List<Double> = listOf(1000.0, 2000.0, 3000.0),
    ): Map<String, Any?> = linkedMapOf(
        "environment" to linkedMapOf(
            "day_cycle" to dayCycle,
            "day_length" to dayLength,
            "day_offset" to dayOffset,
            "track_altitudes" to trackAltitudes,
        ),
    )

    fun toSettingsAssetXml(llsdMap: Map<String, Any?>): String = Llsd.toXml(llsdMap)

    fun quatToAzimuthAltitudeDeg(q: DoubleArray): Pair<Float, Float> {
        val dir = Env.directionFrom(q)
        val elevRad = asin(dir[2].coerceIn(-1.0, 1.0))
        val azimRad = atan2(dir[1], dir[0])
        val azimDeg = ((Math.toDegrees(azimRad) % 360.0) + 360.0) % 360.0
        val elevDeg = Math.toDegrees(elevRad)
        return azimDeg.toFloat() to elevDeg.toFloat()
    }

    fun withSunAngles(
        base: Sky,
        azimuthDeg: Double,
        elevationDeg: Double,
        sunlight: DoubleArray = base.sunlightColor,
        ambient: DoubleArray = base.ambient,
        blueHorizon: DoubleArray = base.blueHorizon,
        starBrightness: Double = base.starBrightness,
        blueDensity: DoubleArray = base.blueDensity,
        hazeHorizon: Double = base.hazeHorizon,
    ): Sky {
        val sunQ = Env.convertAzimuthAltitudeToQuat(Math.toRadians(azimuthDeg), Math.toRadians(elevationDeg))
        val moonQ = Env.convertAzimuthAltitudeToQuat(Math.toRadians(azimuthDeg + 180.0), Math.toRadians(-elevationDeg))
        return Sky(
            sunlightColor = sunlight,
            ambient = ambient,
            blueHorizon = blueHorizon,
            blueDensity = blueDensity,
            hazeHorizon = hazeHorizon,
            hazeDensity = base.hazeDensity,
            densityMultiplier = base.densityMultiplier,
            distanceMultiplier = base.distanceMultiplier,
            maxY = base.maxY,
            glow = base.glow,
            cloudShadow = base.cloudShadow,
            gamma = base.gamma,
            sunRotation = sunQ,
            moonRotation = moonQ,
            moonBrightness = base.moonBrightness,
            starBrightness = starBrightness,
            sunScale = base.sunScale,
            moonScale = base.moonScale,
            cloudColor = base.cloudColor,
            cloudPosDensity1 = base.cloudPosDensity1,
            cloudPosDensity2 = base.cloudPosDensity2,
            cloudScale = base.cloudScale,
            cloudScrollRate = base.cloudScrollRate,
            cloudVariance = base.cloudVariance,
            cloudId = base.cloudId,
            bloomId = base.bloomId,
            sunId = base.sunId,
            moonId = base.moonId,
            moistureLevel = base.moistureLevel,
            dropletRadius = base.dropletRadius,
            iceLevel = base.iceLevel,
            rainbowId = base.rainbowId,
            haloId = base.haloId,
            reflectionProbeAmbiance = base.reflectionProbeAmbiance,
        )
    }
}
