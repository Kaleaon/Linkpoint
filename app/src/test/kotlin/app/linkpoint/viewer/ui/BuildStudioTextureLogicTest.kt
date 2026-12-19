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

    @Test
    fun pickerExcludesTrashFoldersTrashedItemsAndLinksToTrash() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000101")
        val texturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000102")
        val trashFolderId = UUID.fromString("00000000-0000-4000-8000-000000000103")
        val trashSubFolderId = UUID.fromString("00000000-0000-4000-8000-000000000104")

        val activeTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000101"),
            parentId = texturesFolderId,
            name = "Active Marble",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Clean stone",
            assetId = tex1,
        )
        val trashedTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000102"),
            parentId = trashFolderId,
            name = "Trashed Marble",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Old stone",
            assetId = tex2,
        )
        val nestedTrashedTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000103"),
            parentId = trashSubFolderId,
            name = "Nested Trashed Marble",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
            assetId = tex3,
        )
        val linkToTrash = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000104"),
            parentId = texturesFolderId,
            name = "Shortcut To Trashed Marble",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = trashedTex.id,
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Textures", 0, 1),
                trashFolderId to InventoryFolder(trashFolderId, rootId, "Trash", 14, 1),
                trashSubFolderId to InventoryFolder(trashSubFolderId, trashFolderId, "Deleted Set", -1, 1),
            ),
            items = mapOf(
                texturesFolderId to listOf(activeTex, linkToTrash),
                trashFolderId to listOf(trashedTex),
                trashSubFolderId to listOf(nestedTrashedTex),
            ),
            loaded = setOf(rootId, texturesFolderId, trashFolderId, trashSubFolderId),
        )

        // Browse at root must hide the Trash folder.
        val rootBrowse = BuildStudioTextureLogic.filterPickerEntries(
            state,
            rootId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "",
        )
        assertEquals(listOf(texturesFolderId), rootBrowse.folders.map { it.id })

        // Browse inside Trash must hide subfolders and trashed items.
        val trashBrowse = BuildStudioTextureLogic.filterPickerEntries(
            state,
            trashFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "",
        )
        assertTrue(trashBrowse.folders.isEmpty())
        assertTrue(trashBrowse.items.isEmpty())

        // Browse in Textures must exclude links whose target resides in Trash.
        val texBrowse = BuildStudioTextureLogic.filterPickerEntries(
            state,
            texturesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "",
        )
        assertEquals(listOf(activeTex), texBrowse.items)

        // Global search must exclude trashed items, nested trashed items, and links into Trash.
        val search = BuildStudioTextureLogic.filterPickerEntries(
            state,
            rootId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "marble",
        )
        assertTrue(search.isGlobalSearch)
        assertEquals(listOf(activeTex), search.items)

        // resolveAssetDisplayName must ignore trashed items and links to Trash.
        assertEquals("Active Marble", BuildStudioTextureLogic.resolveAssetDisplayName(state, tex1))
        assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(state, tex2))
        assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(state, tex3))
    }

    @Test
    fun pickerDefaultFolderAndSearchSeparateMyInventoryFromLibrary() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000201")
        val personalTexFolderId = UUID.fromString("00000000-0000-4000-8000-000000000202")
        val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000203")
        val libraryTexFolderId = UUID.fromString("00000000-0000-4000-8000-000000000204")
        val libraryOwnerId = UUID.fromString("ba2a564a-f0f1-4b82-9c61-b7520bfcd09f")

        val personalTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000201"),
            parentId = personalTexFolderId,
            name = "Personal Wood",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Oak grain",
            assetId = tex1,
        )
        val libraryTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000202"),
            parentId = libraryTexFolderId,
            name = "Library Wood",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Pine grain",
            assetId = tex2,
            ownerId = libraryOwnerId,
        )

        // Put Library Textures FIRST in the folders map to verify personal lookup never picks Library.
        val foldersWithLibFirst = linkedMapOf(
            libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
            libraryTexFolderId to InventoryFolder(libraryTexFolderId, libraryRootId, "Textures", 0, 1),
            rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
            personalTexFolderId to InventoryFolder(personalTexFolderId, rootId, "Textures", 0, 1),
        )
        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = foldersWithLibFirst,
            items = mapOf(
                personalTexFolderId to listOf(personalTex),
                libraryTexFolderId to listOf(libraryTex),
            ),
            loaded = setOf(rootId, personalTexFolderId, libraryRootId, libraryTexFolderId),
        )

        assertEquals(
            personalTexFolderId,
            BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_TEXTURE, useLibrary = false),
        )
        assertEquals(
            libraryTexFolderId,
            BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_TEXTURE, useLibrary = true),
        )
        assertEquals(
            libraryRootId,
            BuildStudioTextureLogic.defaultFolderIdForAssetType(state, InventoryActionLogic.ASSET_MATERIAL, useLibrary = true),
        )

        // Search inside My Inventory does not leak Library items, and vice versa.
        val personalSearch = BuildStudioTextureLogic.filterPickerEntries(
            state,
            personalTexFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "wood",
        )
        assertEquals(listOf(personalTex), personalSearch.items)

        val librarySearch = BuildStudioTextureLogic.filterPickerEntries(
            state,
            libraryRootId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "wood",
        )
        assertEquals(listOf(libraryTex), librarySearch.items)

        // Grids without a Library fall back to My Inventory even if useLibrary = true.
        val noLibraryState = InventoryState(
            rootId = rootId,
            libraryRootId = null,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                personalTexFolderId to InventoryFolder(personalTexFolderId, rootId, "Textures", 0, 1),
            ),
        )
        assertEquals(
            personalTexFolderId,
            BuildStudioTextureLogic.defaultFolderIdForAssetType(noLibraryState, InventoryActionLogic.ASSET_TEXTURE, useLibrary = true),
        )
    }

    @Test
    fun pickerResolvesLinkDisplayNamesInSearchAndLookupAndRejectsUnloadedLinks() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000301")
        val texturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000302")
        val favoritesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000303")

        val targetTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000301"),
            parentId = texturesFolderId,
            name = "Aurora Skybox",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Northern lights HDRI",
            assetId = tex1,
        )
        val linkToTarget = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000302"),
            parentId = favoritesFolderId,
            name = "Link Placeholder",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = targetTex.id,
        )
        val blankTargetTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000303"),
            parentId = texturesFolderId,
            name = "",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
            assetId = tex2,
        )
        val linkToBlankTarget = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000304"),
            parentId = favoritesFolderId,
            name = "Fallback Label",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "Fallback description",
            assetId = blankTargetTex.id,
        )
        val brokenLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000305"),
            parentId = favoritesFolderId,
            name = "Unloaded Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000305"),
        )

        // Put favoritesFolderId first so resolveAssetDisplayName encounters the link before the target.
        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesFolderId to InventoryFolder(texturesFolderId, rootId, "Textures", 0, 1),
                favoritesFolderId to InventoryFolder(favoritesFolderId, rootId, "Favorites", -1, 1),
            ),
            items = linkedMapOf(
                favoritesFolderId to listOf(linkToTarget, linkToBlankTarget, brokenLink),
                texturesFolderId to listOf(targetTex, blankTargetTex),
            ),
            loaded = setOf(rootId, texturesFolderId, favoritesFolderId),
        )

        assertEquals("Aurora Skybox", BuildStudioTextureLogic.resolvePickerDisplayName(state, linkToTarget))
        assertEquals("Fallback Label", BuildStudioTextureLogic.resolvePickerDisplayName(state, linkToBlankTarget))
        assertNull(BuildStudioTextureLogic.resolvePickerAssetId(state, brokenLink))
        assertEquals("Aurora Skybox", BuildStudioTextureLogic.resolveAssetDisplayName(state, tex1))

        // Searching by resolved target name and description matches the link.
        val byTargetName = BuildStudioTextureLogic.filterPickerEntries(
            state,
            favoritesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "aurora",
        )
        assertEquals(setOf(targetTex.id, linkToTarget.id), byTargetName.items.map { it.id }.toSet())

        val byTargetDesc = BuildStudioTextureLogic.filterPickerEntries(
            state,
            favoritesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "northern lights",
        )
        assertEquals(setOf(targetTex.id, linkToTarget.id), byTargetDesc.items.map { it.id }.toSet())

        // Fallback to link's own name/description when resolved target metadata is blank.
        val byFallback = BuildStudioTextureLogic.filterPickerEntries(
            state,
            favoritesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "fallback",
        )
        assertEquals(listOf(linkToBlankTarget), byFallback.items)

        // Broken/unloaded link must never appear in browse or search.
        val favBrowse = BuildStudioTextureLogic.filterPickerEntries(
            state,
            favoritesFolderId,
            InventoryActionLogic.ASSET_TEXTURE,
            query = "",
        )
        assertFalse(favBrowse.items.any { it.id == brokenLink.id })
    }

    @Test
    fun profileTexturePickerFiltersTrashResolvesLinksCollectsSubfoldersAndSeparatesLibrary() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000401")
        val personalTexId = UUID.fromString("00000000-0000-4000-8000-000000000402")
        val personalSubId = UUID.fromString("00000000-0000-4000-8000-000000000403")
        val personalDeepSubId = UUID.fromString("00000000-0000-4000-8000-000000000404")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000405")
        val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000406")
        val libraryTexId = UUID.fromString("00000000-0000-4000-8000-000000000407")
        val librarySubId = UUID.fromString("00000000-0000-4000-8000-000000000408")
        val libraryOwnerId = UUID.fromString("ba2a564a-f0f1-4b82-9c61-b7520bfcd09f")

        val portraitTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000401"),
            parentId = personalSubId,
            name = "Studio Portrait",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Warm rim light",
            assetId = tex1,
        )
        val linkedPortrait = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000402"),
            parentId = personalTexId,
            name = "Old Link Alias",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = portraitTex.id,
        )
        val trashedTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000403"),
            parentId = trashId,
            name = "Discarded Photo",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
            assetId = tex2,
        )
        val linkToTrash = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000404"),
            parentId = personalTexId,
            name = "Stale Trash Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = trashedTex.id,
        )
        val unloadedLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000405"),
            parentId = personalTexId,
            name = "Missing Target Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000405"),
        )
        val libraryTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000406"),
            parentId = libraryTexId,
            name = "Default Grid Backdrop",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "",
            assetId = tex3,
            ownerId = libraryOwnerId,
        )

        val state = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            libraryOwnerId = libraryOwnerId,
            folders = linkedMapOf(
                libraryRootId to InventoryFolder(libraryRootId, null, "Library", 8, 1),
                libraryTexId to InventoryFolder(libraryTexId, libraryRootId, "Textures", 0, 1),
                librarySubId to InventoryFolder(librarySubId, libraryTexId, "Landscapes", -1, 1),
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                personalTexId to InventoryFolder(personalTexId, rootId, "Textures", 0, 1),
                personalSubId to InventoryFolder(personalSubId, personalTexId, "Portraits", -1, 1),
                personalDeepSubId to InventoryFolder(personalDeepSubId, personalSubId, "2026", -1, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            ),
            items = mapOf(
                personalTexId to listOf(linkedPortrait, linkToTrash, unloadedLink),
                personalSubId to listOf(portraitTex),
                trashId to listOf(trashedTex),
                libraryTexId to listOf(libraryTex),
            ),
            loaded = setOf(rootId, personalTexId, trashId, libraryTexId),
        )

        // Personal root folder selection skips Library Textures even when Library appears first.
        assertEquals(personalTexId, selectProfileTexturesRootFolderId(state, useLibrary = false))
        assertEquals(libraryTexId, selectProfileTexturesRootFolderId(state, useLibrary = true))

        // Unloaded descendant collection gathers nested subfolders under personal Textures.
        assertEquals(
            listOf(personalSubId, personalDeepSubId),
            collectUnloadedProfileTextureFolderIds(state, useLibrary = false),
        )
        assertEquals(
            listOf(librarySubId),
            collectUnloadedProfileTextureFolderIds(state, useLibrary = true),
        )

        // My Inventory texture collection resolves AT_LINK, excludes Trash/links-to-Trash/unloaded links/Library.
        val personalEntries = collectProfilePickerTextures(state, query = "", useLibrary = false)
        assertEquals(2, personalEntries.size)
        assertEquals(setOf(portraitTex.id, linkedPortrait.id), personalEntries.map { it.item.id }.toSet())
        assertTrue(personalEntries.all { it.assetId == tex1 && it.displayName == "Studio Portrait" })

        // Searching by resolved target name matches both target and AT_LINK entry.
        val personalSearch = collectProfilePickerTextures(state, query = "studio portrait", useLibrary = false)
        assertEquals(2, personalSearch.size)

        // Library scope returns only Library textures.
        val libraryEntries = collectProfilePickerTextures(state, query = "", useLibrary = true)
        assertEquals(1, libraryEntries.size)
        assertEquals(libraryTex.id, libraryEntries.single().item.id)
        assertEquals(tex3, libraryEntries.single().assetId)
        assertEquals("Default Grid Backdrop", libraryEntries.single().displayName)
    }
}
