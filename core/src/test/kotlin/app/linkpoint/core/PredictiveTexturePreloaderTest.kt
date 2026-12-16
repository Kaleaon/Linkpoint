package app.linkpoint.core

import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.CameraPose
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.PredictivePreloadTelemetry
import app.linkpoint.core.scene.PredictiveTexturePreloader
import app.linkpoint.core.scene.PredictiveTextureUsage
import app.linkpoint.core.scene.PredictiveTextureUsageHint
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.Vec3
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

class PredictiveTexturePreloaderTest {
    private lateinit var tempRoot: File

    @Before
    fun setUp() {
        tempRoot = Files.createTempDirectory("linkpoint-predictive-tex-test").toFile()
    }

    @After
    fun tearDown() {
        tempRoot.deleteRecursively()
    }

    private fun solidTexEntry(texId: UUID): TextureEntry = TextureEntry(
        default =
        FaceAppearance(
            textureId = texId,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
        ),
        faces = emptyMap(),
    )

    @Test
    fun textureFetcherPreloadsLowResMipAndUpgradesWithoutSecondHttpDownload() = runBlocking {
        val checker128 = javaClass.getResourceAsStream("/mock/checker.j2k")!!.readBytes()
        val httpCalls = AtomicInteger(0)
        val http =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    httpCalls.incrementAndGet()
                    return HttpResponse(200, checker128)
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }

        val diskCache = DiskByteCache(File(tempRoot, "tex_cache"), initialMaxBytes = 4L * 1024L * 1024L)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher =
                TextureFetcher(
                    http = http,
                    scope = scope,
                    capability = { "https://sim.example/GetTexture" },
                    maxDimension = 512,
                    diskCache = diskCache,
                )
            val texId = UUID.randomUUID()

            // 1. Predictive low-res mip preload (32 px max) before object enters viewport.
            assertTrue(fetcher.requestMip(texId, targetMaxDimension = 32))
            assertFalse(
                "Duplicate predictive preload must be ignored",
                fetcher.requestMip(texId, targetMaxDimension = 32),
            )

            withTimeout(5_000) {
                while (fetcher.peekMip(texId) == null) delay(10)
            }
            val mip = fetcher.peekMip(texId)!!
            assertTrue("Preview mip should be flagged as isPreviewMip", mip.isPreviewMip)
            assertTrue(
                "128x128 preview mip should fit within 32px, was ${mip.width}x${mip.height}",
                maxOf(mip.width, mip.height) <= 32,
            )
            assertNull("Full-resolution texture should not be decoded yet", fetcher.peek(texId))
            assertEquals(mip, fetcher.peekBest(texId))
            assertEquals(1, httpCalls.get())
            assertEquals(1L, fetcher.preloadedMipCount)

