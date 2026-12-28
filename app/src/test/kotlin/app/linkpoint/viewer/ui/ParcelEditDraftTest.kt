package app.linkpoint.viewer.ui

import androidx.compose.runtime.saveable.SaverScope
import app.linkpoint.core.model.ParcelCategory
import app.linkpoint.core.model.ParcelFlags
import app.linkpoint.core.model.ParcelInfo
import app.linkpoint.core.model.ParcelLandingType
import app.linkpoint.core.model.ParcelMedia
import app.linkpoint.core.model.ParcelSelectionBounds
import app.linkpoint.core.model.ParcelUpdateFlags
import app.linkpoint.core.scene.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ParcelEditDraftTest {
    private val ownerId = UUID.fromString("11111111-1111-1111-1111-111111111111")

    private fun parcel(
        localId: Int = 7,
        name: String = "Harbor Lot",
        description: String = "Waterfront parcel",
        musicUrl: String = "https://stream.example/live.mp3",
        mediaUrl: String = "https://media.example/screen",
        flags: Long = ParcelFlags.ALLOW_FLY,
        landingType: Int = ParcelLandingType.DIRECT.code,
        userLocation: Vec3 = Vec3(128f, 128f, 25f),
        userLookAt: Vec3 = Vec3(0f, 1f, 0f),
        otherCleanTime: Int = 15,
        passPrice: Int = 50,
        passHours: Float = 2f,
    ): ParcelInfo = ParcelInfo(
        localId = localId,
        name = name,
        description = description,
        areaSqm = 1024,
        ownerId = ownerId,
        maxPrims = 351,
        totalPrims = 12,
        musicUrl = musicUrl,
        mediaUrl = mediaUrl,
        parcelFlags = flags,
        landingType = landingType,
        userLocation = userLocation,
        userLookAt = userLookAt,
        otherCleanTime = otherCleanTime,
        passPrice = passPrice,
        passHours = passHours,
    )

    @Test
    fun cleanFieldsSyncAutomaticallyOnIncomingParcelProperties() {
        val initial = parcel()
        val updated = parcel(
            name = "Updated Harbor",
            description = "New description",
            musicUrl = "https://stream.example/v2.mp3",
            mediaUrl = "https://media.example/v2",
            flags = ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_OTHER_SCRIPTS,
            landingType = ParcelLandingType.LANDING_POINT.code,
            userLocation = Vec3(64f, 96f, 30f),
            userLookAt = Vec3(1f, 0f, 0f),
            otherCleanTime = 30,
            passPrice = 100,
            passHours = 4.5f,
        )

        val draft = ParcelEditDraft.fromParcel(initial).reconcile(updated)

        assertEquals(updated, draft.baseline)
        assertEquals("Updated Harbor", draft.name)
        assertEquals("New description", draft.description)
        assertEquals("https://stream.example/v2.mp3", draft.musicUrl)
        assertEquals("https://media.example/v2", draft.mediaUrl)
        assertEquals(ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_OTHER_SCRIPTS, draft.flags)
        assertEquals(ParcelLandingType.LANDING_POINT, draft.landingType)
        assertEquals(Vec3(64f, 96f, 30f), draft.landingLocation)
        assertEquals(Vec3(1f, 0f, 0f), draft.landingLookAt)
        assertEquals("30", draft.autoReturnText)
        assertEquals("100", draft.passPriceText)
        assertEquals("4.5", draft.passHoursText)
        assertFalse(draft.hasDirtyFields)
        assertFalse(draft.serverChangedWhileDirty)
        assertNull(draft.pendingParcelSwitch)
    }

    @Test
    fun dirtyFieldsSurviveIncomingUpdatesWhileCleanFieldsSync() {
        val initial = parcel()
        val edited = ParcelEditDraft.fromParcel(initial)
            .withName("My Draft Name")
            .withAutoReturnText("45")

        val incoming = initial.copy(
            description = "Remote description change",
            musicUrl = "https://stream.example/changed.mp3",
        )
        val reconciled = edited.reconcile(incoming)

        assertEquals("My Draft Name", reconciled.name)
        assertEquals("45", reconciled.autoReturnText)
        assertEquals("Remote description change", reconciled.description)
        assertEquals("https://stream.example/changed.mp3", reconciled.musicUrl)
        assertEquals(setOf(ParcelDraftField.NAME, ParcelDraftField.AUTO_RETURN), reconciled.dirtyFields)
        assertFalse(
            "Changing only clean fields on the server must not flag serverChangedWhileDirty",
            reconciled.serverChangedWhileDirty,
        )
    }

    @Test
    fun conflictingServerEditOnDirtyFieldSetsConflictFlagAndSupportsKeepOrReload() {
        val initial = parcel(name = "Original", otherCleanTime = 15)
        val edited = ParcelEditDraft.fromParcel(initial)
            .withName("Local Name")
            .withAutoReturnText("60")

        val incoming = initial.copy(name = "Other Manager Name")
        val conflicted = edited.reconcile(incoming)

        assertTrue(conflicted.serverChangedWhileDirty)
        assertEquals("Local Name", conflicted.name)
        assertEquals("60", conflicted.autoReturnText)
        assertEquals("Other Manager Name", conflicted.baseline.name)

        // Keep local edits dismisses conflict notice but retains dirty values
        val kept = conflicted.keepLocalEdits()
        assertFalse(kept.serverChangedWhileDirty)
        assertEquals("Local Name", kept.name)
        assertEquals("60", kept.autoReturnText)
        assertEquals(setOf(ParcelDraftField.NAME, ParcelDraftField.AUTO_RETURN), kept.dirtyFields)

        // Reload server values replaces all fields with latest baseline and clears dirty flags
        val reloaded = conflicted.reloadServerValues()
        assertFalse(reloaded.serverChangedWhileDirty)
        assertFalse(reloaded.hasDirtyFields)
        assertEquals("Other Manager Name", reloaded.name)
        assertEquals("15", reloaded.autoReturnText)
    }

    @Test
    fun serverConvergingToDraftValueDoesNotTriggerConflict() {
        val initial = parcel(name = "Original")
        val edited = ParcelEditDraft.fromParcel(initial).withName("Target Name")

        val converged = edited.reconcile(initial.copy(name = "Target Name"))

        assertFalse(converged.serverChangedWhileDirty)
        assertEquals("Target Name", converged.name)
    }

    @Test
    fun revertingFieldToBaselineClearsDirtyState() {
        val initial = parcel(name = "Original", musicUrl = "https://a.example")
        val edited = ParcelEditDraft.fromParcel(initial)
            .withName("Temp")
            .withMusicUrl("https://b.example")
        assertEquals(setOf(ParcelDraftField.NAME, ParcelDraftField.MUSIC_URL), edited.dirtyFields)

        val revertedName = edited.withName("Original")
        assertEquals(setOf(ParcelDraftField.MUSIC_URL), revertedName.dirtyFields)

        val revertedAll = revertedName.withMusicUrl("https://a.example")
        assertFalse(revertedAll.hasDirtyFields)
        assertFalse(revertedAll.serverChangedWhileDirty)
    }

    @Test
    fun crossingToNewParcelSwitchesImmediatelyWhenCleanAndPromptsWhenDirty() {
        val parcelA = parcel(localId = 10, name = "Parcel A")
        val parcelB = parcel(localId = 20, name = "Parcel B")

        // Clean draft switches immediately
        val cleanSwitched = ParcelEditDraft.fromParcel(parcelA).reconcile(parcelB)
        assertEquals(20, cleanSwitched.localId)
        assertEquals("Parcel B", cleanSwitched.name)
        assertNull(cleanSwitched.pendingParcelSwitch)

        // Dirty draft preserves local edits and records pendingParcelSwitch
        val dirtyDraft = ParcelEditDraft.fromParcel(parcelA).withName("Unsaved A")
        val pending = dirtyDraft.reconcile(parcelB)
        assertEquals(10, pending.localId)
        assertEquals("Unsaved A", pending.name)
        assertEquals(parcelB, pending.pendingParcelSwitch)

        // Keep editing dismisses the switch prompt for parcelB
        val keepEditing = pending.keepEditingAfterParcelSwitch()
        assertNull(keepEditing.pendingParcelSwitch)
        assertEquals(10, keepEditing.localId)
        assertEquals("Unsaved A", keepEditing.name)
        // Subsequent packets for the same dismissed parcelB do not re-trigger the banner
        assertNull(keepEditing.reconcile(parcelB).pendingParcelSwitch)

        // Crossing to a third parcelC re-triggers the switch banner
        val parcelC = parcel(localId = 30, name = "Parcel C")
        val pendingC = keepEditing.reconcile(parcelC)
        assertEquals(parcelC, pendingC.pendingParcelSwitch)

        // Discard and load new parcel switches cleanly
        val switched = pendingC.discardAndLoadPendingParcel()
        assertEquals(30, switched.localId)
        assertEquals("Parcel C", switched.name)
        assertFalse(switched.hasDirtyFields)
        assertNull(switched.pendingParcelSwitch)
    }

    @Test
    fun scopedClearDirtyForUpdateFlagsAndAutoReturnOnlyClearsSavedSection() {
        val initial = parcel()
        val allDirty = ParcelEditDraft.fromParcel(initial)
            .withName("New Name")
            .withDescription("New Desc")
            .withMusicUrl("https://music.new")
            .withMediaUrl("https://media.new")
            .withFlags(ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_TERRAFORM)
            .withLandingType(ParcelLandingType.LANDING_POINT)
            .withLandingLocation(Vec3(10f, 20f, 30f))
            .withLandingLookAt(Vec3(0f, 0f, 1f))
            .withAutoReturnText("90")
            .withPassPriceText("120")
            .withPassHoursText("3")

        val confirmedGeneral = initial.copy(
            name = "New Name",
            description = "New Desc",
            musicUrl = "https://music.new",
            mediaUrl = "https://media.new",
        )
        val afterGeneral = allDirty.clearDirtyForUpdateFlags(ParcelUpdateFlags.GENERAL, confirmedGeneral)
        assertFalse(afterGeneral.isDirty(ParcelDraftField.NAME))
        assertFalse(afterGeneral.isDirty(ParcelDraftField.DESCRIPTION))
        assertFalse(afterGeneral.isDirty(ParcelDraftField.MUSIC_URL))
        assertFalse(afterGeneral.isDirty(ParcelDraftField.MEDIA_URL))
        assertTrue(afterGeneral.isDirty(ParcelDraftField.AUTO_RETURN))
        assertTrue(afterGeneral.isDirty(ParcelDraftField.FLAGS))

        // Clearing only media URLs leaves name/description dirty
        val onlyMediaCleared = allDirty.clearDirtyForUpdateFlags(
            ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL,
            confirmedGeneral,
        )
        assertFalse(onlyMediaCleared.isDirty(ParcelDraftField.MUSIC_URL))
        assertFalse(onlyMediaCleared.isDirty(ParcelDraftField.MEDIA_URL))
        assertTrue(onlyMediaCleared.isDirty(ParcelDraftField.NAME))
        assertTrue(onlyMediaCleared.isDirty(ParcelDraftField.DESCRIPTION))

        val confirmedFlags = confirmedGeneral.copy(parcelFlags = ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_TERRAFORM)
        val afterFlags = afterGeneral.clearDirtyForUpdateFlags(ParcelUpdateFlags.OPTIONS_FLAGS, confirmedFlags)
        assertFalse(afterFlags.isDirty(ParcelDraftField.FLAGS))
        assertTrue(afterFlags.isDirty(ParcelDraftField.LANDING_LOCATION))

        val confirmedLanding = confirmedFlags.copy(
            landingType = ParcelLandingType.LANDING_POINT.code,
            userLocation = Vec3(10f, 20f, 30f),
            userLookAt = Vec3(0f, 0f, 1f),
        )
        val afterLanding = afterFlags.clearDirtyForUpdateFlags(ParcelUpdateFlags.LANDING, confirmedLanding)
        assertFalse(afterLanding.isDirty(ParcelDraftField.LANDING_TYPE))
        assertFalse(afterLanding.isDirty(ParcelDraftField.LANDING_LOCATION))
        assertFalse(afterLanding.isDirty(ParcelDraftField.LANDING_LOOK_AT))
        assertTrue(afterLanding.isDirty(ParcelDraftField.AUTO_RETURN))
        assertTrue(afterLanding.isDirty(ParcelDraftField.PASS_PRICE))

        val confirmedAutoReturn = confirmedLanding.copy(otherCleanTime = 90)
        val afterAutoReturn = afterLanding.clearDirtyForAutoReturn(confirmedAutoReturn)
        assertFalse(afterAutoReturn.isDirty(ParcelDraftField.AUTO_RETURN))
        assertTrue(afterAutoReturn.isDirty(ParcelDraftField.PASS_PRICE))
        assertTrue(afterAutoReturn.isDirty(ParcelDraftField.PASS_HOURS))

        val confirmedAccess = confirmedAutoReturn.copy(passPrice = 120, passHours = 3f)
        val afterAccess = afterAutoReturn.clearDirtyForUpdateFlags(ParcelUpdateFlags.ACCESS, confirmedAccess)
        assertFalse(afterAccess.hasDirtyFields)
    }

    @Test
    fun clearDirtyFieldsDelegatesToReconcileForCleanSyncAndRemainingDirtyConflicts() {
        val initial = parcel(
            name = "Old Harbor",
            musicUrl = "https://old.example/music.mp3",
            otherCleanTime = 15,
        )
        val edited = ParcelEditDraft.fromParcel(initial)
            .withName("Saved Harbor")
            .withAutoReturnText("60")

        val confirmed = initial.copy(
            name = "Saved Harbor",
            musicUrl = "https://remote.example/new.mp3",
            otherCleanTime = 30,
        )
        val afterGeneralSave = edited.clearDirtyForUpdateFlags(ParcelUpdateFlags.NAME, confirmed)

        assertFalse(afterGeneralSave.isDirty(ParcelDraftField.NAME))
        assertEquals("Saved Harbor", afterGeneralSave.name)
        assertEquals("https://remote.example/new.mp3", afterGeneralSave.musicUrl)
        assertTrue(afterGeneralSave.isDirty(ParcelDraftField.AUTO_RETURN))
        assertEquals("60", afterGeneralSave.autoReturnText)
        assertTrue(
            "Server change to remaining dirty field must set serverChangedWhileDirty",
            afterGeneralSave.serverChangedWhileDirty,
        )
        assertEquals(confirmed, afterGeneralSave.baseline)
    }

    @Test
    fun parcelRetryBoundsForPositionSnapsToFourMeterGridAndHandlesNullAndEdges() {
        assertEquals(
            ParcelSelectionBounds(124f, 124f, 128f, 128f),
            parcelRetryBoundsForPosition(null),
        )
        assertEquals(
            ParcelSelectionBounds(124f, 124f, 128f, 128f),
            parcelRetryBoundsForPosition(Vec3(Float.NaN, 10f, 20f)),
        )
        assertEquals(
            ParcelSelectionBounds(12f, 28f, 16f, 32f),
            parcelRetryBoundsForPosition(Vec3(14.7f, 31.9f, 22f)),
        )
        assertEquals(
            ParcelSelectionBounds(0f, 0f, 4f, 4f),
            parcelRetryBoundsForPosition(Vec3(-5f, -1f, 20f)),
        )
        assertEquals(
            ParcelSelectionBounds(252f, 252f, 256f, 256f),
            parcelRetryBoundsForPosition(Vec3(260f, 256f, 20f)),
        )
    }

    @Test
    fun obscureMusicAndObscureMediaPreserveDirtyEditsAcrossReconcileAndClearOnMediaSave() {
        val initial = parcel().copy(obscureMusic = false, obscureMedia = false)
        val edited = ParcelEditDraft.fromParcel(initial)
            .withObscureMusic(true)
            .withObscureMedia(true)

        assertTrue(edited.isDirty(ParcelDraftField.OBSCURE_MUSIC))
        assertTrue(edited.isDirty(ParcelDraftField.OBSCURE_MEDIA))

        // Incoming unrelated parcel update preserves unsaved privacy toggles and syncs clean fields.
        val reconciled = edited.reconcile(initial.copy(name = "Renamed By Sim"))
        assertEquals("Renamed By Sim", reconciled.name)
        assertTrue(reconciled.obscureMusic)
        assertTrue(reconciled.obscureMedia)
        assertFalse(reconciled.serverChangedWhileDirty)

        // Confirmed Media save clears OBSCURE_MUSIC and OBSCURE_MEDIA dirty state.
        val confirmed = reconciled.baseline.copy(obscureMusic = true, obscureMedia = true)
        val cleared = reconciled.clearDirtyForUpdateFlags(
            ParcelUpdateFlags.MUSIC_URL or ParcelUpdateFlags.MEDIA_URL or ParcelUpdateFlags.PARCEL_FLAGS,
            confirmed,
        )
        assertFalse(cleared.isDirty(ParcelDraftField.OBSCURE_MUSIC))
        assertFalse(cleared.isDirty(ParcelDraftField.OBSCURE_MEDIA))
        assertFalse(cleared.hasDirtyFields)
    }

    @Test
    fun parcelEditDraftSaverRoundTripsAllDirtyTrackedFieldsAndLocalId() {
        val mediaTextureId = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val snapshotId = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val baseline = parcel(localId = 42).copy(obscureMusic = false, obscureMedia = false)
        val edited = ParcelEditDraft.fromParcel(baseline)
            .withName("Custom Marina")
            .withDescription("Updated parcel bio")
            .withMusicUrl("https://stream.example/custom.mp3")
            .withMediaUrl("https://media.example/custom")
            .withMediaTextureId(mediaTextureId)
            .withMediaAutoScale(false)
            .withMediaLoop(true)
            .withMediaType("video/mp4")
            .withMediaDescription("Main stage backdrop")
            .withMediaWidthText("1024")
            .withMediaHeightText("512")
            .withObscureMusic(true)
            .withObscureMedia(true)
            .withFlags(ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_VOICE_CHAT)
            .withSearchCategory(ParcelCategory.ARTS)
            .withSnapshotId(snapshotId)
            .withLandingType(ParcelLandingType.LANDING_POINT)
            .withLandingLocation(Vec3(40f, 80f, 32f))
            .withLandingLookAt(Vec3(0f, 0f, 1f))
            .withAutoReturnText("90")
            .withPassPriceText("250")
            .withPassHoursText("6")
            .copy(serverChangedWhileDirty = true, dismissedSwitchLocalId = 99)

        val saver = parcelEditDraftSaver { baseline }
        val scope = SaverScope { true }
        val saved = with(saver) { scope.save(edited) }!!
        assertTrue(saved.isNotEmpty())
        assertTrue(
            "Bundle payload must contain only compact primitives",
            saved.all { it is Int || it is Long || it is Float || it is Boolean || it is String },
        )

        val restored = saver.restore(saved)!!
        assertEquals(42, restored.localId)
        assertEquals(baseline, restored.baseline)
        assertEquals("Custom Marina", restored.name)
        assertEquals("Updated parcel bio", restored.description)
        assertEquals("https://stream.example/custom.mp3", restored.musicUrl)
        assertEquals("https://media.example/custom", restored.mediaUrl)
        assertEquals(mediaTextureId, restored.mediaTextureId)
        assertFalse(restored.mediaAutoScale)
        assertTrue(restored.mediaLoop)
        assertEquals("video/mp4", restored.mediaType)
        assertEquals("Main stage backdrop", restored.mediaDescription)
        assertEquals("1024", restored.mediaWidthText)
        assertEquals("512", restored.mediaHeightText)
        assertTrue(restored.obscureMusic)
        assertTrue(restored.obscureMedia)
        assertEquals(ParcelFlags.ALLOW_FLY or ParcelFlags.ALLOW_VOICE_CHAT, restored.flags)
        assertEquals(ParcelCategory.ARTS, restored.searchCategory)
        assertEquals(snapshotId, restored.snapshotId)
        assertEquals(ParcelLandingType.LANDING_POINT, restored.landingType)
        assertEquals(Vec3(40f, 80f, 32f), restored.landingLocation)
        assertEquals(Vec3(0f, 0f, 1f), restored.landingLookAt)
        assertEquals("90", restored.autoReturnText)
        assertEquals("250", restored.passPriceText)
        assertEquals("6", restored.passHoursText)
        assertEquals(ParcelDraftField.entries.toSet(), restored.dirtyFields)
        assertTrue(restored.hasDirtyFields)
        assertTrue(restored.serverChangedWhileDirty)
        assertEquals(99, restored.dismissedSwitchLocalId)
    }

    @Test
    fun mediaConfigAndSearchMetadataTrackDirtyStateReconcileAndClearByFlags() {
        val mediaTexA = UUID.fromString("22222222-2222-2222-2222-222222222222")
        val mediaTexB = UUID.fromString("33333333-3333-3333-3333-333333333333")
        val snapA = UUID.fromString("44444444-4444-4444-4444-444444444444")
        val snapB = UUID.fromString("55555555-5555-5555-5555-555555555555")
        val initial = parcel().copy(
            media = ParcelMedia(
                url = "https://media.example/screen",
                mediaId = mediaTexA,
                autoScale = true,
                type = "video/mp4",
                description = "Stage",
                width = 640,
                height = 480,
                loop = false,
            ),
            category = ParcelCategory.HANGOUT.code,
            snapshotId = snapA,
        )

        val edited = ParcelEditDraft.fromParcel(initial)
            .withMediaTextureId(mediaTexB)
            .withMediaAutoScale(false)
            .withMediaLoop(true)
            .withMediaType("video/webm")
            .withMediaDescription("Updated stage")
            .withMediaWidthText("1024")
            .withMediaHeightText("512")
            .withSearchCategory(ParcelCategory.STAGE)
            .withSnapshotId(snapB)

        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_TEXTURE_ID))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_AUTO_SCALE))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_LOOP))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_TYPE))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_DESCRIPTION))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_WIDTH))
        assertTrue(edited.isDirty(ParcelDraftField.MEDIA_HEIGHT))
        assertTrue(edited.isDirty(ParcelDraftField.SEARCH_CATEGORY))
        assertTrue(edited.isDirty(ParcelDraftField.SNAPSHOT_ID))

        // Clearing Media flags clears all media fields while keeping search metadata dirty.
        val confirmedMedia = initial.copy(
            media = ParcelMedia(
                url = initial.mediaUrl,
                mediaId = mediaTexB,
                autoScale = false,
                type = "video/webm",
                description = "Updated stage",
                width = 1024,
                height = 512,
                loop = true,
            ),
        )
        val afterMediaSave = edited.clearDirtyForUpdateFlags(
            ParcelUpdateFlags.MEDIA_URL or ParcelUpdateFlags.MEDIA_ID or ParcelUpdateFlags.MEDIA_AUTO_SCALE,
            confirmedMedia,
        )
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_TEXTURE_ID))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_AUTO_SCALE))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_LOOP))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_TYPE))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_DESCRIPTION))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_WIDTH))
        assertFalse(afterMediaSave.isDirty(ParcelDraftField.MEDIA_HEIGHT))
        assertTrue(afterMediaSave.isDirty(ParcelDraftField.SEARCH_CATEGORY))
        assertTrue(afterMediaSave.isDirty(ParcelDraftField.SNAPSHOT_ID))

        // Clearing Category and Snapshot flags clears remaining dirty state.
        val confirmedSearch = confirmedMedia.copy(
            category = ParcelCategory.STAGE.code,
            snapshotId = snapB,
        )
        val afterSearchSave = afterMediaSave.clearDirtyForUpdateFlags(
            ParcelUpdateFlags.OPTIONS_FLAGS or ParcelUpdateFlags.CATEGORY or ParcelUpdateFlags.SNAPSHOT_ID,
            confirmedSearch,
        )
        assertFalse(afterSearchSave.hasDirtyFields)
    }

    @Test
    fun normalizeParcelMediaDimensionClampsToRangeAndCoercesInvalidToZero() {
        assertEquals(0, normalizeParcelMediaDimension(""))
        assertEquals(0, normalizeParcelMediaDimension("abc"))
        assertEquals(0, normalizeParcelMediaDimension("-50"))
        assertEquals(0, normalizeParcelMediaDimension("0"))
        assertEquals(1024, normalizeParcelMediaDimension(" 1024 "))
        assertEquals(2048, normalizeParcelMediaDimension("2048"))
        assertEquals(2048, normalizeParcelMediaDimension("9999"))
    }

    @Test
    fun parcelEditDraftSaverHandlesNullAndReconcilesBaselineOnRestore() {
        val initial = parcel(localId = 19, name = "Old Name", description = "Old Desc", otherCleanTime = 10)
        val edited = ParcelEditDraft.fromParcel(initial).withName("Draft Name")
        val newerLive = initial.copy(description = "Server Updated Desc", otherCleanTime = 25)

        val scope = SaverScope { true }
        val nullSaver = parcelEditDraftSaver { null }
        val savedNull = with(nullSaver) { scope.save(null) }!!
        assertNull(nullSaver.restore(savedNull))

        val savedDirty = with(nullSaver) { scope.save(edited) }!!
        // Cold restore with null provider preserves dirty draft until reconcile(newerLive) arrives
        val coldRestored = nullSaver.restore(savedDirty)!!
        assertEquals(19, coldRestored.localId)
        assertEquals("Draft Name", coldRestored.name)
        assertEquals(setOf(ParcelDraftField.NAME), coldRestored.dirtyFields)

        val reconciledAfterCold = coldRestored.reconcile(newerLive)
        assertEquals(newerLive, reconciledAfterCold.baseline)
        assertEquals("Draft Name", reconciledAfterCold.name)
        assertEquals("Server Updated Desc", reconciledAfterCold.description)
        assertEquals("25", reconciledAfterCold.autoReturnText)
        assertEquals(setOf(ParcelDraftField.NAME), reconciledAfterCold.dirtyFields)

        // Warm restore with live provider immediately syncs clean fields and keeps dirty fields
        val warmSaver = parcelEditDraftSaver { newerLive }
        val warmRestored = warmSaver.restore(savedDirty)!!
        assertEquals(newerLive, warmRestored.baseline)
        assertEquals("Draft Name", warmRestored.name)
        assertEquals("Server Updated Desc", warmRestored.description)
        assertEquals("25", warmRestored.autoReturnText)
        assertEquals(setOf(ParcelDraftField.NAME), warmRestored.dirtyFields)
    }
}
