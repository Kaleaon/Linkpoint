package app.linkpoint.core.scene

import java.util.UUID
import kotlin.math.ln
import kotlin.math.max

/**
 * Killer Frost water prims (studio-plan/water-prims-format.md, Phase 5 track):
 * an in-world prim whose hover text is exactly one U+2800 character is water —
 * its description carries the water settings, its face 0 colour is the water
 * colour, and its face 0 alpha is the clarity. Other viewers just see a normal
 * prim, so the plain prim stays a fair stand-in for the water.
 *
 * This file is the pure part: marker detection, the description-token parser,
 * the colour/clarity formulas, and the per-appearance fetch tracker. Rendering
 * rules (hide the prim's faces, surface = faces with scaled normal z > 0.5,
 * untortured yaw-only box = finite water box with side walls) live with the
 * renderer integration, which follows once this lands.
 */
object WaterPrim {
    /** BRAILLE PATTERN BLANK — the marker, exactly one of these as the hover text. */
    const val MARKER: Char = '\u2800'

    /** True when [hoverText], trimmed, is exactly one U+2800 marker (spec §1). */
    fun isWaterMarker(hoverText: String?): Boolean {
        if (hoverText == null) return false
        val t = hoverText.trim()
        return t.length == 1 && t[0] == MARKER
    }

    /**
     * Water colour = face 0 colour; clarity = face 0 alpha (spec §2).
     * Lower alpha means clearer water.
     */
    fun clarityFromFaceAlpha(alpha: Float): Float = max((25f - 25f * alpha.coerceIn(0f, 1f)) / 2f, MIN_CLARITY)

    /** SL fog is `0.98^(distance*density)`; density from clarity (spec §2). */
    fun fogDensityFromClarity(clarity: Float): Float = (-1.0 / (clarity.coerceAtLeast(MIN_CLARITY).toDouble() * ln(0.98))).toFloat()

    /** The surface is the faces whose normal points up in the prim's local frame (spec §4). */
    fun isSurfaceFace(scaledNormalZ: Float): Boolean = scaledNormalZ > 0.5f

    /** Face 0 RGB, or white when the object has no texture entry yet. */
    fun faceZeroRgb(entry: TextureEntry?): Rgb {
        val c = entry?.face(0)?.color
        return Rgb(c?.getOrNull(0) ?: 1f, c?.getOrNull(1) ?: 1f, c?.getOrNull(2) ?: 1f)
    }

    /** Face 0 alpha, or 1 (opaque — murkiest) when the object has no texture entry yet. */
    fun faceZeroAlpha(entry: TextureEntry?): Float = entry?.face(0)?.color?.getOrNull(3) ?: 1f

    /** Clarity straight from a live texture entry (face 0 alpha). */
    fun clarityFromEntry(entry: TextureEntry?): Float = clarityFromFaceAlpha(faceZeroAlpha(entry))

    const val MIN_CLARITY: Float = 0.05f

