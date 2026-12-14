package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.model.ObjectPropertiesInfo
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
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

    private fun solidFace(textureId: UUID): FaceAppearance =
        FaceAppearance(textureId = textureId, color = floatArrayOf(1f, 1f, 1f, 1f), repeatU = 1f, repeatV = 1f, glow = 0f)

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
}
