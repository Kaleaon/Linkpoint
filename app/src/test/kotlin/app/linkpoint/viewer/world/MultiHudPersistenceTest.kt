package app.linkpoint.viewer.world

import android.content.SharedPreferences
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.scene.AttachmentPoint
import app.linkpoint.core.scene.PCode
import app.linkpoint.core.scene.Quat
import app.linkpoint.core.scene.SceneStore
import app.linkpoint.core.scene.SimObject
import app.linkpoint.core.scene.Vec3
import app.linkpoint.viewer.data.MultiHudStateCodec
import app.linkpoint.viewer.data.Prefs
import app.linkpoint.viewer.world.shared.SharedHudControlCoordinator
import app.linkpoint.viewer.world.shared.SharedWornHudTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

private class HudPersistenceTestSharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()
    var editCommitCount = 0

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)
    override fun getString(key: String?, defValue: String?): String? = (data[key] as? String) ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = (data[key] as? Set<String>)?.toMutableSet() ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = (data[key] as? Int) ?: defValue
    override fun getLong(key: String?, defValue: Long): Long = (data[key] as? Long) ?: defValue
    override fun getFloat(key: String?, defValue: Float): Float = (data[key] as? Float) ?: defValue
    override fun getBoolean(key: String?, defValue: Boolean): Boolean = (data[key] as? Boolean) ?: defValue
    override fun contains(key: String?): Boolean = data.containsKey(key)

    override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
        private val staged = LinkedHashMap<String, Any?>()
        private val removals = HashSet<String>()
        private var clearAll = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor = apply {
            if (value == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = value
            }
        }

        override fun putStringSet(key: String, values: MutableSet<String>?): SharedPreferences.Editor = apply {
            if (values == null) {
                removals += key
            } else {
                removals -= key
                staged[key] = values.toSet()
            }
        }

        override fun putInt(key: String, value: Int): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putLong(key: String, value: Long): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putFloat(key: String, value: Float): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor = apply {
            removals -= key
            staged[key] = value
        }

        override fun remove(key: String): SharedPreferences.Editor = apply {
            staged.remove(key)
            removals += key
        }

        override fun clear(): SharedPreferences.Editor = apply {
            clearAll = true
            staged.clear()
            removals.clear()
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            editCommitCount++
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(
        listener: SharedPreferences.OnSharedPreferenceChangeListener?,
    ) = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class MultiHudPersistenceTest {

    private fun createCoordinator(
        scene: SceneStore,
        multiHudState: MultiHudState,
        onHudStateMutated: (Boolean) -> Unit = {},
    ): SharedHudControlCoordinator = SharedHudControlCoordinator(
        multiHudState = multiHudState,
        wornHudTracker = SharedWornHudTracker(scene) { null },
        isDestroyed = { false },
        isStereoPreviewEnabled = { false },
        isDiagnosticPickMode = { false },
        surfaceProvider = { null },
        invalidateVirtualNodes = {},
        performHaptic = { _, _ -> },
        focusedHudNodeProvider = { null },
        surfaceSizeProvider = { 1080 to 1920 },
        pickAt = { _, _, _, _ -> null },
        pickHud = { _, _, _, _, _ -> null },
        onTap = { _, _, _, _ -> app.linkpoint.viewer.world.shared.HudTapOutcome.MISS },
        activateVirtualPrim = { _, _, _, _, _ -> false },
        beginTouchObject = { _, _, _, _, _, _, _ -> false },
        updateTouchObject = { _, _, _, _, _, _, _ -> },
        endTouchObject = { _, _, _, _, _, _, _ -> },
        onHudStateMutated = onHudStateMutated,
    )

    private fun putWornHud(
        scene: SceneStore,
        ownLocalId: Long,
        localId: Long,
        attachItemId: UUID?,
        fullId: UUID? = UUID.randomUUID(),
    ) {
        scene.putForTest(
            SimObject(
                localId = localId,
                fullId = fullId,
                parentId = ownLocalId,
                pcode = PCode.PRIM,
                attachmentPoint = AttachmentPoint.HUD_TOP_LEFT,
                attachItemId = attachItemId,
                position = Vec3.ZERO,
                rotation = Quat.IDENTITY,
                scale = Vec3(0.05f, 0.2f, 0.2f),
            ),
        )
    }

    // ---- 1. Codec round-trips, corruption, future versions, non-finite floats, LRU cap ----

    @Test
    fun codecRoundTripsAttachItemAndObjectUuidWhileSkippingLocalAndDefaultEntries() {
        val attachId = UUID.randomUUID()
        val objectId = UUID.randomUUID()
        val defaultAttachId = UUID.randomUUID()
        val entries = listOf(
            PersistedHudEntry(
                key = HudStableKey.AttachItem(attachId),
                scaleFactor = 1.45f,
                offsetX = 0.22f,
                offsetY = -0.18f,
                hidden = false,
            ),
            PersistedHudEntry(
                key = HudStableKey.ObjectUuid(objectId),
                scaleFactor = 0.85f,
                offsetX = -0.10f,
                offsetY = 0.35f,
                hidden = true,
            ),
            PersistedHudEntry(
                key = HudStableKey.Local(999L),
                scaleFactor = 1.80f,
                offsetX = 0.40f,
                offsetY = 0.40f,
                hidden = true,
            ),
            PersistedHudEntry(
                key = HudStableKey.AttachItem(defaultAttachId),
                scaleFactor = 1.0f,
                offsetX = 0f,
                offsetY = 0f,
                hidden = false,
            ),
            PersistedHudEntry(
                key = HudStableKey.AttachItem(UUID(0L, 0L)),
                scaleFactor = 1.5f,
                hidden = true,
            ),
        )

        val encoded = MultiHudStateCodec.encode(entries)
        val decoded = MultiHudStateCodec.decode(encoded)

        assertEquals(2, decoded.size)
        assertEquals(HudStableKey.AttachItem(attachId), decoded[0].key)
        assertEquals(1.45f, decoded[0].scaleFactor, 1e-4f)
        assertEquals(0.22f, decoded[0].offsetX, 1e-4f)
        assertEquals(-0.18f, decoded[0].offsetY, 1e-4f)
        assertFalse(decoded[0].hidden)

        assertEquals(HudStableKey.ObjectUuid(objectId), decoded[1].key)
        assertEquals(0.85f, decoded[1].scaleFactor, 1e-4f)
        assertEquals(-0.10f, decoded[1].offsetX, 1e-4f)
        assertEquals(0.35f, decoded[1].offsetY, 1e-4f)
        assertTrue(decoded[1].hidden)
    }

    @Test
    fun codecFailsOpenOnCorruptJsonFutureSchemaVersionsAndNonFiniteFloats() {
        assertTrue(MultiHudStateCodec.decode(null).isEmpty())
        assertTrue(MultiHudStateCodec.decode("").isEmpty())
        assertTrue(MultiHudStateCodec.decode("{not-valid-json").isEmpty())
        assertTrue(MultiHudStateCodec.decode("[]").isEmpty())
        assertTrue(MultiHudStateCodec.decode("""{"v":1}""").isEmpty())

        // Future schema version must fail open without crashing.
        val futurePayload = buildJsonObject {
            put("v", MultiHudStateCodec.SCHEMA_VERSION + 1)
            put(
                "entries",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("kind", "attach_item")
                            put("id", UUID.randomUUID().toString())
                            put("scale", 1.5)
                            put("hidden", true)
                        },
                    )
                },
            )
        }.toString()
        assertTrue(MultiHudStateCodec.decode(futurePayload).isEmpty())

        // Non-finite floats in encode/decode sanitize to safe defaults; invalid entries are skipped.
        val validId = UUID.randomUUID()
        val encodedNonFinite = MultiHudStateCodec.encode(
            listOf(
                PersistedHudEntry(
                    key = HudStableKey.AttachItem(validId),
                    scaleFactor = Float.NaN,
                    offsetX = Float.POSITIVE_INFINITY,
                    offsetY = Float.NEGATIVE_INFINITY,
                    hidden = true,
                ),
            ),
        )
        val decodedNonFinite = MultiHudStateCodec.decode(encodedNonFinite)
        assertEquals(1, decodedNonFinite.size)
        assertEquals(1f, decodedNonFinite[0].scaleFactor, 1e-4f)
        assertEquals(0f, decodedNonFinite[0].offsetX, 1e-4f)
        assertEquals(0f, decodedNonFinite[0].offsetY, 1e-4f)
        assertTrue(decodedNonFinite[0].hidden)

        // Malformed entry values (NaN string, out-of-range numbers, unknown kind, bad UUID).
        val mixedPayload = buildJsonObject {
            put("v", 1)
            put(
                "entries",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("kind", "local")
                            put("id", validId.toString())
                            put("hidden", true)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("kind", "attach_item")
                            put("id", "not-a-uuid")
                            put("hidden", true)
                        },
                    )
                    add(
                        buildJsonObject {
                            put("kind", "attach_item")
                            put("id", validId.toString())
                            put("scale", "NaN")
                            put("offsetX", 99.0)
                            put("offsetY", -99.0)
                            put("hidden", false)
                        },
                    )
                },
            )
        }.toString()
        val decodedMixed = MultiHudStateCodec.decode(mixedPayload)
        assertEquals(1, decodedMixed.size)
        assertEquals(1f, decodedMixed[0].scaleFactor, 1e-4f)
        assertEquals(MultiHudState.DEFAULT_HUD_OFFSET_MAX, decodedMixed[0].offsetX, 1e-4f)
        assertEquals(-MultiHudState.DEFAULT_HUD_OFFSET_MAX, decodedMixed[0].offsetY, 1e-4f)
    }

    @Test
    fun codecEnforcesDeterministicLruCapEvictingOldestEntriesFirst() {
        val total = MultiHudStateCodec.MAX_HUD_ENTRIES + 20
        val uuids = List(total) { UUID.randomUUID() }
        val entries = uuids.mapIndexed { idx, id ->
            PersistedHudEntry(
                key = HudStableKey.AttachItem(id),
                scaleFactor = 1.2f,
                offsetX = (idx % 10) * 0.05f,
                hidden = idx % 2 == 0,
            )
        }

        val decoded = MultiHudStateCodec.decode(MultiHudStateCodec.encode(entries))
        assertEquals(MultiHudStateCodec.MAX_HUD_ENTRIES, decoded.size)
        // Oldest 20 entries must be evicted; newest 128 preserved in exact order.
        val expectedKeys = uuids.drop(20).map { HudStableKey.AttachItem(it) }
        assertEquals(expectedKeys, decoded.map { it.key })
    }

    // ---- 2. MultiHudState key upgrades, LRU eviction, and snapshot suppression isolation ----

    @Test
    fun localToAttachItemKeyUpgradeMigratesOverridesIntoDurableExportAndBumpsDurableRevision() {
        val state = MultiHudState()
        val attachId = UUID.randomUUID()

        assertTrue(state.reconcileWornHuds(listOf(WornHudIdentity(localId = 101L))))
        val revBeforeLocalEdit = state.durableStateRevision
        state.focusForEdit(101L)
        state.adjustScale(0.30f)
        state.nudgeOffset(0.15f, -0.10f)
        // Local-only edit is not yet durable.
        assertEquals(revBeforeLocalEdit, state.durableStateRevision)
        assertTrue(state.exportPersistedEntries().isEmpty())

        // AttachItemID arrives -> upgrades Local(101) -> AttachItem(attachId) and marks durable dirty.
        assertFalse(
            state.reconcileWornHuds(
                listOf(WornHudIdentity(localId = 101L, attachItemId = attachId, fullId = UUID.randomUUID())),
            ),
        )
        assertTrue(state.durableStateRevision > revBeforeLocalEdit)
        val exported = state.exportPersistedEntries()
        assertEquals(1, exported.size)
        assertEquals(HudStableKey.AttachItem(attachId), exported[0].key)
        assertEquals(1.30f, exported[0].scaleFactor, 1e-4f)
        assertEquals(0.15f, exported[0].offsetX, 1e-4f)
        assertEquals(-0.10f, exported[0].offsetY, 1e-4f)
        assertFalse(exported[0].hidden)
    }

    @Test
    fun multiHudStateLruEvictionEvictsOldestDetachedOverridesWhileRetainingActiveWornHuds() {
        val state = MultiHudState(maxPersistedEntries = 3)
        val id1 = UUID.randomUUID()
        val id2 = UUID.randomUUID()
        val id3 = UUID.randomUUID()
        val id4 = UUID.randomUUID()

        // Hydrate 3 detached durable overrides (id1 oldest -> id3 newest).
        assertTrue(
            state.hydratePersistedEntries(
                listOf(
                    PersistedHudEntry(HudStableKey.AttachItem(id1), scaleFactor = 1.1f),
                    PersistedHudEntry(HudStableKey.AttachItem(id2), scaleFactor = 1.2f),
                    PersistedHudEntry(HudStableKey.AttachItem(id3), scaleFactor = 1.3f),
                ),
            ),
        )
        // Wear id1 (refreshes recency) and id4, then customize id4 -> id2 (oldest detached) should evict.
        assertTrue(
            state.reconcileWornHuds(
                listOf(
                    WornHudIdentity(localId = 1L, attachItemId = id1),
                    WornHudIdentity(localId = 4L, attachItemId = id4),
                ),
            ),
        )
        state.focusForEdit(4L)
        state.adjustScale(0.4f)

        val exportedKeys = state.exportPersistedEntries().map { it.key }
        assertEquals(3, exportedKeys.size)
        assertFalse("Oldest detached entry id2 should be evicted", HudStableKey.AttachItem(id2) in exportedKeys)
        assertTrue(HudStableKey.AttachItem(id1) in exportedKeys)
        assertTrue(HudStableKey.AttachItem(id3) in exportedKeys)
        assertTrue(HudStableKey.AttachItem(id4) in exportedKeys)
    }

    @Test
    fun temporarySnapshotSuppressionNeverOverwritesPersistedManualHidesOrTriggersSaves() {
        val scene = SceneStore()
        val ownLocalId = 1L
        val attachVisible = UUID.randomUUID()
        val attachHidden = UUID.randomUUID()
        putWornHud(scene, ownLocalId, 101L, attachVisible)
        putWornHud(scene, ownLocalId, 102L, attachHidden)

        val state = MultiHudState()
        val mutationEvents = mutableListOf<Boolean>()
        val coordinator = createCoordinator(scene, state) { immediate -> mutationEvents += immediate }

        coordinator.updateWornHuds(ownLocalId)
        coordinator.setHudVisible(102L, false)
        assertEquals(listOf(true), mutationEvents)
        mutationEvents.clear()

        val durableBefore = state.durableStateRevision
        val exportedBefore = state.exportPersistedEntries()

        val snapshot = coordinator.suppressAllHudsTemporarily()
        assertTrue(coordinator.visibleHudIds.isEmpty())
        assertEquals(durableBefore, state.durableStateRevision)
        assertTrue("Snapshot suppression must not trigger persistence", mutationEvents.isEmpty())
        assertEquals(exportedBefore, state.exportPersistedEntries())

        coordinator.restoreTemporaryHudSuppression(snapshot)
        assertEquals(listOf(101L), coordinator.visibleHudIds)
        assertEquals(durableBefore, state.durableStateRevision)
        assertTrue("Snapshot restore must not trigger persistence", mutationEvents.isEmpty())
        assertEquals(exportedBefore, state.exportPersistedEntries())
    }

    // ---- 3. Prefs per-grid + per-avatar isolation ----

    @Test
    fun prefsIsolatesMultiHudStatePerAvatarAndPerGrid() {
        val sp = HudPersistenceTestSharedPreferences()
        val prefs = Prefs(sp)
        val avatarA = UUID.randomUUID()
        val avatarB = UUID.randomUUID()
        val agni = GridCacheKey.fromGrid(Grid.AGNI)
        val aditi = GridCacheKey.fromGrid(Grid.ADITI)
        val hudKey = HudStableKey.AttachItem(UUID.randomUUID())

        prefs.saveMultiHudState(
            avatarId = avatarA,
            entries = listOf(PersistedHudEntry(hudKey, scaleFactor = 1.4f, offsetX = 0.2f, hidden = false)),
            gridScope = agni,
        )
        prefs.saveMultiHudState(
            avatarId = avatarB,
            entries = listOf(PersistedHudEntry(hudKey, scaleFactor = 0.7f, offsetY = -0.3f, hidden = true)),
            gridScope = agni,
        )
        prefs.saveMultiHudState(
            avatarId = avatarA,
            entries = listOf(PersistedHudEntry(hudKey, scaleFactor = 1.8f, hidden = true)),
            gridScope = aditi,
        )

        val loadedAAgni = prefs.loadMultiHudState(avatarA, agni)
        val loadedBAgni = prefs.loadMultiHudState(avatarB, agni)
        val loadedAAditi = prefs.loadMultiHudState(avatarA, aditi)

        assertEquals(1.4f, loadedAAgni.single().scaleFactor, 1e-4f)
        assertFalse(loadedAAgni.single().hidden)

        assertEquals(0.7f, loadedBAgni.single().scaleFactor, 1e-4f)
        assertTrue(loadedBAgni.single().hidden)

        assertEquals(1.8f, loadedAAditi.single().scaleFactor, 1e-4f)
        assertTrue(loadedAAditi.single().hidden)
    }

    // ---- 4. Debounced gestures, immediate flushes, app restart, backend swap, account switch ----

    @Test
    fun continuousPinchAndPanAreDebouncedWhileTogglesResetsAndBackgroundingFlushImmediately() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sp = HudPersistenceTestSharedPreferences()
        val prefs = Prefs(sp)
        val avatarId = UUID.randomUUID()
        val gridScope = GridCacheKey.fromGrid(Grid.AGNI)
        val attachId = UUID.randomUUID()

        val state = MultiHudState()
        val controller = MultiHudPersistenceController(
            multiHudState = state,
            loadPersisted = { id, scope -> prefs.loadMultiHudState(id, scope) },
            savePersisted = { id, entries, scope -> prefs.saveMultiHudState(id, entries, scope) },
            scope = CoroutineScope(dispatcher),
            debounceMs = 400L,
        )
        controller.bindAndHydrate(avatarId, gridScope)

        val scene = SceneStore()
        putWornHud(scene, ownLocalId = 1L, localId = 201L, attachItemId = attachId)
        val coordinator = createCoordinator(scene, state, controller::onMutation)
        coordinator.updateWornHuds(1L)
        coordinator.startEditingHud(201L)

        // Rapid pinch & pan gesture stream: must NOT write synchronously on every touch event.
        val commitsBeforeGesture = sp.editCommitCount
        repeat(10) {
            coordinator.onHudPinch(1.02f)
            coordinator.onHudPan(panDx = -5f, panDy = 4f, viewHeight = 1000)
            advanceTimeBy(50L)
            runCurrent()
        }
        assertEquals("No disk writes during continuous gesture stream", commitsBeforeGesture, sp.editCommitCount)

        // After debounce window settles, exactly one coalesced write occurs.
        advanceTimeBy(450L)
        runCurrent()
        assertEquals(commitsBeforeGesture + 1, sp.editCommitCount)
        val savedAfterGesture = prefs.loadMultiHudState(avatarId, gridScope)
        assertEquals(1, savedAfterGesture.size)
        assertEquals(state.transformFor(201L).scaleFactor, savedAfterGesture[0].scaleFactor, 1e-4f)

        // App backgrounding flushes a pending debounced gesture immediately without waiting for timer.
        coordinator.onHudPan(panDx = -20f, panDy = 10f, viewHeight = 1000)
        assertEquals(commitsBeforeGesture + 1, sp.editCommitCount)
        controller.flushPending()
        assertEquals(commitsBeforeGesture + 2, sp.editCommitCount)

        // Visibility toggle flushes immediately.
        coordinator.setHudVisible(201L, false)
        assertEquals(commitsBeforeGesture + 3, sp.editCommitCount)
        assertTrue(prefs.loadMultiHudState(avatarId, gridScope).single().hidden)

        // Un-hide and reset layout both flush immediately.
        coordinator.setHudVisible(201L, true)
        assertEquals(commitsBeforeGesture + 4, sp.editCommitCount)
        coordinator.resetHudLayout()
        assertEquals(commitsBeforeGesture + 5, sp.editCommitCount)
        assertTrue(prefs.loadMultiHudState(avatarId, gridScope).isEmpty())
    }

    @Test
    fun appRestartBackendSwapParkedTeardownAndAccountSwitchPreserveIsolatedHudState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sp = HudPersistenceTestSharedPreferences()
        val prefs = Prefs(sp)
        val avatarA = UUID.randomUUID()
        val avatarB = UUID.randomUUID()
        val gridScope = GridCacheKey.fromGrid(Grid.AGNI)
        val hud1Attach = UUID.randomUUID()
        val hud2Attach = UUID.randomUUID()

        // Session 1: Avatar A scales HUD 1 and hides HUD 2 on Renderer 1 (e.g. Filament).
        val hostState1 = MultiHudState()
        val controller1 = MultiHudPersistenceController(
            multiHudState = hostState1,
            loadPersisted = { id, scope -> prefs.loadMultiHudState(id, scope) },
            savePersisted = { id, entries, scope -> prefs.saveMultiHudState(id, entries, scope) },
            scope = CoroutineScope(dispatcher),
            debounceMs = 200L,
        )
        controller1.bindAndHydrate(avatarA, gridScope)

        val scene = SceneStore()
        putWornHud(scene, ownLocalId = 1L, localId = 301L, attachItemId = hud1Attach)
        putWornHud(scene, ownLocalId = 1L, localId = 302L, attachItemId = hud2Attach)

        val filamentCoordinator = createCoordinator(scene, hostState1, controller1::onMutation)
        filamentCoordinator.updateWornHuds(1L)
        filamentCoordinator.startEditingHud(301L)
        filamentCoordinator.adjustHudScale(0.35f)
        filamentCoordinator.nudgeHudOffset(0.12f, -0.07f)
        filamentCoordinator.setHudVisible(302L, false)

        // Backend swap (Filament -> GLES) or parked WorldScreen recreation shares hostState1.
        val glesCoordinator = createCoordinator(scene, hostState1, controller1::onMutation)
        glesCoordinator.updateWornHuds(1L)
        assertEquals(listOf(301L), glesCoordinator.visibleHudIds)
        assertEquals(1.35f, glesCoordinator.hudTransformFor(301L).scaleFactor, 1e-4f)
        assertEquals(0.12f, glesCoordinator.hudTransformFor(301L).offsetX, 1e-4f)
        assertEquals(-0.07f, glesCoordinator.hudTransformFor(301L).offsetY, 1e-4f)

        // Logout Avatar A -> flushes pending writes, clears transient memory, preserves disk entries.
        controller1.onSessionDisconnected(clearOverrides = true)
        assertTrue(hostState1.visibleHudIds.isEmpty())
        assertTrue(hostState1.exportPersistedEntries().isEmpty())
        assertEquals(2, prefs.loadMultiHudState(avatarA, gridScope).size)

        // Login Avatar B -> loads clean isolated preferences without Avatar A's overrides.
        controller1.bindAndHydrate(avatarB, gridScope)
        glesCoordinator.updateWornHuds(1L)
        assertEquals(listOf(301L, 302L), glesCoordinator.visibleHudIds)
        assertEquals(HudLayoutTransform(), glesCoordinator.hudTransformFor(301L))

        // Simulated process kill & relaunch as Avatar A with fresh MultiHudState + new simulator local IDs.
        val relaunchedState = MultiHudState()
        val relaunchedController = MultiHudPersistenceController(
            multiHudState = relaunchedState,
            loadPersisted = { id, scope -> prefs.loadMultiHudState(id, scope) },
            savePersisted = { id, entries, scope -> prefs.saveMultiHudState(id, entries, scope) },
            scope = CoroutineScope(dispatcher),
            debounceMs = 200L,
        )
        relaunchedController.bindAndHydrate(avatarA, gridScope)

        val freshScene = SceneStore()
        putWornHud(freshScene, ownLocalId = 9L, localId = 801L, attachItemId = hud1Attach)
        putWornHud(freshScene, ownLocalId = 9L, localId = 802L, attachItemId = hud2Attach)
        val relaunchedCoordinator = createCoordinator(freshScene, relaunchedState, relaunchedController::onMutation)
        relaunchedCoordinator.updateWornHuds(9L)

        assertEquals(listOf(801L), relaunchedCoordinator.visibleHudIds)
        assertFalse("HUD 2 must remain manually hidden after app restart", 802L in relaunchedCoordinator.visibleHudIds)
        assertEquals(1.35f, relaunchedCoordinator.hudTransformFor(801L).scaleFactor, 1e-4f)
        assertEquals(0.12f, relaunchedCoordinator.hudTransformFor(801L).offsetX, 1e-4f)
        assertEquals(-0.07f, relaunchedCoordinator.hudTransformFor(801L).offsetY, 1e-4f)
    }
}
