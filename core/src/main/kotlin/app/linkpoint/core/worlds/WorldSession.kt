package app.linkpoint.core.worlds

import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Linkpoint Worlds (Track B) session seam — B0 offline planet spike.
 *
 * Precision rule (Joe, Dec 11 2026): world-space positions are [Double]
 * (f64) everywhere in this interface and the manifold math. f32 loses
 * ~1 mm by 8.4 km from origin, so camera-relative f32 conversion happens
 * only at render upload in the shell, never in session state. Designing
 * the interface f64 now avoids a breaking change when worlds grow.
 *
 * TPV isolation rule: federated identity/keys and any Worlds cache stay
 * segregated from SL credentials/cache (cache/sl vs cache/federated).
 * This session holds no SL credential, reads no SL cache, and the login
 * UI shows SL splash/ToS only on SL logins. Keep it that way.
 *
 * The interface is the contract a future Rust `worlds-core` (iroh + Loro)
 * implements behind JNI/UniFFI; [LocalWorldSession] is the pure-Kotlin
 * offline implementation that proves the UX seam first.
 */

/** Immutable world definition. [genVersion] is pinned per world so improving generation never reshapes an existing home. */
data class PlanetParams(
    val seed: Long,
    val genVersion: Int = 1,
    val radius: Double = 64.0,
    val name: String = "My World",
)

/** Directional intent from any control scheme; shells feed intent, not button events. */
data class MoveInput(
    val strafe: Double = 0.0, // -1..1, + = right
    val forward: Double = 0.0, // -1..1, + = forward
    val yawRate: Double = 0.0, // radians per second, + = turn left
    val pitchRate: Double = 0.0, // radians per second, + = look up
    val jump: Boolean = false,
    val fly: Boolean = false,
    val descend: Boolean = false,
) {
    companion object {
        val NONE = MoveInput()
    }
}

/** Avatar state in world space. Position is feet-on-surface (plus jump/fly altitude), f64. */
data class AvatarState(
    val position: Vec3d,
    val orientation: Quatd,
    val camPitch: Double = 0.0,
    val radialVelocity: Double = 0.0,
    val grounded: Boolean = true,
) {
    /** Local up: radial direction from planet centre (origin). */
    val up: Vec3d get() = position.normalized(Vec3d.Y)
    val forward: Vec3d get() = orientation.rotate(Vec3d.NEG_Z)
    val right: Vec3d get() = orientation.rotate(Vec3d.X)
}

interface WorldSession {
    val params: PlanetParams
    val displayName: String
    val state: AvatarState

    /** Advance the simulation by [dtSeconds] under [input]. Returns the new state. */
    fun tick(input: MoveInput, dtSeconds: Double): AvatarState

    /** Terrain height above [PlanetParams.radius] along a unit direction; the collision surface. */
    fun heightAt(direction: Vec3d): Double

    /** Third-person camera pose (position, orientation), f64; shell converts camera-relative f32 at upload. */
    fun cameraPose(eyeHeight: Double = 1.6, boomDistance: Double = 5.0): Pair<Vec3d, Quatd>

    fun leave()
}

/**
 * Offline single-avatar planet. Deterministic: same seed + genVersion =>
 * identical terrain on every device. No network, no account, no SL state.
 */
