package app.linkpoint.core.scene

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.UUID
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Active camera control mode in the 3D world viewport. */
enum class CameraMode(val label: String) {
    /** Third-person movement mode locked behind the avatar's head; turning the camera turns the avatar. */
    ORBIT("Follow"),

    /** First-person view from the avatar's head with reticle targeting; turning the camera turns the avatar. */
    MOUSELOOK("Mouselook"),

    /** Camera-only orbit around the avatar or a focused world point without moving or turning the avatar. */
    FOCUS("Free Orbit"),

    /** Camera-only free pan decoupled from the avatar; dragging pans the camera without moving the avatar. */
    FREE_PAN("Camera Pan"),
    ;

    /** True when turning the camera should turn the avatar's facing heading in lockstep. */
    val couplesAvatarHeading: Boolean
        get() = this == ORBIT || this == MOUSELOOK

    /** True when the camera is decoupled from normal avatar follow/mouselook. */
    val isDecoupled: Boolean
        get() = this == FOCUS || this == FREE_PAN
}

/**
 * Target anchor for [CameraMode.FOCUS], supporting both static world coordinates and live
 * entity tracking via [localId] and/or [fullId].
 */
data class CameraFocusTarget(
    val fallbackPosition: Vec3,
    val localId: Long? = null,
    val fullId: UUID? = null,
    val displayName: String? = null,
) {
    /** True when this target can be resolved dynamically against [SceneStore] each frame. */
    val isTrackedEntity: Boolean
        get() = localId != null || fullId != null
}

/** Deterministic camera angle presets relative to the avatar's current facing yaw. */
enum class CameraSnapPreset(
    val label: String,
    val yawOffsetRad: Float,
    val pitchRad: Float,
    val distanceMeters: Float,
    val decouplesAvatar: Boolean,
) {
    BEHIND(
        label = "Behind",
        yawOffsetRad = 0f,
        pitchRad = CameraRig.DEFAULT_PITCH,
        distanceMeters = CameraRig.DEFAULT_DISTANCE,
        decouplesAvatar = false,
    ),
    SHOULDER(
        label = "Shoulder",
        yawOffsetRad = 0.24f,
        pitchRad = 0.18f,
        distanceMeters = 3.2f,
        decouplesAvatar = false,
    ),
    FRONT(
        label = "Front",
        yawOffsetRad = PI.toFloat(),
        pitchRad = 0.14f,
        distanceMeters = 3.8f,
        decouplesAvatar = true,
    ),
    LEFT(
        label = "Left",
        yawOffsetRad = (PI / 2.0).toFloat(),
        pitchRad = 0.18f,
        distanceMeters = 4.6f,
        decouplesAvatar = true,
    ),
    RIGHT(
        label = "Right",
        yawOffsetRad = -(PI / 2.0).toFloat(),
        pitchRad = 0.18f,
        distanceMeters = 4.6f,
        decouplesAvatar = true,
    ),
    OVERHEAD(
        label = "Overhead",
        yawOffsetRad = 0f,
        pitchRad = 1.15f,
        distanceMeters = 12.0f,
        decouplesAvatar = false,
    ),
}

/** User-saved camera snap angle relative to the avatar's facing heading. */
data class CameraSnapAngle(
    val yawOffsetRad: Float,
    val pitchRad: Float,
    val distanceMeters: Float,
    val decouplesAvatar: Boolean,
) {
    fun serialize(): String = "$yawOffsetRad|$pitchRad|$distanceMeters|${if (decouplesAvatar) 1 else 0}"

    companion object {
        fun parse(raw: String?): CameraSnapAngle? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.trim().split('|')
            if (parts.size != 4) return null
            val yawOffset = parts[0].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val pitch = parts[1].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val dist = parts[2].toFloatOrNull()?.takeIf { it.isFinite() } ?: return null
            val decouples = when (parts[3]) {
                "1", "true" -> true
                "0", "false" -> false
                else -> return null
            }
            return CameraSnapAngle(
                yawOffsetRad = CameraRig.wrapAngle(yawOffset),
                pitchRad = pitch.coerceIn(-0.45f, 1.42f),
                distanceMeters = dist.coerceIn(CameraRig.MIN_DISTANCE, CameraRig.MAX_DISTANCE),
                decouplesAvatar = decouples,
            )
        }
    }
}

/** Pure decision output describing whether and how a frame should dispatch avatar movement/turning. */
data class CameraMovementStep(
    val shouldDispatch: Boolean,
    val avatarYaw: Float,
    val effectiveTurn: Int,
    val headingChangedFromCamera: Boolean = false,
)

/** Saved camera preset bookmark for Phototools. */
data class CameraBookmark(
    val id: String,
    val name: String,
    val yaw: Float,
    val pitch: Float,
    val distance: Float,
    val fovDegrees: Float = 60f,
    val mode: CameraMode = CameraMode.ORBIT,
    /** Orbit anchor restored in [CameraMode.FOCUS]; null orbits the avatar. */
    val focusTarget: Vec3? = null,
    /** Pan offset restored in [CameraMode.FREE_PAN]. */
    val freeOffset: Vec3 = Vec3.ZERO,
    /** Camera roll in degrees, restored on apply. */
    val rollDegrees: Float = 0f,
) {
    companion object {
        const val MAX_SAVED_BOOKMARKS = 50
        const val MAX_NAME_LENGTH = 64
    }
}

/**
 * JSON codec for [CameraBookmark] persistence. Malformed payloads decode to an empty list,
 * blank-named entries are dropped, numeric fields are clamped to rig limits, and the list is
 * capped at [CameraBookmark.MAX_SAVED_BOOKMARKS].
 */
object CameraBookmarkCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    fun encode(bookmarks: List<CameraBookmark>): String {
        val arr = buildJsonArray {
            for (b in bookmarks.take(CameraBookmark.MAX_SAVED_BOOKMARKS)) {
                val name = b.name.trim().take(CameraBookmark.MAX_NAME_LENGTH)
                if (name.isEmpty()) continue
                add(
                    buildJsonObject {
                        put("id", b.id)
                        put("name", name)
                        put("yaw", b.yaw.toDouble())
                        put("pitch", b.pitch.toDouble())
                        put("distance", b.distance.toDouble())
                        put("fovDegrees", b.fovDegrees.toDouble())
                        put("mode", b.mode.name)
                        b.focusTarget?.let { put("focusTarget", vecToJson(it)) }
                        put("freeOffset", vecToJson(b.freeOffset))
                        put("rollDegrees", b.rollDegrees.toDouble())
                    },
                )
            }
        }
        return arr.toString()
    }

    fun decode(raw: String?): List<CameraBookmark> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = runCatching { json.parseToJsonElement(raw.trim()) }.getOrNull() ?: return emptyList()
        val arr = when (root) {
            is JsonArray -> root
            is JsonObject -> root["items"] as? JsonArray ?: return emptyList()
            else -> return emptyList()
        }
        val out = ArrayList<CameraBookmark>(minOf(arr.size, CameraBookmark.MAX_SAVED_BOOKMARKS))
        for (elem in arr) {
            if (out.size >= CameraBookmark.MAX_SAVED_BOOKMARKS) break
            val obj = elem as? JsonObject ?: continue
            val name = obj.stringOrNull("name")?.trim()?.take(CameraBookmark.MAX_NAME_LENGTH)
            if (name.isNullOrEmpty()) continue
            val yaw = obj.floatOrNull("yaw") ?: continue
            val pitch = obj.floatOrNull("pitch") ?: continue
            val distance = obj.floatOrNull("distance") ?: continue
            out += CameraBookmark(
                id = obj.stringOrNull("id")?.trim()?.take(64).orEmpty().ifEmpty { name },
                name = name,
                yaw = CameraRig.wrapAngle(yaw),
                pitch = pitch.coerceIn(-1.42f, 1.42f),
                distance = distance.coerceIn(CameraRig.MIN_DISTANCE, CameraRig.MAX_DISTANCE),
                fovDegrees = (obj.floatOrNull("fovDegrees") ?: obj.floatOrNull("fov") ?: 60f)
                    .coerceIn(CameraRig.MIN_FOV_DEGREES, CameraRig.MAX_FOV_DEGREES),
                mode = CameraMode.entries.firstOrNull { it.name == obj.stringOrNull("mode") }
                    ?: CameraMode.ORBIT,
                focusTarget = (obj["focusTarget"] as? JsonObject)?.let { vecFromJson(it) },
                freeOffset = (obj["freeOffset"] as? JsonObject)?.let { vecFromJson(it) } ?: Vec3.ZERO,
                rollDegrees = (obj.floatOrNull("rollDegrees") ?: 0f)
                    .coerceIn(CameraRig.MIN_ROLL_DEGREES, CameraRig.MAX_ROLL_DEGREES),
            )
        }
        return out
    }

    private fun vecToJson(v: Vec3): JsonObject = buildJsonObject {
        put("x", v.x.toDouble())
        put("y", v.y.toDouble())
        put("z", v.z.toDouble())
    }

    private fun vecFromJson(obj: JsonObject): Vec3? {
        val x = obj.floatOrNull("x") ?: return null
        val y = obj.floatOrNull("y") ?: return null
        val z = obj.floatOrNull("z") ?: return null
        return Vec3(
            x.coerceIn(-MAX_COORD, MAX_COORD),
            y.coerceIn(-MAX_COORD, MAX_COORD),
            z.coerceIn(-MAX_COORD, MAX_COORD),
        )
    }

    private fun JsonObject.stringOrNull(key: String): String? = runCatching { this[key]?.jsonPrimitive?.contentOrNull }.getOrNull()

    private fun JsonObject.floatOrNull(key: String): Float? = runCatching { this[key]?.jsonPrimitive?.doubleOrNull?.toFloat() }.getOrNull()
        ?.takeIf { it.isFinite() }

    private const val MAX_COORD = 4096f
}

