package app.linkpoint.core.scene

import kotlin.math.abs
import kotlin.math.round

/** Coordinate reference frame for Build Studio transform nudges, snapping, and stretching. */
enum class BuildCoordinateFrame {
    WORLD,
    LOCAL,
    REFERENCE,
    ;

    companion object {
        fun fromKey(raw: String?): BuildCoordinateFrame = entries.firstOrNull {
            it.name.equals(raw?.trim(), ignoreCase = true)
        } ?: WORLD
    }
}

/** Orthogonal axis selector for transform nudging. */
enum class TransformAxis {
    X,
    Y,
    Z,
}

/**
 * Persisted Build Studio grid snapping, precision, and stretch settings modeled on Firestorm
 * `floater_tools.xml` and `floater_build_options.xml`.
 */
data class BuildGridSettings(
    val frame: BuildCoordinateFrame = BuildCoordinateFrame.WORLD,
    val snapEnabled: Boolean = false,
    val gridUnitMeters: Float = DEFAULT_GRID_UNIT_METERS,
    val snapToSubUnits: Boolean = false,
    val rotationStepDegrees: Float = DEFAULT_ROTATION_STEP_DEGREES,
    val decimalPrecision: Int = DEFAULT_DECIMAL_PRECISION,
    val stretchBothSides: Boolean = true,
    val stretchTextures: Boolean = false,
) {
    /** Effective linear grid step in meters (halved when [snapToSubUnits] is enabled). */
    val effectiveLinearStepMeters: Float
        get() {
            val unit = sanitizeGridUnit(gridUnitMeters)
            return if (snapToSubUnits) unit / SUB_UNIT_DIVISOR else unit
        }

    /** Returns a copy with all numeric fields clamped to Firestorm-compatible valid ranges. */
    fun sanitized(): BuildGridSettings = copy(
        gridUnitMeters = sanitizeGridUnit(gridUnitMeters),
        rotationStepDegrees = sanitizeRotationStep(rotationStepDegrees),
        decimalPrecision = sanitizeDecimalPrecision(decimalPrecision),
    )

    companion object {
        const val MIN_GRID_UNIT_METERS: Float = 0.01f
        const val MAX_GRID_UNIT_METERS: Float = 5.0f
        const val DEFAULT_GRID_UNIT_METERS: Float = 0.5f

        const val MIN_ROTATION_STEP_DEGREES: Float = 0.01f
        const val MAX_ROTATION_STEP_DEGREES: Float = 359.99f
        const val DEFAULT_ROTATION_STEP_DEGREES: Float = 15.0f

        const val MIN_DECIMAL_PRECISION: Int = 0
        const val MAX_DECIMAL_PRECISION: Int = 7
        const val DEFAULT_DECIMAL_PRECISION: Int = 3

        const val SUB_UNIT_DIVISOR: Float = 2.0f

        fun sanitizeGridUnit(value: Float): Float = if (value.isFinite()) {
            value.coerceIn(MIN_GRID_UNIT_METERS, MAX_GRID_UNIT_METERS)
        } else {
            DEFAULT_GRID_UNIT_METERS
        }

        fun sanitizeRotationStep(value: Float): Float = if (value.isFinite()) {
            value.coerceIn(MIN_ROTATION_STEP_DEGREES, MAX_ROTATION_STEP_DEGREES)
        } else {
            DEFAULT_ROTATION_STEP_DEGREES
        }

        fun sanitizeDecimalPrecision(value: Int): Int = value.coerceIn(MIN_DECIMAL_PRECISION, MAX_DECIMAL_PRECISION)
    }
}

/** Origin and orientation defining a 3D coordinate frame. */
data class FrameBasis(
    val origin: Vec3,
    val rotation: Quat,
) {
    companion object {
        val WORLD = FrameBasis(origin = Vec3.ZERO, rotation = Quat.IDENTITY)
    }
}

/** Result of a single-side or both-sides prim stretch calculation. */
data class StretchTransformResult(
    val position: Vec3,
    val scale: Vec3,
    val scaleDelta: Vec3,
    val positionOffset: Vec3,
)

/**
 * Pure-Kotlin coordinate frame conversion, grid quantization, single-side stretch offset,
 * and proportional default-face texture repeat solver for Build Studio.
 */
object BuildTransformGridSolver {
    const val MIN_PRIM_SIZE_METERS: Float = 0.01f
    const val MAX_PRIM_SIZE_METERS: Float = 64.0f
    private const val SCALE_RATIO_EPSILON: Float = 1e-5f
    private const val MIN_SCALE_DENOMINATOR: Float = 1e-4f
    private const val MIN_TEXTURE_REPEAT: Float = 0.001f
    private const val MAX_TEXTURE_REPEAT: Float = 1000.0f

