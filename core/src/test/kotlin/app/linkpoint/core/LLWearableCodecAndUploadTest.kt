package app.linkpoint.core

import app.linkpoint.core.appearance.BakedTextureLayer
import app.linkpoint.core.cache.DiskByteCache
import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.login.LoginResult
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.model.WearableLayerOrderCodec
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.model.WornWearable
import app.linkpoint.core.net.Caps
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UdpAssetUploader
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import app.linkpoint.core.scene.WearableSaleInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.roundToInt

class LLWearableCodecAndUploadTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val bodyPartsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000013")
    private val clothingFolderId = UUID.fromString("00000000-0000-4000-8000-000000000005")
    private val cofId = UUID.fromString("00000000-0000-4000-8000-000000000046")

    private val shapeItemId = UUID.fromString("11111111-1111-4000-8000-000000000001")
    private val shapeAssetId = UUID.fromString("22222222-1111-4000-8000-000000000001")
    private val updatedShapeAssetId = UUID.fromString("33333333-1111-4000-8000-000000000001")

    private val skinItemId = UUID.fromString("11111111-1111-4000-8000-000000000002")
    private val skinAssetId = UUID.fromString("22222222-1111-4000-8000-000000000002")
    private val copiedSkinItemId = UUID.fromString("44444444-1111-4000-8000-000000000002")
    private val copiedSkinAssetId = UUID.fromString("55555555-1111-4000-8000-000000000002")

    private val tattooItemId = UUID.fromString("11111111-1111-4000-8000-000000000014")
    private val tattooAssetId = UUID.fromString("22222222-1111-4000-8000-000000000014")

    private data class RecordedHttpCall(
        val method: String,
        val url: String,
        val body: ByteArray?,
    )

    @Test
    fun capsWantedExcludesNonexistentUpdateWearableCapabilities() {
        assertFalse(
            "Caps.WANTED must not request nonexistent UpdateWearableAgentInventory",
            "UpdateWearableAgentInventory" in Caps.WANTED,
        )
        assertFalse(
            "Caps.WANTED must not request nonexistent UpdateAgentInventory",
            "UpdateAgentInventory" in Caps.WANTED,
        )
    }

    @Test
    fun llWearableRoundTripsAllWearableTypesLosslesslyIncludingUnknownParamsAndTextures() {
        val creatorId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
        val ownerId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000002")
        val lastOwnerId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000003")
        val groupId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000004")
        val headTex = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000001")
        val upperTex = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000002")
        val unknownTex = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000099")

        val typesToVerify = listOf(
            WearableType.SHAPE,
            WearableType.SKIN,
            WearableType.HAIR,
            WearableType.EYES,
            WearableType.SHIRT,
            WearableType.TATTOO,
        )

        for (type in typesToVerify) {
            val rawAsset = buildString {
                append("LLWearable version 22\n")
                append("Custom ${type.label}\n")
                append("Authored on desktop viewer\n")
                append("\n")
                append("\tpermissions 0\n")
                append("\t{\n")
                append("\t\tbase_mask\t7fffffff\n")
                append("\t\towner_mask\t0008e000\n")
                append("\t\tgroup_mask\t00002000\n")
                append("\t\teveryone_mask\t00000000\n")
                append("\t\tnext_owner_mask\t00082000\n")
                append("\t\tcreator_id\t$creatorId\n")
                append("\t\towner_id\t$ownerId\n")
                append("\t\tlast_owner_id\t$lastOwnerId\n")
                append("\t\tgroup_id\t$groupId\n")
                append("\t}\n")
                append("\tsale_info\t0\n")
                append("\t{\n")
                append("\t\tsale_type\tcopy\n")
                append("\t\tsale_price\t250\n")
                append("\t}\n")
                append("type ${type.code}\n")
                append("parameters 5\n")
                append("33 .75\n")
                append("110 0.42\n")
                append("777 -.25\n")
                append("9999 1.125\n")
                append("5001 0\n")
                append("textures 3\n")
                append("${AvatarTextureSlots.HEAD_BODYPAINT} $headTex\n")
                append("${AvatarTextureSlots.UPPER_BODYPAINT} $upperTex\n")
                append("99 $unknownTex\n")
            }

            val parsed = LLWearable.parse(rawAsset.toByteArray(Charsets.UTF_8))
            assertEquals(22, parsed.version)
            assertEquals("Custom ${type.label}", parsed.name)
            assertEquals("Authored on desktop viewer", parsed.description)
            assertEquals(type.code, parsed.typeCode)
            assertEquals(type, parsed.wearableType)
            assertEquals(0x7FFFFFFFL, parsed.permissions.baseMask)
            assertEquals(0x0008E000L, parsed.permissions.ownerMask)
            assertEquals(0x00002000L, parsed.permissions.groupMask)
            assertEquals(0x00082000L, parsed.permissions.nextOwnerMask)
            assertEquals(creatorId, parsed.permissions.creatorId)
            assertEquals(ownerId, parsed.permissions.ownerId)
            assertEquals(lastOwnerId, parsed.permissions.lastOwnerId)
            assertEquals(groupId, parsed.permissions.groupId)
            assertEquals("copy", parsed.saleInfo.saleType)
            assertEquals(250, parsed.saleInfo.salePrice)
            assertEquals(5, parsed.parameters.size)
            assertEquals(0.75f, parsed.parameters[33]!!, 1e-5f)
            assertEquals(0.42f, parsed.parameters[110]!!, 1e-5f)
            assertEquals(-0.25f, parsed.parameters[777]!!, 1e-5f)
            assertEquals(1.125f, parsed.parameters[9999]!!, 1e-5f)
            assertEquals(0f, parsed.parameters[5001]!!, 1e-5f)
            assertEquals(3, parsed.textures.size)
            assertEquals(headTex, parsed.textures[AvatarTextureSlots.HEAD_BODYPAINT])
            assertEquals(upperTex, parsed.textures[AvatarTextureSlots.UPPER_BODYPAINT])
            assertEquals(unknownTex, parsed.textures[99])

            val serialized = parsed.serializeBytes()
            val serializedText = serialized.toString(Charsets.UTF_8)
            assertFalse(
                "Serialized LLWearable must not contain an extra blank line before permissions",
                serializedText.contains("Authored on desktop viewer\n\n\tpermissions"),
            )
            val reparsed = LLWearable.parse(serialized)
            assertEquals(parsed, reparsed)
            assertEquals(listOf(33, 110, 777, 9999, 5001), reparsed.parameters.keys.toList())
            assertEquals(
                listOf(AvatarTextureSlots.HEAD_BODYPAINT, AvatarTextureSlots.UPPER_BODYPAINT, 99),
                reparsed.textures.keys.toList(),
            )
        }
    }

    @Test
    fun visualParamsExposesCuratedSlidersAndTextureSlotsForAllWearableFamilies() {
        assertTrue(VisualParams.slidersFor(WearableType.SHAPE).size >= 17)
        assertTrue(VisualParams.slidersFor(WearableType.SKIN).any { it.label == "Skin Color" })
        assertTrue(VisualParams.slidersFor(WearableType.HAIR).isNotEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.EYES).isNotEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.SHIRT).isNotEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.SKIRT).isNotEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.PHYSICS).isNotEmpty())
        // Universal, Tattoo, and Alpha have no group="0" wire parameters in avatar_lad.xml.
        assertTrue(VisualParams.slidersFor(WearableType.UNIVERSAL).isEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.TATTOO).isEmpty())
        assertTrue(VisualParams.slidersFor(WearableType.ALPHA).isEmpty())

        assertTrue(VisualParams.textureSlotsFor(WearableType.SKIN).any { it.teIndex == AvatarTextureSlots.HEAD_BODYPAINT })
        assertTrue(VisualParams.textureSlotsFor(WearableType.SKIN).any { it.teIndex == AvatarTextureSlots.UPPER_BODYPAINT })
        assertTrue(VisualParams.textureSlotsFor(WearableType.EYES).any { it.teIndex == AvatarTextureSlots.EYES_IRIS })
        assertTrue(VisualParams.textureSlotsFor(WearableType.HAIR).any { it.teIndex == AvatarTextureSlots.HAIR })
        assertTrue(VisualParams.textureSlotsFor(WearableType.TATTOO).isNotEmpty())
        assertTrue(VisualParams.textureSlotsFor(WearableType.UNIVERSAL).isNotEmpty())

        for (spec in VisualParams.ALL_SLIDERS) {
            val expectedWireIndex = VisualParams.wireIndexForParamId(spec.id)
            assertTrue(
                "Slider ${spec.label} (id=${spec.id}) must map to a valid group=0 wire index",
                expectedWireIndex in 0 until VisualParams.STANDARD_PARAM_COUNT,
            )
            assertEquals(
                "Slider ${spec.label} (id=${spec.id}) paramIndex must match canonical wire index",
                expectedWireIndex,
                spec.paramIndex,
            )
            assertTrue(
                "Slider ${spec.label} paramIndex ${spec.paramIndex} must fit inside 249-byte VisualParams",
                spec.paramIndex in 0 until VisualParams.STANDARD_PARAM_COUNT,
            )
            assertTrue("Slider ${spec.label} must have max > min", spec.valueMax > spec.valueMin)
        }
    }

    @Test
    fun allSlidersHaveUniqueIdsCanonicalWireIndicesAndNoShapeCollisions() {
        val all = VisualParams.ALL_SLIDERS
        assertEquals(
            "ALL_SLIDERS must not contain duplicate parameter IDs",
            all.size,
            all.map { it.id }.toSet().size,
        )

        val shapeIds = VisualParams.EDITABLE_SLIDERS.map { it.id }.toSet()
        val shapeWireIndices = VisualParams.EDITABLE_SLIDERS.map { it.paramIndex }.toSet()
        val nonShapeSliders = VisualParams.SKIN_SLIDERS +
            VisualParams.HAIR_SLIDERS +
            VisualParams.EYES_SLIDERS +
            VisualParams.CLOTHING_SLIDERS

        for (spec in nonShapeSliders) {
            assertFalse(
                "Non-shape slider ${spec.label} (${spec.wearableType}) must not reuse shape ID ${spec.id}",
                spec.id in shapeIds,
            )
            if (spec.paramIndex >= 0) {
                assertFalse(
                    "Non-shape slider ${spec.label} (id=${spec.id}) must not collide with shape wire index ${spec.paramIndex}",
                    spec.paramIndex in shapeWireIndices,
                )
            }
        }

        // Official shape IDs 656, 675, 676, and 678 must remain intact in SLIDER_BY_ID.
        val expectedShapeMappings = mapOf(
            656 to 109,
            675 to VisualParams.IDX_HAND_SIZE,
            676 to VisualParams.IDX_LOVE_HANDLES,
            678 to 118,
        )
        for ((paramId, expectedWireIndex) in expectedShapeMappings) {
            val spec = VisualParams.SLIDER_BY_ID[paramId]
            assertNotNull("Missing shape spec for id=$paramId", spec)
            assertEquals(WearableType.SHAPE, spec!!.wearableType)
            assertEquals(expectedWireIndex, spec.paramIndex)
        }

        // Spot-check canonical non-shape wire indices and ranges from shape_params.json.
        val skinColor = VisualParams.SLIDER_BY_ID[110]!!
        assertEquals(WearableType.SKIN, skinColor.wearableType)
        assertEquals(37, skinColor.paramIndex)
        assertEquals(0f, skinColor.valueMin, 1e-6f)
        assertEquals(0.1f, skinColor.valueMax, 1e-6f)

        val shoeHeight = VisualParams.SLIDER_BY_ID[654]!!
        assertEquals(WearableType.SHOES, shoeHeight.wearableType)
        assertEquals(108, shoeHeight.paramIndex)
        assertEquals(0f, shoeHeight.valueMin, 1e-6f)
        assertEquals(2.0f, shoeHeight.valueMax, 1e-6f)

        val lipgloss = VisualParams.SLIDER_BY_ID[702]!!
        assertEquals(WearableType.SKIN, lipgloss.wearableType)
        assertEquals(128, lipgloss.paramIndex)
        assertEquals(0f, lipgloss.valueMin, 1e-6f)
        assertEquals(1f, lipgloss.valueMax, 1e-6f)

        val skirtRed = VisualParams.SLIDER_BY_ID[921]!!
        assertEquals(WearableType.SKIRT, skirtRed.wearableType)
        assertEquals(211, skirtRed.paramIndex)

        val breastMass = VisualParams.SLIDER_BY_ID[10000]!!
        assertEquals(WearableType.PHYSICS, breastMass.wearableType)
        assertEquals(214, breastMass.paramIndex)
        assertEquals(0.1f, breastMass.valueMin, 1e-6f)
        assertEquals(1.0f, breastMass.valueMax, 1e-6f)
        assertEquals("female", breastMass.sex)

        // Legacy invalid/non-group-0 IDs must be absent from the curated slider catalog.
        for (removedId in listOf(118, 120, 600, 601, 602, 615, 667, 668, 620, 843, 845, 1071, 1200, 1055)) {
            assertNull("Removed invalid ID $removedId must not be in SLIDER_BY_ID", VisualParams.SLIDER_BY_ID[removedId])
        }
    }

    @Test
    fun editingNonShapeSlidersNeverCorruptsShapeWireBytes() {
        val baseline = VisualParams.defaultParams()
        val shapeWireIndices = VisualParams.EDITABLE_SLIDERS.map { it.paramIndex }
        val nonShapeSliders = VisualParams.SKIN_SLIDERS +
            VisualParams.HAIR_SLIDERS +
            VisualParams.EYES_SLIDERS +
            VisualParams.CLOTHING_SLIDERS

        var viaWriteSlider = baseline.copyOf()
        for (spec in nonShapeSliders) {
            assertTrue(
                "Non-shape slider ${spec.label} (id=${spec.id}) must have valid wire index",
                spec.paramIndex in 0 until VisualParams.STANDARD_PARAM_COUNT,
            )
            viaWriteSlider = VisualParams.writeSlider(viaWriteSlider, spec, 1.0f)
            assertEquals(
                "Non-shape slider ${spec.label} (id=${spec.id}) must update its wire byte",
                255,
                viaWriteSlider[spec.paramIndex].toInt() and 0xFF,
            )
        }
        for (idx in shapeWireIndices) {
            assertEquals(
                "Shape wire byte $idx must not change when editing non-shape sliders via writeSlider",
                baseline[idx],
                viaWriteSlider[idx],
            )
        }

        // Editing via LLWearable.withSliderNormalized + applyToVisualParams must also leave all shape bytes intact.
        var viaWearable = baseline.copyOf()
        for ((type, specs) in nonShapeSliders.groupBy { it.wearableType }) {
            var wearable = LLWearable.createDefault(type, "Test ${type.label}")
            for (spec in specs) {
                wearable = wearable.withSliderNormalized(spec, 0.9f)
            }
            // Even if a non-shape wearable carries a stray shape parameter ID, scoped lookup must ignore it.
            wearable = wearable.withParameter(33, 2.0f)
            viaWearable = wearable.applyToVisualParams(viaWearable)
        }
        for (idx in shapeWireIndices) {
            assertEquals(
                "Shape wire byte $idx must not change when applying non-shape wearables",
                baseline[idx],
                viaWearable[idx],
            )
        }
    }

    @Test
    fun avatarTextureSlotRegistryCoversAll45OfficialIndicesWithoutCollisionsAndMatchesVisualParamsAndBaking() {
        // Verify all 45 official Second Life ETextureIndex constants (0..44)
        val expectedConstants = mapOf(
            0 to AvatarTextureSlots.HEAD_BODYPAINT,
            1 to AvatarTextureSlots.UPPER_SHIRT,
            2 to AvatarTextureSlots.LOWER_PANTS,
            3 to AvatarTextureSlots.EYES_IRIS,
            4 to AvatarTextureSlots.HAIR,
            5 to AvatarTextureSlots.UPPER_BODYPAINT,
            6 to AvatarTextureSlots.LOWER_BODYPAINT,
            7 to AvatarTextureSlots.LOWER_SHOES,
            8 to AvatarTextureSlots.HEAD_BAKED,
            9 to AvatarTextureSlots.UPPER_BAKED,
            10 to AvatarTextureSlots.LOWER_BAKED,
            11 to AvatarTextureSlots.EYES_BAKED,
            12 to AvatarTextureSlots.LOWER_SOCKS,
            13 to AvatarTextureSlots.UPPER_JACKET,
            14 to AvatarTextureSlots.LOWER_JACKET,
            15 to AvatarTextureSlots.UPPER_GLOVES,
            16 to AvatarTextureSlots.UPPER_UNDERSHIRT,
            17 to AvatarTextureSlots.LOWER_UNDERPANTS,
            18 to AvatarTextureSlots.SKIRT,
            19 to AvatarTextureSlots.SKIRT_BAKED,
            20 to AvatarTextureSlots.HAIR_BAKED,
            21 to AvatarTextureSlots.LOWER_ALPHA,
            22 to AvatarTextureSlots.UPPER_ALPHA,
            23 to AvatarTextureSlots.HEAD_ALPHA,
            24 to AvatarTextureSlots.EYES_ALPHA,
            25 to AvatarTextureSlots.HAIR_ALPHA,
            26 to AvatarTextureSlots.HEAD_TATTOO,
            27 to AvatarTextureSlots.UPPER_TATTOO,
            28 to AvatarTextureSlots.LOWER_TATTOO,
            29 to AvatarTextureSlots.HEAD_UNIVERSAL_TATTOO,
            30 to AvatarTextureSlots.UPPER_UNIVERSAL_TATTOO,
            31 to AvatarTextureSlots.LOWER_UNIVERSAL_TATTOO,
            32 to AvatarTextureSlots.SKIRT_UNIVERSAL_TATTOO,
            33 to AvatarTextureSlots.HAIR_UNIVERSAL_TATTOO,
            34 to AvatarTextureSlots.EYES_UNIVERSAL_TATTOO,
            35 to AvatarTextureSlots.LEFT_ARM_UNIVERSAL_TATTOO,
            36 to AvatarTextureSlots.LEFT_LEG_UNIVERSAL_TATTOO,
            37 to AvatarTextureSlots.AUX1_UNIVERSAL_TATTOO,
            38 to AvatarTextureSlots.AUX2_UNIVERSAL_TATTOO,
            39 to AvatarTextureSlots.AUX3_UNIVERSAL_TATTOO,
            40 to AvatarTextureSlots.LEFTARM_BAKED,
            41 to AvatarTextureSlots.LEFTLEG_BAKED,
            42 to AvatarTextureSlots.AUX1_BAKED,
            43 to AvatarTextureSlots.AUX2_BAKED,
            44 to AvatarTextureSlots.AUX3_BAKED,
        )
        assertEquals(AvatarTextureSlots.NUM_INDICES, expectedConstants.size)
        for ((expectedIndex, actualConst) in expectedConstants) {
            assertEquals("ETextureIndex constant mismatch for $expectedIndex", expectedIndex, actualConst)
        }

        val wearableIndices = AvatarTextureSlots.WEARABLE_SLOTS.map { it.teIndex }
        val bakedIndices = AvatarTextureSlots.BAKED_INDEX_TO_SLOT.toList()

        // No duplicates within wearable or baked slots, zero overlap between them, and exact 0..44 coverage.
        assertEquals("Wearable slots must have unique teIndex values", wearableIndices.size, wearableIndices.toSet().size)
        assertEquals("Baked slots must have unique teIndex values", bakedIndices.size, bakedIndices.toSet().size)
        assertEquals(11, bakedIndices.size)
        assertEquals(34, wearableIndices.size)
        assertTrue(
            "Wearable and baked slot indices must not collide",
            wearableIndices.toSet().intersect(bakedIndices.toSet()).isEmpty(),
        )
        assertEquals((0 until AvatarTextureSlots.NUM_INDICES).toSet(), AvatarTextureSlots.ALL_TEXTURE_INDICES)

        // Verify all 15 textured wearable types map to their exact official ETextureIndex slots.
        fun slotIndices(type: WearableType): List<Int> = VisualParams.textureSlotsFor(type).map { it.teIndex }

        assertEquals(15, VisualParams.TEXTURE_SLOTS_BY_WEARABLE.size)
        assertEquals(listOf(0, 5, 6), slotIndices(WearableType.SKIN))
        assertEquals(listOf(4), slotIndices(WearableType.HAIR))
        assertEquals(listOf(3), slotIndices(WearableType.EYES))
        assertEquals(listOf(1), slotIndices(WearableType.SHIRT))
        assertEquals(listOf(2), slotIndices(WearableType.PANTS))
        assertEquals(listOf(7), slotIndices(WearableType.SHOES))
        assertEquals(listOf(12), slotIndices(WearableType.SOCKS))
        assertEquals(listOf(13, 14), slotIndices(WearableType.JACKET))
        assertEquals(listOf(15), slotIndices(WearableType.GLOVES))
        assertEquals(listOf(16), slotIndices(WearableType.UNDERSHIRT))
        assertEquals(listOf(17), slotIndices(WearableType.UNDERPANTS))
        assertEquals(listOf(18), slotIndices(WearableType.SKIRT))
        assertEquals(listOf(23, 22, 21, 24, 25), slotIndices(WearableType.ALPHA))
        assertEquals(setOf(21, 22, 23, 24, 25), slotIndices(WearableType.ALPHA).toSet())
        assertEquals(listOf(26, 27, 28), slotIndices(WearableType.TATTOO))
        assertEquals((29..39).toList(), slotIndices(WearableType.UNIVERSAL))

        // Verify exact slot parity between VisualParams.TEXTURE_SLOTS_BY_WEARABLE and BakedTextureLayer.
        val visualParamsAllSlots = VisualParams.TEXTURE_SLOTS_BY_WEARABLE.values.flatten().map { it.teIndex }.toSet()
        val bakedLayerAllSlots = BakedTextureLayer.entries.flatMap { it.textureSlots }.toSet()
        assertEquals("VisualParams and BakedTextureLayer must cover the exact same wearable slots", visualParamsAllSlots, bakedLayerAllSlots)
        for (layer in BakedTextureLayer.entries) {
            for (wType in layer.contributingWearables) {
                val layerTypeSlots = layer.textureSlotsFor(wType).map { it.teIndex }
                val editorSlots = VisualParams.textureSlotsFor(wType).map { it.teIndex }.toSet()
                assertTrue(
                    "All slots for ${layer.name}/${wType.name} must exist in VisualParams.TEXTURE_SLOTS_BY_WEARABLE",
                    editorSlots.containsAll(layerTypeSlots),
                )
            }
        }
    }

    @Test
    fun fetchWearableUsesBodypartAndClothingQueryKeysAndCachesOnDisk() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val tempDir = Files.createTempDirectory("linkpoint-wearable-cache-test").toFile()
        val cache = DiskByteCache(tempDir, initialMaxBytes = 4L * 1024L * 1024L)
        val shapeBytes = LLWearable.createDefault(WearableType.SHAPE, "Starter Shape").serializeBytes()
        val tattooBytes = LLWearable.createDefault(WearableType.TATTOO, "Sleeve Tattoo").serializeBytes()

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = true,
            assets = mapOf(
                "bodypart_id=$shapeAssetId" to shapeBytes,
                "clothing_id=$tattooAssetId" to tattooBytes,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, assetDiskCache = cache, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim))
            val _ = session.capabilities.awaitState(what = "ViewerAsset cap") { "ViewerAsset" in it }
            val fetchedShape = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
            assertEquals("Starter Shape", fetchedShape.name)
            assertEquals(WearableType.SHAPE, fetchedShape.wearableType)

            val fetchedTattoo = session.fetchWearableAsset(tattooAssetId, WearableType.TATTOO)
            assertEquals("Sleeve Tattoo", fetchedTattoo.name)
            assertEquals(WearableType.TATTOO, fetchedTattoo.wearableType)

            assertEquals(1, calls.count { it.url.contains("bodypart_id=$shapeAssetId") })
            assertEquals(1, calls.count { it.url.contains("clothing_id=$tattooAssetId") })

            // Second fetch must be served from disk cache without hitting HTTP again.
            val cachedShape = session.fetchWearableAsset(shapeAssetId, WearableType.SHAPE)
            assertEquals(fetchedShape, cachedShape)
            assertEquals(1, calls.count { it.url.contains("bodypart_id=$shapeAssetId") })
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun saveWearableInPlaceUpdatesInventoryWornStatePacketsAndSurvivesRebake() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val originalShape = LLWearable(
            version = 22,
            name = "My Shape",
            description = "Everyday shape",
            permissions = WearablePermissions(ownerMask = InventoryItem.PERM_ALL),
            saleInfo = WearableSaleInfo(),
            typeCode = WearableType.SHAPE.code,
            parameters = linkedMapOf(33 to 0.50f, 8888 to 0.33f),
            textures = emptyMap(),
        )
        val uploadedBodies = CopyOnWriteArrayList<ByteArray>()
        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            assets = mapOf("bodypart_id=$shapeAssetId" to originalShape.serializeBytes()),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim)
            val secureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "ViewerAsset cap") { "ViewerAsset" in it }
            session.fetchInventoryFolder(bodyPartsFolderId)
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "My Shape"),
                    WornWearable(WearableType.SKIN, skinItemId, skinAssetId, "Locked Skin"),
                ),
            )
            val _ = session.wornWearables.awaitState(what = "worn shape") {
                it[WearableType.SHAPE]?.firstOrNull()?.assetId == shapeAssetId
            }
            assertTrue(session.canModifyWearable(WearableType.SHAPE))
            assertTrue(session.canSaveWearableInPlace(WearableType.SHAPE))

            val loaded = session.fetchWornWearable(WearableType.SHAPE)
            assertNotNull(loaded)
            val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
            val shoulderSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 36 }
            val edited = loaded!!
                .withSliderNormalized(heightSpec, 0.85f)
                .withSliderNormalized(shoulderSpec, 0.15f)
            val editedVisualParams = edited.applyToVisualParams(VisualParams.defaultParams())

            var derivedAssetId: UUID? = null
            val responder = scope.launch {
                val body = sim.awaitPacket(Msg.AssetUploadRequest)
                val r = WireReader(body)
                val txId = r.uuid()
                val assetType = r.u8()
                r.bool() // tempfile
                r.bool() // storeLocal
                val data = r.bin2()
                uploadedBodies += data
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                derivedAssetId = expectedAsset
                val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
            }

            val newAsset = session.saveWearableInPlace(WearableType.SHAPE, edited, editedVisualParams)
            responder.join()
            assertEquals(derivedAssetId, newAsset)

            // Uploaded payload must preserve unknown parameter 8888 and write true avatar_lad.xml floats.
            assertEquals(1, uploadedBodies.size)
            val uploadedWearable = LLWearable.parse(uploadedBodies.first())
            assertEquals(VisualParams.normalizedToWearableFloat(heightSpec, 0.85f), uploadedWearable.parameters[33]!!, 1e-4f)
            assertEquals(VisualParams.normalizedToWearableFloat(shoulderSpec, 0.15f), uploadedWearable.parameters[36]!!, 1e-4f)
            assertEquals(0.33f, uploadedWearable.parameters[8888]!!, 1e-4f)

            // UpdateInventoryItem must be sent after AssetUploadComplete.
            val _ = sim.awaitPacket(Msg.UpdateInventoryItem)

            // Inventory item keeps same itemId (preserving My Outfits links) with updated assetId.
            val invItem = session.inventory.value.findItem(shapeItemId)
            assertNotNull(invItem)
            assertEquals(derivedAssetId, invItem!!.assetId)

            // Worn wearables updated to new assetId.
            assertEquals(derivedAssetId, session.wornWearables.value[WearableType.SHAPE]?.firstOrNull()?.assetId)

            // Outbound UDP packets include AgentIsNowWearing and AgentSetAppearance.
            val _ = sim.awaitPacket(Msg.AgentIsNowWearing)
            val _ = sim.awaitPacket(Msg.AgentSetAppearance)

            // Simulate server-side AvatarAppearance rebake echoing the saved visualParams.
            sendAvatarAppearance(sim, sim.agent, editedVisualParams, appearanceVersion = 2)
            val _ = session.scene.awaitSceneValue(what = "rebaked avatar visualParams") { scene ->
                val vp = scene.avatarAppearance(sim.agent)?.visualParams
                if (vp != null && vp.size > VisualParams.IDX_HEIGHT &&
                    (vp[VisualParams.IDX_HEIGHT].toInt() and 0xFF) == (0.85f * 255f).roundToInt()
                ) {
                    vp
                } else {
                    null
                }
            }
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun noModifyWearableGuidesSaveAsCopySwapsCofAndRespectsRlvaLock() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val lockedSkin = LLWearable.createDefault(WearableType.SKIN, "Creator Skin")
        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = true,
            assets = mapOf("bodypart_id=$skinAssetId" to lockedSkin.serializeBytes()),
            onNewFileUpload = { _, _ -> copiedSkinItemId to copiedSkinAssetId },
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim)
            val loginSecureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "NewFileAgentInventory cap") {
                "NewFileAgentInventory" in it
            }
            session.fetchInventoryFolder(bodyPartsFolderId)
            sendAgentWearablesUpdate(
                sim,
                listOf(WornWearable(WearableType.SKIN, skinItemId, skinAssetId, "Creator Skin")),
            )
            val _ = session.wornWearables.awaitState(what = "worn skin") {
                it[WearableType.SKIN]?.firstOrNull()?.itemId == skinItemId
            }

            // Skin item in mock inventory lacks PERM_MODIFY.
            assertFalse(session.canModifyWearable(WearableType.SKIN))
            assertFalse(session.canSaveWearableInPlace(WearableType.SKIN))

            try {
                session.saveWearableInPlace(WearableType.SKIN, lockedSkin)
                fail("Expected saveWearableInPlace to reject no-modify wearable")
            } catch (_: IllegalStateException) {
                // Expected.
            }

            // RLVa lock must prevent Save As Copy from uploading or swapping.
            session.rlva.enabled = true
            val lockObj = UUID.randomUUID()
            session.rlva.processCommand(lockObj, "RLV Lock", "@remoutfit:skin=n")
            val callsBeforeLock = calls.size
            try {
                session.saveWearableAsCopy(WearableType.SKIN, lockedSkin, "My Skin Variant")
                fail("Expected RLVa lock to block saveWearableAsCopy")
            } catch (_: IllegalStateException) {
                // Expected.
            }
            assertEquals("RLVa lock must stop before HTTP upload", callsBeforeLock, calls.size)

            // Unlock RLVa and execute Save As Copy via UDP CreateInventoryItem + AssetUploadRequest + UpdateInventoryItem.
            session.rlva.processCommand(lockObj, "RLV Lock", "@clear")
            val editedSkin = lockedSkin.withParameter(110, 0.72f)
            var createdWearableType: Int? = null
            var createdAssetType: Int? = null
            var createdInvType: Int? = null
            var derivedSkinAssetId: UUID? = null
            val copyResponder = scope.launch {
                val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                val created = parseCreateInventoryItem(createBody)
                createdWearableType = created.wearableType
                createdAssetType = created.assetType
                createdInvType = created.invType
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = copiedSkinItemId,
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
                val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
                val rr = WireReader(reqBody)
                val txId = rr.uuid()
                val assetType = rr.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, loginSecureId)
                derivedSkinAssetId = expectedAsset
                val complete = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, complete, true))
                val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                val upd = parseUpdateInventoryItem(updBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = upd.headerTransactionId,
                        callbackId = upd.callbackId,
                        item = InventoryItem(
                            id = upd.itemId,
                            parentId = upd.parentId,
                            name = upd.name,
                            assetType = upd.assetType,
                            invType = upd.invType,
                            description = upd.description,
                            assetId = expectedAsset,
                            flags = upd.flags,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }
            val newWorn = session.saveWearableAsCopy(WearableType.SKIN, editedSkin, "My Skin Variant")
            copyResponder.join()

            assertEquals(copiedSkinItemId, newWorn.itemId)
            assertEquals(derivedSkinAssetId, newWorn.assetId)
            assertEquals("My Skin Variant", newWorn.name)
            assertEquals(copiedSkinItemId, session.wornWearables.value[WearableType.SKIN]?.firstOrNull()?.itemId)

            // Original no-modify skin remains untouched in inventory.
            val originalInInv = session.inventory.value.findItem(skinItemId)
            assertNotNull(originalInInv)
            assertEquals(skinAssetId, originalInInv!!.assetId)

            // New editable copy was added to Body Parts folder.
            val copiedInInv = session.inventory.value.findItem(copiedSkinItemId)
            assertNotNull(copiedInInv)
            assertEquals(bodyPartsFolderId, copiedInInv!!.parentId)
            assertEquals(derivedSkinAssetId, copiedInInv.assetId)
            assertTrue(copiedInInv.canModify)

            // Verify UDP CreateInventoryItem carried exact SKIN flags and NewFileAgentInventory was NEVER called for wearables.
            assertEquals(WearableType.SKIN.code, createdWearableType)
            assertEquals(13, createdAssetType)
            assertEquals(18, createdInvType)
            assertTrue(
                "NewFileAgentInventory must not be called for wearable copy saves",
                calls.filter { it.url == "http://sim.test/new-file" }.none { call ->
                    val text = call.body?.toString(Charsets.UTF_8).orEmpty()
                    text.contains("bodypart") || text.contains("clothing") || text.contains("wearable")
                },
            )

            // Verify COF link swap was issued.
            val _ = session.inventory.awaitState(what = "COF link to copied skin") { inv ->
                inv.items[cofId].orEmpty().any { it.assetId == copiedSkinItemId }
            }
            val _ = sim.awaitPacket(Msg.AgentIsNowWearing)
            val _ = sim.awaitPacket(Msg.AgentSetAppearance)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun incomingAvatarAppearanceDoesNotOverwriteUnsavedLocalEditsWhileDirty() = runBlocking {
        val sim = FakeSim()
        val http = buildMockHttp(calls = CopyOnWriteArrayList(), includeUpdateCap = true)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim))

            // Apply local unsaved edit (Height = 90%) and mark editor dirty.
            val localParams = VisualParams.defaultParams()
            localParams[VisualParams.IDX_HEIGHT] = 230.toByte()
            session.scene.applyAvatarAppearance(
                avatarId = sim.agent,
                textureEntryBytes = ByteArray(0),
                visualParams = localParams,
                appearanceVersion = 1,
                cofVersion = 1,
                hoverHeight = Vec3.ZERO,
            )
            session.setAppearanceEditingDirty(true)

            // Unrelated server AvatarAppearance packet arrives with Height = 20%.
            val serverParams = VisualParams.defaultParams()
            serverParams[VisualParams.IDX_HEIGHT] = 51.toByte()
            sendAvatarAppearance(sim, sim.agent, serverParams, appearanceVersion = 7)

            // Wait for packet to be processed (appearanceVersion updates to 7),
            // while local visualParams[IDX_HEIGHT] remains 230!
            val _ = session.scene.awaitSceneValue(what = "agent appearanceVersion 7") { scene ->
                scene.avatarAppearance(sim.agent)?.takeIf { it.appearanceVersion == 7 }
            }
            val preservedHeight = session.scene.avatarAppearance(sim.agent)!!.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF
            assertEquals("Unsaved slider edit must not be overwritten while dirty", 230, preservedHeight)

            // Other avatars' AvatarAppearance packets are unaffected.
            val otherAvatar = UUID.randomUUID()
            sendAvatarAppearance(sim, otherAvatar, serverParams, appearanceVersion = 3)
            val _ = session.scene.awaitSceneValue(what = "otherAvatar appearanceVersion 3") { scene ->
                scene.avatarAppearance(otherAvatar)?.takeIf { it.appearanceVersion == 3 }
            }
            assertEquals(51, session.scene.avatarAppearance(otherAvatar)!!.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF)

            // Once dirty state is cleared (Discard/Save), incoming AvatarAppearance updates visualParams again.
            session.setAppearanceEditingDirty(false)
            sendAvatarAppearance(sim, sim.agent, serverParams, appearanceVersion = 8)
            val _ = session.scene.awaitSceneValue(what = "agent appearanceVersion 8") { scene ->
                scene.avatarAppearance(sim.agent)?.takeIf { it.appearanceVersion == 8 }
            }
            val afterDiscardHeight = session.scene.avatarAppearance(sim.agent)!!.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF
            assertEquals(51, afterDiscardHeight)
            assertNotEquals(230, afterDiscardHeight)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun saveAndSyncShapeClearsDirtyFlagOnSuccessAndPreservesDirtyOnFailure() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val http = buildMockHttp(
            calls = calls,
            assets = mapOf(
                "bodypart_id=$shapeAssetId" to LLWearable.createDefault(WearableType.SHAPE, "My Shape").serializeBytes(),
            ),
            includeUpdateCap = true,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        val login = buildLogin(sim)
        val secureId = UUID.fromString(login.secureSessionId)
        val uploaderJob = scope.launch {
            val body = sim.awaitPacket(Msg.AssetUploadRequest)
            val r = WireReader(body)
            val txId = r.uuid()
            val assetType = r.u8()
            val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
            val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
            sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
            val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
            sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
        }
        try {
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "ViewerAsset cap") { it["ViewerAsset"] != null }
            session.fetchInventoryFolder(bodyPartsFolderId)
            sendAgentWearablesUpdate(
                sim,
                listOf(WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "My Shape")),
            )
            val _ = session.wornWearables.awaitState(what = "worn shape") {
                it[WearableType.SHAPE]?.firstOrNull()?.assetId == shapeAssetId
            }

            // Mark unsaved edits dirty.
            session.setAppearanceEditingDirty(true)
            assertTrue(session.isAppearanceEditingDirty.value)

            // Failed saveAndSyncShape (RLVa @remoutfit:shape=n) must NOT clear dirty state.
            val rlvSource = UUID.randomUUID()
            session.rlva.enabled = true
            val _ = session.rlva.processCommand(rlvSource, "RLV Relay", "@remoutfit:shape=n")
            val editedParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 225.toByte() }
            assertFalse(session.saveAndSyncShape(editedParams))
            assertTrue("Failed saveAndSyncShape must preserve dirty flag", session.isAppearanceEditingDirty.value)

            // Clear RLVa restriction and succeed saveAndSyncShape -> clears dirty flag so server packets apply again.
            session.rlva.clearAll()
            assertTrue(session.saveAndSyncShape(editedParams))
            assertFalse("Succeeded saveAndSyncShape must clear dirty flag", session.isAppearanceEditingDirty.value)

            val serverParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 77.toByte() }
            sendAvatarAppearance(sim, sim.agent, serverParams, appearanceVersion = 9)
            val _ = session.scene.awaitSceneValue(what = "AvatarAppearance version 9") { scene ->
                scene.avatarAppearance(sim.agent)?.takeIf { it.appearanceVersion == 9 }
            }
            val appliedHeight = session.scene.avatarAppearance(sim.agent)!!.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF
            assertEquals("Incoming AvatarAppearance must apply after saveAndSyncShape clears dirty", 77, appliedHeight)
        } finally {
            uploaderJob.cancel()
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun wearOutfitFolderResultAndWearItemResultClearDirtyFlagAndRespectFailures() = runBlocking {
        val outfitFolderId = UUID.fromString("00000000-0000-4000-8000-000000000099")
        val altShapeItemId = UUID.fromString("11111111-1111-4000-8000-000000000099")
        val altShapeAssetId = UUID.fromString("22222222-1111-4000-8000-000000000099")
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val baseHttp = buildMockHttp(calls = calls, includeUpdateCap = true)
        val http = object : Http by baseHttp {
            override suspend fun post(
                url: String,
                body: ByteArray,
                contentType: String,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs, maxResponseBytes)

            override suspend fun request(
                method: String,
                url: String,
                body: ByteArray?,
                contentType: String?,
                headers: Map<String, String>,
                timeoutMs: Int,
                maxResponseBytes: Int,
            ): HttpResponse {
                if (url == "http://sim.test/inv") {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folders = (req["folders"] as List<*>).map { entry ->
                        val folderId = (entry as Map<*, *>)["folder_id"] as UUID
                        val items = when (folderId) {
                            outfitFolderId -> listOf(
                                mapOf(
                                    "item_id" to altShapeItemId,
                                    "parent_id" to outfitFolderId,
                                    "name" to "Alt Outfit Shape",
                                    "type" to 13,
                                    "inv_type" to 18,
                                    "flags" to WearableType.SHAPE.code,
                                    "desc" to "Alternate outfit shape",
                                    "asset_id" to altShapeAssetId,
                                    "permissions" to mapOf(
                                        "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                        "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                    ),
                                ),
                            )

                            else -> emptyList()
                        }
                        mapOf(
                            "folder_id" to folderId,
                            "categories" to emptyList<Any>(),
                            "items" to items,
                        )
                    }
                    return HttpResponse(200, Llsd.toXml(mapOf("folders" to folders)).toByteArray())
                }
                return baseHttp.request(method, url, body, contentType, headers, timeoutMs, maxResponseBytes)
            }
        }
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim).copy(
                inventorySkeleton = skeleton() + InventoryFolder(outfitFolderId, rootId, "Casual Outfit", 47, 1),
            )
            session.connect(login)
            val _ = session.capabilities.awaitState(what = "FetchInventoryDescendents2 cap") { it["FetchInventoryDescendents2"] != null }
            sendAgentWearablesUpdate(
                sim,
                listOf(WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "My Shape")),
            )
            val _ = session.wornWearables.awaitState(what = "worn shape") {
                it[WearableType.SHAPE]?.firstOrNull()?.assetId == shapeAssetId
            }

            // Mark editor dirty.
            session.setAppearanceEditingDirty(true)
            val revBefore = session.appearanceDraftResetRevision.value

            // RLVa-blocked outfit switch must NOT clear dirty flag or reset draft.
            val rlvSource = UUID.randomUUID()
            session.rlva.enabled = true
            val _ = session.rlva.processCommand(rlvSource, "RLV Relay", "@addoutfit=n")
            val blocked = session.wearOutfitFolderResult(outfitFolderId, replace = true)
            assertTrue("Expected BlockedByRlva, got $blocked", blocked is OutfitActionResult.BlockedByRlva)
            assertTrue("RLVa-blocked outfit switch must preserve dirty flag", session.isAppearanceEditingDirty.value)
            assertEquals(revBefore, session.appearanceDraftResetRevision.value)

            // Wearing outfit folder clears dirty flag, increments reset revision, and lets new AvatarAppearance apply.
            session.rlva.clearAll()
            val applied = session.wearOutfitFolderResult(outfitFolderId, replace = true)
            assertTrue("Expected Success, got $applied", applied is OutfitActionResult.Success)
            assertFalse("Outfit switch must clear dirty flag", session.isAppearanceEditingDirty.value)
            assertTrue(session.appearanceDraftResetRevision.value > revBefore)

            val outfitParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 142.toByte() }
            sendAvatarAppearance(sim, sim.agent, outfitParams, appearanceVersion = 10)
            val _ = session.scene.awaitSceneValue(what = "AvatarAppearance version 10") { scene ->
                scene.avatarAppearance(sim.agent)?.takeIf { it.appearanceVersion == 10 }
            }
            val appliedOutfitHeight = session.scene.avatarAppearance(sim.agent)!!.visualParams[VisualParams.IDX_HEIGHT].toInt() and 0xFF
            assertEquals("Incoming AvatarAppearance must update SceneStore after outfit switch", 142, appliedOutfitHeight)

            // wearItemResult equipping a wearable also clears dirty flag and increments reset revision.
            session.setAppearanceEditingDirty(true)
            val revBeforeItem = session.appearanceDraftResetRevision.value
            val wearableItem = InventoryItem(
                id = shapeItemId,
                parentId = bodyPartsFolderId,
                name = "My Shape",
                assetType = 13,
                invType = 18,
                description = "",
                assetId = shapeAssetId,
                flags = WearableType.SHAPE.code,
                creatorId = sim.agent,
                ownerId = sim.agent,
                baseMask = InventoryItem.PERM_ALL,
                ownerMask = InventoryItem.PERM_ALL,
            )
            val wornItemResult = session.wearItemResult(wearableItem, replace = true)
            assertTrue("Expected Success, got $wornItemResult", wornItemResult is OutfitActionResult.Success)
            assertFalse("wearItemResult equipping a wearable must clear dirty flag", session.isAppearanceEditingDirty.value)
            assertTrue(session.appearanceDraftResetRevision.value > revBeforeItem)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun fetchWornWearableRestoresNegativeAndGreaterThanOneDesktopShapeParamsWithoutClamping() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 } // -2.3..2.0
        val shoulderSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 36 } // -1.8..1.4
        val hipSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 37 } // -3.2..2.8

        val desktopShapeText = """
            LLWearable version 22
            Desktop Tall Shape
            Created on desktop viewer
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	7fffffff
            		group_mask	00000000
            		everyone_mask	00000000
            		next_owner_mask	00082000
            		creator_id	00000000-0000-0000-0000-000000000000
            		owner_id	00000000-0000-0000-0000-000000000000
            		last_owner_id	00000000-0000-0000-0000-000000000000
            		group_id	00000000-0000-0000-0000-000000000000
            	}
            	sale_info	0
            	{
            		sale_type	not
            		sale_price	10
            	}
            type 0
            parameters 3
            33 1.5
            36 -1.2
            37 2.2
            textures 1
            0 ${Messages.NULL_UUID}
        """.trimIndent()

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = true,
            assets = mapOf("bodypart_id=$shapeAssetId" to desktopShapeText.toByteArray(Charsets.UTF_8)),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim))
            val _ = session.capabilities.awaitState(what = "ViewerAsset cap") { "ViewerAsset" in it }
            sendAgentWearablesUpdate(
                sim,
                listOf(WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "Desktop Tall Shape")),
            )
            val _ = session.wornWearables.awaitState(what = "worn desktop shape") {
                it[WearableType.SHAPE]?.firstOrNull()?.assetId == shapeAssetId
            }

            val loaded = session.fetchWornWearable(WearableType.SHAPE)
            assertNotNull(loaded)
            assertEquals("Created on desktop viewer", loaded!!.description)
            assertEquals(Messages.NULL_UUID, loaded.textures[0])

            val expectedHeightNorm = VisualParams.wearableFloatToNormalized(heightSpec, 1.5f)
            val expectedShoulderNorm = VisualParams.wearableFloatToNormalized(shoulderSpec, -1.2f)
            val expectedHipNorm = VisualParams.wearableFloatToNormalized(hipSpec, 2.2f)
            assertTrue("Height normalized must not be clamped to 1.0", expectedHeightNorm in 0.8f..0.95f)
            assertTrue("Shoulders normalized must not be clamped to 0.0", expectedShoulderNorm in 0.1f..0.3f)
            assertTrue("Hip Width normalized must not be clamped to 1.0", expectedHipNorm in 0.8f..0.95f)

            assertEquals(expectedHeightNorm, loaded.readSliderNormalized(heightSpec), 1e-4f)
            assertEquals(expectedShoulderNorm, loaded.readSliderNormalized(shoulderSpec), 1e-4f)
            assertEquals(expectedHipNorm, loaded.readSliderNormalized(hipSpec), 1e-4f)

            val applied = loaded.applyToVisualParams(VisualParams.defaultParams())
            assertEquals(expectedHeightNorm, VisualParams.readSlider(applied, heightSpec), 0.01f)
            assertEquals(expectedShoulderNorm, VisualParams.readSlider(applied, shoulderSpec), 0.01f)
            assertEquals(expectedHipNorm, VisualParams.readSlider(applied, hipSpec), 0.01f)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun multiLayerWearableApisTargetExactLayerAndPreserveSiblingOrderAndCofLinks() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val tattoo1ItemId = UUID.fromString("aaaa1111-0000-4000-8000-000000000001")
        val tattoo2ItemId = UUID.fromString("aaaa1111-0000-4000-8000-000000000002")
        val tattoo3ItemId = UUID.fromString("aaaa1111-0000-4000-8000-000000000003")
        val tattoo1AssetId = UUID.fromString("bbbb1111-0000-4000-8000-000000000001")
        val tattoo2AssetId = UUID.fromString("bbbb1111-0000-4000-8000-000000000002")
        val tattoo3AssetId = UUID.fromString("bbbb1111-0000-4000-8000-000000000003")
        val copiedTattoo2ItemId = UUID.fromString("aaaa1111-0000-4000-8000-000000000022")
        val copiedTattoo2AssetId = UUID.fromString("bbbb1111-0000-4000-8000-000000000022")
        val missingItemId = UUID.fromString("aaaa1111-0000-4000-8000-000000000099")

        val tattoo1 = LLWearable.createDefault(WearableType.TATTOO, "Base Rose Ink")
        val tattoo2 = LLWearable.createDefault(WearableType.TATTOO, "Sleeve Tribal")
        val tattoo3 = LLWearable.createDefault(WearableType.TATTOO, "Neck Script")

        val clothingItems = listOf(
            mapOf(
                "item_id" to tattoo1ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Base Rose Ink",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 1",
                "asset_id" to tattoo1AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo2ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Sleeve Tribal",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 2 no-modify",
                "asset_id" to tattoo2AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_COPY.toInt(),
                    "owner_mask" to InventoryItem.PERM_COPY.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo3ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Neck Script",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 3",
                "asset_id" to tattoo3AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
        )
        val cofItems = listOf(
            mapOf(
                "item_id" to UUID.fromString("cccc1111-0000-4000-8000-000000000001"),
                "parent_id" to cofId,
                "name" to "Base Rose Ink",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "asset_id" to tattoo1ItemId,
            ),
            mapOf(
                "item_id" to UUID.fromString("cccc1111-0000-4000-8000-000000000002"),
                "parent_id" to cofId,
                "name" to "Sleeve Tribal",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "asset_id" to tattoo2ItemId,
            ),
            mapOf(
                "item_id" to UUID.fromString("cccc1111-0000-4000-8000-000000000003"),
                "parent_id" to cofId,
                "name" to "Neck Script",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "asset_id" to tattoo3ItemId,
            ),
        )

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            assets = mapOf(
                "clothing_id=$tattoo1AssetId" to tattoo1.serializeBytes(),
                "clothing_id=$tattoo2AssetId" to tattoo2.serializeBytes(),
                "clothing_id=$tattoo3AssetId" to tattoo3.serializeBytes(),
            ),
            onNewFileUpload = { _, _ -> copiedTattoo2ItemId to copiedTattoo2AssetId },
            extraFolderItems = mapOf(
                clothingFolderId to clothingItems,
                cofId to cofItems,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim)
            val secureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitStateValue(what = "ViewerAsset cap") { it["ViewerAsset"] }
            session.fetchInventoryFolder(clothingFolderId)
            session.fetchInventoryFolder(cofId)
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.TATTOO, tattoo1ItemId, tattoo1AssetId, "Base Rose Ink"),
                    WornWearable(WearableType.TATTOO, tattoo2ItemId, tattoo2AssetId, "Sleeve Tribal"),
                    WornWearable(WearableType.TATTOO, tattoo3ItemId, tattoo3AssetId, "Neck Script"),
                ),
            )
            val _ = session.wornWearables.awaitState(what = "3 tattoo layers") { it[WearableType.TATTOO]?.size == 3 }

            // Default (itemId = null) resolves topmost layer (layer 3); explicit itemId targets exact layer.
            assertEquals("Neck Script", session.fetchWornWearable(WearableType.TATTOO)?.name)
            assertEquals("Base Rose Ink", session.fetchWornWearable(WearableType.TATTOO, tattoo1ItemId)?.name)
            assertEquals("Sleeve Tribal", session.fetchWornWearable(WearableType.TATTOO, tattoo2ItemId)?.name)
            assertEquals(null, session.fetchWornWearable(WearableType.TATTOO, missingItemId))

            // Permissions are resolved per targeted layer.
            assertTrue(session.canModifyWearable(WearableType.TATTOO, tattoo1ItemId))
            assertTrue(session.canSaveWearableInPlace(WearableType.TATTOO, tattoo1ItemId))
            assertFalse(session.canModifyWearable(WearableType.TATTOO, tattoo2ItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.TATTOO, tattoo2ItemId))
            assertTrue(session.canModifyWearable(WearableType.TATTOO, tattoo3ItemId))
            assertFalse(session.canModifyWearable(WearableType.TATTOO, missingItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.TATTOO, missingItemId))

            // Saving layer 1 in place updates only layer 1 and keeps layers 2 and 3 in bake order.
            var derivedAssetId: UUID? = null
            val responder = scope.launch {
                val body = sim.awaitPacket(Msg.AssetUploadRequest)
                val r = WireReader(body)
                val txId = r.uuid()
                val assetType = r.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                derivedAssetId = expectedAsset
                val reply = WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray()
                sim.inject(Outgoing(Msg.AssetUploadComplete, reply, true))
                val updateBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                sim.inject(buildUpdateCreateInventoryItemConfirmation(sim.agent, updateBody, expectedAsset))
            }
            val newTattoo1Asset = session.saveWearableInPlace(
                wearableType = WearableType.TATTOO,
                wearable = tattoo1.copy(name = "Base Rose Ink"),
                itemId = tattoo1ItemId,
            )
            responder.join()
            assertEquals(derivedAssetId, newTattoo1Asset)

            val layersAfterInPlace = session.wornWearables.value[WearableType.TATTOO].orEmpty()
            assertEquals(listOf(tattoo1ItemId, tattoo2ItemId, tattoo3ItemId), layersAfterInPlace.map { it.itemId })
            assertEquals(derivedAssetId, layersAfterInPlace[0].assetId)
            assertEquals(tattoo2AssetId, layersAfterInPlace[1].assetId)
            assertEquals(tattoo3AssetId, layersAfterInPlace[2].assetId)

            // Saving layer 2 as copy replaces only layer 2 in place and keeps layers 1 and 3 + their COF links.
            val uploadsBeforeCopy = sim.packets.count { it.first == Msg.AssetUploadRequest }
            val updatesBeforeCopy = sim.packets.count { it.first == Msg.UpdateInventoryItem }
            var copiedDerivedAssetId: UUID? = null
            val copyResponder = scope.launch {
                val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                val created = parseCreateInventoryItem(createBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = copiedTattoo2ItemId,
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
                val req = sim.awaitState(what = "copy AssetUploadRequest") { f ->
                    f.packets.filter { it.first == Msg.AssetUploadRequest }.getOrNull(uploadsBeforeCopy)
                }
                val rr = WireReader(req.second)
                val txId = rr.uuid()
                val assetType = rr.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                copiedDerivedAssetId = expectedAsset
                sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(), true))
                val updPkt = sim.awaitState(what = "copy UpdateInventoryItem") { f ->
                    f.packets.filter { it.first == Msg.UpdateInventoryItem }.getOrNull(updatesBeforeCopy)
                }
                val upd = parseUpdateInventoryItem(updPkt.second)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = upd.headerTransactionId,
                        callbackId = upd.callbackId,
                        item = InventoryItem(
                            id = upd.itemId,
                            parentId = upd.parentId,
                            name = upd.name,
                            assetType = upd.assetType,
                            invType = upd.invType,
                            description = upd.description,
                            assetId = expectedAsset,
                            flags = upd.flags,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }
            val copiedLayer2 = session.saveWearableAsCopy(
                wearableType = WearableType.TATTOO,
                wearable = tattoo2,
                newName = "Sleeve Tribal (Copy)",
                itemId = tattoo2ItemId,
            )
            copyResponder.join()
            assertEquals(copiedTattoo2ItemId, copiedLayer2.itemId)
            val layersAfterCopy = session.wornWearables.value[WearableType.TATTOO].orEmpty()
            assertEquals(listOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId), layersAfterCopy.map { it.itemId })
            assertEquals(derivedAssetId, layersAfterCopy[0].assetId)
            assertEquals(copiedDerivedAssetId, layersAfterCopy[1].assetId)
            assertEquals(tattoo3AssetId, layersAfterCopy[2].assetId)

            val updatedInv = session.inventory.awaitState(what = "COF links updated with layer order") { inv ->
                val cofByTarget = inv.items[cofId].orEmpty().associateBy { it.assetId }
                cofByTarget[tattoo1ItemId]?.description == "@1400" &&
                    cofByTarget[copiedTattoo2ItemId]?.description == "@1401" &&
                    cofByTarget[tattoo3ItemId]?.description == "@1402" &&
                    tattoo2ItemId !in cofByTarget
            }
            val tattooCofLinks = updatedInv.items[cofId].orEmpty().filter { it.assetId in setOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId) }
            val cofDescByTarget = tattooCofLinks.associate { it.assetId to it.description }
            assertEquals("@1400", cofDescByTarget[tattoo1ItemId])
            assertEquals("@1401", cofDescByTarget[copiedTattoo2ItemId])
            assertEquals("@1402", cofDescByTarget[tattoo3ItemId])
            val relogOrderedTargets = WearableLayerOrderCodec.sortBySlotOrder(
                entries = tattooCofLinks.reversed(),
                slotOf = { WearableType.TATTOO },
                descriptionOf = { it.description },
            ).map { it.assetId }
            assertEquals(listOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId), relogOrderedTargets)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun saveWearableAsCopyPreservesPreTaggedStackedTattooOrderAndRelogSort() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val tattoo1ItemId = UUID.fromString("aaaa2222-0000-4000-8000-000000000001")
        val tattoo2ItemId = UUID.fromString("aaaa2222-0000-4000-8000-000000000002")
        val tattoo3ItemId = UUID.fromString("aaaa2222-0000-4000-8000-000000000003")
        val copiedTattoo2ItemId = UUID.fromString("aaaa2222-0000-4000-8000-000000000004")
        val tattoo1AssetId = UUID.fromString("bbbb2222-0000-4000-8000-000000000001")
        val tattoo2AssetId = UUID.fromString("bbbb2222-0000-4000-8000-000000000002")
        val tattoo3AssetId = UUID.fromString("bbbb2222-0000-4000-8000-000000000003")
        val copiedTattoo2AssetId = UUID.fromString("bbbb2222-0000-4000-8000-000000000004")

        val tattoo1 = LLWearable.createDefault(WearableType.TATTOO, "Base Rose Ink")
        val tattoo2 = LLWearable.createDefault(WearableType.TATTOO, "Sleeve Tribal")
        val tattoo3 = LLWearable.createDefault(WearableType.TATTOO, "Neck Script")

        val clothingItems = listOf(
            mapOf(
                "item_id" to tattoo1ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Base Rose Ink",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 1",
                "asset_id" to tattoo1AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo2ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Sleeve Tribal",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 2",
                "asset_id" to tattoo2AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_COPY.toInt(),
                    "owner_mask" to InventoryItem.PERM_COPY.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo3ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Neck Script",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 3",
                "asset_id" to tattoo3AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
        )
        val cofLink1Id = UUID.fromString("cccc2222-0000-4000-8000-000000000001")
        val cofLink2Id = UUID.fromString("cccc2222-0000-4000-8000-000000000002")
        val cofLink3Id = UUID.fromString("cccc2222-0000-4000-8000-000000000003")
        val cofItems = listOf(
            mapOf(
                "item_id" to cofLink1Id,
                "parent_id" to cofId,
                "name" to "Base Rose Ink",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1400",
                "asset_id" to tattoo1ItemId,
            ),
            mapOf(
                "item_id" to cofLink2Id,
                "parent_id" to cofId,
                "name" to "Sleeve Tribal",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1401",
                "asset_id" to tattoo2ItemId,
            ),
            mapOf(
                "item_id" to cofLink3Id,
                "parent_id" to cofId,
                "name" to "Neck Script",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1402",
                "asset_id" to tattoo3ItemId,
            ),
        )

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            assets = mapOf(
                "clothing_id=$tattoo1AssetId" to tattoo1.serializeBytes(),
                "clothing_id=$tattoo2AssetId" to tattoo2.serializeBytes(),
                "clothing_id=$tattoo3AssetId" to tattoo3.serializeBytes(),
            ),
            onNewFileUpload = { _, _ -> copiedTattoo2ItemId to copiedTattoo2AssetId },
            extraFolderItems = mapOf(
                clothingFolderId to clothingItems,
                cofId to cofItems,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            val login = buildLogin(sim)
            val secureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitStateValue(what = "ViewerAsset cap") { it["ViewerAsset"] }
            session.fetchInventoryFolder(clothingFolderId)
            session.fetchInventoryFolder(cofId)
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.TATTOO, tattoo1ItemId, tattoo1AssetId, "Base Rose Ink"),
                    WornWearable(WearableType.TATTOO, tattoo2ItemId, tattoo2AssetId, "Sleeve Tribal"),
                    WornWearable(WearableType.TATTOO, tattoo3ItemId, tattoo3AssetId, "Neck Script"),
                ),
            )
            val _ = session.wornWearables.awaitState(what = "3 pre-tagged tattoo layers") { it[WearableType.TATTOO]?.size == 3 }

            var copiedDerivedAssetId: UUID? = null
            val copyResponder = scope.launch {
                val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                val created = parseCreateInventoryItem(createBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = copiedTattoo2ItemId,
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
                val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
                val rr = WireReader(reqBody)
                val txId = rr.uuid()
                val assetType = rr.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                copiedDerivedAssetId = expectedAsset
                sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(), true))
                val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                val upd = parseUpdateInventoryItem(updBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = upd.headerTransactionId,
                        callbackId = upd.callbackId,
                        item = InventoryItem(
                            id = upd.itemId,
                            parentId = upd.parentId,
                            name = upd.name,
                            assetType = upd.assetType,
                            invType = upd.invType,
                            description = upd.description,
                            assetId = expectedAsset,
                            flags = upd.flags,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }
            val copiedLayer2 = session.saveWearableAsCopy(
                wearableType = WearableType.TATTOO,
                wearable = tattoo2,
                newName = "Sleeve Tribal (Copy)",
                itemId = tattoo2ItemId,
            )
            copyResponder.join()
            assertEquals(copiedTattoo2ItemId, copiedLayer2.itemId)
            val layersAfterCopy = session.wornWearables.value[WearableType.TATTOO].orEmpty()
            assertEquals(listOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId), layersAfterCopy.map { it.itemId })
            assertEquals(copiedDerivedAssetId, layersAfterCopy[1].assetId)

            val updatedInv = session.inventory.awaitState(what = "pre-tagged COF links updated") { inv ->
                val cofByTarget = inv.items[cofId].orEmpty().associateBy { it.assetId }
                cofByTarget[tattoo1ItemId]?.description == "@1400" &&
                    cofByTarget[copiedTattoo2ItemId]?.description == "@1401" &&
                    cofByTarget[tattoo3ItemId]?.description == "@1402" &&
                    tattoo2ItemId !in cofByTarget
            }
            val tattooCofLinks = updatedInv.items[cofId].orEmpty().filter { it.assetId in setOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId) }
            val cofDescByTarget = tattooCofLinks.associate { it.assetId to it.description }
            assertEquals("@1400", cofDescByTarget[tattoo1ItemId])
            assertEquals("@1401", cofDescByTarget[copiedTattoo2ItemId])
            assertEquals("@1402", cofDescByTarget[tattoo3ItemId])
            val relogOrderedTargets = WearableLayerOrderCodec.sortBySlotOrder(
                entries = tattooCofLinks.reversed(),
                slotOf = { WearableType.TATTOO },
                descriptionOf = { it.description },
            ).map { it.assetId }
            assertEquals(listOf(tattoo1ItemId, copiedTattoo2ItemId, tattoo3ItemId), relogOrderedTargets)

            val updatedCofLinkIds = sim.packets
                .filter { it.first == Msg.UpdateInventoryItem }
                .map { parseUpdateInventoryItem(it.second).itemId }
            assertFalse(cofLink1Id in updatedCofLinkIds)
            assertFalse(cofLink3Id in updatedCofLinkIds)
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun saveWearableAsCopyPreservesConcurrentOtherSlotChangeDuringCofSync() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val shirtItemId = UUID.fromString("aaaa3333-0000-4000-8000-000000000001")
        val shirtAssetId = UUID.fromString("bbbb3333-0000-4000-8000-000000000001")
        val skinCofLinkId = UUID.fromString("cccc3333-0000-4000-8000-000000000001")
        val copiedSkinCofLinkId = UUID.fromString("cccc3333-0000-4000-8000-000000000002")

        val clothingItems = listOf(
            mapOf(
                "item_id" to shirtItemId,
                "parent_id" to clothingFolderId,
                "name" to "Concurrent Shirt",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.SHIRT.code,
                "desc" to "Equipped while saving skin copy",
                "asset_id" to shirtAssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
        )
        val cofItems = listOf(
            mapOf(
                "item_id" to skinCofLinkId,
                "parent_id" to cofId,
                "name" to "Creator Skin",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.SKIN.code,
                "desc" to "",
                "asset_id" to skinItemId,
            ),
        )

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            extraFolderItems = mapOf(
                clothingFolderId to clothingItems,
                cofId to cofItems,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createTestViewerSession(http, scope)
        try {
            val login = buildLogin(sim)
            val secureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitStateValue(what = "ViewerAsset cap") { it["ViewerAsset"] }
            session.fetchInventoryFolder(bodyPartsFolderId)
            session.fetchInventoryFolder(clothingFolderId)
            session.fetchInventoryFolder(cofId)
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "My Shape"),
                    WornWearable(WearableType.SKIN, skinItemId, skinAssetId, "Creator Skin"),
                ),
                serial = 1L,
            )
            val _ = session.wornWearables.awaitState(what = "initial shape and skin") {
                it[WearableType.SKIN]?.firstOrNull()?.itemId == skinItemId
            }

            // Hold LinkInventoryItem confirmation so saveWearableAsCopy suspends inside syncWearableCofLinks.
            sim.suppressLinkInventoryReply = true
            val linkPacketCaptured = CompletableDeferred<Pair<Long, UUID>>()
            val releaseCofLinkReply = CompletableDeferred<Unit>()

            val copyResponder = scope.launch {
                val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                val created = parseCreateInventoryItem(createBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = copiedSkinItemId,
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
                val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
                val rr = WireReader(reqBody)
                val txId = rr.uuid()
                val assetType = rr.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(), true))
                val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                val upd = parseUpdateInventoryItem(updBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = upd.headerTransactionId,
                        callbackId = upd.callbackId,
                        item = InventoryItem(
                            id = upd.itemId,
                            parentId = upd.parentId,
                            name = upd.name,
                            assetType = upd.assetType,
                            invType = upd.invType,
                            description = upd.description,
                            assetId = expectedAsset,
                            flags = upd.flags,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
                val linkBody = sim.awaitPacket(Msg.LinkInventoryItem)
                val lr = WireReader(linkBody)
                lr.uuid()
                lr.uuid()
                val linkCallbackId = lr.u32()
                val linkFolderId = lr.uuid()
                val linkTxId = lr.uuid()
                val linkTargetId = lr.uuid()
                val linkAssetType = lr.u8()
                val linkInvType = lr.u8()
                val linkName = lr.str1()
                val linkDesc = lr.str1()
                val _ = linkPacketCaptured.complete(linkCallbackId to linkTargetId)
                releaseCofLinkReply.await()
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = linkTxId,
                        callbackId = linkCallbackId,
                        item = InventoryItem(
                            id = copiedSkinCofLinkId,
                            parentId = linkFolderId,
                            name = linkName,
                            assetType = linkAssetType,
                            invType = linkInvType,
                            description = linkDesc,
                            assetId = linkTargetId,
                            flags = WearableType.SKIN.code,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }

            val editedSkin = LLWearable.createDefault(WearableType.SKIN, "Skin Copy")
            val saveDeferred = scope.async {
                session.saveWearableAsCopy(
                    wearableType = WearableType.SKIN,
                    wearable = editedSkin,
                    newName = "Skin Copy",
                )
            }

            // Wait until saveWearableAsCopy is suspended inside syncWearableCofLinks.
            val (_, linkedTarget) = linkPacketCaptured.await()
            assertEquals(copiedSkinItemId, linkedTarget)

            // Concurrently equip a shirt in another wearable slot while COF sync is suspended.
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.SHAPE, shapeItemId, shapeAssetId, "My Shape"),
                    WornWearable(WearableType.SKIN, skinItemId, skinAssetId, "Creator Skin"),
                    WornWearable(WearableType.SHIRT, shirtItemId, shirtAssetId, "Concurrent Shirt"),
                ),
                serial = 2L,
            )
            val _ = session.wornWearables.awaitState(what = "concurrent shirt applied during COF sync") {
                it[WearableType.SHIRT]?.map { w -> w.itemId } == listOf(shirtItemId)
            }

            val wearingCountBeforeResume = sim.packets.count { it.first == Msg.AgentIsNowWearing }
            val _ = releaseCofLinkReply.complete(Unit)

            val savedCopy = saveDeferred.await()
            copyResponder.join()
            assertEquals(copiedSkinItemId, savedCopy.itemId)

            // Local _wornWearables must keep both the saved skin copy and the concurrent shirt.
            val finalWorn = session.wornWearables.value
            assertEquals(listOf(shapeItemId), finalWorn[WearableType.SHAPE]?.map { it.itemId })
            assertEquals(listOf(copiedSkinItemId), finalWorn[WearableType.SKIN]?.map { it.itemId })
            assertEquals(listOf(shirtItemId), finalWorn[WearableType.SHIRT]?.map { it.itemId })

            // Transmitted AgentIsNowWearing must also carry both the saved skin copy and the concurrent shirt.
            val wearingPacket = sim.awaitState(what = "post-sync AgentIsNowWearing") { f ->
                f.packets.filter { it.first == Msg.AgentIsNowWearing }.getOrNull(wearingCountBeforeResume)
            }
            val transmittedBySlot = decodeAgentIsNowWearing(wearingPacket.second)
            assertEquals(listOf(shapeItemId), transmittedBySlot[WearableType.SHAPE])
            assertEquals(listOf(copiedSkinItemId), transmittedBySlot[WearableType.SKIN])
            assertEquals(listOf(shirtItemId), transmittedBySlot[WearableType.SHIRT])
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun saveWearableAsCopyPreservesConcurrentSameStackableSlotChangeAndNormalizesCofOrder() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val tattoo1ItemId = UUID.fromString("aaaa4444-0000-4000-8000-000000000001")
        val tattoo2ItemId = UUID.fromString("aaaa4444-0000-4000-8000-000000000002")
        val tattoo3ItemId = UUID.fromString("aaaa4444-0000-4000-8000-000000000003")
        val copiedTattoo2ItemId = UUID.fromString("aaaa4444-0000-4000-8000-000000000004")
        val tattoo4ItemId = UUID.fromString("aaaa4444-0000-4000-8000-000000000005")
        val tattoo1AssetId = UUID.fromString("bbbb4444-0000-4000-8000-000000000001")
        val tattoo2AssetId = UUID.fromString("bbbb4444-0000-4000-8000-000000000002")
        val tattoo3AssetId = UUID.fromString("bbbb4444-0000-4000-8000-000000000003")
        val tattoo4AssetId = UUID.fromString("bbbb4444-0000-4000-8000-000000000005")
        val cofLink1Id = UUID.fromString("cccc4444-0000-4000-8000-000000000001")
        val cofLink2Id = UUID.fromString("cccc4444-0000-4000-8000-000000000002")
        val cofLink3Id = UUID.fromString("cccc4444-0000-4000-8000-000000000003")
        val cofLink4Id = UUID.fromString("cccc4444-0000-4000-8000-000000000005")
        val copiedCofLinkId = UUID.fromString("cccc4444-0000-4000-8000-000000000004")

        val tattoo2 = LLWearable.createDefault(WearableType.TATTOO, "Sleeve Tribal")

        val clothingItems = listOf(
            mapOf(
                "item_id" to tattoo1ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Base Rose Ink",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 1",
                "asset_id" to tattoo1AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo2ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Sleeve Tribal",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 2",
                "asset_id" to tattoo2AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_COPY.toInt(),
                    "owner_mask" to InventoryItem.PERM_COPY.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo3ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Neck Script",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 3",
                "asset_id" to tattoo3AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
            mapOf(
                "item_id" to tattoo4ItemId,
                "parent_id" to clothingFolderId,
                "name" to "Concurrent Ink",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "Layer 4",
                "asset_id" to tattoo4AssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
        )
        val cofItems = listOf(
            mapOf(
                "item_id" to cofLink1Id,
                "parent_id" to cofId,
                "name" to "Base Rose Ink",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1400",
                "asset_id" to tattoo1ItemId,
            ),
            mapOf(
                "item_id" to cofLink2Id,
                "parent_id" to cofId,
                "name" to "Sleeve Tribal",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1401",
                "asset_id" to tattoo2ItemId,
            ),
            mapOf(
                "item_id" to cofLink3Id,
                "parent_id" to cofId,
                "name" to "Neck Script",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "@1402",
                "asset_id" to tattoo3ItemId,
            ),
            mapOf(
                "item_id" to cofLink4Id,
                "parent_id" to cofId,
                "name" to "Concurrent Ink",
                "type" to 24,
                "inv_type" to 18,
                "flags" to WearableType.TATTOO.code,
                "desc" to "",
                "asset_id" to tattoo4ItemId,
            ),
        )

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            extraFolderItems = mapOf(
                clothingFolderId to clothingItems,
                cofId to cofItems,
            ),
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = createTestViewerSession(http, scope)
        try {
            val login = buildLogin(sim)
            val secureId = UUID.fromString(login.secureSessionId)
            session.connect(login)
            val _ = session.capabilities.awaitStateValue(what = "ViewerAsset cap") { it["ViewerAsset"] }
            session.fetchInventoryFolder(clothingFolderId)
            session.fetchInventoryFolder(cofId)
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.TATTOO, tattoo1ItemId, tattoo1AssetId, "Base Rose Ink"),
                    WornWearable(WearableType.TATTOO, tattoo2ItemId, tattoo2AssetId, "Sleeve Tribal"),
                    WornWearable(WearableType.TATTOO, tattoo3ItemId, tattoo3AssetId, "Neck Script"),
                ),
                serial = 1L,
            )
            val _ = session.wornWearables.awaitState(what = "initial 3 tattoo layers") {
                it[WearableType.TATTOO]?.map { w -> w.itemId } == listOf(tattoo1ItemId, tattoo2ItemId, tattoo3ItemId)
            }

            sim.suppressLinkInventoryReply = true
            val linkPacketCaptured = CompletableDeferred<Pair<Long, UUID>>()
            val releaseCofLinkReply = CompletableDeferred<Unit>()

            val copyResponder = scope.launch {
                val createBody = sim.awaitPacket(Msg.CreateInventoryItem)
                val created = parseCreateInventoryItem(createBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = created.transactionId,
                        callbackId = created.callbackId,
                        item = InventoryItem(
                            id = copiedTattoo2ItemId,
                            parentId = created.folderId,
                            name = created.name,
                            assetType = created.assetType,
                            invType = created.invType,
                            description = created.description,
                            assetId = null,
                            flags = created.wearableType,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                            nextOwnerMask = created.nextOwnerMask,
                        ),
                    ),
                )
                val reqBody = sim.awaitPacket(Msg.AssetUploadRequest)
                val rr = WireReader(reqBody)
                val txId = rr.uuid()
                val assetType = rr.u8()
                val expectedAsset = UdpAssetUploader.deriveAssetId(txId, secureId)
                sim.inject(Outgoing(Msg.AssetUploadComplete, WireWriter().uuid(expectedAsset).u8(assetType).bool(true).toByteArray(), true))
                val updBody = sim.awaitPacket(Msg.UpdateInventoryItem)
                val upd = parseUpdateInventoryItem(updBody)
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = upd.headerTransactionId,
                        callbackId = upd.callbackId,
                        item = InventoryItem(
                            id = upd.itemId,
                            parentId = upd.parentId,
                            name = upd.name,
                            assetType = upd.assetType,
                            invType = upd.invType,
                            description = upd.description,
                            assetId = expectedAsset,
                            flags = upd.flags,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
                val linkBody = sim.awaitPacket(Msg.LinkInventoryItem)
                val lr = WireReader(linkBody)
                lr.uuid()
                lr.uuid()
                val linkCallbackId = lr.u32()
                val linkFolderId = lr.uuid()
                val linkTxId = lr.uuid()
                val linkTargetId = lr.uuid()
                val linkAssetType = lr.u8()
                val linkInvType = lr.u8()
                val linkName = lr.str1()
                val linkDesc = lr.str1()
                val _ = linkPacketCaptured.complete(linkCallbackId to linkTargetId)
                releaseCofLinkReply.await()
                sim.inject(
                    encodeUpdateCreateInventoryItem(
                        agentId = sim.agent,
                        transactionId = linkTxId,
                        callbackId = linkCallbackId,
                        item = InventoryItem(
                            id = copiedCofLinkId,
                            parentId = linkFolderId,
                            name = linkName,
                            assetType = linkAssetType,
                            invType = linkInvType,
                            description = linkDesc,
                            assetId = linkTargetId,
                            flags = WearableType.TATTOO.code,
                            creatorId = sim.agent,
                            ownerId = sim.agent,
                            baseMask = InventoryItem.PERM_ALL,
                            ownerMask = InventoryItem.PERM_ALL,
                        ),
                    ),
                )
            }

            val saveDeferred = scope.async {
                session.saveWearableAsCopy(
                    wearableType = WearableType.TATTOO,
                    wearable = tattoo2,
                    newName = "Sleeve Tribal (Copy)",
                    itemId = tattoo2ItemId,
                )
            }

            val (_, linkedTarget) = linkPacketCaptured.await()
            assertEquals(copiedTattoo2ItemId, linkedTarget)

            // Concurrently reorder and add a 4th tattoo layer in the SAME stackable slot while COF sync is suspended.
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.TATTOO, tattoo3ItemId, tattoo3AssetId, "Neck Script"),
                    WornWearable(WearableType.TATTOO, tattoo1ItemId, tattoo1AssetId, "Base Rose Ink"),
                    WornWearable(WearableType.TATTOO, tattoo2ItemId, tattoo2AssetId, "Sleeve Tribal"),
                    WornWearable(WearableType.TATTOO, tattoo4ItemId, tattoo4AssetId, "Concurrent Ink"),
                ),
                serial = 2L,
            )
            val _ = session.wornWearables.awaitState(what = "concurrent same-slot tattoo reorder + add") {
                it[WearableType.TATTOO]?.map { w -> w.itemId } == listOf(tattoo3ItemId, tattoo1ItemId, tattoo2ItemId, tattoo4ItemId)
            }

            val wearingCountBeforeResume = sim.packets.count { it.first == Msg.AgentIsNowWearing }
            val _ = releaseCofLinkReply.complete(Unit)

            val savedCopy = saveDeferred.await()
            copyResponder.join()
            assertEquals(copiedTattoo2ItemId, savedCopy.itemId)

            val expectedFinalOrder = listOf(tattoo3ItemId, tattoo1ItemId, copiedTattoo2ItemId, tattoo4ItemId)

            // Local _wornWearables must preserve the concurrent reorder + added layer and replace tattoo2 in-place.
            assertEquals(expectedFinalOrder, session.wornWearables.value[WearableType.TATTOO]?.map { it.itemId })

            // Transmitted AgentIsNowWearing must preserve the exact final stacked order.
            val wearingPacket = sim.awaitState(what = "post-sync AgentIsNowWearing for stacked tattoos") { f ->
                f.packets.filter { it.first == Msg.AgentIsNowWearing }.getOrNull(wearingCountBeforeResume)
            }
            val transmittedBySlot = decodeAgentIsNowWearing(wearingPacket.second)
            assertEquals(expectedFinalOrder, transmittedBySlot[WearableType.TATTOO])

            // Conditional post-sync COF normalization pass must align COF descriptions with the final stack order.
            val updatedInv = session.inventory.awaitState(what = "normalized COF descriptions after same-slot conflict") { inv ->
                val cofByTarget = inv.items[cofId].orEmpty().associateBy { it.assetId }
                cofByTarget[tattoo3ItemId]?.description == "@1400" &&
                    cofByTarget[tattoo1ItemId]?.description == "@1401" &&
                    cofByTarget[copiedTattoo2ItemId]?.description == "@1402" &&
                    cofByTarget[tattoo4ItemId]?.description == "@1403" &&
                    tattoo2ItemId !in cofByTarget
            }
            val cofDescByTarget = updatedInv.items[cofId].orEmpty().associate { it.assetId to it.description }
            assertEquals("@1400", cofDescByTarget[tattoo3ItemId])
            assertEquals("@1401", cofDescByTarget[tattoo1ItemId])
            assertEquals("@1402", cofDescByTarget[copiedTattoo2ItemId])
            assertEquals("@1403", cofDescByTarget[tattoo4ItemId])
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    @Test
    fun unloadedWearablePermissionsFailClosedAndHydrateOnDemandInFetchWornWearable() = runBlocking {
        val sim = FakeSim()
        val calls = CopyOnWriteArrayList<RecordedHttpCall>()
        val modShirtItemId = UUID.fromString("dddd2222-0000-4000-8000-000000000001")
        val noModShirtItemId = UUID.fromString("dddd2222-0000-4000-8000-000000000002")
        val unresolvableShirtItemId = UUID.fromString("dddd2222-0000-4000-8000-000000000003")
        val modShirtAssetId = UUID.fromString("eeee2222-0000-4000-8000-000000000001")
        val noModShirtAssetId = UUID.fromString("eeee2222-0000-4000-8000-000000000002")
        val unresolvableShirtAssetId = UUID.fromString("eeee2222-0000-4000-8000-000000000003")
        val modShirt = LLWearable.createDefault(WearableType.SHIRT, "Mod Shirt")
        val noModShirt = LLWearable.createDefault(WearableType.SHIRT, "Locked Shirt")
        val unresolvableShirt = LLWearable.createDefault(WearableType.SHIRT, "Missing Metadata Shirt")

        val fetchItemsMap = mapOf(
            modShirtItemId to mapOf(
                "item_id" to modShirtItemId,
                "parent_id" to clothingFolderId,
                "name" to "Mod Shirt",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.SHIRT.code,
                "desc" to "Editable shirt",
                "asset_id" to modShirtAssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                ),
            ),
            noModShirtItemId to mapOf(
                "item_id" to noModShirtItemId,
                "parent_id" to clothingFolderId,
                "name" to "Locked Shirt",
                "type" to 5,
                "inv_type" to 18,
                "flags" to WearableType.SHIRT.code,
                "desc" to "No-modify shirt",
                "asset_id" to noModShirtAssetId,
                "permissions" to mapOf(
                    "base_mask" to InventoryItem.PERM_COPY.toInt(),
                    "owner_mask" to InventoryItem.PERM_COPY.toInt(),
                ),
            ),
        )

        val http = buildMockHttp(
            calls = calls,
            includeUpdateCap = false,
            assets = mapOf(
                "clothing_id=$modShirtAssetId" to modShirt.serializeBytes(),
                "clothing_id=$noModShirtAssetId" to noModShirt.serializeBytes(),
            ),
            fetchInventoryItems = fetchItemsMap,
        )
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val session = ViewerSession(http, scope, endpointPolicy = app.linkpoint.core.net.EndpointPolicy.ALLOW_LOCAL)
        try {
            session.connect(buildLogin(sim))
            val _ = session.capabilities.awaitStateValue(what = "FetchInventory2 cap") { it["FetchInventory2"] }
            // Intentionally DO NOT fetch clothingFolderId so inventory metadata is absent.
            sendAgentWearablesUpdate(
                sim,
                listOf(
                    WornWearable(WearableType.SHIRT, modShirtItemId, modShirtAssetId, "Mod Shirt"),
                    WornWearable(WearableType.SHIRT, noModShirtItemId, noModShirtAssetId, "Locked Shirt"),
                    WornWearable(WearableType.SHIRT, unresolvableShirtItemId, unresolvableShirtAssetId, "Missing Metadata Shirt"),
                ),
            )
            val _ = session.wornWearables.awaitState(what = "3 shirt layers") { it[WearableType.SHIRT]?.size == 3 }

            // Before inventory hydration, synchronous permission checks fail closed, and saveWearableInPlace
            // rejects writes when authoritative metadata cannot be resolved.
            assertFalse(session.canModifyWearable(WearableType.SHIRT, modShirtItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT, modShirtItemId))
            assertFalse(session.canModifyWearable(WearableType.SHIRT, noModShirtItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT, noModShirtItemId))
            assertFalse(session.canModifyWearable(WearableType.SHIRT, unresolvableShirtItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT, unresolvableShirtItemId))
            try {
                session.saveWearableInPlace(WearableType.SHIRT, unresolvableShirt, itemId = unresolvableShirtItemId)
                fail("Expected saveWearableInPlace to fail closed when inventory metadata cannot be resolved")
            } catch (_: IllegalStateException) {
                // Expected.
            }

            // fetchWornWearable hydrates the modifiable shirt on demand via FetchInventory2.
            val loadedMod = session.fetchWornWearable(WearableType.SHIRT, modShirtItemId)
            assertNotNull(loadedMod)
            assertTrue(calls.any { it.url == "http://sim.test/fetch-items" })
            assertTrue(session.canModifyWearable(WearableType.SHIRT, modShirtItemId))
            assertTrue(session.canSaveWearableInPlace(WearableType.SHIRT, modShirtItemId))

            // fetchWornWearable hydrates the no-modify shirt; modify permission remains false.
            val loadedNoMod = session.fetchWornWearable(WearableType.SHIRT, noModShirtItemId)
            assertNotNull(loadedNoMod)
            assertFalse(session.canModifyWearable(WearableType.SHIRT, noModShirtItemId))
            assertFalse(session.canSaveWearableInPlace(WearableType.SHIRT, noModShirtItemId))
            try {
                session.saveWearableInPlace(WearableType.SHIRT, noModShirt, itemId = noModShirtItemId)
                fail("Expected saveWearableInPlace to reject hydrated no-modify wearable")
            } catch (_: IllegalStateException) {
                // Expected.
            }
        } finally {
            session.logout()
            scope.cancel()
            sim.close()
        }
    }

    private fun skeleton() = listOf(
        InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
        InventoryFolder(bodyPartsFolderId, rootId, "Body Parts", 13, 1),
        InventoryFolder(clothingFolderId, rootId, "Clothing", 5, 1),
        InventoryFolder(cofId, rootId, "Current Outfit", 46, 1),
    )

    private fun buildLogin(sim: FakeSim) = LoginResult(
        agentId = sim.agent.toString(),
        sessionId = UUID.randomUUID().toString(),
        secureSessionId = UUID.randomUUID().toString(),
        circuitCode = 99,
        simIp = "127.0.0.1",
        simPort = sim.socket.localPort,
        seedCapability = "http://sim.test/seed",
        firstName = "Wearable",
        lastName = "Tester",
        regionX = 256000,
        regionY = 256256,
        message = "",
        buddies = emptyList(),
        inventoryRootId = rootId.toString(),
        inventorySkeleton = skeleton(),
        mfaHash = null,
        raw = emptyMap(),
    )

    private fun buildMockHttp(
        calls: MutableList<RecordedHttpCall>,
        includeUpdateCap: Boolean,
        assets: Map<String, ByteArray> = emptyMap(),
        onUpdateUpload: (ByteArray) -> UUID = { updatedShapeAssetId },
        onNewFileUpload: (String, ByteArray) -> Pair<UUID, UUID> = { _, _ -> copiedSkinItemId to copiedSkinAssetId },
        extraFolderItems: Map<UUID, List<Map<String, Any>>> = emptyMap(),
        fetchInventoryItems: Map<UUID, Map<String, Any>> = emptyMap(),
    ): Http = object : Http {
        private var lastNewFileMeta = ""

        override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int): HttpResponse = request("GET", url, null, null, headers, timeoutMs)

        override suspend fun post(
            url: String,
            body: ByteArray,
            contentType: String,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse = request("POST", url, body, contentType, headers, timeoutMs)

        override suspend fun request(
            method: String,
            url: String,
            body: ByteArray?,
            contentType: String?,
            headers: Map<String, String>,
            timeoutMs: Int,
            maxResponseBytes: Int,
        ): HttpResponse {
            calls += RecordedHttpCall(method, url, body)
            return when {
                url == "http://sim.test/seed" -> {
                    val caps = LinkedHashMap<String, String>().apply {
                        put("FetchInventoryDescendents2", "http://sim.test/inv")
                        put("ViewerAsset", "http://sim.test/asset")
                        put("NewFileAgentInventory", "http://sim.test/new-file")
                        if (fetchInventoryItems.isNotEmpty()) {
                            put("FetchInventory2", "http://sim.test/fetch-items")
                        }
                        if (includeUpdateCap) {
                            put("UpdateWearableAgentInventory", "http://sim.test/update-wearable")
                        }
                    }
                    HttpResponse(200, Llsd.toXml(caps).toByteArray())
                }

                url == "http://sim.test/fetch-items" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val requestedIds = (req["items"] as? List<*>).orEmpty().mapNotNull { entry ->
                        (entry as? Map<*, *>)?.get("item_id") as? UUID
                    }
                    val found = requestedIds.mapNotNull { fetchInventoryItems[it] }
                    HttpResponse(200, Llsd.toXml(mapOf("items" to found)).toByteArray())
                }

                url.startsWith("http://sim.test/asset?") -> {
                    val query = url.substringAfter("?")
                    val bytes = assets[query]
                    if (bytes != null) HttpResponse(200, bytes) else HttpResponse(404, ByteArray(0))
                }

                url == "http://sim.test/update-wearable" -> {
                    HttpResponse(200, Llsd.toXml(mapOf("uploader" to "http://sim.test/upload-wearable-bin")).toByteArray())
                }

                url == "http://sim.test/upload-wearable-bin" -> {
                    val newAsset = onUpdateUpload(body ?: ByteArray(0))
                    HttpResponse(200, Llsd.toXml(mapOf("state" to "complete", "new_asset" to newAsset)).toByteArray())
                }

                url == "http://sim.test/new-file" -> {
                    lastNewFileMeta = body?.toString(Charsets.UTF_8).orEmpty()
                    HttpResponse(
                        200,
                        Llsd.toXml(mapOf("state" to "upload", "uploader" to "http://sim.test/upload-new-file-bin")).toByteArray(),
                    )
                }

                url == "http://sim.test/upload-new-file-bin" -> {
                    val (newItem, newAsset) = onNewFileUpload(lastNewFileMeta, body ?: ByteArray(0))
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "state" to "complete",
                                "new_asset" to newAsset,
                                "new_inventory_item" to newItem,
                            ),
                        ).toByteArray(),
                    )
                }

                url == "http://sim.test/inv" -> {
                    val req = Llsd.parseXml(body ?: ByteArray(0)) as Map<*, *>
                    val folderId = ((req["folders"] as List<*>).first() as Map<*, *>)["folder_id"] as UUID
                    val items = extraFolderItems[folderId] ?: when (folderId) {
                        bodyPartsFolderId -> listOf(
                            mapOf(
                                "item_id" to shapeItemId,
                                "parent_id" to bodyPartsFolderId,
                                "name" to "My Shape",
                                "type" to 13,
                                "inv_type" to 18,
                                "flags" to WearableType.SHAPE.code,
                                "desc" to "Everyday shape",
                                "asset_id" to shapeAssetId,
                                "permissions" to mapOf(
                                    "base_mask" to InventoryItem.PERM_ALL.toInt(),
                                    "owner_mask" to InventoryItem.PERM_ALL.toInt(),
                                ),
                            ),
                            mapOf(
                                "item_id" to skinItemId,
                                "parent_id" to bodyPartsFolderId,
                                "name" to "Creator Skin",
                                "type" to 13,
                                "inv_type" to 18,
                                "flags" to WearableType.SKIN.code,
                                "desc" to "No-modify creator skin",
                                "asset_id" to skinAssetId,
                                "permissions" to mapOf(
                                    "base_mask" to InventoryItem.PERM_COPY.toInt(),
                                    "owner_mask" to InventoryItem.PERM_COPY.toInt(),
                                ),
                            ),
                        )

                        else -> emptyList()
                    }
                    HttpResponse(
                        200,
                        Llsd.toXml(
                            mapOf(
                                "folders" to listOf(
                                    mapOf(
                                        "folder_id" to folderId,
                                        "categories" to emptyList<Any>(),
                                        "items" to items,
                                    ),
                                ),
                            ),
                        ).toByteArray(),
                    )
                }

                else -> HttpResponse(404, ByteArray(0))
            }
        }
    }

    private fun sendAgentWearablesUpdate(sim: FakeSim, wearables: List<WornWearable>, serial: Long = 1L) {
        val w = WireWriter().uuid(sim.agent).uuid(UUID.randomUUID()).u32(serial).u8(wearables.size)
        for (entry in wearables) {
            w.uuid(entry.itemId).uuid(entry.assetId).u8(entry.wearableType.code and 0xFF)
        }
        sim.inject(Outgoing(Msg.AgentWearablesUpdate, w.toByteArray(), true))
    }

    private fun decodeAgentIsNowWearing(body: ByteArray): Map<WearableType, List<UUID>> {
        val r = WireReader(body)
        r.uuid() // AgentID
        r.uuid() // SessionID
        val count = r.u8()
        val bySlot = LinkedHashMap<WearableType, MutableList<UUID>>()
        repeat(count) {
            val itemId = r.uuid()
            val wearableCode = r.u8()
            val slot = WearableType.fromCode(wearableCode) ?: return@repeat
            if (itemId != Messages.NULL_UUID) {
                val _ = bySlot.getOrPut(slot) { ArrayList() }.add(itemId)
            }
        }
        return bySlot
    }

    private fun sendAvatarAppearance(
        sim: FakeSim,
        avatarId: UUID,
        visualParams: ByteArray,
        appearanceVersion: Int,
    ) {
        val w = WireWriter()
            .uuid(avatarId)
            .bool(false) // IsTrial
            .bin2(ByteArray(0)) // TextureEntry
            .u8(visualParams.size)
        for (b in visualParams) {
            w.u8(b.toInt() and 0xFF)
        }
        w.u8(1) // AppearanceData block count
            .u8(appearanceVersion)
            .s32(1) // CofVersion
            .u32(0L) // Flags
            .u8(1) // AppearanceHover block count
            .vec3(0f, 0f, 0f)
        sim.inject(Outgoing(Msg.AvatarAppearance, w.toByteArray(), true))
    }
}
