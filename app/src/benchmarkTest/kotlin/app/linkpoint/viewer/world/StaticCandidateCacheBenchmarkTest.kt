package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.RenderTierPolicy
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.shared.AdaptiveFrameGovernor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Opt-in JVM microbenchmark over 1,000 static [SimObject]s x 4 faces comparing uncached
 * static-candidate preparation (`computeStaticCandidateFingerprintPlan` +
 * `prepareStaticCandidateFaceSummary`) and unconditional reused-batch transform recomputation
 * against [PreparedStaticCandidateCache] hits and unchanged-batch transform skipping.
 * Run explicitly via `./gradlew :app:benchmarkTest`.
 */
class StaticCandidateCacheBenchmarkTest {

    @Test
    fun benchmarkThousandStaticObjectsSteadyStateAndSingleUpdate() {
        val objectCount = 1_000
        val facesPerObject = 4
        val warmupIterations = 25
        val iterations = 100
        val tierPolicy = RenderTierPolicy.forTier(DeviceTier.STANDARD)
        val budget = AdaptiveFrameGovernor(deviceTier = DeviceTier.STANDARD).currentSnapshot
        val localHalfExtents = Vec3(0.5f, 0.5f, 0.5f)
        val white = floatArrayOf(1f, 1f, 1f, 1f)

        val textures = Array(objectCount * facesPerObject) { idx -> UUID(0x57A71CL, idx.toLong() + 1L) }
        val posX = FloatArray(objectCount) { (it % 64) * 2.5f }
        val posY = FloatArray(objectCount) { (it / 64) * 2.5f }
        val posZ = FloatArray(objectCount) { 25f }
        val distMeters = FloatArray(objectCount) { idx -> 8f + (idx % 40) * 1.5f }
        val sigs = IntArray(objectCount) { idx -> 20_000 + idx }

        val objects = Array(objectCount) { idx ->
            val texBase = idx * facesPerObject
            val defaultFace = FaceAppearance(
                textureId = textures[texBase],
                color = white,
                repeatU = 1f,
                repeatV = 1f,
                glow = 0f,
            )
            val explicitFaces = LinkedHashMap<Int, FaceAppearance>(facesPerObject)
            for (f in 0 until facesPerObject) {
                explicitFaces[f] = FaceAppearance(
                    textureId = textures[texBase + f],
                    color = white,
                    repeatU = 1f,
                    repeatV = 1f,
                    glow = 0f,
                )
            }
            SimObject(
                localId = idx.toLong() + 1L,
                scale = Vec3(1f, 1f, 1f),
                position = Vec3(posX[idx], posY[idx], posZ[idx]),
                textures = TextureEntry(default = defaultFace, faces = explicitFaces),
            )
        }

        val storedInputs = FloatArray(objectCount * StaticInstancingPolicy.TRANSFORM_INPUT_STRIDE)
        val storedTransforms = FloatArray(objectCount * 16)
        val scratchTransforms = FloatArray(objectCount * 16)
        val scratchTx = FloatArray(16)
        for (i in 0 until objectCount) {
            StaticInstancingPolicy.writeTransformInputs(
                storedInputs, i, posX[i], posY[i], posZ[i], 0f, 0f, 0f, 1f, 1f, 1f, 1f,
            )
            Geometry.transform(posX[i], posY[i], posZ[i], 0f, 0f, 0f, 1f, 1f, 1f, 1f, out = scratchTx)
            System.arraycopy(scratchTx, 0, storedTransforms, i * 16, 16)
        }

        fun buildFingerprint(objIdx: Int): StaticCandidateInputFingerprint = computeStaticCandidateFingerprintPlan(
            scale = objects[objIdx].scale,
            localHalfExtents = localHalfExtents,
            distMeters = distMeters[objIdx],
            maxTextureDimension = 512,
            sig = sigs[objIdx],
            meshLod = "high",
            castShadows = true,
            tierPolicy = tierPolicy,
            budget = budget,
            allowLitBlend = true,
            allowTwoPassBlend = true,
            pbrMaterialVersion = 1L,
            legacyMaterialVersion = 1L,
        ).fingerprint

        fun prepareCandidate(objIdx: Int, fp: StaticCandidateInputFingerprint): PreparedStaticCandidateFaceSummary = prepareStaticCandidateFaceSummary(
            obj = objects[objIdx],
            faceCount = facesPerObject,
            allowSecondaryMaps = fp.allowSecondaryMaps,
        )

        // Prime cache for steady-state measurement.
        val cache = PreparedStaticCandidateCache<PreparedStaticCandidateFaceSummary>()
        for (i in 0 until objectCount) {
            val fp = buildFingerprint(i)
            val prepared = prepareCandidate(i, fp)
            assertTrue("Expected benchmark candidate to be eligible for static instancing", prepared.eligibleForStaticInstancing)
            cache.put(
                localId = objects[i].localId,
                value = prepared,
                fingerprint = fp,
                referencedTextures = prepared.referencedTextures,
                hasPreviewMip = false,
                hasUnresolvedPbrMaterial = false,
                hasUnresolvedLegacyMaterial = false,
            )
        }

        fun runBaselineIteration(): Int {
            var checksum = 0
            for (i in 0 until objectCount) {
                val fp = buildFingerprint(i)
                val prepared = prepareCandidate(i, fp)
                checksum = checksum xor prepared.matSig
            }
            for (i in 0 until objectCount) {
                Geometry.transform(posX[i], posY[i], posZ[i], 0f, 0f, 0f, 1f, 1f, 1f, 1f, out = scratchTx)
                System.arraycopy(scratchTx, 0, scratchTransforms, i * 16, 16)
            }
            if (StaticInstancingPolicy.transformsDiffer(storedTransforms, scratchTransforms, objectCount * 16)) {
                checksum++
            }
            return checksum
        }

        fun runOptimizedIteration(iter: Int, onPrepared: () -> Unit, onTransform: () -> Unit): Int {
            var checksum = 0
            val mutatedIdx = iter % objectCount
            val _ = cache.markDirtyForTexture(textures[mutatedIdx * facesPerObject])
            for (i in 0 until objectCount) {
                val id = objects[i].localId
                val fp = buildFingerprint(i)
                val cached = cache.getIfValid(id, fp)
                val resolved = if (cached != null) {
                    cached
                } else {
                    val prepared = prepareCandidate(i, fp)
                    onPrepared()
                    cache.put(
                        localId = id,
                        value = prepared,
                        fingerprint = fp,
                        referencedTextures = prepared.referencedTextures,
                        hasPreviewMip = false,
                        hasUnresolvedPbrMaterial = false,
                        hasUnresolvedLegacyMaterial = false,
                    )
                    prepared
                }
                checksum = checksum xor resolved.matSig
            }
            var anyMoved = false
            for (i in 0 until objectCount) {
                if (!StaticInstancingPolicy.memberTransformInputMatches(
                        storedInputs, i, posX[i], posY[i], posZ[i], 0f, 0f, 0f, 1f, 1f, 1f, 1f,
                    )
                ) {
                    anyMoved = true
                    break
                }
            }
            if (StaticInstancingPolicy.shouldRecomputeReusedBatchTransforms(anyMoved, boundsDirty = false)) {
                for (i in 0 until objectCount) {
                    Geometry.transform(posX[i], posY[i], posZ[i], 0f, 0f, 0f, 1f, 1f, 1f, 1f, out = scratchTx)
                    System.arraycopy(scratchTx, 0, scratchTransforms, i * 16, 16)
                    onTransform()
                }
            }
            return checksum
        }

        // Warm up JVM JIT for both paths before timed loops so C2 compilation does not skew early samples.
        var warmupSink = 0
        repeat(warmupIterations) { iter ->
            warmupSink = warmupSink xor runBaselineIteration()
            warmupSink = warmupSink xor runOptimizedIteration(iter, onPrepared = {}, onTransform = {})
        }
        assertTrue(warmupSink != Int.MIN_VALUE || warmupSink == Int.MIN_VALUE)

        // Baseline (before): unconditionally prepare all 1,000 objects and recompute/diff all 1,000 transforms.
        var baselinePreparations = 0
        var baselineTransforms = 0
        var baselineChecksum = 0
        val baselineSamplesNs = LongArray(iterations)
        val baselineStartNs = System.nanoTime()
        repeat(iterations) { iter ->
            val iterStart = System.nanoTime()
            baselineChecksum = baselineChecksum xor runBaselineIteration()
            baselinePreparations += objectCount
            baselineTransforms += objectCount
            baselineSamplesNs[iter] = System.nanoTime() - iterStart
        }
        val baselineNs = System.nanoTime() - baselineStartNs

        // Optimized (after): cached static candidates + unchanged-batch transform skipping with 1 object mutated per sync.
        var optimizedPreparations = 0
        var optimizedTransforms = 0
        var optimizedChecksum = 0
        val optimizedSamplesNs = LongArray(iterations)
        val optimizedStartNs = System.nanoTime()
        repeat(iterations) { iter ->
            val iterStart = System.nanoTime()
            optimizedChecksum = optimizedChecksum xor runOptimizedIteration(
                iter = iter,
                onPrepared = { optimizedPreparations++ },
                onTransform = { optimizedTransforms++ },
            )
            optimizedSamplesNs[iter] = System.nanoTime() - iterStart
        }
        val optimizedNs = System.nanoTime() - optimizedStartNs

        BenchmarkReporter.recordNanos(
            suite = "StaticCandidateCacheBenchmarkTest",
            metric = "optimized_sync_1000_objs",
            samplesNanos = optimizedSamplesNs,
            unit = "ms",
        )
        BenchmarkReporter.recordNanos(
            suite = "StaticCandidateCacheBenchmarkTest",
            metric = "baseline_sync_1000_objs",
            samplesNanos = baselineSamplesNs,
            unit = "ms",
        )

        assertEquals(baselineChecksum, optimizedChecksum)
        assertEquals(objectCount * iterations, baselinePreparations)
        assertEquals(iterations, optimizedPreparations)
        assertEquals(objectCount * iterations, baselineTransforms)
        assertEquals(0, optimizedTransforms)
        assertTrue("Expected optimized path to be faster than baseline", optimizedNs < baselineNs)
    }
}
