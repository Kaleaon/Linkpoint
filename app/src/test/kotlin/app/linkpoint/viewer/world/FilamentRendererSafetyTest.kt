package app.linkpoint.viewer.world

import app.linkpoint.core.env.DynamicSH
import app.linkpoint.core.scene.FilamentRenderPolicy
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.StudioBackdropMode
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.world.gles.resolveGlesClearColor
import com.google.android.filament.LightManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Unit tests covering the three fatal Filament 1.81.0 renderer crash paths:
 * 1. Premature `MaterialInstance` destruction while still bound to a renderable primitive
 *    (Issues #53 & #48 — `RenderableManager.getMaterialInstanceAt` returns fresh Java wrappers,
 *    so active-set matching must use native handles `Long` across all `getPrimitiveCount(ri)` slots).
 * 2. Invalid `Texture` still bound to a `MaterialInstance` on `commit()` (Issue #38 — rebinding
 *    all live and retired slots to a replacement or placeholder before `engine.destroyTexture`).
 * 3. `ArrayIndexOutOfBoundsException` in `WorldRenderer.syncSunShadows` (Issue #49 — Filament's
 *    `LightManager.ShadowOptions.setCascadeSplitPositions(float[])` always reads indices `0..2`).
 */
class FilamentRendererSafetyTest {

    private class FakeMaterialInstance(
        val label: String,
        var nativeHandle: Long,
        val params: MutableMap<String, Any> = LinkedHashMap(),
    )

    private data class FakeTexture(val name: String, var nativeHandle: Long)

    private data class FakeBoundSlot(
        val instance: FakeMaterialInstance,
        val cacheKey: String,
        val textureParam: String,
        val useFlagParam: String?,
    )

