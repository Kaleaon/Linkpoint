package app.linkpoint.viewer.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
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
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class BodyShapeStudioTest {

    @get:Rule
    val composeRule = createComposeRule()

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
    fun appearanceDraftControllerSyncsDirtySlotsPerWearableAndReconcilesSessionDivergence() {
        val selfA = UUID.fromString("11111111-2222-3333-4444-555555555511")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        var sessionSlots: Set<WearableType> = emptySet()
        val reportedSlots = mutableListOf<Set<WearableType>>()
        val controller = AppearanceDraftController(
            setSessionDirtySlots = { slots ->
                sessionSlots = slots
                reportedSlots += slots
            },
            getSessionDirtySlots = { sessionSlots },
        )

        val baseline = VisualParams.defaultParams()
        controller.bindSelfId(selfA, AvatarAppearanceState(avatarId = selfA, visualParams = baseline, revision = 1L))
        assertTrue("Clean hydration must not push dirty slot updates", reportedSlots.isEmpty())

        // 1. Editing SHAPE then SKIN must push {SHAPE} then {SHAPE, SKIN} without boolean suppression.
        val shapeEdited = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.8f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = shapeEdited)
        val skinEdited = VisualParams.writeSlider(controller.state.value.params, skinSpec, 0.7f)
        controller.onWearableEdited(WearableType.SKIN, nextWearable = null, nextParams = skinEdited)
        assertEquals(
            listOf(setOf(WearableType.SHAPE), setOf(WearableType.SHAPE, WearableType.SKIN)),
            reportedSlots,
        )

        // 2. Saving SKIN pushes {SHAPE} while SHAPE remains dirty.
        controller.onWearableSaved(WearableType.SKIN, savedWearable = null)
        assertEquals(setOf(WearableType.SHAPE), sessionSlots)
        assertEquals(
            listOf(
                setOf(WearableType.SHAPE),
                setOf(WearableType.SHAPE, WearableType.SKIN),
                setOf(WearableType.SHAPE),
            ),
            reportedSlots,
        )

        // 3. If session state diverges externally, the next commit reconciles by re-pushing the dirty slot set.
        sessionSlots = emptySet()
        val shapeEditedAgain = VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.9f)
        controller.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = shapeEditedAgain)
        assertEquals(setOf(WearableType.SHAPE), sessionSlots)
        assertEquals(4, reportedSlots.size)

        // 4. Saving the last remaining dirty wearable pushes emptySet().
        controller.onWearableSaved(WearableType.SHAPE, savedWearable = null)
        assertTrue(sessionSlots.isEmpty())
        assertFalse(controller.state.value.hasAnyDirty)
        assertEquals(emptySet<WearableType>(), reportedSlots.last())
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

    @Test
    fun canEditWearableSlidersRequiresLoadedActiveWearableAndIdleSync() {
        val wearable = LLWearable.createDefault(WearableType.SHAPE, "Test Shape")
        val loaded = WearableLoadState.Loaded(wearable)

        assertFalse(
            "Null loadState must disable wearable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = null,
                hasActiveWearable = true,
                saving = false,
                syncActive = false,
            ),
        )
        assertFalse(
            "Loading state must disable wearable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = WearableLoadState.Loading,
                hasActiveWearable = true,
                saving = false,
                syncActive = false,
            ),
        )
        assertFalse(
            "LoadFailed state must disable wearable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = WearableLoadState.LoadFailed("timeout"),
                hasActiveWearable = true,
                saving = false,
                syncActive = false,
            ),
        )
        assertFalse(
            "Loaded state without active wearable must disable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = loaded,
                hasActiveWearable = false,
                saving = false,
                syncActive = false,
            ),
        )
        assertFalse(
            "Active save must disable wearable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = loaded,
                hasActiveWearable = true,
                saving = true,
                syncActive = false,
            ),
        )
        assertFalse(
            "Active sync must disable wearable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = loaded,
                hasActiveWearable = true,
                saving = false,
                syncActive = true,
            ),
        )
        assertTrue(
            "Loaded state with active wearable and idle save/sync must enable sliders",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = loaded,
                hasActiveWearable = true,
                saving = false,
                syncActive = false,
            ),
        )
    }

    @Test
    fun onWearableEditedIgnoresNullWearableDuringLoadingAndLoadFailed() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555570")
        val itemId = UUID.fromString("11111111-2222-3333-4444-555555555571")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 150.toByte() }
        val editedParams = VisualParams.writeSlider(baseParams, heightSpec, 0.90f)

        val hydrated =
            BodyShapeEditorState.initial(
                AvatarAppearanceState(avatarId = avatarId, visualParams = baseParams, revision = 1L),
            )

        // Loading + null wearable -> ignored.
        val loadingState = hydrated.onWearableLoading(WearableType.SHAPE, itemId)
        val afterLoadingEdit = loadingState.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = editedParams, itemId = itemId)
        assertEquals("Null-wearable edit during Loading must leave state unchanged", loadingState, afterLoadingEdit)
        assertFalse(afterLoadingEdit.isSlotDirty(WearableType.SHAPE, itemId))
        assertEquals(150.toByte(), afterLoadingEdit.params[VisualParams.IDX_HEIGHT])

        // LoadFailed + null wearable -> ignored.
        val failedState = loadingState.onWearableLoadFailed(WearableType.SHAPE, "Asset fetch failed", itemId)
        val afterFailedEdit = failedState.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = editedParams, itemId = itemId)
        assertEquals("Null-wearable edit during LoadFailed must leave state unchanged", failedState, afterFailedEdit)
        assertFalse(afterFailedEdit.isSlotDirty(WearableType.SHAPE, itemId))
        assertEquals(150.toByte(), afterFailedEdit.params[VisualParams.IDX_HEIGHT])

        // Null loadState (hydrated shape-only edit) + null wearable -> still allowed.
        val afterUnloadedShapeEdit = hydrated.onWearableEdited(WearableType.SHAPE, nextWearable = null, nextParams = editedParams)
        assertTrue(afterUnloadedShapeEdit.isSlotDirty(WearableType.SHAPE))
        assertEquals(editedParams[VisualParams.IDX_HEIGHT], afterUnloadedShapeEdit.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun onWearableLoadedRebasesDirtySlotOntoDraftWearablesWhenMissingDraft() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555572")
        val itemId = UUID.fromString("11111111-2222-3333-4444-555555555573")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }
        val serverParams =
            VisualParams.defaultParams().also {
                it[VisualParams.IDX_HEIGHT] = 128.toByte()
                it[VisualParams.IDX_TORSO_LENGTH] = 128.toByte()
            }
        val serverWearable =
            LLWearable.createDefault(WearableType.SHAPE, "Server Shape")
                .withSliderNormalized(heightSpec, 128f / 255f)
                .withSliderNormalized(torsoSpec, 128f / 255f)

        // Simulate loading started in AppearanceEditorTab, then user edits Height in BodyShapeStudio
        // (creating a dirty slot without a draftWearables entry) before the fetch completes.
        var state =
            BodyShapeEditorState.initial(
                AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L),
            )
        state = state.onWearableLoading(WearableType.SHAPE, itemId)
        state = state.onSliderChanged(heightSpec, 0.90f)
        assertTrue(state.isSlotDirty(WearableType.SHAPE, itemId))
        assertEquals(null, state.draftWearables[WearableType.SHAPE to itemId])

        // When the wearable finishes loading, draftWearables[key] must be populated by rebasing params
        // onto the loaded wearable instead of falling back to unedited savedWearables.
        state = state.onWearableLoaded(WearableType.SHAPE, serverWearable, itemId)
        val rebasedDraft = state.draftWearables[WearableType.SHAPE to itemId]
        assertNotNull("onWearableLoaded must populate draftWearables when dirty slot lacks a draft", rebasedDraft)
        assertEquals(
            "Active wearable must reflect the edited Height rather than unedited server wearable",
            VisualParams.readSlider(state.params, heightSpec),
            state.activeWearableFor(WearableType.SHAPE, itemId)!!.readSliderNormalized(heightSpec),
            1e-3f,
        )
        assertEquals(
            "savedWearables must retain the unedited server wearable for Discard",
            128f / 255f,
            state.savedWearables[WearableType.SHAPE to itemId]!!.readSliderNormalized(heightSpec),
            1e-3f,
        )

        // Subsequent load when draftWearables already exists must preserve the existing draft.
        val existingDraft = rebasedDraft!!.withSliderNormalized(torsoSpec, 0.15f)
        state = state.onWearableEdited(WearableType.SHAPE, existingDraft, VisualParams.writeSlider(state.params, torsoSpec, 0.15f), itemId)
        state = state.onWearableLoaded(WearableType.SHAPE, serverWearable, itemId)
        assertEquals(
            "Existing draftWearables entry must be preserved on reload",
            0.15f,
            state.activeWearableFor(WearableType.SHAPE, itemId)!!.readSliderNormalized(torsoSpec),
            1e-3f,
        )
    }

    @Test
    fun composeInlineNumericEntryCommitsValueOnImeDoneAndTogglesWorldInputFocus() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 100.toByte() }
        val selfId = host.session.selfId
        host.appearanceDraft.reset(
            selfId = selfId,
            appearance = AvatarAppearanceState(
                avatarId = selfId ?: UUID.randomUUID(),
                visualParams = baseline,
                revision = 1L,
            ),
        )

        var showStudio by mutableStateOf(true)
        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                if (showStudio) {
                    BodyShapeStudioContent(host = host)
                }
            }
        }
        composeRule.waitForIdle()
        assertFalse("worldInput.textInputFocused must start false", host.worldInput.textInputFocused)

        // Tap value chip for Height -> inline numeric field appears and focuses.
        val valueChipTag = "shape_value_chip_${heightSpec.id}"
        val _ = composeRule.onNodeWithTag("shape_studio_list").performScrollToNode(hasTestTag(valueChipTag))
        val valueChip = composeRule.onNodeWithTag(valueChipTag)
        val _ = valueChip.assertHeightIsAtLeast(48.dp)
        val _ = valueChip.assertWidthIsAtLeast(48.dp)
        val _ = valueChip.performClick()
        composeRule.waitForIdle()

        val numericField = composeRule.onNodeWithTag("shape_numeric_input_${heightSpec.id}")
        val _ = numericField.assertIsDisplayed()
        val _ = numericField.assertHeightIsAtLeast(48.dp)
        assertTrue(
            "Focusing inline numeric field must set worldInput.textInputFocused = true",
            host.worldInput.textInputFocused,
        )

        // Enter 75 and commit with IME Done -> params updates and focus clears.
        numericField.performTextReplacement("75")
        numericField.performImeAction()
        composeRule.waitForIdle()

        val expectedByte = (0.75f * 255f).roundToInt().toByte()
        assertEquals(expectedByte, host.appearanceDraft.state.value.params[VisualParams.IDX_HEIGHT])
        assertFalse(
            "Dismissing inline numeric field on IME Done must clear worldInput.textInputFocused",
            host.worldInput.textInputFocused,
        )

        // Re-open inline numeric field, then dispose the whole composable -> focus clears on dispose.
        val _ = composeRule.onNodeWithTag("shape_value_chip_${heightSpec.id}").performClick()
        composeRule.waitForIdle()
        assertTrue(host.worldInput.textInputFocused)

        composeRule.runOnUiThread {
            showStudio = false
        }
        composeRule.waitForIdle()
        assertFalse(
            "Disposing focused inline numeric field must clear worldInput.textInputFocused",
            host.worldInput.textInputFocused,
        )
    }

    @Test
    fun onWearableLoadedPromotesUnkeyedDirtySlotAndRebasesStudioEdits() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555574")
        val itemId = UUID.fromString("11111111-2222-3333-4444-555555555575")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val serverParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 128.toByte() }
        val serverWearable =
            LLWearable.createDefault(WearableType.SHAPE, "Server Shape")
                .withSliderNormalized(heightSpec, 128f / 255f)

        // User opens BodyShapeStudio BEFORE opening AppearanceEditorTab, so onSliderChanged runs
        // before onWearableLoading/onWearableLoaded and marks the unkeyed (SHAPE to null) slot dirty.
        var state =
            BodyShapeEditorState.initial(
                AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L),
            )
        state = state.onSliderChanged(heightSpec, 0.90f)
        assertTrue(state.isSlotDirty(WearableType.SHAPE, null))
        assertEquals(setOf(WearableType.SHAPE to null), state.dirtySlots)

        // User then opens AppearanceEditorTab, which fetches the keyed worn wearable.
        state = state.onWearableLoading(WearableType.SHAPE, itemId)
        state = state.onWearableLoaded(WearableType.SHAPE, serverWearable, itemId)

        assertTrue(
            "Unkeyed dirty slot must be promoted to keyed (SHAPE to itemId) on load",
            state.isSlotDirty(WearableType.SHAPE, itemId),
        )
        assertEquals(
            "Stale unkeyed (SHAPE to null) dirty entry must be replaced by keyed (SHAPE to itemId) after promotion",
            setOf(WearableType.SHAPE to itemId),
            state.dirtySlots,
        )
        assertNotNull(
            "Rebased draft wearable must be populated for promoted dirty key",
            state.draftWearables[WearableType.SHAPE to itemId],
        )
        assertEquals(
            "Active wearable must reflect the BodyShapeStudio edit instead of snapping back to server value",
            VisualParams.readSlider(state.params, heightSpec),
            state.activeWearableFor(WearableType.SHAPE, itemId)!!.readSliderNormalized(heightSpec),
            1e-3f,
        )
        assertEquals(
            "savedWearables must retain the unedited server value for Discard",
            128f / 255f,
            state.savedWearables[WearableType.SHAPE to itemId]!!.readSliderNormalized(heightSpec),
            1e-3f,
        )

        // Saving the keyed wearable must cleanly clear dirty state without leaving an unkeyed entry behind.
        val saved = state.onWearableSaved(WearableType.SHAPE, state.activeWearableFor(WearableType.SHAPE, itemId), itemId)
        assertFalse("Dirty state must clear completely after saving promoted keyed wearable", saved.hasAnyDirty)
        assertTrue(saved.dirtySlots.isEmpty())
    }

    @Test
    fun shouldSkipWearableFetchRequiresLoadedActiveWearableForDirtySlot() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555576")
        val itemId = UUID.fromString("11111111-2222-3333-4444-555555555577")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val serverParams = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 128.toByte() }
        val serverWearable =
            LLWearable.createDefault(WearableType.SHAPE, "Server Shape")
                .withSliderNormalized(heightSpec, 128f / 255f)

        // Simulate AppearanceEditorTab starting a fetch, getting cancelled when opening BodyShapeStudioSheet,
        // and the user editing Height in BodyShapeStudioSheet before returning to AppearanceEditorTab.
        var state =
            BodyShapeEditorState.initial(
                AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L),
            )
        state = state.onWearableLoading(WearableType.SHAPE, itemId)
        state = state.onSliderChanged(heightSpec, 0.85f)

        assertTrue(state.isSlotDirty(WearableType.SHAPE, itemId))
        assertFalse(
            "Dirty slot stuck in Loading after cancelled fetch must NOT skip re-fetch",
            BodyShapeEditorLogic.shouldSkipWearableFetch(state, WearableType.SHAPE, itemId),
        )

        // LoadFailed dirty slot must also NOT skip re-fetch.
        val failedState = state.onWearableLoadFailed(WearableType.SHAPE, "cancelled", itemId)
        assertFalse(
            "Dirty slot in LoadFailed must NOT skip re-fetch",
            BodyShapeEditorLogic.shouldSkipWearableFetch(failedState, WearableType.SHAPE, itemId),
        )

        // Loaded state without an active wearable must NOT skip re-fetch.
        val loadedWithoutActive =
            state.copy(
                wearableLoadStates = state.wearableLoadStates + ((WearableType.SHAPE to itemId) to WearableLoadState.Loaded(serverWearable)),
            )
        assertFalse(
            "Dirty slot with Loaded state but missing active wearable must NOT skip re-fetch",
            BodyShapeEditorLogic.shouldSkipWearableFetch(loadedWithoutActive, WearableType.SHAPE, itemId),
        )

        // Clean loaded slot must NOT skip re-fetch (allows fresh reload on key/retry change).
        val cleanLoaded =
            BodyShapeEditorState.initial(
                AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L),
            ).onWearableLoaded(WearableType.SHAPE, serverWearable, itemId)
        assertFalse(
            "Clean loaded slot must NOT skip fetch",
            BodyShapeEditorLogic.shouldSkipWearableFetch(cleanLoaded, WearableType.SHAPE, itemId),
        )

        // Once re-fetch completes via onWearableLoaded, the dirty slot is Loaded with a rebased active wearable,
        // so sliders unlock and subsequent effect runs skip overwriting the active dirty draft.
        val recovered = state.onWearableLoaded(WearableType.SHAPE, serverWearable, itemId)
        assertTrue(
            "Dirty slot with Loaded state and active wearable must skip redundant fetch",
            BodyShapeEditorLogic.shouldSkipWearableFetch(recovered, WearableType.SHAPE, itemId),
        )
        assertTrue(
            "Sliders must unlock once recovered wearable finishes loading",
            BodyShapeEditorLogic.canEditWearableSliders(
                loadState = recovered.loadStateFor(WearableType.SHAPE, itemId),
                hasActiveWearable = recovered.activeWearableFor(WearableType.SHAPE, itemId) != null,
                saving = false,
                syncActive = false,
            ),
        )
    }

    @Test
    fun composeHistoryAndPerSliderResetButtonsExistWith48dpTargetsInBodyShapeStudio() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 100.toByte() }
        val selfId = host.session.selfId
        host.appearanceDraft.reset(
            selfId = selfId,
            appearance = AvatarAppearanceState(
                avatarId = selfId ?: UUID.randomUUID(),
                visualParams = baseline,
                revision = 1L,
            ),
        )
        // Commit an edit so Undo, Compare, and per-slider reset are active.
        val _ = host.appearanceDraft.onSliderCommitted(heightSpec, 0.80f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                BodyShapeStudioContent(host = host)
            }
        }
        composeRule.waitForIdle()

        for (tag in listOf("shape_undo", "shape_redo", "shape_compare")) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertExists()
            val _ = node.assertHeightIsAtLeast(48.dp)
            val _ = node.assertWidthIsAtLeast(48.dp)
        }

        val resetTag = "shape_slider_reset_${heightSpec.id}"
        val _ = composeRule.onNodeWithTag("shape_studio_list").performScrollToNode(hasTestTag(resetTag))
        val resetBtn = composeRule.onNodeWithTag(resetTag)
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.assertWidthIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()

        assertEquals(100.toByte(), host.appearanceDraft.state.value.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun composeHistoryAndPerSliderResetButtonsExistWith48dpTargetsInAppearanceEditorTab() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val baseline = VisualParams.defaultParams().also { it[VisualParams.IDX_HEIGHT] = 100.toByte() }
        val selfId = host.session.selfId
        host.appearanceDraft.reset(
            selfId = selfId,
            appearance = AvatarAppearanceState(
                avatarId = selfId ?: UUID.randomUUID(),
                visualParams = baseline,
                revision = 1L,
            ),
        )
        val baselineWearable = LLWearable.createDefault(WearableType.SHAPE, "Test Shape")
            .withSliderNormalized(heightSpec, 100f / 255f)
        host.appearanceDraft.onWearableLoaded(WearableType.SHAPE, baselineWearable)
        val _ = host.appearanceDraft.onSliderCommitted(heightSpec, 0.80f)

        composeRule.setContent {
            LinkpointTheme(palette = Palettes.ALL.first()) {
                AppearanceEditorTab(host = host)
            }
        }
        composeRule.waitForIdle()

        val listNode = composeRule.onNodeWithTag("appearance_editor_list")
        val _ = listNode.performScrollToNode(hasTestTag("shape_history_bar"))
        for (tag in listOf("shape_undo", "shape_redo", "shape_compare")) {
            val node = composeRule.onNodeWithTag(tag)
            val _ = node.assertExists()
            val _ = node.assertHeightIsAtLeast(48.dp)
            val _ = node.assertWidthIsAtLeast(48.dp)
        }

        val resetTag = "appearance_slider_reset_${heightSpec.id}"
        val _ = listNode.performScrollToNode(hasTestTag(resetTag))
        val resetBtn = composeRule.onNodeWithTag(resetTag)
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.assertWidthIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()

        assertEquals(100.toByte(), host.appearanceDraft.state.value.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun studioToAppearanceHandoffReconcilesPreLoadEditsAndSavesCleanly() {
        val selfId = UUID.fromString("22222222-3333-4444-5555-666666666601")
        val wornShapeId = UUID.fromString("22222222-3333-4444-5555-666666666602")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val torsoSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_TORSO_LENGTH }
        val dirtyTransitions = mutableListOf<Boolean>()
        val controller = AppearanceDraftController(setSessionEditingDirty = { dirtyTransitions += it })

        val serverShape = LLWearable.createDefault(WearableType.SHAPE, name = "My Tall Shape")
            .withSliderNormalized(heightSpec, 0.4f)
            .withSliderNormalized(torsoSpec, 0.35f)
        val initialParams = serverShape.applyToVisualParams(VisualParams.defaultParams())
        controller.bindSelfId(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = initialParams, revision = 1L),
        )

        // Edit in Body Shape Studio before AppearanceEditorTab has fetched the wearable asset.
        val afterStudio = controller.onSliderChanged(heightSpec, 0.85f, itemId = wornShapeId)
        assertTrue(afterStudio.isSlotDirty(WearableType.SHAPE, wornShapeId))
        assertNull("Studio edits must not require pre-fetching wearable", afterStudio.activeWearableFor(WearableType.SHAPE, wornShapeId))
        assertEquals(setOf(WearableType.SHAPE to wornShapeId), afterStudio.dirtySlots)
        assertEquals(listOf(true), dirtyTransitions)

        // AppearanceEditorTab sees activeWearableFor == null, fetches serverShape, and calls onWearableLoaded.
        controller.onWearableLoading(WearableType.SHAPE, wornShapeId)
        controller.onWearableLoaded(WearableType.SHAPE, serverShape, wornShapeId)

        val reconciled = controller.state.value
        assertTrue("Loaded state must be recorded under wornShapeId", reconciled.loadStateFor(WearableType.SHAPE, wornShapeId) is WearableLoadState.Loaded)
        assertTrue("Slot must remain dirty after reconciling Studio edits", reconciled.isSlotDirty(WearableType.SHAPE, wornShapeId))
        assertEquals(setOf(WearableType.SHAPE to wornShapeId), reconciled.dirtySlots)
        assertEquals(
            "Saved wearable must keep unedited server height",
            0.4f,
            reconciled.savedWearables[WearableType.SHAPE to wornShapeId]!!.readSliderNormalized(heightSpec),
            0.02f,
        )
        val mergedDraft = reconciled.activeWearableFor(WearableType.SHAPE, wornShapeId)
        assertNotNull(mergedDraft)
        assertEquals(
            "Draft wearable must contain Studio height edit",
            0.85f,
            mergedDraft!!.readSliderNormalized(heightSpec),
            0.02f,
        )
        assertEquals(
            "Draft wearable must preserve untouched server sliders",
            0.35f,
            mergedDraft.readSliderNormalized(torsoSpec),
            0.02f,
        )
        assertEquals("My Tall Shape", mergedDraft.name)
        assertTrue(
            "Save in place must be enabled after Studio handoff",
            BodyShapeEditorLogic.canSaveWearableInPlace(
                loadState = reconciled.loadStateFor(WearableType.SHAPE, wornShapeId),
                isSlotDirty = reconciled.isSlotDirty(WearableType.SHAPE, wornShapeId),
                canModify = true,
                hasRequiredCap = true,
                saving = false,
                syncActive = false,
            ),
        )

        // Also verify placeholder (SHAPE, null) migration when Studio edited before wornItemId was known.
        val nullController = AppearanceDraftController(setSessionEditingDirty = {})
        nullController.bindSelfId(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = initialParams, revision = 1L),
        )
        val _ = nullController.onSliderChanged(heightSpec, 0.9f, itemId = null)
        assertTrue(nullController.state.value.isSlotDirty(WearableType.SHAPE, wornShapeId))
        nullController.onWearableLoaded(WearableType.SHAPE, serverShape, wornShapeId)
        val migrated = nullController.state.value
        assertEquals(setOf(WearableType.SHAPE to wornShapeId), migrated.dirtySlots)
        assertEquals(0.9f, migrated.activeWearableFor(WearableType.SHAPE, wornShapeId)!!.readSliderNormalized(heightSpec), 0.02f)

        // Saving in AppearanceEditorTab clears all SHAPE dirty keys and resets session dirty flag.
        controller.onWearableSaved(WearableType.SHAPE, mergedDraft, itemId = wornShapeId)
        val saved = controller.state.value
        assertFalse(saved.hasAnyDirty)
        assertFalse(saved.isSlotDirty(WearableType.SHAPE, wornShapeId))
        assertTrue(saved.dirtySlots.none { it.first == WearableType.SHAPE })
        assertEquals(listOf(true, false), dirtyTransitions)

        // Server appearance updates resume cleanly once saved.
        val serverUpdatedParams = VisualParams.writeSlider(saved.params, heightSpec, 0.25f)
        controller.onAppearanceUpdate(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = serverUpdatedParams, revision = 2L),
        )
        assertEquals(serverUpdatedParams[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun discardAfterStudioEditRestoresSavedWearableAndResumesAppearanceUpdates() {
        val selfId = UUID.fromString("22222222-3333-4444-5555-666666666611")
        val wornShapeId = UUID.fromString("22222222-3333-4444-5555-666666666612")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val dirtyTransitions = mutableListOf<Boolean>()
        val controller = AppearanceDraftController(setSessionEditingDirty = { dirtyTransitions += it })

        val serverShape = LLWearable.createDefault(WearableType.SHAPE, name = "Baseline Shape")
            .withSliderNormalized(heightSpec, 0.3f)
        val initialParams = serverShape.applyToVisualParams(VisualParams.defaultParams())
        controller.bindSelfId(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = initialParams, revision = 1L),
        )

        // Edit in Studio (with null placeholder key) -> open Appearance -> load -> Discard.
        val _ = controller.onSliderChanged(heightSpec, 0.92f)
        controller.onWearableLoaded(WearableType.SHAPE, serverShape, wornShapeId)
        assertTrue(controller.state.value.isSlotDirty(WearableType.SHAPE, wornShapeId))
        assertEquals(listOf(true), dirtyTransitions)

        val discarded = controller.onWearableDiscarded(WearableType.SHAPE, wornShapeId)
        assertFalse(discarded.hasAnyDirty)
        assertFalse(discarded.isSlotDirty(WearableType.SHAPE, wornShapeId))
        assertTrue(discarded.dirtySlots.isEmpty())
        assertEquals(initialParams[VisualParams.IDX_HEIGHT], discarded.params[VisualParams.IDX_HEIGHT])
        assertEquals(
            0.3f,
            discarded.activeWearableFor(WearableType.SHAPE, wornShapeId)!!.readSliderNormalized(heightSpec),
            0.02f,
        )
        assertEquals(listOf(true, false), dirtyTransitions)

        // Server appearance updates resume after Discard.
        val nextServerParams = VisualParams.writeSlider(discarded.params, heightSpec, 0.7f)
        controller.onAppearanceUpdate(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = nextServerParams, revision = 2L),
        )
        assertEquals(nextServerParams[VisualParams.IDX_HEIGHT], controller.state.value.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun saveAsNewShapeRekeysDraftMapsInBothEditors() {
        val selfId = UUID.fromString("22222222-3333-4444-5555-666666666621")
        val oldShapeId = UUID.fromString("22222222-3333-4444-5555-666666666622")
        val newShapeId = UUID.fromString("22222222-3333-4444-5555-666666666623")
        val studioNewShapeId = UUID.fromString("22222222-3333-4444-5555-666666666624")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val dirtyTransitions = mutableListOf<Boolean>()
        val controller = AppearanceDraftController(setSessionEditingDirty = { dirtyTransitions += it })

        val originalShape = LLWearable.createDefault(WearableType.SHAPE, name = "Read-Only Shape")
            .withSliderNormalized(heightSpec, 0.5f)
        val initialParams = originalShape.applyToVisualParams(VisualParams.defaultParams())
        controller.bindSelfId(
            selfId,
            AvatarAppearanceState(avatarId = selfId, visualParams = initialParams, revision = 1L),
        )
        controller.onWearableLoaded(WearableType.SHAPE, originalShape, oldShapeId)

        // 1. Edit in Studio, then Save as New Shape via AppearanceEditorTab (onWearableSaved with newItemId).
        val _ = controller.onSliderChanged(heightSpec, 0.8f, itemId = oldShapeId)
        val editedCopy = controller.state.value.activeWearableFor(WearableType.SHAPE, oldShapeId)!!.copy(name = "My New Shape")
        controller.onWearableSaved(
            slot = WearableType.SHAPE,
            savedWearable = editedCopy,
            itemId = oldShapeId,
            newItemId = newShapeId,
        )

        val afterAppearanceSaveAs = controller.state.value
        assertFalse(afterAppearanceSaveAs.hasAnyDirty)
        assertEquals(setOf(WearableType.SHAPE to newShapeId), afterAppearanceSaveAs.wearableLoadStates.keys)
        assertEquals(setOf(WearableType.SHAPE to newShapeId), afterAppearanceSaveAs.savedWearables.keys)
        assertEquals(setOf(WearableType.SHAPE to newShapeId), afterAppearanceSaveAs.draftWearables.keys)
        assertTrue(afterAppearanceSaveAs.dirtySlots.isEmpty())
        assertNull(afterAppearanceSaveAs.activeWearableFor(WearableType.SHAPE, oldShapeId))
        assertEquals("My New Shape", afterAppearanceSaveAs.activeWearableFor(WearableType.SHAPE, newShapeId)?.name)
        assertEquals(listOf(true, false), dirtyTransitions)

        // 2. Continue editing in Studio under newShapeId, then Save as New Shape via BodyShapeStudio sync collector.
        val _ = controller.onSliderChanged(heightSpec, 0.65f, itemId = newShapeId)
        assertTrue(controller.state.value.isSlotDirty(WearableType.SHAPE, newShapeId))
        assertFalse(controller.state.value.isSlotDirty(WearableType.SHAPE, oldShapeId))
        controller.onSyncStarted()
        controller.onSyncStateChanged(AppearanceSyncState.Succeeded("Saved new shape"), shapeItemId = studioNewShapeId)

        val afterStudioSaveAs = controller.state.value
        assertFalse(afterStudioSaveAs.hasAnyDirty)
        assertEquals(setOf(WearableType.SHAPE to studioNewShapeId), afterStudioSaveAs.wearableLoadStates.keys)
        assertEquals(setOf(WearableType.SHAPE to studioNewShapeId), afterStudioSaveAs.savedWearables.keys)
        assertEquals(setOf(WearableType.SHAPE to studioNewShapeId), afterStudioSaveAs.draftWearables.keys)
        assertTrue(afterStudioSaveAs.dirtySlots.isEmpty())
        assertNull(afterStudioSaveAs.activeWearableFor(WearableType.SHAPE, newShapeId))
        assertEquals(
            0.65f,
            afterStudioSaveAs.activeWearableFor(WearableType.SHAPE, studioNewShapeId)!!.readSliderNormalized(heightSpec),
            0.02f,
        )
        assertEquals(listOf(true, false, true, false), dirtyTransitions)
    }

    @Test
    fun multiLayerClothingDraftsRemainIsolatedAcrossLoadEditSaveAndDiscard() {
        val shirtLayerA = UUID.fromString("22222222-3333-4444-5555-666666666631")
        val shirtLayerB = UUID.fromString("22222222-3333-4444-5555-666666666632")
        val shirtCopyA = UUID.fromString("22222222-3333-4444-5555-666666666633")
        val texA = UUID.fromString("22222222-3333-4444-5555-666666666634")
        val texB = UUID.fromString("22222222-3333-4444-5555-666666666635")

        val baseShirtA = LLWearable.createDefault(WearableType.SHIRT, name = "Base Tee")
        val baseShirtB = LLWearable.createDefault(WearableType.SHIRT, name = "Over Shirt")
        var state = BodyShapeEditorState.initial(null)
            .onWearableLoaded(WearableType.SHIRT, baseShirtA, shirtLayerA)
            .onWearableLoaded(WearableType.SHIRT, baseShirtB, shirtLayerB)

        // Edit layer A; layer B must stay clean and untouched.
        val editedA = baseShirtA.withTexture(AvatarTextureSlots.UPPER_SHIRT, texA)
        state = state.onWearableEdited(WearableType.SHIRT, editedA, state.params, shirtLayerA)
        assertTrue(state.isSlotDirty(WearableType.SHIRT, shirtLayerA))
        assertFalse(state.isSlotDirty(WearableType.SHIRT, shirtLayerB))
        assertFalse("Multi-layer null query must not match non-null dirty layer", state.isSlotDirty(WearableType.SHIRT, null))
        assertEquals(texA, state.activeWearableFor(WearableType.SHIRT, shirtLayerA)?.textures?.get(AvatarTextureSlots.UPPER_SHIRT))
        assertNull(state.activeWearableFor(WearableType.SHIRT, shirtLayerB)?.textures?.get(AvatarTextureSlots.UPPER_SHIRT))

        // Edit layer B and discard layer B; layer A must keep its dirty draft.
        val editedB = baseShirtB.withTexture(AvatarTextureSlots.UPPER_SHIRT, texB)
        state = state.onWearableEdited(WearableType.SHIRT, editedB, state.params, shirtLayerB)
        state = state.onWearableDiscarded(WearableType.SHIRT, shirtLayerB)
        assertFalse(state.isSlotDirty(WearableType.SHIRT, shirtLayerB))
        assertTrue(state.isSlotDirty(WearableType.SHIRT, shirtLayerA))
        assertEquals(texA, state.activeWearableFor(WearableType.SHIRT, shirtLayerA)?.textures?.get(AvatarTextureSlots.UPPER_SHIRT))

        // Save layer A as a copy; layer B loadState, saved, and draft must stay intact.
        val savedCopyA = editedA.copy(name = "Base Tee (Copy)")
        state = state.onWearableSaved(WearableType.SHIRT, savedCopyA, itemId = shirtLayerA, newItemId = shirtCopyA)
        assertFalse(state.hasAnyDirty)
        assertNull(state.activeWearableFor(WearableType.SHIRT, shirtLayerA))
        assertEquals("Base Tee (Copy)", state.activeWearableFor(WearableType.SHIRT, shirtCopyA)?.name)
        assertEquals("Over Shirt", state.activeWearableFor(WearableType.SHIRT, shirtLayerB)?.name)
        assertTrue(state.loadStateFor(WearableType.SHIRT, shirtLayerB) is WearableLoadState.Loaded)
    }

    @Test
    fun resetNeutralPreservesCleanHydratedNonShapeBytesAndHandlesShortParams() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555571")
        val skinParamIdx = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }.paramIndex
        val hairParamIdx = VisualParams.slidersFor(WearableType.HAIR).first { it.paramIndex >= 0 }.paramIndex
        val eyesParamIdx = VisualParams.slidersFor(WearableType.EYES).first { it.paramIndex >= 0 }.paramIndex
        val neutralDefaults = VisualParams.defaultParams()

        val hydratedParams = neutralDefaults.copyOf().also {
            it[VisualParams.IDX_HEIGHT] = 210.toByte()
            it[VisualParams.IDX_TORSO_LENGTH] = 45.toByte()
            it[skinParamIdx] = 201.toByte()
            it[hairParamIdx] = 77.toByte()
            it[eyesParamIdx] = 188.toByte()
        }
        val cleanState = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = hydratedParams, revision = 1L),
        )
        assertFalse(cleanState.hasAnyDirty)

        // Reset Neutral with no dirty slots must reset only SHAPE bytes and preserve all non-shape bytes.
        val afterReset = cleanState.onResetNeutral()
        assertEquals(neutralDefaults[VisualParams.IDX_HEIGHT], afterReset.params[VisualParams.IDX_HEIGHT])
        assertEquals(neutralDefaults[VisualParams.IDX_TORSO_LENGTH], afterReset.params[VisualParams.IDX_TORSO_LENGTH])
        assertEquals("Clean hydrated Skin byte must survive Reset Neutral", 201.toByte(), afterReset.params[skinParamIdx])
        assertEquals("Clean hydrated Hair byte must survive Reset Neutral", 77.toByte(), afterReset.params[hairParamIdx])
        assertEquals("Clean hydrated Eyes byte must survive Reset Neutral", 188.toByte(), afterReset.params[eyesParamIdx])
        assertTrue("SHAPE must be dirty when baseline shape differed from neutral", afterReset.isSlotDirty(WearableType.SHAPE))
        assertEquals(setOf(WearableType.SHAPE to null), afterReset.dirtySlots)

        // When baseline shape bytes already match neutral defaults, Reset Neutral keeps SHAPE clean while preserving non-shape bytes.
        val alreadyNeutralShapeParams = neutralDefaults.copyOf().also {
            it[skinParamIdx] = 144.toByte()
            it[hairParamIdx] = 33.toByte()
        }
        val neutralBaselineState = BodyShapeEditorState.initial(
            AvatarAppearanceState(avatarId = avatarId, visualParams = alreadyNeutralShapeParams, revision = 2L),
        )
        val afterNeutralReset = neutralBaselineState.onResetNeutral()
        assertFalse("SHAPE must remain clean when neutral bytes match baseline", afterNeutralReset.hasAnyDirty)
        assertTrue(afterNeutralReset.dirtySlots.isEmpty())
        assertEquals(144.toByte(), afterNeutralReset.params[skinParamIdx])
        assertEquals(33.toByte(), afterNeutralReset.params[hairParamIdx])

        // Short/unhydrated params arrays are padded safely before copying only SHAPE bytes.
        val shortParams = ByteArray(10) { 99.toByte() }
        val shortState = BodyShapeEditorState(params = shortParams)
        val afterShortReset = shortState.onResetNeutral()
        assertEquals(VisualParams.STANDARD_PARAM_COUNT, afterShortReset.params.size)
        assertEquals(neutralDefaults[VisualParams.IDX_HEIGHT], afterShortReset.params[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun resetNeutralPreservesDirtySkinAndHairSlotsAndDraftWearables() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555572")
        val shapeItemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111101")
        val skinItemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111102")
        val hairItemId = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111103")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val hairSpec = VisualParams.slidersFor(WearableType.HAIR).first { it.paramIndex >= 0 }
        val neutralDefaults = VisualParams.defaultParams()

        val controller = AppearanceDraftController(setSessionEditingDirty = {})
        val serverParams = neutralDefaults.copyOf().also {
            it[VisualParams.IDX_HEIGHT] = 175.toByte()
            it[skinSpec.paramIndex] = 80.toByte()
            it[hairSpec.paramIndex] = 60.toByte()
        }
        controller.bindSelfId(avatarId, AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L))

        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "My Shape").withSliderNormalized(heightSpec, 175f / 255f)
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "My Skin").withSliderNormalized(skinSpec, 80f / 255f)
        val baseHair = LLWearable.createDefault(WearableType.HAIR, "My Hair").withSliderNormalized(hairSpec, 60f / 255f)
        controller.onWearableLoaded(WearableType.SHAPE, baseShape, shapeItemId)
        controller.onWearableLoaded(WearableType.SKIN, baseSkin, skinItemId)
        controller.onWearableLoaded(WearableType.HAIR, baseHair, hairItemId)

        // Edit Shape, Skin, and Hair.
        val editedShape = baseShape.withSliderNormalized(heightSpec, 0.92f)
        controller.onWearableEdited(
            WearableType.SHAPE,
            editedShape,
            VisualParams.writeSlider(controller.state.value.params, heightSpec, 0.92f),
            shapeItemId,
        )
        val editedSkin = baseSkin.withSliderNormalized(skinSpec, 0.85f)
        controller.onWearableEdited(
            WearableType.SKIN,
            editedSkin,
            VisualParams.writeSlider(controller.state.value.params, skinSpec, 0.85f),
            skinItemId,
        )
        val editedHair = baseHair.withSliderNormalized(hairSpec, 0.15f)
        controller.onWearableEdited(
            WearableType.HAIR,
            editedHair,
            VisualParams.writeSlider(controller.state.value.params, hairSpec, 0.15f),
            hairItemId,
        )

        val preReset = controller.state.value
        val editedHeightByte = preReset.params[VisualParams.IDX_HEIGHT]
        val editedSkinByte = preReset.params[skinSpec.paramIndex]
        val editedHairByte = preReset.params[hairSpec.paramIndex]

        // Reset Neutral with shapeItemId resets only SHAPE bytes and draft wearable, keeping Skin and Hair dirty and intact.
        val afterReset = controller.onResetNeutral(shapeItemId)
        assertEquals(neutralDefaults[VisualParams.IDX_HEIGHT], afterReset.params[VisualParams.IDX_HEIGHT])
        assertEquals("Dirty Skin byte must survive Reset Neutral", editedSkinByte, afterReset.params[skinSpec.paramIndex])
        assertEquals("Dirty Hair byte must survive Reset Neutral", editedHairByte, afterReset.params[hairSpec.paramIndex])
        assertTrue(afterReset.isSlotDirty(WearableType.SHAPE, shapeItemId))
        assertTrue(afterReset.isSlotDirty(WearableType.SKIN, skinItemId))
        assertTrue(afterReset.isSlotDirty(WearableType.HAIR, hairItemId))
        assertEquals(editedSkin, afterReset.activeWearableFor(WearableType.SKIN, skinItemId))
        assertEquals(editedHair, afterReset.activeWearableFor(WearableType.HAIR, hairItemId))
        assertEquals(
            heightSpec.defaultNormalized,
            afterReset.activeWearableFor(WearableType.SHAPE, shapeItemId)!!.readSliderNormalized(heightSpec),
            1e-3f,
        )

        // Undo restores SHAPE bytes and draft wearable while leaving Skin and Hair untouched.
        val afterUndo = controller.restoreSlotSnapshot(
            slot = WearableType.SHAPE,
            previousWearable = preReset.activeWearableFor(WearableType.SHAPE, shapeItemId),
            previousParams = preReset.params,
            wasSlotDirty = true,
            itemId = shapeItemId,
        )
        assertEquals(editedHeightByte, afterUndo.params[VisualParams.IDX_HEIGHT])
        assertEquals(editedSkinByte, afterUndo.params[skinSpec.paramIndex])
        assertEquals(editedHairByte, afterUndo.params[hairSpec.paramIndex])
        assertEquals(editedShape, afterUndo.activeWearableFor(WearableType.SHAPE, shapeItemId))
        assertEquals(editedSkin, afterUndo.activeWearableFor(WearableType.SKIN, skinItemId))
        assertEquals(editedHair, afterUndo.activeWearableFor(WearableType.HAIR, hairItemId))
    }

    @Test
    fun undoAfterResetNeutralPreservesConcurrentNonShapeEdits() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555573")
        val shapeItemId = UUID.fromString("bbbbbbbb-1111-4111-8111-111111111101")
        val skinItemId = UUID.fromString("bbbbbbbb-1111-4111-8111-111111111102")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val skinSpec = VisualParams.slidersFor(WearableType.SKIN).first { it.paramIndex >= 0 }
        val neutralDefaults = VisualParams.defaultParams()

        val controller = AppearanceDraftController(setSessionEditingDirty = {})
        val serverParams = neutralDefaults.copyOf().also {
            it[VisualParams.IDX_HEIGHT] = 150.toByte()
            it[skinSpec.paramIndex] = 70.toByte()
        }
        controller.bindSelfId(avatarId, AvatarAppearanceState(avatarId = avatarId, visualParams = serverParams, revision = 1L))

        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "Studio Shape").withSliderNormalized(heightSpec, 150f / 255f)
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "Studio Skin").withSliderNormalized(skinSpec, 70f / 255f)
        controller.onWearableLoaded(WearableType.SHAPE, baseShape, shapeItemId)
        controller.onWearableLoaded(WearableType.SKIN, baseSkin, skinItemId)

        // Edit Shape, capture slot snapshot (as BodyShapeStudio.handleResetNeutral does), then Reset Neutral.
        val editedShapeState = controller.onSliderChanged(heightSpec, 0.85f)
        val preResetHeightByte = editedShapeState.params[VisualParams.IDX_HEIGHT]
        val previousWearable = editedShapeState.activeWearableFor(WearableType.SHAPE, shapeItemId)
        val previousParams = editedShapeState.params.copyOf()
        val wasSlotDirty = editedShapeState.hasDirtyLayerInSlot(WearableType.SHAPE)

        val resetState = controller.onResetNeutral()
        assertEquals(neutralDefaults[VisualParams.IDX_HEIGHT], resetState.params[VisualParams.IDX_HEIGHT])
        assertEquals(70.toByte(), resetState.params[skinSpec.paramIndex])

        // Before Undo is pressed, user makes a concurrent Skin edit.
        val concurrentSkin = baseSkin.withSliderNormalized(skinSpec, 0.92f)
        val concurrentParams = VisualParams.writeSlider(controller.state.value.params, skinSpec, 0.92f)
        controller.onWearableEdited(WearableType.SKIN, concurrentSkin, concurrentParams, skinItemId)
        val concurrentSkinByte = controller.state.value.params[skinSpec.paramIndex]

        // Undo Reset Neutral via slot-scoped restoreSlotSnapshot (without explicit itemId, resolving via activeKeyFor).
        val restored = controller.restoreSlotSnapshot(
            slot = WearableType.SHAPE,
            previousWearable = previousWearable,
            previousParams = previousParams,
            wasSlotDirty = wasSlotDirty,
        )
        assertEquals("Undo must restore pre-reset Shape byte", preResetHeightByte, restored.params[VisualParams.IDX_HEIGHT])
        assertEquals("Undo must preserve concurrent Skin edit byte", concurrentSkinByte, restored.params[skinSpec.paramIndex])
        assertTrue("Undo must preserve Shape dirty flag", restored.isSlotDirty(WearableType.SHAPE, shapeItemId))
        assertTrue("Undo must preserve concurrent Skin dirty flag", restored.isSlotDirty(WearableType.SKIN, skinItemId))
        assertEquals(previousWearable, restored.activeWearableFor(WearableType.SHAPE, shapeItemId))
        assertEquals(concurrentSkin, restored.activeWearableFor(WearableType.SKIN, skinItemId))

        // Short previousParams passed to restoreSlotSnapshot is padded safely without wiping non-shape bytes.
        val restoredFromShort = controller.restoreSlotSnapshot(
            slot = WearableType.SHAPE,
            previousWearable = previousWearable,
            previousParams = ByteArray(4),
            wasSlotDirty = true,
            itemId = shapeItemId,
        )
        assertEquals(VisualParams.STANDARD_PARAM_COUNT, restoredFromShort.params.size)
        assertEquals("Short previousParams must not wipe concurrent Skin byte", concurrentSkinByte, restoredFromShort.params[skinSpec.paramIndex])
    }

    @Test
    fun appearanceDraftControllerCanUndoTracksActiveDragAndUndoDuringDrag() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555574")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val initialParams = VisualParams.defaultParams()
        val initialHeightByte = initialParams[VisualParams.IDX_HEIGHT]

        val controller = AppearanceDraftController(setSessionEditingDirty = {})
        controller.bindSelfId(
            avatarId,
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
        assertFalse(controller.canUndo.value)
        assertFalse(controller.canRedo.value)
        assertEquals(controller.state.value.canUndo, controller.canUndo.value)
        assertEquals(controller.state.value.canRedo, controller.canRedo.value)

        // First drag tick must enable canUndo immediately and stay in sync with state.canUndo.
        val dragged = controller.onSliderChanged(heightSpec, 0.85f)
        assertTrue("canUndo flow must turn true during an active first drag", controller.canUndo.value)
        assertEquals(dragged.canUndo, controller.canUndo.value)
        assertFalse(controller.canRedo.value)
        assertEquals(dragged.canRedo, controller.canRedo.value)
        assertTrue("Active drag should not push to undoStack before release", dragged.undoStack.isEmpty())

        // Calling undo() during an active drag restores pre-drag params and updates both flows.
        val undone = controller.undo()
        assertNotNull("undo() must succeed during an active drag", undone)
        assertEquals(initialHeightByte, undone!!.params[VisualParams.IDX_HEIGHT])
        assertFalse(controller.canUndo.value)
        assertEquals(undone.canUndo, controller.canUndo.value)
        assertTrue(controller.canRedo.value)
        assertEquals(undone.canRedo, controller.canRedo.value)

        // Redoing re-applies the undone drag value and updates flows accordingly.
        val redone = controller.redo()
        assertNotNull(redone)
        assertEquals(dragged.params[VisualParams.IDX_HEIGHT], redone!!.params[VisualParams.IDX_HEIGHT])
        assertTrue(controller.canUndo.value)
        assertEquals(redone.canUndo, controller.canUndo.value)
        assertFalse(controller.canRedo.value)
        assertEquals(redone.canRedo, controller.canRedo.value)
    }

    @Test
    fun appearanceDraftControllerCanUndoClearsOnNoOpDragAndStaysFalseWhenUnhydrated() {
        val avatarId = UUID.fromString("11111111-2222-3333-4444-555555555575")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.paramIndex == VisualParams.IDX_HEIGHT }
        val initialParams = VisualParams.defaultParams()
        val startNormalized = VisualParams.readSlider(initialParams, heightSpec)

        // Unhydrated controller must keep canUndo/canRedo false even when a slider drag sets dragStartSnapshot.
        val unhydratedController = AppearanceDraftController(setSessionEditingDirty = {})
        val unhydratedDragged = unhydratedController.onSliderChanged(heightSpec, 0.9f)
        assertNotNull(unhydratedDragged.dragStartSnapshot)
        assertFalse("Unhydrated state must keep canUndo false during drag", unhydratedController.canUndo.value)
        assertEquals(unhydratedDragged.canUndo, unhydratedController.canUndo.value)
        assertFalse(unhydratedController.canRedo.value)
        assertEquals(unhydratedDragged.canRedo, unhydratedController.canRedo.value)

        // Hydrated no-op drag: drag away, return to starting value, then release -> canUndo returns to false.
        val controller = AppearanceDraftController(setSessionEditingDirty = {})
        controller.bindSelfId(
            avatarId,
            AvatarAppearanceState(avatarId = avatarId, visualParams = initialParams, revision = 1L),
        )
        val _ = controller.onSliderChanged(heightSpec, 0.9f)
        assertTrue(controller.canUndo.value)
        assertEquals(controller.state.value.canUndo, controller.canUndo.value)

        val _ = controller.onSliderChanged(heightSpec, startNormalized)
        assertTrue("canUndo remains true while dragStartSnapshot is active", controller.canUndo.value)

        controller.onSliderDragFinished()
        assertNull(controller.state.value.dragStartSnapshot)
        assertTrue("No-op drag must not push an undo step", controller.state.value.undoStack.isEmpty())
        assertFalse("canUndo must return to false after a no-op drag finishes", controller.canUndo.value)
        assertEquals(controller.state.value.canUndo, controller.canUndo.value)
        assertFalse(controller.canRedo.value)
        assertEquals(controller.state.value.canRedo, controller.canRedo.value)
    }
}