            // 2. Object enters viewport: promote to full resolution reusing cached J2K bytes with zero extra HTTP calls.
            assertTrue(fetcher.request(texId))
            withTimeout(5_000) {
                while (fetcher.peek(texId) == null) delay(10)
            }
            val full = fetcher.peek(texId)!!
            assertFalse("Full texture must not be flagged as preview mip", full.isPreviewMip)
            assertEquals(128, full.width)
            assertEquals(128, full.height)
            assertEquals(
                "Promoting preview mip to full-res must not issue a second HTTP download",
                1,
                httpCalls.get(),
            )
            assertEquals(1L, fetcher.upgradedToFullCount)
            assertEquals(full, fetcher.peekBest(texId))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun textureFetcherSmallImagePromotesDirectlyWithoutRedundantDecode() = runBlocking {
        val rev5 = File(javaClass.getResource("/j2k/rev5.j2k")!!.toURI()).readBytes() // 61x37
        val httpCalls = AtomicInteger(0)
        val http =
            object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse {
                    httpCalls.incrementAndGet()
                    return HttpResponse(200, rev5)
                }

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val fetcher = TextureFetcher(http, scope, { "https://sim.example/GetTexture" }, maxDimension = 512)
            val texId = UUID.randomUUID()
            assertTrue(fetcher.requestMip(texId, targetMaxDimension = 64))
            withTimeout(5_000) {
                while (fetcher.peek(texId) == null) delay(10)
            }
            val direct = fetcher.peek(texId)!!
            assertFalse(
                "61x37 image already fits 64px target, so it promotes directly to full",
                direct.isPreviewMip,
            )
            assertEquals(61, direct.width)
            assertEquals(37, direct.height)
            assertEquals(1, httpCalls.get())
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun outerFrustumPreloadsPeripheralAndNearHaloObjectsWhileSkippingCenterAndFarBehind() {
        val preloader = PredictiveTexturePreloader()
        val store = SceneStore()
        val pose =
            CameraPose(
                eye = Vec3(0f, 0f, 20f),
                center = Vec3(1f, 0f, 20f), // looking along +X
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )

        val centerTex = UUID.randomUUID()
        val peripheralTex = UUID.randomUUID()
        val nearHaloTex = UUID.randomUUID()
        val farBehindTex = UUID.randomUUID()
        val distantPeripheralTex = UUID.randomUUID()

        // 1. Dead-center inside viewport (already handled by active viewport full-res sync).
        store.putForTest(SimObject(localId = 1L, position = Vec3(20f, 0f, 20f), textures = solidTexEntry(centerTex)))
        // 2. Just outside right edge of 60° FOV (~36° off-axis, inside expanded 92° outer frustum).
        store.putForTest(
            SimObject(localId = 2L, position = Vec3(20f, -15f, 20f), textures = solidTexEntry(peripheralTex)),
        )
        // 3. Close behind camera (10m <= 18m near proximity halo for instant 180° spin).
        store.putForTest(SimObject(localId = 3L, position = Vec3(-10f, 0f, 20f), textures = solidTexEntry(nearHaloTex)))
        // 4. Far behind camera (55m behind — outside both outer frustum and near halo).
        store.putForTest(
            SimObject(localId = 4L, position = Vec3(-55f, 0f, 20f), textures = solidTexEntry(farBehindTex)),
        )
        // 5. Mid-distant peripheral object (~45m away, outside 24m near band -> 32px preview mip).
        store.putForTest(
            SimObject(localId = 5L, position = Vec3(38f, -27f, 20f), textures = solidTexEntry(distantPeripheralTex)),
        )

        val (outerCount, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
            )

        val byId = plan.associateBy { it.textureId }
        assertTrue("Expected at least 3 outer predictive objects", outerCount >= 3)
        assertFalse("Center viewport prim should not consume outer preload budget", centerTex in byId)
        assertTrue("Peripheral prim just outside viewport edge must be preloaded", peripheralTex in byId)
        assertTrue("Near halo prim behind player must be preloaded", nearHaloTex in byId)
        assertFalse("Far-behind prim must not be preloaded", farBehindTex in byId)
        assertTrue("Mid-distant peripheral prim should be preloaded", distantPeripheralTex in byId)
        assertEquals(TextureFetcher.DEFAULT_PRELOAD_MIP_DIM, byId[nearHaloTex]!!.targetMaxDimension)
        assertEquals(TextureFetcher.MIN_PRELOAD_MIP_DIM, byId[distantPeripheralTex]!!.targetMaxDimension)
    }

    @Test
    fun avatarAssetsInOuterFrustumPrioritizeAheadOfWorldObjectsAndSkipHuds() {
        val preloader = PredictiveTexturePreloader()
        val store = SceneStore()
        val pose =
            CameraPose(
                eye = Vec3(0f, 0f, 20f),
                center = Vec3(1f, 0f, 20f),
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )

        val otherAvatarId = UUID.randomUUID()
        val bakedHeadTex = UUID.randomUUID()
        val gltfMatId = UUID.randomUUID()
        val gltfBaseTex = UUID.randomUUID()
        val hudTex = UUID.randomUUID()
        val worldPrimTex = UUID.randomUUID()

        // Nearby avatar positioned just outside right edge of viewport (~22m away).
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = otherAvatarId,
                pcode = PCode.AVATAR,
                position = Vec3(18f, -13f, 20f),
                textures =
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces =
                    mapOf(
                        AvatarTextureSlots.HEAD_BAKED to
                            FaceAppearance(bakedHeadTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    ),
                ),
            ),
        )
        // Body attachment carrying a glTF 2.0 PBR material.
        store.putForTest(
            SimObject(
                localId = 11L,
                fullId = UUID.randomUUID(),
                parentId = 10L,
                attachmentPoint = 1, // CHEST (body)
                materialIds = listOf(gltfMatId),
            ),
        )
        // HUD attachment on that avatar — must be skipped.
        store.putForTest(
            SimObject(
                localId = 12L,
                fullId = UUID.randomUUID(),
                parentId = 10L,
                attachmentPoint = 35, // HUD_CENTER
                textures = solidTexEntry(hudTex),
            ),
        )
        // World prim closer in near halo (8m away).
        store.putForTest(
            SimObject(
                localId = 20L,
                position = Vec3(-8f, 0f, 20f),
                textures = solidTexEntry(worldPrimTex),
            ),
        )

