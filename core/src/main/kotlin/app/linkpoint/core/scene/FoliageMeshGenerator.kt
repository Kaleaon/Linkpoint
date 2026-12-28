package app.linkpoint.core.scene

import app.linkpoint.core.terrain.Heightmap
import app.linkpoint.core.terrain.HeightmapSnapshot
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/** Silhouette archetype for procedural system tree generation. */
enum class FoliageCanopyStyle {
    /** Conical tiered evergreen silhouette (Pine, Cypress). */
    CONIFER,

    /** Broad spreading deciduous crown (Oak, Dogwood, Plumeria, Eucalyptus, Aspen). */
    DECIDUOUS,

    /** Tall slender trunk topped with radiating arching fronds (Palm). */
    PALM,

    /** Low multi-stemmed rounded shrub (Tropical Bush, Fern). */
    BUSH,

    /** Tall vertical aquatic ribbons or dune grass blades (Eelgrass, Kelp, Sea Sword, Beach Grass). */
    AQUATIC,
}

/** Deterministic morphological and appearance specification for a Second Life system tree species. */
data class TreeSpeciesSpec(
    val speciesId: Int,
    val name: String,
    val canopyStyle: FoliageCanopyStyle,
    /** Base trunk radius in unit local space (`[-0.5, +0.5]`). */
    val trunkBaseRadius: Float,
    /** Top trunk radius in unit local space. */
    val trunkTopRadius: Float,
    /** Fraction of unit height occupied by the main trunk (`0..1`). */
    val trunkHeightFraction: Float,
    /** Maximum procedural branch depth at highest LOD tier (`0..2`). */
    val maxBranchDepth: Int,
    /** Horizontal reach of branches in unit local space (`0..0.48`). */
    val branchSpread: Float,
    /** Normalized height fraction where canopy cards begin (`0..1`). */
    val canopyStartFraction: Float,
    /** Horizontal radius of the canopy in unit local space (`0.12..0.48`). */
    val canopySpread: Float,
    /** Target crossed-card count at highest detail tier. */
    val highDetailCards: Int,
    /** Default bark tint RGBA (`0..1`) when the simulator omits a custom texture/color. */
    val trunkColor: FloatArray,
    /** Default foliage tint RGBA (`0..1`) when the simulator omits a custom texture/color. */
    val foliageColor: FloatArray,
)

/** Deterministic morphological and appearance specification for a Second Life system grass species. */
data class GrassSpeciesSpec(
    val speciesId: Int,
    val name: String,
    /** Fraction of unit height reached by individual grass blades (`0.3..1.0`). */
    val bladeHeightFraction: Float,
    /** Width of each crossed blade card in unit local space (`0.08..0.42`). */
    val bladeWidth: Float,
    /** Target number of crossed blade clusters at highest detail tier. */
    val highDetailClusters: Int,
    /** Default grass tint RGBA (`0..1`) when the simulator omits a custom texture/color. */
    val grassColor: FloatArray,
)

/**
 * Pure-Kotlin procedural geometry generator and species catalog for Second Life system trees
 * (`PCode.TREE`, `PCode.NEW_TREE`) and grass patches (`PCode.GRASS`).
 *
 * Geometry is generated in unit local space (`[-0.5, +0.5]` along X, Y, Z) so identical tree
 * species and detail tiers share cached CPU/GPU buffers across both Filament and OpenGL ES and
 * qualify for Filament static hardware instancing. Foliage cards emit paired opposing triangles
 * so crossed cards are visible from every camera angle and render through alpha masking rather
 * than alpha blending.
 */
object FoliageMeshGenerator {
    const val FACE_TRUNK: Int = 0
    const val FACE_FOLIAGE: Int = 1
    const val FACE_GRASS: Int = 0

    const val TREE_FACE_COUNT: Int = 2
    const val GRASS_FACE_COUNT: Int = 1

    const val DEFAULT_TREE_SPECIES_ID: Int = 0
    const val DEFAULT_GRASS_SPECIES_ID: Int = 0

    /** Alpha cutout threshold for foliage cards and grass blades (matches `prim_lit_mask`). */
    const val FOLIAGE_ALPHA_CUTOFF: Float = 0.5f

    /** Strict per-LOD vertex caps (`0 = lowest`, `3 = highest`) to bound GPU memory in dense forests. */
    val MAX_VERTICES_BY_TIER: IntArray = intArrayOf(64, 160, 320, 512)

    /** Strict per-LOD triangle caps (`0 = lowest`, `3 = highest`). */
    val MAX_TRIANGLES_BY_TIER: IntArray = intArrayOf(48, 128, 256, 420)

    internal const val MAX_LOCAL_TERRAIN_Z_OFFSET = 4.0f
    private const val MIN_SCALE_EPS = 1e-4f
    private const val TWO_PI = (PI * 2.0).toFloat()

