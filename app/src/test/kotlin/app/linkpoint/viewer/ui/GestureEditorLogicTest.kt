package app.linkpoint.viewer.ui

import app.linkpoint.core.model.InventoryFolder
import app.linkpoint.core.model.InventoryItem
import app.linkpoint.core.model.InventoryPermissions
import app.linkpoint.core.model.InventoryState
import app.linkpoint.core.tools.GestureAsset
import app.linkpoint.core.tools.GestureStep
import app.linkpoint.viewer.R
import app.linkpoint.viewer.ui.components.LocaleFormatters
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicReference

class GestureEditorLogicTest {

    private val rootId = UUID.fromString("00000000-0000-4000-8000-000000000001")
    private val gesturesFolderId = UUID.fromString("00000000-0000-4000-8000-000000000021")
    private val libraryRootId = UUID.fromString("00000000-0000-4000-8000-000000000099")
    private val libraryGesturesId = UUID.fromString("00000000-0000-4000-8000-000000000098")

    @Test
    fun resolveReadOnlyReasonBlocksLibraryAndNoModifyItems() {
        val modItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = gesturesFolderId,
            name = "Wave",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
            ownerMask = InventoryPermissions.PERM_ALL,
        )
        assertNull(GestureEditorLogic.resolveReadOnlyReason(modItem, isLibraryItem = false))
        assertEquals(
            GestureReadOnlyReason.LIBRARY_ITEM,
            GestureEditorLogic.resolveReadOnlyReason(modItem, isLibraryItem = true),
        )

