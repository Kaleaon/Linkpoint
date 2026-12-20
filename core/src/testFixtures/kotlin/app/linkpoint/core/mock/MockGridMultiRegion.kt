package app.linkpoint.core.mock

import java.util.UUID

/**
 * Deterministic metadata and asset identifiers for one simulated region in [MockGrid].
 *
 * Region `0` (`"Mock Isle"`) preserves the exact legacy coordinates and asset UUIDs used by
 * existing single-region tests. Regions `1..N` assign distinct grid handles, texture UUIDs, and
 * mesh UUIDs so every cross-region teleport forces real decode, GPU upload, and cache eviction
 * churn in viewers and soak suites.
 */
data class MockRegionSpec(
    val index: Int,
    val name: String,
    val gridX: Int,
    val gridY: Int,
    val checkerTextureId: UUID,
    val plasmaTextureId: UUID,
    val sculptTextureId: UUID,
    val terrainDetailTextures: List<UUID>,
    val extraTextureIds: List<UUID>,
    val meshAssetId: UUID,
    val textureFixtureById: Map<UUID, String>,
) {
    val regionHandle: Long
        get() = ((gridX.toLong() * 256L) shl 32) or (gridY.toLong() * 256L)

    val allTextureIds: List<UUID>
        get() = listOf(checkerTextureId, plasmaTextureId, sculptTextureId) + terrainDetailTextures + extraTextureIds
}

/**
 * Deterministic catalog of simulated regions served by [MockGrid].
 */
class MockMultiRegionCatalog(
    regionCount: Int = DEFAULT_REGION_COUNT,
) {
    val regions: List<MockRegionSpec> = List(regionCount.coerceAtLeast(1)) { index ->
        if (index == 0) {
            legacyDefaultRegion()
        } else {
            buildGeneratedRegion(index)
        }
    }

    private val byIndex: Map<Int, MockRegionSpec> = regions.associateBy { it.index }
    private val byHandle: Map<Long, MockRegionSpec> = regions.associateBy { it.regionHandle }
    private val byLowerName: Map<String, MockRegionSpec> = regions.associateBy { it.name.lowercase() }
    private val textureFixtures: Map<UUID, String> = buildMap {
        for (region in regions) {
            putAll(region.textureFixtureById)
        }
    }
    private val meshIds: Set<UUID> = regions.mapTo(HashSet()) { it.meshAssetId }

    fun regionAt(index: Int): MockRegionSpec = byIndex[index] ?: regions.first()

    fun findByHandle(handle: Long): MockRegionSpec? = byHandle[handle]

    fun findByName(query: String): List<MockRegionSpec> {
        val trimmed = query.trim().lowercase()
        if (trimmed.isEmpty()) return regions
        val exact = byLowerName[trimmed]
        if (exact != null) return listOf(exact)
        return regions.filter { it.name.lowercase().contains(trimmed) }
    }

    fun textureFixtureFor(id: UUID): String? = textureFixtures[id]

    fun isMeshAsset(id: UUID): Boolean = id in meshIds

    companion object {
        const val DEFAULT_REGION_COUNT: Int = 16
        private const val BASE_GRID_X: Int = 1000
        private const val BASE_GRID_Y: Int = 1001

        private val ROTATING_FIXTURES = listOf(
            "checker.j2k",
            "tex_plasma.j2k",
            "dirt.j2k",
            "grass.j2k",
            "mount.j2k",
            "rock.j2k",
        )

        fun regionNameForIndex(index: Int): String = if (index == 0) {
            "Mock Isle"
        } else {
            "Mock Region %02d".format(index)
        }

        private fun regionTextureUuid(regionIndex: Int, slot: Int): UUID {
            val suffix = "%04x".format(regionIndex and 0xFFFF)
            val tail = "%012x".format(slot.toLong() and 0xFFFFFFFFFFFFL)
            return UUID.fromString("c0c0c0c0-$suffix-4000-8000-$tail")
        }

        private fun regionMeshUuid(regionIndex: Int, slot: Int): UUID {
            val suffix = "%04x".format(regionIndex and 0xFFFF)
            val tail = "%012x".format(slot.toLong() and 0xFFFFFFFFFFFFL)
            return UUID.fromString("d0d0d0d0-$suffix-4000-8000-$tail")
        }

        private fun legacyDefaultRegion(): MockRegionSpec {
            val fixtures = linkedMapOf(
                MockGrid.TEX_CHECKER to "checker.j2k",
                MockGrid.TEX_PLASMA to "tex_plasma.j2k",
                MockGrid.TEX_SCULPT to "sculpt_sphere.j2k",
                MockGrid.TERRAIN_DETAIL[0] to "dirt.j2k",
                MockGrid.TERRAIN_DETAIL[1] to "grass.j2k",
                MockGrid.TERRAIN_DETAIL[2] to "mount.j2k",
                MockGrid.TERRAIN_DETAIL[3] to "rock.j2k",
            )
            return MockRegionSpec(
                index = 0,
                name = regionNameForIndex(0),
                gridX = BASE_GRID_X,
                gridY = BASE_GRID_Y,
                checkerTextureId = MockGrid.TEX_CHECKER,
                plasmaTextureId = MockGrid.TEX_PLASMA,
                sculptTextureId = MockGrid.TEX_SCULPT,
                terrainDetailTextures = MockGrid.TERRAIN_DETAIL,
                extraTextureIds = emptyList(),
                meshAssetId = MockGrid.MESH_PYRAMID,
                textureFixtureById = fixtures,
            )
        }

        private fun buildGeneratedRegion(index: Int): MockRegionSpec {
            val checker = regionTextureUuid(index, 1)
            val plasma = regionTextureUuid(index, 2)
            val sculpt = regionTextureUuid(index, 3)
            val terrain = listOf(4, 5, 6, 7).map { slot -> regionTextureUuid(index, slot) }
            val extras = listOf(8, 9, 10, 11).map { slot -> regionTextureUuid(index, slot) }
            val mesh = regionMeshUuid(index, 1)
            val fixtures = linkedMapOf(
                checker to ROTATING_FIXTURES[index % ROTATING_FIXTURES.size],
                plasma to ROTATING_FIXTURES[(index + 1) % ROTATING_FIXTURES.size],
                sculpt to "sculpt_sphere.j2k",
                terrain[0] to "dirt.j2k",
                terrain[1] to "grass.j2k",
                terrain[2] to "mount.j2k",
                terrain[3] to "rock.j2k",
            )
            extras.forEachIndexed { extraIdx, uuid ->
                fixtures[uuid] = ROTATING_FIXTURES[(index + extraIdx + 2) % ROTATING_FIXTURES.size]
            }
            return MockRegionSpec(
                index = index,
                name = regionNameForIndex(index),
                gridX = BASE_GRID_X + index,
                gridY = BASE_GRID_Y,
                checkerTextureId = checker,
                plasmaTextureId = plasma,
                sculptTextureId = sculpt,
                terrainDetailTextures = terrain,
                extraTextureIds = extras,
                meshAssetId = mesh,
                textureFixtureById = fixtures,
            )
        }
    }
}
