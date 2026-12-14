package app.linkpoint.viewer.ui

import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.AvatarTextureSlots
import app.linkpoint.core.scene.FaceAppearance
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.TextureEntry
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import app.linkpoint.core.scene.parseOverridePayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class BodyShapeStudioTest {

    private fun readAppSource(relativePath: String): String {
        val direct = File(relativePath)
        val file = if (direct.exists()) direct else File("app/$relativePath")
        assertTrue("Expected source file to exist: ${file.path}", file.exists())
        return file.readText()
    }

    @Test
    fun editorStateHydratesWhenAppearanceArrivesAndPreservesUnsavedEdits() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555555")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }

        // Starts unhydrated when AvatarAppearance has not arrived yet.
        var state = BodyShapeEditorState.initial(null)
        assertFalse("Must start unhydrated when appearance is null", state.hydrated)
        assertFalse("Must not allow revert before hydration", state.canRevert)

        // Arrival of authoritative AvatarAppearance hydrates params and captures baseline snapshot.
        val serverParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 190.toByte()
            it[VisualParams.IDX_TORSO_LENGTH] = 160.toByte()
        }
        state = state.onAppearanceUpdate(
            AvatarAppearanceState(
                avatarId = avatarId,
                visualParams = serverParams,
                revision = 1L,
            ),
        )
        assertTrue("Must hydrate once non-empty visualParams arrive", state.hydrated)
        assertFalse("Freshly hydrated state must not be dirty", state.dirty)
        assertFalse("Freshly hydrated state must not enable Revert yet", state.canRevert)
        assertEquals(190.toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertEquals(160.toByte(), state.params[VisualParams.IDX_TORSO_LENGTH])

        // Clean state refreshes if an external rebake arrives before the user touches a slider.
        val rebakedParams = serverParams.copyOf().also { it[VisualParams.IDX_HEIGHT] = 205.toByte() }
        state = state.onAppearanceUpdate(
            AvatarAppearanceState(
                avatarId = avatarId,
                visualParams = rebakedParams,
                revision = 2L,
            ),
        )
        assertEquals(205.toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertEquals(205.toByte(), state.baselineParams!![VisualParams.IDX_HEIGHT])

        // Once the user edits a slider, subsequent appearance updates must NOT clobber unsaved edits.
        state = state.onSliderChanged(heightSpec, 0.15f)
        assertTrue(state.dirty)
        assertTrue(state.canRevert)
        val editedHeightByte = state.params[VisualParams.IDX_HEIGHT]
        state = state.onAppearanceUpdate(
            AvatarAppearanceState(
                avatarId = avatarId,
                visualParams = serverParams,
                revision = 3L,
            ),
        )
        assertEquals("Unsaved user edit must survive external appearance update", editedHeightByte, state.params[VisualParams.IDX_HEIGHT])

        // Reset Neutral changes params to neutral defaults while keeping baseline so Revert still works.
        state = state.onResetNeutral()
        assertEquals(VisualParams.defaultParams()[VisualParams.IDX_HEIGHT], state.params[VisualParams.IDX_HEIGHT])
        assertTrue("Revert must remain available after Reset Neutral", state.canRevert)

        // Revert restores the pre-edit baseline snapshot (205), not neutral defaults.
        state = state.onRevert()
        assertFalse(state.dirty)
        assertFalse(state.canRevert)
        assertEquals(205.toByte(), state.params[VisualParams.IDX_HEIGHT])
        assertEquals(160.toByte(), state.params[VisualParams.IDX_TORSO_LENGTH])

        // Edit + Sync to Grid advances the baseline to the synced values.
        state = state.onSliderChanged(torsoSpec, 0.90f)
        assertTrue(state.canRevert)
        val syncedTorsoByte = state.params[VisualParams.IDX_TORSO_LENGTH]
        state = state.onSyncedToGrid()
        assertFalse(state.dirty)
        assertFalse(state.canRevert)
        assertNotNull(state.baselineParams)
        assertEquals(syncedTorsoByte, state.baselineParams!![VisualParams.IDX_TORSO_LENGTH])
    }

    @Test
    fun filterShapeSlidersMatchesByLabelAndCategoryCaseInsensitively() {
        val allGrouped = filterShapeSliders(VisualParams.EDITABLE_SLIDERS, "")
        assertEquals(VisualParams.EDITABLE_SLIDERS.size, allGrouped.values.sumOf { it.size })

        val torsoMatches = filterShapeSliders(VisualParams.EDITABLE_SLIDERS, "torso")
        assertTrue("Category/label match must include Torso Length", torsoMatches.values.flatten().any { it.paramIndex == VisualParams.IDX_TORSO_LENGTH })
        assertTrue("Category match must include Shoulder Width in Torso", torsoMatches.values.flatten().any { it.paramIndex == VisualParams.IDX_SHOULDER_WIDTH })

        val heightMatches = filterShapeSliders(VisualParams.EDITABLE_SLIDERS, "  HEIGHT ")
        assertTrue(heightMatches.values.flatten().any { it.paramIndex == VisualParams.IDX_HEIGHT })
        val hoverMatches = filterShapeSliders(VisualParams.EDITABLE_SLIDERS, "  HOVER ")
        assertTrue(hoverMatches.values.flatten().any { it.paramIndex == VisualParams.IDX_HOVER })

        val emptyMatches = filterShapeSliders(VisualParams.EDITABLE_SLIDERS, "zzzz-nonexistent")
        assertTrue(emptyMatches.isEmpty())
    }

    @Test
    fun uiContractsPreserveTestTagsUseBodyAttachmentsAndWireLivePreviewSheet() {
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val bomDialogsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitBomDialogs.kt")
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")

        assertTrue("Must keep shape_reset_defaults testTag", studioSrc.contains("\"shape_reset_defaults\""))
        assertTrue("Must keep shape_sync_grid testTag", studioSrc.contains("\"shape_sync_grid\""))
        assertTrue("Must keep shape_slider_<id> testTag", studioSrc.contains("\"shape_slider_\${spec.id}\""))
        assertTrue("Must expose shape_revert testTag", studioSrc.contains("\"shape_revert\""))
        assertTrue("Must expose shape_slider_search testTag", studioSrc.contains("\"shape_slider_search\""))
        assertTrue("Must preserve shape_category_row testTag", studioSrc.contains("\"shape_category_row\""))
        assertTrue("Must preserve shape_cat_chip_<category> testTag", studioSrc.contains("\"shape_cat_chip_\$category\""))
        assertTrue("Search field must wire worldTextInputFocus", studioSrc.contains(".worldTextInputFocus(host.worldInput)"))
        assertTrue("Sync button must be gated on editorState.hydrated", studioSrc.contains("enabled = editorState.hydrated"))

        assertTrue(
            "OutfitsAppearanceScreen must expose 48dp Live 3D Preview launcher to BODY_SHAPE",
            outfitsSrc.contains("shape_open_live_preview") && outfitsSrc.contains("worldTool = \"BODY_SHAPE\""),
        )
        assertFalse("OutfitsAppearanceScreen must remove BodyShapeSlidersTab", outfitsSrc.contains("BodyShapeSlidersTab"))
        assertFalse("OutfitsAppearanceScreen must remove BodyShapeStudioTab", outfitsSrc.contains("BodyShapeStudioTab"))
        assertTrue("BomWearablesStatusCard must use SceneStore.bodyAttachmentsOf", bomDialogsSrc.contains("bodyAttachmentsOf(me.localId)"))
        assertFalse("BomWearablesStatusCard must not scan snapshot().filter { it.parentId == me.localId }", bomDialogsSrc.contains("snapshot().filter { it.parentId == me.localId }"))

        assertTrue("WorldScreen must register ActiveWorldTool.BODY_SHAPE", worldSrc.contains("BODY_SHAPE"))
        assertTrue("WorldScreen must host BodyShapeStudioSheet", worldSrc.contains("BodyShapeStudioSheet("))
        assertTrue("WorldScreen tools menu must expose world_body_shape_chip", worldSrc.contains("\"world_body_shape_chip\""))

        // Unified state, load-failure protection, reactive BoM, and per-item take-off contracts
        assertTrue("BodyShapeStudio must expose shape_sync_retry_button", studioSrc.contains("\"shape_sync_retry_button\""))
        assertTrue("BodyShapeStudio must observe appearanceSyncState", studioSrc.contains("appearanceSyncState"))
        assertTrue("OutfitsAppearanceScreen must expose appearance_load_error_banner", outfitsSrc.contains("\"appearance_load_error_banner\""))
        assertTrue("OutfitsAppearanceScreen must expose appearance_load_retry_button", outfitsSrc.contains("\"appearance_load_retry_button\""))
        assertFalse(
            "AppearanceEditorTab must never synthesize LLWearable.createDefault on load failure",
            outfitsSrc.contains("LLWearable.createDefault"),
        )
        assertTrue("BomWearablesStatusCard must observe structuralRevision", bomDialogsSrc.contains("structuralRevision"))
        assertTrue("BomWearablesStatusCard must pass baseColorResolver to hiddenClassicSlots", bomDialogsSrc.contains("baseColorResolver"))
        assertTrue("BomWearablesStatusCard must call takeOffWearableItemResult", bomDialogsSrc.contains("takeOffWearableItemResult"))
        assertTrue("OutfitsAppearanceScreen must call takeOffWearableItemResult", outfitsSrc.contains("takeOffWearableItemResult"))
    }

    @Test
    fun syncLifecycleClearsDirtyOnlyOnSucceededAndPreservesDirtyOnFailure() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555556")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(
                avatarId = avatarId,
                visualParams = VisualParams.defaultParams(),
                revision = 1L,
            ),
        )
        state = state.onSliderChanged(heightSpec, 0.85f)
        val editedByte = state.params[VisualParams.IDX_HEIGHT]
        assertTrue(state.dirty)

        // Start sync -> pending, still dirty.
        state = state.onSyncStarted()
        assertTrue(state.syncPending)
        assertTrue(state.dirty)

        // Uploading / Baking -> still dirty and pending.
        state = state.onSyncStateChanged(AppearanceSyncState.Uploading())
        assertTrue(state.dirty)
        assertTrue(state.syncPending)
        state = state.onSyncStateChanged(AppearanceSyncState.Baking())
        assertTrue(state.dirty)
        assertTrue(state.syncPending)

        // Failure -> no longer pending, but edits remain dirty and unsaved.
        state = state.onSyncStateChanged(AppearanceSyncState.Failed("Bake timed out"))
        assertFalse(state.syncPending)
        assertTrue("Failed sync must preserve dirty state", state.dirty)
        assertEquals(editedByte, state.params[VisualParams.IDX_HEIGHT])

        // Retry -> Succeeded clears dirty and advances baseline.
        state = state.onSyncStarted()
        state = state.onSyncStateChanged(AppearanceSyncState.Succeeded())
        assertFalse(state.syncPending)
        assertFalse("Succeeded sync must clear dirty state", state.dirty)
        assertEquals(editedByte, state.baselineParams!![VisualParams.IDX_HEIGHT])
    }

    @Test
    fun wearableLoadStateBlocksInPlaceSaveOnLoadingAndFailureAndTracksPerSlotDirty() {
        val skinWearable = LLWearable.createDefault(WearableType.SKIN, "Test Skin")
        var state = BodyShapeEditorState.initial(null)

        state = state.onWearableLoading(WearableType.SKIN)
        assertTrue(state.loadStateFor(WearableType.SKIN) is WearableLoadState.Loading)
        assertFalse(
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = state.loadStateFor(WearableType.SKIN),
                isSlotDirty = true,
                canModify = true,
                hasRequiredCap = true,
                saving = false,
                syncActive = false,
            ),
        )

        state = state.onWearableLoadFailed(WearableType.SKIN, "Asset timeout")
        assertTrue(state.loadStateFor(WearableType.SKIN) is WearableLoadState.LoadFailed)
        assertFalse(
            "LoadFailed must block in-place save to prevent clobbering worn asset",
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = state.loadStateFor(WearableType.SKIN),
                isSlotDirty = true,
                canModify = true,
                hasRequiredCap = true,
                saving = false,
                syncActive = false,
            ),
        )

        state = state.onWearableLoaded(WearableType.SKIN, skinWearable)
        assertTrue(state.loadStateFor(WearableType.SKIN) is WearableLoadState.Loaded)
        assertFalse(state.isSlotDirty(WearableType.SKIN))

        val editedSkin = skinWearable.withParameter(108, 0.7f)
        state = state.onWearableEdited(WearableType.SKIN, editedSkin, editedSkin.applyToVisualParams(state.params))
        assertTrue(state.isSlotDirty(WearableType.SKIN))
        assertTrue(
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = state.loadStateFor(WearableType.SKIN),
                isSlotDirty = state.isSlotDirty(WearableType.SKIN),
                canModify = true,
                hasRequiredCap = true,
                saving = false,
                syncActive = false,
            ),
        )

        state = state.onWearableSaved(WearableType.SKIN, editedSkin)
        assertFalse(state.isSlotDirty(WearableType.SKIN))
    }

    @Test
    fun multiLayerEditorStateIsolatesDraftsLoadStatesAndDirtyFlagsPerLayer() {
        val layer1Id = UUID.fromString("11111111-1111-4111-8111-111111111101")
        val layer2Id = UUID.fromString("11111111-1111-4111-8111-111111111102")
        val copiedLayer1Id = UUID.fromString("11111111-1111-4111-8111-111111111199")
        val tex1 = UUID.fromString("22222222-2222-4222-8222-222222222201")
        val tex2 = UUID.fromString("22222222-2222-4222-8222-222222222202")

        val layer1 = LLWearable.createDefault(WearableType.TATTOO, "Base Rose Ink")
        val layer2 = LLWearable.createDefault(WearableType.TATTOO, "Sleeve Tribal")

        var state = BodyShapeEditorState.initial(null)
        state = state.onWearableLoading(WearableType.TATTOO, layer1Id)
        assertTrue(state.loadStateFor(WearableType.TATTOO, layer1Id) is WearableLoadState.Loading)
        assertEquals(null, state.loadStateFor(WearableType.TATTOO, layer2Id))

        state = state.onWearableLoaded(WearableType.TATTOO, layer1, layer1Id)
        state = state.onWearableLoaded(WearableType.TATTOO, layer2, layer2Id)
        assertEquals("Base Rose Ink", state.activeWearableFor(WearableType.TATTOO, layer1Id)?.name)
        assertEquals("Sleeve Tribal", state.activeWearableFor(WearableType.TATTOO, layer2Id)?.name)

        // Editing layer 1 marks only layer 1 dirty; layer 2 stays clean and untouched.
        val editedLayer1 = layer1.withTexture(AvatarTextureSlots.UPPER_TATTOO, tex1)
        state = state.onWearableEdited(WearableType.TATTOO, editedLayer1, state.params, layer1Id)
        assertTrue(state.isSlotDirty(WearableType.TATTOO, layer1Id))
        assertFalse(state.isSlotDirty(WearableType.TATTOO, layer2Id))
        assertTrue(state.hasDirtyLayerInSlot(WearableType.TATTOO))
        assertEquals(tex1, state.activeWearableFor(WearableType.TATTOO, layer1Id)?.textures?.get(AvatarTextureSlots.UPPER_TATTOO))
        assertEquals(null, state.activeWearableFor(WearableType.TATTOO, layer2Id)?.textures?.get(AvatarTextureSlots.UPPER_TATTOO))

        // Editing and then discarding layer 2 preserves layer 1's unsaved draft.
        val editedLayer2 = layer2.withTexture(AvatarTextureSlots.UPPER_TATTOO, tex2)
        state = state.onWearableEdited(WearableType.TATTOO, editedLayer2, state.params, layer2Id)
        assertTrue(state.isSlotDirty(WearableType.TATTOO, layer2Id))
        state = state.onWearableDiscarded(WearableType.TATTOO, layer2Id)
        assertFalse(state.isSlotDirty(WearableType.TATTOO, layer2Id))
        assertTrue("Discarding layer 2 must preserve layer 1 dirty flag", state.isSlotDirty(WearableType.TATTOO, layer1Id))
        assertEquals(tex1, state.activeWearableFor(WearableType.TATTOO, layer1Id)?.textures?.get(AvatarTextureSlots.UPPER_TATTOO))

        // Saving layer 1 as copy transitions saved/loaded state to copiedLayer1Id and clears dirty.
        val savedCopy = editedLayer1.copy(name = "Base Rose Ink (Copy)")
        state = state.onWearableSaved(WearableType.TATTOO, savedCopy, itemId = layer1Id, newItemId = copiedLayer1Id)
        assertFalse(state.isSlotDirty(WearableType.TATTOO, layer1Id))
        assertFalse(state.isSlotDirty(WearableType.TATTOO, copiedLayer1Id))
        assertFalse(state.hasDirtyLayerInSlot(WearableType.TATTOO))
        assertEquals("Base Rose Ink (Copy)", state.activeWearableFor(WearableType.TATTOO, copiedLayer1Id)?.name)
        assertEquals("Sleeve Tribal", state.activeWearableFor(WearableType.TATTOO, layer2Id)?.name)
    }

    @Test
    fun visibleSlidersUpdatesWhenSwitchingSlotsAndFiltersByAvatarSex() {
        val skinSliders =
            BodyShapeEditorLogic.visibleSliders(
                slot = WearableType.SKIN,
                selectedCategory = "Body",
                query = "",
                isMale = false,
            )
        val femaleBodySliders =
            BodyShapeEditorLogic.visibleSliders(
                slot = WearableType.SHAPE,
                selectedCategory = "Body",
                query = "",
                isMale = false,
            )
        val maleTorsoSliders =
            BodyShapeEditorLogic.visibleSliders(
                slot = WearableType.SHAPE,
                selectedCategory = "Torso",
                query = "",
                isMale = true,
            )
        val femaleTorsoSliders =
            BodyShapeEditorLogic.visibleSliders(
                slot = WearableType.SHAPE,
                selectedCategory = "Torso",
                query = "",
                isMale = false,
            )

        assertTrue("Switching back to Shape must return Body sliders", femaleBodySliders.any { it.paramIndex == VisualParams.IDX_HEIGHT })
        assertFalse("Skin sliders must not leak into Shape Body list", skinSliders.any { it.paramIndex == VisualParams.IDX_HEIGHT })
        assertTrue("Female Torso sliders include Breast Size (105)", femaleTorsoSliders.any { it.id == 105 })
        assertFalse("Male Torso sliders exclude Breast Size (105)", maleTorsoSliders.any { it.id == 105 })
        assertTrue("Male Torso sliders include Pectorals (678)", maleTorsoSliders.any { it.id == 678 })
        assertFalse("Female Torso sliders exclude Pectorals (678)", femaleTorsoSliders.any { it.id == 678 })
    }

    @Test
    fun resolveBomHiddenClassicSlotsDetectsClassicPbrMaterialAndOverrideBomTextures() {
        val pbrMaterialId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeee0001")
        val scene = SceneStore()
        val white = floatArrayOf(1f, 1f, 1f, 1f)
        val headAttachment =
            SimObject(
                localId = 501L,
                fullId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeee0002"),
                parentId = 1L,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                textures =
                TextureEntry(
                    default = FaceAppearance(AvatarTextureSlots.BOM_HEAD, white, 1f, 1f, 0f),
                    faces = emptyMap(),
                ),
            )
        val pbrBodyAttachment =
            SimObject(
                localId = 502L,
                fullId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeee0003"),
                parentId = 1L,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
                materialIds = listOf(pbrMaterialId),
            )
        val overrideAttachment =
            SimObject(
                localId = 503L,
                fullId = UUID.fromString("aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeee0004"),
                parentId = 1L,
                pcode = PCode.PRIM,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(1f, 1f, 1f),
            )
        scene.applyOverride(
            parseOverridePayload(
                "{'id':i503,'te':[i0],'od':[{'tex':[u${AvatarTextureSlots.BOM_LOWER}]}]}".toByteArray(Charsets.UTF_8),
            ),
        )

        val hidden =
            resolveBomHiddenClassicSlots(
                attachments = listOf(headAttachment, pbrBodyAttachment, overrideAttachment),
                scene = scene,
                peekBaseColorMaterial = { id -> if (id == pbrMaterialId) AvatarTextureSlots.BOM_UPPER else null },
            )

        assertTrue("Classic TextureEntry BoM HEAD must be detected", AvatarTextureSlots.HEAD_BAKED in hidden)
        assertTrue("glTF GltfMaterial BASE_COLOR BoM UPPER must be detected", AvatarTextureSlots.UPPER_BAKED in hidden)
        assertTrue("glTF MaterialOverride BASE_COLOR BoM LOWER must be detected", AvatarTextureSlots.LOWER_BAKED in hidden)
    }

    @Test
    fun syncGatingDisablesWhenDisconnectedUnhydratedOrInProgress() {
        assertFalse(canSyncBodyShapeToGrid(hydrated = false, isConnected = true, syncState = AppearanceSyncState.Idle))
        assertFalse(canSyncBodyShapeToGrid(hydrated = true, isConnected = false, syncState = AppearanceSyncState.Idle))
        assertFalse(canSyncBodyShapeToGrid(hydrated = true, isConnected = true, syncState = AppearanceSyncState.Uploading()))
        assertFalse(canSyncBodyShapeToGrid(hydrated = true, isConnected = true, syncState = AppearanceSyncState.Baking()))
        assertTrue(canSyncBodyShapeToGrid(hydrated = true, isConnected = true, syncState = AppearanceSyncState.Idle))
        assertTrue(canSyncBodyShapeToGrid(hydrated = true, isConnected = true, syncState = AppearanceSyncState.Succeeded()))
        assertTrue(canSyncBodyShapeToGrid(hydrated = true, isConnected = true, syncState = AppearanceSyncState.Failed("Bake failed")))
    }

    @Test
    fun bodyShapeStudioWiresSyncStateUndoSnackbarAnd48dpTouchTargets() {
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val buyLandSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BuyLandModal.kt")

        // Real appearanceSyncState & connection state wiring (no optimistic syncedMessage).
        assertTrue("BodyShapeStudio must collect appearanceSyncState", studioSrc.contains("host.session.appearanceSyncState.collectAsState()"))
        assertTrue("BodyShapeStudio must collect session state", studioSrc.contains("host.session.state.collectAsState()"))
        assertTrue("BodyShapeStudio must render Succeeded banner", studioSrc.contains("AppearanceSyncState.Succeeded") && studioSrc.contains("shape_sync_success_banner"))
        assertTrue("BodyShapeStudio must render Failed banner with Retry", studioSrc.contains("AppearanceSyncState.Failed") && studioSrc.contains("shape_sync_retry_button"))
        assertFalse("BodyShapeStudio must not use optimistic syncedMessage", studioSrc.contains("syncedMessage"))

        // 5-second Undo snackbar on Reset Neutral restoring previous state & scene preview.
        assertTrue("BodyShapeStudio must wrap Reset Neutral with showUndoSnackbar", studioSrc.contains("showUndoSnackbar("))
        assertTrue(
            "BodyShapeStudio must restore previousState on Undo",
            studioSrc.contains("host.appearanceDraft.restoreStateSnapshot(previousState)") &&
                studioSrc.contains("applyParamsToScene(previousState.params)"),
        )

        // 48dp minimum touch targets (no 40.dp / 44.dp sub-48dp chips/buttons).
        val sub48MinHeight = Regex("""minHeight\s*=\s*4[0-7]\.dp""")
        assertFalse("BodyShapeStudio must not have sub-48dp minHeight", sub48MinHeight.containsMatchIn(studioSrc))
        assertFalse("OutfitsAppearanceScreen must not have sub-48dp minHeight", sub48MinHeight.containsMatchIn(outfitsSrc))
        assertFalse("BuyLandModal must not have sub-48dp minHeight", sub48MinHeight.containsMatchIn(buyLandSrc))
    }

    @Test
    fun discardResetNeutralAndUndoPreserveActiveGridHoverHeightInSceneStore() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val initialParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 180.toByte() }
        scene.applyAvatarAppearance(
            avatarId = selfId,
            textureEntryBytes = ByteArray(0),
            visualParams = initialParams,
            appearanceVersion = 1,
            cofVersion = 1,
            hoverHeight = Vec3(0f, 0f, 0.25f),
        )
        scene.setAvatarHoverHeight(selfId, 0.25f)

        // User edits Height slider while +0.25m Grid Hover Offset is active.
        val editedParams = VisualParams.writeSlider(initialParams, heightSpec, 0.90f)
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = editedParams,
            activeGridHoverZ = 0.25f,
            editedSpec = heightSpec,
        )
        assertEquals(0.25f, scene.avatarAppearance(selfId)!!.hoverHeight.z, 1e-4f)

        // Reset Neutral (editedSpec = null, neutral params) must preserve active +0.25m Grid Hover Offset.
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = VisualParams.defaultParams(),
            activeGridHoverZ = 0.25f,
            editedSpec = null,
        )
        assertEquals(
            "Reset Neutral must preserve active AgentPreferences hover offset",
            0.25f,
            scene.avatarAppearance(selfId)!!.hoverHeight.z,
            1e-4f,
        )

        // Undo (editedSpec = null, previous params) must preserve active +0.25m Grid Hover Offset.
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = editedParams,
            activeGridHoverZ = 0.25f,
            editedSpec = null,
        )
        assertEquals(
            "Undo must preserve active AgentPreferences hover offset",
            0.25f,
            scene.avatarAppearance(selfId)!!.hoverHeight.z,
            1e-4f,
        )

        // Discard (editedSpec = null, baseline params) must preserve active +0.25m Grid Hover Offset.
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = initialParams,
            activeGridHoverZ = 0.25f,
            editedSpec = null,
        )
        assertEquals(
            "Discard must preserve active AgentPreferences hover offset",
            0.25f,
            scene.avatarAppearance(selfId)!!.hoverHeight.z,
            1e-4f,
        )
    }

    @Test
    fun multiSlotSaveAndDiscardIsolatePerWearableParameters() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555563")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val skinParamIdx = skinSpec.paramIndex

        val serverParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 120.toByte()
            it[skinParamIdx] = 90.toByte()
        }
        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape")
            .withSliderNormalized(heightSpec, 120f / 255f)
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin")
            .withSliderNormalized(skinSpec, 90f / 255f)

        var state = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L),
        )
        state = state.onWearableLoaded(WearableType.SHAPE, baseShape)
        state = state.onWearableLoaded(WearableType.SKIN, baseSkin)
        val originalSkinByte = state.baselineParams!![skinParamIdx]

        // Edit both Shape and Skin.
        val editedShape = baseShape.withSliderNormalized(heightSpec, 0.90f)
        val afterShapeParams = VisualParams.writeSlider(state.params, heightSpec, 0.90f)
        state = state.onWearableEdited(WearableType.SHAPE, editedShape, afterShapeParams)
        val savedHeightByte = state.params[VisualParams.IDX_HEIGHT]

        val editedSkin = baseSkin.withSliderNormalized(skinSpec, 0.95f)
        val afterSkinParams = VisualParams.writeSlider(state.params, skinSpec, 0.95f)
        state = state.onWearableEdited(WearableType.SKIN, editedSkin, afterSkinParams)
        val editedSkinByte = state.params[skinParamIdx]

        assertEquals(setOf(WearableType.SHAPE to null, WearableType.SKIN to null), state.dirtySlots)

        // Save Shape -> updates only Shape bytes in baselineParams and keeps Skin dirty.
        state = state.onWearableSaved(WearableType.SHAPE, editedShape)
        assertEquals(setOf(WearableType.SKIN to null), state.dirtySlots)
        assertTrue("Skin must remain dirty after saving Shape", state.hasAnyDirty)
        assertEquals(savedHeightByte, state.baselineParams!![VisualParams.IDX_HEIGHT])
        assertEquals(
            "Saving Shape must NOT copy unsaved Skin bytes into baselineParams",
            originalSkinByte,
            state.baselineParams[skinParamIdx],
        )
        assertEquals(
            "Saving Shape must preserve unsaved Skin live preview bytes",
            editedSkinByte,
            state.params[skinParamIdx],
        )

        // Discard Skin -> restores only Skin bytes and preserves the saved Shape.
        state = state.onWearableDiscarded(WearableType.SKIN)
        assertTrue("Discarding last dirty slot must clear dirtySlots", state.dirtySlots.isEmpty())
        assertFalse("Discarding last dirty slot must clear hasAnyDirty", state.hasAnyDirty)
        assertEquals(
            "Discarding Skin must restore Skin bytes to baseline",
            originalSkinByte,
            state.params[skinParamIdx],
        )
        assertEquals(
            "Discarding Skin must preserve saved Shape bytes",
            savedHeightByte,
            state.params[VisualParams.IDX_HEIGHT],
        )
    }

    @Test
    fun hoverHeightUiControlsSupportFullTwoMeterRangeAndAuthoritativeSync() {
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val worldSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/WorldScreen.kt")
        val hostSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")
        val prefsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/data/Prefs.kt")
        val stringsSrc = readAppSource("src/main/res/values/strings.xml")

        // OutfitsAppearanceScreen: Grid Hover Offset card (-2.00m..+2.00m), +/-0.01m steppers, Wearable Shape Hover label.
        assertTrue("strings.xml must define Grid Hover Offset title", stringsSrc.contains(">Grid Hover Offset<"))
        assertTrue("strings.xml must define Wearable Shape Hover label", stringsSrc.contains(">Wearable Shape Hover<"))
        assertTrue("OutfitsAppearanceScreen must use -2.0f..2.0f hover slider range", outfitsSrc.contains("valueRange = -2.0f..2.0f"))
        assertTrue("OutfitsAppearanceScreen must expose shape_hover_minus stepper", outfitsSrc.contains("\"shape_hover_minus\""))
        assertTrue("OutfitsAppearanceScreen must expose shape_hover_plus stepper", outfitsSrc.contains("\"shape_hover_plus\""))
        assertTrue("OutfitsAppearanceScreen must differentiate PARAM_ID_HOVER", outfitsSrc.contains("VisualParams.PARAM_ID_HOVER"))

        // WorldScreen: widened -2.0f..2.0f hover slider range.
        assertTrue("WorldScreen must use -2.0f..2.0f hover slider range", worldSrc.contains("valueRange = -2.0f..2.0f"))
        assertFalse("WorldScreen must not clamp hover slider to -0.5f..0.5f", worldSrc.contains("localHoverHeight.coerceIn(-0.5f, 0.5f)"))

        // Prefs & ViewerHost: -2.0f..2.0f clamp, skip near-zero connect override, sync authoritative self hover height.
        assertTrue("Prefs must clamp avatarHoverHeight to -2.0f..2.0f", prefsSrc.contains("coerceIn(-2.0f, 2.0f)"))
        assertTrue("ViewerHost must skip setLocalHoverHeight on connect when savedHover is near zero", hostSrc.contains("if (kotlin.math.abs(savedHover) > 0.005f)"))
        assertTrue("ViewerHost must collect session.authoritativeSelfHoverHeight", hostSrc.contains("session.authoritativeSelfHoverHeight.collect"))
    }

    @Test
    fun saveAsNewAndFailedBakeContractsAreWired() {
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")

        assertTrue("BodyShapeStudio must expose shape_error_save_as_new", studioSrc.contains("\"shape_error_save_as_new\""))
        assertTrue("BodyShapeStudio must wire SaveShapeAsDialog", studioSrc.contains("SaveShapeAsDialog("))
        assertTrue("BodyShapeStudio must check requiresSaveAsNew", studioSrc.contains("requiresSaveAsNew"))

        assertTrue(
            "OutfitsAppearanceScreen must check AppearanceSyncState.Failed after wearable saves",
            outfitsSrc.contains("host.session.appearanceSyncState.value") &&
                outfitsSrc.contains("is AppearanceSyncState.Failed"),
        )
    }

    @Test
    fun sharedAppearanceDraftControllerPersistsAcrossScreensAndSyncsDirtyFlagOnTransitions() {
        val selfA = UUID.fromString("11111111-2222-3333-4444-555555555501")
        val selfB = UUID.fromString("11111111-2222-3333-4444-555555555502")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val dirtyTransitions = mutableListOf<Boolean>()
        val controller = AppearanceDraftController(setSessionEditingDirty = { dirtyTransitions += it })

        val baselineA = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 200.toByte() }
        val appearanceA = AvatarAppearanceState(avatarId = selfA, visualParams = baselineA, revision = 1L)
        controller.bindSelfId(selfA, appearanceA)
        assertTrue(controller.state.value.hydrated)
        assertFalse(controller.state.value.hasAnyDirty)
        assertTrue("Hydrating clean appearance must not emit dirty transitions", dirtyTransitions.isEmpty())

        // 1. Edit in AppearanceEditorTab -> Live 3D Preview -> Revert restores baseline and clears dirty.
        val editedParams = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.2f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = editedParams)
        assertTrue(controller.state.value.hasAnyDirty)
        assertTrue(controller.state.value.isSlotDirty(WearableType.SHAPE))
        assertEquals(listOf(true), dirtyTransitions)

        // Repeated edits while already dirty must not emit duplicate dirty transitions.
        val editedAgain = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.1f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = editedAgain)
        assertEquals(listOf(true), dirtyTransitions)

        // Switching to Live 3D Preview binds the same selfId and sees the unsaved edit + original baseline.
        controller.bindSelfId(selfA, appearanceA)
        assertTrue(controller.state.value.canRevert)
        assertEquals(editedAgain[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
        assertEquals(200.toByte(), controller.state.value.baselineParams!![VisualParams.IDX_HEIGHT])

        val reverted = controller.onRevert()
        assertEquals(200.toByte(), reverted.params[VisualParams.IDX_HEIGHT])
        assertFalse(reverted.hasAnyDirty)
        assertFalse(reverted.isSlotDirty(WearableType.SHAPE))
        assertEquals(listOf(true, false), dirtyTransitions)

        // 2. Edit in AppearanceEditorTab -> Live 3D Preview -> Sync to Grid (Failed preserves dirty, Succeeded clears dirty).
        val syncEdited = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.85f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = syncEdited)
        assertEquals(listOf(true, false, true), dirtyTransitions)

        controller.onSyncStarted()
        controller.onSyncStateChanged(AppearanceSyncState.Failed("Bake timed out"))
        assertTrue("Failed sync must preserve dirty state", controller.state.value.hasAnyDirty)
        assertEquals(listOf(true, false, true), dirtyTransitions)

        controller.onSyncStarted()
        controller.onSyncStateChanged(AppearanceSyncState.Succeeded("Saved"))
        assertFalse("Succeeded sync must clear dirty state", controller.state.value.hasAnyDirty)
        assertFalse(controller.state.value.isSlotDirty(WearableType.SHAPE))
        assertEquals(syncEdited[VisualParams.IDX_HEIGHT], controller.state.value.baselineParams!![VisualParams.IDX_HEIGHT])
        assertEquals(listOf(true, false, true, false), dirtyTransitions)

        // 3. Edit -> navigate away & return to AppearanceEditorTab -> Discard stays enabled and restores baseline.
        val beforeDiscard = controller.state.value.baselineParams!![VisualParams.IDX_HEIGHT]
        val discardEdit = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.3f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = discardEdit)
        controller.bindSelfId(selfA, appearanceA)
        assertTrue("Returning to AppearanceEditorTab must keep Discard enabled", controller.state.value.isSlotDirty(WearableType.SHAPE))
        val discarded = controller.onWearableDiscarded(WearableType.SHAPE)
        assertEquals(beforeDiscard, discarded.params[VisualParams.IDX_HEIGHT])
        assertFalse(discarded.hasAnyDirty)
        assertEquals(listOf(true, false, true, false, true, false), dirtyTransitions)

        // 4. selfId change and explicit reset both clear dirty state and draft edits.
        val dirtyForSwitch = controller.onSliderChanged(heightSpec, 0.95f)
        assertTrue(dirtyForSwitch.hasAnyDirty)
        assertTrue(dirtyForSwitch.isSlotDirty(WearableType.SHAPE))
        val baselineB = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 95.toByte() }
        controller.bindSelfId(selfB, AvatarAppearanceState(avatarId = selfB, visualParams = baselineB, revision = 1L))
        assertFalse("Changing selfId must clear dirty state", controller.state.value.hasAnyDirty)
        assertEquals(95.toByte(), controller.state.value.params[VisualParams.IDX_HEIGHT])

        val _ = controller.onSliderChanged(heightSpec, 0.5f)
        assertTrue(controller.state.value.hasAnyDirty)
        controller.reset(selfId = null, appearance = null)
        assertFalse("Disconnect reset must clear dirty state", controller.state.value.hasAnyDirty)
        assertFalse(controller.state.value.hydrated)
        assertEquals(listOf(true, false, true, false, true, false, true, false, true, false), dirtyTransitions)
    }

    @Test
    fun sharedAppearanceDraftContractRemovesLocalStateAndDisposableEffectLeak() {
        val studioSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/BodyShapeStudio.kt")
        val outfitsSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ui/OutfitsAppearanceScreen.kt")
        val hostSrc = readAppSource("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt")

        assertTrue("ViewerHost must own shared AppearanceDraftController", hostSrc.contains("val appearanceDraft = AppearanceDraftController("))
        assertTrue("AppearanceEditorTab must use host.appearanceDraft", outfitsSrc.contains("host.appearanceDraft.state.collectAsState()"))
        assertFalse("AppearanceEditorTab must not own local BodyShapeEditorState", outfitsSrc.contains("BodyShapeEditorState.initial("))
        assertFalse("AppearanceEditorTab must remove DisposableEffect cleanup leak", outfitsSrc.contains("DisposableEffect(host.session)"))
        assertFalse("AppearanceEditorTab must not call setAppearanceEditingDirty directly", outfitsSrc.contains("setAppearanceEditingDirty("))
        assertTrue("BodyShapeStudioContent must use host.appearanceDraft", studioSrc.contains("host.appearanceDraft.state.collectAsState()"))
        assertFalse("BodyShapeStudioContent must not own local BodyShapeEditorState", studioSrc.contains("BodyShapeEditorState.initial("))
    }
}