        val noModItem = modItem.copy(ownerMask = InventoryPermissions.PERM_COPY)
        val reason = GestureEditorLogic.resolveReadOnlyReason(noModItem, isLibraryItem = false)
        assertEquals(GestureReadOnlyReason.NO_MODIFY_PERMISSION, reason)
        assertEquals(R.string.world_gesture_editor_readonly_no_modify, reason!!.messageRes)
    }

    @Test
    fun resolveTargetGestureFolderPrefersNonLibraryGesturesSystemFolder() {
        val inv = InventoryState(
            rootId = rootId,
            libraryRootId = libraryRootId,
            folders = mapOf(
                libraryRootId to InventoryFolder(libraryRootId, UUID(0, 0), "Library", 8, 1),
                libraryGesturesId to InventoryFolder(libraryGesturesId, libraryRootId, "Gestures", 21, 1),
                rootId to InventoryFolder(rootId, UUID(0, 0), "My Inventory", 8, 1),
                gesturesFolderId to InventoryFolder(gesturesFolderId, rootId, "Gestures", 21, 1),
            ),
        )
        assertEquals(gesturesFolderId, GestureEditorLogic.resolveTargetGestureFolderId(inv))
    }

    @Test
    fun buildAssetPreservesKeyAndMaskAndEnforcesLimits() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = gesturesFolderId,
            name = "Existing",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val initial = GestureAsset(version = 2, key = 114, mask = 2, trigger = "/old", replaceWith = "", steps = emptyList())
        val mode = GestureEditMode.Edit(item = item, initialAsset = initial, initiallyActive = true)
        val steps = (0 until 70).map { GestureStep.Chat("msg $it") } +
            listOf(GestureStep.Wait(waitSeconds = 100f, waitForAnimations = false, waitForTime = true))

        val built = GestureEditorLogic.buildAsset(
            mode = mode,
            trigger = "/new\ntrigger",
            replaceWith = "line1\r\nline2",
            steps = steps,
        )
        assertEquals(114, built.key)
        assertEquals(2, built.mask)
        assertEquals("/new trigger", built.trigger)
        assertEquals("line1 line2", built.replaceWith)
        assertEquals(GestureEditorLogic.MAX_STEPS, built.steps.size)
    }

    @Test
    fun stepMutationsSupportAddUpdateReorderRemoveAndCapAt64() {
        var steps = emptyList<GestureStep>()
        val s1 = GestureStep.Chat("one")
        val s2 = GestureStep.Wait(2f, waitForAnimations = false, waitForTime = true)
        val s3 = GestureStep.Chat("three")

        steps = GestureEditorLogic.addStep(steps, s1)
        steps = GestureEditorLogic.addStep(steps, s2)
        steps = GestureEditorLogic.addStep(steps, s3)
        assertEquals(listOf(s1, s2, s3), steps)

        steps = GestureEditorLogic.moveStep(steps, 0, 2)
        assertEquals(listOf(s2, s3, s1), steps)

        val s2Updated = GestureStep.Wait(50f, waitForAnimations = true, waitForTime = true)
        steps = GestureEditorLogic.updateStep(steps, 0, s2Updated)
        assertEquals(GestureStep.Wait(30f, waitForAnimations = true, waitForTime = true), steps[0])

        steps = GestureEditorLogic.removeStep(steps, 1)
        assertEquals(2, steps.size)

        repeat(70) { idx ->
            steps = GestureEditorLogic.addStep(steps, GestureStep.Chat("extra $idx"))
        }
        assertEquals(GestureEditorLogic.MAX_STEPS, steps.size)
    }

    @Test
    fun dismissActionBlocksWhileSavingAndConfirmsWhenDirty() {
        assertEquals(
            GestureEditorDismissAction.BLOCK,
            GestureEditorLogic.dismissAction(saving = true, hasUnsavedEdits = false),
        )
        assertEquals(
            GestureEditorDismissAction.CONFIRM_DISCARD,
            GestureEditorLogic.dismissAction(saving = false, hasUnsavedEdits = true),
        )
        assertEquals(
            GestureEditorDismissAction.DISMISS,
            GestureEditorLogic.dismissAction(saving = false, hasUnsavedEdits = false),
        )
    }

    @Test
    fun filterPickerItemsFiltersByAssetTypeAndQuery() {
        val anim = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Happy Wave",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "Wave hand",
            assetId = UUID.randomUUID(),
        )
        val sound = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Bell Chime",
            assetType = InventoryActionLogic.ASSET_SOUND,
            invType = 1,
            description = "Friendly chime",
            assetId = UUID.randomUUID(),
        )
        val noAssetAnim = anim.copy(id = UUID.randomUUID(), name = "Broken Anim", assetId = null)

        val animResults = GestureEditorLogic.filterPickerItems(
            items = listOf(anim, sound, noAssetAnim),
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            query = "wave",
        )
        assertEquals(listOf(anim), animResults)

        val soundResults = GestureEditorLogic.filterPickerItems(
            items = listOf(anim, sound, noAssetAnim),
            assetType = InventoryActionLogic.ASSET_SOUND,
            query = "",
        )
        assertEquals(listOf(sound), soundResults)
    }

    @Test
    fun readOnlyModeNeverAllowsSavingOrReportsUnsavedEdits() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = libraryGesturesId,
            name = "Library Wave",
            assetType = 21,
            invType = 20,
            description = "Built-in",
            assetId = UUID.randomUUID(),
        )
        val mode = GestureEditMode.Edit(
            item = item,
            initialAsset = GestureAsset(trigger = "/wave"),
            initiallyActive = false,
            readOnly = true,
            readOnlyReason = GestureReadOnlyReason.LIBRARY_ITEM,
        )
        assertFalse(
            GestureEditorLogic.hasUnsavedEdits(
                mode = mode,
                name = item.name,
                description = "changed",
                trigger = "/changed",
                replaceWith = "",
                steps = listOf(GestureStep.Chat("hi")),
                active = true,
            ),
        )
        assertFalse(
            GestureEditorLogic.canSave(
                mode = mode,
                name = item.name,
                hasUnsavedEdits = true,
                saving = false,
                steps = emptyList(),
            ),
        )
    }

    @Test
    fun stepSummaryFormatsWaitSecondsUsingActiveLocaleAndTemplates() {
        val fractionalWait = GestureStep.Wait(waitSeconds = 1.5f, waitForAnimations = false, waitForTime = true)
        assertEquals("1.5s", GestureEditorLogic.stepSummary(fractionalWait, locale = Locale.US))
        assertEquals("1,5s", GestureEditorLogic.stepSummary(fractionalWait, locale = Locale.GERMANY))
        assertEquals(
            "1,5 s",
            GestureEditorLogic.stepSummary(
                step = fractionalWait,
                secondsTemplate = "%1\$s s",
                locale = Locale.GERMANY,
            ),
        )

        val wholeWaitAndAnim = GestureStep.Wait(waitSeconds = 2.0f, waitForAnimations = true, waitForTime = true)
        assertEquals(
            "2 s + Bis Animationen enden",
            GestureEditorLogic.stepSummary(
                step = wholeWaitAndAnim,
                secondsTemplate = "%1\$s s",
                untilAnimationsLabel = "Bis Animationen enden",
                locale = Locale.GERMANY,
            ),
        )

        // Comma-decimal round-trip via LocaleFormatters.parseDecimalFloat
        val formattedDe = LocaleFormatters.formatTrimmedDecimal(1.5, maxDecimals = 1, locale = Locale.GERMANY)
        assertEquals("1,5", formattedDe)
        assertEquals(1.5f, LocaleFormatters.parseDecimalFloat(formattedDe, locale = Locale.GERMANY))
    }

    @Test
    fun hasUnsavedEditsRespectsLocalizedDefaultGestureName() {
        val createMode = GestureEditMode.Create(folderId = gesturesFolderId)
        assertFalse(
            GestureEditorLogic.hasUnsavedEdits(
                mode = createMode,
                name = "Neue Geste",
                description = "",
                trigger = "",
                replaceWith = "",
                steps = emptyList(),
                active = false,
                defaultNewGestureName = "Neue Geste",
            ),
        )
        assertTrue(
            GestureEditorLogic.hasUnsavedEdits(
                mode = createMode,
                name = "Meine Geste",
                description = "",
                trigger = "",
                replaceWith = "",
                steps = emptyList(),
                active = false,
                defaultNewGestureName = "Neue Geste",
            ),
        )
    }

    @Test
    fun filterPickerItemsSortsUsingLocaleCollator() {
        val zItem = InventoryItem(
            id = UUID.randomUUID(),
            parentId = rootId,
            name = "Zebra",
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            invType = 19,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val aUmlaut = zItem.copy(id = UUID.randomUUID(), name = "Äpfel", assetId = UUID.randomUUID())
        val bItem = zItem.copy(id = UUID.randomUUID(), name = "Banane", assetId = UUID.randomUUID())

        val sortedDe = GestureEditorLogic.filterPickerItems(
            items = listOf(zItem, bItem, aUmlaut),
            assetType = InventoryActionLogic.ASSET_ANIMATION,
            query = "",
            locale = Locale.GERMANY,
        )
        assertEquals(listOf("Äpfel", "Banane", "Zebra"), sortedDe.map { it.name })
    }

    @Test
    fun stepTypeLabelResMapsAllGestureStepKinds() {
        assertEquals(
            R.string.world_gesture_editor_step_start_animation,
            GestureEditorLogic.stepTypeLabelRes(GestureStep.Animation("w", UUID.randomUUID(), stop = false)),
        )
        assertEquals(
            R.string.world_gesture_editor_step_stop_animation,
            GestureEditorLogic.stepTypeLabelRes(GestureStep.Animation("w", UUID.randomUUID(), stop = true)),
        )
        assertEquals(
            R.string.world_gesture_editor_step_sound,
            GestureEditorLogic.stepTypeLabelRes(GestureStep.Sound("s", UUID.randomUUID())),
        )
        assertEquals(
            R.string.world_gesture_editor_step_chat,
            GestureEditorLogic.stepTypeLabelRes(GestureStep.Chat("hi")),
        )
        assertEquals(
            R.string.world_gesture_editor_step_wait,
            GestureEditorLogic.stepTypeLabelRes(GestureStep.Wait(1f)),
        )
    }

    @Test
    fun validateWaitSecondsAcceptsRangeAndRejectsInvalidInputs() {
        val zero = GestureEditorLogic.validateWaitSeconds("0", locale = Locale.US)
        assertTrue(zero.isValid)
        assertEquals(0f, zero.seconds)
        assertNull(zero.error)

        val fractional = GestureEditorLogic.validateWaitSeconds(" 2.5 ", locale = Locale.US)
        assertTrue(fractional.isValid)
        assertEquals(2.5f, fractional.seconds)
        assertNull(fractional.error)

        val germanFractional = GestureEditorLogic.validateWaitSeconds(" 2,5 ", locale = Locale.GERMANY)
        assertTrue(germanFractional.isValid)
        assertEquals(2.5f, germanFractional.seconds)
        assertNull(germanFractional.error)

        val max = GestureEditorLogic.validateWaitSeconds("30", locale = Locale.US)
        assertTrue(max.isValid)
        assertEquals(30f, max.seconds)
        assertNull(max.error)

        for (invalid in listOf("", "   ", "abc", "-1", "45", "NaN", "Infinity")) {
            val result = GestureEditorLogic.validateWaitSeconds(invalid, locale = Locale.US)
            assertFalse("Expected '$invalid' to be invalid", result.isValid)
            assertNull("Expected '$invalid' to have null seconds", result.seconds)
            assertNotNull("Expected '$invalid' to produce an error", result.error)
        }
    }

    @Test
    fun restoreStepReinsertsAtOriginalIndexAndClampsSafely() {
        val first = GestureStep.Chat("First")
        val second = GestureStep.Chat("Second")
        val third = GestureStep.Chat("Third")
        val initial = listOf(first, second, third)

        val afterDelete = GestureEditorLogic.removeStep(initial, 1)
        assertEquals(listOf(first, third), afterDelete)

        val restored = GestureEditorLogic.restoreStep(afterDelete, DeletedGestureStep(second, index = 1))
        assertEquals(initial, restored)

        val clamped = GestureEditorLogic.restoreStep(listOf(first), DeletedGestureStep(third, index = 9))
        assertEquals(listOf(first, third), clamped)

        val full = (0 until GestureEditorLogic.MAX_STEPS).map { GestureStep.Chat("step $it") }
        assertEquals(full, GestureEditorLogic.restoreStep(full, DeletedGestureStep(first, index = 0)))
    }

    @Test
    fun filterPickerItemsOffMainThreadRunsOnSuppliedDispatcherAndMatchesSyncOutput() = runBlocking {
        val folderCount = 20
        val itemsPerFolder = 1_000
        val itemsByFolder = LinkedHashMap<UUID, List<InventoryItem>>(folderCount)
        for (f in 0 until folderCount) {
            val folderId = UUID(810L, f.toLong())
            val list = ArrayList<InventoryItem>(itemsPerFolder)
            for (i in 0 until itemsPerFolder) {
                val assetType = when (i % 4) {
                    0 -> InventoryActionLogic.ASSET_ANIMATION
                    1 -> InventoryActionLogic.ASSET_SOUND
                    else -> InventoryActionLogic.ASSET_OBJECT
                }
                val name = when {
                    i == 0 && f == 0 -> "Äpfel Wave"
                    i == 4 && f == 0 -> "Banane Wave"
                    i == 8 && f == 0 -> "Zebra Wave"
                    i % 200 == 0 -> "Dance Wave $f-$i"
                    i % 200 == 1 -> "Chime Bell $f-$i"
                    else -> "Asset $f-$i"
                }
                val _ = list.add(
                    InventoryItem(
                        id = UUID(811L + f.toLong(), i.toLong()),
                        parentId = folderId,
                        name = name,
                        assetType = assetType,
                        invType = if (assetType == InventoryActionLogic.ASSET_ANIMATION) 19 else 1,
                        description = if (i % 400 == 1) "Friendly WAVE sound" else "",
                        assetId = UUID(850L + f.toLong(), i.toLong()),
                    ),
                )
            }
            itemsByFolder[folderId] = list
        }

        val callerThread = Thread.currentThread().name
        val workerThread = AtomicReference<String?>(null)
        val executor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "gesture-picker-offload-worker")
        }
        val dispatcher = Executor { command ->
            executor.execute {
                workerThread.set(Thread.currentThread().name)
                command.run()
            }
        }.asCoroutineDispatcher()
        try {
            val projectedAnims = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
                items = itemsByFolder,
                assetType = InventoryActionLogic.ASSET_ANIMATION,
                dispatcher = dispatcher,
                locale = Locale.GERMANY,
            )
            assertEquals("gesture-picker-offload-worker", workerThread.get())
            assertNotEquals(callerThread, workerThread.get())
            assertEquals(5_000, projectedAnims.size)

            val expectedAnimResults = GestureEditorLogic.filterPickerItems(
                items = projectedAnims,
                assetType = InventoryActionLogic.ASSET_ANIMATION,
                query = "wave",
                locale = Locale.GERMANY,
            )
            workerThread.set(null)
            val actualAnimResults = GestureEditorLogic.filterPickerItemsOffMainThread(
                items = projectedAnims,
                assetType = InventoryActionLogic.ASSET_ANIMATION,
                query = "wave",
                dispatcher = dispatcher,
                locale = Locale.GERMANY,
            )
            assertEquals(expectedAnimResults, actualAnimResults)
            assertEquals("gesture-picker-offload-worker", workerThread.get())
            assertEquals("Äpfel Wave", actualAnimResults.first().name)

            val projectedSounds = InventoryActionLogic.projectItemsByAssetTypeOffMainThread(
                items = itemsByFolder,
                assetType = InventoryActionLogic.ASSET_SOUND,
                dispatcher = dispatcher,
                locale = Locale.US,
            )
            assertEquals(5_000, projectedSounds.size)
            val expectedSoundResults = GestureEditorLogic.filterPickerItems(
                items = projectedSounds,
                assetType = InventoryActionLogic.ASSET_SOUND,
                query = "wave",
                locale = Locale.US,
            )
            workerThread.set(null)
            val actualSoundResults = GestureEditorLogic.filterPickerItemsOffMainThread(
                items = projectedSounds,
                assetType = InventoryActionLogic.ASSET_SOUND,
                query = "wave",
                dispatcher = dispatcher,
                locale = Locale.US,
            )
            assertEquals(expectedSoundResults, actualSoundResults)
            assertTrue(actualSoundResults.isNotEmpty())
            assertEquals("gesture-picker-offload-worker", workerThread.get())
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun buildAssetAndHasUnsavedEditsHandleHotkeyAssignmentClearingAndLegacyKeys() {
        val item = InventoryItem(
            id = UUID.randomUUID(),
            parentId = gesturesFolderId,
            name = "Legacy Gesture",
            assetType = 21,
            invType = 20,
            description = "",
            assetId = UUID.randomUUID(),
        )
        val legacyInitial = GestureAsset(
            version = 2,
            key = 113,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
            trigger = "/legacy",
        )
        val editMode = GestureEditMode.Edit(item = item, initialAsset = legacyInitial, initiallyActive = true)

        // Untouched legacy key is not dirty and round-trips safely
        assertFalse(
            GestureEditorLogic.hasUnsavedEdits(
                mode = editMode,
                name = item.name,
                description = "",
                trigger = "/legacy",
                replaceWith = "",
                steps = emptyList(),
                active = true,
                key = 113,
                mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
            ),
        )
        val preserved = GestureEditorLogic.buildAsset(
            mode = editMode,
            trigger = "/legacy",
            replaceWith = "",
            steps = emptyList(),
            key = 113,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_CONTROL,
        )
        assertEquals(113, preserved.key)
        assertEquals(app.linkpoint.core.tools.GestureEngine.MASK_CONTROL, preserved.mask)

        // Updating hotkey marks dirty and writes new key/mask
        assertTrue(
            GestureEditorLogic.hasUnsavedEdits(
                mode = editMode,
                name = item.name,
                description = "",
                trigger = "/legacy",
                replaceWith = "",
                steps = emptyList(),
                active = true,
                key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
                mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
            ),
        )
        val updated = GestureEditorLogic.buildAsset(
            mode = editMode,
            trigger = "/legacy",
            replaceWith = "",
            steps = emptyList(),
            key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
        )
        assertEquals(app.linkpoint.core.tools.GestureEngine.KEY_F5, updated.key)
        assertEquals(app.linkpoint.core.tools.GestureEngine.MASK_SHIFT, updated.mask)

        // Clearing key forces mask to 0
        val cleared = GestureEditorLogic.buildAsset(
            mode = editMode,
            trigger = "/legacy",
            replaceWith = "",
            steps = emptyList(),
            key = app.linkpoint.core.tools.GestureEngine.KEY_NONE,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
        )
        assertEquals(0, cleared.key)
        assertEquals(0, cleared.mask)
    }

    @Test
    fun findHotkeyConflictsDetectsOtherActiveGesturesAndWorldActionsWhileExcludingSelf() {
        val selfId = UUID.randomUUID()
        val otherId = UUID.randomUUID()
        val activeGestures = listOf(
            app.linkpoint.core.tools.ActiveGesture(
                itemId = selfId,
                assetId = UUID.randomUUID(),
                name = "Self Gesture",
                loaded = true,
                key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
                mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
            ),
            app.linkpoint.core.tools.ActiveGesture(
                itemId = otherId,
                assetId = UUID.randomUUID(),
                name = "Other Gesture",
                loaded = true,
                key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
                mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
            ),
        )
        val keyBindings = mapOf(
            app.linkpoint.viewer.input.WorldAction.TOGGLE_FLY to listOf(
                app.linkpoint.viewer.input.KeyChord(
                    keyCode = android.view.KeyEvent.KEYCODE_F5,
                    shift = true,
                ),
            ),
        )

        val conflicts = GestureEditorLogic.findHotkeyConflicts(
            key = app.linkpoint.core.tools.GestureEngine.KEY_F5,
            mask = app.linkpoint.core.tools.GestureEngine.MASK_SHIFT,
            editingItemId = selfId,
            activeGestures = activeGestures,
            keyBindings = keyBindings,
        )
        assertEquals(2, conflicts.size)
        assertTrue(conflicts.any { it is GestureHotkeyConflict.ActiveGestureConflict && it.gesture.itemId == otherId })
        assertTrue(conflicts.any { it is GestureHotkeyConflict.WorldActionConflict && it.action == app.linkpoint.viewer.input.WorldAction.TOGGLE_FLY })

        // Unbound or legacy keys produce no conflicts
        assertTrue(
            GestureEditorLogic.findHotkeyConflicts(
                key = app.linkpoint.core.tools.GestureEngine.KEY_NONE,
                mask = 0,
                editingItemId = selfId,
                activeGestures = activeGestures,
                keyBindings = keyBindings,
            ).isEmpty(),
        )
    }
}
