package app.linkpoint.core.scene

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CategoryBeaconCollectorTest {
    private fun scriptedObject(localId: Long, position: Vec3): SimObject = SimObject(
        localId = localId,
        updateFlags = BeaconClassifier.FLAG_SCRIPTED,
        position = position,
    )

    private fun physicalObject(localId: Long, position: Vec3): SimObject = SimObject(
        localId = localId,
        updateFlags = BeaconClassifier.FLAG_PHYSICAL,
        position = position,
    )

    @Test
    fun steadyFramesSkipSceneStoreScansAndReuseCachedList() {
        val scene = SceneStore()
        scene.putForTest(scriptedObject(1L, Vec3(10f, 0f, 0f)))
        scene.putForTest(scriptedObject(2L, Vec3(20f, 0f, 0f)))

        val collector = CategoryBeaconCollector()
        val mask = BeaconCategory.SCRIPTED.bit
        val refreshNs = 500_000_000L

        val first = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = mask,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = 1_000_000_000L,
        )
        assertEquals(1L, collector.collectionCount)
        assertEquals(listOf(1L, 2L), first.map { it.localId })

        // Unchanged scene, filter, budget, sub-threshold camera jitter, and within refresh interval.
        val second = collector.collect(
            scene = scene,
            cameraPosX = 0.05f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = mask,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = 1_100_000_000L,
        )
        assertEquals(1L, collector.collectionCount)
        assertSame(first, second)
    }

    @Test
    fun invalidatesOnStructuralVersionFilterBudgetCameraAndRefreshInterval() {
        val scene = SceneStore()
        scene.putForTest(scriptedObject(1L, Vec3(10f, 0f, 0f)))
        scene.putForTest(physicalObject(2L, Vec3(15f, 0f, 0f)))

        val collector = CategoryBeaconCollector()
        val refreshNs = 500_000_000L
        var now = 1_000_000_000L

        val initial = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(1L, collector.collectionCount)
        assertEquals(listOf(1L), initial.map { it.localId })

        // 1. Structural version change (new object added).
        now += 16_000_000L
        scene.putForTest(scriptedObject(3L, Vec3(5f, 0f, 0f)))
        val afterStruct = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(2L, collector.collectionCount)
        assertEquals(listOf(3L, 1L), afterStruct.map { it.localId })

        // 2. Category mask change.
        now += 16_000_000L
        val afterMask = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(3L, collector.collectionCount)
        assertEquals(listOf(3L, 1L, 2L), afterMask.map { it.localId })

        // 3. Budget maxBeacons cap change.
        now += 16_000_000L
        val afterCap = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 128f,
            maxBeacons = 2,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(4L, collector.collectionCount)
        assertEquals(listOf(3L, 1L), afterCap.map { it.localId })

        // 4. Range change.
        now += 16_000_000L
        val afterRange = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 8f,
            maxBeacons = 2,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(5L, collector.collectionCount)
        assertEquals(listOf(3L), afterRange.map { it.localId })

        // 5. Camera position change past threshold.
        now += 16_000_000L
        val afterMove = collector.collect(
            scene = scene,
            cameraPosX = 2f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 12f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 8f,
            maxBeacons = 2,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(6L, collector.collectionCount)
        assertEquals(listOf(3L, 1L), afterMove.map { it.localId })

        // 6. Camera view rotation change past threshold.
        now += 16_000_000L
        val afterRotate = collector.collect(
            scene = scene,
            cameraPosX = 2f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 2f,
            cameraLookAtY = 10f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 8f,
            maxBeacons = 2,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(7L, collector.collectionCount)
        assertEquals(listOf(3L, 1L), afterRotate.map { it.localId })

        // 7. Refresh interval expiry with unchanged scene & camera.
        now += refreshNs
        val afterExpiry = collector.collect(
            scene = scene,
            cameraPosX = 2f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 2f,
            cameraLookAtY = 10f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit or BeaconCategory.PHYSICAL.bit,
            maxRangeMeters = 8f,
            maxBeacons = 2,
            refreshIntervalNs = refreshNs,
            nowNanos = now,
        )
        assertEquals(8L, collector.collectionCount)
        assertEquals(listOf(3L, 1L), afterExpiry.map { it.localId })
    }

    @Test
    fun disablingBeaconsClearsCacheWithoutScanningAndFrustumCullsOffScreenColumns() {
        val scene = SceneStore()
        scene.putForTest(scriptedObject(1L, Vec3(20f, 0f, 0f))) // in front of +X camera
        scene.putForTest(scriptedObject(2L, Vec3(-20f, 0f, 0f))) // behind camera
        scene.putForTest(scriptedObject(3L, Vec3(20f, 40f, 0f))) // off to the left outside FOV

        val pose = CameraPose(
            eye = Vec3(0f, 0f, 10f),
            center = Vec3(10f, 0f, 10f),
            up = Vec3(0f, 0f, 1f),
            fovYDegrees = 60f,
        )
        val culler = FrustumCuller.fromCamera(pose = pose, aspect = 1.5f, near = 0.1f, far = 128f)

        val collector = CategoryBeaconCollector()
        val disabled = collector.collect(
            scene = scene,
            cameraPosX = pose.eye.x,
            cameraPosY = pose.eye.y,
            cameraPosZ = pose.eye.z,
            cameraLookAtX = pose.center.x,
            cameraLookAtY = pose.center.y,
            cameraLookAtZ = pose.center.z,
            enabledCategoryMask = 0,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = 250_000_000L,
            nowNanos = 1_000_000_000L,
            frustumCuller = culler,
        )
        assertTrue(disabled.isEmpty())
        assertEquals(0L, collector.collectionCount)

        val visible = collector.collect(
            scene = scene,
            cameraPosX = pose.eye.x,
            cameraPosY = pose.eye.y,
            cameraPosZ = pose.eye.z,
            cameraLookAtX = pose.center.x,
            cameraLookAtY = pose.center.y,
            cameraLookAtZ = pose.center.z,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = 250_000_000L,
            nowNanos = 1_000_000_000L,
            frustumCuller = culler,
        )
        assertEquals(1L, collector.collectionCount)
        assertEquals(listOf(1L), visible.map { it.localId })

        // Turning beacons off again clears cache without scanning.
        val cleared = collector.collect(
            scene = scene,
            cameraPosX = pose.eye.x,
            cameraPosY = pose.eye.y,
            cameraPosZ = pose.eye.z,
            cameraLookAtX = pose.center.x,
            cameraLookAtY = pose.center.y,
            cameraLookAtZ = pose.center.z,
            enabledCategoryMask = 0,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = 250_000_000L,
            nowNanos = 1_016_000_000L,
            frustumCuller = culler,
        )
        assertTrue(cleared.isEmpty())
        assertEquals(1L, collector.collectionCount)
    }

    @Test
    fun sceneStoreClearInvalidatesCachedBeaconsAcrossTeleport() {
        val scene = SceneStore()
        scene.putForTest(scriptedObject(1L, Vec3(10f, 0f, 0f)))

        val collector = CategoryBeaconCollector()
        val refreshNs = 500_000_000L
        val first = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = 1_000_000_000L,
        )
        assertEquals(1L, collector.collectionCount)
        assertEquals(listOf(1L), first.map { it.localId })

        scene.clear()

        val afterClear = collector.collect(
            scene = scene,
            cameraPosX = 0f,
            cameraPosY = 0f,
            cameraPosZ = 0f,
            cameraLookAtX = 10f,
            cameraLookAtY = 0f,
            cameraLookAtZ = 0f,
            enabledCategoryMask = BeaconCategory.SCRIPTED.bit,
            maxRangeMeters = 128f,
            maxBeacons = 64,
            refreshIntervalNs = refreshNs,
            nowNanos = 1_016_000_000L,
        )
        assertEquals(2L, collector.collectionCount)
        assertTrue(afterClear.isEmpty())
    }
}