/** OpenXR-ready stereo camera configuration (dual-eye IPD + pose offsets). */
data class StereoConfig(
    val enabled: Boolean = false,
    /** Interpupillary distance in meters (standard human average = 64 mm). */
    val ipdMeters: Float = 0.064f,
    /** Optional 6-DOF head offset from the OpenXR runtime pose. */
    val headOffset: Vec3 = Vec3.ZERO,
    val headRotation: Quat = Quat.IDENTITY,
    /** Near/far clip planes in meters. */
    val nearPlane: Float = 0.1f,
    val farPlane: Float = 512f,
)

/** One resolved eye or mono camera pose in region space (Z-up). */
data class CameraPose(
    val eye: Vec3,
    val center: Vec3,
    val up: Vec3 = Vec3(0f, 0f, 1f),
    val fovYDegrees: Float = 60f,
)

/** Resolved eye pose and normalized local viewport coordinates for mono or split side-by-side stereo rendering. */
data class EyeViewportMapping(
    val pose: CameraPose,
    val normX: Float,
    val normY: Float,
    val aspect: Float,
    val viewportOffsetX: Int,
    val viewportWidth: Int,
    val isRightEye: Boolean,
)

/**
 * Unified multi-mode, stereo-ready, and 360°-cubemap-ready camera rig.
 *
 * Keeps all camera math pure Kotlin and unit-testable, powering:
 * - Follow (locked behind avatar head, coupled turning), Mouselook, Free Orbit, and Camera Pan
 * - Deterministic relative snap-angle presets + user-saved custom angle + reset to default
 * - 6-face cubemap poses for 360° equirectangular snapshots
 * - Dual-eye stereo left/right poses for OpenXR preparation
 */
class CameraRig {
    private val _yawFlow = MutableStateFlow(0f)

    /** Reactive stream of the current camera [yaw] in radians for HUD overlays. */
    val yawFlow: StateFlow<Float> = _yawFlow.asStateFlow()

    private val _modeFlow = MutableStateFlow(CameraMode.ORBIT)

    /** Reactive stream of the active [CameraMode] for HUD overlays and back-gesture handling. */
    val modeFlow: StateFlow<CameraMode> = _modeFlow.asStateFlow()

    private val _focusTargetFlow = MutableStateFlow<CameraFocusTarget?>(null)

    /** Reactive stream of the active [CameraFocusTarget] when focused on a point or entity. */
    val focusTargetFlow: StateFlow<CameraFocusTarget?> = _focusTargetFlow.asStateFlow()

    private var _mode: CameraMode = CameraMode.ORBIT
    var mode: CameraMode
        get() = _mode
        set(value) {
            val target = when {
                isMouselookForced() -> CameraMode.MOUSELOOK

                value == CameraMode.MOUSELOOK && !isMouselookAllowed() ->
                    if (_mode == CameraMode.MOUSELOOK) CameraMode.ORBIT else _mode

                else -> value
            }
            val prev = _mode
            if (prev != target) {
                mouselookZoomOutAccum = 0f
                _mode = target
                _modeFlow.value = target
                if (target != CameraMode.FOCUS) {
                    focusTarget = null
                }
                if (prev == CameraMode.MOUSELOOK) {
                    pitch = (-pitch).coerceIn(-0.45f, 1.42f)
                } else if (target == CameraMode.MOUSELOOK) {
                    pitch = (-pitch).coerceIn(-1.2f, 1.2f)
                }
                if (gyroViewfinderActive) {
                    gyroAnchorYaw = yaw
                    gyroAnchorPitch = pitch
                    gyroAnchorRollDeg = rollDegrees
                }
            }
        }
    var yaw: Float = 0f
        set(value) {
            field = value
            _yawFlow.value = value
        }
    var pitch: Float = DEFAULT_PITCH
    var distance: Float = DEFAULT_DISTANCE
    var fovDegrees: Float = 60f

    /** Camera roll in degrees around the forward axis (0 = Z-up); ignored by cubemap poses. */
    var rollDegrees: Float = 0f
        set(value) {
            field = if (value.isFinite()) value.coerceIn(MIN_ROLL_DEGREES, MAX_ROLL_DEGREES) else 0f
        }

    @Volatile
    private var _focusTarget: CameraFocusTarget? = null
    var focusTarget: CameraFocusTarget?
        get() = _focusTarget
        set(value) {
            _focusTarget = value
            _focusTargetFlow.value = value
        }
    var freeOffset: Vec3 = Vec3.ZERO

    /** Relative yaw offset maintained while in coupled follow mode (0f = directly behind avatar head). */
    var lockedYawOffset: Float = 0f
    var stereo: StereoConfig = StereoConfig()

    /** Optional RLVa `@camdistmin` lower orbit-distance limit in meters, or null when unrestricted. */
    var minDistanceLimit: Float? = null

    /** Optional RLVa `@camdistmax` upper orbit-distance limit in meters, or null when unrestricted. */
    var maxDistanceLimit: Float? = null
    private var mouselookZoomOutAccum: Float = 0f

    /** Optional simulator-supplied sit camera eye offset (from `AvatarSitResponse`). */
    var sitEyeOffset: Vec3? = null

    /** Optional simulator-supplied sit camera look-at offset (from `AvatarSitResponse`). */
    var sitAtOffset: Vec3? = null

    /** Live world-space origin of the active seat/vehicle parent prim, updated per frame by renderers. */
    var sitFrameOrigin: Vec3? = null
        private set

    /** Live world-space rotation of the active seat/vehicle parent prim, updated per frame by renderers. */
    var sitFrameRotation: Quat? = null
        private set

    /** Stateful scripted follow-camera controller (`SetFollowCamProperties` / `ClearFollowCamProperties`). */
    private val followCam = FollowCamController()

    /** True when a scripted follow-camera override is active on this rig. */
    val isFollowCamActive: Boolean
        get() = followCam.isActive

    /** Currently active scripted follow-camera parameters, or null when inactive. */
    val followCamParams: FollowCamParams?
        get() = followCam.activeParams