    private fun readWorldFile(name: String): String {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/world/$name"),
            File("app/src/main/kotlin/app/linkpoint/viewer/world/$name"),
        )
        val file = candidates.firstOrNull { it.isFile }
            ?: throw AssertionError("$name not found; tried: ${candidates.joinToString()}")
        return file.readText()
    }

    // ---- 1. MaterialInstance retirement & reclamation (Issues #53 & #48) -----------------------

    @Test
    fun `reclaimUnused preserves retired MaterialInstance bound to any renderable primitive index`() {
        // Simulate a multi-primitive renderable (e.g. 8 faces, indices 0..7) where index 7 holds
        // a retired prim_blend MaterialInstance (native handle 0xBEEF_0007).
        val retiredBoundAtIndex7 = FakeMaterialInstance("prim_blend#7", nativeHandle = 0xBEEF_0007L)
        val retiredBoundAtIndex0 = FakeMaterialInstance("prim_blend#0", nativeHandle = 0xBEEF_0000L)
        val retiredUnreferenced = FakeMaterialInstance("prim_blend#unused", nativeHandle = 0xDEAD_0001L)

        // Simulate Filament's RenderableManager.getMaterialInstanceAt(ri, i) returning brand-new
        // wrapper objects with the SAME native handles (different Java identity).
        val freshWrappersFromRenderable = listOf(
            FakeMaterialInstance("wrapper_idx0", nativeHandle = 0xBEEF_0000L),
            FakeMaterialInstance("wrapper_idx1", nativeHandle = 0xAAAA_0001L),
            FakeMaterialInstance("wrapper_idx2", nativeHandle = 0xAAAA_0002L),
            FakeMaterialInstance("wrapper_idx3", nativeHandle = 0xAAAA_0003L),
            FakeMaterialInstance("wrapper_idx4", nativeHandle = 0xAAAA_0004L),
            FakeMaterialInstance("wrapper_idx5", nativeHandle = 0xAAAA_0005L),
            FakeMaterialInstance("wrapper_idx6", nativeHandle = 0xAAAA_0006L),
            FakeMaterialInstance("wrapper_idx7", nativeHandle = 0xBEEF_0007L),
        )
        assertFalse(
            "Wrappers must be distinct Java objects to reproduce Filament getMaterialInstanceAt semantics",
            freshWrappersFromRenderable[7] === retiredBoundAtIndex7,
        )

        val activeHandles = freshWrappersFromRenderable.map { it.nativeHandle }.toSet()
        val retired = mutableListOf(retiredBoundAtIndex7, retiredBoundAtIndex0, retiredUnreferenced)
        val destroyed = mutableListOf<FakeMaterialInstance>()

        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = activeHandles,
            nativeObjectOf = { it.nativeHandle },
            onDestroy = {
                destroyed.add(it)
                true
            },
        )

        assertEquals(1, reclaimed)
        assertEquals(listOf(retiredUnreferenced), destroyed)
        assertTrue("prim_blend bound at index 7 must NOT be destroyed", retiredBoundAtIndex7 in retired)
        assertTrue("prim_blend bound at index 0 must NOT be destroyed", retiredBoundAtIndex0 in retired)
        assertFalse("Unreferenced retired instance must be removed", retiredUnreferenced in retired)
    }

    @Test
    fun `reclaimUnused purges already-destroyed zero-handle retired entries without double-destroying`() {
        val alreadyDestroyed = FakeMaterialInstance("stale", nativeHandle = 0L)
        val stillBound = FakeMaterialInstance("active", nativeHandle = 0x1234L)
        val retired = mutableListOf(alreadyDestroyed, stillBound)
        val removed = mutableListOf<FakeMaterialInstance>()
        val destroyed = mutableListOf<FakeMaterialInstance>()

        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = setOf(0x1234L),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = { removed.add(it) },
            onDestroy = {
                destroyed.add(it)
                true
            },
        )

        assertEquals(0, reclaimed)
        assertEquals(listOf(alreadyDestroyed), removed)
        assertTrue("Already-destroyed instance must not be passed to destroyMaterialInstance", destroyed.isEmpty())
        assertEquals(listOf(stillBound), retired)
    }

    @Test
    fun `reclaimUnused keeps instance retired when native destroy is refused`() {
        // Issue #71: destroyMaterialInstance throws when the instance is still bound
        // to a renderable the active-set scan missed. The refusal must keep the
        // instance retired (and its tracking intact) for a later pass, not crash.
        val stillInUse = FakeMaterialInstance("prim_lit#in-use", nativeHandle = 0xABCD_0001L)
        val free = FakeMaterialInstance("prim_lit#free", nativeHandle = 0xABCD_0002L)
        val retired = mutableListOf(stillInUse, free)
        val removed = mutableListOf<FakeMaterialInstance>()

        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = emptySet(),
            nativeObjectOf = { it.nativeHandle },
            onRemoveRetired = { removed.add(it) },
            onDestroy = { it !== stillInUse },
        )

        assertEquals(1, reclaimed)
        assertEquals(listOf(stillInUse), retired)
        assertEquals("Tracking purge runs only for instances actually destroyed", listOf(free), removed)

        // Once it detaches, the next pass destroys it.
        val secondPass = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = emptySet(),
            nativeObjectOf = { it.nativeHandle },
            onDestroy = { true },
        )
        assertEquals(1, secondPass)
        assertTrue(retired.isEmpty())
    }

    @Test
    fun `reclaimUnused protects retired materials held by preparedStaticCandidateCache until cleared`() {
        val cachedMaterial = FakeMaterialInstance("static_cached#0", nativeHandle = 0xCAFE_1001L)
        val unreferencedMaterial = FakeMaterialInstance("static_unused#1", nativeHandle = 0xCAFE_1002L)
        val cache = PreparedStaticCandidateCache<List<FakeMaterialInstance>>()
        val fp = StaticCandidateInputFingerprint(
            sig = 42,
            meshLod = "high",
            castShadows = true,
            targetDim = 512,
            allowSecondaryMaps = true,
            secondaryTargetMaxDimension = 256,
            allowLitBlend = true,
            allowTwoPassBlend = true,
            pbrMaterialVersion = 1L,
            legacyMaterialVersion = 1L,
        )
        cache.put(
            localId = 1001L,
            value = listOf(cachedMaterial),
            fingerprint = fp,
            referencedTextures = emptySet(),
            hasPreviewMip = false,
            hasUnresolvedPbrMaterial = false,
            hasUnresolvedLegacyMaterial = false,
        )

        val activeHandles = HashSet<Long>()
        cache.forEachValue { materials ->
            for (mi in materials) {
                if (mi.nativeHandle != 0L) activeHandles.add(mi.nativeHandle)
            }
        }

        val retired = mutableListOf(cachedMaterial, unreferencedMaterial)
        val destroyed = mutableListOf<FakeMaterialInstance>()
        val firstReclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = activeHandles,
            nativeObjectOf = { it.nativeHandle },
            onDestroy = {
                it.nativeHandle = 0L
                destroyed.add(it)
                true
            },
        )

        assertEquals(1, firstReclaimed)
        assertEquals(listOf(unreferencedMaterial), destroyed)
        assertEquals(listOf(cachedMaterial), retired)
        assertEquals(
            listOf(cachedMaterial),
            cache.getIfValid(1001L, fp) { list -> list.all { it.nativeHandle != 0L } },
        )

        // Clearing the cache (e.g. geometry flush or region eviction) allows reclamation on the next pass.
        cache.clear()
        val activeAfterClear = HashSet<Long>()
        cache.forEachValue { materials ->
            for (mi in materials) {
                if (mi.nativeHandle != 0L) activeAfterClear.add(mi.nativeHandle)
            }
        }
        val secondReclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = activeAfterClear,
            nativeObjectOf = { it.nativeHandle },
            onDestroy = {
                it.nativeHandle = 0L
                destroyed.add(it)
                true
            },
        )

        assertEquals(1, secondReclaimed)
        assertTrue(retired.isEmpty())
        assertEquals(listOf(unreferencedMaterial, cachedMaterial), destroyed)
    }

    @Test
    fun `reclaimUnused protects live parcel overlay materials and skips entities without renderable instances`() {
        val parcelMaterial = FakeMaterialInstance("parcel_overlay#0", nativeHandle = 0xFACE_0001L)
        val unusedMaterial = FakeMaterialInstance("parcel_unused#1", nativeHandle = 0xFACE_0002L)
        val parcelOverlayEntities = listOf(10, 20, 30)
        // Entity 20 has no renderable instance (ri == 0) and must be skipped safely.
        val entityToRenderableInstance = mapOf(10 to 100, 20 to 0, 30 to 300)
        val renderablePrimitives = mapOf(
            100 to listOf(FakeMaterialInstance("wrapper_parcel#0", nativeHandle = 0xFACE_0001L)),
            300 to listOf(FakeMaterialInstance("wrapper_parcel#1", nativeHandle = 0xFACE_0099L)),
        )

        val activeHandles = HashSet<Long>()
        for (ent in parcelOverlayEntities) {
            val ri = entityToRenderableInstance[ent] ?: 0
            if (ri != 0) {
                val prims = renderablePrimitives[ri]
                    ?: error("getPrimitiveCount must not be queried for entity $ent with ri=$ri")
                for (mi in prims) {
                    if (mi.nativeHandle != 0L) activeHandles.add(mi.nativeHandle)
                }
            }
        }

        val retired = mutableListOf(parcelMaterial, unusedMaterial)
        val destroyed = mutableListOf<FakeMaterialInstance>()
        val reclaimed = MaterialRetirementLogic.reclaimUnused(
            retired = retired,
            activeNativeObjects = activeHandles,
            nativeObjectOf = { it.nativeHandle },
            onDestroy = {
                it.nativeHandle = 0L
                destroyed.add(it)
                true
            },
        )

        assertEquals(1, reclaimed)
        assertEquals(listOf(unusedMaterial), destroyed)
        assertEquals(listOf(parcelMaterial), retired)

        // If a cached candidate ever observes a zeroed handle, liveness validation rejects it.
        val staleCache = PreparedStaticCandidateCache<List<FakeMaterialInstance>>()
        val fp = StaticCandidateInputFingerprint(
            sig = 99,
            meshLod = null,
            castShadows = false,
            targetDim = 256,
            allowSecondaryMaps = false,
            secondaryTargetMaxDimension = 128,
            allowLitBlend = false,
            allowTwoPassBlend = false,
            pbrMaterialVersion = 0L,
            legacyMaterialVersion = 0L,
        )
        staleCache.put(
            localId = 2002L,
            value = listOf(unusedMaterial),
            fingerprint = fp,
            referencedTextures = emptySet(),
            hasPreviewMip = false,
            hasUnresolvedPbrMaterial = false,
            hasUnresolvedLegacyMaterial = false,
        )
        assertNull(
            "Stale cached material with destroyed handle must be rejected before Filament binds it",
            staleCache.getIfValid(2002L, fp) { list -> list.all { it.nativeHandle != 0L } },
        )
    }

    @Test
    fun `camera inside all-blend bounds hides, opaque and avatar never hide`() {
        // Issue #51: glass sheet containing the camera = full-screen tint overlay.
        val eye = Vec3(128f, 128f, 30f)
        val center = Vec3(128f, 128f, 30f)
        val half = Vec3(0.05f, 11f, 17.5f)
        assertTrue(CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_blend", "prim_blend"), false, eye, center, half, Quat.IDENTITY))
        assertFalse("opaque room you are inside stays visible", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit"), false, eye, center, half, Quat.IDENTITY))
        assertFalse("mixed opaque+blend stays visible", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_blend", "prim_lit"), false, eye, center, half, Quat.IDENTITY))
        assertFalse("avatar/attachment never hidden", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_blend"), true, eye, center, half, Quat.IDENTITY))
        assertFalse("camera outside bounds stays visible", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_blend"), false, Vec3(100f, 128f, 30f), center, half, Quat.IDENTITY))
        // Lit transparent blend faces (prim_lit_blend) must be hidden identically when camera is inside.
        assertTrue("all prim_lit_blend hides when camera is inside", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit_blend", "prim_lit_blend"), false, eye, center, half, Quat.IDENTITY))
        assertTrue("mixed prim_lit_blend + prim_blend + hidden hides when camera is inside", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit_blend", "prim_blend", "hidden"), false, eye, center, half, Quat.IDENTITY))
        assertFalse("mixed opaque + prim_lit_blend stays visible", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit_blend", "prim_lit"), false, eye, center, half, Quat.IDENTITY))
        assertFalse("avatar/attachment prim_lit_blend never hidden", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit_blend"), true, eye, center, half, Quat.IDENTITY))
        assertFalse("camera outside prim_lit_blend bounds stays visible", CameraInsideAlphaPolicy.shouldHide(arrayOf("prim_lit_blend"), false, Vec3(100f, 128f, 30f), center, half, Quat.IDENTITY))
    }

    @Test
    fun `worldRenderer and hudRenderer collect active MaterialInstance native handles across all primitives`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val hudSrc = readWorldFile("HudRenderer.kt")
        val materialsSrc = readWorldFile("Materials.kt")

        val reclaimStart = worldSrc.indexOf("private fun reclaimUnusedRetiredMaterials()")
        val reclaimEnd = worldSrc.indexOf("private fun toDiagnosticDrawnMap()")
        assertTrue("reclaimUnusedRetiredMaterials located", reclaimStart in 0 until reclaimEnd)
        val reclaimBody = worldSrc.substring(reclaimStart, reclaimEnd)
        assertTrue("WorldRenderer collects Long native handles", reclaimBody.contains("HashSet<Long>"))
        assertTrue("WorldRenderer queries rm.getPrimitiveCount(ri)", reclaimBody.contains("rm.getPrimitiveCount(ri)"))
        assertTrue("WorldRenderer extracts native handles via safeMaterialNativeObject", reclaimBody.contains("safeMaterialNativeObject"))
        assertFalse("WorldRenderer must not use IdentityHashMap<MaterialInstance, Boolean> for active wrappers", reclaimBody.contains("IdentityHashMap<MaterialInstance"))

        assertTrue("HudRenderer collects MutableSet<Long>", hudSrc.contains("fun collectActiveMaterialInstances(out: MutableSet<Long>, rm: RenderableManager)"))
        assertTrue("HudRenderer queries rm.getPrimitiveCount(ri)", hudSrc.contains("rm.getPrimitiveCount(ri)"))
        assertTrue("Materials.reclaimUnusedRetired accepts Set<Long>", materialsSrc.contains("fun reclaimUnusedRetired(activeNativeObjects: Set<Long>): Int"))
    }

    // ---- 2. Texture destruction safety (Issue #38) ---------------------------------------------

    @Test
    fun `texture eviction rebinds all prim_lit slots to fallback white and clears use flags before destroy`() {
        val white = FakeTexture("white", 1L)
        val evictedTex = FakeTexture("tex_evicted", 42L)
        val primLit = FakeMaterialInstance(
            "prim_lit",
            nativeHandle = 100L,
            params = linkedMapOf(
                "uTexture" to evictedTex,
                "uUseTexture" to 1f,
                "uNormalMap" to evictedTex,
                "uUseNormalMap" to 1f,
            ),
        )
        val cache = linkedMapOf("lit_key_42" to primLit)
        val retired = mutableSetOf<FakeMaterialInstance>()
        val bindings = linkedMapOf<FakeTexture, MutableList<FakeBoundSlot>>(
            evictedTex to mutableListOf(
                FakeBoundSlot(primLit, "lit_key_42", "uTexture", "uUseTexture"),
                FakeBoundSlot(primLit, "lit_key_42", "uNormalMap", "uUseNormalMap"),
            ),
        )

        val slots = bindings.remove(evictedTex)
        val rebound = TextureRebindLogic.rebindSlots(
            slots = slots,
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.params[slot.textureParam] = white
                slot.useFlagParam?.let { slot.instance.params[it] = 0f }
            },
            trackReplacement = { error("Eviction has no replacement texture") },
            retireSlot = { slot ->
                if (cache.remove(slot.cacheKey) != null) retired.add(slot.instance)
            },
        )

        assertEquals(2, rebound)
        assertEquals(white, primLit.params["uTexture"])
        assertEquals(0f, primLit.params["uUseTexture"])
        assertEquals(white, primLit.params["uNormalMap"])
        assertEquals(0f, primLit.params["uUseNormalMap"])
        assertFalse("Evicted texture must have no remaining bindings", bindings.containsKey(evictedTex))
        assertTrue("Stale cache key must be retired", primLit in retired && cache.isEmpty())
    }

    @Test
    fun `preview mip promotion rebinds and re-tracks replacement so subsequent eviction also rebinds retired instance`() {
        val white = FakeTexture("white", 1L)
        val previewTex = FakeTexture("preview", 10L)
        val fullTex = FakeTexture("full", 20L)
        val primLit = FakeMaterialInstance(
            "prim_lit",
            nativeHandle = 200L,
            params = linkedMapOf("uTexture" to previewTex, "uUseTexture" to 1f),
        )
        val bindings = linkedMapOf<FakeTexture, MutableList<FakeBoundSlot>>(
            previewTex to mutableListOf(FakeBoundSlot(primLit, "k1", "uTexture", "uUseTexture")),
        )
        val retired = mutableSetOf<FakeMaterialInstance>()

        // Step 1: preview -> full promotion
        TextureRebindLogic.rebindSlots(
            slots = bindings.remove(previewTex),
            hasReplacement = true,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot -> slot.instance.params[slot.textureParam] = fullTex },
            trackReplacement = { slot -> bindings.getOrPut(fullTex) { mutableListOf() }.add(slot) },
            retireSlot = { slot -> retired.add(slot.instance) },
        )
        assertEquals(fullTex, primLit.params["uTexture"])
        assertEquals(1f, primLit.params["uUseTexture"])
        assertTrue("Replacement texture must be tracked for retired instance", bindings[fullTex]?.size == 1)

        // Step 2: later eviction of fullTex while primLit is still retired & bound to a renderable
        TextureRebindLogic.rebindSlots(
            slots = bindings.remove(fullTex),
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.params[slot.textureParam] = white
                slot.useFlagParam?.let { slot.instance.params[it] = 0f }
            },
            trackReplacement = {},
            retireSlot = {},
        )
        assertEquals(white, primLit.params["uTexture"])
        assertEquals(0f, primLit.params["uUseTexture"])
        assertTrue("No texture bindings remain after eviction", bindings.isEmpty())
    }

    @Test
    fun `texture rebind skips already-destroyed MaterialInstances safely`() {
        val deadInstance = FakeMaterialInstance("dead", nativeHandle = 0L)
        val liveInstance = FakeMaterialInstance("live", nativeHandle = 300L)
        val white = FakeTexture("white", 1L)
        val reboundInstances = mutableListOf<FakeMaterialInstance>()

        val count = TextureRebindLogic.rebindSlots(
            slots = listOf(
                FakeBoundSlot(deadInstance, "k_dead", "uTexture", "uUseTexture"),
                FakeBoundSlot(liveInstance, "k_live", "uTexture", "uUseTexture"),
            ),
            hasReplacement = false,
            instanceOf = { it.instance },
            isInstanceAlive = { it.nativeHandle != 0L },
            rebindSlot = { slot ->
                slot.instance.params[slot.textureParam] = white
                reboundInstances.add(slot.instance)
            },
            trackReplacement = {},
            retireSlot = {},
        )

        assertEquals(1, count)
        assertEquals(listOf(liveInstance), reboundInstances)
        assertTrue("Dead instance must not be mutated", deadInstance.params.isEmpty())
    }

    @Test
    fun `worldRenderer re-resolves resident textures before creating MaterialInstances`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val normalized = worldSrc.replace(Regex("\\s+"), " ")
        val liveCallPattern = Regex(
            """instanceForWithLabel\(\s*o,\s*f,\s*liveTex,\s*pbr,\s*liveNormalTex,\s*liveMrTex,\s*liveEmissiveTex""",
        )
        assertTrue(
            "refreshTextures must re-resolve resident textures via peekResident without falling back to evicted handles",
            // Media slots re-resolve via getResidentMedia, plain slots via
            // peekResident; neither falls back to the pre-fetch handle.
            normalized.contains("val liveTex = if (effectiveId == null) { null } else if (isBaseMedia) { gpuTextures.getResidentMedia(effectiveId, baseColorSpace) } else { gpuTextures.peekResident(effectiveId, baseColorSpace) }") &&
                normalized.contains("val liveNormalTex = if (normalId != null) gpuTextures.peekResident(normalId, TextureColorSpace.LINEAR, TextureUsage.TANGENT_NORMAL, allowCompactRgb565 = false) else null") &&
                normalized.contains("val liveMrTex = if (mrId != null) gpuTextures.peekResident(mrId, TextureColorSpace.LINEAR, allowCompactRgb565 = false) else null") &&
                normalized.contains("val liveEmissiveTex = if (emissiveId == null) { null } else if (isEmissiveMedia) { gpuTextures.getResidentMedia(emissiveId, TextureColorSpace.SRGB) } else { gpuTextures.peekResident(emissiveId, TextureColorSpace.SRGB) }") &&
                liveCallPattern.containsMatchIn(worldSrc),
        )
    }

    // ---- 3. syncSunShadows cascade split array sizing (Issue #49) ------------------------------

    @Test
    fun `selectCascadeSplitPositions always returns 3 strictly increasing splits accepted by ShadowOptions`() {
        val candidateInputs = listOf(
            floatArrayOf(0.06f, 0.22f, 0.54f),
            floatArrayOf(0.05f, 0.20f), // short 2-element array
            floatArrayOf(0.10f), // short 1-element array
            floatArrayOf(), // empty array
            floatArrayOf(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY),
            floatArrayOf(-0.5f, 0.0f, 2.0f), // out-of-range values
        )

        for (input in candidateInputs) {
            for (cascades in listOf(-1, 0, 1, 2, 3, 4, 5)) {
                val splits = FilamentRenderPolicy.selectCascadeSplitPositions(input, cascades)
                assertEquals(
                    "Filament ShadowOptions.setCascadeSplitPositions requires length 3 (cascades=$cascades)",
                    FilamentRenderPolicy.FILAMENT_CASCADE_SPLIT_ARRAY_LENGTH,
                    splits.size,
                )
                assertTrue("split[0] in (0, 1)", splits[0] > 0f && splits[0] < 1f)
                assertTrue("split[1] > split[0] and < 1", splits[1] > splits[0] && splits[1] < 1f)
                assertTrue("split[2] > split[1] and < 1", splits[2] > splits[1] && splits[2] < 1f)

                val shadowOptions = LightManager.ShadowOptions()
                shadowOptions.shadowCascades = cascades.coerceIn(1, 4)
                shadowOptions.setCascadeSplitPositions(splits)
                assertEquals(splits[0], shadowOptions.cascadeSplitPositions[0], 1e-6f)
                assertEquals(splits[1], shadowOptions.cascadeSplitPositions[1], 1e-6f)
                assertEquals(splits[2], shadowOptions.cascadeSplitPositions[2], 1e-6f)
            }
        }
    }

    @Test
    fun `syncSunShadows clamps cascade count and passes 3-element split array to ShadowOptions`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val start = worldSrc.indexOf("private fun syncSunShadows()")
        val end = worldSrc.indexOf("private fun syncStudioBackdrop(")
        assertTrue("syncSunShadows located", start in 0 until end)
        val body = worldSrc.substring(start, end)
        assertTrue("syncSunShadows clamps cascades to 1..4", body.contains("cascades.coerceIn(1, 4)"))
        assertTrue(
            "syncSunShadows uses selectCascadeSplitPositions",
            body.contains("FilamentRenderPolicy.selectCascadeSplitPositions(options.splitFractions, clampedCascades)"),
        )
    }

    // ---- 4. Skybox ownership, Studio Backdrop sync, and teardown detachment --------------------

    @Test
    fun `studio backdrop exit restores live reflections activeSkybox instead of stale field`() {
        val reflectionsSrc = readWorldFile("ReflectionsManager.kt")
        val worldSrc = readWorldFile("WorldRenderer.kt")

        assertTrue(
            "ReflectionsManager exposes read-only activeSkybox",
            reflectionsSrc.contains("val activeSkybox: Skybox? get() = skybox"),
        )
        assertFalse(
            "WorldRenderer must not retain a mutable skybox field that goes stale after cubemap replacement",
            Regex("""private\s+var\s+skybox\b""").containsMatchIn(worldSrc),
        )
        assertTrue(
            "WorldRenderer.init attaches reflections.activeSkybox",
            worldSrc.contains("scene.skybox = reflections.activeSkybox"),
        )
        assertTrue(
            "WorldRenderer updates flat skybox colour via reflections.activeSkybox",
            Regex("""if\s*\(!reflections\.installed\)\s*\{?\s*reflections\.activeSkybox\?\.setColor\(lighting\.sky\[0\], lighting\.sky\[1\], lighting\.sky\[2\], 1f\)""")
                .containsMatchIn(worldSrc),
        )

        val backdropStart = worldSrc.indexOf("private fun syncStudioBackdrop(")
        val backdropEnd = worldSrc.indexOf("private fun syncGlow(")
        assertTrue("syncStudioBackdrop located", backdropStart in 0 until backdropEnd)
        val backdropBody = worldSrc.substring(backdropStart, backdropEnd)
        val restoreIndex = backdropBody.indexOf("scene.skybox = reflections.activeSkybox")
        val destroyPrevIndex = backdropBody.lastIndexOf("if (prev != null) engine.destroySkybox(prev)")
        assertTrue(
            "syncStudioBackdrop restores reflections.activeSkybox before destroying studioSkybox",
            restoreIndex in 0 until destroyPrevIndex,
        )
    }

    @Test
    fun `environment sync guards scene skybox writes while studio backdrop overrides world sky`() {
        val reflectionsSrc = readWorldFile("ReflectionsManager.kt")
        val worldSrc = readWorldFile("WorldRenderer.kt")

        val updateStart = reflectionsSrc.indexOf("fun update(")
        val pollStart = reflectionsSrc.indexOf("fun pollAndInstall(")
        val updateEnd = reflectionsSrc.indexOf("fun destroyRetired(")
        assertTrue("ReflectionsManager.update and pollAndInstall located", updateStart in 0 until pollStart && pollStart < updateEnd)
        val updateBody = reflectionsSrc.substring(updateStart, pollStart)
        val pollBody = reflectionsSrc.substring(pollStart, updateEnd)
        assertTrue("ReflectionsManager.update accepts attachToScene", updateBody.contains("attachToScene: Boolean = true"))
        assertTrue("ReflectionsManager.update forwards attachToScene to pollAndInstall", updateBody.contains("pollAndInstall(engine, scene, attachToScene = attachToScene)"))
        assertTrue("ReflectionsManager.pollAndInstall accepts attachToScene", pollBody.contains("attachToScene: Boolean = true"))
        assertTrue(
            "ReflectionsManager.pollAndInstall guards scene.skybox write with attachToScene",
            Regex("""if\s*\(\s*attachToScene\s*\)\s*(?:\{\s*)?scene\.skybox\s*=\s*newSkybox(?:\s*\})?""").containsMatchIn(pollBody),
        )

        val uninstallStart = reflectionsSrc.indexOf("fun uninstall(")
        val uninstallEnd = reflectionsSrc.indexOf("private fun buildTexture(")
        assertTrue("ReflectionsManager.uninstall located", uninstallStart in 0 until uninstallEnd)
        val uninstallBody = reflectionsSrc.substring(uninstallStart, uninstallEnd)
        assertTrue("ReflectionsManager.uninstall accepts attachToScene", uninstallBody.contains("attachToScene: Boolean = true"))
        assertTrue(
            "ReflectionsManager.uninstall guards scene.skybox write with attachToScene",
            Regex("""if\s*\(\s*attachToScene\s*\)\s*(?:\{\s*)?scene\.skybox\s*=\s*flat(?:\s*\})?""").containsMatchIn(uninstallBody),
        )

        val applyReadyStart = worldSrc.indexOf("private fun applyReadyReflections(")
        val syncEnvStart = worldSrc.indexOf("private fun syncEnvironment(")
        val syncEnvEnd = worldSrc.indexOf("private fun syncSunShadows(")
        assertTrue("applyReadyReflections and syncEnvironment located", applyReadyStart in 0 until syncEnvStart && syncEnvStart < syncEnvEnd)
        val applyReadyBody = worldSrc.substring(applyReadyStart, syncEnvStart)
        assertTrue(
            "applyReadyReflections passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to reflections.pollAndInstall",
            applyReadyBody.contains("attachToScene = !appliedStudioBackdrop.overridesWorldSky"),
        )
        val syncEnvBody = worldSrc.substring(syncEnvStart, syncEnvEnd)
        assertTrue(
            "syncEnvironment passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to reflections.uninstall",
            Regex("""reflections\.uninstall\(\s*engine,\s*scene,\s*lighting\.sky,\s*attachToScene = !appliedStudioBackdrop\.overridesWorldSky,?\s*\)""")
                .containsMatchIn(syncEnvBody),
        )
        assertTrue(
            "syncEnvironment passes attachToScene = !appliedStudioBackdrop.overridesWorldSky to reflections.update",
            Regex("""reflections\.update\(\s*engine,\s*scene,\s*sample,\s*lighting\.ambient,\s*attachToScene = !appliedStudioBackdrop\.overridesWorldSky,?\s*\)""")
                .containsMatchIn(syncEnvBody),
        )
    }

    @Test
    fun `worldRenderer destroy detaches scene skybox before destroying studioSkybox`() {
        val worldSrc = readWorldFile("WorldRenderer.kt")
        val destroyStart = worldSrc.indexOf("override fun destroy()")
        assertTrue("WorldRenderer.destroy located", destroyStart >= 0)
        val destroyBody = worldSrc.substring(destroyStart)

        val detachSkyboxAt = destroyBody.indexOf("scene.skybox = null")
        val destroyStudioAt = destroyBody.indexOf("studioSkybox?.let { engine.destroySkybox(it) }")
        val reflectionsDestroyAt = destroyBody.indexOf("reflections.destroy(engine, scene)")
        assertTrue("scene.skybox = null precedes studioSkybox destruction", detachSkyboxAt in 0 until destroyStudioAt)
        assertTrue("studioSkybox destruction precedes reflections.destroy", destroyStudioAt in 0 until reflectionsDestroyAt)
    }

    @Test
    fun `resolveStudioBackdropLinearColor decodes sRGB channels with DynamicSH srgbToLinear for every mode`() {
        for (mode in StudioBackdropMode.entries) {
            val linear = resolveStudioBackdropLinearColor(mode)
            assertEquals("linear color must have 3 RGB channels for $mode", 3, linear.size)
            assertEquals(
                "red channel mismatch for $mode",
                DynamicSH.srgbToLinear(mode.clearR.coerceIn(0f, 1f).toDouble()).toFloat(),
                linear[0],
                1e-6f,
            )
            assertEquals(
                "green channel mismatch for $mode",
                DynamicSH.srgbToLinear(mode.clearG.coerceIn(0f, 1f).toDouble()).toFloat(),
                linear[1],
                1e-6f,
            )
            assertEquals(
                "blue channel mismatch for $mode",
                DynamicSH.srgbToLinear(mode.clearB.coerceIn(0f, 1f).toDouble()).toFloat(),
                linear[2],
                1e-6f,
            )
        }
    }

    @Test
    fun `resolveStudioBackdropLinearColor matches GLES linear HDR clear color for all studio backdrops`() {
        val zeroSky = floatArrayOf(0f, 0f, 0f)
        for (mode in StudioBackdropMode.entries) {
            val filamentLinear = resolveStudioBackdropLinearColor(mode)
            val glesLinear = resolveGlesClearColor(mode, zeroSky, linearOutput = true)
            assertEquals("red parity with GLES linear HDR for $mode", glesLinear[0], filamentLinear[0], 1e-6f)
            assertEquals("green parity with GLES linear HDR for $mode", glesLinear[1], filamentLinear[1], 1e-6f)
            assertEquals("blue parity with GLES linear HDR for $mode", glesLinear[2], filamentLinear[2], 1e-6f)
        }

        val softSlate = resolveStudioBackdropLinearColor(StudioBackdropMode.SOFT_SLATE)
        assertTrue("SOFT_SLATE linear R must be darker than raw sRGB", softSlate[0] < StudioBackdropMode.SOFT_SLATE.clearR)
        assertTrue("SOFT_SLATE linear G must be darker than raw sRGB", softSlate[1] < StudioBackdropMode.SOFT_SLATE.clearG)
        assertTrue("SOFT_SLATE linear B must be darker than raw sRGB", softSlate[2] < StudioBackdropMode.SOFT_SLATE.clearB)
    }
}
