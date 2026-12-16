package app.linkpoint.viewer.world

import app.linkpoint.core.DeviceTier
import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.image.TextureData
import app.linkpoint.core.image.TextureEviction
import app.linkpoint.core.image.TextureFetcher
import app.linkpoint.core.image.TexturePixelFormat
import app.linkpoint.core.model.TerrainInfo
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.ObjectMediaPlayback.MediaFrame
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.terrain.TerrainComposition
import app.linkpoint.viewer.world.gles.handleGlesTerrainDetailTextureDestroy
import app.linkpoint.viewer.world.gles.reconcileGlesTerrainDetailSlots
import app.linkpoint.viewer.world.gles.resolveGlesTerrainDetailTextureIds
import app.linkpoint.viewer.world.shared.SharedRenderResourcePool
import app.linkpoint.viewer.world.shared.SharedTextureCacheCoordinator
import app.linkpoint.viewer.world.shared.SharedTextureEntry
import app.linkpoint.viewer.world.shared.TextureCacheBackend
import app.linkpoint.viewer.world.shared.TextureColorSpace
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Unit tests for UUID-tracked terrain detail texture lifecycle across both Filament ([TerrainRenderer])
 * and OpenGL ES ([app.linkpoint.viewer.world.gles.GlesEnvironmentPasses]):
 * - region teleport UUID changes (immediate fallback while pending, then bind when ready),
 * - `NULL_ID` fallback reset,
 * - preview-mip promotion (both via polling and via `onBeforeDestroyTexture` replacement),
 * - VRAM LRU eviction (`onBeforeDestroyTexture` with `null` replacement) and subsequent re-fetch,
 * - GLES pre-destroy hook ordering and wiring regression guards.
 */
class TerrainDetailLifecycleTest {

    private class FakeTex(val label: String)

    private val uuidA = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val uuidB = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val uuidC = UUID.fromString("33333333-3333-3333-3333-333333333333")
    private val uuidD = UUID.fromString("44444444-4444-4444-4444-444444444444")
    private val uuidE = UUID.fromString("55555555-5555-5555-5555-555555555555")