    /**
     * Resolves the active [FrameBasis] for [frame]:
     * - [BuildCoordinateFrame.WORLD]: region origin and identity rotation.
     * - [BuildCoordinateFrame.LOCAL]: [objectPosition] and normalized [objectRotation].
     * - [BuildCoordinateFrame.REFERENCE]: [referencePosition] and normalized [referenceRotation],
     *   falling back to [FrameBasis.WORLD] when no reference object is available.
     */
    fun resolveFrameBasis(
        frame: BuildCoordinateFrame,
        objectPosition: Vec3,
        objectRotation: Quat,
        referencePosition: Vec3? = null,
        referenceRotation: Quat? = null,
    ): FrameBasis = when (frame) {
        BuildCoordinateFrame.WORLD -> FrameBasis.WORLD

        BuildCoordinateFrame.LOCAL -> FrameBasis(
            origin = objectPosition,
            rotation = objectRotation.normalized(),
        )

        BuildCoordinateFrame.REFERENCE -> if (referencePosition != null && referenceRotation != null) {
            FrameBasis(
                origin = referencePosition,
                rotation = referenceRotation.normalized(),
            )
        } else {
            FrameBasis.WORLD
        }
    }

    /** Converts a world-space point into [basis] coordinates. */
    fun worldToFramePosition(worldPosition: Vec3, basis: FrameBasis): Vec3 = basis.rotation.normalized().inverse().rotate(worldPosition - basis.origin)

    /** Converts a point in [basis] coordinates back to world space. */
    fun frameToWorldPosition(framePosition: Vec3, basis: FrameBasis): Vec3 = basis.origin + basis.rotation.normalized().rotate(framePosition)

    /** Converts a world-space displacement vector into [basis] coordinates. */
    fun worldToFrameDelta(worldDelta: Vec3, basis: FrameBasis): Vec3 = basis.rotation.normalized().inverse().rotate(worldDelta)

    /** Converts a displacement vector in [basis] coordinates back to world space. */
    fun frameToWorldDelta(frameDelta: Vec3, basis: FrameBasis): Vec3 = basis.rotation.normalized().rotate(frameDelta)

    /** Converts a world-space orientation into [basis] coordinates. */
    fun worldToFrameRotation(worldRotation: Quat, basis: FrameBasis): Quat = (basis.rotation.normalized().inverse() * worldRotation.normalized()).normalized()

    /** Converts an orientation in [basis] coordinates back to world space. */
    fun frameToWorldRotation(frameRotation: Quat, basis: FrameBasis): Quat = (basis.rotation.normalized() * frameRotation.normalized()).normalized()

    /** Quantizes [value] to the nearest multiple of [step], cleaning negative zero. */
    fun quantize(value: Float, step: Float): Float {
        if (!value.isFinite() || !step.isFinite() || step <= 0f) return value
        val quantized = (round(value.toDouble() / step.toDouble()) * step.toDouble()).toFloat()
        return if (quantized == 0f) 0f else quantized
    }

    /** Quantizes [value] using [settings]'s effective linear grid step when snapping is enabled. */
    fun snapScalar(value: Float, settings: BuildGridSettings): Float {
        if (!settings.snapEnabled) return value
        return quantize(value, settings.effectiveLinearStepMeters)
    }

    /** Quantizes each component of [vector] using [settings]'s effective linear grid step when snapping is enabled. */
    fun snapVec3(vector: Vec3, settings: BuildGridSettings): Vec3 {
        if (!settings.snapEnabled) return vector
        val step = settings.effectiveLinearStepMeters
        return Vec3(
            x = quantize(vector.x, step),
            y = quantize(vector.y, step),
            z = quantize(vector.z, step),
        )
    }

    /** Snaps [worldPosition] to the grid defined in [basis] when snapping is enabled. */
    fun snapPositionInFrame(
        worldPosition: Vec3,
        basis: FrameBasis,
        settings: BuildGridSettings,
    ): Vec3 {
        if (!settings.snapEnabled) return worldPosition
        val framePos = worldToFramePosition(worldPosition, basis)
        val snappedFrame = snapVec3(framePos, settings)
        return frameToWorldPosition(snappedFrame, basis)
    }

