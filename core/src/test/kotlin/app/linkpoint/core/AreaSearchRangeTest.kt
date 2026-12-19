package app.linkpoint.core

import app.linkpoint.core.scene.AreaSearchEngine
import app.linkpoint.core.scene.AreaSearchQuery
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class AreaSearchRangeTest {

    @Test
    fun defaultQuerySearchesFullRegionUpTo4096Meters() {
        val query = AreaSearchQuery()
        assertEquals(Float.POSITIVE_INFINITY, query.maxDistanceMeters, 0f)

        val scene = SceneStore()
        val refPos = Vec3(128f, 128f, 25f)
        val groundId = UUID(1L, 1L)
        val midAirId = UUID(1L, 2L)
        val skyboxId = UUID(1L, 3L)
        val highSkyboxId = UUID(1L, 4L)
        val skyAvatarId = UUID(1L, 5L)

        scene.putForTest(SimObject(localId = 1L, fullId = groundId, pcode = PCode.PRIM, position = Vec3(138f, 128f, 25f)))
        scene.putForTest(SimObject(localId = 2L, fullId = midAirId, pcode = PCode.PRIM, position = Vec3(128f, 128f, 400f)))
        scene.putForTest(SimObject(localId = 3L, fullId = skyboxId, pcode = PCode.PRIM, position = Vec3(64f, 192f, 2500f)))
        scene.putForTest(SimObject(localId = 4L, fullId = highSkyboxId, pcode = PCode.PRIM, position = Vec3(200f, 50f, 4096f)))
        scene.putForTest(SimObject(localId = 5L, fullId = skyAvatarId, pcode = PCode.AVATAR, position = Vec3(64f, 192f, 2502f)))

        val results = AreaSearchEngine.search(
            scene = scene,
            referencePos = refPos,
            query = query,
        )

        assertEquals(listOf(1L, 2L, 3L, 5L, 4L), results.map { it.localId })
        assertTrue(results.any { it.localId == 4L && it.worldPos.z == 4096f })
    }

    @Test
    fun boundedMaxDistanceFiltersTo256And512MetersAccurately() {
        val scene = SceneStore()
        val refPos = Vec3(128f, 128f, 25f)

        scene.putForTest(SimObject(localId = 10L, fullId = UUID(2L, 10L), pcode = PCode.PRIM, position = Vec3(128f, 128f, 125f))) // 100 m
        scene.putForTest(SimObject(localId = 11L, fullId = UUID(2L, 11L), pcode = PCode.PRIM, position = Vec3(128f, 128f, 281f))) // 256 m
        scene.putForTest(SimObject(localId = 12L, fullId = UUID(2L, 12L), pcode = PCode.PRIM, position = Vec3(128f, 128f, 425f))) // 400 m
        scene.putForTest(SimObject(localId = 13L, fullId = UUID(2L, 13L), pcode = PCode.PRIM, position = Vec3(128f, 128f, 537f))) // 512 m
        scene.putForTest(SimObject(localId = 14L, fullId = UUID(2L, 14L), pcode = PCode.PRIM, position = Vec3(128f, 128f, 2525f))) // 2500 m

        val within256 = AreaSearchEngine.search(
            scene = scene,
            referencePos = refPos,
            query = AreaSearchQuery(maxDistanceMeters = 256f),
        )
        assertEquals(listOf(10L, 11L), within256.map { it.localId })

        val within512 = AreaSearchEngine.search(
            scene = scene,
            referencePos = refPos,
            query = AreaSearchQuery(maxDistanceMeters = 512f),
        )
        assertEquals(listOf(10L, 11L, 12L, 13L), within512.map { it.localId })
    }
}
