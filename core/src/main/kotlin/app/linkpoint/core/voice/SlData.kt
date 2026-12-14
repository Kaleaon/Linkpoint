package app.linkpoint.core.voice

import java.util.UUID
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * The "SLData" data-channel protocol: UTF-8 JSON over the ordered SCTP
 * channel the engine creates before the offer. Carries the join/primary
 * handshake, throttled spatial position updates, per-peer mute/gain
 * frames, and the server's mixer power/VAD frames.
 *
 * Wire facts (official viewer `llvoicewebrtc.cpp` constants):
 *  - positions are GLOBAL world coordinates in centimetres (integers);
 *    headings are unit quaternions scaled by 100 (integers);
 *  - spatial updates are throttled to >= 100 ms and skipped when unchanged;
 *  - per-peer gains are integers with a viewer quirk: volume * 200 when a
 *    participant first joins, volume * 220 from setUserVolume — preserved
 *    deliberately; both scales are named constants here.
 *
 * Outbound frames have fixed shapes and only ever contain UUIDs, integers
 * and booleans, so they are built with a StringBuilder — no JSON
 * allocation on the 10 Hz position path. Inbound parsing runs at most at
 * the server's 100 ms frame cadence, which is control-plane frequency.
 * Adapted from the Lumiya tree's SLDataProtocol (org.json there;
 * kotlinx.serialization.json here, as the rest of this core uses).
 *
 * Trunk note: agent-id keys parse with `UUID.fromString` (lenient),
 * where linkpoint-base uses its strict-canonical `Uuid.parse`. A
 * non-canonical key is skipped like any other malformed entry either
 * way, and a real mixer's keys are canonical, so there is no
 * behavioural difference on real traffic.
 */
object SlData {

    const val MAX_AUDIO_DIST: Float = 50.0f
    const val POSITION_UPDATE_INTERVAL_MS: Long = 100L
    const val LEVEL_SCALE: Float = 0.005f
    const val LEVEL_START_POINT: Float = 0.18f
    const val SPEAKING_AUDIO_LEVEL: Float = 0.3f
    const val JOIN_GAIN_SCALE: Int = 200
    const val SET_GAIN_SCALE: Int = 220

    /** VoiceEarLocation (settings.xml): where the listener's ears are. */
    enum class EarLocation(val wireValue: Int) {
        CAMERA(0), AVATAR(1), MIXED(2)
    }

    /** A global position, centimetres, as sent on the wire. */
    data class GlobalPos(val x: Int, val y: Int, val z: Int) {
        companion object {
            /**
             * Region-local metres -> global centimetres. Computed in
             * Double: region origins reach ~256 000 m, where Float's
             * 24-bit mantissa can no longer resolve a centimetre.
             */
            fun fromLocal(regionOriginXM: Double, regionOriginYM: Double, local: FloatArray): GlobalPos =
                GlobalPos(
                    ((regionOriginXM + local[0]) * 100.0).roundToInt(),
                    ((regionOriginYM + local[1]) * 100.0).roundToInt(),
                    (local[2] * 100.0f).roundToInt()
                )

            /** Region handle + local metres -> global centimetres without allocating a FloatArray. */
            fun fromRegionHandle(regionHandle: Long, localX: Float, localY: Float, localZ: Float): GlobalPos {
                val originXM = (regionHandle ushr 32).toDouble()
                val originYM = (regionHandle and 0xFFFFFFFFL).toDouble()
                return GlobalPos(
                    ((originXM + localX) * 100.0).roundToInt(),
                    ((originYM + localY) * 100.0).roundToInt(),
                    (localZ * 100.0f).roundToInt(),
                )
            }
        }
    }