    /**
     * Nudges [worldPosition] by [direction] (`+1` or `-1`) times [stepMeters] along [axis] of
     * [basis]. When [settings.snapEnabled] is true, the nudged axis coordinate in [basis] is
     * quantized to [settings.effectiveLinearStepMeters] before converting back to world space.
     */
    fun nudgePositionAlongFrameAxis(
        worldPosition: Vec3,
        axis: TransformAxis,
        direction: Int,
        basis: FrameBasis,
        stepMeters: Float,
        settings: BuildGridSettings,
    ): Vec3 {
        val effectiveStep = if (settings.snapEnabled) {
            settings.effectiveLinearStepMeters
        } else {
            stepMeters.takeIf { it.isFinite() && it > 0f } ?: settings.effectiveLinearStepMeters
        }
        val delta = direction * effectiveStep
        val framePos = worldToFramePosition(worldPosition, basis)
        val nextAxisVal = when (axis) {
            TransformAxis.X -> framePos.x + delta
            TransformAxis.Y -> framePos.y + delta
            TransformAxis.Z -> framePos.z + delta
        }
        val finalAxisVal = if (settings.snapEnabled) quantize(nextAxisVal, effectiveStep) else nextAxisVal
        val nextFramePos = when (axis) {
            TransformAxis.X -> framePos.copy(x = finalAxisVal)
            TransformAxis.Y -> framePos.copy(y = finalAxisVal)
            TransformAxis.Z -> framePos.copy(z = finalAxisVal)
        }
        return frameToWorldPosition(nextFramePos, basis)
    }

    /** Snaps [size] to the active grid step (when enabled) and clamps to valid Second Life prim bounds. */
    fun snapSize(
        size: Vec3,
        settings: BuildGridSettings,
        minSize: Float = MIN_PRIM_SIZE_METERS,
        maxSize: Float = MAX_PRIM_SIZE_METERS,
    ): Vec3 {
        val snapped = snapVec3(size, settings)
        return Vec3(
            x = snapped.x.coerceIn(minSize, maxSize),
            y = snapped.y.coerceIn(minSize, maxSize),
            z = snapped.z.coerceIn(minSize, maxSize),
        )
    }

    /** Snaps Euler rotation angles (degrees) to [BuildGridSettings.rotationStepDegrees] when snapping is enabled. */
    fun snapRotationDegrees(eulerDeg: Vec3, settings: BuildGridSettings): Vec3 {
        if (!settings.snapEnabled) return eulerDeg
        val step = BuildGridSettings.sanitizeRotationStep(settings.rotationStepDegrees)
        return Vec3(
            x = quantize(eulerDeg.x, step),
            y = quantize(eulerDeg.y, step),
            z = quantize(eulerDeg.z, step),
        )
    }

    /**
     * Computes the resulting position and scale when resizing a prim from [currentScale] to
     * [targetScale].
     *
     * When [stretchBothSides] is `true`, the prim center stays at [currentPosition].
     * When [stretchBothSides] is `false`, the prim center is offset by half the scale delta along
     * the active coordinate [frame] so the opposite face remains anchored.
     */
    fun computeStretchTransform(
        currentPosition: Vec3,
        currentScale: Vec3,
        targetScale: Vec3,
        objectRotation: Quat,
        frame: BuildCoordinateFrame,
        referenceRotation: Quat? = null,
        stretchBothSides: Boolean,
        anchorSign: Vec3 = Vec3(1f, 1f, 1f),
    ): StretchTransformResult {
        val clampedTarget = Vec3(
            x = targetScale.x.coerceIn(MIN_PRIM_SIZE_METERS, MAX_PRIM_SIZE_METERS),
            y = targetScale.y.coerceIn(MIN_PRIM_SIZE_METERS, MAX_PRIM_SIZE_METERS),
            z = targetScale.z.coerceIn(MIN_PRIM_SIZE_METERS, MAX_PRIM_SIZE_METERS),
        )
        val delta = clampedTarget - currentScale
        if (stretchBothSides) {
            return StretchTransformResult(
                position = currentPosition,
                scale = clampedTarget,
                scaleDelta = delta,
                positionOffset = Vec3.ZERO,
            )
        }
        val halfDelta = Vec3(
            x = delta.x * 0.5f * anchorSign.x,
            y = delta.y * 0.5f * anchorSign.y,
            z = delta.z * 0.5f * anchorSign.z,
        )
        val frameRotation = when (frame) {
            BuildCoordinateFrame.WORLD -> Quat.IDENTITY
            BuildCoordinateFrame.LOCAL -> objectRotation.normalized()
            BuildCoordinateFrame.REFERENCE -> (referenceRotation ?: objectRotation).normalized()
        }
        val positionOffset = frameRotation.rotate(halfDelta)
        return StretchTransformResult(
            position = currentPosition + positionOffset,
            scale = clampedTarget,
            scaleDelta = delta,
            positionOffset = positionOffset,
        )
    }