        val parsedMat = GltfMaterial(textures = mapOf(TextureSlot.BASE_COLOR to gltfBaseTex))
        val (_, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                peekMaterial = { if (it == gltfMatId) parsedMat else null },
            )

        val ids = plan.map { it.textureId }
        assertTrue(bakedHeadTex in ids)
        assertTrue(gltfBaseTex in ids)
        assertTrue(worldPrimTex in ids)
        assertFalse("HUD textures must never be preloaded", hudTex in ids)
        assertTrue(
            "Avatar baked skin must prioritize ahead of world prims",
            ids.indexOf(bakedHeadTex) < ids.indexOf(worldPrimTex),
        )
        assertTrue(
            "Avatar glTF PBR texture must prioritize ahead of world prims",
            ids.indexOf(gltfBaseTex) < ids.indexOf(worldPrimTex),
        )
        val avatarReq = plan.first { it.textureId == bakedHeadTex }
        assertEquals(TextureFetcher.AVATAR_PRELOAD_MIP_DIM, avatarReq.targetMaxDimension)
        assertTrue(avatarReq.isAvatarAsset)
    }

    @Test
    fun avatarPreloaderWarmsAllElevenBakedBomSlotsIncludingExtendedIndices() {
        val preloader = PredictiveTexturePreloader()
        val store = SceneStore()
        val pose =
            CameraPose(
                eye = Vec3(0f, 0f, 20f),
                center = Vec3(1f, 0f, 20f),
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )

        val bakedBySlot =
            mapOf(
                AvatarTextureSlots.HEAD_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.UPPER_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.LOWER_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.EYES_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.SKIRT_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.HAIR_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.LEFTARM_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.LEFTLEG_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX1_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX2_BAKED to UUID.randomUUID(),
                AvatarTextureSlots.AUX3_BAKED to UUID.randomUUID(),
            )
        val roundTrippedTe =
            TextureEntry.parse(
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces =
                    bakedBySlot.mapValues { (_, id) ->
                        FaceAppearance(id, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)
                    },
                ).serialize(),
            )!!

        store.putForTest(
            SimObject(
                localId = 42L,
                fullId = UUID.randomUUID(),
                pcode = PCode.AVATAR,
                position = Vec3(18f, -13f, 20f),
                textures = roundTrippedTe,
            ),
        )

        val (_, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
            )
        val plannedIds = plan.map { it.textureId }.toSet()
        for ((slot, texId) in bakedBySlot) {
            assertTrue("Expected baked slot $slot to be preloaded", texId in plannedIds)
        }
    }

    @Test
    fun cameraPanLookAheadPrioritizesObjectsInTurnDirectionAndRespectsToggleAndBatterySaver() {
        val preloader = PredictiveTexturePreloader(minIntervalMs = 100L)
        val store = SceneStore()
        val leftTex = UUID.randomUUID()
        val rightTex = UUID.randomUUID()

        // Symmetric objects ~47° off-axis (outside 30° half-FOV even after an 11° right pan, inside outer frustum).
        store.putForTest(SimObject(localId = 1L, position = Vec3(20f, 22f, 20f), textures = solidTexEntry(leftTex)))
        store.putForTest(SimObject(localId = 2L, position = Vec3(20f, -22f, 20f), textures = solidTexEntry(rightTex)))

        // Pass 1: camera facing +X.
        preloader.tick(
            pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f),
            aspect = 1.0f,
            viewportFovDegrees = 60f,
            drawDistanceMeters = 100f,
            scene = store,
            selfId = null,
            nowMs = 1_000L,
            requestMip = { _, _ -> false },
        )

        // Pass 2: camera panning right (toward -Y). Right-side object must rank ahead of left-side object!
        val requestedOrder = mutableListOf<Pair<UUID, Int>>()
        val queued =
            preloader.tick(
                pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(0.98f, -0.20f, 20f), Vec3(0f, 0f, 1f), 60f),
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 1_200L,
                requestMip = { id, dim ->
                    requestedOrder += id to dim
                    true
                },
            )
        assertTrue(queued.isNotEmpty())
        assertEquals("Object in camera pan direction must be preloaded first", rightTex, requestedOrder.first().first)
        assertTrue(preloader.telemetry.value.totalMipsQueued >= 1L)

        // Battery Saver caps world predictive mips to 32px and halves per-pass cap.
        val (_, bsPlan) =
            preloader.planPreloads(
                pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f),
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                batterySaver = true,
                maxRequests = PredictiveTexturePreloader.BATTERY_SAVER_MAX_REQUESTS_PER_PASS,
            )
        assertTrue(bsPlan.all { it.targetMaxDimension <= TextureFetcher.MIN_PRELOAD_MIP_DIM })

        // Disabling preloader stops scheduling and updates telemetry.
        preloader.enabled = false
        val disabledQueued =
            preloader.tick(
                pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f),
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 2_000L,
                requestMip = { _, _ -> true },
            )
        assertTrue(disabledQueued.isEmpty())
        assertFalse(preloader.telemetry.value.enabled)
    }

    @Test
    fun concurrentTickAndResetMotionAreThreadSafe() {
        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val store = SceneStore()
        for (i in 1..60) {
            store.putForTest(
                SimObject(
                    localId = i.toLong(),
                    position = Vec3(10f + (i % 20) * 2f, -15f - (i % 10), 20f),
                    textures = solidTexEntry(UUID.randomUUID()),
                ),
            )
        }

        val errors = java.util.concurrent.CopyOnWriteArrayList<Throwable>()
        val startLatch = java.util.concurrent.CountDownLatch(1)
        val threads =
            (0 until 4).map { idx ->
                Thread {
                    try {
                        startLatch.await()
                        for (iter in 0 until 80) {
                            val yaw = (iter + idx) * 0.05f
                            val pose =
                                CameraPose(
                                    eye = Vec3(0f, 0f, 20f),
                                    center = Vec3(kotlin.math.cos(yaw), kotlin.math.sin(yaw), 20f),
                                    up = Vec3(0f, 0f, 1f),
                                    fovYDegrees = 60f,
                                )
                            preloader.tick(
                                pose = pose,
                                aspect = 1.0f,
                                viewportFovDegrees = 60f,
                                drawDistanceMeters = 96f,
                                scene = store,
                                selfId = null,
                                nowMs = 1_000L + iter * 150L,
                                requestMip = { _, _ -> true },
                            )
                            if (iter % 13 == 0) {
                                preloader.resetMotion()
                            }
                        }
                    } catch (t: Throwable) {
                        errors.add(t)
                    }
                }.apply { start() }
            }
        startLatch.countDown()
        threads.forEach { it.join(5_000L) }
        assertTrue("Expected zero concurrency errors, got: $errors", errors.isEmpty())
        assertTrue(preloader.telemetry.value.totalMipsQueued > 0L)
    }

    @Test
    fun indexedPlanPreloadsWorkIsBoundedByOuterZoneNotSceneSizeAt5292And15000Objects() {
        fun benchmarkScene(
            totalObjects: Int,
            avatarCount: Int,
            attachmentsPerAvatar: Int,
        ): Int {
            val store = SceneStore()
            val rng = java.util.Random(42L + totalObjects)
            var nextId = 1L

            // Add avatars + non-HUD body attachments distributed across the 256x256m region.
            for (a in 0 until avatarCount) {
                val avId = nextId++
                val ax = 20f + rng.nextFloat() * 216f
                val ay = 20f + rng.nextFloat() * 216f
                val az = 22f + rng.nextFloat() * 6f
                store.putForTest(
                    SimObject(
                        localId = avId,
                        fullId = UUID(0L, avId),
                        pcode = PCode.AVATAR,
                        position = Vec3(ax, ay, az),
                        textures = solidTexEntry(UUID(1L, avId)),
                    ),
                )
                for (att in 0 until attachmentsPerAvatar) {
                    val attId = nextId++
                    store.putForTest(
                        SimObject(
                            localId = attId,
                            fullId = UUID(2L, attId),
                            parentId = avId,
                            attachmentPoint = 1,
                            textures = solidTexEntry(UUID(3L, attId)),
                        ),
                    )
                }
            }

            // Fill remaining objects with world prims spread across a 256x256m region.
            while (nextId <= totalObjects) {
                val id = nextId++
                val px = rng.nextFloat() * 256f
                val py = rng.nextFloat() * 256f
                val pz = 20f + rng.nextFloat() * 40f
                store.putForTest(
                    SimObject(
                        localId = id,
                        fullId = UUID(4L, id),
                        position = Vec3(px, py, pz),
                        scale = Vec3(1.5f, 1.5f, 1.5f),
                        textures = solidTexEntry(UUID(5L, id)),
                    ),
                )
            }

            val preloader = PredictiveTexturePreloader()
            val pose =
                CameraPose(
                    eye = Vec3(128f, 128f, 25f),
                    center = Vec3(129f, 128f, 25f),
                    up = Vec3(0f, 0f, 1f),
                    fovYDegrees = 60f,
                )

            // Deterministic algorithmic bound, independent of wall clock: count how many
            // textures planPreloads actually considers (one isTextureAlreadyReadyOrQueued
            // call per considered texture) and how many world candidates the SpatialOctree
            // returns, then double the scene with prims parked in the region corners —
            // every one >135 m from the camera, far outside the ~75.5 m outer predictive
            // range (64 m draw x 1.18). An indexed query prunes them, so the evaluated
            // candidate count, considered-texture count, outer-zone count, and plan must
            // remain identical.
            fun countedPlan(): Triple<Int, Int, List<app.linkpoint.core.scene.PredictiveTextureRequest>> {
                val considered = AtomicInteger(0)
                val (outerCount, plan) =
                    preloader.planPreloads(
                        pose = pose,
                        aspect = 1.6f,
                        viewportFovDegrees = 60f,
                        drawDistanceMeters = 64f,
                        scene = store,
                        selfId = null,
                        isTextureAlreadyReadyOrQueued = {
                            considered.incrementAndGet()
                            false
                        },
                    )
                return Triple(considered.get(), outerCount, plan)
            }

            val (consideredBefore, outerBefore, planBefore) = countedPlan()
            val evaluatedBefore = preloader.lastEvaluatedWorldCandidates
            assertTrue("Expected outer-zone objects in $totalObjects-object region", outerBefore > 0)
            assertTrue("Expected preload requests in $totalObjects-object region", planBefore.isNotEmpty())
            assertTrue(
                "Expected considered textures ($consideredBefore) to stay below scene size ($totalObjects)",
                consideredBefore < totalObjects,
            )
            assertTrue(
                "Expected plan size ${planBefore.size} <= per-pass cap " +
                    "${PredictiveTexturePreloader.DEFAULT_MAX_REQUESTS_PER_PASS}",
                planBefore.size <= PredictiveTexturePreloader.DEFAULT_MAX_REQUESTS_PER_PASS,
            )

            repeat(totalObjects) { i ->
                val id = nextId++
                // Deterministic spread over the four 32x32 m region corners.
                val cornerX = if (i % 2 == 0) 0f else 224f
                val cornerY = if ((i / 2) % 2 == 0) 0f else 224f
                store.putForTest(
                    SimObject(
                        localId = id,
                        fullId = UUID(6L, id),
                        position =
                        Vec3(
                            cornerX + (i % 32).toFloat(),
                            cornerY + ((i / 32) % 32).toFloat(),
                            25f,
                        ),
                        scale = Vec3(1.5f, 1.5f, 1.5f),
                        textures = solidTexEntry(UUID(7L, id)),
                    ),
                )
            }

            val (consideredAfter, outerAfter, planAfter) = countedPlan()
            val evaluatedAfter = preloader.lastEvaluatedWorldCandidates
            assertEquals(
                "Doubling the scene with out-of-range prims must not grow evaluated world candidates",
                evaluatedBefore,
                evaluatedAfter,
            )
            assertEquals(
                "Doubling the scene with out-of-range prims must not grow considered textures",
                consideredBefore,
                consideredAfter,
            )
            assertEquals("Outer-zone count must not grow with out-of-range prims", outerBefore, outerAfter)
            assertEquals("Plan must not change when out-of-range prims are added", planBefore, planAfter)

            return evaluatedBefore
        }

        val evaluated5292 = benchmarkScene(totalObjects = 5_292, avatarCount = 6, attachmentsPerAvatar = 183)
        val evaluated15000 = benchmarkScene(totalObjects = 15_000, avatarCount = 12, attachmentsPerAvatar = 100)
        assertTrue(
            "Expected spatial octree pruning at 5,292 objects to evaluate < 25% of scene, evaluated $evaluated5292",
            evaluated5292 in 1 until (5_292 / 4),
        )
        assertTrue(
            "Expected spatial octree pruning at 15,000 objects to evaluate < 25% of scene, evaluated $evaluated15000",
            evaluated15000 in 1 until (15_000 / 4),
        )
        // Scaling objects ~2.8x across the full region must keep evaluated candidates bounded
        // well below the unpruned scene size.
        assertTrue(
            "Expected evaluated candidates at 15,000 objects ($evaluated15000) to stay below 5,292 total scene size",
            evaluated15000 < 5_292,
        )
    }

    @Test
    fun telemetryDoesNotEmitWhenConsecutiveTicksProduceIdenticalCounters() = runBlocking {
        val preloader = PredictiveTexturePreloader(minIntervalMs = 100L)
        val store = SceneStore()
        val pose =
            CameraPose(
                eye = Vec3(0f, 0f, 20f),
                center = Vec3(1f, 0f, 20f),
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )

        val emissions = java.util.concurrent.CopyOnWriteArrayList<PredictivePreloadTelemetry>()
        val collectJob =
            launch(Dispatchers.Unconfined) {
                preloader.telemetry.collect { emissions += it }
            }
        try {
            // Initial default state.
            assertEquals(1, emissions.size)

            // Consecutive ticks on an empty scene (all counters stay 0, enabled stays true) must not emit.
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 1_000L,
                requestMip = { _, _ -> false },
            )
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 1_500L,
                requestMip = { _, _ -> false },
            )
            assertEquals("Empty scene ticks with unchanged counters must not emit", 1, emissions.size)
            assertEquals(0L, preloader.telemetry.value.lastPassTimestampMs)

            // Add an outer-zone object and queue 1 mip: counters change -> emits once.
            val peripheralTex = UUID.randomUUID()
            store.putForTest(
                SimObject(localId = 1L, position = Vec3(20f, -15f, 20f), textures = solidTexEntry(peripheralTex)),
            )
            var decodedCount = 0L
            var upgradedCount = 0L
            val queued1 =
                preloader.tick(
                    pose = pose,
                    aspect = 1.0f,
                    viewportFovDegrees = 60f,
                    drawDistanceMeters = 100f,
                    scene = store,
                    selfId = null,
                    nowMs = 2_000L,
                    requestMip = { _, _ -> true },
                    decodedMipsCount = { decodedCount },
                    upgradedMipsCount = { upgradedCount },
                )
            assertEquals(1, queued1.size)
            assertEquals(2, emissions.size)
            assertEquals(2_000L, preloader.telemetry.value.lastPassTimestampMs)

            // Next pass queues 0 mips (queuedThisPass changes 1 -> 0): emits once.
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 2_500L,
                isTextureAlreadyReadyOrQueued = { true },
                requestMip = { _, _ -> false },
                decodedMipsCount = { decodedCount },
                upgradedMipsCount = { upgradedCount },
            )
            assertEquals(3, emissions.size)
            assertEquals(0, preloader.telemetry.value.queuedThisPass)
            assertEquals(2_500L, preloader.telemetry.value.lastPassTimestampMs)

            // Subsequent ticks with identical counters must NOT emit despite advancing nowMs.
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 3_000L,
                isTextureAlreadyReadyOrQueued = { true },
                requestMip = { _, _ -> false },
                decodedMipsCount = { decodedCount },
                upgradedMipsCount = { upgradedCount },
            )
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 3_500L,
                isTextureAlreadyReadyOrQueued = { true },
                requestMip = { _, _ -> false },
                decodedMipsCount = { decodedCount },
                upgradedMipsCount = { upgradedCount },
            )
            assertEquals(
                "Consecutive ticks with identical counters must not emit new telemetry states",
                3,
                emissions.size,
            )
            assertEquals(2_500L, preloader.telemetry.value.lastPassTimestampMs)

            // Once a counter changes (decoded increments), telemetry emits again.
            decodedCount = 1L
            preloader.tick(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                nowMs = 4_000L,
                isTextureAlreadyReadyOrQueued = { true },
                requestMip = { _, _ -> false },
                decodedMipsCount = { decodedCount },
                upgradedMipsCount = { upgradedCount },
            )
            assertEquals(4, emissions.size)
            assertEquals(1L, preloader.telemetry.value.totalMipsDecoded)
            assertEquals(4_000L, preloader.telemetry.value.lastPassTimestampMs)
        } finally {
            collectJob.cancel()
        }
    }

    @Test
    fun planPreloadsEmitsPerSlotColorSpaceAndRgb565UsageHints() {
        val store = SceneStore()
        val pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f)

        val bakedHead = UUID.randomUUID()
        val litDefaultTex = UUID.randomUUID()
        val fullbrightFaceTex = UUID.randomUUID()
        val pbrBaseTex = UUID.randomUUID()
        val pbrEmissiveTex = UUID.randomUUID()
        val pbrNormalTex = UUID.randomUUID()
        val pbrMrTex = UUID.randomUUID()
        val matId = UUID.randomUUID()

        val avatarId = UUID.randomUUID()
        val avatar =
            SimObject(
                localId = 10L,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                position = Vec3(-6f, 0f, 20f),
                textures =
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.NULL_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = mapOf(AvatarTextureSlots.HEAD_BAKED to FaceAppearance(bakedHead, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f)),
                ),
            )
        store.putForTest(avatar)

        val prim =
            SimObject(
                localId = 11L,
                fullId = UUID.randomUUID(),
                position = Vec3(-8f, 0f, 20f),
                textures =
                TextureEntry(
                    default = FaceAppearance(litDefaultTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = false),
                    faces =
                    mapOf(
                        1 to FaceAppearance(fullbrightFaceTex, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = true),
                    ),
                ),
                materialIds = listOf(matId),
            )
        store.putForTest(prim)

        val pbrMaterial =
            GltfMaterial(
                textures =
                mapOf(
                    TextureSlot.BASE_COLOR to pbrBaseTex,
                    TextureSlot.EMISSIVE to pbrEmissiveTex,
                    TextureSlot.NORMAL to pbrNormalTex,
                    TextureSlot.METALLIC_ROUGHNESS to pbrMrTex,
                ),
            )

        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val (_, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 96f,
                scene = store,
                selfId = null,
                peekMaterial = { id -> if (id == matId) pbrMaterial else null },
                maxRequests = 16,
            )
        val hintsById = plan.associate { it.textureId to it.usageHint }

        assertEquals(PredictiveTextureUsageHint.SRGB_COLOR, hintsById[bakedHead])
        assertEquals(PredictiveTextureUsageHint.SRGB_COLOR, hintsById[litDefaultTex])
        assertEquals(PredictiveTextureUsageHint.SRGB_COLOR, hintsById[pbrBaseTex])
        assertEquals(PredictiveTextureUsageHint.SRGB_COLOR, hintsById[pbrEmissiveTex])
        assertEquals(PredictiveTextureUsageHint.LINEAR_COLOR, hintsById[fullbrightFaceTex])
        assertEquals(PredictiveTextureUsageHint.LINEAR_DATA, hintsById[pbrNormalTex])
        assertEquals(PredictiveTextureUsageHint.LINEAR_DATA, hintsById[pbrMrTex])

        assertTrue(hintsById[bakedHead]!!.wantsSrgb)
        assertFalse(hintsById[bakedHead]!!.wantsLinear)
        assertTrue(hintsById[bakedHead]!!.allowCompactRgb565)

        assertFalse(hintsById[fullbrightFaceTex]!!.wantsSrgb)
        assertTrue(hintsById[fullbrightFaceTex]!!.wantsLinear)
        assertTrue(hintsById[fullbrightFaceTex]!!.allowCompactRgb565)

        assertFalse(hintsById[pbrNormalTex]!!.wantsSrgb)
        assertTrue(hintsById[pbrNormalTex]!!.wantsLinear)
        assertFalse(hintsById[pbrNormalTex]!!.allowCompactRgb565)
        assertFalse(hintsById[pbrMrTex]!!.allowCompactRgb565)
    }

    @Test
    fun planPreloadsMergesMultiRoleHintsWithoutDroppingColorSpacesOrRelaxingRgb565() {
        val store = SceneStore()
        val pose = CameraPose(Vec3(0f, 0f, 20f), Vec3(1f, 0f, 20f), Vec3(0f, 0f, 1f), 60f)

        val sharedColorAndFullbright = UUID.randomUUID()
        val sharedLitAndNormal = UUID.randomUUID()
        val sharedFullbrightAndMr = UUID.randomUUID()
        val matId = UUID.randomUUID()

        val prim =
            SimObject(
                localId = 20L,
                fullId = UUID.randomUUID(),
                position = Vec3(-7f, 0f, 20f),
                textures =
                TextureEntry(
                    default = FaceAppearance(sharedColorAndFullbright, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = false),
                    faces =
                    mapOf(
                        1 to FaceAppearance(sharedColorAndFullbright, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = true),
                        2 to FaceAppearance(sharedLitAndNormal, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = false),
                        3 to FaceAppearance(sharedFullbrightAndMr, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f, fullbright = true),
                    ),
                ),
                materialIds = listOf(matId),
            )
        store.putForTest(prim)

        val pbrMaterial =
            GltfMaterial(
                textures =
                mapOf(
                    TextureSlot.NORMAL to sharedLitAndNormal,
                    TextureSlot.METALLIC_ROUGHNESS to sharedFullbrightAndMr,
                ),
            )

        val preloader = PredictiveTexturePreloader(minIntervalMs = 0L)
        val (_, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 96f,
                scene = store,
                selfId = null,
                peekMaterial = { id -> if (id == matId) pbrMaterial else null },
                maxRequests = 16,
            )
        val hintsById = plan.associate { it.textureId to it.usageHint }

        val cfHint = hintsById[sharedColorAndFullbright]!!
        assertTrue("Merged lit+fullbright must keep SRGB", cfHint.wantsSrgb)
        assertTrue("Merged lit+fullbright must keep LINEAR", cfHint.wantsLinear)
        assertTrue("Merged lit+fullbright keeps RGB565 allowed", cfHint.allowCompactRgb565)

        val lnHint = hintsById[sharedLitAndNormal]!!
        assertTrue("Merged lit+normal must keep SRGB", lnHint.wantsSrgb)
        assertTrue("Merged lit+normal must keep LINEAR", lnHint.wantsLinear)
        assertFalse("Merged lit+normal must not relax disabled RGB565", lnHint.allowCompactRgb565)
        assertFalse("Merged lit+normal linear slot must keep RGB565 disabled", lnHint.allowCompactRgb565ForLinear)

        val fmHint = hintsById[sharedFullbrightAndMr]!!
        assertFalse("Merged fullbright+metallicRoughness should not add SRGB", fmHint.wantsSrgb)
        assertTrue("Merged fullbright+metallicRoughness must keep LINEAR", fmHint.wantsLinear)
        assertFalse("Merged fullbright+metallicRoughness must not relax disabled RGB565", fmHint.allowCompactRgb565)
    }

    @Test
    fun planPreloadsClassifiesColorAndLinearDataTextureUsage() {
        val preloader = PredictiveTexturePreloader()
        val store = SceneStore()
        val pose =
            CameraPose(
                eye = Vec3(0f, 0f, 20f),
                center = Vec3(1f, 0f, 20f),
                up = Vec3(0f, 0f, 1f),
                fovYDegrees = 60f,
            )

        val bakedHeadTex = UUID.randomUUID()
        val diffuseTex = UUID.randomUUID()
        val baseColorTex = UUID.randomUUID()
        val emissiveTex = UUID.randomUUID()
        val normalTex = UUID.randomUUID()
        val mrTex = UUID.randomUUID()
        val materialId = UUID.randomUUID()

        val avatarId = UUID.randomUUID()
        store.putForTest(
            SimObject(
                localId = 10L,
                fullId = avatarId,
                pcode = PCode.AVATAR,
                position = Vec3(-8f, 0f, 20f),
                textures =
                TextureEntry(
                    default = FaceAppearance(FaceAppearance.BLANK_ID, floatArrayOf(1f, 1f, 1f, 1f), 1f, 1f, 0f),
                    faces = mapOf(
                        AvatarTextureSlots.HEAD_BAKED to FaceAppearance(
                            bakedHeadTex,
                            floatArrayOf(1f, 1f, 1f, 1f),
                            1f,
                            1f,
                            0f,
                        ),
                    ),
                ),
            ),
        )
        store.putForTest(
            SimObject(
                localId = 11L,
                position = Vec3(-9f, 2f, 20f),
                textures = solidTexEntry(diffuseTex),
                materialIds = listOf(materialId),
            ),
        )

        val pbrMaterial =
            GltfMaterial(
                textures = mapOf(
                    TextureSlot.BASE_COLOR to baseColorTex,
                    TextureSlot.EMISSIVE to emissiveTex,
                    TextureSlot.NORMAL to normalTex,
                    TextureSlot.METALLIC_ROUGHNESS to mrTex,
                ),
            )

        val (_, plan) =
            preloader.planPreloads(
                pose = pose,
                aspect = 1.0f,
                viewportFovDegrees = 60f,
                drawDistanceMeters = 100f,
                scene = store,
                selfId = null,
                peekMaterial = { id -> if (id == materialId) pbrMaterial else null },
                maxRequests = 16,
            )

        val usageById = plan.associate { it.textureId to it.usage }
        assertEquals(PredictiveTextureUsage.SRGB_COLOR, usageById[bakedHeadTex])
        assertEquals(PredictiveTextureUsage.SRGB_COLOR, usageById[diffuseTex])
        assertEquals(PredictiveTextureUsage.SRGB_COLOR, usageById[baseColorTex])
        assertEquals(PredictiveTextureUsage.SRGB_COLOR, usageById[emissiveTex])
        assertEquals(PredictiveTextureUsage.LINEAR_DATA, usageById[normalTex])
        assertEquals(PredictiveTextureUsage.LINEAR_DATA, usageById[mrTex])
    }
}