    /**
     * Parse a water-prim description (spec §3): space-separated tokens, each a
     * one-letter key followed directly by its value (no `=`, no space between
     * them); vectors comma-separated with no spaces; numbers use period
     * decimals. Unknown tokens and bad values are ignored; values are clamped
     * to the spec's ranges; a setting left out is null, meaning "follow the
     * region's or parcel's EEP water". Old keys `c`/`f`/`t`/`q` were removed —
     * colour and clarity now come from face 0 — and are ignored as unknown.
     * An empty description means plain water (all nulls, not a displacer).
     * Later tokens win over earlier ones for the same key.
     */
    fun parseDescription(description: String): WaterPrimSettings {
        var s = WaterPrimSettings()
        if (description.isBlank()) return s
        for (token in description.trim().split(Regex("\\s+"))) {
            if (token.isEmpty()) continue
            if (token == "d") {
                s = s.copy(isDisplacer = true)
                continue
            }
            val key = token[0]
            val value = token.substring(1)
            if (value.isEmpty()) continue
            when (key) {
                'x' -> when (value) {
                    "r" -> s = s.copy(displacerCut = DisplacerCut.REGION)
                    "p" -> s = s.copy(displacerCut = DisplacerCut.PRIMS)
                    "rp" -> s = s.copy(displacerCut = DisplacerCut.BOTH)
                    "0" -> s = s.copy(displacerCut = DisplacerCut.NONE)
                    // Anything else: bad value, ignored.
                }

                'k' -> parseFloat(value)?.let { s = s.copy(wakeStrength = it.coerceIn(0f, 10f)) }

                'u' -> parseFloat(value)?.let { s = s.copy(underwaterFogModifier = it.coerceIn(0f, 20f)) }

                'n' -> parseVec3(value)?.let { s = s.copy(waveletNormalScale = it.map { v -> v.coerceIn(0f, 10f) }.toFloatArray()) }

                'w' -> parseVec2(value)?.let { s = s.copy(largeWaveDirection = it.map { v -> v.coerceIn(-20f, 20f) }.toFloatArray()) }

                'v' -> parseVec2(value)?.let { s = s.copy(smallWaveDirection = it.map { v -> v.coerceIn(-20f, 20f) }.toFloatArray()) }

                'r' -> parseVec2(value)?.let { s = s.copy(fresnel = it.map { v -> v.coerceIn(0f, 1f) }.toFloatArray()) }

                'a' -> parseFloat(value)?.let { s = s.copy(refractionAbove = it.coerceIn(0f, 3f)) }

                'b' -> parseFloat(value)?.let { s = s.copy(refractionBelow = it.coerceIn(0f, 3f)) }

                'l' -> parseFloat(value)?.let { s = s.copy(blurMultiplier = it.coerceIn(-0.5f, 0.5f)) }

                'm' -> parseUuid(value)?.let { s = s.copy(normalMapId = it) }

                'R' -> when (value) {
                    "i" -> s = s.copy(refractionMode = RefractionMode.IOR)
                    "s" -> s = s.copy(refractionMode = RefractionMode.SIMPLE)
                }

                'D' -> parseFloat(value)?.let { s = s.copy(refractionDepth = it.coerceIn(0.1f, 50f)) }

                'P' -> parseFloat(value)?.let { s = s.copy(dispersion = it.coerceIn(0f, 1f)) }

                'W' -> parseFloat(value)?.let { s = s.copy(windSpeed = it.coerceIn(0.1f, 50f)) }

                'O' -> parseFloat(value)?.let { s = s.copy(windRotation = ((it % 360f) + 360f) % 360f) }

                'T' -> parseFloat(value)?.let { s = s.copy(turbulence = it.coerceIn(0f, 1f)) }

                'S' -> parseFloat(value)?.let { s = s.copy(timeScale = it.coerceIn(0f, 4f)) }

                'C' -> parseFloat(value)?.let { s = s.copy(caustics = it.coerceIn(0f, 10f)) }

                'V' -> parseBool01(value)?.let { s = s.copy(volumetricLighting = it) }

                'Y' -> parseBool01(value)?.let { s = s.copy(dynamicWaves = it) }

                'U' -> parseBool01(value)?.let { s = s.copy(underwaterEffect = it) }
                // Unknown keys (including the removed c/f/t/q) are ignored.
            }
        }
        return s
    }

    private fun parseFloat(value: String): Float? = value.toFloatOrNull()?.takeIf { it.isFinite() }

    private fun parseVec2(value: String): List<Float>? {
        val parts = value.split(",")
        if (parts.size != 2) return null
        val nums = parts.map { parseFloat(it) ?: return null }
        return nums
    }

    private fun parseVec3(value: String): List<Float>? {
        val parts = value.split(",")
        if (parts.size != 3) return null
        val nums = parts.map { parseFloat(it) ?: return null }
        return nums
    }

    private fun parseBool01(value: String): Boolean? = when (value) {
        "0" -> false
        "1" -> true
        else -> null
    }

    private fun parseUuid(value: String): UUID? = try {
        UUID.fromString(value).takeIf { it != UUID(0, 0) }
    } catch (_: IllegalArgumentException) {
        null
    }
}

/** What a displacer cuts: region water (`r`), water prims (`p`), both (`rp`, default), or neither (`0`). */
enum class DisplacerCut { REGION, PRIMS, BOTH, NONE }

/** Refraction mode (`R`): IOR (`i`) or simple (`s`). */
enum class RefractionMode { IOR, SIMPLE }

data class Rgb(val r: Float, val g: Float, val b: Float)

/**
 * Parsed water-prim description settings (spec §3). Every nullable field is
 * "left out" — the renderer falls back to the region's or parcel's EEP water
 * for it. [isDisplacer] / [displacerCut] are never null: `d` marks a displacer
 * (not water) and `x` defaults to [DisplacerCut.BOTH].
 */
