package app.linkpoint.core.scene

import app.linkpoint.core.benchmark.BenchmarkReporter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/**
 * Wall-clock microbenchmark for [BeaconClassifier] / [CategoryBeaconCollector],
 * moved out of BeaconClassifierTest (core/src/test) per NoWallClockPollingGuardrailTest:
 * tight nanoTime latency assertions belong in the opt-in benchmarkTest
 * source set, not the unit-test suite. Helpers are copied verbatim because
 * benchmarkTest compiles against main + testFixtures only, not the test source set.
 */
class BeaconClassifierBenchmarkTest {
    private fun sampleParticles(): ParticleParams = ParticleParams(
        partFlags = 0L,
        pattern = 1,
        maxAge = 5f,
        startAge = 0f,
        innerAngle = 0f,
        outerAngle = 0.5f,
        burstRate = 0.1f,
        burstRadius = 0.2f,
        burstSpeedMin = 0.5f,
        burstSpeedMax = 1.0f,
        burstPartCount = 4,
        angularVelocity = Vec3.ZERO,
        partAcceleration = Vec3.ZERO,
        textureId = FaceAppearance.NULL_ID,
        targetId = FaceAppearance.NULL_ID,
        dataFlags = 0L,
        partMaxAge = 2f,
        startColor = floatArrayOf(1f, 1f, 1f, 1f),
        endColor = floatArrayOf(1f, 1f, 1f, 0f),
        startScaleX = 0.2f,
        startScaleY = 0.2f,
        endScaleX = 0.4f,
        endScaleY = 0.4f,
    )

    private fun referenceFullScan(
        scene: SceneStore,
        cameraPos: Vec3,
        enabledCategories: Set<BeaconCategory>,
        maxRangeMeters: Float,
        maxBeacons: Int,
    ): List<CategoryBeacon> {
        val maxDistSq = if (maxRangeMeters.isFinite()) maxRangeMeters * maxRangeMeters else Float.POSITIVE_INFINITY
        val matches = ArrayList<CategoryBeacon>()
        scene.forEachObject { obj ->
            if (obj.isAvatar) return@forEachObject
            if (BeaconClassifier.isHudAttachment(scene, obj)) return@forEachObject
            val cat = BeaconClassifier.primaryCategory(obj, enabledCategories) ?: return@forEachObject
            val pos = scene.worldTransform(obj)?.first ?: return@forEachObject
            val dx = pos.x - cameraPos.x
            val dy = pos.y - cameraPos.y
            val dz = pos.z - cameraPos.z
            val distSq = dx * dx + dy * dy + dz * dz
            if (distSq > maxDistSq) return@forEachObject
            matches.add(CategoryBeacon(obj.localId, cat, pos, distSq))
        }
        matches.sortWith(compareBy<CategoryBeacon> { it.distanceSq }.thenBy { it.localId })
        return if (matches.size > maxBeacons) matches.subList(0, maxBeacons).toList() else matches
    }