class LocalWorldSession(
    override val params: PlanetParams,
    override val displayName: String,
) : WorldSession {

    override var state: AvatarState = spawn()
        private set

    private fun spawn(): AvatarState {
        // Spawn on the equator facing -Z, up = +Y: identity orientation.
        val dir = Vec3d.Y
        val pos = dir * (params.radius + heightAt(dir))
        return AvatarState(position = pos, orientation = Quatd.IDENTITY)
    }

    override fun heightAt(direction: Vec3d): Double {
        val d = direction.normalized(Vec3d.Y)
        // Seeded 3D value-noise fBm on the unit sphere. Pure function of
        // (seed, genVersion, direction): identical on every peer.
        var amp = 3.2
        var freq = 2.0
        var sum = 0.0
        var norm = 0.0
        repeat(4) { octave ->
            sum += amp * valueNoise(d * freq, params.seed + octave * 0x9E3779B97F4A7C15uL.toLong() + params.genVersion)
            norm += amp
            amp *= 0.5
            freq *= 2.1
        }
        // Range roughly -3.2..+3.2 m around sea level (radius); bias land up a little.
        return sum / norm * 3.2 + 0.8
    }

    override fun tick(input: MoveInput, dtSeconds: Double): AvatarState {
        if (!dtSeconds.isFinite()) return state
        val dt = dtSeconds.coerceIn(0.0, 0.1)
        if (dt == 0.0) return state
        var s = state

        // 1. Parallel transport: rotate current frame by shortest arc from
        //    its up to the surface normal here. No pole flips, no gimbal lock.
        val targetUp = s.position.normalized(Vec3d.Y)
        val currentUp = s.orientation.rotate(Vec3d.Y)
        val align = Quatd.fromRotationArc(currentUp, targetUp)
        var orientation = (align * s.orientation).normalized()

        // 2. Yaw around the new local up (frame-rate independent angular rates, rad/s).
        val yawDelta = input.yawRate * dt
        if (yawDelta != 0.0 && yawDelta.isFinite()) {
            orientation = (Quatd.fromAxisAngle(targetUp, yawDelta) * orientation).normalized()
        }
        val pitchDelta = if (input.pitchRate.isFinite()) input.pitchRate * dt else 0.0
        val pitch = (s.camPitch + pitchDelta).coerceIn(-1.4, 1.4)

        // 3. Tangent-plane movement, preserving radial velocity for jump/fly.
        val wasGrounded = s.grounded && !input.fly
        val forward = orientation.rotate(Vec3d.NEG_Z)
        val right = orientation.rotate(Vec3d.X)
        val wish = (right * input.strafe + forward * input.forward)
        val wishDir = if (wish.length() > 1e-9) wish.normalized(Vec3d.ZERO) else Vec3d.ZERO
        val speed = if (input.fly) FLY_SPEED else WALK_SPEED
        var pos = s.position + wishDir * (speed * dt)

        // 4. Radial dynamics: gravity toward centre, jump impulse, fly lift/descend.
        var radialVel = s.radialVelocity
        val posDir = pos.normalized(Vec3d.Y)
        val groundR = params.radius + heightAt(posDir)
        var grounded = wasGrounded
        if (input.fly) {
            radialVel = when {
                input.jump && !input.descend -> FLY_SPEED * 0.6
                input.descend && !input.jump -> -FLY_SPEED * 0.6
                else -> 0.0
            }
            grounded = false
        } else if (wasGrounded && input.jump) {
            if (pos.length() < groundR) {
                pos = posDir * groundR
            }
            radialVel = JUMP_SPEED
            grounded = false
        } else if (wasGrounded) {
            pos = posDir * groundR
            radialVel = 0.0
            grounded = true
        }
        if (!input.fly && !grounded) {
            radialVel -= GRAVITY * dt
        }
        if (!grounded) {
            val upNow = pos.normalized(Vec3d.Y)
            pos += upNow * (radialVel * dt)
            val newDir = pos.normalized(Vec3d.Y)
            val newGroundR = params.radius + heightAt(newDir)
            if (pos.length() <= newGroundR) {
                pos = newDir * newGroundR
                if (radialVel < 0.0 || (radialVel == 0.0 && !input.fly)) {
                    radialVel = 0.0
                    if (!input.fly) {
                        grounded = true
                    }
                }
            }
        }

        s = AvatarState(pos, orientation, pitch, radialVel, grounded)
        state = s
        return s
    }

    override fun cameraPose(eyeHeight: Double, boomDistance: Double): Pair<Vec3d, Quatd> {
        val s = state
        val camRot = (s.orientation * Quatd.fromAxisAngle(Vec3d.X, s.camPitch)).normalized()
        val camPos = s.position + s.up * eyeHeight + camRot.rotate(Vec3d.Z) * boomDistance
        return camPos to camRot
    }

    override fun leave() {
        // Offline: nothing to release. Federated sessions will close the
        // iroh endpoint and flush the CRDT snapshot here — into the
        // segregated federated cache, never the SL cache.
    }

    companion object {
        const val WALK_SPEED = 6.0
        const val FLY_SPEED = 14.0
        const val JUMP_SPEED = 4.5
        const val GRAVITY = 9.81
    }
}