    /** Active normalized simulator camera collide plane `(nx, ny, nz, d)`, or null when unconstrained. */
    @Volatile
    var cameraConstraintPlane: Vec4? = null
        private set

    /** True while active scripted cameras (FollowCam or sit offsets) are temporarily suspended by manual user input. */
    var scriptedCameraSuspended: Boolean = false
        private set

    /** Temporarily suspend scripted cameras without clearing simulator-owned sit offsets or FollowCam parameters. */
    private fun suspendScriptedCamera() {
        scriptedCameraSuspended = true
    }

    /** True while the handheld Phototools Gyro Viewfinder is actively steering this rig. */
    var gyroViewfinderActive: Boolean = false
        private set

    private var gyroAnchorYaw: Float = 0f
    private var gyroAnchorPitch: Float = DEFAULT_PITCH
    private var gyroAnchorRollDeg: Float = 0f

    /**
     * Begin handheld gyro viewfinder steering, anchoring the current `(yaw, pitch, rollDegrees)`
     * as the zero-delta reference pose.
     */
    fun beginGyroViewfinder() {
        gyroAnchorYaw = yaw
        gyroAnchorPitch = pitch
        gyroAnchorRollDeg = rollDegrees
        gyroViewfinderActive = true
    }

    /**
     * Re-anchor the gyro viewfinder onto the current `(yaw, pitch, rollDegrees)` without
     * altering the camera pose.
     */
    fun recenterGyroViewfinderAnchor() {
        gyroAnchorYaw = yaw
        gyroAnchorPitch = pitch
        gyroAnchorRollDeg = rollDegrees
    }

    /**
     * Apply smoothed handheld gyro deltas relative to the viewfinder anchor.
     * No-op when [gyroViewfinderActive] is false so standard touch orbit gestures remain unaffected.
     *
     * @param deltaYawRad Horizontal pan delta in radians (positive turns left / CCW around +Z).
     * @param deltaPitchRad Vertical tilt delta in radians (positive tilts camera upward).
     * @param deltaRollDeg Optional Dutch-angle roll delta in degrees (positive tilts clockwise).
     * @param applyRoll Whether to map [deltaRollDeg] onto [rollDegrees].
     */
    fun applyGyroViewfinderDelta(
        deltaYawRad: Float,
        deltaPitchRad: Float,
        deltaRollDeg: Float = 0f,
        applyRoll: Boolean = false,
    ) {
        if (!gyroViewfinderActive) return
        if (!deltaYawRad.isFinite() || !deltaPitchRad.isFinite() || !deltaRollDeg.isFinite()) return
        if (deltaYawRad != 0f || deltaPitchRad != 0f || (applyRoll && deltaRollDeg != 0f)) {
            suspendScriptedCamera()
        }
        yaw = wrapAngle(gyroAnchorYaw + deltaYawRad)
        val signedPitchDelta = if (mode == CameraMode.MOUSELOOK) deltaPitchRad else -deltaPitchRad
        val minPitch = if (mode == CameraMode.MOUSELOOK) -1.42f else -0.45f
        val maxPitch = 1.42f
        pitch = (gyroAnchorPitch + signedPitchDelta).coerceIn(minPitch, maxPitch)
        if (applyRoll) {
            rollDegrees = (gyroAnchorRollDeg + deltaRollDeg).coerceIn(MIN_ROLL_DEGREES, MAX_ROLL_DEGREES)
        }
    }

    /**
     * Stop handheld gyro viewfinder steering while preserving the current framed
     * `(yaw, pitch, rollDegrees)` pose.
     */
    fun endGyroViewfinder() {
        gyroViewfinderActive = false
    }

    /** Update the live world-space transform of the active seat/vehicle prim (or clear with nulls). */
    fun updateSitFrame(origin: Vec3?, rotation: Quat?) {
        sitFrameOrigin = origin
        sitFrameRotation = rotation
    }

    /** Apply simulator-supplied sit camera offsets and optional forced mouselook from `AvatarSitResponse`. */
    fun applySitCamera(eyeOffset: Vec3, atOffset: Vec3, forceMouselook: Boolean) {
        val hasSitOffsets = eyeOffset != Vec3.ZERO || atOffset != Vec3.ZERO
        if (hasSitOffsets) {
            sitEyeOffset = eyeOffset
            sitAtOffset = atOffset
        } else {
            clearSitCamera()
        }
        if (isMouselookForced()) {
            mode = CameraMode.MOUSELOOK
            lockedYawOffset = 0f
            focusTarget = null
            freeOffset = Vec3.ZERO
            pitch = pitch.coerceIn(-1.2f, 1.2f)
            clampDistance()
            return
        }
        if (forceMouselook) {
            if (isMouselookAllowed()) {
                mode = CameraMode.MOUSELOOK
                lockedYawOffset = 0f
                focusTarget = null
                freeOffset = Vec3.ZERO
                pitch = pitch.coerceIn(-1.2f, 1.2f)
            } else {
                if (hasSitOffsets) {
                    if (scriptedCameraSuspended) {
                        followCam.resetIntegrator()
                    }
                    scriptedCameraSuspended = false
                }
                reconcileModeWithDistanceLimits()
                clampDistance()
            }
        } else if (hasSitOffsets) {
            if (scriptedCameraSuspended) {
                followCam.resetIntegrator()
            }
            scriptedCameraSuspended = false
            mode = CameraMode.ORBIT
            focusTarget = null
            freeOffset = Vec3.ZERO
            lockedYawOffset = 0f
            clampDistance()
        }
    }

    /** Clear any active sit camera overrides so standard orbit/follow camera resumes. */
    fun clearSitCamera() {
        sitEyeOffset = null
        sitAtOffset = null
        sitFrameOrigin = null
        sitFrameRotation = null
    }

    /** Apply an active scripted follow-camera parameter snapshot (or clear when null/inactive). */
    fun applyFollowCam(params: FollowCamParams?) {
        if (params != null && params.active && params == followCam.activeParams) {
            return
        }
        val wasActive = followCam.isActive
        val prevSourceId = followCam.activeParams?.sourceObjectId
        followCam.applyParams(params)
        if (params != null && params.active) {
            val activatedOrSourceChanged = !wasActive || prevSourceId != params.sourceObjectId
            if (activatedOrSourceChanged) {
                followCam.resetIntegrator()
                scriptedCameraSuspended = false
            }
        }
    }

    /** Clear any active scripted follow-camera override so standard camera control resumes. */
    fun clearFollowCam() {
        followCam.clear()
    }

    /** Apply a simulator camera collide plane `(nx, ny, nz, d)`, normalizing by `normalLength()`, or clear when null/degenerate. */
    fun applyCameraConstraint(plane: Vec4?) {
        if (plane == null ||
            !plane.x.isFinite() ||
            !plane.y.isFinite() ||
            !plane.z.isFinite() ||
            !plane.w.isFinite()
        ) {
            cameraConstraintPlane = null
            return
        }
        val len = plane.normalLength()
        cameraConstraintPlane = if (len.isFinite() && len > 1e-6f) {
            Vec4(plane.x / len, plane.y / len, plane.z / len, plane.w / len)
        } else {
            null
        }
    }

    /**
     * Step the scripted follow-camera integrator for one rendered frame.
     * Called by renderers before [resolveMono] and [resolveStereoEyes].
     */
    fun stepFollowCam(
        dtSeconds: Float,
        avatarPos: Vec3,
        avatarEyeHeight: Float = 1.62f,
        avatarHeadingRad: Float = yaw,
    ) {
        if (mode == CameraMode.MOUSELOOK || scriptedCameraSuspended) return
        followCam.step(
            dtSeconds = dtSeconds,
            avatarPos = avatarPos,
            avatarEyeHeight = avatarEyeHeight,
            avatarHeadingRad = avatarHeadingRad,
            minDistanceLimit = minDistanceLimit,
            maxDistanceLimit = maxDistanceLimit,
        )
    }