    private fun glesFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/gles/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/gles/$name"),
        )
        val f = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return f.readText()
    }

    @Test
    fun filamentDetailSlotsResetOnRegionTeleportAndNullId() {
        val white = FakeTex("white")
        val texA = FakeTex("A")
        val texE = FakeTex("E")
        val applied = BooleanArray(4)
        val boundTex = arrayOfNulls<FakeTex>(4)
        val ids = arrayOfNulls<UUID>(4)
        val isPreview = BooleanArray(4)
        val samplerBindings = Array<FakeTex>(4) { white }
        val unboundIds = mutableListOf<UUID>()
        var detailUseUpdates = 0

        val cache = mutableMapOf<UUID, Pair<FakeTex, Boolean>>(
            uuidA to (texA to false),
        )

        fun tick(slotIds: List<UUID>) {
            reconcileTerrainDetailSlots(
                detailTextureIds = slotIds,
                detailApplied = applied,
                detailTex = boundTex,
                detailIds = ids,
                detailIsPreview = isPreview,
                fallbackTexture = white,
                resolveTexture = { cache[it] },
                bindSlot = { slot, texture -> samplerBindings[slot] = texture },
                updateDetailUse = { detailUseUpdates++ },
                onUnbindTexture = { unboundIds.add(it) },
            )
        }

        // Initial region binds slot 0.
        tick(listOf(uuidA, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertTrue(applied[0])
        assertSame(texA, boundTex[0])
        assertSame(texA, samplerBindings[0])
        assertEquals(uuidA, ids[0])
        assertFalse(isPreview[0])
        assertEquals(1, detailUseUpdates)
        assertTrue(unboundIds.isEmpty())

        // Region teleport: slot 0 changes to uuidE which is still downloading (not in cache yet).
        tick(listOf(uuidE, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertFalse("Old region texture must be cleared while new UUID downloads", applied[0])
        assertNull(boundTex[0])
        assertSame("Sampler must reset to fallback white texture", white, samplerBindings[0])
        assertEquals(uuidE, ids[0])
        assertEquals(2, detailUseUpdates)
        assertEquals(listOf(uuidA), unboundIds)

        // New region texture finishes uploading.
        cache[uuidE] = texE to false
        tick(listOf(uuidE, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertTrue(applied[0])
        assertSame(texE, boundTex[0])
        assertSame(texE, samplerBindings[0])
        assertEquals(uuidE, ids[0])
        assertEquals(3, detailUseUpdates)
        assertEquals(listOf(uuidA), unboundIds)

        // Slot becomes NULL_ID -> resets to fallback.
        tick(listOf(FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertFalse(applied[0])
        assertNull(boundTex[0])
        assertSame(white, samplerBindings[0])
        assertNull(ids[0])
        assertFalse(isPreview[0])
        assertEquals(4, detailUseUpdates)
        assertEquals(listOf(uuidA, uuidE), unboundIds)
    }

    @Test
    fun filamentDetailSlotsPromotePreviewMipsAndHandleEviction() {
        val white = FakeTex("white")
        val previewA = FakeTex("A_preview")
        val fullA = FakeTex("A_full")
        val previewB = FakeTex("B_preview")
        val fullB = FakeTex("B_full")
        val applied = BooleanArray(4)
        val boundTex = arrayOfNulls<FakeTex>(4)
        val ids = arrayOfNulls<UUID>(4)
        val isPreview = BooleanArray(4)
        val samplerBindings = Array<FakeTex>(4) { white }
        val lookups = mutableListOf<UUID>()

        val cache = mutableMapOf<UUID, Pair<FakeTex, Boolean>>(
            uuidA to (previewA to true),
            uuidB to (previewB to true),
        )

        fun tick(slotIds: List<UUID>) {
            reconcileTerrainDetailSlots(
                detailTextureIds = slotIds,
                detailApplied = applied,
                detailTex = boundTex,
                detailIds = ids,
                detailIsPreview = isPreview,
                fallbackTexture = white,
                resolveTexture = { id ->
                    lookups.add(id)
                    cache[id]
                },
                bindSlot = { slot, texture -> samplerBindings[slot] = texture },
                updateDetailUse = {},
            )
        }

        // Bind preview mips on slots 0, 1, and 2 (slots 1 and 2 share uuidB).
        val slots = listOf(uuidA, uuidB, uuidB, FaceAppearance.NULL_ID)
        tick(slots)
        assertTrue(applied[0] && isPreview[0])
        assertTrue(applied[1] && isPreview[1])
        assertTrue(applied[2] && isPreview[2])
        assertSame(previewA, samplerBindings[0])
        assertSame(previewB, samplerBindings[1])
        assertSame(previewB, samplerBindings[2])

        // Promote slot 0 via polling when cache upgrades uuidA to full-res.
        cache[uuidA] = fullA to false
        tick(slots)
        assertSame(fullA, boundTex[0])
        assertSame(fullA, samplerBindings[0])
        assertFalse("Promoted slot must clear preview flag", isPreview[0])

        // Promote slots 1 & 2 via onBeforeDestroyTexture replacement callback.
        handleTerrainDetailTextureDestroy(
            oldTexture = previewB,
            replacement = fullB,
            detailApplied = applied,
            detailTex = boundTex,
            detailIds = ids,
            detailIsPreview = isPreview,
            fallbackTexture = white,
            bindSlot = { slot, texture -> samplerBindings[slot] = texture },
            updateDetailUse = {},
        )
        assertSame(fullB, boundTex[1])
        assertSame(fullB, boundTex[2])
        assertSame(fullB, samplerBindings[1])
        assertSame(fullB, samplerBindings[2])
        assertTrue(applied[1] && applied[2])
        assertFalse(isPreview[1] || isPreview[2])
        assertEquals(uuidB, ids[1])
        assertEquals(uuidB, ids[2])

        // All three slots are now full-res; next tick must not query cache at all.
        lookups.clear()
        tick(slots)
        assertTrue("Full-res bound slots should skip cache lookup", lookups.isEmpty())

        // Evict fullA (replacement == null) -> slot 0 clears to white and null UUID.
        cache.remove(uuidA)
        handleTerrainDetailTextureDestroy(
            oldTexture = fullA,
            replacement = null,
            detailApplied = applied,
            detailTex = boundTex,
            detailIds = ids,
            detailIsPreview = isPreview,
            fallbackTexture = white,
            bindSlot = { slot, texture -> samplerBindings[slot] = texture },
            updateDetailUse = {},
        )
        assertFalse(applied[0])
        assertNull(boundTex[0])
        assertNull(ids[0])
        assertFalse(isPreview[0])
        assertSame(white, samplerBindings[0])

        // Re-uploading uuidA rebinds slot 0 on the next tick.
        val reloadedA = FakeTex("A_reloaded")
        cache[uuidA] = reloadedA to false
        tick(slots)
        assertTrue(applied[0])
        assertSame(reloadedA, boundTex[0])
        assertSame(reloadedA, samplerBindings[0])
        assertEquals(uuidA, ids[0])
    }

    @Test
    fun glesDetailSlotsHandleTeleportNullIdPreviewPromotionAndEviction() {
        val glIds = IntArray(4)
        val applied = BooleanArray(4)
        val ids = arrayOfNulls<UUID>(4)
        val isPreview = BooleanArray(4)
        val lookups = mutableListOf<UUID>()

        val cache = mutableMapOf<UUID, Pair<Int, Boolean>>(
            uuidA to (101 to true),
            uuidB to (201 to true),
            uuidC to (301 to false),
        )

        fun tick(slotIds: List<UUID>) {
            reconcileGlesTerrainDetailSlots(
                detailTextureIds = slotIds,
                detailGlIds = glIds,
                detailApplied = applied,
                detailIds = ids,
                detailIsPreview = isPreview,
                resolveTexture = { id ->
                    lookups.add(id)
                    cache[id]
                },
            )
        }

        val initialSlots = listOf(uuidA, uuidB, uuidC, FaceAppearance.NULL_ID)
        tick(initialSlots)
        assertArrayEquals(intArrayOf(101, 201, 301, 0), glIds)
        assertArrayEquals(booleanArrayOf(true, true, true, false), applied)
        assertArrayEquals(booleanArrayOf(true, true, false, false), isPreview)

        // Promote uuidA via polling.
        cache[uuidA] = 102 to false
        tick(initialSlots)
        assertEquals(102, glIds[0])
        assertTrue(applied[0])
        assertFalse(isPreview[0])

        // Promote uuidB via onBeforeDestroyTexture replacement.
        handleGlesTerrainDetailTextureDestroy(
            oldGlId = 201,
            replacementGlId = 202,
            detailGlIds = glIds,
            detailApplied = applied,
            detailIds = ids,
            detailIsPreview = isPreview,
        )
        assertEquals(202, glIds[1])
        assertTrue(applied[1])
        assertFalse(isPreview[1])
        assertEquals(uuidB, ids[1])

        // All active slots are full-res -> no redundant lookups.
        lookups.clear()
        tick(initialSlots)
        assertTrue("Full-res GLES slots should skip cache lookup", lookups.isEmpty())

        // Evict uuidC (glId 301) -> resets slot 2 to 0 / false / null.
        cache.remove(uuidC)
        handleGlesTerrainDetailTextureDestroy(
            oldGlId = 301,
            replacementGlId = null,
            detailGlIds = glIds,
            detailApplied = applied,
            detailIds = ids,
            detailIsPreview = isPreview,
        )
        assertEquals(0, glIds[2])
        assertFalse(applied[2])
        assertNull(ids[2])
        assertFalse(isPreview[2])

        // Region teleport: slot 0 changes to pending uuidD, slot 1 becomes NULL_ID.
        val teleportSlots = listOf(uuidD, FaceAppearance.NULL_ID, uuidC, FaceAppearance.NULL_ID)
        tick(teleportSlots)
        assertEquals("Pending teleport texture must clear stale GL ID", 0, glIds[0])
        assertFalse(applied[0])
        assertEquals(uuidD, ids[0])
        assertEquals("NULL_ID must clear GL ID", 0, glIds[1])
        assertFalse(applied[1])
        assertNull(ids[1])

        // Once uuidD finishes uploading, it binds cleanly.
        cache[uuidD] = 401 to false
        tick(teleportSlots)
        assertEquals(401, glIds[0])
        assertTrue(applied[0])
        assertFalse(isPreview[0])
    }

    @Test
    fun glesTextureCacheNotifiesBeforeEveryRuntimeDeleteAndWorldRendererWiresHook() {
        val cacheSrc = glesFile("GlesTextureCache.kt")
        assertTrue("GlesTextureCache declares onBeforeDestroyTexture", cacheSrc.contains("var onBeforeDestroyTexture:"))
        val hookMatches = Regex("""onBeforeDestroyTexture\?\.invoke\(""").findAll(cacheSrc).map { it.range.first }.toList()
        val deleteMatches = Regex("""deleteGlTexture\(""").findAll(cacheSrc).map { it.range.first }.toList()
        assertTrue("Expected at least 4 pre-destroy notifications in GlesTextureCache, found ${hookMatches.size}", hookMatches.size >= 4)
        assertTrue("Expected at least 4 deleteGlTexture calls in GlesTextureCache, found ${deleteMatches.size}", deleteMatches.size >= 4)
        for (i in 0 until 4) {
            assertTrue(
                "Pre-destroy notification #$i must precede deleteGlTexture #$i",
                hookMatches[i] < deleteMatches[i],
            )
        }

        val rendererSrc = glesFile("GlesWorldRenderer.kt")
        assertTrue(
            "GlesWorldRenderer wires texCache.onBeforeDestroyTexture",
            rendererSrc.contains("texCache.onBeforeDestroyTexture ="),
        )
        assertTrue(
            "GlesWorldRenderer forwards pre-destroy hook to env.onBeforeDestroyTexture",
            rendererSrc.contains("env.onBeforeDestroyTexture(oldGlId, replacementGlId)"),
        )
    }

    @Test
    fun filamentFallbackColorsPreLinearizeWithDynamicShSrgbToLinear() {
        for (layer in TerrainComposition.FALLBACK_COLORS.indices) {
            val srgb = TerrainComposition.FALLBACK_COLORS[layer]
            val linear = linearizeTerrainFallbackColor(srgb)
            assertEquals("Layer $layer fallback must have 3 channels", 3, linear.size)
            for (channel in 0..2) {
                val expected = DynamicSH.srgbToLinear(srgb[channel].toDouble()).toFloat()
                assertEquals(
                    "Layer $layer channel $channel must match DynamicSH.srgbToLinear",
                    expected,
                    linear[channel],
                    1e-6f,
                )
            }
        }
        val boundary = linearizeTerrainFallbackColor(floatArrayOf(0f, 0.04045f, 1f))
        assertEquals(0f, boundary[0], 1e-6f)
        assertEquals(DynamicSH.srgbToLinear(0.04045).toFloat(), boundary[1], 1e-6f)
        assertEquals(1f, boundary[2], 1e-6f)
    }

    @Test
    fun filamentDetailTexturesUseSrgbAndShareSingleCoordinatorUploadWithLitPrims() {
        assertEquals(TextureColorSpace.SRGB, TERRAIN_DETAIL_COLOR_SPACE)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val pool = SharedRenderResourcePool()
        try {
            val dummyHttp = object : Http {
                override suspend fun get(
                    url: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))

                override suspend fun post(
                    url: String,
                    body: ByteArray,
                    contentType: String,
                    headers: Map<String, String>,
                    timeoutMs: Int,
                    maxResponseBytes: Int,
                ): HttpResponse = HttpResponse(404, ByteArray(0))
            }
            val uploads = mutableListOf<Pair<UUID, TextureColorSpace>>()
            val backend = object : TextureCacheBackend<FakeTex> {
                override fun isPreviewMip(texture: FakeTex): Boolean = false
                override fun targetMaxDimension(texture: FakeTex): Int = 16
                override fun supportsFormat(format: TexturePixelFormat): Boolean = format == TexturePixelFormat.RGBA8
                override fun estimateBytes(data: TextureData): Long = TextureEviction.gpuBytes(data)
                override fun upload(id: UUID, data: TextureData, entry: SharedTextureEntry?): FakeTex = upload(id, data, entry, TextureColorSpace.LINEAR, allowCompactRgb565 = true)

                override fun upload(
                    id: UUID,
                    data: TextureData,
                    entry: SharedTextureEntry?,
                    colorSpace: TextureColorSpace,
                    allowCompactRgb565: Boolean,
                ): FakeTex {
                    uploads += id to colorSpace
                    return FakeTex("${id}_${colorSpace}_${uploads.size}")
                }

                override fun createMediaTexture(width: Int, height: Int, backgroundColorArgb: Int): FakeTex = FakeTex("media")

                override fun uploadMediaSubRect(texture: FakeTex, frame: MediaFrame) = Unit
                override fun destroyPromotedPreview(id: UUID, oldTexture: FakeTex, replacement: FakeTex) = Unit
                override fun destroyReplacedMedia(id: UUID, oldTexture: FakeTex, replacement: FakeTex) = Unit
                override fun destroyPrunedMedia(id: UUID, oldTexture: FakeTex) = Unit
                override fun destroyEvictedTexture(id: UUID, oldTexture: FakeTex) = Unit
                override fun destroyOnTeardown(texture: FakeTex) = Unit
            }

            val fetcher = TextureFetcher(dummyHttp, scope, { null })
            val coordinator = SharedTextureCacheCoordinator(
                fetcher = fetcher,
                sharedPool = pool,
                backend = backend,
                maxUploadsPerFrame = 8,
                maxUploadTimeBudgetNs = 0L,
            )

            val sharedData = TextureData(
                width = 16,
                height = 16,
                hasAlpha = false,
                levels = listOf(ByteArray(16 * 16 * 4) { 0x80.toByte() }),
                isFullyTransparent = false,
                isPreviewMip = false,
            )
            pool.putTexture(uuidA, sharedData)

            val white = FakeTex("white")
            val applied = BooleanArray(4)
            val boundTex = arrayOfNulls<FakeTex>(4)
            val ids = arrayOfNulls<UUID>(4)
            val isPreview = BooleanArray(4)
            val samplerBindings = Array(4) { white }

            coordinator.beginFrameBudget()
            reconcileTerrainDetailSlots(
                detailTextureIds = listOf(uuidA, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID),
                detailApplied = applied,
                detailTex = boundTex,
                detailIds = ids,
                detailIsPreview = isPreview,
                fallbackTexture = white,
                resolveTexture = { id ->
                    coordinator.get(id, colorSpace = TERRAIN_DETAIL_COLOR_SPACE)?.let { it to false }
                },
                bindSlot = { slot, texture -> samplerBindings[slot] = texture },
                updateDetailUse = {},
            )

            val litPrimHandle = coordinator.get(uuidA, colorSpace = TextureColorSpace.SRGB)
            assertNotNull("Lit prim lookup must resolve shared SRGB handle", litPrimHandle)
            assertSame("Terrain detail and lit prim must share the exact same SRGB GPU texture", boundTex[0], litPrimHandle)
            assertEquals("Shared texture must upload only once in SRGB color space", listOf(uuidA to TextureColorSpace.SRGB), uploads)
            coordinator.destroy()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun filamentPbrLayersReconcileMaterialsTrackActiveTexturesAndHandleEviction() {
        assertEquals(TextureColorSpace.LINEAR, TERRAIN_PBR_DATA_COLOR_SPACE)

        val white = FakeTex("white")
        val pbrBase0 = FakeTex("pbr_base_0")
        val pbrBase0Full = FakeTex("pbr_base_0_full")
        val legacy1 = FakeTex("legacy_1")
        val legacy3 = FakeTex("legacy_3")

        val mat0Id = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000001")
        val mat1Id = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000002")
        val mat2Id = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000003")
        val mat0UpdatedId = UUID.fromString("aaaaaaaa-0000-0000-0000-000000000004")

        val baseTex0Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000001")
        val normalTex0Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000002")
        val mrTex0Id = UUID.fromString("bbbbbbbb-0000-0000-0000-000000000003")
        val normalSlice0 = ByteArray(16) { 0x7F }
        val mrSlice0 = ByteArray(16) { 0x40 }

        val mat0 = GltfMaterial(
            baseColor = floatArrayOf(0.8f, 0.7f, 0.6f, 1f),
            metallicFactor = 0.25f,
            roughnessFactor = 0.55f,
            normalScale = 1.3f,
            occlusionStrength = 0.8f,
            textures = mapOf(
                TextureSlot.BASE_COLOR to baseTex0Id,
                TextureSlot.NORMAL to normalTex0Id,
                TextureSlot.METALLIC_ROUGHNESS to mrTex0Id,
            ),
            transforms = mapOf(
                TextureSlot.BASE_COLOR to TextureTransform(0.1f, 0.2f, 2f, 2f, 0.5f),
                TextureSlot.NORMAL to TextureTransform(0f, 0f, 3f, 3f, 0f),
            ),
        )
        // Solid-color PBR material without a BASE_COLOR texture.
        val mat2 = GltfMaterial(
            baseColor = floatArrayOf(0.2f, 0.4f, 0.6f, 1f),
            metallicFactor = 0.9f,
            roughnessFactor = 0.15f,
        )

        val materials = mutableMapOf<UUID, GltfMaterial>(
            mat0Id to mat0,
            mat2Id to mat2,
        )
        val requestedMaterials = mutableListOf<UUID>()
        val gpuBaseCache = mutableMapOf<UUID, Pair<FakeTex, Boolean>>(
            baseTex0Id to (pbrBase0 to true),
            uuidB to (legacy1 to false),
            uuidD to (legacy3 to false),
        )
        val normalSlices = mutableMapOf<UUID, ByteArray>(normalTex0Id to normalSlice0)
        val mrSlices = mutableMapOf<UUID, ByteArray>(mrTex0Id to mrSlice0)

        val state = TerrainPbrLayerState(arrayOfNulls<FakeTex>(4))
        val boundDetails = Array(4) { white }
        val uploadedNormals = mutableListOf<Int>()
        val uploadedMrs = mutableListOf<Int>()
        val lastRoughness = FloatArray(4) { TERRAIN_LEGACY_ROUGHNESS }
        val lastMetallic = FloatArray(4) { TERRAIN_LEGACY_METALLIC }
        val lastNormalScale = FloatArray(4) { 1f }
        val lastOcclusion = FloatArray(4) { 0f }
        val lastFallbacks = Array(4) { FloatArray(3) }
        val lastBaseFactors = Array(4) { floatArrayOf(1f, 1f, 1f) }
        val lastBaseXforms = Array(4) { TerrainAffineTransform.IDENTITY }
        val unboundIds = mutableListOf<UUID>()

        fun tick(info: TerrainInfo) {
            reconcileTerrainPbrLayers(
                info = info,
                state = state,
                fallbackTexture = white,
                requestMaterial = { requestedMaterials += it },
                peekMaterial = { materials[it] },
                resolveBaseColorTexture = { gpuBaseCache[it] },
                resolveNormalSlice = { normalSlices[it] },
                resolveMrSlice = { mrSlices[it] },
                bindDetailSlot = { slot, tex -> boundDetails[slot] = tex },
                uploadNormalSlice = { slot, _ -> uploadedNormals += slot },
                uploadMrSlice = { slot, _ -> uploadedMrs += slot },
                updateDetailUse = {},
                updateNormalUse = {},
                updateMrUse = {},
                updateFallbackColor = { slot, r, g, b -> lastFallbacks[slot] = floatArrayOf(r, g, b) },
                updateBaseColorFactor = { slot, r, g, b -> lastBaseFactors[slot] = floatArrayOf(r, g, b) },
                updateRoughnessFactors = { it.copyInto(lastRoughness) },
                updateMetallicFactors = { it.copyInto(lastMetallic) },
                updateNormalScales = { it.copyInto(lastNormalScale) },
                updateOcclusionStrengths = { it.copyInto(lastOcclusion) },
                updateBaseTransform = { slot, xf -> lastBaseXforms[slot] = xf },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
                onUnbindTexture = { unboundIds += it },
            )
        }

        val info = TerrainInfo(
            detailTextureIds = listOf(uuidA, uuidB, uuidC, uuidD),
            startHeights = floatArrayOf(10f, 10f, 10f, 10f),
            heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
            materialIds = listOf(mat0Id, mat1Id, mat2Id, null),
            materialTransforms = listOf(
                TextureTransform(0f, 0f, 2f, 2f, 0f),
                TextureTransform(),
                TextureTransform(),
                TextureTransform(),
            ),
        )

        tick(info)

        // Material requests issued for all non-null PBR material slots.
        assertEquals(listOf(mat0Id, mat1Id, mat2Id), requestedMaterials)

        // Layer 0: full PBR active.
        assertSame(pbrBase0, boundDetails[0])
        assertTrue(state.normalApplied[0])
        assertTrue(state.mrApplied[0])
        assertEquals(listOf(0), uploadedNormals)
        assertEquals(listOf(0), uploadedMrs)
        assertEquals(0.55f, lastRoughness[0], 1e-6f)
        assertEquals(0.25f, lastMetallic[0], 1e-6f)
        assertEquals(1.3f, lastNormalScale[0], 1e-6f)
        assertEquals(0.8f, lastOcclusion[0], 1e-6f)
        assertArrayEquals(floatArrayOf(0.8f, 0.7f, 0.6f), lastBaseFactors[0], 1e-6f)
        assertEquals(4f * cos(0.5).toFloat(), lastBaseXforms[0].m00, 1e-5f)
        assertEquals(4f * sin(0.5).toFloat(), lastBaseXforms[0].m01, 1e-5f)
        assertEquals(-4f * sin(0.5).toFloat(), lastBaseXforms[0].m10, 1e-5f)
        assertEquals(4f * cos(0.5).toFloat(), lastBaseXforms[0].m11, 1e-5f)
        assertEquals(0.1f, lastBaseXforms[0].offsetU, 1e-6f)
        assertEquals(0.2f, lastBaseXforms[0].offsetV, 1e-6f)

        // Layer 1: mat1Id still pending -> falls back to legacy detail texture uuidB and matte defaults.
        assertSame(legacy1, boundDetails[1])
        assertFalse(state.normalApplied[1])
        assertFalse(state.mrApplied[1])
        assertEquals(TERRAIN_LEGACY_ROUGHNESS, lastRoughness[1], 1e-6f)
        assertEquals(TERRAIN_LEGACY_METALLIC, lastMetallic[1], 1e-6f)

        // Layer 2: solid PBR material (no baseColorTexture) -> fallback color holds linear baseColor.
        assertFalse(state.detailApplied[2])
        assertArrayEquals(floatArrayOf(0.2f, 0.4f, 0.6f), lastFallbacks[2], 1e-6f)
        assertEquals(0.15f, lastRoughness[2], 1e-6f)
        assertEquals(0.9f, lastMetallic[2], 1e-6f)

        // Layer 3: legacy layer -> preserves legacy detail texture and matte defaults.
        assertSame(legacy3, boundDetails[3])
        assertEquals(TERRAIN_LEGACY_ROUGHNESS, lastRoughness[3], 1e-6f)
        assertEquals(TERRAIN_LEGACY_METALLIC, lastMetallic[3], 1e-6f)

        // Active texture collector includes ALL bound PBR channels (baseColor, normal, MR) + legacy slots.
        val active = LinkedHashSet<UUID>()
        state.collectActiveTextures(active)
        assertEquals(setOf(baseTex0Id, normalTex0Id, mrTex0Id, uuidB, uuidD), active)

        // Texture destruction promotes preview pbrBase0 -> pbrBase0Full cleanly.
        handleTerrainDetailTextureDestroy(
            oldTexture = pbrBase0,
            replacement = pbrBase0Full,
            detailApplied = state.detailApplied,
            detailTex = state.detailTex,
            detailIds = state.detailIds,
            detailIsPreview = state.detailIsPreview,
            fallbackTexture = white,
            bindSlot = { slot, tex -> boundDetails[slot] = tex },
            updateDetailUse = {},
        )
        assertSame(pbrBase0Full, boundDetails[0])
        assertSame(pbrBase0Full, state.detailTex[0])
        assertFalse(state.detailIsPreview[0])

        // Estate manager updates layer 0 to a new pending material -> touches old normal/MR/base textures cleanly.
        val updatedInfo = TerrainInfo(
            detailTextureIds = info.detailTextureIds,
            startHeights = info.startHeights,
            heightRanges = info.heightRanges,
            materialIds = listOf(mat0UpdatedId, mat1Id, mat2Id, null),
        )
        tick(updatedInfo)
        assertTrue(mat0UpdatedId in requestedMaterials)
        assertFalse(state.normalApplied[0])
        assertFalse(state.mrApplied[0])
        assertTrue(normalTex0Id in unboundIds)
        assertTrue(mrTex0Id in unboundIds)
        assertTrue(baseTex0Id in unboundIds)
    }

    @Test
    fun glesTerrainDetailResolutionPrefersPbrBaseColorAndFallsBackToLegacy() {
        val mat0Id = UUID.fromString("cccccccc-0000-0000-0000-000000000001")
        val mat1Id = UUID.fromString("cccccccc-0000-0000-0000-000000000002")
        val pbrBase0 = UUID.fromString("dddddddd-0000-0000-0000-000000000001")
        val info = TerrainInfo(
            detailTextureIds = listOf(uuidA, uuidB, uuidC, uuidD),
            startHeights = floatArrayOf(10f, 10f, 10f, 10f),
            heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
            materialIds = listOf(mat0Id, mat1Id, null, null),
        )
        val resolved = MutableList(4) { FaceAppearance.NULL_ID }
        resolveGlesTerrainDetailTextureIds(
            info = info,
            out = resolved,
            resolveMaterialBaseColor = { id -> if (id == mat0Id) pbrBase0 else null },
        )
        assertEquals(listOf(pbrBase0, uuidB, uuidC, uuidD), resolved)
    }

    @Test
    fun terrainPbrArrayDimensionAndSliceCacheCapRespectDeviceTierAndTextureCap() {
        assertEquals(256, resolveTerrainPbrArrayDimension(DeviceTier.CONSTRAINED, 512))
        assertEquals(256, resolveTerrainPbrArrayDimension(DeviceTier.CONSTRAINED, 1024))
        assertEquals(256, resolveTerrainPbrArrayDimension(DeviceTier.CONSTRAINED, 256))
        assertEquals(256, resolveTerrainPbrArrayDimension(DeviceTier.STANDARD, 256))
        assertEquals(256, resolveTerrainPbrArrayDimension(DeviceTier.HIGH_END, 256))
        assertEquals(512, resolveTerrainPbrArrayDimension(DeviceTier.STANDARD, 512))
        assertEquals(512, resolveTerrainPbrArrayDimension(DeviceTier.STANDARD, 1024))
        assertEquals(512, resolveTerrainPbrArrayDimension(DeviceTier.HIGH_END, 512))
        assertEquals(512, resolveTerrainPbrArrayDimension(DeviceTier.HIGH_END, 2048))

        assertEquals(4, resolveTerrainPbrSliceCacheMaxEntries(DeviceTier.CONSTRAINED))
        assertEquals(8, resolveTerrainPbrSliceCacheMaxEntries(DeviceTier.STANDARD))
        assertEquals(8, resolveTerrainPbrSliceCacheMaxEntries(DeviceTier.HIGH_END))
    }

    @Test
    fun terrainPbrSliceCacheTrimIsNonDestructiveEnforcesTierCapAndSupportsLiveResize() {
        val cache = TerrainPbrSliceCache(
            dim = resolveTerrainPbrArrayDimension(DeviceTier.CONSTRAINED, 256),
            maxEntries = resolveTerrainPbrSliceCacheMaxEntries(DeviceTier.CONSTRAINED),
            dispatcher = Dispatchers.Unconfined,
        )
        try {
            assertEquals(256, cache.currentDim)
            assertEquals(4, cache.currentMaxEntries)

            val sample = TextureData(
                width = 4,
                height = 4,
                hasAlpha = false,
                levels = listOf(ByteArray(4 * 4 * 4) { 0x66 }),
            )
            // Insert 6 distinct slices -> cache stays bounded to 4 entries, each resampled to 256x256x4.
            val ids = List(6) { UUID.fromString("eeeeeeee-0000-0000-0000-00000000000${it + 1}") }
            for (id in ids) {
                assertNull(cache.requestOrGet(id) { sample })
            }
            assertEquals(4, cache.readyCount)
            val cachedLast = cache.requestOrGet(ids.last()) { sample }
            assertNotNull(cachedLast)
            assertEquals(256 * 256 * 4, cachedLast!!.size)

            // Record one failed fetch and one suspended in-flight fetch.
            val failId = UUID.fromString("eeeeeeee-0000-0000-0000-000000000098")
            val inFlightId = UUID.fromString("eeeeeeee-0000-0000-0000-000000000099")
            val pendingFetch = CompletableDeferred<TextureData?>()
            assertNull(cache.requestOrGet(failId) { null })
            assertEquals(1, cache.failedCount)
            assertNull(cache.requestOrGet(inFlightId) { pendingFetch.await() })
            assertEquals(1, cache.inFlightCount)

            // Non-destructive trim clears ready & failed, cancels in-flight without marking failed,
            // and keeps the parent CoroutineScope alive for future downloads.
            cache.trim()
            assertEquals(0, cache.readyCount)
            assertEquals(0, cache.failedCount)
            assertEquals(0, cache.inFlightCount)

            // Previously cancelled and failed IDs can download cleanly after trim().
            assertNull(cache.requestOrGet(inFlightId) { sample })
            val recoveredInFlight = cache.requestOrGet(inFlightId) { sample }
            assertNotNull("Cancelled in-flight ID must not be blacklisted by trim()", recoveredInFlight)
            assertEquals(256 * 256 * 4, recoveredInFlight!!.size)

            assertNull(cache.requestOrGet(failId) { sample })
            assertNotNull("Previously failed ID must retry cleanly after trim()", cache.requestOrGet(failId) { sample })

            // Live dimension upgrade 256 -> 512 trims old 256px slices and resamples new slices at 512px.
            assertTrue(cache.updateConfig(newDim = 512, newMaxEntries = 8))
            assertEquals(512, cache.currentDim)
            assertEquals(8, cache.currentMaxEntries)
            assertEquals(0, cache.readyCount)

            assertNull(cache.requestOrGet(ids[0]) { sample })
            val upgraded = cache.requestOrGet(ids[0]) { sample }
            assertNotNull(upgraded)
            assertEquals(512 * 512 * 4, upgraded!!.size)

            // Live cap shrink without dimension change preserves slices up to the new cap.
            for (i in 1..5) {
                assertNull(cache.requestOrGet(ids[i]) { sample })
            }
            assertEquals(6, cache.readyCount)
            assertFalse(cache.updateConfig(newDim = 512, newMaxEntries = 4))
            assertEquals(4, cache.readyCount)
        } finally {
            cache.clear()
        }
    }

    @Test
    fun releaseTerrainPbrArraysUnbindsBeforeDeferredRetirementAndReuploadsCleanly() {
        val white = FakeTex("white")
        val defaultNormal = FakeTex("default_normal")
        val defaultMr = FakeTex("default_mr")
        var boundNormal = FakeTex("normal_array_512")
        var boundMr = FakeTex("mr_array_512")
        val events = mutableListOf<String>()
        val destroyed = mutableListOf<FakeTex>()
        val deferredQueue = DeferredTextureDestroyQueue<FakeTex>(
            frameDelay = 2,
            isAlive = { true },
            destroy = { destroyed += it },
        )

        val state = TerrainPbrLayerState(arrayOfNulls<FakeTex>(4))
        val matIds = List(4) { UUID.fromString("aaaaaaaa-1111-0000-0000-00000000000${it + 1}") }
        val normalIds = List(4) { UUID.fromString("bbbbbbbb-1111-0000-0000-00000000000${it + 1}") }
        val mrIds = List(4) { UUID.fromString("cccccccc-1111-0000-0000-00000000000${it + 1}") }
        val mats = matIds.indices.associate { i ->
            matIds[i] to GltfMaterial(
                textures = mapOf(
                    TextureSlot.NORMAL to normalIds[i],
                    TextureSlot.METALLIC_ROUGHNESS to mrIds[i],
                ),
            )
        }
        val slice = ByteArray(16) { 0x7F }
        val info = TerrainInfo(
            detailTextureIds = listOf(uuidA, uuidB, uuidC, uuidD),
            startHeights = floatArrayOf(10f, 10f, 10f, 10f),
            heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
            materialIds = matIds,
        )

        var normalMipGens = 0
        var mrMipGens = 0
        var uploadedNormalSlots = 0
        var uploadedMrSlots = 0

        fun updatePass() {
            var normalDirty = false
            var mrDirty = false
            reconcileTerrainPbrLayers(
                info = info,
                state = state,
                fallbackTexture = white,
                requestMaterial = {},
                peekMaterial = { mats[it] },
                resolveBaseColorTexture = { null },
                resolveNormalSlice = { slice },
                resolveMrSlice = { slice },
                bindDetailSlot = { _, _ -> },
                uploadNormalSlice = { _, _ ->
                    uploadedNormalSlots++
                    normalDirty = true
                },
                uploadMrSlice = { _, _ ->
                    uploadedMrSlots++
                    mrDirty = true
                },
                updateDetailUse = {},
                updateNormalUse = {},
                updateMrUse = {},
                updateFallbackColor = { _, _, _, _ -> },
                updateBaseColorFactor = { _, _, _, _ -> },
                updateRoughnessFactors = {},
                updateMetallicFactors = {},
                updateNormalScales = {},
                updateOcclusionStrengths = {},
                updateBaseTransform = { _, _ -> },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
            )
            if (normalDirty) normalMipGens++
            if (mrDirty) mrMipGens++
        }

        // Uploading all 4 layers in one pass coalesces mipmap generation to once per array.
        updatePass()
        assertEquals(4, uploadedNormalSlots)
        assertEquals(4, uploadedMrSlots)
        assertEquals("Normal array mipmaps must coalesce to 1 call per pass", 1, normalMipGens)
        assertEquals("MR array mipmaps must coalesce to 1 call per pass", 1, mrMipGens)
        assertTrue(state.normalApplied.all { it })
        assertTrue(state.mrApplied.all { it })

        // Aggressive trim / tier resize unbinds defaults & resets use uniforms BEFORE retiring arrays.
        val oldNormal = boundNormal
        val oldMr = boundMr
        releaseTerrainPbrArrays(
            state = state,
            normalArray = oldNormal,
            mrArray = oldMr,
            rebindNormalDefault = {
                boundNormal = defaultNormal
                events += "rebind_normal"
            },
            rebindMrDefault = {
                boundMr = defaultMr
                events += "rebind_mr"
            },
            resetNormalUse = { events += "reset_normal_use" },
            resetMrUse = { events += "reset_mr_use" },
            retireTexture = { tex ->
                events += "retire_${tex.label}"
                val _ = deferredQueue.enqueue(tex)
            },
        )
        assertSame(defaultNormal, boundNormal)
        assertSame(defaultMr, boundMr)
        assertTrue(state.normalApplied.none { it })
        assertTrue(state.mrApplied.none { it })
        assertEquals(
            listOf(
                "rebind_normal",
                "rebind_mr",
                "reset_normal_use",
                "reset_mr_use",
                "retire_normal_array_512",
                "retire_mr_array_512",
            ),
            events,
        )
        assertEquals(2, deferredQueue.pendingCount)
        assertTrue(destroyed.isEmpty())

        // Subsequent updateDetail cleanly re-uploads all 4 active slices with coalesced mipmaps.
        uploadedNormalSlots = 0
        uploadedMrSlots = 0
        updatePass()
        assertEquals(4, uploadedNormalSlots)
        assertEquals(4, uploadedMrSlots)
        assertEquals(2, normalMipGens)
        assertEquals(2, mrMipGens)
        assertTrue(state.normalApplied.all { it })
        assertTrue(state.mrApplied.all { it })

        // Deferred flush destroys only the retired old arrays.
        assertEquals(2, deferredQueue.flushAll())
        assertEquals(listOf(oldNormal, oldMr), destroyed)
    }

    @Test
    fun reconcileTerrainPbrLayersRetriesUnresolvedMaterialUntilCapabilityReady() {
        val white = FakeTex("white")
        val pbrBase = FakeTex("pbr_base")
        val matId = UUID.fromString("eeeeeeee-0000-0000-0000-000000000001")
        val baseTexId = UUID.fromString("eeeeeeee-0000-0000-0000-000000000002")
        val mat = GltfMaterial(
            baseColor = floatArrayOf(1f, 1f, 1f, 1f),
            roughnessFactor = 0.35f,
            metallicFactor = 0.6f,
            textures = mapOf(TextureSlot.BASE_COLOR to baseTexId),
        )

        var capabilityReady = false
        val cache = mutableMapOf<UUID, GltfMaterial>()
        var requestCount = 0
        val state = TerrainPbrLayerState(arrayOfNulls<FakeTex>(4))
        val boundDetails = Array(4) { white }
        val lastRoughness = FloatArray(4) { TERRAIN_LEGACY_ROUGHNESS }

        val info = TerrainInfo(
            detailTextureIds = listOf(uuidA, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID),
            startHeights = floatArrayOf(10f, 10f, 10f, 10f),
            heightRanges = floatArrayOf(40f, 40f, 40f, 40f),
            materialIds = listOf(matId, null, null, null),
        )

        fun tick() {
            reconcileTerrainPbrLayers(
                info = info,
                state = state,
                fallbackTexture = white,
                requestMaterial = { id ->
                    requestCount++
                    if (capabilityReady && id == matId) {
                        cache[id] = mat
                    }
                },
                peekMaterial = { cache[it] },
                resolveBaseColorTexture = { id -> if (id == baseTexId) pbrBase to false else null },
                resolveNormalSlice = { null },
                resolveMrSlice = { null },
                bindDetailSlot = { slot, tex -> boundDetails[slot] = tex },
                uploadNormalSlice = { _, _ -> },
                uploadMrSlice = { _, _ -> },
                updateDetailUse = {},
                updateNormalUse = {},
                updateMrUse = {},
                updateFallbackColor = { _, _, _, _ -> },
                updateBaseColorFactor = { _, _, _, _ -> },
                updateRoughnessFactors = { it.copyInto(lastRoughness) },
                updateMetallicFactors = {},
                updateNormalScales = {},
                updateOcclusionStrengths = {},
                updateBaseTransform = { _, _ -> },
                updateBaseOffsets = {},
                updateNormalTransform = { _, _ -> },
                updateNormalOffsets = {},
                updateMrTransform = { _, _ -> },
                updateMrOffsets = {},
            )
        }

        // While ViewerAsset capability is unavailable, every reconcile pass must keep requesting matId.
        tick()
        tick()
        assertEquals(2, requestCount)
        assertNull(state.resolvedMaterials[0])
        assertEquals(TERRAIN_LEGACY_ROUGHNESS, lastRoughness[0], 1e-6f)

        // Once capability becomes ready, the next reconcile pass requests and resolves matId.
        capabilityReady = true
        tick()
        assertEquals(3, requestCount)
        assertSame(mat, state.resolvedMaterials[0])
        assertSame(pbrBase, boundDetails[0])
        assertEquals(0.35f, lastRoughness[0], 1e-6f)

        // Once resolved, subsequent frames must not keep re-requesting the cached material.
        tick()
        tick()
        assertEquals(3, requestCount)
    }

    @Test
    fun sliceCacheBacksOffTransientFailuresAndRetriesAfterCooldownOrCapabilityReset() {
        val nowNanos = AtomicLong(10_000_000_000L)
        val attempts = AtomicInteger(0)
        var shouldSucceed = false
        var attemptDone = CountDownLatch(1)

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val dummyHttp = object : Http {
            override suspend fun get(
                url: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))

            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = HttpResponse(404, ByteArray(0))
        }
        val fetcher = TextureFetcher(dummyHttp, scope, { null })
        val validSliceData = TextureData(
            width = 2,
            height = 2,
            hasAlpha = false,
            levels = listOf(ByteArray(2 * 2 * 4) { 0x7A }),
            isFullyTransparent = false,
            isPreviewMip = false,
        )
        val cache = TerrainPbrSliceCache(
            dim = 2,
            maxEntries = 4,
            clockNanos = { nowNanos.get() },
            initialBackoffNanos = 1_000_000_000L,
            maxBackoffNanos = 4_000_000_000L,
            fetchTexture = { _, _ ->
                val count = attempts.incrementAndGet()
                if (shouldSucceed) {
                    validSliceData
                } else if (count == 2) {
                    throw IllegalStateException("transient decode failure")
                } else {
                    null
                }
            },
            onJobSettled = { attemptDone.countDown() },
        )
        try {
            // Attempt 1 fails with null -> 1s backoff (retry at 11.0s).
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertTrue(attemptDone.await(5, TimeUnit.SECONDS))
            nowNanos.set(10_500_000_000L) // +0.5s: still inside 1s cooldown
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertEquals("Must not retry while inside initial 1s backoff", 1, attempts.get())

            // Advance past 1s backoff -> attempt 2 runs and throws -> 2s backoff (retry at 13.0s).
            attemptDone = CountDownLatch(1)
            nowNanos.set(11_000_000_000L)
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertTrue(attemptDone.await(5, TimeUnit.SECONDS))
            nowNanos.set(12_500_000_000L) // +1.5s after attempt 2: still inside 2s backoff
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertEquals("Second failure must double backoff to 2s", 2, attempts.get())

            // Advance past 2s backoff -> attempt 3 fails -> 4s backoff (clamped to maxBackoffNanos, retry at 17.0s).
            attemptDone = CountDownLatch(1)
            nowNanos.set(13_000_000_000L)
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertTrue(attemptDone.await(5, TimeUnit.SECONDS))
            nowNanos.set(16_500_000_000L) // +3.5s after attempt 3: still inside 4s max backoff
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertEquals("Third failure must back off to 4s cap", 3, attempts.get())

            // Capability change resets retry backoffs immediately without waiting for cooldown.
            shouldSucceed = true
            attemptDone = CountDownLatch(1)
            cache.clearRetryBackoffs()
            assertNull(cache.requestOrGet(uuidA, fetcher))
            assertTrue(attemptDone.await(5, TimeUnit.SECONDS))

            val slice = cache.requestOrGet(uuidA, fetcher)
            assertNotNull("Slice must load once retry succeeds after capability reset", slice)
            assertEquals(2 * 2 * 4, slice!!.size)
            assertEquals(0x7A.toByte(), slice[0])
            assertEquals(4, attempts.get())
        } finally {
            cache.clear()
            scope.cancel()
        }
    }

    @Test
    fun composeTerrainTransformPreservesNonCommutativeRotationWithUnequalScales() {
        fun applySingle(t: TextureTransform, u: Float, v: Float): Pair<Float, Float> {
            val su = u * t.scaleU
            val sv = v * t.scaleV
            val cs = cos(t.rotation.toDouble()).toFloat()
            val sn = sin(t.rotation.toDouble()).toFloat()
            return (su * cs + sv * sn + t.offsetU) to (-su * sn + sv * cs + t.offsetV)
        }

        // Exact Greptile counterexample: region rotation pi/2 followed by material scale (2, 1).
        val halfPi = (PI / 2.0).toFloat()
        val regionRot = TextureTransform(offsetU = 0f, offsetV = 0f, scaleU = 1f, scaleV = 1f, rotation = halfPi)
        val slotAniso = TextureTransform(offsetU = 0f, offsetV = 0f, scaleU = 2f, scaleV = 1f, rotation = 0f)
        val composedCounterexample = composeTerrainTransform(regionRot, slotAniso)
        val (u1, v1) = composedCounterexample.applyUv(1f, 0f)
        assertEquals(0f, u1, 1e-5f)
        assertEquals(-1f, v1, 1e-5f)
        val (u2, v2) = composedCounterexample.applyUv(0f, 1f)
        assertEquals(2f, u2, 1e-5f)
        assertEquals(0f, v2, 1e-5f)

        // General non-commutative composition with anisotropic scales, rotations, and offsets on both stages.
        val regionGeneral = TextureTransform(offsetU = 0.25f, offsetV = -0.4f, scaleU = 3f, scaleV = 1.5f, rotation = 0.7f)
        val slotGeneral = TextureTransform(offsetU = -0.15f, offsetV = 0.6f, scaleU = 0.5f, scaleV = 2.25f, rotation = -1.1f)
        val composed = composeTerrainTransform(regionGeneral, slotGeneral)

        for ((u, v) in listOf(0f to 0f, 1f to 0f, 0f to 1f, 0.37f to -1.82f, -2.5f to 4.1f)) {
            val (midU, midV) = applySingle(regionGeneral, u, v)
            val (expectedU, expectedV) = applySingle(slotGeneral, midU, midV)
            val (actualU, actualV) = composed.applyUv(u, v)
            assertEquals("U mismatch for ($u, $v)", expectedU, actualU, 1e-5f)
            assertEquals("V mismatch for ($u, $v)", expectedV, actualV, 1e-5f)
        }

        // Screen-space derivative Jacobian must match finite difference of composed UV transform.
        val du = 0.01f
        val dv = -0.02f
        val (baseU, baseV) = composed.applyUv(1.2f, -0.7f)
        val (shiftedU, shiftedV) = composed.applyUv(1.2f + du, -0.7f + dv)
        val (gradU, gradV) = composed.applyGrad(du, dv)
        assertEquals(shiftedU - baseU, gradU, 1e-5f)
        assertEquals(shiftedV - baseV, gradV, 1e-5f)
    }
}
