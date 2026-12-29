package app.linkpoint.core

import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Messages
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.WearablePermissions
import app.linkpoint.core.scene.WearableSaleInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.UUID
import kotlin.math.roundToInt

class LLWearableAndVisualParamsTest {
    @Test
    fun roundTripPreservesUneditedParametersPermissionsSaleInfoAndTextures() {
        val creatorId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000001")
        val ownerId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000002")
        val lastOwnerId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000003")
        val groupId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000004")
        val texId = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000009")

        val rawText =
            """
            LLWearable version 22
            Classic Female Shape
            Custom baseline shape
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	0008e000
            		group_mask	00002000
            		everyone_mask	00000000
            		next_owner_mask	00082000
            		creator_id	$creatorId
            		owner_id	$ownerId
            		last_owner_id	$lastOwnerId
            		group_id	$groupId
            	}
            	sale_info	0
            	{
            		sale_type	copy
            		sale_price	25
            	}
            type 0
            parameters 4
            33 0.625
            682 -.25
            9999 0.42
            12345 -0.75
            textures 1
            0 $texId
            """.trimIndent()

        val parsed = LLWearable.parse(rawText)
        assertEquals(22, parsed.version)
        assertEquals("Classic Female Shape", parsed.name)
        assertEquals("Custom baseline shape", parsed.description)
        assertEquals(WearableType.SHAPE, parsed.wearableType)
        assertEquals(0x7FFFFFFFL, parsed.permissions.baseMask)
        assertEquals(0x0008E000L, parsed.permissions.ownerMask)
        assertEquals(0x00002000L, parsed.permissions.groupMask)
        assertEquals(0x00082000L, parsed.permissions.nextOwnerMask)
        assertEquals(creatorId, parsed.permissions.creatorId)
        assertEquals(ownerId, parsed.permissions.ownerId)
        assertEquals(lastOwnerId, parsed.permissions.lastOwnerId)
        assertEquals(groupId, parsed.permissions.groupId)
        assertTrue(parsed.permissions.isModifiable)
        assertEquals("copy", parsed.saleInfo.saleType)
        assertEquals(25, parsed.saleInfo.salePrice)
        assertEquals(0.625f, parsed.parameters[33]!!, 0.001f)
        assertEquals(-0.25f, parsed.parameters[682]!!, 0.001f)
        assertEquals(0.42f, parsed.parameters[9999]!!, 0.001f)
        assertEquals(-0.75f, parsed.parameters[12345]!!, 0.001f)
        assertEquals(texId, parsed.textures[0])

        // Edit only Height (paramId 33) and Egg Head (paramId 646) via VisualParams byte array.
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val eggHeadSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_EGG_HEAD }
        var vp = parsed.applyToVisualParams(VisualParams.defaultParams(), VisualParams.EDITABLE_SLIDERS)
        vp = VisualParams.writeSlider(vp, heightSpec, 0.80f)
        vp = VisualParams.writeSlider(vp, eggHeadSpec, 0.25f)

        val updated = parsed.withVisualParams(vp)
        val encodedBytes = updated.serializeBytes()
        val encodedText = encodedBytes.toString(Charsets.UTF_8)
        val reparsed = LLWearable.parse(encodedBytes)

        // Header and metadata preserved without extra blank line before permissions
        assertTrue(encodedText.startsWith("LLWearable version 22\n"))
        assertTrue(encodedText.contains("Custom baseline shape\n\tpermissions 0\n"))
        assertEquals(parsed.name, reparsed.name)
        assertEquals(parsed.description, reparsed.description)
        assertEquals(parsed.permissions, reparsed.permissions)
        assertEquals(parsed.saleInfo, reparsed.saleInfo)
        assertEquals(parsed.textures, reparsed.textures)

        // Edited sliders updated accurately using official avatar_lad.xml min/max ranges
        assertEquals(VisualParams.normalizedToWearableFloat(heightSpec, 0.80f), reparsed.parameters[33]!!, 0.02f)
        assertEquals(VisualParams.normalizedToWearableFloat(eggHeadSpec, 0.25f), reparsed.parameters[646]!!, 0.02f)

