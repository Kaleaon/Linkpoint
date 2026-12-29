package app.linkpoint.viewer.ui

import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.viewer.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class BomLayerManagerLogicTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    private fun solidFace(textureId: UUID): FaceAppearance = FaceAppearance(textureId = textureId, color = floatArrayOf(1f, 1f, 1f, 1f), repeatU = 1f, repeatV = 1f, glow = 0f)

    @Test
    fun mergeAndDiagnosticsReportAll11BomChannelsMeshBindingAndCompositeOrder() {
        val skinId = UUID.randomUUID()
        val tat1Id = UUID.randomUUID()
        val tat2Id = UUID.randomUUID()
        val auxMaskId = UUID.randomUUID()

        val liveMap = mapOf(
            WearableType.SKIN to listOf(WornWearable(WearableType.SKIN, skinId, name = "Porcelain Skin")),
            WearableType.TATTOO to listOf(
                WornWearable(WearableType.TATTOO, tat1Id, name = "Rosy Blush"),
                WornWearable(WearableType.TATTOO, tat2Id, name = "Freckles"),
            ),
            WearableType.UNIVERSAL to listOf(WornWearable(WearableType.UNIVERSAL, auxMaskId, name = "Manicure Aux1")),
        )

        val merged = BomLayerManagerLogic.mergeWornLayers(
            liveMap = liveMap,
            cofItems = emptyList(),
            inv = InventoryState(),
            resolveSlot = { item, state -> state.resolveWearableType(item) },
            isWearable = { _, _ -> false },
        )
        assertEquals(4, merged.size)

        val headBakeUuid = UUID.randomUUID()
        val avatarTe = TextureEntry(solidFace(FaceAppearance.BLANK_ID), mapOf(AvatarTextureSlots.HEAD_BAKED to solidFace(headBakeUuid)))
        val appearance = AvatarAppearanceState(avatarId = UUID.randomUUID(), textures = avatarTe)

        val meshHeadObj = SimObject(
            localId = 500L,
            fullId = UUID.randomUUID(),
            parentId = 1L,
            attachmentPoint = 18,
            textures = TextureEntry(solidFace(AvatarTextureSlots.BOM_HEAD), emptyMap()),
        )

        val diagnostics = BomLayerManagerLogic.buildBomDiagnostics(
            wornLayers = merged,
            appearanceState = appearance,
            avatarObjectTextures = avatarTe,
            selfAttachments = listOf(meshHeadObj),
        )

        assertEquals(11, diagnostics.size)
        val headDiag = diagnostics.first { it.spec.bakedSlot == AvatarTextureSlots.HEAD_BAKED }
        assertTrue(headDiag.isHiddenClassic)
        assertTrue(headDiag.hasBakedTexture)
        assertEquals(headBakeUuid, headDiag.resolvedTextureId)
        assertEquals(
            listOf(skinId, tat1Id, tat2Id, auxMaskId),
            headDiag.contributingLayers.map { it.itemId },
        )

        val aux1Diag = diagnostics.first { it.spec.bakedSlot == AvatarTextureSlots.AUX1_BAKED }
        assertFalse(aux1Diag.isHiddenClassic)
        assertEquals(listOf(auxMaskId), aux1Diag.contributingLayers.map { it.itemId })
    }

    @Test
    fun slotStacksFilterByCategoryAndChannelAndSummarizeAttachmentsSafely() {
        val tat1 = WornWearable(WearableType.TATTOO, UUID.randomUUID(), name = "Blush")
        val tat2 = WornWearable(WearableType.TATTOO, UUID.randomUUID(), name = "Eyeliner")
        val shirt = WornWearable(WearableType.SHIRT, UUID.randomUUID(), name = "Denim Shirt")
        val skin = WornWearable(WearableType.SKIN, UUID.randomUUID(), name = "Base Skin")
        val layers = listOf(tat1, tat2, shirt, skin)

        val bomOnly = BomLayerManagerLogic.buildSlotStacks(layers, LayerManagerCategory.BOM)
        assertEquals(listOf(WearableType.TATTOO), bomOnly.map { it.wearableType })
        assertEquals(listOf("#1 Base", "#2 Top"), bomOnly.first().layers.indices.map { i -> BomLayerManagerLogic.layerOrderBadge(i, 2) })

        val clothingOnly = BomLayerManagerLogic.buildSlotStacks(layers, LayerManagerCategory.CLOTHING)
        assertEquals(listOf(WearableType.SHIRT), clothingOnly.map { it.wearableType })

        val lowerBakeOnly = BomLayerManagerLogic.buildSlotStacks(layers, LayerManagerCategory.ALL, selectedBakedSlot = AvatarTextureSlots.LOWER_BAKED)
        assertEquals(listOf(WearableType.TATTOO, WearableType.SKIN), lowerBakeOnly.map { it.wearableType })

        val emptyBomSlots = BomLayerManagerLogic.emptyQuickAddSlots(layers, LayerManagerCategory.BOM)
        assertEquals(listOf(WearableType.ALPHA, WearableType.UNIVERSAL), emptyBomSlots)

        // Attachment summary merges scene properties with COF link IDs without assuming SimObject.name.
        val bodyMeshItemId = UUID.randomUUID()
        val bodyLinkId = UUID.randomUUID()
        val cofFolderId = UUID.randomUUID()
        val bodySceneUuid = UUID.randomUUID()
        val inv = InventoryState(
            folders = mapOf(cofFolderId to InventoryFolder(cofFolderId, null, "Current Outfit", 46, 1)),
            items = mapOf(
                cofFolderId to listOf(
                    InventoryItem(bodyLinkId, cofFolderId, "Legacy Body", 24, 6, "", bodyMeshItemId),
                ),
            ),
            loaded = setOf(cofFolderId),
        )
        val meshBodyObj = SimObject(
            localId = 801L,
            fullId = bodySceneUuid,
            parentId = 10L,
            attachmentPoint = 2,
            textures = TextureEntry(solidFace(FaceAppearance.BLANK_ID), mapOf(0 to solidFace(AvatarTextureSlots.BOM_UPPER), 1 to solidFace(AvatarTextureSlots.BOM_LOWER))),
        )
        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofFolderId].orEmpty(),
            inv = inv,
            sceneObjects = listOf(meshBodyObj),
            objectProperties = mapOf(bodySceneUuid to ObjectPropertiesInfo(objectId = bodySceneUuid, name = "Legacy Body")),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
        )
        assertEquals(1, summaries.size)
        assertEquals(bodyMeshItemId, summaries[0].detachItemId)
        assertEquals(listOf("Upper", "Lower"), summaries[0].bomChannelsBound)
    }

    @Test
    fun collectWardrobeCandidatesExcludesTrashAndCofAndFiltersBySlotAndQuery() {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()

        val folders = mapOf(
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
        )
        val wornTatId = UUID.randomUUID()
        val newTatId = UUID.randomUUID()
        val trashTatId = UUID.randomUUID()
        val meshBagId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = folders,
            items = mapOf(
                cofId to listOf(InventoryItem(UUID.randomUUID(), cofId, "Worn Tat", 24, 18, "", wornTatId)),
                trashId to listOf(InventoryItem(trashTatId, trashId, "Trashed Tat", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code)),
                clothingId to listOf(
                    InventoryItem(wornTatId, clothingId, "Worn Tat", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                    InventoryItem(newTatId, clothingId, "Neon Liner BOM", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                    InventoryItem(meshBagId, clothingId, "Messenger Bag", 6, 6, "", UUID.randomUUID()),
                ),
            ),
            loaded = setOf(cofId, trashId, clothingId),
        )

        val tatMatches = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = setOf(wornTatId),
            attachedIds = emptySet(),
            filterSlot = WearableType.TATTOO,
            query = "BOM",
        )
        assertEquals(listOf(newTatId), tatMatches.map { it.targetItemId })
        assertFalse(tatMatches.first().isAlreadyWorn)

        val allMatches = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = setOf(wornTatId),
            attachedIds = emptySet(),
        )
        assertTrue(allMatches.none { it.targetItemId == trashTatId })
        assertTrue(allMatches.first { it.targetItemId == wornTatId }.isAlreadyWorn)
        assertNotNull(allMatches.firstOrNull { it.targetItemId == meshBagId })
    }

    @Test
    fun collectWardrobeCandidatesAndUnloadedWardrobeFolderIdsExcludeLibraryEntries() {
        val rootId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val unloadedPersonalObjectsId = UUID.randomUUID()
        val unloadedPersonalReceivedId = UUID.randomUUID()
        val libRootId = UUID.randomUUID()
        val libClothingId = UUID.randomUUID()
        val unloadedLibObjectsId = UUID.randomUUID()
        val unloadedLibReceivedId = UUID.randomUUID()
        val libOwnerId = UUID.fromString("11111111-1111-0000-0000-000100bba000")

        val personalShirtId = UUID.randomUUID()
        val libraryShirtId = UUID.randomUUID()
        val personalLinkToLibraryId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            libraryOwnerId = libOwnerId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                unloadedPersonalObjectsId to InventoryFolder(unloadedPersonalObjectsId, rootId, "Objects", 6, 1),
                unloadedPersonalReceivedId to InventoryFolder(unloadedPersonalReceivedId, rootId, "Received Items", -1, 1),
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libClothingId to InventoryFolder(libClothingId, libRootId, "Clothing", 5, 1),
                unloadedLibObjectsId to InventoryFolder(unloadedLibObjectsId, libRootId, "Objects", 6, 1),
                unloadedLibReceivedId to InventoryFolder(unloadedLibReceivedId, libRootId, "Received Items", -1, 1),
            ),
            items = mapOf(
                clothingId to listOf(
                    InventoryItem(personalShirtId, clothingId, "Personal Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code),
                    InventoryItem(personalLinkToLibraryId, clothingId, "Library Shirt Link", 24, 18, "", libraryShirtId, flags = WearableType.SHIRT.code),
                ),
                libClothingId to listOf(
                    InventoryItem(libraryShirtId, libClothingId, "Library Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code, ownerId = libOwnerId),
                ),
            ),
            loaded = setOf(rootId, clothingId, libRootId, libClothingId),
        )

        val candidates = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = emptySet(),
            attachedIds = emptySet(),
        )
        assertEquals(listOf(personalShirtId), candidates.map { it.targetItemId })

        val unloaded = BomLayerManagerLogic.unloadedWardrobeFolderIds(inv)
        assertEquals(setOf(unloadedPersonalObjectsId, unloadedPersonalReceivedId), unloaded.toSet())
        assertFalse(unloadedLibObjectsId in unloaded)
        assertFalse(unloadedLibReceivedId in unloaded)
    }

    @Test
    fun attachmentSummariesCorrelateByAttachItemIdWithoutPropertiesIncludeHudsAndDetectPbrLinksetBom() {
        val cofFolderId = UUID.randomUUID()
        val bodyTargetId = UUID.randomUUID()
        val bodyLinkId = UUID.randomUUID()
        val hudTargetId = UUID.randomUUID()
        val hudLinkId = UUID.randomUUID()
        val shirtLinkId = UUID.randomUUID()
        val shirtTargetId = UUID.randomUUID()
        val pbrMatId = UUID.randomUUID()

        val inv = InventoryState(
            folders = mapOf(cofFolderId to InventoryFolder(cofFolderId, null, "Current Outfit", 46, 1)),
            items = mapOf(
                cofFolderId to listOf(
                    InventoryItem(bodyLinkId, cofFolderId, "Maitreya Body", 24, 6, "", bodyTargetId),
                    InventoryItem(hudLinkId, cofFolderId, "AO HUD", 24, 6, "", hudTargetId),
                    // Wearable AT_LINK (assetType=24, invType=18) not in wornWearableItemIds must be excluded via effectiveAssetType.
                    InventoryItem(shirtLinkId, cofFolderId, "Unloaded Shirt Link", 24, 18, "", shirtTargetId, flags = 0),
                ),
            ),
            loaded = setOf(cofFolderId),
        )

        val bodyRoot = SimObject(
            localId = 901L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 2,
            attachItemId = bodyTargetId,
            textures = TextureEntry(solidFace(FaceAppearance.BLANK_ID), emptyMap()),
        )
        val bodyChildWithPbr = SimObject(
            localId = 902L,
            fullId = UUID.randomUUID(),
            parentId = 901L,
            attachmentPoint = 0,
            textures = TextureEntry(solidFace(FaceAppearance.BLANK_ID), mapOf(0 to solidFace(AvatarTextureSlots.BOM_UPPER))),
            materialIds = listOf(FaceAppearance.NULL_ID, pbrMatId),
        )
        val hudRoot = SimObject(
            localId = 903L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 35, // HUD Top Right
            attachItemId = hudTargetId,
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofFolderId].orEmpty(),
            inv = inv,
            sceneObjects = listOf(bodyRoot, bodyChildWithPbr, hudRoot),
            objectProperties = emptyMap(), // Unfetched ObjectProperties
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
            baseColorResolver = { obj, faceIdx ->
                if (obj.localId == bodyChildWithPbr.localId && faceIdx == 1) AvatarTextureSlots.BOM_LOWER else null
            },
            hasPbrOverrides = { false },
        )

        // Exactly 2 rows (body + HUD); no duplicate scene rows and no COF wearable link row.
        assertEquals(2, summaries.size)

        val bodySummary = summaries.first { it.detachItemId == bodyTargetId }
        assertEquals("Maitreya Body", bodySummary.name)
        assertEquals(2, bodySummary.attachmentPoint)
        assertFalse(bodySummary.isHud)
        assertEquals(listOf("Upper", "Lower"), bodySummary.bomChannelsBound)

        val hudSummary = summaries.first { it.detachItemId == hudTargetId }
        assertEquals("AO HUD", hudSummary.name)
        assertEquals(35, hudSummary.attachmentPoint)
        assertTrue(hudSummary.isHud)
        assertTrue(hudSummary.bomChannelsBound.isEmpty())
    }

    @Test
    fun unloadedWearableAtLinkWithZeroFlagsNeverDefaultsToShirtInWardrobePicker() {
        val rootId = UUID.randomUUID()
        val outfitsId = UUID.randomUUID()
        val unloadedLinkTargetId = UUID.randomUUID()
        val realShirtId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                outfitsId to InventoryFolder(outfitsId, rootId, "My Outfits", 48, 1),
            ),
            items = mapOf(
                outfitsId to listOf(
                    // Unloaded AT_LINK wearable with flags == 0
                    InventoryItem(UUID.randomUUID(), outfitsId, "Mystery Wearable Link", 24, 18, "", unloadedLinkTargetId, flags = 0),
                    InventoryItem(realShirtId, outfitsId, "Cotton Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code),
                ),
            ),
            loaded = setOf(outfitsId),
        )

        val shirtCandidates = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = emptySet(),
            attachedIds = emptySet(),
            filterSlot = WearableType.SHIRT,
        )
        assertEquals(listOf(realShirtId), shirtCandidates.map { it.targetItemId })

        val allCandidates = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = emptySet(),
            attachedIds = emptySet(),
        )
        assertTrue(allCandidates.none { it.targetItemId == unloadedLinkTargetId })
    }

    @Test
    fun moveWearableLayerResultReportsNotConnectedAndFormatsTypedErrors() {
        val noopHttp = object : Http {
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
            ): HttpResponse = HttpResponse(500, ByteArray(0))
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val session = ViewerSession(noopHttp, scope)
            val layerId = UUID.randomUUID()

            val offlineRes = session.moveWearableLayerResult(layerId, 1)
            assertEquals(OutfitActionResult.NotConnected, offlineRes)
            assertFalse(session.moveWearableLayer(layerId, 1))
            assertEquals(
                OutfitActionFeedback.Resource(R.string.outfits_action_not_connected),
                InventoryActionLogic.resolveOutfitActionResult(offlineRes) { OutfitActionFeedback.Text("ok") },
            )
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun bomUiFilesContainZeroRawMaterialControlsAndExposePrimaryTestTags() {
        val rawWidgetPattern = Regex("""(?<![A-Za-z0-9_])(Switch|Checkbox|RadioButton|Slider)\s*\(""")
        val files = listOf(
            "src/main/kotlin/app/linkpoint/viewer/ui/BomLayerManagerTab.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/BomLayerCards.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/WardrobeLayerPickerSheet.kt",
            "src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt",
        )
        for (relPath in files) {
            val file = resolveAppFile(relPath)
            assertTrue("Expected UI file to exist: $relPath", file.exists())
            val source = file.readText()
            val match = rawWidgetPattern.find(source)
            assertNull("Found raw Material control '${match?.value}' in $relPath", match)
        }

        val tabSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BomLayerManagerTab.kt").readText()
        assertTrue(tabSrc.contains("bom_open_wardrobe_button"))
        assertTrue(tabSrc.contains("bom_rebake_button"))
        assertTrue(tabSrc.contains("bom_channel_"))

        val cardSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/BomLayerCards.kt").readText()
        assertTrue(cardSrc.contains("bom_layer_up_"))
        assertTrue(cardSrc.contains("bom_layer_down_"))
        assertTrue(cardSrc.contains("bom_layer_remove_"))

        val outfitsSrc = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt").readText()
        assertTrue(outfitsSrc.contains("outfits_tab_layers"))
        assertTrue(outfitsSrc.contains("BomLayerManagerTab"))
    }

    @Test
    fun mergeWornLayersRestoresCofLayerOrderFromWearableOrderDescriptions() {
        val cofId = UUID.randomUUID()
        val rootId = UUID.randomUUID()
        val tat1Id = UUID.randomUUID()
        val tat2Id = UUID.randomUUID()
        val tat3Id = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1)),
            items = mapOf(
                rootId to listOf(
                    InventoryItem(tat1Id, rootId, "Base Blush", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                    InventoryItem(tat2Id, rootId, "Mid Liner", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                    InventoryItem(tat3Id, rootId, "Top Freckles", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                ),
                cofId to listOf(
                    InventoryItem(UUID.randomUUID(), cofId, "Top Freckles", 24, 18, "@1402", tat3Id, flags = WearableType.TATTOO.code),
                    InventoryItem(UUID.randomUUID(), cofId, "Base Blush", 24, 18, "@1400", tat1Id, flags = WearableType.TATTOO.code),
                    InventoryItem(UUID.randomUUID(), cofId, "Mid Liner", 24, 18, "@1401", tat2Id, flags = WearableType.TATTOO.code),
                ),
            ),
            loaded = setOf(cofId, rootId),
        )

        val merged = BomLayerManagerLogic.mergeWornLayers(
            liveMap = emptyMap(),
            cofItems = inv.items[cofId].orEmpty(),
            inv = inv,
            resolveSlot = { item, state -> state.resolveWearableType(item) },
            isWearable = { item, state -> state.resolveWearableType(item) != null },
        )
        assertEquals(listOf(tat1Id, tat2Id, tat3Id), merged.map { it.itemId })
    }

    @Test
    fun buildAttachmentSummariesPreservesLocalIdForSceneOnlyAndMatchedCofAttachments() {
        val cofFolderId = UUID.randomUUID()
        val matchedTargetId = UUID.randomUUID()
        val unmatchedTargetId = UUID.randomUUID()
        val sceneOnlyFullId = UUID.randomUUID()

        val inv = InventoryState(
            folders = mapOf(cofFolderId to InventoryFolder(cofFolderId, null, "Current Outfit", 46, 1)),
            items = mapOf(
                cofFolderId to listOf(
                    InventoryItem(UUID.randomUUID(), cofFolderId, "Matched Coat", 24, 6, "", matchedTargetId),
                    InventoryItem(UUID.randomUUID(), cofFolderId, "Pending Ring", 24, 6, "", unmatchedTargetId),
                ),
            ),
            loaded = setOf(cofFolderId),
        )

        val matchedSceneObj = SimObject(
            localId = 1001L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 1, // Chest
            attachItemId = matchedTargetId,
        )
        val sceneOnlyObj = SimObject(
            localId = 1002L,
            fullId = sceneOnlyFullId,
            parentId = 10L,
            attachmentPoint = 35, // HUD Top Right
            attachItemId = null,
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofFolderId].orEmpty(),
            inv = inv,
            sceneObjects = listOf(matchedSceneObj, sceneOnlyObj),
            objectProperties = mapOf(
                sceneOnlyFullId to ObjectPropertiesInfo(objectId = sceneOnlyFullId, name = "Experience HUD"),
            ),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
        )

        assertEquals(3, summaries.size)

        val matchedSummary = summaries.first { it.detachItemId == matchedTargetId }
        assertEquals(1001L, matchedSummary.localId)

        val unmatchedSummary = summaries.first { it.detachItemId == unmatchedTargetId }
        assertNull(unmatchedSummary.localId)

        val sceneOnlySummary = summaries.first { it.key == "scene_1002" }
        assertNull(sceneOnlySummary.detachItemId)
        assertEquals(1002L, sceneOnlySummary.localId)
        assertEquals("Experience HUD", sceneOnlySummary.name)
        assertTrue(sceneOnlySummary.isHud)
    }

    @Test
    fun buildAttachmentSummariesExcludesCofGesturesAndUnresolvedLinksWhileKeepingAttachablesAndSceneObjects() {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val loadedGestureId = UUID.randomUUID()
        val unloadedGestureId = UUID.randomUUID()
        val unresolvedUnknownId = UUID.randomUUID()
        val unloadedObjId = UUID.randomUUID()
        val unloadedAttachId = UUID.randomUUID()
        val unloadedMeshId = UUID.randomUUID()
        val sceneOnlyAttachId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
            ),
            items = mapOf(
                rootId to listOf(
                    InventoryItem(loadedGestureId, rootId, "Wave Gesture", 21, 20, "", UUID.randomUUID()),
                ),
                cofId to listOf(
                    InventoryItem(UUID.randomUUID(), cofId, "Wave Gesture", 24, 20, "", loadedGestureId),
                    InventoryItem(UUID.randomUUID(), cofId, "Unloaded Dance Gesture", 24, 20, "", unloadedGestureId),
                    InventoryItem(UUID.randomUUID(), cofId, "Unresolved Unknown Link", 24, -1, "", unresolvedUnknownId),
                    InventoryItem(UUID.randomUUID(), cofId, "Unloaded Object", 24, 6, "", unloadedObjId),
                    InventoryItem(UUID.randomUUID(), cofId, "Unloaded Attachment", 24, 17, "", unloadedAttachId),
                    InventoryItem(UUID.randomUUID(), cofId, "Unloaded Mesh", 24, 22, "", unloadedMeshId),
                    InventoryItem(UUID.randomUUID(), cofId, "Base Outfit Folder Link", 25, 8, "", UUID.randomUUID()),
                ),
            ),
            loaded = setOf(rootId, cofId),
        )

        val sceneOnlyObj = SimObject(
            localId = 950L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 5,
            attachItemId = sceneOnlyAttachId,
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofId].orEmpty(),
            inv = inv,
            sceneObjects = listOf(sceneOnlyObj),
            objectProperties = emptyMap(),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
        )

        val detachIds = summaries.mapNotNull { it.detachItemId }.toSet()
        assertEquals(
            setOf(unloadedObjId, unloadedAttachId, unloadedMeshId, sceneOnlyAttachId),
            detachIds,
        )
        assertEquals(4, summaries.size)
        assertFalse(loadedGestureId in detachIds)
        assertFalse(unloadedGestureId in detachIds)
        assertFalse(unresolvedUnknownId in detachIds)
    }

    @Test
    fun buildAttachmentSummariesResolvesCofOnlyHudAndSlotPointsFromTrackedResolver() {
        val cofId = UUID.randomUUID()
        val hudLinkId = UUID.randomUUID()
        val hudTargetId = UUID.randomUUID()
        val chestLinkId = UUID.randomUUID()
        val chestTargetId = UUID.randomUUID()
        val unknownLinkId = UUID.randomUUID()
        val unknownTargetId = UUID.randomUUID()

        val inv = InventoryState(
            folders = mapOf(cofId to InventoryFolder(cofId, null, "Current Outfit", 46, 1)),
            items = mapOf(
                cofId to listOf(
                    InventoryItem(hudLinkId, cofId, "Dance HUD", 24, 6, "", hudTargetId),
                    InventoryItem(chestLinkId, cofId, "Backpack", 24, 6, "", chestTargetId),
                    InventoryItem(unknownLinkId, cofId, "Mystery Item", 24, 6, "", unknownTargetId),
                ),
            ),
            loaded = setOf(cofId),
        )

        val trackedPoints = mapOf(
            hudTargetId to 32, // HUD Top Right
            chestLinkId to 1, // Chest (keyed by link item.id to verify fallback)
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofId].orEmpty(),
            inv = inv,
            sceneObjects = emptyList(),
            objectProperties = emptyMap(),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
            resolveTrackedPointId = { trackedPoints[it] },
        )

        assertEquals(3, summaries.size)

        val hudSummary = summaries.first { it.detachItemId == hudTargetId }
        assertEquals(32, hudSummary.attachmentPoint)
        assertEquals("HUD Top Right", hudSummary.attachmentPointLabel)
        assertTrue(hudSummary.isHud)

        val chestSummary = summaries.first { it.detachItemId == chestTargetId }
        assertEquals(1, chestSummary.attachmentPoint)
        assertEquals("Chest", chestSummary.attachmentPointLabel)
        assertFalse(chestSummary.isHud)

        val unknownSummary = summaries.first { it.detachItemId == unknownTargetId }
        assertEquals(0, unknownSummary.attachmentPoint)
        assertEquals("Attached", unknownSummary.attachmentPointLabel)
        assertFalse(unknownSummary.isHud)
    }

    @Test
    fun buildAttachmentSummariesReconcilesTrackedOnlyAttachmentsWithInventorySceneAndPointFallback() {
        val rootId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val loadedTrackedId = UUID.randomUUID()
        val unloadedTrackedHudId = UUID.randomUUID()
        val trackedWithSceneId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            ),
            items = mapOf(
                objectsId to listOf(
                    InventoryItem(loadedTrackedId, objectsId, "Mesh Wings", 6, 6, "", UUID.randomUUID()),
                    InventoryItem(trackedWithSceneId, objectsId, "BoM Mesh Head", 6, 6, "", UUID.randomUUID()),
                ),
            ),
            loaded = setOf(rootId, objectsId),
        )

        val headRoot = SimObject(
            localId = 1201L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 2, // Skull
            attachItemId = trackedWithSceneId,
            textures = TextureEntry(solidFace(AvatarTextureSlots.BOM_HEAD), emptyMap()),
        )

        val trackedPoints = mapOf(
            loadedTrackedId to 45, // Left Wing
            unloadedTrackedHudId to 35, // HUD Center
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = emptyList(),
            inv = inv,
            sceneObjects = listOf(headRoot),
            objectProperties = emptyMap(),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
            wornAttachmentIds = setOf(loadedTrackedId, unloadedTrackedHudId, trackedWithSceneId),
            resolveTrackedPointId = { trackedPoints[it] },
        )

        assertEquals(3, summaries.size)

        val wings = summaries.first { it.detachItemId == loadedTrackedId }
        assertEquals("Mesh Wings", wings.name)
        assertEquals(45, wings.attachmentPoint)
        assertEquals("Left Wing", wings.attachmentPointLabel)
        assertFalse(wings.isHud)
        assertNull(wings.localId)

        val unloadedHud = summaries.first { it.detachItemId == unloadedTrackedHudId }
        assertEquals("HUD Center Attachment", unloadedHud.name)
        assertEquals(35, unloadedHud.attachmentPoint)
        assertEquals("HUD Center", unloadedHud.attachmentPointLabel)
        assertTrue(unloadedHud.isHud)
        assertNull(unloadedHud.localId)

        val head = summaries.first { it.detachItemId == trackedWithSceneId }
        assertEquals("BoM Mesh Head", head.name)
        assertEquals(2, head.attachmentPoint)
        assertEquals("Skull", head.attachmentPointLabel)
        assertFalse(head.isHud)
        assertEquals(1201L, head.localId)
        assertEquals(listOf("Head"), head.bomChannelsBound)
    }

    @Test
    fun buildAttachmentSummariesDeduplicatesAcrossCofTrackedAndSceneAndExcludesWearables() {
        val rootId = UUID.randomUUID()
        val cofId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val bodyTargetId = UUID.randomUUID()
        val bodyLinkId = UUID.randomUUID()
        val shirtId = UUID.randomUUID()
        val wornWearableId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                cofId to InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
            ),
            items = mapOf(
                cofId to listOf(
                    InventoryItem(bodyLinkId, cofId, "Legacy Mesh Body", 24, 6, "", bodyTargetId),
                ),
                clothingId to listOf(
                    InventoryItem(shirtId, clothingId, "Classic Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code),
                ),
            ),
            loaded = setOf(rootId, cofId, clothingId),
        )

        val bodySceneRoot = SimObject(
            localId = 1301L,
            fullId = UUID.randomUUID(),
            parentId = 10L,
            attachmentPoint = 1, // Chest
            attachItemId = bodyTargetId,
            textures = TextureEntry(
                solidFace(FaceAppearance.BLANK_ID),
                mapOf(0 to solidFace(AvatarTextureSlots.BOM_UPPER), 1 to solidFace(AvatarTextureSlots.BOM_LOWER)),
            ),
        )

        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = inv.items[cofId].orEmpty(),
            inv = inv,
            sceneObjects = listOf(bodySceneRoot),
            objectProperties = emptyMap(),
            selfLocalId = 10L,
            wornWearableItemIds = setOf(wornWearableId),
            wornAttachmentIds = setOf(bodyTargetId, bodyLinkId, shirtId, wornWearableId),
            resolveTrackedPointId = { 1 },
        )

        assertEquals(1, summaries.size)
        val body = summaries.single()
        assertEquals(bodyTargetId, body.detachItemId)
        assertEquals(1301L, body.localId)
        assertEquals(listOf("Upper", "Lower"), body.bomChannelsBound)
        assertEquals(1, body.attachmentPoint)
        assertEquals("Chest", body.attachmentPointLabel)
    }

    @Test
    fun collectWardrobeCandidatesMarksReconciledAndTrackedAttachmentsAsAlreadyWorn() {
        val rootId = UUID.randomUUID()
        val objectsId = UUID.randomUUID()
        val trackedBagId = UUID.randomUUID()
        val unwornHatId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                objectsId to InventoryFolder(objectsId, rootId, "Objects", 6, 1),
            ),
            items = mapOf(
                objectsId to listOf(
                    InventoryItem(trackedBagId, objectsId, "Tracked Messenger Bag", 6, 6, "", UUID.randomUUID()),
                    InventoryItem(unwornHatId, objectsId, "Unworn Sun Hat", 6, 6, "", UUID.randomUUID()),
                ),
            ),
            loaded = setOf(rootId, objectsId),
        )

        val wornAttachmentIds = setOf(trackedBagId)
        val summaries = BomLayerManagerLogic.buildAttachmentSummaries(
            cofItems = emptyList(),
            inv = inv,
            sceneObjects = emptyList(),
            objectProperties = emptyMap(),
            selfLocalId = 10L,
            wornWearableItemIds = emptySet(),
            wornAttachmentIds = wornAttachmentIds,
            resolveTrackedPointId = { if (it == trackedBagId) 9 else null },
        )
        val attachedTargetIds = buildSet {
            val _ = addAll(wornAttachmentIds)
            for (summary in summaries) {
                summary.detachItemId?.let { val _ = add(it) }
            }
        }

        val candidates = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = emptySet(),
            attachedIds = attachedTargetIds,
            category = LayerManagerCategory.ATTACHMENTS,
        )

        val bag = candidates.first { it.targetItemId == trackedBagId }
        val hat = candidates.first { it.targetItemId == unwornHatId }
        assertTrue(bag.isAlreadyWorn)
        assertFalse(hat.isAlreadyWorn)
    }

    @Test
    fun collectWardrobeCandidatesExcludesLinksTargetingItemsInTrash() {
        val rootId = UUID.randomUUID()
        val trashId = UUID.randomUUID()
        val trashSubfolderId = UUID.randomUUID()
        val clothingId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        val liveShirtId = UUID.randomUUID()
        val trashedTatId = UUID.randomUUID()
        val trashedBagId = UUID.randomUUID()
        val liveShirtLinkId = UUID.randomUUID()
        val trashedTatLinkId = UUID.randomUUID()
        val trashedBagLinkId = UUID.randomUUID()

        val inv = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
                trashSubfolderId to InventoryFolder(trashSubfolderId, trashId, "Old Attachments", -1, 1),
                clothingId to InventoryFolder(clothingId, rootId, "Clothing", 5, 1),
                outfitId to InventoryFolder(outfitId, rootId, "Saved Outfit", 47, 1),
            ),
            items = mapOf(
                clothingId to listOf(
                    InventoryItem(liveShirtId, clothingId, "Live Shirt", 5, 18, "", UUID.randomUUID(), flags = WearableType.SHIRT.code),
                ),
                trashId to listOf(
                    InventoryItem(trashedTatId, trashId, "Trashed Tattoo", 5, 18, "", UUID.randomUUID(), flags = WearableType.TATTOO.code),
                ),
                trashSubfolderId to listOf(
                    InventoryItem(trashedBagId, trashSubfolderId, "Trashed Bag", 6, 6, "", UUID.randomUUID()),
                ),
                outfitId to listOf(
                    InventoryItem(liveShirtLinkId, outfitId, "Live Shirt Link", 24, 18, "", liveShirtId, flags = WearableType.SHIRT.code),
                    InventoryItem(trashedTatLinkId, outfitId, "Trashed Tattoo Link", 24, 18, "", trashedTatId, flags = WearableType.TATTOO.code),
                    InventoryItem(trashedBagLinkId, outfitId, "Trashed Bag Link", 24, 6, "", trashedBagId),
                ),
            ),
            loaded = setOf(rootId, trashId, trashSubfolderId, clothingId, outfitId),
        )

        val candidates = BomLayerManagerLogic.collectWardrobeCandidates(
            inv = inv,
            wornWearableIds = emptySet(),
            attachedIds = emptySet(),
        )

        assertEquals(listOf(liveShirtId), candidates.map { it.targetItemId })
        assertTrue(candidates.none { it.targetItemId == trashedTatId })
        assertTrue(candidates.none { it.targetItemId == trashedBagId })
    }
}