    /** Effective minimum orbit distance respecting optional [minDistanceLimit] and [maxDistanceLimit]. */
    fun effectiveMinDistance(): Float {
        val hi = effectiveMaxDistance()
        val lo = minDistanceLimit?.coerceIn(0f, MAX_DISTANCE) ?: MIN_DISTANCE
        return minOf(lo, hi)
    }

    /** Effective maximum orbit distance respecting optional [maxDistanceLimit]. */
    fun effectiveMaxDistance(): Float = maxDistanceLimit?.coerceIn(0f, MAX_DISTANCE) ?: MAX_DISTANCE

    /** True when active RLVa `@camdistmax` forces first-person [CameraMode.MOUSELOOK]. */
    fun isMouselookForced(): Boolean = effectiveMaxDistance() <= MOUSELOOK_LOCK_MAX_DISTANCE

    /** True when entering or staying in [CameraMode.MOUSELOOK] is permitted by active RLVa distance limits. */
    fun isMouselookAllowed(): Boolean {
        if (isMouselookForced()) return true
        val minLimit = minDistanceLimit
        return minLimit == null || minLimit <= MIN_DISTANCE
    }

    /** Update active RLVa camera distance bounds, reconcile [mode], and immediately clamp [distance]. */
    fun applyDistanceLimits(minMeters: Float?, maxMeters: Float?) {
        minDistanceLimit = minMeters
        maxDistanceLimit = maxMeters
        reconcileModeWithDistanceLimits()
        clampDistance()
    }

    private fun reconcileModeWithDistanceLimits() {
        if (isMouselookForced()) {
            if (mode != CameraMode.MOUSELOOK) {
                mode = CameraMode.MOUSELOOK
                lockedYawOffset = 0f
                focusTarget = null
                freeOffset = Vec3.ZERO
            }
        } else if (!isMouselookAllowed() && mode == CameraMode.MOUSELOOK) {
            mode = CameraMode.ORBIT
            lockedYawOffset = 0f
            focusTarget = null
            freeOffset = Vec3.ZERO
        }
    }

    /** Clamp [distance] into `[effectiveMinDistance(), effectiveMaxDistance()]`. */
    fun clampDistance() {
        val lo = effectiveMinDistance()
        val hi = effectiveMaxDistance()
        distance = distance.coerceIn(lo, hi)
    }

    /** Copy camera pose, mode, offsets, and stereo configuration from another rig (e.g. during backend swap). */
    fun copyFrom(other: CameraRig) {
        _mode = other.mode
        _modeFlow.value = other.mode
        yaw = other.yaw
        pitch = other.pitch
        distance = other.distance
        fovDegrees = other.fovDegrees
        rollDegrees = other.rollDegrees
        focusTarget = other.focusTarget
        freeOffset = other.freeOffset
        lockedYawOffset = other.lockedYawOffset
        stereo = other.stereo
        minDistanceLimit = other.minDistanceLimit
        maxDistanceLimit = other.maxDistanceLimit
        mouselookZoomOutAccum = 0f
        sitEyeOffset = other.sitEyeOffset
        sitAtOffset = other.sitAtOffset
        sitFrameOrigin = other.sitFrameOrigin
        sitFrameRotation = other.sitFrameRotation
        followCam.copyFrom(other.followCam)
        cameraConstraintPlane = other.cameraConstraintPlane
        scriptedCameraSuspended = other.scriptedCameraSuspended
        gyroViewfinderActive = other.gyroViewfinderActive
        gyroAnchorYaw = other.gyroAnchorYaw
        gyroAnchorPitch = other.gyroAnchorPitch
        gyroAnchorRollDeg = other.gyroAnchorRollDeg
    }

    fun orbit(deltaYaw: Float, deltaPitch: Float) {
        suspendScriptedCamera()
        yaw = wrapAngle(yaw + deltaYaw)
        val signedPitchDelta = if (mode == CameraMode.MOUSELOOK) deltaPitch else -deltaPitch
        val minPitch = if (mode == CameraMode.MOUSELOOK) -1.42f else -0.45f
        val maxPitch = 1.42f
        pitch = (pitch + signedPitchDelta).coerceIn(minPitch, maxPitch)
        if (gyroViewfinderActive) {
            gyroAnchorYaw = wrapAngle(gyroAnchorYaw + deltaYaw)
            gyroAnchorPitch = (gyroAnchorPitch + signedPitchDelta).coerceIn(minPitch, maxPitch)
        }
    }

    /**
     * Apply incremental handheld gyroscope yaw and pitch deltas (in radians) to the camera rig.
     * Ignored while Phototools [gyroViewfinderActive] or a scripted sit camera ([sitEyeOffset] /
     * [sitAtOffset]) is active so queued callbacks never fight the viewfinder or clear sit poses.
     * In coupled modes ([CameraMode.ORBIT], [CameraMode.MOUSELOOK]), advances [lockedYawOffset]
     * in step with [deltaYaw] so handheld look stays decoupled from avatar heading and does not
     * emit unintended turn pulses. Preserves existing mode-aware pitch limits (`-1.42..1.42` in
     * [CameraMode.MOUSELOOK], `-0.45..1.42` in [CameraMode.ORBIT]/[CameraMode.FOCUS]/[CameraMode.FREE_PAN])
     * and enforces active RLVa distance bounds without disturbing touch drag or zoom state.
     */
    fun applyGyroDelta(deltaYaw: Float, deltaPitch: Float) {
        if (gyroViewfinderActive) return
        if (!scriptedCameraSuspended) {
            if (mode == CameraMode.ORBIT && (sitEyeOffset != null || sitAtOffset != null)) return
            if (followCam.isActive && mode == CameraMode.ORBIT) return
        }
        if (!deltaYaw.isFinite() || !deltaPitch.isFinite()) return
        if (deltaYaw == 0f && deltaPitch == 0f) return
        yaw = wrapAngle(yaw + deltaYaw)
        if (mode.couplesAvatarHeading) {
            lockedYawOffset = wrapAngle(lockedYawOffset + deltaYaw)
        }
        val signedPitchDelta = if (mode == CameraMode.MOUSELOOK) deltaPitch else -deltaPitch
        val minPitch = if (mode == CameraMode.MOUSELOOK) -1.42f else -0.45f
        val maxPitch = 1.42f
        pitch = (pitch + signedPitchDelta).coerceIn(minPitch, maxPitch)
        clampDistance()
    }

    /**
     * Recenter accumulated handheld gyroscope rotation back behind the avatar while preserving the
     * active [mode], zoom [distance], and [fovDegrees].
     *
     * Ignored while Phototools [gyroViewfinderActive] or a scripted sit camera ([sitEyeOffset] /
     * [sitAtOffset]) is active so recentering never fights the viewfinder or disturbs sit poses.
     * Clears [lockedYawOffset] to `0f` so coupled modes stay aligned with [avatarYaw] with zero
     * unintended avatar turn, resets [pitch] to `0f` in [CameraMode.MOUSELOOK] or [DEFAULT_PITCH]
     * in other modes, and enforces active RLVa distance bounds via [clampDistance].
     */
    fun recenterGyro(avatarYaw: Float) {
        if (gyroViewfinderActive) return
        if (!scriptedCameraSuspended) {
            if (mode == CameraMode.ORBIT && (sitEyeOffset != null || sitAtOffset != null)) return
            if (followCam.isActive && mode == CameraMode.ORBIT) return
        }
        yaw = wrapAngle(avatarYaw)
        lockedYawOffset = 0f
        pitch = if (mode == CameraMode.MOUSELOOK) 0f else DEFAULT_PITCH
        clampDistance()
    }