    /** A unit quaternion scaled by 100, as sent on the wire. */
    data class Heading(val x: Int, val y: Int, val z: Int, val w: Int) {
        companion object {
            val IDENTITY = Heading(0, 0, 0, 100)

            fun fromQuaternion(q: FloatArray): Heading = Heading(
                (q[0] * 100f).roundToInt(), (q[1] * 100f).roundToInt(),
                (q[2] * 100f).roundToInt(), (q[3] * 100f).roundToInt()
            )

            /** Z-up yaw quaternion (0 faces +X east, +PI/2 faces +Y north). */
            fun fromYaw(yawRadians: Float): Heading {
                val half = yawRadians * 0.5f
                return Heading(0, 0, (sin(half) * 100f).roundToInt(), (cos(half) * 100f).roundToInt())
            }

            /**
             * Z-up unit quaternion facing forward vector `(fx, fy, fz)` with world up `+Z`
             * (yaw around `+Z` followed by pitch around local `+Y`). Falls back to [IDENTITY]
             * on degenerate vectors.
             */
            fun fromForward(fx: Float, fy: Float, fz: Float): Heading {
                val len = sqrt(fx * fx + fy * fy + fz * fz)
                if (len <= 1e-5f) return IDENTITY
                val nx = fx / len
                val ny = fy / len
                val nz = (fz / len).coerceIn(-1f, 1f)
                val halfYaw = atan2(ny, nx) * 0.5f
                val halfPitch = -asin(nz) * 0.5f
                val sz = sin(halfYaw)
                val cz = cos(halfYaw)
                val sy = sin(halfPitch)
                val cy = cos(halfPitch)
                val qx = -sz * sy
                val qy = cz * sy
                val qz = sz * cy
                val qw = cz * cy
                return Heading(
                    (qx * 100f).roundToInt(),
                    (qy * 100f).roundToInt(),
                    (qz * 100f).roundToInt(),
                    (qw * 100f).roundToInt(),
                )
            }
        }
    }

    // ------------------------------------------------------------------
    // Outbound frames
    // ------------------------------------------------------------------

    fun joinFrame(primary: Boolean): String =
        if (primary) "{\"j\":{\"p\":true}}" else "{\"j\":{\"p\":false}}"

    fun leaveFrame(): String = "{\"l\":true}"

    fun pingFrame(): String = "{\"ping\":true}"

    /** Spatial frame: speaker pos/heading + listener pos/heading. */
    fun spatialFrame(sp: GlobalPos, sh: Heading, lp: GlobalPos, lh: Heading): String {
        val sb = StringBuilder(160)
        sb.append("{\"sp\":")
        appendPos(sb, sp)
        sb.append(",\"sh\":")
        appendHeading(sb, sh)
        sb.append(",\"lp\":")
        appendPos(sb, lp)
        sb.append(",\"lh\":")
        appendHeading(sb, lh)
        sb.append('}')
        return sb.toString()
    }

    fun muteFrame(agentId: UUID, muted: Boolean): String =
        "{\"m\":{\"$agentId\":$muted}}"

    /**
     * Per-peer gain frame. [initialJoin] selects the viewer's join scale
     * (x200); a user slider change uses the setUserVolume scale (x220).
     */
    fun gainFrame(agentId: UUID, volume: Float, initialJoin: Boolean): String {
        val scale = if (initialJoin) JOIN_GAIN_SCALE else SET_GAIN_SCALE
        return "{\"ug\":{\"$agentId\":${(volume * scale).roundToInt()}}}"
    }

    private fun appendPos(sb: StringBuilder, p: GlobalPos) {
        sb.append("{\"x\":").append(p.x)
            .append(",\"y\":").append(p.y)
            .append(",\"z\":").append(p.z).append('}')
    }

    private fun appendHeading(sb: StringBuilder, h: Heading) {
        sb.append("{\"x\":").append(h.x)
            .append(",\"y\":").append(h.y)
            .append(",\"z\":").append(h.z)
            .append(",\"w\":").append(h.w).append('}')
    }

    // ------------------------------------------------------------------
    // Speaking levels (viewer meter mapping)
    // ------------------------------------------------------------------