data class WaterPrimSettings(
    val isDisplacer: Boolean = false,
    val displacerCut: DisplacerCut = DisplacerCut.BOTH,
    val wakeStrength: Float? = null,
    val underwaterFogModifier: Float? = null,
    val waveletNormalScale: FloatArray? = null,
    val largeWaveDirection: FloatArray? = null,
    val smallWaveDirection: FloatArray? = null,
    val fresnel: FloatArray? = null,
    val refractionAbove: Float? = null,
    val refractionBelow: Float? = null,
    val blurMultiplier: Float? = null,
    val normalMapId: UUID? = null,
    val refractionMode: RefractionMode? = null,
    val refractionDepth: Float? = null,
    val dispersion: Float? = null,
    val windSpeed: Float? = null,
    val windRotation: Float? = null,
    val turbulence: Float? = null,
    val timeScale: Float? = null,
    val caustics: Float? = null,
    val volumetricLighting: Boolean? = null,
    val dynamicWaves: Boolean? = null,
    val underwaterEffect: Boolean? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (other !is WaterPrimSettings) return false
        return isDisplacer == other.isDisplacer && displacerCut == other.displacerCut &&
            wakeStrength == other.wakeStrength && underwaterFogModifier == other.underwaterFogModifier &&
            floatArrayEquals(waveletNormalScale, other.waveletNormalScale) &&
            floatArrayEquals(largeWaveDirection, other.largeWaveDirection) &&
            floatArrayEquals(smallWaveDirection, other.smallWaveDirection) &&
            floatArrayEquals(fresnel, other.fresnel) &&
            refractionAbove == other.refractionAbove && refractionBelow == other.refractionBelow &&
            blurMultiplier == other.blurMultiplier && normalMapId == other.normalMapId &&
            refractionMode == other.refractionMode && refractionDepth == other.refractionDepth &&
            dispersion == other.dispersion && windSpeed == other.windSpeed &&
            windRotation == other.windRotation && turbulence == other.turbulence &&
            timeScale == other.timeScale && caustics == other.caustics &&
            volumetricLighting == other.volumetricLighting && dynamicWaves == other.dynamicWaves &&
            underwaterEffect == other.underwaterEffect
    }

    override fun hashCode(): Int {
        var h = isDisplacer.hashCode() * 31 + displacerCut.hashCode()
        h = h * 31 + (wakeStrength?.hashCode() ?: 0)
        h = h * 31 + (underwaterFogModifier?.hashCode() ?: 0)
        h = h * 31 + (waveletNormalScale?.contentHashCode() ?: 0)
        h = h * 31 + (largeWaveDirection?.contentHashCode() ?: 0)
        h = h * 31 + (smallWaveDirection?.contentHashCode() ?: 0)
        h = h * 31 + (fresnel?.contentHashCode() ?: 0)
        h = h * 31 + (refractionAbove?.hashCode() ?: 0)
        h = h * 31 + (refractionBelow?.hashCode() ?: 0)
        h = h * 31 + (blurMultiplier?.hashCode() ?: 0)
        h = h * 31 + (normalMapId?.hashCode() ?: 0)
        h = h * 31 + (refractionMode?.hashCode() ?: 0)
        h = h * 31 + (refractionDepth?.hashCode() ?: 0)
        h = h * 31 + (dispersion?.hashCode() ?: 0)
        h = h * 31 + (windSpeed?.hashCode() ?: 0)
        h = h * 31 + (windRotation?.hashCode() ?: 0)
        h = h * 31 + (turbulence?.hashCode() ?: 0)
        h = h * 31 + (timeScale?.hashCode() ?: 0)
        h = h * 31 + (caustics?.hashCode() ?: 0)
        h = h * 31 + (volumetricLighting?.hashCode() ?: 0)
        h = h * 31 + (dynamicWaves?.hashCode() ?: 0)
        h = h * 31 + (underwaterEffect?.hashCode() ?: 0)
        return h
    }
}

/** Null-safe float-array equality (a top-level function, not an extension, so the stdlib `contentEquals` is what the non-null branch calls). */
private fun floatArrayEquals(a: FloatArray?, b: FloatArray?): Boolean = if (a == null || b == null) a == null && b == null else a.contentEquals(b)

/**
 * Which marked prims still need their description fetched (spec §1: viewers
 * only re-read the description when the marker appears). Pure state — the
 * session owns the network send. [note] fires [Event.Fetch] once per marker
 * appearance; the session calls [markFetched] when the
 * `RequestObjectPropertiesFamily` actually goes out, so a batch bound leaves
 * the fetch pending for the next batch instead of dropping it. Clearing the
 * marker fires [Event.Clear] so the settings drop; a later re-appearance
 * fetches again.
 */
class WaterPrimTracker {
    sealed interface Event {
        data class Fetch(val objectId: UUID) : Event
        data class Clear(val objectId: UUID) : Event
        data object None : Event
    }

    private val marked = HashSet<UUID>()

    fun note(objectId: UUID?, isMarker: Boolean, isInWorld: Boolean): Event {
        val id = objectId ?: return Event.None
        val markedNow = isMarker && isInWorld
        return if (markedNow) {
            if (id in marked) Event.None else Event.Fetch(id)
        } else {
            if (marked.remove(id)) Event.Clear(id) else Event.None
        }
    }

    /** The fetch for [objectId] went out — later batches must not re-offer it. */
    fun markFetched(objectId: UUID) {
        marked.add(objectId)
    }

    fun isMarked(objectId: UUID): Boolean = marked.contains(objectId)

    /** Drop tracked ids for objects that left the region. */
    fun prune(knownIds: Set<UUID>) {
        marked.retainAll(knownIds)
    }

    /** Drop specific departed object ids without scanning the full scene. */
    fun removeAll(objectIds: Collection<UUID>) {
        if (objectIds.isEmpty()) return
        marked.removeAll(objectIds)
    }

    fun clear() {
        marked.clear()
    }

    val markedCount: Int get() = marked.size
}
