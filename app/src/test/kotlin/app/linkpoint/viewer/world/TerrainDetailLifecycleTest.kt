package app.linkpoint.viewer.world

import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.viewer.world.gles.handleGlesTerrainDetailTextureDestroy
import app.linkpoint.viewer.world.gles.reconcileGlesTerrainDetailSlots
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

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

        // Region teleport: slot 0 changes to uuidE which is still downloading (not in cache yet).
        tick(listOf(uuidE, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertFalse("Old region texture must be cleared while new UUID downloads", applied[0])
        assertNull(boundTex[0])
        assertSame("Sampler must reset to fallback white texture", white, samplerBindings[0])
        assertEquals(uuidE, ids[0])
        assertEquals(2, detailUseUpdates)

        // New region texture finishes uploading.
        cache[uuidE] = texE to false
        tick(listOf(uuidE, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertTrue(applied[0])
        assertSame(texE, boundTex[0])
        assertSame(texE, samplerBindings[0])
        assertEquals(uuidE, ids[0])
        assertEquals(3, detailUseUpdates)

        // Slot becomes NULL_ID -> resets to fallback.
        tick(listOf(FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID, FaceAppearance.NULL_ID))
        assertFalse(applied[0])
        assertNull(boundTex[0])
        assertSame(white, samplerBindings[0])
        assertNull(ids[0])
        assertFalse(isPreview[0])
        assertEquals(4, detailUseUpdates)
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
}