    /**
     * Proportionally scales `repeatU` and `repeatV` on all `TEX_GEN_DEFAULT` faces in [entry]
     * when a prim is resized from [previousScale] to [nextScale] with Stretch Textures enabled.
     *
     * Faces using [FaceAppearance.TEX_GEN_PLANAR] are left untouched (planar mapping already
     * projects in world-space meters). Per-face `hasMedia`, `mediaReservedFlags`, and `materialId`
     * are preserved.
     */
    fun computeStretchedTextureEntry(
        entry: TextureEntry,
        previousScale: Vec3,
        nextScale: Vec3,
        faceCount: Int = SimObject.DEFAULT_MAX_FACES,
    ): TextureEntry {
        val ratioX = safeScaleRatio(previousScale.x, nextScale.x)
        val ratioY = safeScaleRatio(previousScale.y, nextScale.y)
        val ratioZ = safeScaleRatio(previousScale.z, nextScale.z)
        if (abs(ratioX - 1f) < SCALE_RATIO_EPSILON &&
            abs(ratioY - 1f) < SCALE_RATIO_EPSILON &&
            abs(ratioZ - 1f) < SCALE_RATIO_EPSILON
        ) {
            return entry
        }

        val uniformScale = abs(ratioX - ratioY) < SCALE_RATIO_EPSILON && abs(ratioY - ratioZ) < SCALE_RATIO_EPSILON
        val newDefault = scaleFaceRepeatsIfDefaultMapped(entry.default, ratioX, ratioY)

        if (uniformScale) {
            val updatedExplicit = LinkedHashMap<Int, FaceAppearance>()
            for (idx in entry.explicitFaces) {
                val updatedFace = scaleFaceRepeatsIfDefaultMapped(entry.face(idx), ratioX, ratioY)
                if (updatedFace != newDefault) {
                    updatedExplicit[idx] = updatedFace
                }
            }
            return TextureEntry(newDefault, updatedExplicit)
        }

        val count = faceCount.coerceAtLeast(1)
        val allFaceIndices = LinkedHashSet<Int>()
        for (i in 0 until minOf(count, 6)) {
            val _ = allFaceIndices.add(i)
        }
        val _ = allFaceIndices.addAll(entry.explicitFaces)

        val updatedExplicit = LinkedHashMap<Int, FaceAppearance>()
        for (idx in allFaceIndices) {
            val (ru, rv) = faceAxisRatios(idx, ratioX, ratioY, ratioZ)
            val updatedFace = scaleFaceRepeatsIfDefaultMapped(entry.face(idx), ru, rv)
            if (updatedFace != newDefault) {
                updatedExplicit[idx] = updatedFace
            }
        }
        return TextureEntry(newDefault, updatedExplicit)
    }

    private fun faceAxisRatios(
        faceIndex: Int,
        ratioX: Float,
        ratioY: Float,
        ratioZ: Float,
    ): Pair<Float, Float> = when (faceIndex) {
        // Box +Z top / -Z bottom: U along X, V along Y
        0, 5 -> ratioX to ratioY

        // Box +Y north / -Y south: U along X, V along Z
        1, 3 -> ratioX to ratioZ

        // Box +X east / -X west: U along Y, V along Z
        2, 4 -> ratioY to ratioZ

        // Higher face indices (hollow / cut / mesh): scale by X/Y
        else -> ratioX to ratioY
    }

    private fun scaleFaceRepeatsIfDefaultMapped(
        face: FaceAppearance,
        ratioU: Float,
        ratioV: Float,
    ): FaceAppearance {
        if ((face.texGen and FaceAppearance.TEM_TEX_GEN_MASK) != FaceAppearance.TEX_GEN_DEFAULT) {
            return face
        }
        val nextU = scaleRepeat(face.repeatU, ratioU)
        val nextV = scaleRepeat(face.repeatV, ratioV)
        if (nextU == face.repeatU && nextV == face.repeatV) return face
        return face.copy(repeatU = nextU, repeatV = nextV)
    }

    private fun scaleRepeat(current: Float, ratio: Float): Float {
        if (!current.isFinite() || !ratio.isFinite()) return current
        val scaled = current * ratio
        val sign = if (scaled < 0f) -1f else 1f
        val mag = abs(scaled).coerceIn(MIN_TEXTURE_REPEAT, MAX_TEXTURE_REPEAT)
        return sign * mag
    }

    private fun safeScaleRatio(previous: Float, next: Float): Float {
        if (!previous.isFinite() || !next.isFinite()) return 1f
        val denom = abs(previous)
        if (denom < MIN_SCALE_DENOMINATOR) return 1f
        val num = abs(next)
        if (num < MIN_SCALE_DENOMINATOR) return 1f
        return num / denom
    }
}