/** Deterministic hash-lattice value noise in 3D, output in -1..1. */
internal fun valueNoise(p: Vec3d, seed: Long): Double {
    val xi = kotlin.math.floor(p.x).toLong()
    val yi = kotlin.math.floor(p.y).toLong()
    val zi = kotlin.math.floor(p.z).toLong()
    val xf = p.x - xi
    val yf = p.y - yi
    val zf = p.z - zi
    fun fade(t: Double) = t * t * (3.0 - 2.0 * t)
    val u = fade(xf)
    val v = fade(yf)
    val w = fade(zf)
    fun lattice(x: Long, y: Long, z: Long): Double {
        var h = seed
        h = h xor (x * 0xBF58476D1CE4E5B9uL.toLong())
        h = h xor (y * 0x94D049BB133111EBuL.toLong())
        h = h xor (z * 0x2545F4914F6CDD1DuL.toLong())
        h = h xor (h ushr 30)
        h *= 0xBF58476D1CE4E5B9uL.toLong()
        h = h xor (h ushr 27)
        h *= 0x94D049BB133111EBuL.toLong()
        h = h xor (h ushr 31)
        // Top 53 bits -> 0..1 -> -1..1
        return ((h ushr 11).toDouble() / (1L shl 53).toDouble()) * 2.0 - 1.0
    }
    fun lerp(a: Double, b: Double, t: Double) = a + (b - a) * t
    return lerp(
        lerp(lerp(lattice(xi, yi, zi), lattice(xi + 1, yi, zi), u), lerp(lattice(xi, yi + 1, zi), lattice(xi + 1, yi + 1, zi), u), v),
        lerp(lerp(lattice(xi, yi, zi + 1), lattice(xi + 1, yi, zi + 1), u), lerp(lattice(xi, yi + 1, zi + 1), lattice(xi + 1, yi + 1, zi + 1), u), v),
        w,
    )
}

/** f64 3-vector for world space. Render code converts to f32 camera-relative at upload. */
data class Vec3d(val x: Double, val y: Double, val z: Double) {
    operator fun plus(o: Vec3d) = Vec3d(x + o.x, y + o.y, z + o.z)
    operator fun minus(o: Vec3d) = Vec3d(x - o.x, y - o.y, z - o.z)
    operator fun times(s: Double) = Vec3d(x * s, y * s, z * s)
    fun dot(o: Vec3d) = x * o.x + y * o.y + z * o.z
    fun cross(o: Vec3d) = Vec3d(y * o.z - z * o.y, z * o.x - x * o.z, x * o.y - y * o.x)
    fun length() = sqrt(dot(this))
    fun normalized(fallback: Vec3d): Vec3d {
        val l = length()
        return if (l > 1e-12) Vec3d(x / l, y / l, z / l) else fallback
    }
    companion object {
        val ZERO = Vec3d(0.0, 0.0, 0.0)
        val X = Vec3d(1.0, 0.0, 0.0)
        val Y = Vec3d(0.0, 1.0, 0.0)
        val Z = Vec3d(0.0, 0.0, 1.0)
        val NEG_Z = Vec3d(0.0, 0.0, -1.0)
    }
}

/** f64 quaternion (x, y, z, w), right-handed Y-up world frame. */
data class Quatd(val x: Double, val y: Double, val z: Double, val w: Double) {
    operator fun times(o: Quatd) = Quatd(
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
        w * o.w - x * o.x - y * o.y - z * o.z,
    )
    fun rotate(v: Vec3d): Vec3d {
        val u = Vec3d(x, y, z)
        val t = u.cross(v) * 2.0
        return v + t * w + u.cross(t)
    }
    fun normalized(): Quatd {
        val l = sqrt(x * x + y * y + z * z + w * w)
        return if (l > 1e-12) Quatd(x / l, y / l, z / l, w / l) else IDENTITY
    }
    companion object {
        val IDENTITY = Quatd(0.0, 0.0, 0.0, 1.0)
        fun fromAxisAngle(axis: Vec3d, angle: Double): Quatd {
            val a = axis.normalized(Vec3d.Y)
            val s = sin(angle / 2.0)
            return Quatd(a.x * s, a.y * s, a.z * s, cos(angle / 2.0))
        }

        /** Shortest-arc rotation taking unit [from] to unit [to]; stable at the antipode. */
        fun fromRotationArc(from: Vec3d, to: Vec3d): Quatd {
            val d = from.dot(to).coerceIn(-1.0, 1.0)
            if (d > 1.0 - 1e-12) return IDENTITY
            if (d < -1.0 + 1e-12) {
                // 180 degrees: pick any axis orthogonal to `from`.
                val axis = if (kotlin.math.abs(from.x) < 0.9) from.cross(Vec3d.X) else from.cross(Vec3d.Y)
                return fromAxisAngle(axis.normalized(Vec3d.X), kotlin.math.PI)
            }
            val axis = from.cross(to)
            return Quatd(axis.x, axis.y, axis.z, 1.0 + d).normalized()
        }
    }
}
