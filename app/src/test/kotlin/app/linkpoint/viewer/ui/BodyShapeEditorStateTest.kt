package app.linkpoint.viewer.ui

import app.linkpoint.core.appearance.AppearanceBakeCoordinator
import app.linkpoint.core.model.AppearanceSyncFailureReason
import app.linkpoint.core.model.AppearanceSyncState
import app.linkpoint.core.model.AppearanceSyncSuccessReason
import app.linkpoint.core.model.WearableType
import app.linkpoint.core.net.Http
import app.linkpoint.core.net.HttpResponse
import app.linkpoint.core.scene.AvatarAppearanceState
import app.linkpoint.core.scene.LLWearable
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.Vec3
import app.linkpoint.core.scene.VisualParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class BodyShapeEditorStateTest {

    @Test
    fun applyShapePreviewToSceneStoreSeedsZeroVersionsAndAllowsAuthoritativeCofVersionZero() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val previewParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 190.toByte()
        }

        // Before any server AvatarAppearance arrives, local shape preview seeds cofVersion = 0 and appearanceVersion = 0.
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = previewParams,
        )

        val previewState = scene.avatarAppearance(selfId)
        assertNotNull(previewState)
        assertEquals(0, previewState!!.cofVersion)
        assertEquals(0, previewState.appearanceVersion)
        assertFalse(previewState.authoritativeAppearanceReceived)

        // Subsequent authoritative server AvatarAppearance with cofVersion = 0 and monotonic check enabled must apply.
        val serverParams = VisualParams.defaultParams().also {
            it[VisualParams.IDX_HEIGHT] = 145.toByte()
        }
        val applied = scene.applyAvatarAppearance(
            avatarId = selfId,
            textureEntryBytes = ByteArray(0),
            visualParams = serverParams,
            appearanceVersion = 0,
            cofVersion = 0,
            hoverHeight = Vec3(0f, 0f, 0.10f),
            authoritative = true,
            enforceMonotonicCofVersion = true,
        )
        assertTrue(applied)

        val serverState = scene.avatarAppearance(selfId)!!
        assertTrue(serverState.authoritativeAppearanceReceived)
        assertEquals(0, serverState.cofVersion)
        assertEquals(145.toByte(), serverState.visualParams[VisualParams.IDX_HEIGHT])
        assertEquals(0.10f, serverState.hoverHeight.z, 1e-5f)
    }

    @Test
    fun applyShapePreviewToSceneStorePreservesExistingAuthoritativeVersions() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val serverParams = VisualParams.defaultParams()

        assertTrue(
            scene.applyAvatarAppearance(
                avatarId = selfId,
                textureEntryBytes = ByteArray(0),
                visualParams = serverParams,
                appearanceVersion = 3,
                cofVersion = 7,
                hoverHeight = Vec3.ZERO,
                authoritative = true,
                enforceMonotonicCofVersion = true,
            ),
        )

        val previewParams = serverParams.copyOf().also {
            it[VisualParams.IDX_HEIGHT] = 200.toByte()
        }
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = previewParams,
        )

        val afterPreview = scene.avatarAppearance(selfId)!!
        assertTrue(afterPreview.authoritativeAppearanceReceived)
        assertEquals(3, afterPreview.appearanceVersion)
        assertEquals(7, afterPreview.cofVersion)
        assertEquals(200.toByte(), afterPreview.visualParams[VisualParams.IDX_HEIGHT])
    }

    @Test
    fun applyShapePreviewToSceneStoreKeepsGridHoverSeparateFromShapeHoverSliderEdits() {
        val scene = SceneStore()
        val selfId = UUID.randomUUID()
        val hoverSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == VisualParams.PARAM_ID_HOVER }
        val baseParams = VisualParams.defaultParams()

        assertTrue(
            scene.applyAvatarAppearance(
                avatarId = selfId,
                textureEntryBytes = ByteArray(0),
                visualParams = baseParams,
                appearanceVersion = 2,
                cofVersion = 4,
                hoverHeight = Vec3(0f, 0f, 0.30f),
                authoritative = true,
            ),
        )

        val raisedParams = VisualParams.writeSlider(baseParams, hoverSpec, 0.75f)
        val expectedShapeHover = VisualParams.hoverHeightZ(raisedParams)
        applyShapePreviewToSceneStore(
            scene = scene,
            selfId = selfId,
            nextParams = raisedParams,
            activeGridHoverZ = 0.30f,
            editedSpec = hoverSpec,
        )

        val previewState = scene.avatarAppearance(selfId)!!
        assertEquals(
            "Live Shape Hover preview must preserve Grid Hover in SceneStore.hoverHeight",
            0.30f,
            previewState.hoverHeight.z,
            1e-5f,
        )
        assertEquals(
            "Live Shape Hover preview must write IDX_HOVER into visualParams",
            expectedShapeHover,
            VisualParams.decode(previewState.visualParams).shapeHoverZ,
            1e-5f,
        )
        assertEquals(
            "Effective hover must combine Grid Hover and previewed Shape Hover",
            0.30f + expectedShapeHover,
            VisualParams.effectiveHoverHeightZ(previewState),
            1e-5f,
        )
    }

    @Test
    fun bodyShapeEditorStateRetainsSyncPendingAndDirtyWhenBackgroundBakeCancelsDuringActiveShapeSave(): Unit = runBlocking {
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
        val baseParams = VisualParams.defaultParams()
        val initial = BodyShapeEditorState.initial(
            AvatarAppearanceState(
                avatarId = UUID.randomUUID(),
                visualParams = baseParams,
                revision = 1L,
            ),
        )
        val edited = initial.onSliderChanged(heightSpec, 0.85f)
        assertTrue("Edited shape draft must be dirty", edited.dirty)

        var state = edited
        val bgBakeStarted = CompletableDeferred<Unit>()
        val bgBakeCancelled = CompletableDeferred<Unit>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val coordinator = AppearanceBakeCoordinator(
                http = object : Http {
                    override suspend fun get(url: String, headers: Map<String, String>, timeoutMs: Int, maxResponseBytes: Int) = HttpResponse(404, ByteArray(0))

                    override suspend fun post(
                        url: String,
                        body: ByteArray,
                        contentType: String,
                        headers: Map<String, String>,
                        timeoutMs: Int,
                        maxResponseBytes: Int,
                    ): HttpResponse {
                        val _ = bgBakeStarted.complete(Unit)
                        try {
                            awaitCancellation()
                        } finally {
                            val _ = bgBakeCancelled.complete(Unit)
                        }
                    }
                },
                scope = scope,
                cofVersionProvider = { 1 },
                refreshCof = { 1 },
                sendLegacyAppearance = {},
                isConnected = { true },
                debounceMs = 0L,
                retryBaseDelayMs = 0L,
                onBakeState = { syncState ->
                    state = state.onSyncStateChanged(syncState)
                },
            )
            val _ = coordinator.configureRegion("http://sim.test/caps/update-appearance")

            // Start an in-flight background SSA bake, then begin an explicit shape save.
            coordinator.requestSync(immediate = true)
            bgBakeStarted.await()

            state = state.onSyncStarted(saveAsNew = false)
            coordinator.cancelPendingBackgroundBake()
            bgBakeCancelled.await()

            // Cancelled background bake must not emit Idle or Succeeded into BodyShapeEditorState.
            state = state.onSyncStateChanged(AppearanceSyncState.Uploading())
            assertTrue("Uploading must retain syncPending after background bake cancellation", state.syncPending)
            assertTrue("Uploading must retain dirty after background bake cancellation", state.dirty)

            state = state.onSyncStateChanged(AppearanceSyncState.Baking())
            assertTrue("Baking must retain syncPending", state.syncPending)
            assertTrue("Baking must retain dirty", state.dirty)

            // Pre-upload failure clears syncPending so the user can retry while preserving unsaved dirty edits.
            val afterUploadFailure = state.onSyncStateChanged(
                AppearanceSyncState.Failed(
                    failureReason = app.linkpoint.core.model.AppearanceSyncFailureReason.SaveShapeFailed(
                        isNewShape = false,
                        detail = "Upload failed",
                    ),
                    retryable = true,
                    persisted = false,
                ),
            )
            assertFalse("Pre-upload failure clears syncPending for retry", afterUploadFailure.syncPending)
            assertTrue("Pre-upload failure must preserve dirty unsaved edits", afterUploadFailure.dirty)

            // Only Succeeded for the active save reconciles dirty edits.
            val afterSucceeded = state.onSyncStateChanged(
                AppearanceSyncState.Succeeded(app.linkpoint.core.model.AppearanceSyncSuccessReason.SavedAndSyncedShape),
            )
            assertFalse("Succeeded reconciles syncPending", afterSucceeded.syncPending)
            assertFalse("Succeeded reconciles dirty state", afterSucceeded.dirty)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun saveAsNewRetryRequestIsRetainedOnPrePersistenceFailureAndReplacedByInPlaceSave() {
        val avatarId = UUID.randomUUID()
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
        val edited = BodyShapeEditorState.initial(
            AvatarAppearanceState(
                avatarId = avatarId,
                visualParams = VisualParams.defaultParams(),
                revision = 1L,
            ),
        ).onSliderChanged(heightSpec, 0.85f)

        val startedSaveAsNew = edited.onSyncStarted(saveAsNew = true, newShapeName = "Custom Shape")
        assertTrue(startedSaveAsNew.syncPending)
        assertTrue(startedSaveAsNew.syncSaveAsNewPending)
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = true, newShapeName = "Custom Shape"),
            startedSaveAsNew.shapeSyncRetryRequest,
        )

        // Pre-persistence Failed clears syncPending/syncSaveAsNewPending while preserving retry intent.
        val afterPrePersistenceFailed = startedSaveAsNew.onSyncStateChanged(
            AppearanceSyncState.Failed(
                failureReason = AppearanceSyncFailureReason.SaveShapeFailed(
                    isNewShape = true,
                    detail = "Upload timed out",
                ),
                retryable = true,
                persisted = false,
            ),
        )
        assertFalse(afterPrePersistenceFailed.syncPending)
        assertFalse(afterPrePersistenceFailed.syncSaveAsNewPending)
        assertTrue(afterPrePersistenceFailed.dirty)
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = true, newShapeName = "Custom Shape"),
            afterPrePersistenceFailed.shapeSyncRetryRequest,
        )

        // onSyncFinishedWithError also clears pending flags while preserving retry intent.
        val afterSyncFinishedWithError = startedSaveAsNew.onSyncFinishedWithError()
        assertFalse(afterSyncFinishedWithError.syncPending)
        assertFalse(afterSyncFinishedWithError.syncSaveAsNewPending)
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = true, newShapeName = "Custom Shape"),
            afterSyncFinishedWithError.shapeSyncRetryRequest,
        )

        // equals and hashCode must distinguish states with different retry intents.
        val withoutRetryIntent = afterPrePersistenceFailed.copy(shapeSyncRetryRequest = null)
        assertNotEquals(afterPrePersistenceFailed, withoutRetryIntent)
        assertNotEquals(afterPrePersistenceFailed.hashCode(), withoutRetryIntent.hashCode())

        // Starting an in-place save after a failed Save as New replaces the stored retry intent.
        val startedInPlace = afterPrePersistenceFailed.onSyncStarted(saveAsNew = false)
        assertTrue(startedInPlace.syncPending)
        assertFalse(startedInPlace.syncSaveAsNewPending)
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = false, newShapeName = null),
            startedInPlace.shapeSyncRetryRequest,
        )
    }

    @Test
    fun saveAsNewRetryRequestClearsOnTerminalCancelRevertDiscardSaveResetAndAvatarSwitch() {
        val avatarA = UUID.fromString("aaaaaaaa-1111-4111-8111-111111111111")
        val avatarB = UUID.fromString("bbbbbbbb-2222-4222-8222-222222222222")
        val shapeId = UUID.fromString("cccccccc-3333-4333-8333-333333333333")
        val skinId = UUID.fromString("dddddddd-4444-4444-8444-444444444444")
        val heightSpec = VisualParams.EDITABLE_SLIDERS.first { it.id == 33 }
        val appearanceA = AvatarAppearanceState(
            avatarId = avatarA,
            visualParams = VisualParams.defaultParams(),
            revision = 1L,
        )
        val baseShape = LLWearable.createDefault(WearableType.SHAPE, "Base Shape")
        val baseSkin = LLWearable.createDefault(WearableType.SKIN, "Base Skin")

        val baseStarted = BodyShapeEditorState.initial(appearanceA)
            .onWearableLoaded(WearableType.SHAPE, baseShape, shapeId)
            .onWearableLoaded(WearableType.SKIN, baseSkin, skinId)
            .onSliderChanged(heightSpec, 0.80f, shapeId)
            .onSyncStarted(saveAsNew = true, newShapeName = "Hero Shape")
        val failedRetryable = baseStarted.onSyncFinishedWithError()
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = true, newShapeName = "Hero Shape"),
            failedRetryable.shapeSyncRetryRequest,
        )

        // Succeeded clears retry intent (both when syncPending is true and when already cleared).
        assertNull(baseStarted.onSyncStateChanged(AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedAndSyncedShape)).shapeSyncRetryRequest)
        assertNull(failedRetryable.onSyncStateChanged(AppearanceSyncState.Succeeded(AppearanceSyncSuccessReason.SavedAndSyncedShape)).shapeSyncRetryRequest)

        // Post-persistence Failed(persisted = true) clears retry intent.
        val persistedFailure = AppearanceSyncState.Failed(
            failureReason = AppearanceSyncFailureReason.ShapeUploadedBakeFailed,
            retryable = true,
            persisted = true,
        )
        assertNull(baseStarted.onSyncStateChanged(persistedFailure).shapeSyncRetryRequest)
        assertNull(failedRetryable.onSyncStateChanged(persistedFailure).shapeSyncRetryRequest)

        // Idle cancellation clears syncPending, syncSaveAsNewPending, and retry intent.
        val cancelled = baseStarted.onSyncStateChanged(AppearanceSyncState.Idle)
        assertFalse(cancelled.syncPending)
        assertFalse(cancelled.syncSaveAsNewPending)
        assertNull(cancelled.shapeSyncRetryRequest)

        // Saving a non-shape wearable preserves shape retry intent; saving SHAPE clears it.
        val afterSkinSaved = failedRetryable.onWearableSaved(WearableType.SKIN, baseSkin, skinId)
        assertEquals(failedRetryable.shapeSyncRetryRequest, afterSkinSaved.shapeSyncRetryRequest)
        val afterShapeSaved = failedRetryable.onWearableSaved(WearableType.SHAPE, baseShape, shapeId)
        assertNull(afterShapeSaved.shapeSyncRetryRequest)

        // Discarding a non-shape wearable preserves shape retry intent; discarding SHAPE clears it.
        val afterSkinDiscarded = failedRetryable.onWearableDiscarded(WearableType.SKIN, skinId)
        assertEquals(failedRetryable.shapeSyncRetryRequest, afterSkinDiscarded.shapeSyncRetryRequest)
        val afterShapeDiscarded = failedRetryable.onWearableDiscarded(WearableType.SHAPE, shapeId)
        assertNull(afterShapeDiscarded.shapeSyncRetryRequest)

        // Revert and Discard All clear retry intent.
        assertNull(failedRetryable.onRevert().shapeSyncRetryRequest)
        assertNull(failedRetryable.onDiscardAll().shapeSyncRetryRequest)

        // AppearanceDraftController reset and avatar switch via bindSelfId clear retry intent.
        val controller = AppearanceDraftController()
        controller.bindSelfId(avatarA, appearanceA)
        val _ = controller.onSliderChanged(heightSpec, 0.90f, shapeId)
        controller.onSyncStarted(saveAsNew = true, newShapeName = "Controller Shape")
        controller.onSyncFinishedWithError()
        assertEquals(
            ShapeSyncRetryRequest(saveAsNew = true, newShapeName = "Controller Shape"),
            controller.state.value.shapeSyncRetryRequest,
        )

        controller.reset(avatarA, appearanceA)
        assertNull(controller.state.value.shapeSyncRetryRequest)

        val _ = controller.onSliderChanged(heightSpec, 0.90f, shapeId)
        controller.onSyncStarted(saveAsNew = true, newShapeName = "Avatar A Shape")
        controller.onSyncFinishedWithError()
        assertNotNull(controller.state.value.shapeSyncRetryRequest)

        controller.bindSelfId(avatarB, appearanceA.copy(avatarId = avatarB))
        assertNull(controller.state.value.shapeSyncRetryRequest)
    }
}