    /**
     * Handle a single-finger viewport drag gesture according to the active [mode]:
     * - [CameraMode.FREE_PAN]: pans the camera smoothly without changing yaw or turning the avatar.
     * - [CameraMode.FOCUS]: orbits the camera around the avatar/target without turning the avatar.
     * - [CameraMode.ORBIT] / [CameraMode.MOUSELOOK]: turns camera yaw & pitch (which turns the avatar).
     */
    fun handleTouchDrag(deltaXPx: Float, deltaYPx: Float) {
        if (deltaXPx == 0f && deltaYPx == 0f) return
        if (mode == CameraMode.FREE_PAN) {
            val panScale = (distance * 0.0022f).coerceIn(0.006f, 0.09f)
            pan(deltaRight = -deltaXPx * panScale, deltaUp = deltaYPx * panScale)
        } else {
            orbit(deltaYaw = -deltaXPx * 0.006f, deltaPitch = -deltaYPx * 0.004f)
        }
    }

    /**
     * Handle a direct two-finger viewport pan gesture, scaling pixel deltas to lateral/vertical
     * world offsets and entering [CameraMode.FREE_PAN]. Ignored in [CameraMode.MOUSELOOK] so
     * first-person mouselook never accidentally transitions to free pan.
     */
    fun handleTwoFingerPan(deltaXPx: Float, deltaYPx: Float) {
        if (mode == CameraMode.MOUSELOOK) return
        if (!deltaXPx.isFinite() || !deltaYPx.isFinite()) return
        if (deltaXPx == 0f && deltaYPx == 0f) return
        val panScale = (distance * 0.0022f).coerceIn(0.006f, 0.09f)
        pan(deltaRight = -deltaXPx * panScale, deltaUp = deltaYPx * panScale)
    }

    fun zoom(deltaMeters: Float) {
        if (!deltaMeters.isFinite()) return
        suspendScriptedCamera()
        val lo = effectiveMinDistance()
        val hi = effectiveMaxDistance()
        if (mode == CameraMode.MOUSELOOK) {
            if (deltaMeters > 0f) {
                if (!isMouselookForced()) {
                    mouselookZoomOutAccum += deltaMeters
                    if (mouselookZoomOutAccum > 0.2f) {
                        mouselookZoomOutAccum = 0f
                        mode = CameraMode.ORBIT
                        lockedYawOffset = 0f
                        distance = 2.5f.coerceIn(lo, hi)
                    }
                } else {
                    mouselookZoomOutAccum = 0f
                }
            } else if (deltaMeters < 0f) {
                mouselookZoomOutAccum = 0f
            }
            return
        }
        distance = (distance + deltaMeters).coerceIn(lo, hi)
        if (isMouselookAllowed() && distance <= MIN_DISTANCE + 0.05f && deltaMeters < 0f && mode == CameraMode.ORBIT) {
            mouselookZoomOutAccum = 0f
            mode = CameraMode.MOUSELOOK
            lockedYawOffset = 0f
        }
    }

