package app.linkpoint.viewer.ui

import app.linkpoint.core.llsd.Llsd
import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.scene.AlphaMode
import app.linkpoint.core.scene.BLANK_MATERIAL_ASSET_ID
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.GltfMaterial
import app.linkpoint.core.scene.MaterialEdit
import app.linkpoint.core.scene.MaterialFaceState
import app.linkpoint.core.scene.MaterialOverride
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.TextureTransformOverride
import app.linkpoint.core.scene.resolveEditorState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID

class BuildStudioTextureLogicTest {

    private val materialId = UUID.fromString("a4f8c210-9b3e-41d2-8f7a-2c1e90b4d312")
    private val tex1 = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val tex2 = UUID.fromString("22222222-3333-4444-5555-666666666666")
    private val tex3 = UUID.fromString("33333333-4444-5555-6666-777777777777")
    private val tex4 = UUID.fromString("44444444-5555-6666-7777-888888888888")

    @Test
    fun legacyRotationDegreesRadiansRoundTripAndSerialization() {
        assertEquals(0f, BuildStudioTextureLogic.radiansToNormalizedDegrees(0f), 0.01f)
        assertEquals(90f, BuildStudioTextureLogic.radiansToNormalizedDegrees((Math.PI / 2.0).toFloat()), 0.01f)
        assertEquals(-90f, BuildStudioTextureLogic.radiansToNormalizedDegrees((3.0 * Math.PI / 2.0).toFloat()), 0.01f)
        assertEquals(180f, BuildStudioTextureLogic.radiansToNormalizedDegrees(Math.PI.toFloat()), 0.01f)

        val rad90 = BuildStudioTextureLogic.degreesToRadians(90f)
        val face = FaceAppearance(
            textureId = FaceAppearance.BLANK_ID,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            rotation = rad90,
        )
        val serialized = TextureEntry(face, emptyMap()).serialize()
        val parsed = TextureEntry.parse(serialized)
        assertNotNull(parsed)
        assertEquals(90f, BuildStudioTextureLogic.radiansToNormalizedDegrees(parsed!!.default.rotation), 0.25f)
    }