    /** Mixer power -> UI level in [0,1], the viewer's curve. */
    fun computeLevel(powerRaw: Float, vad: Boolean): Float {
        if (!vad && powerRaw <= 0f) return 0f
        return (LEVEL_START_POINT + powerRaw * LEVEL_SCALE).coerceIn(0f, 1f)
    }

    fun isSpeaking(level: Float, vad: Boolean): Boolean =
        vad || level >= SPEAKING_AUDIO_LEVEL

    // ------------------------------------------------------------------
    // Inbound frames
    // ------------------------------------------------------------------

    sealed interface Inbound {
        data class PeerJoined(val agentId: UUID, val primary: Boolean) : Inbound
        data class PeerLeft(val agentId: UUID) : Inbound
        data class PeerLevel(val agentId: UUID, val level: Float, val speaking: Boolean) : Inbound
        data class ModeratorMute(val agentId: UUID, val muted: Boolean) : Inbound
        data class ModeratorGain(val agentId: UUID, val gain: Int) : Inbound
    }

    private val json = Json { ignoreUnknownKeys = true }

    /** Lenient UUID parse for mixer keys; null when the key is not a UUID at all (skipped like any malformed entry). */
    private fun parseUuidOrNull(s: String): UUID? = runCatching { UUID.fromString(s) }.getOrNull()

    /**
     * Parse one inbound SLData message into zero or more events. Unknown
     * keys and malformed entries are skipped, never thrown — the channel
     * must survive a server frame this client predates.
     */
    fun parseInbound(text: String): List<Inbound> {
        val root = try {
            json.parseToJsonElement(text).jsonObject
        } catch (e: Exception) {
            return emptyList()
        }
        val events = ArrayList<Inbound>(4)
        for ((key, value) in root) {
            when (key) {
                "m" -> parseUuidBoolMap(value) { id, muted -> events.add(Inbound.ModeratorMute(id, muted)) }
                "ug" -> parseUuidIntMap(value) { id, gain -> events.add(Inbound.ModeratorGain(id, gain)) }
                else -> {
                    val agentId = parseUuidOrNull(key) ?: continue
                    val peer = try {
                        value.jsonObject
                    } catch (e: Exception) {
                        null
                    } ?: continue
                    val join = try {
                        peer["j"]?.jsonObject
                    } catch (e: Exception) {
                        null
                    }
                    if (join != null) {
                        events.add(Inbound.PeerJoined(agentId, join["p"]?.jsonPrimitive?.booleanOrNull ?: false))
                    }
                    if (peer["l"]?.jsonPrimitive?.booleanOrNull == true) {
                        events.add(Inbound.PeerLeft(agentId))
                    }
                    if ("p" in peer || "V" in peer) {
                        val power = peer["p"]?.jsonPrimitive?.doubleOrNull?.toFloat() ?: 0f
                        val vad = peer["V"]?.jsonPrimitive?.booleanOrNull ?: false
                        val level = computeLevel(power, vad)
                        events.add(Inbound.PeerLevel(agentId, level, isSpeaking(level, vad)))
                    }
                }
            }
        }
        return events
    }

    private inline fun parseUuidBoolMap(value: kotlinx.serialization.json.JsonElement?, emit: (UUID, Boolean) -> Unit) {
        val map = try {
            value?.jsonObject
        } catch (e: Exception) {
            null
        } ?: return
        for ((key, v) in map) {
            val id = parseUuidOrNull(key) ?: continue
            emit(id, v.jsonPrimitive.booleanOrNull ?: false)
        }
    }

    private inline fun parseUuidIntMap(value: kotlinx.serialization.json.JsonElement?, emit: (UUID, Int) -> Unit) {
        val map = try {
            value?.jsonObject
        } catch (e: Exception) {
            null
        } ?: return
        for ((key, v) in map) {
            val id = parseUuidOrNull(key) ?: continue
            // The content fallback keeps string-encoded integers readable.
            val gain = v.jsonPrimitive.intOrNull ?: v.jsonPrimitive.contentOrNull?.toIntOrNull() ?: 0
            emit(id, gain)
        }
    }
}