        // Unedited unknown parameters preserved untouched
        assertEquals(0.42f, reparsed.parameters[9999]!!, 0.0001f)
        assertEquals(-0.75f, reparsed.parameters[12345]!!, 0.0001f)
    }

    @Test
    fun serializerSupportsNonShapeWearableTypesAndNoModifyPermissions() {
        val asset =
            LLWearable(
                name = "Cyber Jacket",
                description = "Read-only wearable",
                typeCode = WearableType.JACKET.code,
                permissions =
                WearablePermissions(
                    baseMask = WearablePermissions.PERM_COPY or WearablePermissions.PERM_TRANSFER,
                    ownerMask = WearablePermissions.PERM_COPY,
                ),
                saleInfo = WearableSaleInfo(saleType = "not", salePrice = 0),
                parameters = mapOf(800 to 0.75f),
                textures = mapOf(5 to UUID.fromString("11111111-1111-4111-8111-111111111111")),
            )
        assertFalse(asset.permissions.isModifiable)

        val roundTripped = LLWearable.parse(asset.serializeBytes())
        assertEquals(WearableType.JACKET, roundTripped.wearableType)
        assertFalse(roundTripped.permissions.isModifiable)
        assertEquals(0.75f, roundTripped.parameters[800]!!, 0.001f)
        assertEquals(asset.textures, roundTripped.textures)
    }

    @Test
    fun all64NonUnitShapeSlidersRoundTripLosslesslyThroughCanonicalWearableCodec() {
        val sliders = VisualParams.EDITABLE_SLIDERS
        assertEquals(83, sliders.size)
        val nonUnitSliders = sliders.filter { it.valueMin != 0f || it.valueMax != 1f }
        assertEquals("Expected 64 non-unit shape parameters in shape_params.json", 64, nonUnitSliders.size)

        val heightSpec = sliders.first { it.id == 33 }
        assertEquals(-2.3f, heightSpec.valueMin, 1e-5f)
        assertEquals(2.0f, heightSpec.valueMax, 1e-5f)
        val shoulderSpec = sliders.first { it.id == 36 }
        assertEquals(-1.8f, shoulderSpec.valueMin, 1e-5f)
        assertEquals(1.4f, shoulderSpec.valueMax, 1e-5f)

        // Curated non-shape sliders present in wireParams must also receive their true bounds.
        val skinColor = VisualParams.SKIN_SLIDERS.first { it.id == 110 }
        assertEquals(0f, skinColor.valueMin, 1e-5f)
        assertEquals(0.1f, skinColor.valueMax, 1e-5f)
        val shoeHeight = VisualParams.CLOTHING_SLIDERS.first { it.id == 654 }
        assertEquals(0f, shoeHeight.valueMin, 1e-5f)
        assertEquals(2.0f, shoeHeight.valueMax, 1e-5f)

        // Verify every single one of the 83 sliders (including all 64 non-unit params) round-trips
        // through withSliderNormalized -> serialize -> parse -> readSliderNormalized -> applyToVisualParams
        // without clamping to 0..1.
        var wearable = LLWearable.createDefault(WearableType.SHAPE, "Full Range Shape", "All 83 sliders")
        val expectedNormalized = LinkedHashMap<Int, Float>(sliders.size)
        for ((index, spec) in sliders.withIndex()) {
            val targetNorm = when (index % 4) {
                0 -> 0.05f
                1 -> 0.35f
                2 -> 0.72f
                else -> 0.95f
            }
            expectedNormalized[spec.id] = targetNorm
            wearable = wearable.withSliderNormalized(spec, targetNorm)
            val expectedFloat = VisualParams.normalizedToWearableFloat(spec, targetNorm)
            assertEquals(
                "withSliderNormalized must write avatar_lad.xml float for ${spec.label} (id=${spec.id})",
                expectedFloat,
                wearable.parameters[spec.id]!!,
                1e-5f,
            )
        }

        val reparsed = LLWearable.parse(wearable.serializeBytes())
        val appliedVisualParams = reparsed.applyToVisualParams(VisualParams.defaultParams())
        for (spec in sliders) {
            val targetNorm = expectedNormalized[spec.id]!!
            val expectedFloat = VisualParams.normalizedToWearableFloat(spec, targetNorm)
            assertEquals(
                "Serialized float mismatch for ${spec.label} (id=${spec.id})",
                expectedFloat,
                reparsed.parameters[spec.id]!!,
                1e-4f,
            )
            assertEquals(
                "readSliderNormalized mismatch for ${spec.label} (id=${spec.id})",
                targetNorm,
                reparsed.readSliderNormalized(spec),
                1e-4f,
            )
            assertEquals(
                "applyToVisualParams mismatch for ${spec.label} (id=${spec.id})",
                targetNorm,
                VisualParams.readSlider(appliedVisualParams, spec),
                0.01f,
            )
        }
    }

    @Test
    fun canonicalParserValidatesVersionRangeStripsBomAndNulAndRetainsNullUuidTextures() {
        val validTex = UUID.fromString("cccccccc-0000-4000-8000-000000000001")
        for (version in 16..22) {
            val body = buildString {
                append("LLWearable version $version\n")
                append("Legacy v$version Shape\n")
                append("Description line\n")
                append("\tpermissions 0\n")
                append("\t{\n")
                append("\t\tbase_mask\t7fffffff\n")
                append("\t\towner_mask\t7fffffff\n")
                append("\t}\n")
                append("\tsale_info\t0\n")
                append("\t{\n")
                append("\t\tsale_type\tnot\n")
                append("\t\tsale_price\t0\n")
                append("\t}\n")
                append("type 0\n")
                append("parameters 2\n")
                append("36 -1.5\n")
                append("33 1.75\n")
                append("textures 2\n")
                append("0 $validTex\n")
                append("1 ${Messages.NULL_UUID}\n")
            }
            val bytesWithBomAndNuls = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) +
                body.toByteArray(Charsets.UTF_8) +
                byteArrayOf(0, 0)
            val parsed = LLWearable.parse(bytesWithBomAndNuls)
            assertEquals(version, parsed.version)
            assertEquals("Legacy v$version Shape", parsed.name)
            assertEquals("Description line", parsed.description)
            assertEquals(listOf(36, 33), parsed.parameters.keys.toList())
            assertEquals(-1.5f, parsed.parameters[36]!!, 1e-5f)
            assertEquals(1.75f, parsed.parameters[33]!!, 1e-5f)
            assertEquals(listOf(0, 1), parsed.textures.keys.toList())
            assertEquals(validTex, parsed.textures[0])
            assertEquals(Messages.NULL_UUID, parsed.textures[1])

            // Serializing upgrades to version 22 with no blank line before permissions and preserves order.
            val serialized = parsed.serialize()
            assertTrue(serialized.startsWith("LLWearable version 22\nLegacy v$version Shape\nDescription line\n\tpermissions 0\n"))
            val reparsed = LLWearable.parse(serialized)
            assertEquals(22, reparsed.version)
            assertEquals(listOf(36, 33), reparsed.parameters.keys.toList())
            assertEquals(listOf(0, 1), reparsed.textures.keys.toList())
            assertEquals(Messages.NULL_UUID, reparsed.textures[1])
        }

        for (badVersion in listOf(15, 23)) {
            val badText = "LLWearable version $badVersion\nBad\n\ttype 0\nparameters 0\ntextures 0\n"
            try {
                val _ = LLWearable.parse(badText)
                fail("Expected IllegalArgumentException for unsupported version $badVersion")
            } catch (_: IllegalArgumentException) {
                // Expected
            }
        }
    }

    @Test
    fun allExpandedVisualParamsMapWithinStandardRangeAndRoundTripCleanly() {
        val expectedCategories =
            listOf(
                "Body",
                "Torso",
                "Legs",
                "Head",
                "Eyes",
                "Ears",
                "Nose",
                "Mouth",
                "Chin",
            )
        assertEquals(expectedCategories, VisualParams.SLIDER_CATEGORIES)

        val sliders = VisualParams.EDITABLE_SLIDERS
        assertTrue("Expected expanded slider catalog beyond 17 body sliders", sliders.size >= 80)

        // Every category must have at least one slider
        for (cat in expectedCategories) {
            val inCat = VisualParams.slidersForCategory(cat)
            assertTrue("Category $cat should have at least one slider", inCat.isNotEmpty())
        }

        // Unique IDs and unique paramIndex strictly within 0 until STANDARD_PARAM_COUNT
        assertEquals(sliders.size, sliders.map { it.id }.toSet().size)
        assertEquals(sliders.size, sliders.map { it.paramIndex }.toSet().size)
        for (spec in sliders) {
            assertTrue(
                "Slider ${spec.label} paramIndex ${spec.paramIndex} must be in 0 until ${VisualParams.STANDARD_PARAM_COUNT}",
                spec.paramIndex in 0 until VisualParams.STANDARD_PARAM_COUNT,
            )
            assertTrue(
                "Slider ${spec.label} valueMax must exceed valueMin",
                spec.valueMax > spec.valueMin,
            )
        }

        // Round-trip every slider through writeSlider / readSlider and wearable float conversion
        var params = VisualParams.defaultParams()
        for ((index, spec) in sliders.withIndex()) {
            val target = ((index * 17) % 100) / 100f
            params = VisualParams.writeSlider(params, spec, target)
            val readBack = VisualParams.readSlider(params, spec)
            assertEquals("Round-trip mismatch for ${spec.label}", target, readBack, 0.01f)

            val wearableFloat = VisualParams.normalizedToWearableFloat(spec, readBack)
            val normBack = VisualParams.wearableFloatToNormalized(spec, wearableFloat)
            assertEquals("Wearable float mismatch for ${spec.label}", readBack, normBack, 0.005f)
        }
    }

    @Test
    fun sexFilteringAndHoverHeightPreviewHelpersBehaveConsistently() {
        val femaleParams = VisualParams.defaultParams().also { it[VisualParams.IDX_MALE] = 0 }
        val maleParams = VisualParams.defaultParams().also { it[VisualParams.IDX_MALE] = 255.toByte() }
        assertFalse(VisualParams.isMaleAvatar(femaleParams))
        assertTrue(VisualParams.isMaleAvatar(maleParams))

        val femaleSliders = VisualParams.filterSlidersForParams(VisualParams.EDITABLE_SLIDERS, femaleParams)
        val maleSliders = VisualParams.filterSlidersForParams(VisualParams.EDITABLE_SLIDERS, maleParams)
        val femaleIds = femaleSliders.map { it.id }.toSet()
        val maleIds = maleSliders.map { it.id }.toSet()

        // Female-only sliders (e.g. Breast Size 105, Breast Buoyancy 507) appear only for female.
        assertTrue(105 in femaleIds)
        assertFalse(105 in maleIds)
        // Male-only sliders (e.g. Pectorals 678) appear only for male.
        assertTrue(678 in maleIds)
        assertFalse(678 in femaleIds)
        // Unisex sliders (Height 33, Hover 11001) appear for both.
        assertTrue(33 in femaleIds && 33 in maleIds)
        assertTrue(VisualParams.PARAM_ID_HOVER in femaleIds && VisualParams.PARAM_ID_HOVER in maleIds)

        val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val neutralHover = VisualParams.hoverHeightZ(VisualParams.defaultParams())
        assertEquals(0f, neutralHover, 0.02f)

        val raisedParams = VisualParams.writeSlider(VisualParams.defaultParams(), hoverSpec, 0.75f)
        val raisedHover = VisualParams.hoverHeightZ(raisedParams)
        assertTrue("Expected positive hover Z for 0.75 normalized, got $raisedHover", raisedHover > 0.5f)
        val loweredParams = VisualParams.writeSlider(VisualParams.defaultParams(), hoverSpec, 0.25f)
        val loweredHover = VisualParams.hoverHeightZ(loweredParams)
        assertTrue("Expected negative hover Z for 0.25 normalized, got $loweredHover", loweredHover < -0.5f)

        // VisualParams.decode exposes decoded Shape Hover (IDX_HOVER) on AvatarShapeMorph.shapeHoverZ.
        assertEquals(0f, VisualParams.decode(ByteArray(0)).shapeHoverZ, 1e-6f)
        assertEquals(0f, VisualParams.decode(ByteArray(VisualParams.IDX_HOVER)).shapeHoverZ, 1e-6f)
        assertEquals(0f, VisualParams.decode(VisualParams.defaultParams()).shapeHoverZ, 1e-6f)
        assertEquals(raisedHover, VisualParams.decode(raisedParams).shapeHoverZ, 1e-6f)
        assertEquals(loweredHover, VisualParams.decode(loweredParams).shapeHoverZ, 1e-6f)

        // VisualParams.effectiveHoverHeightZ combines Grid Hover + Shape Hover additively, clamps to [-2, +2], and guards non-finite values.
        assertEquals(0.25f + raisedHover, VisualParams.effectiveHoverHeightZ(0.25f, raisedHover), 1e-5f)
        assertEquals(2.0f, VisualParams.effectiveHoverHeightZ(1.5f, 1.0f), 1e-6f)
        assertEquals(-2.0f, VisualParams.effectiveHoverHeightZ(-1.5f, -1.0f), 1e-6f)
        assertEquals(0.45f, VisualParams.effectiveHoverHeightZ(Float.NaN, 0.45f), 1e-6f)
        assertEquals(-0.35f, VisualParams.effectiveHoverHeightZ(-0.35f, Float.POSITIVE_INFINITY), 1e-6f)
        assertEquals(0f, VisualParams.effectiveHoverHeightZ(Float.NEGATIVE_INFINITY, Float.NaN), 1e-6f)
        assertEquals(0f, VisualParams.effectiveHoverHeightZ(null), 1e-6f)
        val appearanceWithBoth = app.linkpoint.core.scene.AvatarAppearanceState(
            avatarId = java.util.UUID.randomUUID(),
            visualParams = raisedParams,
            hoverHeight = app.linkpoint.core.scene.Vec3(0f, 0f, 0.25f),
        )
        assertEquals(0.25f + raisedHover, VisualParams.effectiveHoverHeightZ(appearanceWithBoth), 1e-5f)
        val shortParamsAppearance = app.linkpoint.core.scene.AvatarAppearanceState(
            avatarId = java.util.UUID.randomUUID(),
            visualParams = ByteArray(VisualParams.IDX_HOVER),
            hoverHeight = app.linkpoint.core.scene.Vec3(0f, 0f, 0.30f),
        )
        assertEquals(0.30f, VisualParams.effectiveHoverHeightZ(shortParamsAppearance), 1e-5f)

        // Dragging an unrelated slider preserves existing Grid Hover.
        val previousHover = app.linkpoint.core.scene.Vec3(0f, 0f, 0.35f)
        assertEquals(
            previousHover,
            VisualParams.resolvePreviewHoverHeight(heightSpec, raisedParams, previousHover),
        )
        // Dragging the Hover slider must preserve Grid Hover (never overwrite SceneStore.hoverHeight with Shape Hover).
        assertEquals(
            previousHover,
            VisualParams.resolvePreviewHoverHeight(hoverSpec, raisedParams, previousHover),
        )
        // Reset/revert (editedSpec == null) preserves Grid Hover even when visualParams has non-zero Shape Hover.
        assertEquals(
            previousHover,
            VisualParams.resolvePreviewHoverHeight(null, raisedParams, previousHover),
        )
        // Reset/discard/undo (editedSpec == null) preserves active non-zero Grid Hover Offset instead of zeroing.
        val neutralParams = VisualParams.defaultParams()
        assertEquals(
            0.25f,
            VisualParams.resolvePreviewHoverHeight(
                null,
                neutralParams,
                app.linkpoint.core.scene.Vec3(0f, 0f, 0.25f),
                activeGridHoverZ = 0.25f,
            ).z,
            0.001f,
        )
        // Explicit Wearable Shape Hover slider edit preserves active Grid Hover Offset (Shape Hover renders from visualParams[IDX_HOVER]).
        assertEquals(
            0.25f,
            VisualParams.resolvePreviewHoverHeight(
                hoverSpec,
                raisedParams,
                app.linkpoint.core.scene.Vec3(0f, 0f, 0.25f),
                activeGridHoverZ = 0.25f,
            ).z,
            0.001f,
        )
        // When Grid Hover is zero, previewing Shape Hover keeps SceneStore.hoverHeight at zero.
        assertEquals(
            app.linkpoint.core.scene.Vec3.ZERO,
            VisualParams.resolvePreviewHoverHeight(hoverSpec, raisedParams, app.linkpoint.core.scene.Vec3.ZERO, activeGridHoverZ = 0f),
        )
    }

    @Test
    fun llWearableApplyToVisualParamsRoundsAccuratelyAndSkipsLegacyNonWireIds() {
        val skinColorSpec = VisualParams.sliderFor(WearableType.SKIN, 110)!!
        val lipglossSpec = VisualParams.sliderFor(WearableType.SKIN, 702)!!
        assertNull("Legacy non-wire ID 118 must not be in SKIN_SLIDERS", VisualParams.sliderFor(WearableType.SKIN, 118))
        assertEquals(37, skinColorSpec.paramIndex)
        assertEquals(128, lipglossSpec.paramIndex)
        assertEquals(0.1f, skinColorSpec.valueMax, 1e-6f)

        val skin = LLWearable.createDefault(WearableType.SKIN, "Tone Skin")
            .withSliderNormalized(skinColorSpec, 0.5f)
            .withSliderNormalized(lipglossSpec, 0.75f)
            .withParameter(118, 0.75f)
            .withParameter(843, 0.60f)
            .withParameter(33, 2.0f)
        assertEquals(0.05f, skin.parameters[110]!!, 1e-5f)
        assertEquals(0.75f, skin.parameters[702]!!, 1e-5f)
        assertEquals(0.5f, skin.readSliderNormalized(skinColorSpec), 1e-4f)
        assertEquals(0.75f, skin.readSliderNormalized(lipglossSpec), 1e-4f)

        // Legacy invalid IDs and stray parameters must still round-trip losslessly through parse/serialize.
        val reparsed = LLWearable.parse(skin.serializeBytes())
        assertEquals(0.75f, reparsed.parameters[118]!!, 1e-5f)
        assertEquals(0.60f, reparsed.parameters[843]!!, 1e-5f)

        val base = VisualParams.defaultParams()
        val applied = reparsed.applyToVisualParams(base)
        // 0.5f * 255f = 127.5f -> roundToInt() = 128 (not truncated 127).
        assertEquals((0.5f * 255f).roundToInt(), applied[skinColorSpec.paramIndex].toInt() and 0xFF)
        assertEquals((0.75f * 255f).roundToInt(), applied[lipglossSpec.paramIndex].toInt() and 0xFF)
        assertEquals(base[VisualParams.IDX_HEIGHT], applied[VisualParams.IDX_HEIGHT])
        assertEquals(base[VisualParams.IDX_HAND_SIZE], applied[VisualParams.IDX_HAND_SIZE])
        assertEquals(base[VisualParams.IDX_LOVE_HANDLES], applied[VisualParams.IDX_LOVE_HANDLES])
    }

    @Test
    fun applyToVisualParamsProjectsAllPhysicsGroup0ParamsAndIsolatesCrossWearableIds() {
        val base = VisualParams.defaultParams()
        var physics = LLWearable(
            name = "Full Physics",
            typeCode = WearableType.PHYSICS.code,
        )
        // Populate curated and uncurated physics parameters across 10000..10032.
        physics = physics
            .withParameter(10000, 0.55f) // min=0.1, max=1.0 -> norm=0.5 -> 128
            .withParameter(10004, 50.0f) // uncurated Breast_Physics_UpDown_Spring [0..100] -> norm=0.5 -> 128
            .withParameter(10005, 50.5f) // uncurated Breast_Physics_UpDown_Gain [1..100] -> norm=0.5 -> 128
            .withParameter(10018, 1.0f) // Butt_Physics_Mass [0.1..1.0] -> norm=1.0 -> 255
            .withParameter(10032, 0.85f) // uncurated Breast_Physics_LeftRight_Damping [0..1] -> 217
            // Stray parameters owned by other wearables or non-group-0 must be ignored.
            .withParameter(33, 2.0f) // shape Height
            .withParameter(110, 0.1f) // skin Red Skin
            .withParameter(921, 0.0f) // skirt Red
            .withParameter(843, 1.0f) // driven group="1" morph
            .withParameter(11000, 255.0f) // system AppearanceMessage_Version (no wearable owner)

        val applied = physics.applyToVisualParams(base)
        assertEquals(128, applied[VisualParams.wireIndexForParamId(10000)].toInt() and 0xFF)
        assertEquals(128, applied[VisualParams.wireIndexForParamId(10004)].toInt() and 0xFF)
        assertEquals(128, applied[VisualParams.wireIndexForParamId(10005)].toInt() and 0xFF)
        assertEquals(255, applied[VisualParams.wireIndexForParamId(10018)].toInt() and 0xFF)
        assertEquals((0.85f * 255f).roundToInt(), applied[VisualParams.wireIndexForParamId(10032)].toInt() and 0xFF)

        // Cross-wearable and system bytes must remain untouched.
        assertEquals(base[VisualParams.IDX_HEIGHT], applied[VisualParams.IDX_HEIGHT])
        assertEquals(base[VisualParams.wireIndexForParamId(110)], applied[VisualParams.wireIndexForParamId(110)])
        assertEquals(base[VisualParams.wireIndexForParamId(921)], applied[VisualParams.wireIndexForParamId(921)])
        assertEquals(base[VisualParams.wireIndexForParamId(11000)], applied[VisualParams.wireIndexForParamId(11000)])
    }

    @Test
    fun asOwnedEditableCopyPromotesPermissionsResetsSaleInfoAndPreservesAssetPayload() {
        val originalCreator = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000010")
        val newOwner = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000020")
        val texId = UUID.fromString("cccccccc-0000-4000-8000-000000000030")
        val readOnly =
            LLWearable(
                name = "Locked Jacket",
                description = "Designer jacket",
                permissions = WearablePermissions(
                    baseMask = WearablePermissions.PERM_COPY or WearablePermissions.PERM_TRANSFER,
                    ownerMask = WearablePermissions.PERM_COPY,
                    groupMask = WearablePermissions.PERM_TRANSFER,
                    everyoneMask = WearablePermissions.PERM_COPY,
                    nextOwnerMask = WearablePermissions.PERM_TRANSFER,
                    creatorId = originalCreator,
                    ownerId = originalCreator,
                    lastOwnerId = originalCreator,
                    groupId = originalCreator,
                ),
                saleInfo = WearableSaleInfo(version = 0, saleType = "copy", salePrice = 250),
                typeCode = WearableType.JACKET.code,
                parameters = linkedMapOf(804 to 0.5f, 805 to 0.75f),
                textures = linkedMapOf(13 to texId),
            )
        assertFalse(readOnly.permissions.isModifiable)

        val promoted = readOnly.asOwnedEditableCopy(
            newName = "  Locked Jacket (Copy)  ",
            ownerId = newOwner,
        )

        assertEquals(LLWearable.FORMAT_VERSION, promoted.version)
        assertEquals("Locked Jacket (Copy)", promoted.name)
        assertEquals("Designer jacket", promoted.description)
        assertEquals(WearableType.JACKET.code, promoted.typeCode)
        assertEquals(readOnly.parameters, promoted.parameters)
        assertEquals(readOnly.textures, promoted.textures)
        assertTrue(promoted.permissions.isModifiable)
        assertEquals(WearablePermissions.PERM_ALL, promoted.permissions.baseMask)
        assertEquals(WearablePermissions.PERM_ALL, promoted.permissions.ownerMask)
        assertEquals(0L, promoted.permissions.groupMask)
        assertEquals(0L, promoted.permissions.everyoneMask)
        assertEquals(WearablePermissions.PERM_DEFAULT_NEXT_OWNER, promoted.permissions.nextOwnerMask)
        assertEquals(newOwner, promoted.permissions.creatorId)
        assertEquals(newOwner, promoted.permissions.ownerId)
        assertEquals(WearablePermissions.NULL_UUID, promoted.permissions.lastOwnerId)
        assertEquals(WearablePermissions.NULL_UUID, promoted.permissions.groupId)
        assertEquals(WearableSaleInfo(), promoted.saleInfo)

        // Blank or null newName preserves the wearable's existing name.
        val keptName = readOnly.asOwnedEditableCopy(newName = "   ", ownerId = newOwner)
        assertEquals("Locked Jacket", keptName.name)
        assertTrue(keptName.permissions.isModifiable)
    }

    @Test
    fun editableSlidersDeriveHasLocalVisualEffectForClassicMorphOnlyParams() {
        val sliders = VisualParams.EDITABLE_SLIDERS
        assertEquals(83, sliders.size)

        val expectedUnmappedIds = setOf(518, 664, 15, 22, 5, 12, 13)
        val unmappedSliders = sliders.filter { !it.hasLocalVisualEffect }
        assertEquals(expectedUnmappedIds, unmappedSliders.map { it.id }.toSet())
        assertEquals(7, unmappedSliders.size)

        val hoverSpec = sliders.first { it.id == VisualParams.PARAM_ID_HOVER }
        assertTrue("Hover slider must retain hasLocalVisualEffect = true", hoverSpec.hasLocalVisualEffect)

        val activeMappedSliders = sliders.filter { it.id != VisualParams.PARAM_ID_HOVER && it.id !in expectedUnmappedIds }
        assertEquals(75, activeMappedSliders.size)
        assertTrue(
            "All 75 mapped shape sliders must have hasLocalVisualEffect = true",
            activeMappedSliders.all { it.hasLocalVisualEffect },
        )

        val nonShapeSliders =
            VisualParams.SKIN_SLIDERS +
                VisualParams.HAIR_SLIDERS +
                VisualParams.EYES_SLIDERS +
                VisualParams.CLOTHING_SLIDERS
        assertTrue(
            "Non-shape wearable sliders must default to hasLocalVisualEffect = true",
            nonShapeSliders.all { it.hasLocalVisualEffect },
        )
    }

    @Test
    fun readSliderNormalizedOrNullDistinguishesOmittedParametersFromExplicitValues() {
        val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
        val skinColorSpec = VisualParams.SKIN_SLIDERS.first { it.id == 110 }
        val lipglossSpec = VisualParams.SKIN_SLIDERS.first { it.id == 117 }

        // Legacy shape omitting Hover (id=11001) while explicitly defining Height (id=33).
        val sparseShape =
            LLWearable(
                name = "Legacy Shape",
                typeCode = WearableType.SHAPE.code,
                parameters = mapOf(
                    heightSpec.wearableParamId to VisualParams.normalizedToWearableFloat(heightSpec, 0.72f),
                ),
            )
        assertNull(
            "Omitted Hover parameter must return null from readSliderNormalizedOrNull",
            sparseShape.readSliderNormalizedOrNull(hoverSpec),
        )
        assertEquals(
            "readSliderNormalized must keep its defaultNormalized fallback for omitted params",
            hoverSpec.defaultNormalized,
            sparseShape.readSliderNormalized(hoverSpec),
            1e-5f,
        )
        assertEquals(0.72f, sparseShape.readSliderNormalizedOrNull(heightSpec)!!, 1e-4f)
        assertEquals(0.72f, sparseShape.readSliderNormalized(heightSpec), 1e-4f)

        // Sparse non-shape wearable (Skin) omitting lipgloss while defining skin color.
        val sparseSkin =
            LLWearable(
                name = "Sparse Skin",
                typeCode = WearableType.SKIN.code,
                parameters = mapOf(
                    skinColorSpec.wearableParamId to VisualParams.normalizedToWearableFloat(skinColorSpec, 0.35f),
                ),
            )
        assertNull(sparseSkin.readSliderNormalizedOrNull(lipglossSpec))
        assertEquals(lipglossSpec.defaultNormalized, sparseSkin.readSliderNormalized(lipglossSpec), 1e-5f)
        assertEquals(0.35f, sparseSkin.readSliderNormalizedOrNull(skinColorSpec)!!, 1e-4f)
    }

    @Test
    fun keywordPrefixedNamesAndDescriptionsRoundTripWithoutSectionMisparse() {
        val creatorId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000051")
        val ownerId = UUID.fromString("aaaaaaaa-0000-4000-8000-000000000052")
        val texId = UUID.fromString("bbbbbbbb-0000-4000-8000-000000000053")

        val trickyValues = listOf(
            "type Classic",
            "type\tClassic",
            " type 4",
            "type 4",
            "permissions",
            "permissions 0",
            "permissions copy/mod",
            "sale_info",
            "sale_info 0",
            "parameters",
            "parameters 2",
            "textures",
            "textures 1",
        )

        for (value in trickyValues) {
            val asset = LLWearable(
                name = value,
                description = value,
                permissions = WearablePermissions(
                    baseMask = WearablePermissions.PERM_ALL,
                    ownerMask = 0x0008E000L,
                    groupMask = 0x00002000L,
                    everyoneMask = 0L,
                    nextOwnerMask = WearablePermissions.PERM_DEFAULT_NEXT_OWNER,
                    creatorId = creatorId,
                    ownerId = ownerId,
                ),
                saleInfo = WearableSaleInfo(version = 0, saleType = "copy", salePrice = 50),
                typeCode = WearableType.JACKET.code,
                parameters = linkedMapOf(804 to 0.5f, 805 to 0.25f),
                textures = linkedMapOf(13 to texId),
            )

            val reparsed = LLWearable.parse(asset.serializeBytes())
            assertEquals("Name mismatch for '$value'", value, reparsed.name)
            assertEquals("Description mismatch for '$value'", value, reparsed.description)
            assertEquals("Permissions mismatch for '$value'", asset.permissions, reparsed.permissions)
            assertEquals("SaleInfo mismatch for '$value'", asset.saleInfo, reparsed.saleInfo)
            assertEquals("TypeCode mismatch for '$value'", WearableType.JACKET.code, reparsed.typeCode)
            assertEquals("Parameters mismatch for '$value'", asset.parameters, reparsed.parameters)
            assertEquals("Textures mismatch for '$value'", asset.textures, reparsed.textures)
        }
    }

    @Test
    fun parserSupportsMinimalDescriptionOmittedAndEdgeCaseHeaderAssets() {
        val texId = UUID.fromString("cccccccc-0000-4000-8000-000000000077")

        // Minimal fixture omitting description, permissions, and sale_info (type directly after name).
        val minimalType = """
            LLWearable version 22
            Red Legacy Shirt
            type 4
            parameters 1
            33 0.5
            textures 1
            1 $texId
        """.trimIndent()
        val parsedMinimalType = LLWearable.parse(minimalType)
        assertEquals("Red Legacy Shirt", parsedMinimalType.name)
        assertEquals("", parsedMinimalType.description)
        assertEquals(WearableType.SHIRT.code, parsedMinimalType.typeCode)
        assertEquals(0.5f, parsedMinimalType.parameters[33]!!, 1e-5f)
        assertEquals(texId, parsedMinimalType.textures[1])

        // Minimal fixture where name itself starts with a section keyword and description is omitted.
        val minimalKeywordName = """
            LLWearable version 22
            type 4
            type 5
            parameters 0
            textures 0
        """.trimIndent()
        val parsedKeywordName = LLWearable.parse(minimalKeywordName)
        assertEquals("type 4", parsedKeywordName.name)
        assertEquals("", parsedKeywordName.description)
        assertEquals(WearableType.PANTS.code, parsedKeywordName.typeCode)

        // Description omitted before braced permissions block.
        val omittedDescBeforePerms = """
            LLWearable version 22
            permissions 0
            	permissions 0
            	{
            		base_mask	7fffffff
            		owner_mask	00008000
            	}
            type 1
            parameters 0
            textures 0
        """.trimIndent()
        val parsedOmittedBeforePerms = LLWearable.parse(omittedDescBeforePerms)
        assertEquals("permissions 0", parsedOmittedBeforePerms.name)
        assertEquals("", parsedOmittedBeforePerms.description)
        assertEquals(0x00008000L, parsedOmittedBeforePerms.permissions.ownerMask)
        assertEquals(WearableType.SKIN.code, parsedOmittedBeforePerms.typeCode)

        // Empty description line before permissions and extra blank line after non-empty description.
        val emptyDesc = """
            LLWearable version 22
            My Shape

            	permissions 0
            	{
            		owner_mask	0008e000
            	}
            type 0
            parameters 0
            textures 0
        """.trimIndent()
        val parsedEmptyDesc = LLWearable.parse(emptyDesc)
        assertEquals("My Shape", parsedEmptyDesc.name)
        assertEquals("", parsedEmptyDesc.description)
        assertEquals(0x0008E000L, parsedEmptyDesc.permissions.ownerMask)

        // Payloads ending immediately after version header or after name must not throw.
        val headerOnly = LLWearable.parse("LLWearable version 22")
        assertEquals(22, headerOnly.version)
        assertEquals("", headerOnly.name)
        assertEquals("", headerOnly.description)

        val nameOnly = LLWearable.parse("LLWearable version 22\npermissions 0")
        assertEquals(22, nameOnly.version)
        assertEquals("permissions 0", nameOnly.name)
        assertEquals("", nameOnly.description)
    }

    @Test
    fun wireIndicesForMatchesCanonicalShapeParamsCountsAndExcludesUnownedParam() {
        val expectedCounts = mapOf(
            WearableType.SHAPE to 83,
            WearableType.HAIR to 39,
            WearableType.PHYSICS to 33,
            WearableType.SKIN to 25,
            WearableType.SHOES to 10,
            WearableType.SKIRT to 10,
            WearableType.SHIRT to 9,
            WearableType.JACKET to 8,
            WearableType.PANTS to 8,
            WearableType.UNDERSHIRT to 7,
            WearableType.GLOVES to 5,
            WearableType.UNDERPANTS to 5,
            WearableType.SOCKS to 4,
            WearableType.EYES to 2,
            WearableType.ALPHA to 0,
            WearableType.TATTOO to 0,
            WearableType.UNIVERSAL to 0,
        )

        assertEquals(WearableType.entries.size, expectedCounts.size)

        val seenIndices = HashSet<Int>()
        var nonShapeCount = 0
        for ((type, expectedCount) in expectedCounts) {
            val indices = VisualParams.wireIndicesFor(type)
            assertEquals("Unexpected canonical wire index count for $type", expectedCount, indices.size)
            for (idx in indices) {
                assertTrue("Wire index $idx for $type must be in 0..248", idx in 0 until VisualParams.STANDARD_PARAM_COUNT)
                assertTrue("Wire index $idx must be owned by at most one wearable type", seenIndices.add(idx))
            }
            if (type != WearableType.SHAPE) {
                nonShapeCount += indices.size
            }
            // Every curated slider for this slot must be a subset of wireIndicesFor(type).
            for (spec in VisualParams.slidersFor(type)) {
                assertTrue(
                    "Curated slider ${spec.label} (idx=${spec.paramIndex}) must belong to wireIndicesFor($type)",
                    spec.paramIndex in indices,
                )
            }
        }

        assertEquals("Total non-shape wearable wire indices must be 165", 165, nonShapeCount)
        assertEquals("Total wearable-owned wire indices must be 248", 248, seenIndices.size)

        // Unowned wire parameter (id=11000, wireIndex=247, wearable=null) must not be claimed by any slot.
        val unownedWireIndex = VisualParams.wireIndexForParamId(11000)
        assertEquals(247, unownedWireIndex)
        for (type in WearableType.entries) {
            assertFalse(
                "Unowned wireIndex=247 must not be claimed by $type",
                unownedWireIndex in VisualParams.wireIndicesFor(type),
            )
        }

        // Curated UI slider catalog must remain unchanged (83 shape + 67 non-shape, 0 socks).
        assertEquals(83, VisualParams.slidersFor(WearableType.SHAPE).size)
        val curatedNonShapeCount = WearableType.entries
            .filter { it != WearableType.SHAPE }
            .sumOf { VisualParams.slidersFor(it).size }
        assertEquals(67, curatedNonShapeCount)
        assertEquals(0, VisualParams.slidersFor(WearableType.SOCKS).size)
    }

    @Test
    fun extractWireParamsAndWithSlotVisualParamsPreserveUncuratedWearableEdits() {
        val socksParamId = 617 // wireIndex=95, min=0.0, max=1.0
        val socksWireIndex = VisualParams.wireIndexForParamId(socksParamId)
        assertTrue(socksWireIndex in VisualParams.wireIndicesFor(WearableType.SOCKS))

        val uncuratedHairParamId = 16 // wireIndex=13, min=-0.5, max=3.0 (not in HAIR_SLIDERS)
        val hairWireIndex = VisualParams.wireIndexForParamId(uncuratedHairParamId)
        assertTrue(hairWireIndex in VisualParams.wireIndicesFor(WearableType.HAIR))
        assertNull(VisualParams.sliderFor(WearableType.HAIR, uncuratedHairParamId))

        val baseParams = VisualParams.defaultParams().also {
            it[socksWireIndex] = 204.toByte() // 0.80f
            it[hairWireIndex] = 179.toByte() // ~0.702f -> -0.5 + 0.702 * 3.5 ~= 1.957f
        }

        val socksExtracted = VisualParams.extractWireParams(WearableType.SOCKS, baseParams)
        assertEquals(4, socksExtracted.size)
        assertEquals(204f / 255f, socksExtracted[socksParamId]!!, 1e-4f)

        val socksWearable = LLWearable(
            name = "Custom Socks",
            typeCode = WearableType.SOCKS.code,
            parameters = mapOf(99999 to 0.42f),
        )
        val reconstructedSocks = socksWearable.withSlotVisualParams(baseParams, WearableType.SOCKS)
        assertEquals(0.42f, reconstructedSocks.parameters[99999]!!, 1e-5f)
        assertEquals(204f / 255f, reconstructedSocks.parameters[socksParamId]!!, 1e-4f)
        val reappliedSocks = reconstructedSocks.applyToVisualParams(VisualParams.defaultParams())
        assertEquals(204, reappliedSocks[socksWireIndex].toInt() and 0xFF)

        val hairWearable = LLWearable(
            name = "Custom Hair",
            typeCode = WearableType.HAIR.code,
            parameters = mapOf(88888 to -0.15f),
        )
        val reconstructedHair = hairWearable.withSlotVisualParams(baseParams, WearableType.HAIR)
        assertEquals(-0.15f, reconstructedHair.parameters[88888]!!, 1e-5f)
        val expectedHairFloat = -0.5f + (179f / 255f) * 3.5f
        assertEquals(expectedHairFloat, reconstructedHair.parameters[uncuratedHairParamId]!!, 1e-4f)
        val reappliedHair = reconstructedHair.applyToVisualParams(VisualParams.defaultParams())
        assertEquals(179, reappliedHair[hairWireIndex].toInt() and 0xFF)

        // BoM slots have no owned wire params and return unchanged.
        val tattooWearable = LLWearable(name = "Sleeve Tattoo", typeCode = WearableType.TATTOO.code)
        assertTrue(VisualParams.extractWireParams(WearableType.TATTOO, baseParams).isEmpty())
        assertEquals(tattooWearable, tattooWearable.withSlotVisualParams(baseParams, WearableType.TATTOO))
    }
}
