package app.linkpoint.core.parcel

import app.linkpoint.core.scene.MeshFace
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.terrain.Heightmap
import kotlin.math.floor
import kotlin.math.hypot

/**
 * Canonical RGBA colors for parcel overlays, matching Firestorm and the official Second Life Viewer:
 * owned land in green, others' land in red, land for sale in yellow, group land in cyan-teal,
 * auction land in amber, public land in subtle blue-gray, plus yellow no-entry and green
 * pay-to-enter ban-line fences.
 */
object ParcelOverlayColors {
    val PROPERTY_LINE = floatArrayOf(0.95f, 0.92f, 0.25f, 0.92f)
    val BAN_NO_ENTRY_YELLOW = floatArrayOf(1.0f, 0.84f, 0.08f, 0.36f)
    val BAN_PAY_TO_ENTER_GREEN = floatArrayOf(0.16f, 0.86f, 0.32f, 0.36f)

    private val OWNER_PUBLIC = floatArrayOf(0.45f, 0.56f, 0.68f, 0.22f)
    private val OWNER_OTHER = floatArrayOf(0.88f, 0.22f, 0.22f, 0.30f)
    private val OWNER_GROUP = floatArrayOf(0.16f, 0.72f, 0.78f, 0.30f)
    private val OWNER_SELF = floatArrayOf(0.18f, 0.80f, 0.32f, 0.32f)
    private val OWNER_FOR_SALE = floatArrayOf(0.96f, 0.82f, 0.14f, 0.34f)
    private val OWNER_AUCTION = floatArrayOf(0.95f, 0.52f, 0.12f, 0.34f)

    fun ownershipRgba(ownershipCode: Int): FloatArray = when (ownershipCode and ParcelOverlayFlags.OWNERSHIP_MASK) {
        ParcelOverlayFlags.OWNER_PUBLIC -> OWNER_PUBLIC
        ParcelOverlayFlags.OWNER_OTHER -> OWNER_OTHER
        ParcelOverlayFlags.OWNER_GROUP -> OWNER_GROUP
        ParcelOverlayFlags.OWNER_SELF -> OWNER_SELF
        ParcelOverlayFlags.OWNER_FOR_SALE -> OWNER_FOR_SALE
        ParcelOverlayFlags.OWNER_AUCTION -> OWNER_AUCTION
        else -> OWNER_PUBLIC
    }