    @Test
    fun benchmarkThreeThousandObjectsAcrossSixtyFramesStaysUnderSubTenthMillisecondCached() {
        val scene = SceneStore()
        val avatar = SimObject(localId = 1L, pcode = PCode.AVATAR, position = Vec3(128f, 128f, 25f))
        scene.putForTest(avatar)
        val soundSample = ObjectSound(soundId = UUID.randomUUID(), gain = 0.7f, flags = SoundFlags.LOOP, radius = 15f)
        val particlesSample = sampleParticles()

        for (i in 2..3000) {
            val angle = i * 0.37f
            val radius = 5f + (i % 180).toFloat()
            val pos = Vec3(128f + cos(angle) * radius, 128f + sin(angle) * radius, 25f + (i % 15))
            val obj = when (i % 10) {
                0 -> SimObject(localId = i.toLong(), updateFlags = BeaconClassifier.FLAG_SCRIPTED, position = pos)

                1 -> SimObject(localId = i.toLong(), updateFlags = BeaconClassifier.FLAG_PHYSICAL, position = pos)

                2 -> SimObject(localId = i.toLong(), sound = soundSample, position = pos)

                3 -> SimObject(localId = i.toLong(), particles = particlesSample, position = pos)

                4 -> SimObject(
                    localId = i.toLong(),
                    parentId = 1L,
                    attachmentPoint = 31, // HUD attachment (must be excluded)
                    updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                    position = Vec3.ZERO,
                )

                5 -> SimObject(
                    localId = i.toLong(),
                    parentId = 1L,
                    attachmentPoint = 2, // Non-HUD body attachment
                    updateFlags = BeaconClassifier.FLAG_SCRIPTED,
                    position = Vec3(0f, 0f, 0.2f),
                )

                else -> SimObject(localId = i.toLong(), position = pos)
            }
            scene.putForTest(obj)
        }

        val cam = Vec3(128f, 128f, 25f)
        val allCategories = BeaconCategory.entries.toSet()
        val allMask = BeaconCategory.maskOf(allCategories)
        val range = 128f
        val expected = referenceFullScan(scene, cam, allCategories, range, BeaconClassifier.DEFAULT_MAX_BEACONS)

        // Warmup JVM before timing.
        val warmupCollector = CategoryBeaconCollector()
        repeat(5) {
            val _ = referenceFullScan(scene, cam, allCategories, range, BeaconClassifier.DEFAULT_MAX_BEACONS)
            val _ = BeaconClassifier.collectCategoryBeacons(scene, cam, allCategories, range)
            val _ = warmupCollector.collect(
                scene = scene,
                cameraPosX = cam.x,
                cameraPosY = cam.y,
                cameraPosZ = cam.z,
                cameraLookAtX = cam.x + 10f,
                cameraLookAtY = cam.y,
                cameraLookAtZ = cam.z,
                enabledCategoryMask = allMask,
                maxRangeMeters = range,
                maxBeacons = BeaconClassifier.DEFAULT_MAX_BEACONS,
                refreshIntervalNs = 2_000_000_000L,
                nowNanos = 1_000_000_000L + it * 16_666_667L,
            )
        }

        val frameCount = 60
        val baselineNs = LongArray(frameCount)
        val indexedMissNs = LongArray(frameCount)
        val cachedNs = LongArray(frameCount)
        val collector = CategoryBeaconCollector()

        for (frame in 0 until frameCount) {
            val t0 = System.nanoTime()
            val _ = referenceFullScan(scene, cam, allCategories, range, BeaconClassifier.DEFAULT_MAX_BEACONS)
            baselineNs[frame] = System.nanoTime() - t0

            val t1 = System.nanoTime()
            val indexed = BeaconClassifier.collectCategoryBeacons(scene, cam, allCategories, range)
            indexedMissNs[frame] = System.nanoTime() - t1
            if (frame == 0) assertEquals(expected, indexed)

            val t2 = System.nanoTime()
            val cached = collector.collect(
                scene = scene,
                cameraPosX = cam.x,
                cameraPosY = cam.y,
                cameraPosZ = cam.z,
                cameraLookAtX = cam.x + 10f,
                cameraLookAtY = cam.y,
                cameraLookAtZ = cam.z,
                enabledCategoryMask = allMask,
                maxRangeMeters = range,
                maxBeacons = BeaconClassifier.DEFAULT_MAX_BEACONS,
                refreshIntervalNs = 2_000_000_000L,
                nowNanos = 1_000_000_000L + frame * 16_666_667L,
            )
            cachedNs[frame] = System.nanoTime() - t2
            if (frame == 0) assertEquals(expected, cached)
        }

        baselineNs.sort()
        indexedMissNs.sort()
        cachedNs.sort()
        val cachedMedianMs = cachedNs[frameCount / 2] / 1_000_000.0

        BenchmarkReporter.recordNanos(
            suite = "BeaconClassifierBenchmarkTest",
            metric = "indexed_topk_miss_3000_objs",
            samplesNanos = indexedMissNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "BeaconClassifierBenchmarkTest",
            metric = "cached_steady_3000_objs",
            samplesNanos = cachedNs,
            unit = "ms",
        )

        assertEquals(1L, collector.collectionCount)
        assertTrue(
            "Expected cached median < 0.1 ms/frame, was $cachedMedianMs ms",
            cachedMedianMs < 0.1,
        )
    }
}