    fun pan(deltaRight: Float, deltaUp: Float) {
        if (!deltaRight.isFinite() || !deltaUp.isFinite()) return
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            return
        }
        suspendScriptedCamera()
        if (mode != CameraMode.FREE_PAN) {
            mode = CameraMode.FREE_PAN
            freeOffset = Vec3.ZERO
        }
        val rightX = sin(yaw)
        val rightY = -cos(yaw)
        val nextOffset = Vec3(
            freeOffset.x + rightX * deltaRight,
            freeOffset.y + rightY * deltaRight,
            freeOffset.z + deltaUp,
        )
        freeOffset = if (maxDistanceLimit != null) {
            val maxFreeOffset = (effectiveMaxDistance() + distance).coerceAtLeast(0f)
            val len = nextOffset.length()
            if (len > maxFreeOffset && len > 1e-6f) {
                nextOffset * (maxFreeOffset / len)
            } else {
                nextOffset
            }
        } else {
            nextOffset
        }
    }

    fun focusOn(target: CameraFocusTarget, focusDistance: Float = 4.5f) {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            clampDistance()
            return
        }
        suspendScriptedCamera()
        mode = CameraMode.FOCUS
        focusTarget = target
        distance = focusDistance.coerceIn(1.2f, 48f)
        clampDistance()
    }

    fun focusOn(target: Vec3, focusDistance: Float = 4.5f) {
        focusOn(CameraFocusTarget(fallbackPosition = target), focusDistance)
    }

    /**
     * Resolves the active [focusTarget] against [scene] at [nowNanos] and updates its stored
     * [CameraFocusTarget.fallbackPosition] in place while the tracked entity is present.
     * If the entity despawns or leaves the region, the last resolved coordinate is retained.
     */
    fun updateFocusTargetPosition(scene: SceneStore, nowNanos: Long = System.nanoTime()): Vec3? {
        if (mode != CameraMode.FOCUS) return null
        val current = _focusTarget ?: return null
        if (!current.isTrackedEntity) return current.fallbackPosition
        val obj = current.localId
            ?.let { scene.get(it) }
            ?.takeIf { candidate ->
                current.fullId == null || candidate.fullId == null || candidate.fullId == current.fullId
            }
            ?: current.fullId?.let { scene.findByFullId(it) }
            ?: return current.fallbackPosition
        val resolvedPos = scene.interpolatedWorldTransform(obj, nowNanos)?.first
            ?: return current.fallbackPosition
        if (resolvedPos != current.fallbackPosition) {
            _focusTarget = current.copy(fallbackPosition = resolvedPos)
        }
        return resolvedPos
    }

    /** Switch to movement follow mode locked directly behind the avatar's head. */
    fun enterMovementFollow(avatarYaw: Float) {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            return
        }
        suspendScriptedCamera()
        mode = CameraMode.ORBIT
        focusTarget = null
        freeOffset = Vec3.ZERO
        lockedYawOffset = 0f
        yaw = wrapAngle(avatarYaw)
    }

    /** Switch to camera-only free orbit around the avatar without moving or turning the avatar. */
    fun enterCameraOnlyOrbit() {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            return
        }
        suspendScriptedCamera()
        mode = CameraMode.FOCUS
        focusTarget = null
        freeOffset = Vec3.ZERO
    }

    /** Switch to camera-only pan mode starting from the current view without moving the avatar. */
    fun enterCameraOnlyPan() {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            return
        }
        suspendScriptedCamera()
        if (mode != CameraMode.FREE_PAN) {
            mode = CameraMode.FREE_PAN
            focusTarget = null
            freeOffset = Vec3.ZERO
        }
    }

    fun toggleMouselook(avatarYaw: Float? = null) {
        mouselookZoomOutAccum = 0f
        if (mode == CameraMode.MOUSELOOK) {
            if (isMouselookForced()) return
            suspendScriptedCamera()
            mode = CameraMode.ORBIT
            lockedYawOffset = 0f
            focusTarget = null
            freeOffset = Vec3.ZERO
            distance = distance.coerceAtLeast(4.5f)
            clampDistance()
        } else {
            if (!isMouselookAllowed()) return
            suspendScriptedCamera()
            mode = CameraMode.MOUSELOOK
            lockedYawOffset = 0f
            focusTarget = null
            freeOffset = Vec3.ZERO
            if (avatarYaw != null) yaw = wrapAngle(avatarYaw)
        }
    }

    fun cycleMode(avatarYaw: Float? = null) {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            return
        }
        suspendScriptedCamera()
        mode = when (mode) {
            CameraMode.ORBIT -> CameraMode.FOCUS
            CameraMode.FOCUS -> CameraMode.FREE_PAN
            CameraMode.FREE_PAN -> if (isMouselookAllowed()) CameraMode.MOUSELOOK else CameraMode.ORBIT
            CameraMode.MOUSELOOK -> CameraMode.ORBIT
        }
        when (mode) {
            CameraMode.ORBIT -> {
                focusTarget = null
                freeOffset = Vec3.ZERO
                lockedYawOffset = 0f
                if (avatarYaw != null) yaw = wrapAngle(avatarYaw)
                clampDistance()
            }

            CameraMode.MOUSELOOK -> {
                focusTarget = null
                freeOffset = Vec3.ZERO
                lockedYawOffset = 0f
                if (avatarYaw != null) yaw = wrapAngle(avatarYaw)
            }

            CameraMode.FOCUS -> {
                focusTarget = null
                freeOffset = Vec3.ZERO
            }

            CameraMode.FREE_PAN -> {
                focusTarget = null
                freeOffset = Vec3.ZERO
            }
        }
    }

    /** Snap camera cleanly to a preset angle relative to [avatarYaw] without cumulative drift. */
    fun snapToPreset(preset: CameraSnapPreset, avatarYaw: Float) {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            clampDistance()
            return
        }
        suspendScriptedCamera()
        mouselookZoomOutAccum = 0f
        focusTarget = null
        freeOffset = Vec3.ZERO
        if (preset.decouplesAvatar) {
            mode = CameraMode.FOCUS
            lockedYawOffset = 0f
        } else {
            mode = CameraMode.ORBIT
            lockedYawOffset = preset.yawOffsetRad
        }
        yaw = wrapAngle(avatarYaw + preset.yawOffsetRad)
        pitch = preset.pitchRad.coerceIn(-0.45f, 1.42f)
        distance = preset.distanceMeters.coerceIn(MIN_DISTANCE, MAX_DISTANCE)
        clampDistance()
    }

    /** Snap camera to a user-saved custom angle relative to [avatarYaw]. */
    fun snapToCustomAngle(angle: CameraSnapAngle, avatarYaw: Float) {
        if (isMouselookForced()) {
            reconcileModeWithDistanceLimits()
            clampDistance()
            return
        }
        suspendScriptedCamera()
        mouselookZoomOutAccum = 0f
        focusTarget = null
        freeOffset = Vec3.ZERO
        if (angle.decouplesAvatar) {
            mode = CameraMode.FOCUS
            lockedYawOffset = 0f
        } else {
            mode = CameraMode.ORBIT
            lockedYawOffset = wrapAngle(angle.yawOffsetRad)
        }
        yaw = wrapAngle(avatarYaw + angle.yawOffsetRad)
        pitch = angle.pitchRad.coerceIn(-0.45f, 1.42f)
        distance = angle.distanceMeters.coerceIn(MIN_DISTANCE, MAX_DISTANCE)
        clampDistance()
    }

    /** Capture the current camera angle relative to [avatarYaw] so the user can snap back to it later. */
    fun captureCustomAngle(avatarYaw: Float): CameraSnapAngle {
        val orbitPitch = if (mode == CameraMode.MOUSELOOK) -pitch else pitch
        return CameraSnapAngle(
            yawOffsetRad = wrapAngle(yaw - avatarYaw),
            pitchRad = orbitPitch.coerceIn(-0.45f, 1.42f),
            distanceMeters = distance.coerceIn(MIN_DISTANCE, MAX_DISTANCE),
            decouplesAvatar = !mode.couplesAvatarHeading,
        )
    }

    /**
     * Resolve the avatar's target facing heading for movement updates:
     * - Coupled modes ([CameraMode.ORBIT], [CameraMode.MOUSELOOK]): follows camera yaw minus [lockedYawOffset].
     * - Camera-only modes ([CameraMode.FOCUS], [CameraMode.FREE_PAN]): leaves [currentAvatarYaw] untouched.
     */
    fun avatarHeadingForMovement(currentAvatarYaw: Float): Float = if (mode.couplesAvatarHeading) wrapAngle(yaw - lockedYawOffset) else wrapAngle(currentAvatarYaw)

    /**
     * Synchronize camera yaw to an externally forced avatar heading (such as RLVa `@setrot`).
     * In coupled modes ([CameraMode.ORBIT], [CameraMode.MOUSELOOK]), preserves [lockedYawOffset]
     * so shoulder/offset camera presets stay aligned and subsequent [resolveMovementStep] ticks
     * do not snap the avatar back to its prior heading. In decoupled modes ([CameraMode.FOCUS],
     * [CameraMode.FREE_PAN]), leaves camera [yaw] untouched.
     */
    fun applyForcedAvatarYaw(avatarYaw: Float) {
        if (mode.couplesAvatarHeading) {
            yaw = wrapAngle(avatarYaw + lockedYawOffset)
        }
    }

    fun resetToDefault(avatarYaw: Float? = null) {
        mouselookZoomOutAccum = 0f
        scriptedCameraSuspended = false
        followCam.resetIntegrator()
        mode = if (isMouselookForced()) CameraMode.MOUSELOOK else CameraMode.ORBIT
        focusTarget = null
        freeOffset = Vec3.ZERO
        lockedYawOffset = 0f
        rollDegrees = 0f
        fovDegrees = 60f
        distance = DEFAULT_DISTANCE
        clampDistance()
        pitch = if (mode == CameraMode.MOUSELOOK) 0f else DEFAULT_PITCH
        if (avatarYaw != null) yaw = wrapAngle(avatarYaw)
        if (gyroViewfinderActive) {
            recenterGyroViewfinderAnchor()
        }
    }

    fun applyBookmark(b: CameraBookmark) {
        suspendScriptedCamera()
        mouselookZoomOutAccum = 0f
        val effectiveMode = when {
            isMouselookForced() -> CameraMode.MOUSELOOK
            b.mode == CameraMode.MOUSELOOK && !isMouselookAllowed() -> CameraMode.ORBIT
            else -> b.mode
        }
        _mode = effectiveMode
        _modeFlow.value = effectiveMode
        focusTarget = if (effectiveMode == CameraMode.FOCUS) {
            b.focusTarget?.let { CameraFocusTarget(fallbackPosition = it) }
        } else {
            null
        }
        freeOffset = if (effectiveMode == CameraMode.FREE_PAN) b.freeOffset else Vec3.ZERO
        lockedYawOffset = 0f
        yaw = wrapAngle(b.yaw)
        pitch = when {
            effectiveMode == b.mode -> b.pitch
            effectiveMode == CameraMode.MOUSELOOK -> (-b.pitch).coerceIn(-1.2f, 1.2f)
            else -> (-b.pitch).coerceIn(-0.45f, 1.42f)
        }
        distance = b.distance.coerceIn(MIN_DISTANCE, MAX_DISTANCE)
        clampDistance()
        fovDegrees = b.fovDegrees.coerceIn(MIN_FOV_DEGREES, MAX_FOV_DEGREES)
        rollDegrees = b.rollDegrees
        if (gyroViewfinderActive) {
            recenterGyroViewfinderAnchor()
        }
    }

    /** Resolve the primary mono camera pose in region space given the resident's avatar anchor. */
    fun resolveMono(avatarPos: Vec3, avatarEyeHeight: Float = 1.62f): CameraPose {
        clampDistance()
        val head = Vec3(avatarPos.x, avatarPos.y, avatarPos.z + avatarEyeHeight)
        val pose = when (mode) {
            CameraMode.MOUSELOOK -> {
                val cp = cos(pitch)
                val lookDir = Vec3(cos(yaw) * cp, sin(yaw) * cp, sin(pitch))
                val eye = head + stereo.headOffset
                CameraPose(eye = eye, center = eye + lookDir, fovYDegrees = fovDegrees)
            }

            CameraMode.FOCUS -> {
                val anchor = _focusTarget?.fallbackPosition ?: head
                orbitPoseAround(anchor)
            }

            CameraMode.FREE_PAN -> {
                val anchor = head + freeOffset
                orbitPoseAround(anchor)
            }

            CameraMode.ORBIT -> {
                if (!scriptedCameraSuspended) {
                    val followPose = followCam.resolvePose(
                        avatarPos = avatarPos,
                        avatarEyeHeight = avatarEyeHeight,
                        fallbackHeadingRad = yaw,
                        fovDegrees = fovDegrees,
                        minDistanceLimit = minDistanceLimit,
                        maxDistanceLimit = maxDistanceLimit,
                    )
                    if (followPose != null) {
                        followPose
                    } else {
                        val eyeOff = sitEyeOffset
                        val atOff = sitAtOffset
                        if (eyeOff != null && atOff != null && (eyeOff != Vec3.ZERO || atOff != Vec3.ZERO)) {
                            val frameOrigin = sitFrameOrigin ?: avatarPos
                            val frameRot = sitFrameRotation
                            val eye = frameOrigin + (frameRot?.rotate(eyeOff) ?: eyeOff)
                            val center = if (atOff != Vec3.ZERO) {
                                frameOrigin + (frameRot?.rotate(atOff) ?: atOff)
                            } else {
                                head
                            }
                            CameraPose(eye = eye, center = center, fovYDegrees = fovDegrees)
                        } else {
                            orbitPoseAround(head)
                        }
                    }
                } else {
                    orbitPoseAround(head)
                }
            }
        }
        val distanceClamped = if (mode == CameraMode.MOUSELOOK) {
            pose
        } else {
            clampPoseToHeadDistanceLimits(pose, head)
        }
        return clampPoseToConstraint(distanceClamped).withRoll(rollDegrees)
    }

    /**
     * Enforce active RLVa `@camdistmin` / `@camdistmax` bounds on the resolved world-space
     * distance between camera [CameraPose.eye] and avatar [head] for all non-mouselook modes,
     * repairing degenerate view vectors if clamping places `eye` onto `center`.
     */
    private fun clampPoseToHeadDistanceLimits(pose: CameraPose, head: Vec3): CameraPose {
        if (minDistanceLimit == null && maxDistanceLimit == null) return pose
        val hi = maxDistanceLimit?.takeUnless { it.isNaN() }?.coerceIn(0f, MAX_DISTANCE) ?: MAX_DISTANCE
        val lo = minOf(minDistanceLimit?.takeUnless { it.isNaN() }?.coerceIn(0f, MAX_DISTANCE) ?: 0f, hi)
        val safeYaw = if (yaw.isFinite()) yaw else 0f
        val offset = pose.eye - head
        val dist = offset.length()
        val clampedDist = dist.coerceIn(lo, hi)
        val clampedEye = if (abs(clampedDist - dist) > 1e-4f || !dist.isFinite()) {
            val dir = offset.normalized(1e-6f, Vec3(-cos(safeYaw), -sin(safeYaw), 0f))
            head + dir * clampedDist
        } else {
            pose.eye
        }
        val center = if ((pose.center - clampedEye).length() < 1e-4f) {
            clampedEye + (head - clampedEye).normalized(1e-6f, Vec3(cos(safeYaw), sin(safeYaw), 0f))
        } else {
            pose.center
        }
        return if (clampedEye == pose.eye && center == pose.center) {
            pose
        } else {
            pose.copy(eye = clampedEye, center = center)
        }
    }

    /**
     * Project [pose.eye] onto the permitted half-space `n · p + d >= 0` of [cameraConstraintPlane].
     * Preserves the original unit forward look vector when clamping moves the eye within `1e-4f` meters
     * of [pose.center] so renderer `lookAt` matrices never become degenerate.
     */
    private fun clampPoseToConstraint(pose: CameraPose): CameraPose {
        val plane = cameraConstraintPlane ?: return pose
        val dist = plane.x * pose.eye.x + plane.y * pose.eye.y + plane.z * pose.eye.z + plane.w
        if (!dist.isFinite() || dist >= 0f) return pose
        val origFwd = (pose.center - pose.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val clampedEye = Vec3(
            pose.eye.x - dist * plane.x,
            pose.eye.y - dist * plane.y,
            pose.eye.z - dist * plane.z,
        )
        val newCenter = if ((pose.center - clampedEye).length() < 1e-4f) {
            clampedEye + origFwd
        } else {
            pose.center
        }
        return pose.copy(eye = clampedEye, center = newCenter)
    }

    /** Rotate the pose up vector around its forward axis by [roll] degrees. */
    private fun CameraPose.withRoll(roll: Float): CameraPose {
        if (roll == 0f) return this
        val fwd = (center - eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val right = fwd.cross(Vec3(0f, 0f, 1f)).normalized(1e-6f, Vec3(0f, -1f, 0f))
        val up0 = right.cross(fwd)
        val rad = roll * (PI.toFloat() / 180f)
        val c = cos(rad)
        val s = sin(rad)
        return copy(
            up = Vec3(
                up0.x * c + right.x * s,
                up0.y * c + right.y * s,
                up0.z * c + right.z * s,
            ),
        )
    }

    private fun orbitPoseAround(anchor: Vec3): CameraPose {
        val horiz = distance * cos(pitch)
        val eye = Vec3(
            anchor.x - cos(yaw) * horiz,
            anchor.y - sin(yaw) * horiz,
            anchor.z + distance * sin(pitch),
        )
        return CameraPose(eye = eye, center = anchor, fovYDegrees = fovDegrees)
    }

    /**
     * Resolve stereo Left & Right eye poses for OpenXR / side-by-side stereo rendering,
     * applying [StereoConfig.headRotation] in the camera's local orthonormal basis
     * (`+X` forward, `+Y` left, `+Z` up), offsetting each eye by `±ipd/2` along the rotated
     * right vector, and preserving head roll via the rotated up vector.
     */
    fun resolveStereoEyes(
        avatarPos: Vec3,
        avatarEyeHeight: Float = 1.62f,
        headTrackingPaused: Boolean = false,
    ): Pair<CameraPose, CameraPose> {
        val mono = resolveMono(avatarPos, avatarEyeHeight)
        val baseFwd = (mono.center - mono.eye).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val rawRight = baseFwd.cross(mono.up)
        val baseRight = if (rawRight.length() > 1e-6f) {
            rawRight.normalized(1e-6f, Vec3(0f, -1f, 0f))
        } else {
            val altUp = if (abs(baseFwd.z) < 0.9f) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
            baseFwd.cross(altUp).normalized(1e-6f, Vec3(0f, -1f, 0f))
        }
        val baseUp = baseRight.cross(baseFwd).normalized(1e-6f, Vec3(0f, 0f, 1f))

        val rotatedFwd: Vec3
        val rotatedRight: Vec3
        val rotatedUp: Vec3
        if (!headTrackingPaused && stereo.headRotation != Quat.IDENTITY) {
            val q = stereo.headRotation.normalized()
            val localFwd = q.rotate(Vec3(1f, 0f, 0f))
            val localRight = q.rotate(Vec3(0f, -1f, 0f))
            val localUp = q.rotate(Vec3(0f, 0f, 1f))
            rotatedFwd = (baseFwd * localFwd.x - baseRight * localFwd.y + baseUp * localFwd.z)
                .normalized(1e-6f, baseFwd)
            rotatedRight = (baseFwd * localRight.x - baseRight * localRight.y + baseUp * localRight.z)
                .normalized(1e-6f, baseRight)
            rotatedUp = (baseFwd * localUp.x - baseRight * localUp.y + baseUp * localUp.z)
                .normalized(1e-6f, baseUp)
        } else {
            rotatedFwd = baseFwd
            rotatedRight = baseRight
            rotatedUp = baseUp
        }

        val halfIpd = stereo.ipdMeters * 0.5f
        val leftEye = Vec3(
            mono.eye.x - rotatedRight.x * halfIpd,
            mono.eye.y - rotatedRight.y * halfIpd,
            mono.eye.z - rotatedRight.z * halfIpd,
        )
        val rightEye = Vec3(
            mono.eye.x + rotatedRight.x * halfIpd,
            mono.eye.y + rotatedRight.y * halfIpd,
            mono.eye.z + rotatedRight.z * halfIpd,
        )
        val convergence = if (mode == CameraMode.MOUSELOOK) 10f else distance.coerceAtLeast(2f)
        val leftCenter = leftEye + rotatedFwd * convergence
        val rightCenter = rightEye + rotatedFwd * convergence
        return clampPoseToConstraint(CameraPose(leftEye, leftCenter, rotatedUp, mono.fovYDegrees)) to
            clampPoseToConstraint(CameraPose(rightEye, rightCenter, rotatedUp, mono.fovYDegrees))
    }

    /**
     * Map a screen-space tap `(xPx, yPx)` onto either the mono viewport or the active left/right
     * stereo eye viewport when side-by-side stereo preview is active.
     */
    fun resolveEyeViewport(
        xPx: Float,
        yPx: Float,
        viewWidth: Int,
        viewHeight: Int,
        stereoEnabled: Boolean,
        monoPose: CameraPose,
        stereoEyes: Pair<CameraPose, CameraPose>?,
    ): EyeViewportMapping {
        val safeW = viewWidth.coerceAtLeast(1)
        val safeH = viewHeight.coerceAtLeast(1)
        val normY = (yPx / safeH.toFloat()).coerceIn(0f, 1f)
        if (!stereoEnabled || stereoEyes == null || viewWidth < 2) {
            return EyeViewportMapping(
                pose = monoPose,
                normX = (xPx / safeW.toFloat()).coerceIn(0f, 1f),
                normY = normY,
                aspect = safeW.toFloat() / safeH.toFloat(),
                viewportOffsetX = 0,
                viewportWidth = safeW,
                isRightEye = false,
            )
        }
        val halfW = viewWidth / 2
        val isRight = xPx >= halfW.toFloat()
        return if (isRight) {
            val rightW = (viewWidth - halfW).coerceAtLeast(1)
            EyeViewportMapping(
                pose = stereoEyes.second,
                normX = ((xPx - halfW.toFloat()) / rightW.toFloat()).coerceIn(0f, 1f),
                normY = normY,
                aspect = rightW.toFloat() / safeH.toFloat(),
                viewportOffsetX = halfW,
                viewportWidth = rightW,
                isRightEye = true,
            )
        } else {
            val leftW = halfW.coerceAtLeast(1)
            EyeViewportMapping(
                pose = stereoEyes.first,
                normX = (xPx / leftW.toFloat()).coerceIn(0f, 1f),
                normY = normY,
                aspect = leftW.toFloat() / safeH.toFloat(),
                viewportOffsetX = 0,
                viewportWidth = leftW,
                isRightEye = false,
            )
        }
    }

    /**
     * Return the 6 aligned 90° FOV camera poses (+X, -X, +Y, -Y, +Z, -Z) around [origin]
     * used to capture a seamless 360° cubemap for equirectangular panorama stitching.
     */
    fun cubemapPoses(origin: Vec3): List<CameraPose> = listOf(
        CameraPose(origin, origin + Vec3(1f, 0f, 0f), Vec3(0f, 0f, 1f), 90f), // +X East (Front)
        CameraPose(origin, origin + Vec3(-1f, 0f, 0f), Vec3(0f, 0f, 1f), 90f), // -X West (Back)
        CameraPose(origin, origin + Vec3(0f, 1f, 0f), Vec3(0f, 0f, 1f), 90f), // +Y North (Left)
        CameraPose(origin, origin + Vec3(0f, -1f, 0f), Vec3(0f, 0f, 1f), 90f), // -Y South (Right)
        CameraPose(origin, origin + Vec3(0f, 0f, 1f), Vec3(-1f, 0f, 0f), 90f), // +Z Zenith (Up)
        CameraPose(origin, origin + Vec3(0f, 0f, -1f), Vec3(1f, 0f, 0f), 90f), // -Z Nadir (Down)
    )

    companion object {
        const val MIN_DISTANCE = 1.2f
        const val MAX_DISTANCE = 64f
        const val MOUSELOOK_LOCK_MAX_DISTANCE = 0.05f
        const val MIN_FOV_DEGREES = 10f
        const val MAX_FOV_DEGREES = 150f
        const val MIN_ROLL_DEGREES = -180f
        const val MAX_ROLL_DEGREES = 180f
        const val DEFAULT_DISTANCE = 7.5f
        const val DEFAULT_PITCH = 0.32f

        /** Wrap an angle in radians into `(-PI, PI]`. */
        fun clampFovDegrees(degrees: Float): Float = if (degrees.isFinite()) degrees.coerceIn(MIN_FOV_DEGREES, MAX_FOV_DEGREES) else 60f

        /** Extract horizontal facing yaw (radians, +X = 0, +Y = +PI/2) from [rotation], or [fallbackYaw]. */
        fun yawFromRotation(rotation: Quat?, fallbackYaw: Float): Float {
            if (rotation == null) return wrapAngle(fallbackYaw)
            val fwd = rotation.rotate(Vec3(1f, 0f, 0f))
            val horizSq = fwd.x * fwd.x + fwd.y * fwd.y
            return if (horizSq.isFinite() && horizSq > 1e-6f) {
                wrapAngle(atan2(fwd.y, fwd.x))
            } else {
                wrapAngle(fallbackYaw)
            }
        }

        fun wrapAngle(radians: Float): Float {
            if (!radians.isFinite()) return 0f
            // Identity inside (-PI, PI] so bookmark round-trips stay exact.
            if (radians > -PI.toFloat() && radians <= PI.toFloat()) return radians
            val twoPi = (2.0 * PI).toFloat()
            var a = (radians + PI.toFloat()) % twoPi
            if (a < 0f) a += twoPi
            return a - PI.toFloat()
        }

        /**
         * Pure movement-dispatch decision for one control tick.
         *
         * Guarantees:
         * 1. In coupled movement modes ([CameraMode.ORBIT], [CameraMode.MOUSELOOK]), turning the
         *    camera updates [avatarYaw] and sets [CameraMovementStep.headingChangedFromCamera]
         *    without synthesizing explicit turn flags ([CameraMovementStep.effectiveTurn]), so
         *    passive camera drags sync heading without steering vehicles or cancelling pending sits.
         * 2. Explicit turn input ([explicitTurn] != 0) is preserved verbatim in [CameraMovementStep.effectiveTurn].
         * 3. In camera-only modes ([CameraMode.FOCUS], [CameraMode.FREE_PAN]), camera panning or
         *    orbiting NEVER alters [avatarYaw] and NEVER dispatches movement/turn updates unless
         *    explicit locomotion controls ([hasMovementInput]) are pressed.
         */
        fun resolveMovementStep(
            mode: CameraMode,
            cameraYaw: Float,
            lockedYawOffset: Float,
            currentAvatarYaw: Float,
            lastDispatchedAvatarYaw: Float,
            hasMovementInput: Boolean,
            explicitTurn: Int,
            stateChanged: Boolean,
            moveRefreshDue: Boolean,
            autoPilotIdle: Boolean,
            cameraTurnPulseActive: Boolean,
        ): CameraMovementStep {
            val coupled = mode.couplesAvatarHeading
            val targetAvatarYaw = if (coupled) {
                wrapAngle(cameraYaw - lockedYawOffset)
            } else {
                wrapAngle(currentAvatarYaw)
            }
            val yawDelta = wrapAngle(targetAvatarYaw - lastDispatchedAvatarYaw)
            val yawThreshold = if (hasMovementInput) 0.02f else 0.03f
            val coupledYawChanged = coupled && abs(yawDelta) > yawThreshold
            val decoupledYawChanged = !coupled && hasMovementInput && abs(yawDelta) > yawThreshold
            val headingChangedFromCamera = coupledYawChanged && autoPilotIdle && explicitTurn == 0

            // When a passive camera-heading drag finishes, dispatch one final settle update so the
            // simulator locks onto the final bodyYaw.
            val turnSettled = !coupledYawChanged && !hasMovementInput && cameraTurnPulseActive
            val coupledDragStarted = coupledYawChanged && autoPilotIdle && !hasMovementInput && !cameraTurnPulseActive
            val continuousYawDue = ((coupledYawChanged && autoPilotIdle) || decoupledYawChanged) && moveRefreshDue
            val shouldDispatch = stateChanged ||
                (hasMovementInput && moveRefreshDue) ||
                coupledDragStarted ||
                continuousYawDue ||
                turnSettled

            return CameraMovementStep(
                shouldDispatch = shouldDispatch,
                avatarYaw = targetAvatarYaw,
                effectiveTurn = explicitTurn,
                headingChangedFromCamera = headingChangedFromCamera,
            )
        }
    }
}