    /** Pack an RGBA float array (0..1) into an ARGB 32-bit integer for Canvas/UI drawing. */
    fun toArgb(rgba: FloatArray, alphaOverride: Float? = null): Int {
        val a = ((alphaOverride ?: rgba[3]).coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val r = (rgba[0].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val g = (rgba[1].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        val b = (rgba[2].coerceIn(0f, 1f) * 255f + 0.5f).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
}

/**
 * One colored translucent overlay layer ready for Filament or OpenGL ES upload.
 */
data class ParcelOverlayLayer(
    val face: MeshFace,
    val color: FloatArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ParcelOverlayLayer) return false
        return face == other.face && color.contentEquals(other.color)
    }

    override fun hashCode(): Int = 31 * face.hashCode() + color.contentHashCode()
}

/**
 * Complete set of terrain-draped 3D parcel overlay meshes built on the CPU.
 */
data class ParcelOverlayMeshSet(
    val propertyLines: ParcelOverlayLayer? = null,
    val ownershipLayers: Map<Int, ParcelOverlayLayer> = emptyMap(),
    val noEntryBanLines: ParcelOverlayLayer? = null,
    val payToEnterBanLines: ParcelOverlayLayer? = null,
) {
    val isEmpty: Boolean
        get() = propertyLines == null &&
            ownershipLayers.isEmpty() &&
            noEntryBanLines == null &&
            payToEnterBanLines == null

    fun allLayers(): List<ParcelOverlayLayer> = buildList {
        // Draw ownership tints first, then property lines on top, then vertical ban fences.
        for (code in ParcelOverlayFlags.OWNER_PUBLIC..ParcelOverlayFlags.OWNER_AUCTION) {
            ownershipLayers[code]?.let(::add)
        }
        propertyLines?.let(::add)
        noEntryBanLines?.let(::add)
        payToEnterBanLines?.let(::add)
    }

    companion object {
        val EMPTY = ParcelOverlayMeshSet()
    }
}

/**
 * Shared CPU geometry generator for 3D parcel property lines, ownership tint quads, and 40m vertical
 * ban-line fences, sampling terrain elevation from [Heightmap.at].
 */
object ParcelOverlayGeometry {
    const val DEFAULT_OWNERSHIP_OFFSET_METERS = 0.09f
    const val DEFAULT_PROPERTY_LINE_OFFSET_METERS = 0.13f
    const val DEFAULT_PROPERTY_LINE_HALF_WIDTH_METERS = 0.14f
    const val DEFAULT_BAN_LINE_HEIGHT_METERS = 40f
    const val DEFAULT_BAN_LINE_GROUND_OFFSET_METERS = 0.08f
    const val DEFAULT_PROXIMITY_RADIUS_METERS = 24f
    const val DEFAULT_COLLISION_RADIUS_METERS = 3.5f
    const val PROXIMITY_QUANTIZATION_METERS = 2f
    const val COLLISION_QUANTIZATION_METERS = 0.5f
    const val DEFAULT_FALLBACK_TERRAIN_HEIGHT = 20f

    /**
     * Quantization step (in meters) used by 3D renderers to invalidate cached ban-line meshes as
     * the avatar moves. Kept strictly finer than [DEFAULT_COLLISION_RADIUS_METERS] (3.5m) so
     * moving inside a single 4m parcel cell toward a border always triggers a rebuild before
     * colliding with the ban line.
     */
    fun avatarQuantizationStepMeters(banLineMode: BanLineMode): Float = when (banLineMode) {
        BanLineMode.HIDE -> 0f
        BanLineMode.ON_COLLISION -> COLLISION_QUANTIZATION_METERS
        BanLineMode.ON_PROXIMITY -> PROXIMITY_QUANTIZATION_METERS
    }

    fun quantizeAvatarCoord(coordMeters: Float, banLineMode: BanLineMode): Int {
        val step = avatarQuantizationStepMeters(banLineMode)
        if (step <= 0f) return -1
        return floor(coordMeters / step).toInt()
    }

    fun build(
        snapshot: ParcelOverlaySnapshot,
        heightmap: Heightmap,
        showPropertyLines: Boolean,
        showLandOwners: Boolean,
        banLineMode: BanLineMode,
        avatarPos: Vec3? = null,
        proximityRadiusMeters: Float = DEFAULT_PROXIMITY_RADIUS_METERS,
        collisionRadiusMeters: Float = DEFAULT_COLLISION_RADIUS_METERS,
        defaultTerrainHeight: Float = DEFAULT_FALLBACK_TERRAIN_HEIGHT,
    ): ParcelOverlayMeshSet = build(
        snapshot = snapshot,
        sampleHeight = { x, y -> heightmap.at(x, y) ?: defaultTerrainHeight },
        showPropertyLines = showPropertyLines,
        showLandOwners = showLandOwners,
        banLineMode = banLineMode,
        avatarPos = avatarPos,
        proximityRadiusMeters = proximityRadiusMeters,
        collisionRadiusMeters = collisionRadiusMeters,
    )

    fun build(
        snapshot: ParcelOverlaySnapshot,
        sampleHeight: (x: Float, y: Float) -> Float,
        showPropertyLines: Boolean,
        showLandOwners: Boolean,
        banLineMode: BanLineMode,
        avatarPos: Vec3? = null,
        proximityRadiusMeters: Float = DEFAULT_PROXIMITY_RADIUS_METERS,
        collisionRadiusMeters: Float = DEFAULT_COLLISION_RADIUS_METERS,
    ): ParcelOverlayMeshSet {
        if (!snapshot.hasData) return ParcelOverlayMeshSet.EMPTY
        if (!showPropertyLines && !showLandOwners && banLineMode == BanLineMode.HIDE) {
            return ParcelOverlayMeshSet.EMPTY
        }

        val propertyBuilder = if (showPropertyLines) QuadMeshBuilder() else null
        val ownershipBuilders = if (showLandOwners) {
            LinkedHashMap<Int, QuadMeshBuilder>()
        } else {
            null
        }
        val emitBanLines = banLineMode != BanLineMode.HIDE && snapshot.hasAnyRestrictedCells
        val banRadius = when (banLineMode) {
            BanLineMode.HIDE -> 0f
            BanLineMode.ON_COLLISION -> collisionRadiusMeters
            BanLineMode.ON_PROXIMITY -> proximityRadiusMeters
        }
        val yellowBanBuilder = if (emitBanLines) QuadMeshBuilder() else null
        val greenBanBuilder = if (emitBanLines) QuadMeshBuilder() else null

        val gridSize = ParcelOverlayGrid.GRID_SIZE
        val cellMeters = ParcelOverlayGrid.CELL_METERS
        val halfW = DEFAULT_PROPERTY_LINE_HALF_WIDTH_METERS

        for (cy in 0 until gridSize) {
            val y0 = cy * cellMeters
            val y1 = y0 + cellMeters
            for (cx in 0 until gridSize) {
                val x0 = cx * cellMeters
                val x1 = x0 + cellMeters
                val cellByte = snapshot.cellAt(cx, cy)

                if (ownershipBuilders != null && snapshot.receivedChunkMask != 0) {
                    val code = ParcelOverlayFlags.ownershipCode(cellByte)
                    if (code in ParcelOverlayFlags.OWNER_PUBLIC..ParcelOverlayFlags.OWNER_AUCTION) {
                        val builder = ownershipBuilders.getOrPut(code) { QuadMeshBuilder() }
                        val z00 = sampleHeight(x0, y0) + DEFAULT_OWNERSHIP_OFFSET_METERS
                        val z10 = sampleHeight(x1, y0) + DEFAULT_OWNERSHIP_OFFSET_METERS
                        val z11 = sampleHeight(x1, y1) + DEFAULT_OWNERSHIP_OFFSET_METERS
                        val z01 = sampleHeight(x0, y1) + DEFAULT_OWNERSHIP_OFFSET_METERS
                        builder.addQuad(
                            x0, y0, z00,
                            x1, y0, z10,
                            x1, y1, z11,
                            x0, y1, z01,
                            nx = 0f, ny = 0f, nz = 1f,
                        )
                    }
                }

                if (propertyBuilder != null) {
                    if (ParcelOverlayFlags.hasWestLine(cellByte)) {
                        val zStart = sampleHeight(x0, y0) + DEFAULT_PROPERTY_LINE_OFFSET_METERS
                        val zEnd = sampleHeight(x0, y1) + DEFAULT_PROPERTY_LINE_OFFSET_METERS
                        propertyBuilder.addQuad(
                            x0 - halfW, y0, zStart,
                            x0 + halfW, y0, zStart,
                            x0 + halfW, y1, zEnd,
                            x0 - halfW, y1, zEnd,
                            nx = 0f, ny = 0f, nz = 1f,
                        )
                    }
                    if (ParcelOverlayFlags.hasSouthLine(cellByte)) {
                        val zStart = sampleHeight(x0, y0) + DEFAULT_PROPERTY_LINE_OFFSET_METERS
                        val zEnd = sampleHeight(x1, y0) + DEFAULT_PROPERTY_LINE_OFFSET_METERS
                        propertyBuilder.addQuad(
                            x0, y0 - halfW, zStart,
                            x1, y0 - halfW, zEnd,
                            x1, y0 + halfW, zEnd,
                            x0, y0 + halfW, zStart,
                            nx = 0f, ny = 0f, nz = 1f,
                        )
                    }
                }

                if (emitBanLines) {
                    val banKind = snapshot.banKindAt(cx, cy)
                    if (banKind != BanLineKind.NONE) {
                        val target = when (banKind) {
                            BanLineKind.NO_ENTRY_YELLOW -> yellowBanBuilder
                            BanLineKind.PAY_TO_ENTER_GREEN -> greenBanBuilder
                            BanLineKind.NONE -> null
                        }
                        if (target != null) {
                            // Emit 40m vertical fence panels only along exterior borders of the restricted footprint.
                            if (snapshot.banKindAt(cx - 1, cy) != banKind) {
                                maybeAddBanEdge(target, x0, y0, x0, y1, -1f, 0f, avatarPos, banRadius, sampleHeight)
                            }
                            if (snapshot.banKindAt(cx + 1, cy) != banKind) {
                                maybeAddBanEdge(target, x1, y0, x1, y1, 1f, 0f, avatarPos, banRadius, sampleHeight)
                            }
                            if (snapshot.banKindAt(cx, cy - 1) != banKind) {
                                maybeAddBanEdge(target, x0, y0, x1, y0, 0f, -1f, avatarPos, banRadius, sampleHeight)
                            }
                            if (snapshot.banKindAt(cx, cy + 1) != banKind) {
                                maybeAddBanEdge(target, x0, y1, x1, y1, 0f, 1f, avatarPos, banRadius, sampleHeight)
                            }
                        }
                    }
                }
            }
        }

        val propertyLayer = propertyBuilder?.buildFace(faceIndex = 0)?.let {
            ParcelOverlayLayer(it, ParcelOverlayColors.PROPERTY_LINE)
        }
        val ownershipLayers = LinkedHashMap<Int, ParcelOverlayLayer>()
        if (ownershipBuilders != null) {
            for ((code, builder) in ownershipBuilders) {
                val face = builder.buildFace(faceIndex = code) ?: continue
                ownershipLayers[code] = ParcelOverlayLayer(face, ParcelOverlayColors.ownershipRgba(code))
            }
        }
        val yellowBanLayer = yellowBanBuilder?.buildFace(faceIndex = 10)?.let {
            ParcelOverlayLayer(it, ParcelOverlayColors.BAN_NO_ENTRY_YELLOW)
        }
        val greenBanLayer = greenBanBuilder?.buildFace(faceIndex = 11)?.let {
            ParcelOverlayLayer(it, ParcelOverlayColors.BAN_PAY_TO_ENTER_GREEN)
        }

        return ParcelOverlayMeshSet(
            propertyLines = propertyLayer,
            ownershipLayers = ownershipLayers,
            noEntryBanLines = yellowBanLayer,
            payToEnterBanLines = greenBanLayer,
        )
    }

    private fun maybeAddBanEdge(
        builder: QuadMeshBuilder,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
        nx: Float,
        ny: Float,
        avatarPos: Vec3?,
        maxDistMeters: Float,
        sampleHeight: (Float, Float) -> Float,
    ) {
        if (avatarPos != null) {
            val dist = pointToSegmentDistance2D(avatarPos.x, avatarPos.y, ax, ay, bx, by)
            if (dist > maxDistMeters) return
        }
        val za = sampleHeight(ax, ay) + DEFAULT_BAN_LINE_GROUND_OFFSET_METERS
        val zb = sampleHeight(bx, by) + DEFAULT_BAN_LINE_GROUND_OFFSET_METERS
        builder.addQuad(
            ax, ay, za,
            bx, by, zb,
            bx, by, zb + DEFAULT_BAN_LINE_HEIGHT_METERS,
            ax, ay, za + DEFAULT_BAN_LINE_HEIGHT_METERS,
            nx = nx, ny = ny, nz = 0f,
        )
    }

    internal fun pointToSegmentDistance2D(
        px: Float,
        py: Float,
        ax: Float,
        ay: Float,
        bx: Float,
        by: Float,
    ): Float {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0f, 1f)
        val cx = ax + t * dx
        val cy = ay + t * dy
        return hypot(px - cx, py - cy)
    }

    private class QuadMeshBuilder(initialQuads: Int = 64) {
        private var positions = FloatArray(initialQuads * 4 * 3)
        private var normals = FloatArray(initialQuads * 4 * 3)
        private var uvs = FloatArray(initialQuads * 4 * 2)
        private var indices = IntArray(initialQuads * 6)
        private var vertexCount = 0
        private var indexCount = 0

        fun addQuad(
            x0: Float,
            y0: Float,
            z0: Float,
            x1: Float,
            y1: Float,
            z1: Float,
            x2: Float,
            y2: Float,
            z2: Float,
            x3: Float,
            y3: Float,
            z3: Float,
            nx: Float,
            ny: Float,
            nz: Float,
        ) {
            ensureCapacity(vertexCount + 4, indexCount + 6)
            val base = vertexCount
            putVertex(base, x0, y0, z0, nx, ny, nz, 0f, 0f)
            putVertex(base + 1, x1, y1, z1, nx, ny, nz, 1f, 0f)
            putVertex(base + 2, x2, y2, z2, nx, ny, nz, 1f, 1f)
            putVertex(base + 3, x3, y3, z3, nx, ny, nz, 0f, 1f)
            vertexCount += 4

            indices[indexCount++] = base
            indices[indexCount++] = base + 1
            indices[indexCount++] = base + 2
            indices[indexCount++] = base
            indices[indexCount++] = base + 2
            indices[indexCount++] = base + 3
        }

        private fun putVertex(
            idx: Int,
            x: Float,
            y: Float,
            z: Float,
            nx: Float,
            ny: Float,
            nz: Float,
            u: Float,
            v: Float,
        ) {
            val p = idx * 3
            positions[p] = x
            positions[p + 1] = y
            positions[p + 2] = z
            normals[p] = nx
            normals[p + 1] = ny
            normals[p + 2] = nz
            val t = idx * 2
            uvs[t] = u
            uvs[t + 1] = v
        }

        private fun ensureCapacity(reqVerts: Int, reqIndices: Int) {
            if (reqVerts * 3 > positions.size) {
                val nextVerts = maxOf(reqVerts, (positions.size / 3) * 2)
                positions = positions.copyOf(nextVerts * 3)
                normals = normals.copyOf(nextVerts * 3)
                uvs = uvs.copyOf(nextVerts * 2)
            }
            if (reqIndices > indices.size) {
                indices = indices.copyOf(maxOf(reqIndices, indices.size * 2))
            }
        }

        fun buildFace(faceIndex: Int): MeshFace? {
            if (vertexCount == 0 || indexCount == 0) return null
            return MeshFace(
                faceIndex = faceIndex,
                positions = positions.copyOf(vertexCount * 3),
                normals = normals.copyOf(vertexCount * 3),
                uvs = uvs.copyOf(vertexCount * 2),
                indices = indices.copyOf(indexCount),
            )
        }
    }
}
