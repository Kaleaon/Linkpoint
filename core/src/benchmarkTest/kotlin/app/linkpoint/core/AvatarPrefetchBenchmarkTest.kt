package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.cache.AssetCacheManager
import app.linkpoint.core.cache.AvatarPrefetchHooks
import app.linkpoint.core.cache.BackgroundAssetCacheEngine
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SculptInfo
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.UUID

class AvatarPrefetchBenchmarkTest {
    @Test
    fun prefetchAvatarAssetsScalesWithAvatarsNotWorldPrims() {
        val tempDir = Files.createTempDirectory("avatar-prefetch-bench").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = AssetCacheManager(
                initialRootDir = tempDir,
                initialTotalLimitBytes = 64L * 1024L * 1024L,
                freeSpaceProvider = { 2L * 1024L * 1024L * 1024L },
            )
            val engine = BackgroundAssetCacheEngine(
                cacheManager = manager,
                scope = scope,
                ioDispatcher = Dispatchers.IO,
            )

            val selfId = UUID(0L, 1L)
            fun buildScene(worldPrimCount: Int): SceneStore {
                val scene = SceneStore()
                for (a in 0 until 30) {
                    val avatarLocalId = (a + 1).toLong()
                    val avatarFullId = if (a == 0) selfId else UUID(0L, avatarLocalId)
                    scene.putForTest(
                        SimObject(
                            localId = avatarLocalId,
                            fullId = avatarFullId,
                            pcode = PCode.AVATAR,
                            position = Vec3(128f + a * 3f, 128f, 25f),
                        ),
                    )
                    // 3 body attachments (one 2-prim linkset + one single prim) + 1 HUD per avatar
                    val rootId = 1_000L + a * 10L
                    scene.putForTest(
                        SimObject(
                            localId = rootId,
                            fullId = UUID(1L, rootId),
                            parentId = avatarLocalId,
                            attachmentPoint = 1,
                            sculpt = SculptInfo(UUID(10L, rootId), 5),
                        ),
                    )
                    scene.putForTest(
                        SimObject(
                            localId = rootId + 1L,
                            fullId = UUID(1L, rootId + 1L),
                            parentId = rootId,
                            sculpt = SculptInfo(UUID(10L, rootId + 1L), 5),
                        ),
                    )
                    scene.putForTest(
                        SimObject(
                            localId = rootId + 2L,
                            fullId = UUID(1L, rootId + 2L),
                            parentId = avatarLocalId,
                            attachmentPoint = 2,
                            sculpt = SculptInfo(UUID(10L, rootId + 2L), 1),
                        ),
                    )
                    scene.putForTest(
                        SimObject(
                            localId = rootId + 3L,
                            fullId = UUID(1L, rootId + 3L),
                            parentId = avatarLocalId,
                            attachmentPoint = 35, // HUD_CENTER
                            sculpt = SculptInfo(UUID(10L, rootId + 3L), 5),
                        ),
                    )
                }
                for (i in 0 until worldPrimCount) {
                    val localId = 100_000L + i
                    scene.putForTest(
                        SimObject(
                            localId = localId,
                            fullId = UUID(2L, localId),
                            position = Vec3((i % 256).toFloat(), ((i / 256) % 256).toFloat(), 25f),
                            sculpt = SculptInfo(UUID(20L, localId), 5),
                        ),
                    )
                }
                return scene
            }

            val sparseScene = buildScene(worldPrimCount = 0)
            val denseScene = buildScene(worldPrimCount = 15_000)

            fun collectRequests(scene: SceneStore, maxAvatars: Int): Pair<Set<UUID>, Set<UUID>> {
                val meshes = HashSet<UUID>()
                val sculpts = HashSet<UUID>()
                val _ = engine.prefetchAvatarAssets(
                    scene = scene,
                    selfId = selfId,
                    hooks = AvatarPrefetchHooks(
                        requestMesh = { val _ = meshes.add(it) },
                        requestSculpt = { val _ = sculpts.add(it) },
                    ),
                    maxAvatars = maxAvatars,
                )
                return meshes to sculpts
            }

            assertEquals(
                collectRequests(sparseScene, BackgroundAssetCacheEngine.DEFAULT_PREFETCH_MAX_AVATARS),
                collectRequests(denseScene, BackgroundAssetCacheEngine.DEFAULT_PREFETCH_MAX_AVATARS),
            )
            assertEquals(
                collectRequests(sparseScene, BackgroundAssetCacheEngine.CONSTRAINED_PREFETCH_MAX_AVATARS),
                collectRequests(denseScene, BackgroundAssetCacheEngine.CONSTRAINED_PREFETCH_MAX_AVATARS),
            )

            fun measureNs(scene: SceneStore, iterations: Int): Long {
                val hooks = AvatarPrefetchHooks()
                val startNs = System.nanoTime()
                var sink = 0
                repeat(iterations) {
                    sink += engine.prefetchAvatarAssets(
                        scene = scene,
                        selfId = selfId,
                        hooks = hooks,
                        maxAvatars = BackgroundAssetCacheEngine.CONSTRAINED_PREFETCH_MAX_AVATARS,
                    )
                }
                val elapsed = System.nanoTime() - startNs
                if (sink == Int.MIN_VALUE) println(sink)
                return elapsed
            }

            // Warmup, interleaved so neither scene gets a colder JIT than the other.
            repeat(3) {
                val _ = measureNs(sparseScene, 50)
                val _ = measureNs(denseScene, 50)
            }

            // 40 batches so the reporter's nearest-rank p95 is the 38th sample, not the
            // max (at 15 batches p95 == max). 100 passes per batch makes each sample
            // multi-ms, so one scheduler/GC pause is a small fraction of a sample
            // instead of several times a ~250-570 us 10-pass batch; the reported
            // us/pass unit (and baseline median comparability) is unchanged.
            // Sparse and dense batches are interleaved (alternating order) so each
            // ratio sample pairs measurements taken back-to-back under the same
            // runner conditions, instead of pairing an early sparse batch with a
            // dense batch measured after all sparse batches finished.
            val batches = 40
            val passesPerBatch = 100
            val sparseSamplesUs = DoubleArray(batches)
            val denseSamplesUs = DoubleArray(batches)
            for (i in 0 until batches) {
                if (i % 2 == 0) {
                    sparseSamplesUs[i] =
                        measureNs(sparseScene, passesPerBatch).toDouble() / (passesPerBatch * 1_000.0)
                    denseSamplesUs[i] =
                        measureNs(denseScene, passesPerBatch).toDouble() / (passesPerBatch * 1_000.0)
                } else {
                    denseSamplesUs[i] =
                        measureNs(denseScene, passesPerBatch).toDouble() / (passesPerBatch * 1_000.0)
                    sparseSamplesUs[i] =
                        measureNs(sparseScene, passesPerBatch).toDouble() / (passesPerBatch * 1_000.0)
                }
            }
            val sparseMedianUs = sparseSamplesUs.sorted()[batches / 2]
            val denseMedianUs = denseSamplesUs.sorted()[batches / 2]
            val ratio = denseMedianUs / sparseMedianUs.coerceAtLeast(1e-6)
            val ratioSamples = DoubleArray(batches) { i ->
                denseSamplesUs[i] / sparseSamplesUs[i].coerceAtLeast(1e-6)
            }

            BenchmarkReporter.recordSamples(
                suite = "AvatarPrefetchBenchmarkTest",
                metric = "sparse_prefetch_pass",
                unit = "us/pass",
                samples = sparseSamplesUs,
            )
            BenchmarkReporter.recordSamples(
                suite = "AvatarPrefetchBenchmarkTest",
                metric = "dense_15k_prefetch_pass",
                unit = "us/pass",
                samples = denseSamplesUs,
            )
            BenchmarkReporter.recordSamples(
                suite = "AvatarPrefetchBenchmarkTest",
                metric = "dense_to_sparse_ratio",
                unit = "ratio",
                samples = ratioSamples,
            )

            // Adding 15,000 world prims must not cause O(worldPrims) scaling (full snapshot would be >10x slower).
            assertTrue(
                "Expected dense/sparse ratio < 4.0x with indexed queries, got ${"%.2f".format(ratio)}x",
                ratio < 4.0,
            )

            engine.stop()
        } finally {
            scope.cancel()
            val _ = tempDir.deleteRecursively()
        }
    }
}