    @Test
    fun resolveTargetFacesExpandsAllFacesToNonNegativeIndices() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 6, 7), BuildStudioTextureLogic.resolveTargetFaces(-1))
        assertTrue(BuildStudioTextureLogic.resolveTargetFaces(-1).all { it >= 0 })
        assertEquals(listOf(2), BuildStudioTextureLogic.resolveTargetFaces(2))
    }

    @Test
    fun resolveInspectionFaceIndexPicksFirstAssignedFaceForAllFaces() {
        val ids = listOf(Llsd.NIL_UUID, Llsd.NIL_UUID, materialId)
        assertEquals(2, BuildStudioTextureLogic.resolveInspectionFaceIndex(-1, ids))
        assertEquals(0, BuildStudioTextureLogic.resolveInspectionFaceIndex(-1, emptyList()))
        assertEquals(5, BuildStudioTextureLogic.resolveInspectionFaceIndex(5, ids))
    }

    @Test
    fun resolveFaceMaterialIdTreatsNilAsNull() {
        val ids = listOf(Llsd.NIL_UUID, materialId)
        assertNull(BuildStudioTextureLogic.resolveFaceMaterialId(ids, 0))
        assertEquals(materialId, BuildStudioTextureLogic.resolveFaceMaterialId(ids, 1))
        assertNull(BuildStudioTextureLogic.resolveFaceMaterialId(ids, 4))
    }

    @Test
    fun capabilityAndInFlightAndEditableGuardsBlockCommits() {
        val noMat = resolveEditorState(null, null, null)
        val blankMat = resolveEditorState(null, null, BLANK_MATERIAL_ASSET_ID)
        val baseMat = resolveEditorState(GltfMaterial(), null, materialId)

        assertEquals(MaterialFaceState.NO_MATERIAL, noMat.faceState)
        assertEquals(MaterialFaceState.BLANK, blankMat.faceState)
        assertFalse(BuildStudioTextureLogic.canCommitPbrEdit(noMat, hasCapability = true, commitInFlight = false))
        assertFalse(BuildStudioTextureLogic.canCommitPbrEdit(blankMat, hasCapability = true, commitInFlight = false))
        assertFalse(BuildStudioTextureLogic.canCommitPbrEdit(baseMat, hasCapability = false, commitInFlight = false))
        assertFalse(BuildStudioTextureLogic.canCommitPbrEdit(baseMat, hasCapability = true, commitInFlight = true))
        assertTrue(BuildStudioTextureLogic.canCommitPbrEdit(baseMat, hasCapability = true, commitInFlight = false))

        assertEquals(
            PbrCommitPlan.Blocked(PbrBlockReason.IN_FLIGHT),
            BuildStudioTextureLogic.preparePbrCommit(baseMat, MaterialEdit.MetallicFactor(0.5f), hasCapability = true, commitInFlight = true),
        )
        assertEquals(
            PbrCommitPlan.Blocked(PbrBlockReason.MISSING_CAPABILITY),
            BuildStudioTextureLogic.preparePbrCommit(baseMat, MaterialEdit.MetallicFactor(0.5f), hasCapability = false, commitInFlight = false),
        )
        assertEquals(
            PbrCommitPlan.Blocked(PbrBlockReason.NOT_EDITABLE),
            BuildStudioTextureLogic.preparePbrCommit(blankMat, MaterialEdit.MetallicFactor(0.5f), hasCapability = true, commitInFlight = false),
        )
    }

    @Test
    fun allTwelveMaterialEditsPrepareMergedOverrideAndPreserveTransforms() {
        val existingTransform = TextureTransform(offsetU = 0.25f, scaleU = 2f, scaleV = 3f, rotation = 0.5f)
        val initialOverride = MaterialOverride(
            transforms = mapOf(TextureSlot.NORMAL to TextureTransformOverride.from(existingTransform)),
        )
        var state = resolveEditorState(GltfMaterial(), initialOverride, materialId)
        assertEquals(MaterialFaceState.OVERRIDE, state.faceState)

        val edits = listOf<MaterialEdit>(
            MaterialEdit.BaseColor(floatArrayOf(0.72f, 0.52f, 0.32f)),
            MaterialEdit.Transparency(20f),
            MaterialEdit.BaseColorTexture(tex1),
            MaterialEdit.MetallicFactor(0.75f),
            MaterialEdit.RoughnessFactor(0.32f),
            MaterialEdit.MetallicRoughnessTexture(tex2),
            MaterialEdit.EmissiveColor(floatArrayOf(0.1f, 0.2f, 0.3f)),
            MaterialEdit.EmissiveTexture(tex3),
            MaterialEdit.NormalTexture(tex4),
            MaterialEdit.DoubleSided(true),
            MaterialEdit.AlphaMode(AlphaMode.MASK),
            MaterialEdit.AlphaCutoff(0.42f),
        )

        var lastDoc: GltfMaterial? = null
        for (edit in edits) {
            val plan = BuildStudioTextureLogic.preparePbrCommit(state, edit, hasCapability = true, commitInFlight = false)
            assertTrue("Expected Ready plan for $edit", plan is PbrCommitPlan.Ready)
            plan as PbrCommitPlan.Ready
            state = plan.nextState
            lastDoc = plan.document
        }

        val doc = lastDoc!!
        assertArrayEquals(floatArrayOf(0.72f, 0.52f, 0.32f, 0.80f), doc.baseColor, 0.001f)
        assertEquals(0.75f, doc.metallicFactor, 0.001f)
        assertEquals(0.32f, doc.roughnessFactor, 0.001f)
        assertArrayEquals(floatArrayOf(0.1f, 0.2f, 0.3f), doc.emissive, 0.001f)
        assertEquals(tex1, doc.textures[TextureSlot.BASE_COLOR])
        assertEquals(tex2, doc.textures[TextureSlot.METALLIC_ROUGHNESS])
        assertEquals(tex3, doc.textures[TextureSlot.EMISSIVE])
        assertEquals(tex4, doc.textures[TextureSlot.NORMAL])
        assertTrue(doc.doubleSided)
        assertEquals(AlphaMode.MASK, doc.alphaMode)
        assertEquals(0.42f, doc.alphaCutoff, 0.001f)
        // UV transforms must remain untouched.
        assertEquals(existingTransform, doc.transforms[TextureSlot.NORMAL])
    }

    @Test
    fun uuidParsingHandlesRequiredOptionalAndMalformedValues() {
        assertEquals(materialId, BuildStudioTextureLogic.parseRequiredUuid("  $materialId  "))
        assertNull(BuildStudioTextureLogic.parseRequiredUuid(""))
        assertNull(BuildStudioTextureLogic.parseRequiredUuid("not-a-uuid"))

        assertEquals(null, BuildStudioTextureLogic.parseOptionalUuid("   ").getOrThrow())
        assertEquals(tex1, BuildStudioTextureLogic.parseOptionalUuid(tex1.toString()).getOrThrow())
        assertTrue(BuildStudioTextureLogic.parseOptionalUuid("bad-uuid").isFailure)
    }

    @Test
    fun hasModifyMaterialCapabilityChecksCapPresence() {
        assertFalse(BuildStudioTextureLogic.hasModifyMaterialCapability(emptyMap()))
        assertFalse(BuildStudioTextureLogic.hasModifyMaterialCapability(mapOf("ModifyMaterialParams" to "")))
        assertTrue(
            BuildStudioTextureLogic.hasModifyMaterialCapability(
                mapOf("ModifyMaterialParams" to "https://sim.example.com/cap/1234"),
            ),
        )
    }

    @Test
    fun resolveTargetFacesRespectsObjectFaceCountAndClampsOutOfRange() {
        assertEquals(listOf(0, 1, 2, 3, 4, 5), BuildStudioTextureLogic.resolveTargetFaces(-1, faceCount = 6))
        assertEquals(listOf(0, 1, 2), BuildStudioTextureLogic.resolveTargetFaces(-1, faceCount = 3))
        assertEquals(listOf(0), BuildStudioTextureLogic.resolveTargetFaces(-1, faceCount = 1))
        assertEquals(listOf(5), BuildStudioTextureLogic.resolveTargetFaces(7, faceCount = 6))
        assertEquals("All Faces (6 faces)", BuildStudioTextureLogic.formatTargetFaceLabel(-1, faceCount = 6))
        assertEquals("All Faces (1 face)", BuildStudioTextureLogic.formatTargetFaceLabel(-1, faceCount = 1))
        assertEquals("Face F3", BuildStudioTextureLogic.formatTargetFaceLabel(3, faceCount = 6))
    }

    @Test
    fun transactionalRollbackRestoresPreviousEditorStateOnCommitFailure() {
        val initialState = resolveEditorState(
            base = GltfMaterial(metallicFactor = 0.25f, roughnessFactor = 0.70f),
            override = null,
            materialId = materialId,
        )
        val plan = BuildStudioTextureLogic.preparePbrCommit(
            editorState = initialState,
            edit = MaterialEdit.MetallicFactor(0.90f),
            hasCapability = true,
            commitInFlight = false,
        ) as PbrCommitPlan.Ready

        val afterSuccess = BuildStudioTextureLogic.resolvePbrCommitOutcome(
            previousState = initialState,
            nextState = plan.nextState,
            succeeded = true,
        )
        assertEquals(0.90f, afterSuccess.material.metallicFactor, 0.001f)

        val afterFailure = BuildStudioTextureLogic.resolvePbrCommitOutcome(
            previousState = initialState,
            nextState = plan.nextState,
            succeeded = false,
        )
        assertEquals(initialState, afterFailure)
        assertEquals(0.25f, afterFailure.material.metallicFactor, 0.001f)
        assertEquals(0.70f, afterFailure.material.roughnessFactor, 0.001f)
    }

    @Test
    fun inventoryAssetPickerFiltersByTypeUnwrapsLinksSearchesAndResolvesNames() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val texturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000002")
        val materialsFolderId = UUID.fromString("00000000-0000-4000-8000-000000000003")
        val subFolderId = UUID.fromString("00000000-0000-4000-8000-000000000004")

        val texItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000001"),
            parentId = texturesFolderId,
            name = "Copper Albedo",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Warm brushed copper",
            assetId = tex1,
        )
        val nilTexItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000002"),
            parentId = texturesFolderId,
            name = "Broken Texture",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
            assetId = Llsd.NIL_UUID,
        )
        val matItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000003"),
            parentId = materialsFolderId,
            name = "Brushed Copper PBR",
            assetType = InventoryActionLogic.ASSET_MATERIAL,
            invType = 26,
            description = "Metallic glTF material",
            assetId = materialId,
        )
        val linkedMatItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000004"),
            parentId = subFolderId,
            name = "Copper Material Shortcut",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 26,
            description = "",
            assetId = matItem.id,
        )
        val notecardItem = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000005"),
            parentId = texturesFolderId,
            name = "ReadMe",
            assetType = InventoryActionLogic.ASSET_NOTECARD,
            invType = 7,
            description = "",
            assetId = tex2,
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Textures", 0, 1),
                materialsFolderId to InventoryFolder(materialsFolderId, rootId, "Materials", 57, 1),
                subFolderId to InventoryFolder(subFolderId, materialsFolderId, "Favorites", -1, 1),
            ),
            items = mapOf(
                texturesFolderId to listOf(texItem, nilTexItem, notecardItem),
                materialsFolderId to listOf(matItem),
                subFolderId to listOf(linkedMatItem),
            ),
            loaded = setOf(rootId, texturesFolderId, materialsFolderId, subFolderId),
        )

        assertEquals(texturesFolderId, BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_TEXTURE))
        assertEquals(materialsFolderId, BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_MATERIAL))
        assertEquals(rootId, BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_NOTECARD))

        val texEntries = BuildStudioTextureLogic.filterPickerEntries(
            state,
            texturesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "",
        )
        assertFalse(texEntries.isGlobalSearch)
        assertEquals(listOf(texItem), texEntries.items)

        val matEntries = BuildStudioTextureLogic.filterPickerEntries(
            state,
            materialsFolderId,
            InventoryActionLogic.ASSET_MATERIAL,
            query = "",
        )
        assertEquals(listOf(state.folders[subFolderId]), matEntries.folders)
        assertEquals(listOf(matItem), matEntries.items)

        val linkEntries = BuildStudioTextureLogic.filterPickerEntries(
            state,
            subFolderId,
            InventoryActionLogic.ASSET_MATERIAL,
            query = "",
        )
        assertEquals(listOf(linkedMatItem), linkEntries.items)
        assertEquals(materialId, BuildStudioTextureLogic.resolvePickerAssetId(state, linkedMatItem))

        val globalSearch = BuildStudioTextureLogic.filterPickerEntries(
            state,
            rootId,
            InventoryActionLogic.ASSET_MATERIAL,
            query = "copper",
        )
        assertTrue(globalSearch.isGlobalSearch)
        assertEquals(2, globalSearch.items.size)

        assertEquals("Copper Albedo", BuildStudioTextureLogic.resolveAssetDisplayName(state, tex1))
        assertEquals("Brushed Copper PBR", BuildStudioTextureLogic.resolveAssetDisplayName(state, materialId))
        assertEquals("Blank Texture", BuildStudioTextureLogic.resolveAssetDisplayName(state, FaceAppearance.BLANK_ID))
        assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(state, Llsd.NIL_UUID))

        val crumbs = BuildStudioTextureLogic.breadcrumbPath(state, subFolderId)
        assertEquals(listOf("My Inventory", "Materials", "Favorites"), crumbs.map { it.name })
    }

    @Test
    fun buildStudioAndInventoryPickerEnforceTransactionalBatchAndThemeContracts() {
        val rootDir = listOf(File("."), File("app")).first {
            File(it, "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt").exists()
        }
        val buildSrc = File(rootDir, "src/main/kotlin/app/linkpoint/viewer/ui/BuildStudioSheet.kt").readText()
        val pickerSrc = File(rootDir, "src/main/kotlin/app/linkpoint/viewer/ui/InventoryAssetPickerSheet.kt").readText()

        // Batched PBR commits and snapshot rollback
        assertTrue(buildSrc.contains("session.commitFacesMaterialEdit("))
        assertFalse(buildSrc.contains("session.commitFaceMaterialEdit("))
        assertTrue(buildSrc.contains("val previousState = editorState"))
        assertTrue(buildSrc.contains("BuildStudioTextureLogic.resolvePbrCommitOutcome("))

        // Dynamic face count chips instead of hardcoded 0..7
        assertTrue(buildSrc.contains("liveObject.resolvedFaceCount("))
        assertTrue(buildSrc.contains("for (f in 0 until faceCount)"))
        assertFalse(buildSrc.contains("for (f in 0..7)"))

        // Strict Legacy UUID validation and typed status banners
        assertTrue(buildSrc.contains("BuildStudioTextureLogic.parseRequiredUuid(texUuidStr)"))
        assertTrue(buildSrc.contains("cs.errorContainer"))
        assertTrue(buildSrc.contains("cs.onErrorContainer"))
        assertTrue(buildSrc.contains("cs.primaryContainer"))
        assertTrue(buildSrc.contains("cs.onPrimaryContainer"))

        // Picker modal guards & accessibility
        assertTrue(pickerSrc.contains("ThemedBottomSheet("))
        assertTrue(pickerSrc.contains(".worldTextInputFocus(host.worldInput)"))
        assertTrue(pickerSrc.contains("defaultMinSize(minHeight = 48.dp)"))
        assertFalse(pickerSrc.contains("CircularProgressIndicator"))
        assertFalse(Regex("""Color\s*\(\s*0x[0-9A-Fa-f]+""").containsMatchIn(pickerSrc))
    }

    @Test
    fun transformAndUvRepeatDecimalRoundTripAcrossLocalizedFormats() {
        val locales = listOf(
            Locale.forLanguageTag("en"),
            Locale.forLanguageTag("de"),
            Locale.forLanguageTag("fr"),
            Locale.forLanguageTag("ru"),
            Locale.forLanguageTag("ar"),
            Locale.forLanguageTag("ar-EG"),
        )
        val previous = Locale.getDefault()
        try {
            for (locale in locales) {
                Locale.setDefault(locale)

                // Position (3 decimals)
                val posXText = LocaleFormatters.formatDecimal(128.375f, decimals = 3)
                assertEquals(128.375f, LocaleFormatters.parseDecimalFloat(posXText) ?: -1f, 0.001f)

                // Scale (3 decimals, clamped 0.01f..64f)
                val scaleText = LocaleFormatters.formatDecimal(2.5f, decimals = 3)
                val parsedScale = (LocaleFormatters.parseDecimalFloat(scaleText) ?: 1f).coerceIn(0.01f, 64f)
                assertEquals(2.5f, parsedScale, 0.001f)

                // Rotation (1 decimal, negative preserved)
                val rotText = LocaleFormatters.formatDecimal(-45.5f, decimals = 1)
                assertEquals(-45.5f, LocaleFormatters.parseDecimalFloat(rotText) ?: 0f, 0.01f)

                // Legacy UV repeats (2 decimals)
                val face = FaceAppearance(
                    textureId = FaceAppearance.BLANK_ID,
                    color = floatArrayOf(1f, 1f, 1f, 1f),
                    repeatU = 2.75f,
                    repeatV = 0.50f,
                    glow = 0f,
                )
                val repUText = LocaleFormatters.formatDecimal(face.repeatU, decimals = 2)
                val repVText = LocaleFormatters.formatDecimal(face.repeatV, decimals = 2)
                val updatedFace = face.copy(
                    repeatU = LocaleFormatters.parseDecimalFloat(repUText) ?: face.repeatU,
                    repeatV = LocaleFormatters.parseDecimalFloat(repVText) ?: face.repeatV,
                )
                assertEquals(2.75f, updatedFace.repeatU, 0.001f)
                assertEquals(0.50f, updatedFace.repeatV, 0.001f)
            }
        } finally {
            Locale.setDefault(previous)
        }

        // Arabic-Indic digits with Arabic decimal separator and invalid fallback preservation
        assertEquals(3.25f, LocaleFormatters.parseDecimalFloat("٣٫٢٥") ?: 1f, 0.001f)
        assertEquals(-90.5f, LocaleFormatters.parseDecimalFloat("−٩٠٫٥") ?: 0f, 0.01f)
        assertEquals(1.5f, LocaleFormatters.parseDecimalFloat("1,2,3") ?: 1.5f, 0.001f)
    }
}
