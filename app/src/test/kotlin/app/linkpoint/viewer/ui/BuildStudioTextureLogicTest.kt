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
import app.linkpoint.core.scene.MediaEntry
import app.linkpoint.core.scene.ObjectMediaPlayback
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.TextureSlot
import app.linkpoint.core.scene.TextureTransform
import app.linkpoint.core.scene.TextureTransformOverride
import app.linkpoint.core.scene.resolveEditorState
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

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
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_build_studio_all_faces_count, 6, 6),
            BuildStudioTextureLogic.formatTargetFaceLabel(-1, faceCount = 6),
        )
        assertEquals(
            UiText.PluralResource(app.linkpoint.viewer.R.plurals.world_build_studio_all_faces_count, 1, 1),
            BuildStudioTextureLogic.formatTargetFaceLabel(-1, faceCount = 1),
        )
        assertEquals(
            UiText.StringResource(app.linkpoint.viewer.R.string.world_build_studio_face_indexed, 3),
            BuildStudioTextureLogic.formatTargetFaceLabel(3, faceCount = 6),
        )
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
    fun defaultFolderIdForAssetTypeIgnoresLibraryFoldersAndFallsBackToPersonalRoot() {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
        val libRootId = UUID.fromString("00000000-0000-4000-8000-000000000100")
        val libTexturesId = UUID.fromString("00000000-0000-4000-8000-000000000101")
        val libMaterialsId = UUID.fromString("00000000-0000-4000-8000-000000000157")
        val personalTexturesId = UUID.fromString("00000000-0000-4000-8000-000000000201")

        // Library folders inserted first in LinkedHashMap.
        val withPersonal = InventoryState(
            rootId = rootId,
            libraryRootId = libRootId,
            folders = linkedMapOf(
                libRootId to InventoryFolder(libRootId, null, "Library", 8, 1),
                libTexturesId to InventoryFolder(libTexturesId, libRootId, "Library Textures", 0, 1),
                libMaterialsId to InventoryFolder(libMaterialsId, libRootId, "Library Materials", 57, 1),
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                personalTexturesId to InventoryFolder(personalTexturesId, rootId, "Textures", 0, 1),
            ),
        )

        // Selects personal Textures, never Library Textures.
        assertEquals(personalTexturesId, BuildStudioTextureLogic.defaultFolderIdForAssetType(withPersonal, 0))
        // Personal Materials omitted -> falls back to personal rootId, never Library Materials.
        assertEquals(rootId, BuildStudioTextureLogic.defaultFolderIdForAssetType(withPersonal, 57))
    }

    @Test
    fun legacySurfaceOptionEnumsMapOfficialSecondLifeWireValues() {
        assertEquals(LegacyMappingOption.DEFAULT, LegacyMappingOption.fromWireValue(FaceAppearance.TEX_GEN_DEFAULT))
        assertEquals(LegacyMappingOption.PLANAR, LegacyMappingOption.fromWireValue(FaceAppearance.TEX_GEN_PLANAR))
        assertNull(LegacyMappingOption.fromWireValue(0x04))

        assertEquals(LegacyShininessOption.NONE, LegacyShininessOption.fromWireValue(0))
        assertEquals(LegacyShininessOption.LOW, LegacyShininessOption.fromWireValue(1))
        assertEquals(LegacyShininessOption.MEDIUM, LegacyShininessOption.fromWireValue(2))
        assertEquals(LegacyShininessOption.HIGH, LegacyShininessOption.fromWireValue(3))

        assertEquals(18, LegacyBumpinessOption.entries.size)
        for (option in LegacyBumpinessOption.entries) {
            assertEquals(option, LegacyBumpinessOption.fromWireValue(option.wireValue))
        }
        assertEquals(LegacyBumpinessOption.NONE, LegacyBumpinessOption.fromWireValue(0))
        assertEquals(LegacyBumpinessOption.BRIGHTNESS, LegacyBumpinessOption.fromWireValue(1))
        assertEquals(LegacyBumpinessOption.DARKNESS, LegacyBumpinessOption.fromWireValue(2))
        assertEquals(LegacyBumpinessOption.BRICKS, LegacyBumpinessOption.fromWireValue(5))
        assertEquals(LegacyBumpinessOption.WEAVE, LegacyBumpinessOption.fromWireValue(17))
        assertNull(LegacyBumpinessOption.fromWireValue(25))
    }

    @Test
    fun copyAndPasteFaceParametersTransfersLegacyFieldsAndPreservesTargetMediaAndMaterialId() {
        val sourceColor = floatArrayOf(0.85f, 0.45f, 0.25f, 0.90f)
        val sourceFace = FaceAppearance(
            textureId = tex1,
            color = sourceColor,
            repeatU = 3.5f,
            repeatV = 2.0f,
            glow = 0.4f,
            offsetU = 0.25f,
            offsetV = -0.35f,
            rotation = BuildStudioTextureLogic.degreesToRadians(45f),
            fullbright = true,
            materialId = materialId,
            bumpiness = LegacyBumpinessOption.BRICKS.wireValue,
            shininess = LegacyShininessOption.HIGH.wireValue,
            texGen = LegacyMappingOption.PLANAR.wireValue,
            hasMedia = false,
            mediaReservedFlags = 0x10,
        )
        val clipboard = BuildStudioTextureLogic.copyFaceParameters(sourceFace)
        // Mutating the original color array must not affect the clipboard snapshot
        sourceColor[0] = 0.0f
        assertEquals(0.85f, clipboard.color[0], 0.0001f)

        val targetMaterial = UUID.fromString("bbbbbbbb-cccc-dddd-eeee-ffffffffffff")
        val targetFace = FaceAppearance(
            textureId = tex2,
            color = floatArrayOf(0.1f, 0.1f, 0.1f, 0.5f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            offsetU = 0f,
            offsetV = 0f,
            rotation = 0f,
            fullbright = false,
            materialId = targetMaterial,
            bumpiness = LegacyBumpinessOption.NONE.wireValue,
            shininess = LegacyShininessOption.NONE.wireValue,
            texGen = LegacyMappingOption.DEFAULT.wireValue,
            hasMedia = true,
            mediaReservedFlags = 0xC0,
        )

        val pasted = BuildStudioTextureLogic.pasteFaceParameters(targetFace, clipboard)
        assertEquals(tex1, pasted.textureId)
        assertArrayEquals(floatArrayOf(0.85f, 0.45f, 0.25f, 0.90f), pasted.color, 0.0001f)
        assertEquals(3.5f, pasted.repeatU, 0.0001f)
        assertEquals(2.0f, pasted.repeatV, 0.0001f)
        assertEquals(0.25f, pasted.offsetU, 0.0001f)
        assertEquals(-0.35f, pasted.offsetV, 0.0001f)
        assertEquals(BuildStudioTextureLogic.degreesToRadians(45f), pasted.rotation, 0.0001f)
        assertEquals(0.4f, pasted.glow, 0.0001f)
        assertTrue(pasted.fullbright)
        assertEquals(LegacyBumpinessOption.BRICKS.wireValue, pasted.bumpiness)
        assertEquals(LegacyShininessOption.HIGH.wireValue, pasted.shininess)
        assertEquals(LegacyMappingOption.PLANAR.wireValue, pasted.texGen)
        // Target Shared Media, reserved media flags, and legacy materialId MUST be preserved
        assertTrue(pasted.hasMedia)
        assertEquals(0xC0, pasted.mediaReservedFlags)
        assertEquals(targetMaterial, pasted.materialId)
    }

    @Test
    fun pasteAndApplyOnAllFacesPreservesPerFaceMediaReservedBitsAndMaterialIds() {
        val defaultMat = UUID.fromString("10101010-2020-3030-4040-505050505050")
        val face2Mat = UUID.fromString("60606060-7070-8080-9090-a0a0a0a0a0a0")
        val defFace = FaceAppearance(
            textureId = tex1,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 1f,
            repeatV = 1f,
            glow = 0f,
            materialId = defaultMat,
            bumpiness = LegacyBumpinessOption.WOODGRAIN.wireValue,
            shininess = LegacyShininessOption.LOW.wireValue,
            texGen = LegacyMappingOption.PLANAR.wireValue,
            hasMedia = false,
            mediaReservedFlags = 0x20,
        )
        val face2WithMedia = defFace.copy(
            textureId = tex2,
            materialId = face2Mat,
            hasMedia = true,
            mediaReservedFlags = 0x88,
        )
        val face3PlainOverride = defFace.copy(textureId = tex3)
        val entry = TextureEntry(defFace, mapOf(2 to face2WithMedia, 3 to face3PlainOverride))

        val copiedSource = FaceAppearance(
            textureId = tex4,
            color = floatArrayOf(0.5f, 0.7f, 0.9f, 1f),
            repeatU = 2f,
            repeatV = 4f,
            glow = 0.25f,
            offsetU = 0.1f,
            offsetV = -0.1f,
            rotation = BuildStudioTextureLogic.degreesToRadians(30f),
            fullbright = true,
            bumpiness = LegacyBumpinessOption.STUCCO.wireValue,
            shininess = LegacyShininessOption.MEDIUM.wireValue,
            texGen = LegacyMappingOption.PLANAR.wireValue,
            hasMedia = false,
        )
        val clipboard = BuildStudioTextureLogic.copyFaceParameters(copiedSource)

        // Paste to All Faces (-1) and round-trip through wire serialization
        val pastedAll = BuildStudioTextureLogic.pasteFaceParametersToEntry(entry, faceIdx = -1, clipboard = clipboard)
        val roundTripped = TextureEntry.parse(pastedAll.serialize())!!

        assertEquals(tex4, roundTripped.default.textureId)
        assertEquals(LegacyBumpinessOption.STUCCO.wireValue, roundTripped.default.bumpiness)
        assertEquals(LegacyShininessOption.MEDIUM.wireValue, roundTripped.default.shininess)
        assertEquals(LegacyMappingOption.PLANAR.wireValue, roundTripped.default.texGen)
        assertFalse(roundTripped.default.hasMedia)
        assertEquals(0x20, roundTripped.default.mediaReservedFlags)
        assertEquals(defaultMat, roundTripped.default.materialId)

        // Face 2 keeps its Shared Media, reserved bits, and materialId while receiving pasted appearance
        val afterFace2 = roundTripped.face(2)
        assertEquals(tex4, afterFace2.textureId)
        assertEquals(LegacyBumpinessOption.STUCCO.wireValue, afterFace2.bumpiness)
        assertEquals(LegacyShininessOption.MEDIUM.wireValue, afterFace2.shininess)
        assertEquals(LegacyMappingOption.PLANAR.wireValue, afterFace2.texGen)
        assertTrue(afterFace2.hasMedia)
        assertEquals(0x88, afterFace2.mediaReservedFlags)
        assertEquals(face2Mat, afterFace2.materialId)

        // Face 3 had no distinct media/materialId so it collapses cleanly into default
        assertFalse(3 in roundTripped.explicitFaces)
        assertEquals(tex4, roundTripped.face(3).textureId)

        // Applying a single-face tint edit on Face 2 preserves all other faces and Face 2's flags
        val editedFace2 = afterFace2.copy(color = floatArrayOf(0.2f, 0.3f, 0.4f, 1f), glow = 0.6f)
        val appliedSingle = BuildStudioTextureLogic.applyLegacyFaceToEntry(roundTripped, faceIdx = 2, updatedFace = editedFace2)
        val reparsedSingle = TextureEntry.parse(appliedSingle.serialize())!!
        assertEquals(0.2f, reparsedSingle.face(2).color[0], 0.01f)
        assertEquals(0.6f, reparsedSingle.face(2).glow, 0.01f)
        assertTrue(reparsedSingle.face(2).hasMedia)
        assertEquals(0x88, reparsedSingle.face(2).mediaReservedFlags)
        assertEquals(LegacyMappingOption.PLANAR.wireValue, reparsedSingle.face(2).texGen)
        assertEquals(LegacyShininessOption.MEDIUM.wireValue, reparsedSingle.face(2).shininess)
        assertEquals(LegacyBumpinessOption.STUCCO.wireValue, reparsedSingle.face(2).bumpiness)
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

    @Test
    fun filterPickerEntriesOffMainThreadAndDisplayNameMapMatchSyncParity() = runBlocking {
        val rootId = UUID.fromString("00000000-0000-4000-8000-000000000501")
        val texturesId = UUID.fromString("00000000-0000-4000-8000-000000000502")
        val favoritesId = UUID.fromString("00000000-0000-4000-8000-000000000503")
        val trashId = UUID.fromString("00000000-0000-4000-8000-000000000504")

        val zebraTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000501"),
            parentId = texturesId,
            name = "Zebra Marble",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Polished stone",
            assetId = tex1,
        )
        val alphaTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000502"),
            parentId = texturesId,
            name = "alpha stone",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Matte finish",
            assetId = tex2,
        )
        val linkToAlpha = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000503"),
            parentId = favoritesId,
            name = "ZZZ Old Alias",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "Link description",
            assetId = alphaTex.id,
        )
        val trashedTex = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000504"),
            parentId = trashId,
            name = "Trashed Stone",
            assetType = InventoryActionLogic.ASSET_TEXTURE,
            invType = 0,
            description = "Deleted",
            assetId = tex3,
        )
        val linkToTrashed = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000505"),
            parentId = favoritesId,
            name = "Stale Trash Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = trashedTex.id,
        )
        val brokenLink = InventoryItem(
            id = UUID.fromString("10000000-0000-4000-8000-000000000506"),
            parentId = favoritesId,
            name = "Broken Link",
            assetType = InventoryActionLogic.ASSET_LINK,
            invType = 0,
            description = "",
            assetId = UUID.fromString("99999999-0000-4000-8000-000000000506"),
        )

        val state = InventoryState(
            rootId = rootId,
            folders = mapOf(
                rootId to InventoryFolder(rootId, null, "My Inventory", 8, 1),
                texturesId to InventoryFolder(texturesId, rootId, "Textures", 0, 1),
                favoritesId to InventoryFolder(favoritesId, rootId, "Favorites", -1, 1),
                trashId to InventoryFolder(trashId, rootId, "Trash", 14, 1),
            ),
            items = linkedMapOf(
                favoritesId to listOf(linkToAlpha, linkToTrashed, brokenLink),
                texturesId to listOf(zebraTex, alphaTex),
                trashId to listOf(trashedTex),
            ),
            loaded = setOf(rootId, texturesId, favoritesId, trashId),
        )

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread {
                workerThread.set(Thread.currentThread().name)
                runnable.run()
            }.apply { name = "picker-offload-test-worker" }
        }
        try {
            val dispatcher = executor.asCoroutineDispatcher()

            val syncSearch = BuildStudioTextureLogic.filterPickerEntries(
                state = state,
                currentFolderId = texturesId,
                assetType = InventoryActionLogic.ASSET_TEXTURE,
                query = "STONE",
            )
            val asyncSearch = BuildStudioTextureLogic.filterPickerEntriesOffMainThread(
                state = state,
                currentFolderId = texturesId,
                assetType = InventoryActionLogic.ASSET_TEXTURE,
                query = "STONE",
                dispatcher = dispatcher,
            )
            assertEquals(syncSearch, asyncSearch)
            assertTrue(asyncSearch.isGlobalSearch)
            assertEquals(listOf(linkToAlpha.id, alphaTex.id, zebraTex.id), asyncSearch.items.map { it.id })
            assertNotEquals(callerThread, workerThread.get())

            val syncBrowse = BuildStudioTextureLogic.filterPickerEntries(
                state = state,
                currentFolderId = texturesId,
                assetType = InventoryActionLogic.ASSET_TEXTURE,
                query = "",
            )
            val asyncBrowse = BuildStudioTextureLogic.filterPickerEntriesOffMainThread(
                state = state,
                currentFolderId = texturesId,
                assetType = InventoryActionLogic.ASSET_TEXTURE,
                query = "",
                dispatcher = dispatcher,
            )
            assertEquals(syncBrowse, asyncBrowse)
            assertEquals(listOf(alphaTex.id, zebraTex.id), asyncBrowse.items.map { it.id })

            val syncMap = BuildStudioTextureLogic.buildAssetDisplayNameMap(state)
            val asyncMap = BuildStudioTextureLogic.buildAssetDisplayNameMapOffMainThread(state, dispatcher = dispatcher)
            assertEquals(syncMap, asyncMap)
            assertEquals(
                BuildStudioTextureLogic.resolveAssetDisplayName(state, tex1),
                BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, tex1),
            )
            assertEquals(
                "alpha stone",
                BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, tex2),
            )
            assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, tex3))
            assertEquals(
                "Blank Texture",
                BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, FaceAppearance.BLANK_ID),
            )
            assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, Llsd.NIL_UUID))
            assertNull(BuildStudioTextureLogic.resolveAssetDisplayName(asyncMap, null))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun mediaUrlValidationAcceptsHttpAndHttpsWithHostAndRejectsInvalidUrls() {
        assertTrue(BuildStudioTextureLogic.isValidMediaUrl("https://shop.example.org/catalog"))
        assertTrue(BuildStudioTextureLogic.isValidMediaUrl("http://192.168.1.10:8080/board?id=1"))
        assertTrue(BuildStudioTextureLogic.isValidMediaUrl("  https://example.org  "))

        assertFalse(BuildStudioTextureLogic.isValidMediaUrl(""))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("   "))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("shop.example.org/catalog"))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("ftp://example.org/file"))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("javascript:alert(1)"))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("https://"))
        assertFalse(BuildStudioTextureLogic.isValidMediaUrl("https://example.org/has space"))
    }

    @Test
    fun mediaPixelBoundsValidationEnforcesZeroTo2048() {
        assertTrue(BuildStudioTextureLogic.validateMediaPixelSize("0", "0").isValid)
        assertTrue(BuildStudioTextureLogic.validateMediaPixelSize("1024", "512").isValid)
        assertTrue(BuildStudioTextureLogic.validateMediaPixelSize("2048", "2048").isValid)

        assertFalse(BuildStudioTextureLogic.validateMediaPixelSize("-1", "512").isValid)
        assertFalse(BuildStudioTextureLogic.validateMediaPixelSize("1024", "2049").isValid)
        assertFalse(BuildStudioTextureLogic.validateMediaPixelSize("2049", "2048").isValid)
        assertFalse(BuildStudioTextureLogic.validateMediaPixelSize("", "512").isValid)
        assertFalse(BuildStudioTextureLogic.validateMediaPixelSize("abc", "512").isValid)
    }

    @Test
    fun mediaPermissionBitmaskToggleUpdatesIndividualBitsCleanly() {
        var mask = ObjectMediaPlayback.PERM_ALL
        assertEquals(0x07, mask)
        mask = BuildStudioTextureLogic.togglePermissionBit(mask, ObjectMediaPlayback.PERM_ANYONE)
        assertEquals(ObjectMediaPlayback.PERM_OWNER or ObjectMediaPlayback.PERM_GROUP, mask)
        mask = BuildStudioTextureLogic.togglePermissionBit(mask, ObjectMediaPlayback.PERM_GROUP)
        assertEquals(ObjectMediaPlayback.PERM_OWNER, mask)
        mask = BuildStudioTextureLogic.togglePermissionBit(mask, ObjectMediaPlayback.PERM_OWNER)
        assertEquals(0, mask)
        mask = BuildStudioTextureLogic.togglePermissionBit(mask, ObjectMediaPlayback.PERM_GROUP)
        assertEquals(ObjectMediaPlayback.PERM_GROUP, mask)
    }

    @Test
    fun mediaUvAlignmentComputesPowerOfTwoRepeatsAndOffsetsAndPreservesUntouchedFaces() {
        val exactPot = BuildStudioTextureLogic.computeMediaUvAlignment(1024, 512)
        assertEquals(1f, exactPot.repeatU, 1e-5f)
        assertEquals(1f, exactPot.repeatV, 1e-5f)
        assertEquals(0f, exactPot.offsetU, 1e-5f)
        assertEquals(0f, exactPot.offsetV, 1e-5f)

        val hd = BuildStudioTextureLogic.computeMediaUvAlignment(1280, 720)
        assertEquals(1280f / 2048f, hd.repeatU, 1e-5f)
        assertEquals(720f / 1024f, hd.repeatV, 1e-5f)
        assertEquals(-(1f - (1280f / 2048f)) / 2f, hd.offsetU, 1e-5f)
        assertEquals(-(1f - (720f / 1024f)) / 2f, hd.offsetV, 1e-5f)

        val autoSize = BuildStudioTextureLogic.computeMediaUvAlignment(0, 0)
        assertEquals(1f, autoSize.repeatU, 1e-5f)
        assertEquals(1f, autoSize.repeatV, 1e-5f)

        val defaultFace = FaceAppearance(
            textureId = tex1,
            color = floatArrayOf(1f, 1f, 1f, 1f),
            repeatU = 2f,
            repeatV = 3f,
            glow = 0.1f,
            hasMedia = false,
        )
        val face0 = defaultFace.copy(textureId = tex2, hasMedia = true)
        val te = TextureEntry(defaultFace, mapOf(0 to face0))

        val aligned = BuildStudioTextureLogic.applyMediaUvAlignmentToEntry(te, faceIdx = 0, alignment = hd)
        assertEquals(hd.repeatU, aligned.face(0).repeatU, 1e-5f)
        assertEquals(hd.repeatV, aligned.face(0).repeatV, 1e-5f)
        assertEquals(hd.offsetU, aligned.face(0).offsetU, 1e-5f)
        assertEquals(hd.offsetV, aligned.face(0).offsetV, 1e-5f)
        assertTrue(aligned.face(0).hasMedia)
        assertEquals(tex2, aligned.face(0).textureId)
        // Untouched face 1 retains its original repeats and hasMedia=false
        assertEquals(2f, aligned.face(1).repeatU, 1e-5f)
        assertEquals(3f, aligned.face(1).repeatV, 1e-5f)
        assertFalse(aligned.face(1).hasMedia)
    }

    @Test
    fun mediaInspectionAndAuthoringGuardsHandleSingleAndAllFaces() {
        val entry1 = MediaEntry(homeUrl = "https://example.org/f1", widthPx = 1024, heightPx = 512)
        val entries = listOf(null, entry1, null)
        assertNull(BuildStudioTextureLogic.resolveInspectionMediaEntry(0, entries, faceCount = 6))
        assertEquals(entry1, BuildStudioTextureLogic.resolveInspectionMediaEntry(1, entries, faceCount = 6))
        assertEquals(entry1, BuildStudioTextureLogic.resolveInspectionMediaEntry(-1, entries, faceCount = 6))

        assertTrue(BuildStudioTextureLogic.hasObjectMediaCapability(mapOf("ObjectMedia" to "https://sim/cap")))
        assertFalse(BuildStudioTextureLogic.hasObjectMediaCapability(emptyMap()))
        assertTrue(
            BuildStudioTextureLogic.canAuthorMedia(
                isConnected = true,
                canModifyObject = true,
                hasObjectMediaCap = true,
                inFlight = false,
            ),
        )
        assertFalse(
            BuildStudioTextureLogic.canAuthorMedia(
                isConnected = false,
                canModifyObject = true,
                hasObjectMediaCap = true,
                inFlight = false,
            ),
        )
        assertFalse(
            BuildStudioTextureLogic.canAuthorMedia(
                isConnected = true,
                canModifyObject = false,
                hasObjectMediaCap = true,
                inFlight = false,
            ),
        )
        assertFalse(
            BuildStudioTextureLogic.canAuthorMedia(
                isConnected = true,
                canModifyObject = true,
                hasObjectMediaCap = false,
                inFlight = false,
            ),
        )
    }
}