    /** Standard Second Life `trees.xml` / `LLTreeSpecies` catalog (`0..20`). */
    val TREE_SPECIES_CATALOG: Map<Int, TreeSpeciesSpec> = listOf(
        TreeSpeciesSpec(
            speciesId = 0, name = "Pine 1", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.075f, trunkTopRadius = 0.015f, trunkHeightFraction = 0.88f,
            maxBranchDepth = 1, branchSpread = 0.24f, canopyStartFraction = 0.22f,
            canopySpread = 0.42f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.36f, 0.25f, 0.16f, 1f),
            foliageColor = floatArrayOf(0.18f, 0.36f, 0.20f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 1, name = "Oak", canopyStyle = FoliageCanopyStyle.DECIDUOUS,
            trunkBaseRadius = 0.11f, trunkTopRadius = 0.035f, trunkHeightFraction = 0.62f,
            maxBranchDepth = 2, branchSpread = 0.34f, canopyStartFraction = 0.42f,
            canopySpread = 0.48f, highDetailCards = 16,
            trunkColor = floatArrayOf(0.38f, 0.28f, 0.19f, 1f),
            foliageColor = floatArrayOf(0.24f, 0.46f, 0.20f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 2, name = "Tropical Bush 1", canopyStyle = FoliageCanopyStyle.BUSH,
            trunkBaseRadius = 0.06f, trunkTopRadius = 0.02f, trunkHeightFraction = 0.40f,
            maxBranchDepth = 1, branchSpread = 0.28f, canopyStartFraction = 0.12f,
            canopySpread = 0.46f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.35f, 0.26f, 0.17f, 1f),
            foliageColor = floatArrayOf(0.20f, 0.50f, 0.22f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 3, name = "Palm 1", canopyStyle = FoliageCanopyStyle.PALM,
            trunkBaseRadius = 0.065f, trunkTopRadius = 0.032f, trunkHeightFraction = 0.84f,
            maxBranchDepth = 0, branchSpread = 0.10f, canopyStartFraction = 0.78f,
            canopySpread = 0.46f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.47f, 0.37f, 0.26f, 1f),
            foliageColor = floatArrayOf(0.26f, 0.52f, 0.21f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 4, name = "Dogwood", canopyStyle = FoliageCanopyStyle.DECIDUOUS,
            trunkBaseRadius = 0.08f, trunkTopRadius = 0.025f, trunkHeightFraction = 0.58f,
            maxBranchDepth = 2, branchSpread = 0.30f, canopyStartFraction = 0.38f,
            canopySpread = 0.44f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.42f, 0.34f, 0.27f, 1f),
            foliageColor = floatArrayOf(0.76f, 0.82f, 0.72f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 5, name = "Tropical Bush 2", canopyStyle = FoliageCanopyStyle.BUSH,
            trunkBaseRadius = 0.055f, trunkTopRadius = 0.02f, trunkHeightFraction = 0.36f,
            maxBranchDepth = 1, branchSpread = 0.30f, canopyStartFraction = 0.10f,
            canopySpread = 0.48f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.34f, 0.25f, 0.16f, 1f),
            foliageColor = floatArrayOf(0.18f, 0.47f, 0.24f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 6, name = "Palm 2", canopyStyle = FoliageCanopyStyle.PALM,
            trunkBaseRadius = 0.058f, trunkTopRadius = 0.028f, trunkHeightFraction = 0.88f,
            maxBranchDepth = 0, branchSpread = 0.10f, canopyStartFraction = 0.80f,
            canopySpread = 0.48f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.50f, 0.40f, 0.29f, 1f),
            foliageColor = floatArrayOf(0.24f, 0.49f, 0.20f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 7, name = "Cypress 1", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.065f, trunkTopRadius = 0.014f, trunkHeightFraction = 0.92f,
            maxBranchDepth = 1, branchSpread = 0.14f, canopyStartFraction = 0.16f,
            canopySpread = 0.26f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.34f, 0.24f, 0.16f, 1f),
            foliageColor = floatArrayOf(0.16f, 0.34f, 0.19f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 8, name = "Cypress 2", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.07f, trunkTopRadius = 0.016f, trunkHeightFraction = 0.90f,
            maxBranchDepth = 1, branchSpread = 0.17f, canopyStartFraction = 0.18f,
            canopySpread = 0.31f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.36f, 0.26f, 0.17f, 1f),
            foliageColor = floatArrayOf(0.19f, 0.38f, 0.21f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 9, name = "Pine 2", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.085f, trunkTopRadius = 0.018f, trunkHeightFraction = 0.86f,
            maxBranchDepth = 1, branchSpread = 0.28f, canopyStartFraction = 0.20f,
            canopySpread = 0.45f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.38f, 0.26f, 0.16f, 1f),
            foliageColor = floatArrayOf(0.16f, 0.33f, 0.18f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 10, name = "Plumeria", canopyStyle = FoliageCanopyStyle.DECIDUOUS,
            trunkBaseRadius = 0.075f, trunkTopRadius = 0.028f, trunkHeightFraction = 0.52f,
            maxBranchDepth = 2, branchSpread = 0.32f, canopyStartFraction = 0.36f,
            canopySpread = 0.45f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.46f, 0.39f, 0.31f, 1f),
            foliageColor = floatArrayOf(0.32f, 0.54f, 0.26f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 11, name = "Winter Pine 1", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.075f, trunkTopRadius = 0.015f, trunkHeightFraction = 0.88f,
            maxBranchDepth = 1, branchSpread = 0.24f, canopyStartFraction = 0.22f,
            canopySpread = 0.42f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.34f, 0.26f, 0.20f, 1f),
            foliageColor = floatArrayOf(0.58f, 0.68f, 0.64f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 12, name = "Winter Aspen", canopyStyle = FoliageCanopyStyle.DECIDUOUS,
            trunkBaseRadius = 0.072f, trunkTopRadius = 0.022f, trunkHeightFraction = 0.76f,
            maxBranchDepth = 2, branchSpread = 0.26f, canopyStartFraction = 0.44f,
            canopySpread = 0.38f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.76f, 0.74f, 0.70f, 1f),
            foliageColor = floatArrayOf(0.72f, 0.76f, 0.74f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 13, name = "Winter Pine 2", canopyStyle = FoliageCanopyStyle.CONIFER,
            trunkBaseRadius = 0.085f, trunkTopRadius = 0.018f, trunkHeightFraction = 0.86f,
            maxBranchDepth = 1, branchSpread = 0.28f, canopyStartFraction = 0.20f,
            canopySpread = 0.45f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.35f, 0.27f, 0.21f, 1f),
            foliageColor = floatArrayOf(0.62f, 0.72f, 0.68f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 14, name = "Eucalyptus", canopyStyle = FoliageCanopyStyle.DECIDUOUS,
            trunkBaseRadius = 0.082f, trunkTopRadius = 0.026f, trunkHeightFraction = 0.72f,
            maxBranchDepth = 2, branchSpread = 0.30f, canopyStartFraction = 0.40f,
            canopySpread = 0.44f, highDetailCards = 14,
            trunkColor = floatArrayOf(0.56f, 0.50f, 0.42f, 1f),
            foliageColor = floatArrayOf(0.34f, 0.49f, 0.39f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 15, name = "Fern", canopyStyle = FoliageCanopyStyle.BUSH,
            trunkBaseRadius = 0.035f, trunkTopRadius = 0.015f, trunkHeightFraction = 0.22f,
            maxBranchDepth = 0, branchSpread = 0.12f, canopyStartFraction = 0.05f,
            canopySpread = 0.48f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.28f, 0.24f, 0.14f, 1f),
            foliageColor = floatArrayOf(0.22f, 0.48f, 0.18f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 16, name = "Eelgrass", canopyStyle = FoliageCanopyStyle.AQUATIC,
            trunkBaseRadius = 0.025f, trunkTopRadius = 0.010f, trunkHeightFraction = 0.20f,
            maxBranchDepth = 0, branchSpread = 0.08f, canopyStartFraction = 0.0f,
            canopySpread = 0.36f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.20f, 0.34f, 0.18f, 1f),
            foliageColor = floatArrayOf(0.18f, 0.42f, 0.24f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 17, name = "Sea Sword", canopyStyle = FoliageCanopyStyle.AQUATIC,
            trunkBaseRadius = 0.030f, trunkTopRadius = 0.012f, trunkHeightFraction = 0.22f,
            maxBranchDepth = 0, branchSpread = 0.10f, canopyStartFraction = 0.0f,
            canopySpread = 0.40f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.18f, 0.32f, 0.18f, 1f),
            foliageColor = floatArrayOf(0.16f, 0.44f, 0.28f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 18, name = "Kelp 1", canopyStyle = FoliageCanopyStyle.AQUATIC,
            trunkBaseRadius = 0.028f, trunkTopRadius = 0.012f, trunkHeightFraction = 0.35f,
            maxBranchDepth = 0, branchSpread = 0.08f, canopyStartFraction = 0.0f,
            canopySpread = 0.34f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.25f, 0.30f, 0.14f, 1f),
            foliageColor = floatArrayOf(0.28f, 0.38f, 0.16f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 19, name = "Beach Grass 1", canopyStyle = FoliageCanopyStyle.AQUATIC,
            trunkBaseRadius = 0.025f, trunkTopRadius = 0.010f, trunkHeightFraction = 0.16f,
            maxBranchDepth = 0, branchSpread = 0.08f, canopyStartFraction = 0.0f,
            canopySpread = 0.42f, highDetailCards = 10,
            trunkColor = floatArrayOf(0.45f, 0.42f, 0.24f, 1f),
            foliageColor = floatArrayOf(0.50f, 0.54f, 0.28f, 1f),
        ),
        TreeSpeciesSpec(
            speciesId = 20, name = "Kelp 2", canopyStyle = FoliageCanopyStyle.AQUATIC,
            trunkBaseRadius = 0.030f, trunkTopRadius = 0.014f, trunkHeightFraction = 0.38f,
            maxBranchDepth = 0, branchSpread = 0.10f, canopyStartFraction = 0.0f,
            canopySpread = 0.38f, highDetailCards = 12,
            trunkColor = floatArrayOf(0.24f, 0.29f, 0.14f, 1f),
            foliageColor = floatArrayOf(0.26f, 0.36f, 0.15f, 1f),
        ),
    ).associateBy { it.speciesId }

    /** Standard Second Life `grass.xml` catalog (`0..5`). */
    val GRASS_SPECIES_CATALOG: Map<Int, GrassSpeciesSpec> = listOf(
        GrassSpeciesSpec(
            speciesId = 0,
            name = "Grass 0",
            bladeHeightFraction = 0.72f,
            bladeWidth = 0.26f,
            highDetailClusters = 9,
            grassColor = floatArrayOf(0.28f, 0.48f, 0.19f, 1f),
        ),
        GrassSpeciesSpec(
            speciesId = 1,
            name = "Grass 1",
            bladeHeightFraction = 0.80f,
            bladeWidth = 0.28f,
            highDetailClusters = 10,
            grassColor = floatArrayOf(0.32f, 0.52f, 0.21f, 1f),
        ),
        GrassSpeciesSpec(
            speciesId = 2,
            name = "Grass 2",
            bladeHeightFraction = 0.92f,
            bladeWidth = 0.25f,
            highDetailClusters = 10,
            grassColor = floatArrayOf(0.36f, 0.50f, 0.22f, 1f),
        ),
        GrassSpeciesSpec(
            speciesId = 3,
            name = "Grass 3",
            bladeHeightFraction = 0.86f,
            bladeWidth = 0.27f,
            highDetailClusters = 9,
            grassColor = floatArrayOf(0.46f, 0.49f, 0.23f, 1f),
        ),
        GrassSpeciesSpec(
            speciesId = 4,
            name = "Grass 4",
            bladeHeightFraction = 0.96f,
            bladeWidth = 0.28f,
            highDetailClusters = 11,
            grassColor = floatArrayOf(0.25f, 0.46f, 0.18f, 1f),
        ),
        GrassSpeciesSpec(
            speciesId = 5,
            name = "Undergrowth 1",
            bladeHeightFraction = 0.88f,
            bladeWidth = 0.34f,
            highDetailClusters = 10,
            grassColor = floatArrayOf(0.22f, 0.41f, 0.17f, 1f),
        ),
    ).associateBy { it.speciesId }

    /** Resolve a tree species specification, safely falling back to [DEFAULT_TREE_SPECIES_ID] for unknown IDs. */
    fun treeSpecies(speciesId: Int?): TreeSpeciesSpec = speciesId?.let { TREE_SPECIES_CATALOG[it] } ?: TREE_SPECIES_CATALOG.getValue(DEFAULT_TREE_SPECIES_ID)

    /** Resolve a grass species specification, safely falling back to [DEFAULT_GRASS_SPECIES_ID] for unknown IDs. */
    fun grassSpecies(speciesId: Int?): GrassSpeciesSpec = speciesId?.let { GRASS_SPECIES_CATALOG[it] } ?: GRASS_SPECIES_CATALOG.getValue(DEFAULT_GRASS_SPECIES_ID)

    /** Normalize a wire species byte for cache keys so unknown IDs collapse onto the shared fallback mesh. */
    fun normalizedSpeciesId(pcode: Int, speciesId: Int?): Int = when {
        PCode.isTree(pcode) -> treeSpecies(speciesId).speciesId
        PCode.isGrass(pcode) -> grassSpecies(speciesId).speciesId
        else -> 0
    }

    /** True when [faceIndex] on a foliage object represents alpha-masked foliage cards or grass blades. */
    fun isFoliageCardFace(pcode: Int, faceIndex: Int): Boolean = when {
        PCode.isTree(pcode) -> faceIndex == FACE_FOLIAGE
        PCode.isGrass(pcode) -> faceIndex == FACE_GRASS
        else -> false
    }

    /**
     * Resolve effective [FaceAppearance] for a foliage face, honoring any explicit non-blank texture
     * or tint sent on [obj.textures] and otherwise supplying the species default tint.
     */
    fun defaultFaceAppearance(obj: SimObject, faceIndex: Int): FaceAppearance {
        val existing = obj.textures?.face(faceIndex)
        if (existing != null && (existing.hasTexture || !isDefaultWhiteTint(existing.color))) {
            return existing
        }
        val color = when {
            PCode.isTree(obj.pcode) -> {
                val spec = treeSpecies(obj.treeSpecies)
                if (faceIndex == FACE_TRUNK) spec.trunkColor.copyOf() else spec.foliageColor.copyOf()
            }

            PCode.isGrass(obj.pcode) -> grassSpecies(obj.treeSpecies).grassColor.copyOf()

            else -> floatArrayOf(1f, 1f, 1f, 1f)
        }
        return FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = color,
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        )
    }

    /**
     * Compute a cache key discriminator for terrain-conforming grass:
     * returns `0L` for trees or when [heightmap] is absent/unloaded at [obj]'s position (allowing
     * full cross-object geometry sharing), and a non-zero key incorporating `obj.localId`,
     * `heightmap.version`, `obj.position`, `obj.rotation`, and `obj.scale` when the grass patch
     * conforms to loaded terrain.
     */
    fun terrainConformanceKey(obj: SimObject, heightmap: Heightmap?): Long {
        if (!PCode.isGrass(obj.pcode) || heightmap == null) return 0L
        if (heightmap.at(obj.position.x, obj.position.y) == null) return 0L
        var key = mixTerrainKey(heightmap.version.toLong(), obj.localId)
        key = mixTerrainKey(key, normalizedFloatBits(obj.position.x))
        key = mixTerrainKey(key, normalizedFloatBits(obj.position.y))
        key = mixTerrainKey(key, normalizedFloatBits(obj.position.z))
        key = mixTerrainKey(key, normalizedFloatBits(obj.rotation.x))
        key = mixTerrainKey(key, normalizedFloatBits(obj.rotation.y))
        key = mixTerrainKey(key, normalizedFloatBits(obj.rotation.z))
        key = mixTerrainKey(key, normalizedFloatBits(obj.rotation.w))
        key = mixTerrainKey(key, normalizedFloatBits(obj.scale.x))
        key = mixTerrainKey(key, normalizedFloatBits(obj.scale.y))
        key = mixTerrainKey(key, normalizedFloatBits(obj.scale.z))
        return if (key == 0L) 1L else key
    }

    private fun normalizedFloatBits(value: Float): Long = (if (value == 0f) 0f else value).toBits().toLong() and 0xFFFF_FFFFL

    private fun mixTerrainKey(acc: Long, value: Long): Long {
        var h = acc xor value
        h *= 0x517cc1b727220a95L
        return h xor (h ushr 32)
    }

    /**
     * Generate procedural [MeshFace] geometry for a system tree or grass [SimObject].
     * Returns an empty list if [obj] is not a foliage `PCode`.
     */
    fun build(
        obj: SimObject,
        detailTier: Int = 3,
        heightmap: Heightmap? = null,
    ): List<MeshFace> = when {
        PCode.isTree(obj.pcode) -> buildTree(obj.treeSpecies, detailTier)
        PCode.isGrass(obj.pcode) -> buildGrass(obj, detailTier, heightmap)
        else -> emptyList()
    }

    /**
     * Generate multi-face procedural tree geometry (`FACE_TRUNK = 0`, `FACE_FOLIAGE = 1`) in unit
     * local space `[-0.5, +0.5]` within strict per-LOD vertex and triangle caps.
     */
    fun buildTree(speciesId: Int?, detailTier: Int = 3): List<MeshFace> {
        val tier = detailTier.coerceIn(0, 3)
        val spec = treeSpecies(speciesId)
        val maxVerts = MAX_VERTICES_BY_TIER[tier]
        val maxTris = MAX_TRIANGLES_BY_TIER[tier]

        val trunkBuilder = FaceBuilder(FACE_TRUNK)
        val foliageBuilder = FaceBuilder(FACE_FOLIAGE)
        val rng = DeterministicRng(spec.speciesId * 7919 + 104729)

        val trunkSides = when (tier) {
            0 -> 4
            1 -> 5
            2 -> 6
            else -> 8
        }
        val trunkRings = when (tier) {
            0 -> 2
            1 -> 3
            2 -> 4
            else -> 5
        }
        val trunkBaseZ = -0.5f
        val trunkTopZ = -0.5f + spec.trunkHeightFraction.coerceIn(0.15f, 0.96f)
        val palmLeanX = if (spec.canopyStyle == FoliageCanopyStyle.PALM) 0.08f else 0f

        addTaperedTube(
            builder = trunkBuilder,
            start = Vec3(0f, 0f, trunkBaseZ),
            end = Vec3(palmLeanX, 0f, trunkTopZ),
            baseRadius = spec.trunkBaseRadius,
            topRadius = spec.trunkTopRadius,
            sides = trunkSides,
            rings = trunkRings,
            curveAmount = if (spec.canopyStyle == FoliageCanopyStyle.PALM) 0.05f else 0f,
        )

        val branchDepth = min(
            spec.maxBranchDepth,
            when (tier) {
                0 -> 0
                1 -> 1
                2 -> 1
                else -> 2
            },
        )
        val primaryBranchCount = when {
            branchDepth <= 0 -> 0
            tier == 1 -> 3
            tier == 2 -> 4
            else -> 5
        }
        val branchTips = ArrayList<Vec3>(primaryBranchCount * 2 + 1)
        val branchSides = if (tier >= 3) 4 else 3

        for (b in 0 until primaryBranchCount) {
            val frac = if (primaryBranchCount == 1) 0.65f else 0.45f + 0.42f * (b.toFloat() / (primaryBranchCount - 1))
            val originZ = trunkBaseZ + (trunkTopZ - trunkBaseZ) * frac
            val angle = b * (TWO_PI / primaryBranchCount) + rng.nextFloat() * 0.45f
            val reach = spec.branchSpread * (1.0f - 0.25f * frac)
            val rise = when (spec.canopyStyle) {
                FoliageCanopyStyle.CONIFER -> -0.04f
                FoliageCanopyStyle.BUSH -> 0.14f
                else -> 0.16f + rng.nextFloat() * 0.08f
            }
            val start = Vec3(0f, 0f, originZ)
            val tip = Vec3(
                (cos(angle) * reach).coerceIn(-0.46f, 0.46f),
                (sin(angle) * reach).coerceIn(-0.46f, 0.46f),
                (originZ + rise).coerceIn(-0.45f, 0.46f),
            )
            val bRad = spec.trunkBaseRadius * (0.42f - 0.15f * frac).coerceAtLeast(0.012f)
            if (canFit(trunkBuilder, foliageBuilder, (branchSides + 1) * 2, branchSides * 2, maxVerts, maxTris)) {
                addTaperedTube(
                    builder = trunkBuilder,
                    start = start,
                    end = tip,
                    baseRadius = bRad,
                    topRadius = bRad * 0.35f,
                    sides = branchSides,
                    rings = 2,
                )
                branchTips += tip

                if (branchDepth >= 2) {
                    val subAngle = angle + (if (b % 2 == 0) 0.65f else -0.65f)
                    val subMid = Vec3(
                        (start.x + tip.x) * 0.55f,
                        (start.y + tip.y) * 0.55f,
                        (start.z + tip.z) * 0.55f,
                    )
                    val subTip = Vec3(
                        (subMid.x + cos(subAngle) * reach * 0.55f).coerceIn(-0.46f, 0.46f),
                        (subMid.y + sin(subAngle) * reach * 0.55f).coerceIn(-0.46f, 0.46f),
                        (subMid.z + 0.10f).coerceIn(-0.45f, 0.47f),
                    )
                    if (canFit(trunkBuilder, foliageBuilder, (branchSides + 1) * 2, branchSides * 2, maxVerts, maxTris)) {
                        addTaperedTube(
                            builder = trunkBuilder,
                            start = subMid,
                            end = subTip,
                            baseRadius = bRad * 0.55f,
                            topRadius = bRad * 0.22f,
                            sides = branchSides,
                            rings = 2,
                        )
                        branchTips += subTip
                    }
                }
            }
        }

        val targetCards = when (tier) {
            0 -> 2
            1 -> min(spec.highDetailCards, 4)
            2 -> min(spec.highDetailCards, 8)
            else -> spec.highDetailCards
        }
        val canopyBottomZ = -0.5f + spec.canopyStartFraction.coerceIn(0f, 0.85f)
        val canopyTopZ = 0.5f

        when (spec.canopyStyle) {
            FoliageCanopyStyle.CONIFER -> emitConiferCards(
                foliageBuilder, trunkBuilder, spec, targetCards, canopyBottomZ, canopyTopZ, rng, maxVerts, maxTris,
            )

            FoliageCanopyStyle.PALM -> emitPalmCards(
                foliageBuilder,
                trunkBuilder,
                spec,
                targetCards,
                Vec3(palmLeanX, 0f, trunkTopZ),
                maxVerts,
                maxTris,
            )

            FoliageCanopyStyle.BUSH -> emitBushCards(
                foliageBuilder, trunkBuilder, spec, targetCards, canopyBottomZ, canopyTopZ, rng, maxVerts, maxTris,
            )

            FoliageCanopyStyle.AQUATIC -> emitAquaticCards(
                foliageBuilder,
                trunkBuilder,
                spec,
                targetCards,
                rng,
                maxVerts,
                maxTris,
            )

            FoliageCanopyStyle.DECIDUOUS -> emitDeciduousCards(
                foliageBuilder, trunkBuilder, spec, targetCards, canopyBottomZ, canopyTopZ, branchTips, rng, maxVerts, maxTris,
            )
        }

        val faces = ArrayList<MeshFace>(2)
        if (trunkBuilder.indexCount > 0) faces += trunkBuilder.build()
        if (foliageBuilder.indexCount > 0) faces += foliageBuilder.build()
        return faces
    }

    /**
     * Generate crossed double-sided grass blade clusters on [FACE_GRASS] (`0`).
     * When [heightmap] is loaded at a cluster's world `(wx, wy)`, the cluster's base conforms to the
     * terrain surface; otherwise it rests cleanly on the object's local plane (`z = -0.5f`).
     */
    fun buildGrass(
        obj: SimObject,
        detailTier: Int = 3,
        heightmap: Heightmap? = null,
    ): List<MeshFace> = buildGrassInternal(
        speciesId = obj.treeSpecies,
        position = obj.position,
        rotation = obj.rotation,
        scale = obj.scale,
        detailTier = detailTier,
        sampleHeight = if (heightmap != null) { x, y -> heightmap.at(x, y) } else null,
    )

    /**
     * Generate grass geometry from immutable object transform and [HeightmapSnapshot] data so
     * background tessellation workers never read mutable [SimObject] or [Heightmap] state.
     */
    fun buildGrassFromSnapshot(
        speciesId: Int?,
        position: Vec3,
        rotation: Quat,
        scale: Vec3,
        detailTier: Int = 3,
        heightmapSnapshot: HeightmapSnapshot? = null,
    ): List<MeshFace> = buildGrassInternal(
        speciesId = speciesId,
        position = position,
        rotation = rotation,
        scale = scale,
        detailTier = detailTier,
        sampleHeight = if (heightmapSnapshot != null) { x, y -> heightmapSnapshot.at(x, y) } else null,
    )

    private fun buildGrassInternal(
        speciesId: Int?,
        position: Vec3,
        rotation: Quat,
        scale: Vec3,
        detailTier: Int,
        sampleHeight: ((Float, Float) -> Float?)?,
    ): List<MeshFace> {
        val tier = detailTier.coerceIn(0, 3)
        val spec = grassSpecies(speciesId)
        val maxVerts = MAX_VERTICES_BY_TIER[tier]
        val maxTris = MAX_TRIANGLES_BY_TIER[tier]

        val clusterCount = when (tier) {
            0 -> 2
            1 -> min(spec.highDetailClusters, 4)
            2 -> min(spec.highDetailClusters, 7)
            else -> spec.highDetailClusters
        }
        val builder = FaceBuilder(FACE_GRASS)
        val rng = DeterministicRng(spec.speciesId * 3571 + 29173)
        val scaleX = abs(scale.x).coerceAtLeast(MIN_SCALE_EPS)
        val scaleY = abs(scale.y).coerceAtLeast(MIN_SCALE_EPS)
        val scaleZ = abs(scale.z).coerceAtLeast(MIN_SCALE_EPS)

        for (i in 0 until clusterCount) {
            // 2 crossed double-sided cards per cluster = 16 verts, 8 tris.
            if (builder.vertexCount + 16 > maxVerts || builder.triangleCount + 8 > maxTris) break
            val (lx, ly) = if (i == 0) {
                0f to 0f
            } else {
                val angle = i * 2.3999632f + rng.nextFloat() * 0.35f
                val dist = (0.14f + 0.30f * sqrt(i.toFloat() / clusterCount.toFloat())).coerceAtMost(0.42f)
                (cos(angle) * dist) to (sin(angle) * dist)
            }
            val baseZ = computeGrassLocalBaseZ(position, rotation, lx, ly, scaleX, scaleY, scaleZ, sampleHeight)
            val bladeHeight = spec.bladeHeightFraction * (0.80f + rng.nextFloat() * 0.32f)
            val halfW = (spec.bladeWidth * (0.85f + rng.nextFloat() * 0.30f) * 0.5f).coerceIn(0.04f, 0.24f)
            val yaw = rng.nextFloat() * PI.toFloat()

            // Two crossed vertical cards at 90 degrees around Z.
            addDoubleSidedCard(
                builder = builder,
                center = Vec3(lx, ly, baseZ + bladeHeight * 0.5f),
                right = Vec3(cos(yaw) * halfW, sin(yaw) * halfW, 0f),
                up = Vec3(0f, 0f, bladeHeight * 0.5f),
            )
            val yaw2 = yaw + (PI * 0.5).toFloat()
            addDoubleSidedCard(
                builder = builder,
                center = Vec3(lx, ly, baseZ + bladeHeight * 0.5f),
                right = Vec3(cos(yaw2) * halfW, sin(yaw2) * halfW, 0f),
                up = Vec3(0f, 0f, bladeHeight * 0.5f),
            )
        }
        return if (builder.indexCount > 0) listOf(builder.build()) else emptyList()
    }

    private fun computeGrassLocalBaseZ(
        position: Vec3,
        rotation: Quat,
        localX: Float,
        localY: Float,
        scaleX: Float,
        scaleY: Float,
        scaleZ: Float,
        sampleHeight: ((Float, Float) -> Float?)?,
    ): Float {
        if (sampleHeight == null) return -0.5f
        val localOffset = Vec3(localX * scaleX, localY * scaleY, 0f)
        val worldOffset = rotation.rotate(localOffset)
        val wx = position.x + worldOffset.x
        val wy = position.y + worldOffset.y
        val terrainZ = sampleBilinearTerrainHeight(sampleHeight, wx, wy) ?: return -0.5f
        val localDeltaZ = ((terrainZ - position.z) / scaleZ).coerceIn(-MAX_LOCAL_TERRAIN_Z_OFFSET, MAX_LOCAL_TERRAIN_Z_OFFSET)
        return localDeltaZ.takeIf { it.isFinite() } ?: -0.5f
    }

    private fun sampleBilinearTerrainHeight(sampleHeight: (Float, Float) -> Float?, x: Float, y: Float): Float? {
        val x0 = floor(x).toInt().coerceIn(0, Heightmap.SIZE - 1)
        val y0 = floor(y).toInt().coerceIn(0, Heightmap.SIZE - 1)
        val x1 = (x0 + 1).coerceAtMost(Heightmap.SIZE - 1)
        val y1 = (y0 + 1).coerceAtMost(Heightmap.SIZE - 1)
        val h00 = sampleHeight(x0.toFloat(), y0.toFloat()) ?: return null
        val h10 = sampleHeight(x1.toFloat(), y0.toFloat()) ?: h00
        val h01 = sampleHeight(x0.toFloat(), y1.toFloat()) ?: h00
        val h11 = sampleHeight(x1.toFloat(), y1.toFloat()) ?: h00
        val fx = (x - x0).coerceIn(0f, 1f)
        val fy = (y - y0).coerceIn(0f, 1f)
        val h0 = h00 + (h10 - h00) * fx
        val h1 = h01 + (h11 - h01) * fx
        return h0 + (h1 - h0) * fy
    }

    private fun emitConiferCards(
        foliage: FaceBuilder,
        trunk: FaceBuilder,
        spec: TreeSpeciesSpec,
        targetCards: Int,
        canopyBottomZ: Float,
        canopyTopZ: Float,
        rng: DeterministicRng,
        maxVerts: Int,
        maxTris: Int,
    ) {
        val layers = max(1, targetCards / 2)
        for (layer in 0 until layers) {
            val t = if (layers == 1) 0.5f else layer.toFloat() / (layers - 1)
            val z = canopyBottomZ + (canopyTopZ - canopyBottomZ) * (0.12f + 0.80f * t)
            val layerRadius = (spec.canopySpread * (1.0f - 0.72f * t)).coerceAtLeast(0.10f)
            val cardHalfH = ((canopyTopZ - canopyBottomZ) / (layers + 1) * 0.85f).coerceIn(0.08f, 0.34f)
            val baseYaw = layer * 1.1f + rng.nextFloat() * 0.3f
            for (c in 0 until 2) {
                if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
                val yaw = baseYaw + c * (PI * 0.5).toFloat()
                addDoubleSidedCard(
                    builder = foliage,
                    center = Vec3(0f, 0f, z.coerceIn(-0.42f, 0.44f)),
                    right = Vec3(cos(yaw) * layerRadius, sin(yaw) * layerRadius, 0f),
                    up = Vec3(0f, 0f, cardHalfH),
                )
            }
        }
    }

    private fun emitPalmCards(
        foliage: FaceBuilder,
        trunk: FaceBuilder,
        spec: TreeSpeciesSpec,
        targetCards: Int,
        crownCenter: Vec3,
        maxVerts: Int,
        maxTris: Int,
    ) {
        val fronds = max(2, targetCards)
        for (i in 0 until fronds) {
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val angle = i * (TWO_PI / fronds)
            val droop = if (i % 2 == 0) -0.05f else 0.04f
            val length = spec.canopySpread * 0.92f
            val center = Vec3(
                (crownCenter.x + cos(angle) * length * 0.5f).coerceIn(-0.45f, 0.45f),
                (crownCenter.y + sin(angle) * length * 0.5f).coerceIn(-0.45f, 0.45f),
                (crownCenter.z + droop).coerceIn(-0.42f, 0.46f),
            )
            val radial = Vec3(cos(angle) * (length * 0.5f), sin(angle) * (length * 0.5f), droop * 0.5f)
            val tangent = Vec3(-sin(angle) * 0.11f, cos(angle) * 0.11f, 0.06f)
            addDoubleSidedCard(builder = foliage, center = center, right = radial, up = tangent)
        }
    }

    private fun emitBushCards(
        foliage: FaceBuilder,
        trunk: FaceBuilder,
        spec: TreeSpeciesSpec,
        targetCards: Int,
        canopyBottomZ: Float,
        canopyTopZ: Float,
        rng: DeterministicRng,
        maxVerts: Int,
        maxTris: Int,
    ) {
        val centerZ = (canopyBottomZ + canopyTopZ) * 0.5f
        val halfH = ((canopyTopZ - canopyBottomZ) * 0.46f).coerceIn(0.12f, 0.44f)
        for (i in 0 until max(2, targetCards)) {
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val angle = i * 2.3999632f + rng.nextFloat() * 0.3f
            val offsetDist = if (i < 2) 0f else spec.canopySpread * 0.34f * rng.nextFloat()
            val cardW = spec.canopySpread * (if (i < 2) 0.92f else 0.58f)
            val cardH = halfH * (if (i < 2) 0.95f else 0.68f + rng.nextFloat() * 0.25f)
            val yaw = angle + (PI * 0.25).toFloat()
            addDoubleSidedCard(
                builder = foliage,
                center = Vec3(
                    (cos(angle) * offsetDist).coerceIn(-0.36f, 0.36f),
                    (sin(angle) * offsetDist).coerceIn(-0.36f, 0.36f),
                    (centerZ + (rng.nextFloat() - 0.5f) * 0.14f).coerceIn(-0.38f, 0.42f),
                ),
                right = Vec3(cos(yaw) * cardW, sin(yaw) * cardW, 0f),
                up = Vec3(0f, 0f, cardH),
            )
        }
    }

    private fun emitAquaticCards(
        foliage: FaceBuilder,
        trunk: FaceBuilder,
        spec: TreeSpeciesSpec,
        targetCards: Int,
        rng: DeterministicRng,
        maxVerts: Int,
        maxTris: Int,
    ) {
        for (i in 0 until max(2, targetCards)) {
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val angle = i * (PI.toFloat() / max(2, targetCards)) + rng.nextFloat() * 0.2f
            val offsetR = if (i < 2) 0f else spec.canopySpread * 0.36f * rng.nextFloat()
            val halfW = spec.canopySpread * (0.45f + 0.25f * rng.nextFloat())
            val halfH = 0.42f + 0.06f * rng.nextFloat()
            addDoubleSidedCard(
                builder = foliage,
                center = Vec3(
                    (cos(angle * 2f) * offsetR).coerceIn(-0.34f, 0.34f),
                    (sin(angle * 2f) * offsetR).coerceIn(-0.34f, 0.34f),
                    -0.5f + halfH,
                ),
                right = Vec3(cos(angle) * halfW, sin(angle) * halfW, 0f),
                up = Vec3(0f, 0f, halfH),
            )
        }
    }

    private fun emitDeciduousCards(
        foliage: FaceBuilder,
        trunk: FaceBuilder,
        spec: TreeSpeciesSpec,
        targetCards: Int,
        canopyBottomZ: Float,
        canopyTopZ: Float,
        branchTips: List<Vec3>,
        rng: DeterministicRng,
        maxVerts: Int,
        maxTris: Int,
    ) {
        val crownCenterZ = (canopyBottomZ + canopyTopZ) * 0.52f
        val crownHalfH = ((canopyTopZ - canopyBottomZ) * 0.48f).coerceIn(0.14f, 0.34f)
        var emitted = 0

        // Core crossed crown cards so every LOD tier has a recognizable silhouette from all angles.
        for (i in 0 until min(2, targetCards)) {
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val yaw = i * (PI * 0.5).toFloat()
            addDoubleSidedCard(
                builder = foliage,
                center = Vec3(0f, 0f, crownCenterZ.coerceIn(-0.35f, 0.40f)),
                right = Vec3(cos(yaw) * spec.canopySpread * 0.85f, sin(yaw) * spec.canopySpread * 0.85f, 0f),
                up = Vec3(0f, 0f, crownHalfH),
            )
            emitted++
        }

        // Branch-tip foliage clusters for fuller medium/high LOD silhouettes.
        for (tip in branchTips) {
            if (emitted >= targetCards) return
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val yaw = rng.nextFloat() * PI.toFloat()
            val cardW = spec.canopySpread * 0.48f
            val cardH = crownHalfH * 0.65f
            addDoubleSidedCard(
                builder = foliage,
                center = Vec3(
                    tip.x.coerceIn(-0.36f, 0.36f),
                    tip.y.coerceIn(-0.36f, 0.36f),
                    (tip.z + 0.04f).coerceIn(-0.30f, 0.42f),
                ),
                right = Vec3(cos(yaw) * cardW, sin(yaw) * cardW, 0f),
                up = Vec3(0f, 0f, cardH),
            )
            emitted++
        }

        // Fill remaining budget with golden-angle crown cards.
        while (emitted < targetCards) {
            if (!canFit(trunk, foliage, 8, 4, maxVerts, maxTris)) return
            val angle = emitted * 2.3999632f + rng.nextFloat() * 0.35f
            val radialDist = spec.canopySpread * (0.22f + 0.34f * rng.nextFloat())
            val z = canopyBottomZ + (canopyTopZ - canopyBottomZ) * (0.24f + 0.60f * rng.nextFloat())
            val cardW = spec.canopySpread * (0.42f + 0.20f * rng.nextFloat())
            val cardH = crownHalfH * (0.55f + 0.25f * rng.nextFloat())
            val yaw = angle + (PI * 0.35).toFloat()
            addDoubleSidedCard(
                builder = foliage,
                center = Vec3(
                    (cos(angle) * radialDist).coerceIn(-0.38f, 0.38f),
                    (sin(angle) * radialDist).coerceIn(-0.38f, 0.38f),
                    z.coerceIn(-0.32f, 0.43f),
                ),
                right = Vec3(cos(yaw) * cardW, sin(yaw) * cardW, 0f),
                up = Vec3(0f, 0f, cardH),
            )
            emitted++
        }
    }

    private fun canFit(
        trunk: FaceBuilder,
        foliage: FaceBuilder,
        addVerts: Int,
        addTris: Int,
        maxVerts: Int,
        maxTris: Int,
    ): Boolean = trunk.vertexCount + foliage.vertexCount + addVerts <= maxVerts &&
        trunk.triangleCount + foliage.triangleCount + addTris <= maxTris

    private fun addTaperedTube(
        builder: FaceBuilder,
        start: Vec3,
        end: Vec3,
        baseRadius: Float,
        topRadius: Float,
        sides: Int,
        rings: Int,
        curveAmount: Float = 0f,
    ) {
        val axis = end - start
        val axisLen = axis.length()
        if (axisLen < 1e-5f) return
        val dir = Vec3(axis.x / axisLen, axis.y / axisLen, axis.z / axisLen)
        val ref = if (abs(dir.z) < 0.92f) Vec3(0f, 0f, 1f) else Vec3(1f, 0f, 0f)
        val tangent = dir.cross(ref).normalized(1e-6f, Vec3(1f, 0f, 0f))
        val bitangent = dir.cross(tangent).normalized(1e-6f, Vec3(0f, 1f, 0f))

        val ringStride = sides + 1
        val baseVertex = builder.vertexCount

        for (r in 0 until rings) {
            val v = if (rings <= 1) 0f else r.toFloat() / (rings - 1)
            val rad = baseRadius + (topRadius - baseRadius) * v
            val curve = sin(v * PI.toFloat()) * curveAmount
            val cx = start.x + axis.x * v + curve
            val cy = start.y + axis.y * v
            val cz = start.z + axis.z * v

            for (s in 0..sides) {
                val u = s.toFloat() / sides
                val theta = u * TWO_PI
                val ct = cos(theta)
                val st = sin(theta)
                val nx = tangent.x * ct + bitangent.x * st
                val ny = tangent.y * ct + bitangent.y * st
                val nz = tangent.z * ct + bitangent.z * st
                val nLen = sqrt(nx * nx + ny * ny + nz * nz).coerceAtLeast(1e-6f)
                builder.addVertex(
                    x = cx + nx * rad,
                    y = cy + ny * rad,
                    z = cz + nz * rad,
                    nx = nx / nLen,
                    ny = ny / nLen,
                    nz = nz / nLen,
                    u = u,
                    v = v,
                )
            }
        }

        for (r in 0 until rings - 1) {
            val row0 = baseVertex + r * ringStride
            val row1 = baseVertex + (r + 1) * ringStride
            for (s in 0 until sides) {
                val i00 = row0 + s
                val i10 = row0 + s + 1
                val i01 = row1 + s
                val i11 = row1 + s + 1
                builder.addTriangle(i00, i10, i11)
                builder.addTriangle(i00, i11, i01)
            }
        }
    }

    /**
     * Emit a double-sided quad (front + back faces with opposite normals) so crossed foliage cards
     * and grass blades render cleanly from every camera angle under standard backface culling.
     */
    private fun addDoubleSidedCard(
        builder: FaceBuilder,
        center: Vec3,
        right: Vec3,
        up: Vec3,
    ) {
        val rawN = right.cross(up)
        val n = rawN.normalized(1e-6f, Vec3(0f, 0f, 1f))
        val bl = Vec3(center.x - right.x - up.x, center.y - right.y - up.y, center.z - right.z - up.z)
        val br = Vec3(center.x + right.x - up.x, center.y + right.y - up.y, center.z + right.z - up.z)
        val tr = Vec3(center.x + right.x + up.x, center.y + right.y + up.y, center.z + right.z + up.z)
        val tl = Vec3(center.x - right.x + up.x, center.y - right.y + up.y, center.z - right.z + up.z)

        // Front face
        val f0 = builder.addVertex(bl.x, bl.y, bl.z, n.x, n.y, n.z, 0f, 0f)
        val f1 = builder.addVertex(br.x, br.y, br.z, n.x, n.y, n.z, 1f, 0f)
        val f2 = builder.addVertex(tr.x, tr.y, tr.z, n.x, n.y, n.z, 1f, 1f)
        val f3 = builder.addVertex(tl.x, tl.y, tl.z, n.x, n.y, n.z, 0f, 1f)
        builder.addTriangle(f0, f1, f2)
        builder.addTriangle(f0, f2, f3)

        // Back face (reversed winding and negated normal)
        val b0 = builder.addVertex(bl.x, bl.y, bl.z, -n.x, -n.y, -n.z, 0f, 0f)
        val b1 = builder.addVertex(br.x, br.y, br.z, -n.x, -n.y, -n.z, 1f, 0f)
        val b2 = builder.addVertex(tr.x, tr.y, tr.z, -n.x, -n.y, -n.z, 1f, 1f)
        val b3 = builder.addVertex(tl.x, tl.y, tl.z, -n.x, -n.y, -n.z, 0f, 1f)
        builder.addTriangle(b0, b2, b1)
        builder.addTriangle(b0, b3, b2)
    }

    private fun isDefaultWhiteTint(color: FloatArray): Boolean = color.size >= 4 &&
        abs(color[0] - 1f) < 1e-3f &&
        abs(color[1] - 1f) < 1e-3f &&
        abs(color[2] - 1f) < 1e-3f &&
        abs(color[3] - 1f) < 1e-3f

    private class DeterministicRng(seed: Int) {
        private var state: Int = if (seed == 0) 0x6D2B79F5 else seed

        fun nextFloat(): Float {
            var x = state
            x = x xor (x shl 13)
            x = x xor (x ushr 17)
            x = x xor (x shl 5)
            state = x
            return (x ushr 8).toFloat() / 16777216.0f
        }
    }

    private class FaceBuilder(private val faceIndex: Int) {
        private var pos = FloatArray(192)
        private var norm = FloatArray(192)
        private var uv = FloatArray(128)
        private var idx = IntArray(192)
        var vertexCount: Int = 0
            private set
        var indexCount: Int = 0
            private set
        val triangleCount: Int get() = indexCount / 3

        fun addVertex(x: Float, y: Float, z: Float, nx: Float, ny: Float, nz: Float, u: Float, v: Float): Int {
            val vi = vertexCount
            val pNeeded = (vi + 1) * 3
            if (pNeeded > pos.size) {
                val newSize = max(pos.size * 2, pNeeded)
                pos = pos.copyOf(newSize)
                norm = norm.copyOf(newSize)
            }
            val uvNeeded = (vi + 1) * 2
            if (uvNeeded > uv.size) {
                uv = uv.copyOf(max(uv.size * 2, uvNeeded))
            }
            val p3 = vi * 3
            pos[p3] = x
            pos[p3 + 1] = y
            pos[p3 + 2] = z
            norm[p3] = nx
            norm[p3 + 1] = ny
            norm[p3 + 2] = nz
            val u2 = vi * 2
            uv[u2] = u
            uv[u2 + 1] = v
            vertexCount = vi + 1
            return vi
        }

        fun addTriangle(a: Int, b: Int, c: Int) {
            val needed = indexCount + 3
            if (needed > idx.size) {
                idx = idx.copyOf(max(idx.size * 2, needed))
            }
            idx[indexCount] = a
            idx[indexCount + 1] = b
            idx[indexCount + 2] = c
            indexCount = needed
        }

        fun build(): MeshFace = MeshFace(
            faceIndex = faceIndex,
            positions = pos.copyOf(vertexCount * 3),
            normals = norm.copyOf(vertexCount * 3),
            uvs = uv.copyOf(vertexCount * 2),
            indices = idx.copyOf(indexCount),
        )
    }
}
