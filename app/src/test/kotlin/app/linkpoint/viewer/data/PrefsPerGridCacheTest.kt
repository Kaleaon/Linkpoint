package app.linkpoint.viewer.data

import android.content.SharedPreferences
import app.linkpoint.core.cache.GridCacheKey
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.login.LoginClient
import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.PersistedNotifications
import app.linkpoint.core.model.TeleportHistoryEntry
import app.linkpoint.core.scene.AssetBlacklistCodec
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.scene.AvatarRenderOverride
import app.linkpoint.core.tools.AoAnimEntry
import app.linkpoint.core.tools.AoCodec
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

private class PerGridTestSharedPreferences : SharedPreferences {
    val data = LinkedHashMap<String, Any?>()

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
            if (clearAll) data.clear()
            for (k in removals) data.remove(k)
            data.putAll(staged)
        }
    }

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
}

class PrefsPerGridCacheTest {

    @Test
    fun muteListAndNotificationsAreIsolatedPerGridForSameAgentUuid() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val sharedAgentId = UUID.randomUUID()

        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val customGrid = Grid(
            key = "custom-testgrid-12345678",
            label = "Test OpenSim",
            loginUrl = "http://testgrid.example:8002/",
        )
        val customScope = GridCacheKey.fromGrid(customGrid)
        prefs.addCustomGrid(customGrid)

        // Save mute list and notifications on Agni.
        prefs.activeGridCacheKey = agniScope
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId AgniMuted|0\n", 111L)
        prefs.notificationStore.save(
            sharedAgentId,
            PersistedNotifications(
                items = listOf(
                    NotificationRecord(
                        id = "n1",
                        timestampMs = 1_000L,
                        category = NotificationCategory.ALERTS,
                        kind = NotificationKind.SIMULATOR_ALERT,
                        title = "Agni Alert",
                        body = "Hello from Agni",
                    ),
                ),
                doNotDisturb = false,
            ),
        )

        // Switch to OSgrid: same agent UUID must NOT see Agni's mutes or notifications.
        prefs.activeGridCacheKey = osgridScope
        assertNull(prefs.muteCacheStore.load(sharedAgentId))
        assertNull(prefs.notificationStore.load(sharedAgentId))

        // Save OSgrid-specific data for the same agent UUID.
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId OsgridMuted|0\n", 222L)
        prefs.notificationStore.save(
            sharedAgentId,
            PersistedNotifications(
                items = listOf(
                    NotificationRecord(
                        id = "n2",
                        timestampMs = 2_000L,
                        category = NotificationCategory.ALERTS,
                        kind = NotificationKind.SIMULATOR_ALERT,
                        title = "OSgrid Alert",
                        body = "Hello from OSgrid",
                    ),
                ),
                doNotDisturb = true,
            ),
        )

        // Switch to custom grid, store data, then delete custom grid and verify cleanup.
        prefs.activeGridCacheKey = customScope
        assertNull(prefs.muteCacheStore.load(sharedAgentId))
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId CustomMuted|0\n", 333L)
        assertNotNull(prefs.muteCacheStore.load(sharedAgentId))

        prefs.removeCustomGrid(customGrid.key)
        assertNull("Deleting custom grid must purge its cached mute list", prefs.loadCachedMuteList(sharedAgentId, customScope))

        // Both Agni and OSgrid retain their own isolated values.
        prefs.activeGridCacheKey = agniScope
        assertEquals(111L, prefs.muteCacheStore.load(sharedAgentId)?.crc)
        assertEquals("Agni Alert", prefs.notificationStore.load(sharedAgentId)?.items?.single()?.title)

        prefs.activeGridCacheKey = osgridScope
        assertEquals(222L, prefs.muteCacheStore.load(sharedAgentId)?.crc)
        assertEquals("OSgrid Alert", prefs.notificationStore.load(sharedAgentId)?.items?.single()?.title)
    }

    @Test
    fun allPerGridAndPerAccountPrefsIsolateAcrossPresetAndCustomGridsIncludingOverlappingUuidsAndUnderscoreNames() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val sharedUuid = UUID.fromString("11111111-2222-3333-4444-555555555555")

        val customA = Grid(
            key = "foo_bar",
            label = "Foo Bar Grid",
            loginUrl = "http://foobar.example:8002/",
        )
        val customB = Grid(
            key = "foo",
            label = "Foo Grid",
            loginUrl = "http://foo.example:8002/",
        )
        prefs.addCustomGrid(customA)
        prefs.addCustomGrid(customB)

        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val scopeA = GridCacheKey.fromGrid(customA)
        val scopeB = GridCacheKey.fromGrid(customB)

        // Colliding underscore grid+resident names: ("foo_bar", "baz") vs ("foo", "bar_baz").
        val acctA = prefs.canonicalAccountScope(customA.key, "baz")
        val acctB = prefs.canonicalAccountScope(customB.key, "bar_baz")
        assertNotEquals("Canonical account scopes must not collide on underscore boundaries", acctA, acctB)
        assertTrue(acctA.startsWith("${scopeA}_"))
        assertTrue(acctB.startsWith("${scopeB}_"))

        // Avatar overrides & hover height isolated across grids for identical UUID.
        prefs.activeGridCacheKey = agniScope
        prefs.saveAvatarOverrides(mapOf(sharedUuid to AvatarRenderOverride.ALWAYS_RENDER))
        prefs.setAvatarHoverHeight(sharedUuid, 0.75f)

        prefs.activeGridCacheKey = scopeA
        assertTrue(prefs.loadAvatarOverrides().isEmpty())
        assertEquals(0f, prefs.avatarHoverHeight(sharedUuid), 0.0001f)
        prefs.saveAvatarOverrides(mapOf(sharedUuid to AvatarRenderOverride.ALWAYS_JELLYDOLL))
        prefs.setAvatarHoverHeight(sharedUuid, -0.5f)

        assertEquals(mapOf(sharedUuid to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(agniScope))
        assertEquals(mapOf(sharedUuid to AvatarRenderOverride.ALWAYS_JELLYDOLL), prefs.loadAvatarOverrides(scopeA))
        assertEquals(0.75f, prefs.avatarHoverHeight(sharedUuid, agniScope), 0.0001f)
        assertEquals(-0.5f, prefs.avatarHoverHeight(sharedUuid, scopeA), 0.0001f)

        // Cached favorites & recent teleports isolated across colliding custom grids.
        val favA = listOf(CachedFavoriteLandmark("Plaza A", "RegionA", 10, 20, 30))
        val favB = listOf(CachedFavoriteLandmark("Plaza B", "RegionB", 40, 50, 60))
        prefs.saveCachedFavoriteLandmarks(customA.key, "baz", favA)
        prefs.saveCachedFavoriteLandmarks(customB.key, "bar_baz", favB)
        assertEquals(favA, prefs.loadCachedFavoriteLandmarks(customA.key, "baz"))
        assertEquals(favB, prefs.loadCachedFavoriteLandmarks(customB.key, "bar_baz"))

        val tpA = listOf(TeleportHistoryEntry("RegionA", 1L, 128f, 128f, 25f, 1000L))
        val tpB = listOf(TeleportHistoryEntry("RegionB", 2L, 64f, 64f, 30f, 2000L))
        prefs.saveRecentTeleportLocations(customA.key, tpA)
        prefs.saveRecentTeleportLocations(customB.key, tpB)
        assertEquals(tpA, prefs.loadRecentTeleportLocations(customA.key))
        assertEquals(tpB, prefs.loadRecentTeleportLocations(customB.key))

        // AO profiles & asset blacklists isolated across colliding underscore account scopes.
        val aoA = AoProfile(enabled = true, activeSetId = "setA", sets = listOf(AoSet("setA", "Set A", emptyMap())))
        val aoB = AoProfile(enabled = false, activeSetId = "setB", sets = listOf(AoSet("setB", "Set B", emptyMap())))
        prefs.saveAoProfile(acctA, aoA)
        prefs.saveAoProfile(acctB, aoB)
        assertEquals("setA", prefs.loadAoProfile(acctA).activeSetId)
        assertEquals("setB", prefs.loadAoProfile(acctB).activeSetId)

        val blA = listOf(AssetBlacklistEntry(sharedUuid, "Obj A", AssetBlacklistType.OBJECT, "RegionA", 100L))
        val blB = listOf(AssetBlacklistEntry(sharedUuid, "Obj B", AssetBlacklistType.AVATAR, "RegionB", 200L))
        prefs.saveAssetBlacklist(acctA, blA)
        prefs.saveAssetBlacklist(acctB, blB)
        assertEquals(blA, prefs.loadAssetBlacklist(acctA))
        assertEquals(blB, prefs.loadAssetBlacklist(acctB))
    }

    @Test
    fun saveCachedMuteListNeverWritesLastMuteCrcAndRemovesPreExistingEntry() {
        val sp = PerGridTestSharedPreferences()
        sp.data["last_mute_crc"] = 9999L
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()

        prefs.saveCachedMuteList(agentId, "1 $agentId Muted|0\n", 12345L, GridCacheKey.fromGrid(Grid.AGNI))

        assertFalse("saveCachedMuteList must not retain or write dead global last_mute_crc", sp.contains("last_mute_crc"))
        assertEquals(12345L, prefs.loadCachedMuteList(agentId, GridCacheKey.fromGrid(Grid.AGNI))?.crc)
    }

    @Test
    fun oneTimeReadThroughMigrationPreservesAllLegacyKeysAndChatTranscripts() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val customGrid = Grid(
            key = "custom-legacy-11223344",
            label = "Legacy OpenSim",
            loginUrl = "http://legacy.opensim.example:8002/",
        )
        prefs.addCustomGrid(customGrid)
        val customScope = GridCacheKey.fromGrid(customGrid)
        val canonicalAccount = prefs.canonicalAccountScope(customGrid.key, "Alice Resident")
        val legacyAccount = "${customGrid.key}_Alice Resident"
        val avatarId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

        // Seed legacy keys directly into SharedPreferences.
        val legacyFavs = listOf(CachedFavoriteLandmark("Old Hub", "OldRegion", 100, 100, 25))
        val legacyFavKey = "cached_favorites_${ChatLogStore.sanitizeKey(customGrid.key)}_${AccountKey.of(customGrid.key, "Alice Resident")}"
        sp.data[legacyFavKey] = CachedFavoriteLandmarkCodec.encode(legacyFavs)

        val legacyTps = listOf(TeleportHistoryEntry("OldRegion", 77L, 50f, 60f, 22f, 5000L))
        val legacyTpKey = "recent_teleports_${ChatLogStore.sanitizeKey(customGrid.key)}"
        sp.data[legacyTpKey] = RecentTeleportCodec.encode(legacyTps)

        val legacyAo = AoProfile(
            enabled = true,
            activeSetId = "legacy-set",
            sets = listOf(
                AoSet(
                    id = "legacy-set",
                    name = "Legacy Walk",
                    slots = mapOf(
                        AoSlot.STAND to listOf(AoAnimEntry(UUID.randomUUID(), UUID.randomUUID(), "StandLegacy")),
                    ),
                ),
            ),
        )
        val legacyAoKey = "ao_profile_${ChatLogStore.sanitizeKey(legacyAccount)}"
        sp.data[legacyAoKey] = AoCodec.encode(legacyAo)

        val legacyBlacklist = listOf(
            AssetBlacklistEntry(avatarId, "Legacy Spammer", AssetBlacklistType.OBJECT, "OldRegion", 9000L),
        )
        val legacyBlacklistKey = "asset_blacklist_v1_${ChatLogStore.sanitizeKey(legacyAccount)}"
        sp.data[legacyBlacklistKey] = AssetBlacklistCodec.encode(legacyBlacklist)

        val legacyOverrides = mapOf(avatarId to AvatarRenderOverride.ALWAYS_RENDER)
        sp.data["avatar_overrides_v1"] = AvatarOverrideCodec.encode(legacyOverrides)
        sp.data["avatar_hover_z_$avatarId"] = 0.42f

        // First reads migrate transparently and remove legacy keys.
        assertEquals(legacyFavs, prefs.loadCachedFavoriteLandmarks(customGrid.key, "Alice Resident"))
        assertFalse(sp.contains(legacyFavKey))
        assertEquals(legacyFavs, prefs.loadCachedFavoriteLandmarks(customGrid.key, "Alice Resident"))

        assertEquals(legacyTps, prefs.loadRecentTeleportLocations(customGrid.key))
        assertFalse(sp.contains(legacyTpKey))
        assertEquals(legacyTps, prefs.loadRecentTeleportLocations(customGrid.key))

        assertEquals("legacy-set", prefs.loadAoProfile(canonicalAccount, legacyAccount).activeSetId)
        assertFalse(sp.contains(legacyAoKey))
        assertEquals("legacy-set", prefs.loadAoProfile(canonicalAccount, legacyAccount).activeSetId)

        assertEquals(legacyBlacklist, prefs.loadAssetBlacklist(canonicalAccount, legacyAccount))
        assertFalse(sp.contains(legacyBlacklistKey))
        assertEquals(legacyBlacklist, prefs.loadAssetBlacklist(canonicalAccount, legacyAccount))

        assertEquals(legacyOverrides, prefs.loadAvatarOverrides(customScope))
        assertFalse(sp.contains("avatar_overrides_v1"))
        assertTrue(sp.contains("avatar_overrides_v2_$customScope"))
        // Second grid must NOT inherit the already-migrated legacy overrides.
        assertTrue(prefs.loadAvatarOverrides(GridCacheKey.fromGrid(Grid.AGNI)).isEmpty())

        assertEquals(0.42f, prefs.avatarHoverHeight(avatarId, customScope), 0.0001f)
        assertFalse(sp.contains("avatar_hover_z_$avatarId"))
        assertTrue(sp.contains("avatar_hover_z_${customScope}_$avatarId"))
        assertEquals(0f, prefs.avatarHoverHeight(avatarId, GridCacheKey.fromGrid(Grid.AGNI)), 0.0001f)

        // ChatLogStore one-time migration from legacy flat folder to chat_logs/<gridCacheKey>/<accountHash>/transcript.log.
        val tempDir = Files.createTempDirectory("chat_log_migration_test").toFile()
        try {
            val store = ChatLogStore(tempDir)
            val legacyDir = File(tempDir, ChatLogStore.sanitizeKey(legacyAccount))
            legacyDir.mkdirs()
            val record = ChatLogRecord(1_700_000_000_000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Bob", "Legacy hi", false)
            File(legacyDir, "transcript.log").writeText("${ChatLogStore.encodeRecord(record)}\n", Charsets.UTF_8)

            val loaded = store.loadAll(canonicalAccount, legacyAccount)
            assertEquals(listOf(record), loaded)
            assertFalse("Legacy flat directory should be removed after migration", legacyDir.exists())
            val canonicalFile = store.fileForAccount(canonicalAccount)
            assertTrue("Canonical transcript must live under <gridCacheKey>/<accountHash>/transcript.log", canonicalFile.exists())
            assertEquals(customScope, canonicalFile.parentFile?.parentFile?.name)
            // Idempotent second read.
            assertEquals(listOf(record), store.loadAll(canonicalAccount, legacyAccount))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun clearGridSessionCachesAndClearAllGridSessionCachesPreserveSharedPrefsCredentialsAndUserSettings() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()
        val customGrid = Grid(
            key = "custom-cacheclear-99887766",
            label = "Cache Clear Grid",
            loginUrl = "http://cacheclear.example:8002/",
        )
        prefs.addCustomGrid(customGrid)
        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val customScope = GridCacheKey.fromGrid(customGrid)
        val agniAcct = prefs.canonicalAccountScope(Grid.AGNI.key, "Jane Resident")
        val customAcct = prefs.canonicalAccountScope(customGrid.key, "Jane Resident")

        // Seed shared prefs, credentials, ToS flags, and user-authored settings.
        prefs.paletteKey = "lcars"
        prefs.setTosAccepted(Grid.AGNI.key, true)
        prefs.setTosAccepted(customGrid.key, true)
        val agniPwdKey = AccountKey.passwordStorageKey(Grid.AGNI.key, "Jane Resident")
        val customPwdKey = AccountKey.passwordStorageKey(customGrid.key, "Jane Resident")
        sp.data[agniPwdKey] = "ENC_PWD_AGNI"
        sp.data[customPwdKey] = "ENC_PWD_CUSTOM"
        prefs.saveAoProfile(agniAcct, AoProfile(enabled = true, activeSetId = "agni-ao", sets = listOf(AoSet("agni-ao", "Agni", emptyMap()))))
        prefs.saveAoProfile(customAcct, AoProfile(enabled = true, activeSetId = "custom-ao", sets = listOf(AoSet("custom-ao", "Custom", emptyMap()))))
        prefs.saveAssetBlacklist(customAcct, listOf(AssetBlacklistEntry(agentId, "Blocked", AssetBlacklistType.OBJECT, "Reg", 1L)))
        prefs.saveAvatarOverrides(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), customScope)
        prefs.setAvatarHoverHeight(agentId, 0.3f, customScope)
        val agniOutfitId = UUID.randomUUID()
        val customOutfitId = UUID.randomUUID()
        prefs.savePinnedOutfitIds(agniAcct, setOf(agniOutfitId))
        prefs.savePinnedOutfitIds(customAcct, setOf(customOutfitId))

        // Seed ephemeral session caches on both grids + dead last_mute_crc.
        sp.data["last_mute_crc"] = 42L
        prefs.saveCachedMuteList(agentId, "1 $agentId A|0\n", 10L, agniScope)
        prefs.saveCachedMuteList(agentId, "1 $agentId C|0\n", 20L, customScope)
        sp.data["last_mute_crc"] = 42L // re-seed to verify clearGridSessionCaches removes it too
        val sampleNotif = PersistedNotifications(
            items = listOf(
                NotificationRecord(
                    id = "n1",
                    timestampMs = 100L,
                    category = NotificationCategory.ALERTS,
                    kind = NotificationKind.SIMULATOR_ALERT,
                    title = "T",
                    body = "B",
                ),
            ),
            doNotDisturb = false,
        )
        prefs.saveNotifications(agentId, sampleNotif, agniScope)
        prefs.saveNotifications(agentId, sampleNotif, customScope)
        prefs.saveCachedFavoriteLandmarks(Grid.AGNI.key, "Jane Resident", listOf(CachedFavoriteLandmark("A", "Ahern", 1, 2, 3)))
        prefs.saveCachedFavoriteLandmarks(customGrid.key, "Jane Resident", listOf(CachedFavoriteLandmark("C", "CustomReg", 1, 2, 3)))
        prefs.saveCachedOutfitMetadata(agniAcct, listOf(CachedOutfitMetadata(agniOutfitId, "Agni Look", 5)))
        prefs.saveCachedOutfitMetadata(customAcct, listOf(CachedOutfitMetadata(customOutfitId, "Custom Look", 3)))
        prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(TeleportHistoryEntry("Ahern", 1L, 1f, 2f, 3f, 100L)))
        prefs.saveRecentTeleportLocations(customGrid.key, listOf(TeleportHistoryEntry("CustomReg", 2L, 1f, 2f, 3f, 200L)))

        // Clear only custom grid session caches.
        prefs.clearGridSessionCaches(customScope)

        assertFalse(sp.contains("last_mute_crc"))
        assertNull(prefs.loadCachedMuteList(agentId, customScope))
        assertNull(prefs.loadNotifications(agentId, customScope))
        assertTrue(prefs.loadCachedFavoriteLandmarks(customGrid.key, "Jane Resident").isEmpty())
        assertTrue(prefs.loadCachedOutfitMetadata(customAcct).isEmpty())
        assertTrue(prefs.loadRecentTeleportLocations(customGrid.key).isEmpty())

        // Agni session caches untouched.
        assertNotNull(prefs.loadCachedMuteList(agentId, agniScope))
        assertNotNull(prefs.loadNotifications(agentId, agniScope))
        assertEquals(1, prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Jane Resident").size)
        assertEquals(listOf(CachedOutfitMetadata(agniOutfitId, "Agni Look", 5)), prefs.loadCachedOutfitMetadata(agniAcct))
        assertEquals(1, prefs.loadRecentTeleportLocations(Grid.AGNI.key).size)

        // Shared prefs, credentials, ToS, AO, blacklist, overrides, hover heights, pinned outfits preserved.
        assertEquals("lcars", prefs.paletteKey)
        assertTrue(prefs.tosAccepted(customGrid.key))
        assertTrue(sp.contains(customPwdKey))
        assertEquals("custom-ao", prefs.loadAoProfile(customAcct).activeSetId)
        assertEquals(1, prefs.loadAssetBlacklist(customAcct).size)
        assertEquals(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(customScope))
        assertEquals(0.3f, prefs.avatarHoverHeight(agentId, customScope), 0.0001f)
        assertEquals(setOf(agniOutfitId), prefs.loadPinnedOutfitIds(agniAcct))
        assertEquals(setOf(customOutfitId), prefs.loadPinnedOutfitIds(customAcct))

        // Clear ALL grid session caches.
        sp.data["last_mute_crc"] = 77L
        prefs.clearAllGridSessionCaches()

        assertFalse(sp.contains("last_mute_crc"))
        assertNull(prefs.loadCachedMuteList(agentId, agniScope))
        assertNull(prefs.loadNotifications(agentId, agniScope))
        assertTrue(prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Jane Resident").isEmpty())
        assertTrue(prefs.loadCachedOutfitMetadata(agniAcct).isEmpty())
        assertTrue(prefs.loadRecentTeleportLocations(Grid.AGNI.key).isEmpty())

        // Shared prefs, credentials, ToS, AO, blacklist, overrides, hover heights, pinned outfits STILL preserved.
        assertEquals("lcars", prefs.paletteKey)
        assertTrue(prefs.tosAccepted(Grid.AGNI.key))
        assertTrue(sp.contains(agniPwdKey))
        assertEquals("agni-ao", prefs.loadAoProfile(agniAcct).activeSetId)
        assertEquals(1, prefs.loadAssetBlacklist(customAcct).size)
        assertEquals(setOf(agniOutfitId), prefs.loadPinnedOutfitIds(agniAcct))
        assertEquals(setOf(customOutfitId), prefs.loadPinnedOutfitIds(customAcct))
    }

    @Test
    fun removeCustomGridAndChatLogStoreClearGridPurgeAllDeletedGridDataWithoutTouchingOtherGrids() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()

        val doomedGrid = Grid(
            key = "custom-doomed-12345678",
            label = "Doomed Grid",
            loginUrl = "http://doomed.example:8002/",
        )
        val keptGrid = Grid(
            key = "custom-kept-87654321",
            label = "Kept Grid",
            loginUrl = "http://kept.example:8002/",
        )
        prefs.addCustomGrid(doomedGrid)
        prefs.addCustomGrid(keptGrid)
        prefs.gridKey = doomedGrid.key

        val doomedScope = GridCacheKey.fromGrid(doomedGrid)
        val keptScope = GridCacheKey.fromGrid(keptGrid)
        val doomedAcct = prefs.canonicalAccountScope(doomedGrid.key, "Alice Resident")
        val keptAcct = prefs.canonicalAccountScope(keptGrid.key, "Alice Resident")

        // Seed every per-grid key type for both grids.
        sp.data[AccountKey.passwordStorageKey(doomedGrid.key, "Alice Resident")] = "ENC_PWD_DOOMED"
        sp.data[AccountKey.mfaStorageKey(doomedGrid.key, "Alice Resident")] = "ENC_MFA_DOOMED"
        sp.data[AccountKey.passwordStorageKey(keptGrid.key, "Alice Resident")] = "ENC_PWD_KEPT"
        sp.data[AccountKey.mfaStorageKey(keptGrid.key, "Alice Resident")] = "ENC_MFA_KEPT"
        prefs.setTosAccepted(doomedGrid.key, true)
        prefs.setTosAccepted(keptGrid.key, true)
        prefs.upsertSavedAccount(SavedAccountProfile(doomedGrid.key, doomedGrid.label, "Alice Resident"))
        prefs.upsertSavedAccount(SavedAccountProfile(keptGrid.key, keptGrid.label, "Alice Resident"))
        prefs.saveCachedMuteList(agentId, "1 $agentId D|0\n", 1L, doomedScope)
        prefs.saveCachedMuteList(agentId, "1 $agentId K|0\n", 2L, keptScope)
        val notif = PersistedNotifications(emptyList(), true)
        prefs.saveNotifications(agentId, notif, doomedScope)
        prefs.saveNotifications(agentId, notif, keptScope)
        prefs.saveCachedFavoriteLandmarks(doomedGrid.key, "Alice Resident", listOf(CachedFavoriteLandmark("D", "DoomedReg", 1, 2, 3)))
        prefs.saveCachedFavoriteLandmarks(keptGrid.key, "Alice Resident", listOf(CachedFavoriteLandmark("K", "KeptReg", 1, 2, 3)))
        prefs.saveRecentTeleportLocations(doomedGrid.key, listOf(TeleportHistoryEntry("DoomedReg", 1L, 1f, 2f, 3f, 100L)))
        prefs.saveRecentTeleportLocations(keptGrid.key, listOf(TeleportHistoryEntry("KeptReg", 2L, 1f, 2f, 3f, 200L)))
        prefs.saveAoProfile(doomedAcct, AoProfile(enabled = true, activeSetId = "d", sets = listOf(AoSet("d", "D", emptyMap()))))
        prefs.saveAoProfile(keptAcct, AoProfile(enabled = true, activeSetId = "k", sets = listOf(AoSet("k", "K", emptyMap()))))
        prefs.saveAssetBlacklist(doomedAcct, listOf(AssetBlacklistEntry(agentId, "D", AssetBlacklistType.OBJECT, "R", 1L)))
        prefs.saveAssetBlacklist(keptAcct, listOf(AssetBlacklistEntry(agentId, "K", AssetBlacklistType.OBJECT, "R", 1L)))
        prefs.saveAvatarOverrides(mapOf(agentId to AvatarRenderOverride.ALWAYS_JELLYDOLL), doomedScope)
        prefs.saveAvatarOverrides(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), keptScope)
        prefs.setAvatarHoverHeight(agentId, 0.5f, doomedScope)
        prefs.setAvatarHoverHeight(agentId, -0.5f, keptScope)

        // Delete doomed grid.
        prefs.removeCustomGrid(doomedGrid.key)

        // Verify 100% of doomed grid data is purged.
        assertEquals(Grid.AGNI.key, prefs.gridKey)
        assertFalse(sp.contains(AccountKey.passwordStorageKey(doomedGrid.key, "Alice Resident")))
        assertFalse(sp.contains(AccountKey.mfaStorageKey(doomedGrid.key, "Alice Resident")))
        assertFalse(prefs.tosAccepted(doomedGrid.key))
        assertEquals(listOf(keptGrid.key), prefs.loadSavedAccounts().map { it.gridKey })
        assertNull(prefs.loadCachedMuteList(agentId, doomedScope))
        assertNull(prefs.loadNotifications(agentId, doomedScope))
        assertTrue(prefs.loadCachedFavoriteLandmarks(doomedGrid.key, "Alice Resident").isEmpty())
        assertTrue(prefs.loadRecentTeleportLocations(doomedGrid.key).isEmpty())
        assertFalse(sp.keysContaining(doomedScope))
        assertFalse(sp.keysContaining(doomedGrid.key))
        assertTrue(prefs.loadAvatarOverrides(doomedScope).isEmpty())
        assertEquals(0f, prefs.avatarHoverHeight(agentId, doomedScope), 0.0001f)

        // Verify kept grid data is completely untouched.
        assertTrue(sp.contains(AccountKey.passwordStorageKey(keptGrid.key, "Alice Resident")))
        assertTrue(sp.contains(AccountKey.mfaStorageKey(keptGrid.key, "Alice Resident")))
        assertTrue(prefs.tosAccepted(keptGrid.key))
        assertNotNull(prefs.loadCachedMuteList(agentId, keptScope))
        assertNotNull(prefs.loadNotifications(agentId, keptScope))
        assertEquals(1, prefs.loadCachedFavoriteLandmarks(keptGrid.key, "Alice Resident").size)
        assertEquals(1, prefs.loadRecentTeleportLocations(keptGrid.key).size)
        assertEquals("k", prefs.loadAoProfile(keptAcct).activeSetId)
        assertEquals(1, prefs.loadAssetBlacklist(keptAcct).size)
        assertEquals(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(keptScope))
        assertEquals(-0.5f, prefs.avatarHoverHeight(agentId, keptScope), 0.0001f)

        // Verify ChatLogStore.clearGrid removes both canonical and legacy folders for doomed grid only.
        val tempDir = Files.createTempDirectory("chat_log_clear_grid_test").toFile()
        try {
            val store = ChatLogStore(tempDir)
            val rec = ChatLogRecord(1000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Alice", "Hello", true)
            store.append(doomedAcct, rec)
            store.append(keptAcct, rec)
            val legacyDoomedDir = File(tempDir, ChatLogStore.sanitizeKey("${doomedGrid.key}_Legacy Resident"))
            legacyDoomedDir.mkdirs()
            File(legacyDoomedDir, "transcript.log").writeText("${ChatLogStore.encodeRecord(rec)}\n", Charsets.UTF_8)

            store.clearGrid(doomedScope, legacyGridKey = doomedGrid.key)

            assertTrue(store.loadAll(doomedAcct).isEmpty())
            assertFalse(File(tempDir, doomedScope).exists())
            assertFalse(legacyDoomedDir.exists())
            assertEquals(listOf(rec), store.loadAll(keptAcct))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun removeCustomGridIgnoresBlankKeyAndDoesNotWipeDefaultOrCustomScopes() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()

        val keptGrid = Grid(
            key = "custom-kept-blank-test",
            label = "Kept Grid",
            loginUrl = "http://kept.example:8002/",
        )
        prefs.addCustomGrid(keptGrid)
        sp.data["mute_raw_default_$agentId"] = "1 $agentId DefaultMuted|0\n"
        sp.data["mute_crc_default_$agentId"] = 11L
        sp.data["mute_raw_custom_$agentId"] = "1 $agentId CustomMuted|0\n"
        sp.data["recent_teleports_default"] = "RegionD"
        sp.data["recent_teleports_custom"] = "RegionC"
        sp.data["avatar_overrides_v2_default"] = "$agentId=ALWAYS_RENDER"
        sp.data["avatar_overrides_v2_custom"] = "$agentId=ALWAYS_JELLYDOLL"
        sp.data["ao_profile_default_alice"] = "{}"
        sp.data["ao_profile_custom_alice"] = "{}"

        val resultEmpty = prefs.removeCustomGrid("")
        val resultBlank = prefs.removeCustomGrid("   ")

        assertEquals(listOf(keptGrid), resultEmpty)
        assertEquals(listOf(keptGrid), resultBlank)
        assertTrue(sp.contains("mute_raw_default_$agentId"))
        assertTrue(sp.contains("mute_crc_default_$agentId"))
        assertTrue(sp.contains("mute_raw_custom_$agentId"))
        assertTrue(sp.contains("recent_teleports_default"))
        assertTrue(sp.contains("recent_teleports_custom"))
        assertTrue(sp.contains("avatar_overrides_v2_default"))
        assertTrue(sp.contains("avatar_overrides_v2_custom"))
        assertTrue(sp.contains("ao_profile_default_alice"))
        assertTrue(sp.contains("ao_profile_custom_alice"))
    }

    @Test
    fun removeCustomGridDoesNotWipeOtherGridWithUnderscorePrefixedCanonicalScope() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()

        // Deleting grid with key "foo" must NOT collide with another grid whose canonical
        // GridCacheKey starts with "foo_" (e.g. "foo_opensim_example_8002-<16hex>").
        val doomedGrid = Grid(
            key = "foo",
            label = "Foo Grid",
            loginUrl = "http://alpha.example:8002/",
        )
        val innocentGrid = Grid(
            key = "custom-foo-opensim",
            label = "Foo OpenSim Grid",
            loginUrl = "http://foo.opensim.example:8002/",
        )
        prefs.addCustomGrid(doomedGrid)
        prefs.addCustomGrid(innocentGrid)

        val doomedScope = GridCacheKey.fromGrid(doomedGrid)
        val innocentScope = GridCacheKey.fromGrid(innocentGrid)
        assertTrue("Expected innocent canonical scope to start with foo_", innocentScope.startsWith("foo_"))

        val doomedAcct = prefs.canonicalAccountScope(doomedGrid.key, "Alice Resident")
        val innocentAcct = prefs.canonicalAccountScope(innocentGrid.key, "Alice Resident")
        val notif = PersistedNotifications(emptyList(), true)

        // Seed both grids across all scoped key families, plus legacy foo_* AO/blacklist keys.
        prefs.saveCachedMuteList(agentId, "1 $agentId Doomed|0\n", 1L, doomedScope)
        prefs.saveCachedMuteList(agentId, "1 $agentId Innocent|0\n", 2L, innocentScope)
        prefs.saveNotifications(agentId, notif, doomedScope)
        prefs.saveNotifications(agentId, notif, innocentScope)
        prefs.saveCachedFavoriteLandmarks(doomedGrid.key, "Alice Resident", listOf(CachedFavoriteLandmark("D", "RegD", 1, 2, 3)))
        prefs.saveCachedFavoriteLandmarks(innocentGrid.key, "Alice Resident", listOf(CachedFavoriteLandmark("I", "RegI", 4, 5, 6)))
        prefs.saveRecentTeleportLocations(doomedGrid.key, listOf(TeleportHistoryEntry("RegD", 1L, 1f, 2f, 3f, 100L)))
        prefs.saveRecentTeleportLocations(innocentGrid.key, listOf(TeleportHistoryEntry("RegI", 2L, 1f, 2f, 3f, 200L)))
        prefs.saveAoProfile(doomedAcct, AoProfile(enabled = true, activeSetId = "doomed", sets = listOf(AoSet("doomed", "D", emptyMap()))))
        prefs.saveAoProfile(innocentAcct, AoProfile(enabled = true, activeSetId = "innocent", sets = listOf(AoSet("innocent", "I", emptyMap()))))
        prefs.saveAssetBlacklist(doomedAcct, listOf(AssetBlacklistEntry(agentId, "D", AssetBlacklistType.OBJECT, "R", 1L)))
        prefs.saveAssetBlacklist(innocentAcct, listOf(AssetBlacklistEntry(agentId, "I", AssetBlacklistType.OBJECT, "R", 2L)))
        prefs.saveAvatarOverrides(mapOf(agentId to AvatarRenderOverride.ALWAYS_JELLYDOLL), doomedScope)
        prefs.saveAvatarOverrides(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), innocentScope)
        prefs.setAvatarHoverHeight(agentId, 0.4f, doomedScope)
        prefs.setAvatarHoverHeight(agentId, -0.4f, innocentScope)
        sp.data["ao_profile_foo_legacy_resident"] = AoCodec.encode(AoProfile(enabled = true, activeSetId = "legacy", sets = emptyList()))
        sp.data["asset_blacklist_v1_foo_legacy_resident"] = AssetBlacklistCodec.encode(listOf(AssetBlacklistEntry(agentId, "L", AssetBlacklistType.OBJECT, "R", 3L)))

        prefs.removeCustomGrid(doomedGrid.key)

        // Doomed grid canonical and legacy keys removed.
        assertNull(prefs.loadCachedMuteList(agentId, doomedScope))
        assertNull(prefs.loadNotifications(agentId, doomedScope))
        assertTrue(prefs.loadCachedFavoriteLandmarks(doomedGrid.key, "Alice Resident").isEmpty())
        assertTrue(prefs.loadRecentTeleportLocations(doomedGrid.key).isEmpty())
        assertFalse(sp.contains("ao_profile_$doomedAcct"))
        assertFalse(sp.contains("asset_blacklist_v1_$doomedAcct"))
        assertFalse(sp.contains("ao_profile_foo_legacy_resident"))
        assertFalse(sp.contains("asset_blacklist_v1_foo_legacy_resident"))
        assertTrue(prefs.loadAvatarOverrides(doomedScope).isEmpty())
        assertEquals(0f, prefs.avatarHoverHeight(agentId, doomedScope), 0.0001f)

        // Innocent grid whose canonical scope starts with "foo_" is 100% preserved.
        assertEquals(2L, prefs.loadCachedMuteList(agentId, innocentScope)?.crc)
        assertNotNull(prefs.loadNotifications(agentId, innocentScope))
        assertEquals(1, prefs.loadCachedFavoriteLandmarks(innocentGrid.key, "Alice Resident").size)
        assertEquals(1, prefs.loadRecentTeleportLocations(innocentGrid.key).size)
        assertEquals("innocent", prefs.loadAoProfile(innocentAcct).activeSetId)
        assertEquals(1, prefs.loadAssetBlacklist(innocentAcct).size)
        assertEquals(mapOf(agentId to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(innocentScope))
        assertEquals(-0.4f, prefs.avatarHoverHeight(agentId, innocentScope), 0.0001f)
    }

    @Test
    fun clearGridSessionCachesDoesNotWipeOtherGridWithUnderscorePrefixedCanonicalScope() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val agentId = UUID.randomUUID()

        val agniClone = Grid(
            key = "custom-agni-opensim",
            label = "Agni OpenSim",
            loginUrl = "http://agni.opensim.example:8002/",
        )
        prefs.addCustomGrid(agniClone)

        val agniScope = GridCacheKey.fromGrid(Grid.AGNI)
        val cloneScope = GridCacheKey.fromGrid(agniClone)
        assertTrue("Expected clone canonical scope to start with agni_", cloneScope.startsWith("agni_"))
        val agniAcct = prefs.canonicalAccountScope(Grid.AGNI.key, "Bob Resident")
        val cloneAcct = prefs.canonicalAccountScope(agniClone.key, "Bob Resident")
        val agniOutfitId = UUID.randomUUID()
        val cloneOutfitId = UUID.randomUUID()

        val notif = PersistedNotifications(emptyList(), false)
        prefs.saveCachedMuteList(agentId, "1 $agentId Agni|0\n", 10L, agniScope)
        prefs.saveCachedMuteList(agentId, "1 $agentId Clone|0\n", 20L, cloneScope)
        prefs.saveNotifications(agentId, notif, agniScope)
        prefs.saveNotifications(agentId, notif, cloneScope)
        prefs.saveCachedFavoriteLandmarks(Grid.AGNI.key, "Bob Resident", listOf(CachedFavoriteLandmark("A", "Ahern", 1, 2, 3)))
        prefs.saveCachedFavoriteLandmarks(agniClone.key, "Bob Resident", listOf(CachedFavoriteLandmark("C", "CloneReg", 4, 5, 6)))
        prefs.saveCachedOutfitMetadata(agniAcct, listOf(CachedOutfitMetadata(agniOutfitId, "Agni Look", 2)))
        prefs.saveCachedOutfitMetadata(cloneAcct, listOf(CachedOutfitMetadata(cloneOutfitId, "Clone Look", 4)))
        prefs.saveRecentTeleportLocations(Grid.AGNI.key, listOf(TeleportHistoryEntry("Ahern", 1L, 1f, 2f, 3f, 100L)))
        prefs.saveRecentTeleportLocations(agniClone.key, listOf(TeleportHistoryEntry("CloneReg", 2L, 1f, 2f, 3f, 200L)))

        prefs.clearGridSessionCaches(agniScope)

        // Agni session caches cleared.
        assertNull(prefs.loadCachedMuteList(agentId, agniScope))
        assertNull(prefs.loadNotifications(agentId, agniScope))
        assertTrue(prefs.loadCachedFavoriteLandmarks(Grid.AGNI.key, "Bob Resident").isEmpty())
        assertTrue(prefs.loadCachedOutfitMetadata(agniAcct).isEmpty())
        assertTrue(prefs.loadRecentTeleportLocations(Grid.AGNI.key).isEmpty())

        // agni_opensim_example_8002-<16hex> session caches completely untouched.
        assertEquals(20L, prefs.loadCachedMuteList(agentId, cloneScope)?.crc)
        assertNotNull(prefs.loadNotifications(agentId, cloneScope))
        assertEquals(1, prefs.loadCachedFavoriteLandmarks(agniClone.key, "Bob Resident").size)
        assertEquals(listOf(CachedOutfitMetadata(cloneOutfitId, "Clone Look", 4)), prefs.loadCachedOutfitMetadata(cloneAcct))
        assertEquals(1, prefs.loadRecentTeleportLocations(agniClone.key).size)
    }

    @Test
    fun chatLogStoreClearGridPreservesOtherGridCanonicalDirectoryWithMatchingPrefix() {
        val tempDir = Files.createTempDirectory("chat_log_prefix_collision_test").toFile()
        try {
            val store = ChatLogStore(tempDir)
            val doomedGrid = Grid(
                key = "foo",
                label = "Foo Grid",
                loginUrl = "http://alpha.example:8002/",
            )
            val innocentGrid = Grid(
                key = "custom-foo-opensim",
                label = "Foo OpenSim",
                loginUrl = "http://foo.opensim.example:8002/",
            )
            val doomedScope = GridCacheKey.fromGrid(doomedGrid)
            val innocentScope = GridCacheKey.fromGrid(innocentGrid)
            assertTrue(innocentScope.startsWith("foo_"))

            val doomedAcct = "${doomedScope}_${AccountKey.of(doomedScope, "Alice Resident")}"
            val innocentAcct = "${innocentScope}_${AccountKey.of(innocentScope, "Alice Resident")}"
            val rec = ChatLogRecord(1000L, ChatLogStore.CHANNEL_LOCAL, "Local Chat", "Alice", "Hello", true)

            store.append(doomedAcct, rec)
            store.append(innocentAcct, rec)
            val legacyFooDir = File(tempDir, ChatLogStore.sanitizeKey("foo_Alice Resident"))
            legacyFooDir.mkdirs()
            File(legacyFooDir, "transcript.log").writeText("${ChatLogStore.encodeRecord(rec)}\n", Charsets.UTF_8)

            store.clearGrid(doomedScope, legacyGridKey = "foo")

            assertTrue("Doomed canonical transcripts must be removed", store.loadAll(doomedAcct).isEmpty())
            assertFalse("Doomed canonical dir must be removed", File(tempDir, doomedScope).exists())
            assertFalse("Doomed legacy flat transcript dir must be removed", legacyFooDir.exists())
            assertTrue("Innocent canonical dir starting with foo_ must be preserved", File(tempDir, innocentScope).exists())
            assertEquals(listOf(rec), store.loadAll(innocentAcct))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun prefsKeyRegistryExcludesCachedFavoritesAndLastMuteCrcAndAllowlistsAvatarOverridesV2() {
        assertTrue(PrefsKeyRegistry.isExcludedKey("cached_favorites_agni_abcdef"))
        assertNull(PrefsKeyRegistry.resolve("cached_favorites_agni_abcdef"))
        assertTrue(PrefsKeyRegistry.isExcludedKey("last_mute_crc"))
        assertNull(PrefsKeyRegistry.resolve("last_mute_crc"))

        val resolved = PrefsKeyRegistry.resolve("avatar_overrides_v2_agni")
        assertNotNull(resolved)
        assertEquals(SettingsCategory.GRAPHICS_PHOTOTOOLS, resolved!!.category)
        assertEquals(PrefValueType.STRING, resolved.valueType)
    }

    @Test
    fun canonicalGridCacheKeyIsIdempotentForDefaultAndDerivedCustomGridKeys() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val customGrid = Grid(
            key = "custom-idempotent-1234",
            label = "Idempotent Grid",
            loginUrl = "http://idempotent.opensim.example:8002/",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val derivedKey = GridCacheKey.fromGrid(customGrid)

        assertEquals(GridCacheKey.DEFAULT, prefs.canonicalGridCacheKey(""))
        assertEquals(GridCacheKey.DEFAULT, prefs.canonicalGridCacheKey(GridCacheKey.DEFAULT))
        assertEquals(GridCacheKey.DEFAULT, prefs.canonicalGridCacheKey("  DEFAULT  "))
        assertEquals(derivedKey, prefs.canonicalGridCacheKey(customGrid.key))
        assertEquals(derivedKey, prefs.canonicalGridCacheKey(derivedKey))
        assertEquals(derivedKey, prefs.canonicalGridCacheKey("  ${derivedKey.uppercase()}  "))
    }

    @Test
    fun recentTeleportLocationsPreserveCustomGridHistoryForDerivedKeysAndMigrateLegacyRawKey() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val customGrid = Grid(
            key = "custom-tp-derived-5678",
            label = "Derived TP Grid",
            loginUrl = "http://tp-derived.opensim.example:8002/",
        )
        val _ = prefs.addCustomGrid(customGrid)
        val derivedKey = GridCacheKey.fromGrid(customGrid)
        val canonicalPrefKey = "recent_teleports_$derivedKey"
        val doubleHashedPrefKey = "recent_teleports_${GridCacheKey.fromIdentity(derivedKey)}"

        val entry = TeleportHistoryEntry(
            regionName = "DerivedRegion",
            regionHandle = 9001L,
            x = 100f,
            y = 120f,
            z = 30f,
            timestampMs = 1_700_000_001_000L,
        )
        prefs.saveRecentTeleportLocations(customGrid.key, listOf(entry))
        assertTrue(canonicalPrefKey in sp.data)

        // Loading via the derived cache key must not double-hash or delete the stored entry.
        assertEquals(listOf(entry), prefs.loadRecentTeleportLocations(derivedKey))
        assertTrue(canonicalPrefKey in sp.data)
        assertFalse(doubleHashedPrefKey in sp.data)
        assertEquals(listOf(entry), prefs.loadRecentTeleportLocations(customGrid.key))

        // Saving and clearing via the derived cache key must target the same single-hashed entry.
        val updatedEntry = entry.copy(regionName = "UpdatedDerivedRegion", timestampMs = 1_700_000_002_000L)
        prefs.saveRecentTeleportLocations(derivedKey, listOf(updatedEntry))
        assertTrue(canonicalPrefKey in sp.data)
        assertFalse(doubleHashedPrefKey in sp.data)
        assertEquals(listOf(updatedEntry), prefs.loadRecentTeleportLocations(customGrid.key))

        prefs.clearRecentTeleportLocations(derivedKey)
        assertFalse(canonicalPrefKey in sp.data)
        assertTrue(prefs.loadRecentTeleportLocations(customGrid.key).isEmpty())

        // Legacy raw custom grid key migration must still work on first read.
        val legacyEntry = entry.copy(regionName = "LegacyRawRegion", timestampMs = 1_700_000_003_000L)
        val legacyPrefKey = "recent_teleports_${ChatLogStore.sanitizeKey(customGrid.key)}"
        sp.data[legacyPrefKey] = RecentTeleportCodec.encode(listOf(legacyEntry))
        assertEquals(listOf(legacyEntry), prefs.loadRecentTeleportLocations(customGrid.key))
        assertFalse(legacyPrefKey in sp.data)
        assertTrue(canonicalPrefKey in sp.data)
        assertEquals(listOf(legacyEntry), prefs.loadRecentTeleportLocations(derivedKey))
    }

    @Test
    fun viewerHostWiresCanonicalAccountScopeSessionCacheClearsAndChatLogGridPurge() {
        val candidates = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt"),
        )
        val viewerHostSrc = candidates.first { it.isFile }.readText()
        assertTrue(viewerHostSrc.contains("prefs.canonicalAccountScope("))
        assertTrue(viewerHostSrc.contains("prefs.clearGridSessionCaches("))
        assertTrue(viewerHostSrc.contains("prefs.clearAllGridSessionCaches()"))
        assertTrue(viewerHostSrc.contains("chatLogStore.clearGrid("))
        assertTrue(viewerHostSrc.contains("recentTeleportLocations.value = prefs.loadRecentTeleportLocations(prefs.gridKey)"))
        assertTrue(viewerHostSrc.contains("switchActiveGridCacheLocked(Grid.AGNI)"))
    }

    @Test
    fun removeCustomGridSkipsSharedScopeCachePurgeWhenSurvivingGridAliasesCacheKey() {
        val sp = PerGridTestSharedPreferences()
        val prefs = Prefs(sp)
        val sharedAgentId = UUID.fromString("22222222-3333-4444-5555-666666666666")
        val localScope = GridCacheKey.fromGrid(Grid.LOCAL)

        prefs.gridKey = Grid.LOCAL.key
        prefs.activeGridCacheKey = localScope
        prefs.muteCacheStore.save(sharedAgentId, "1 $sharedAgentId LocalMuted|0\n", 777L)
        prefs.saveAvatarOverrides(mapOf(sharedAgentId to AvatarRenderOverride.ALWAYS_RENDER), localScope)
        val tpEntry = TeleportHistoryEntry("LocalRegion", 42L, 128f, 128f, 25f, 1_700_000_010_000L)
        prefs.saveRecentTeleportLocations(Grid.LOCAL.key, listOf(tpEntry))
        val _ = prefs.upsertSavedAccount(SavedAccountProfile(Grid.LOCAL.key, Grid.LOCAL.label, "Local Resident"))

        // Deleting legacy "mock" (which resolves to Grid.LOCAL's GridCacheKey) must leave Grid.LOCAL's caches intact.
        val _ = prefs.removeCustomGrid(Grid.LEGACY_MOCK_KEY)

        assertEquals(localScope, prefs.activeGridCacheKey)
        assertEquals(777L, prefs.loadCachedMuteList(sharedAgentId, localScope)?.crc)
        assertEquals(mapOf(sharedAgentId to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(localScope))
        assertEquals(listOf(tpEntry), prefs.loadRecentTeleportLocations(Grid.LOCAL.key))
        assertEquals(listOf(Grid.LOCAL.key), prefs.loadSavedAccounts().map { it.gridKey })

        // Deleting a built-in preset key directly must also preserve its own caches and saved accounts.
        val _ = prefs.removeCustomGrid(Grid.LOCAL.key)
        assertEquals(localScope, prefs.activeGridCacheKey)
        assertEquals(777L, prefs.loadCachedMuteList(sharedAgentId, localScope)?.crc)
        assertEquals(listOf(Grid.LOCAL.key), prefs.loadSavedAccounts().map { it.gridKey })

        // Adding and removing a custom-* grid whose login URI matches a built-in preset must share
        // the preset cache namespace and leave the built-in preset's caches intact on removal.
        val osgridScope = GridCacheKey.fromGrid(Grid.OSGRID)
        val osgridAgentId = UUID.fromString("33333333-4444-5555-6666-777777777777")
        val osgridTpEntry = TeleportHistoryEntry("OSgridPlaza", 99L, 128f, 128f, 25f, 1_700_000_020_000L)
        prefs.gridKey = Grid.OSGRID.key
        prefs.activeGridCacheKey = osgridScope
        prefs.muteCacheStore.save(osgridAgentId, "1 $osgridAgentId OSgridMuted|0\n", 888L)
        prefs.saveAvatarOverrides(mapOf(osgridAgentId to AvatarRenderOverride.ALWAYS_RENDER), osgridScope)
        prefs.saveRecentTeleportLocations(Grid.OSGRID.key, listOf(osgridTpEntry))
        val _ = prefs.upsertSavedAccount(SavedAccountProfile(Grid.OSGRID.key, Grid.OSGRID.label, "OSgrid Resident"))

        val aliasingCustomGrid = Grid(
            key = LoginClient.customGridKey(Grid.OSGRID.loginUrl, "osgrid-alias"),
            label = "My OSgrid Alias",
            loginUrl = "HTTPS://LOGIN.OSGRID.ORG:443/",
        )
        assertEquals(osgridScope, GridCacheKey.fromGrid(aliasingCustomGrid))
        val _ = prefs.addCustomGrid(aliasingCustomGrid)
        assertTrue(prefs.loadCustomGrids().any { it.key == aliasingCustomGrid.key })
        val _ = prefs.upsertSavedAccount(SavedAccountProfile(aliasingCustomGrid.key, aliasingCustomGrid.label, "Alias Resident"))

        val remainingCustom = prefs.removeCustomGrid(aliasingCustomGrid.key)
        assertTrue(remainingCustom.none { it.key == aliasingCustomGrid.key })
        assertEquals(osgridScope, prefs.activeGridCacheKey)
        assertEquals(888L, prefs.loadCachedMuteList(osgridAgentId, osgridScope)?.crc)
        assertEquals(mapOf(osgridAgentId to AvatarRenderOverride.ALWAYS_RENDER), prefs.loadAvatarOverrides(osgridScope))
        assertEquals(listOf(osgridTpEntry), prefs.loadRecentTeleportLocations(Grid.OSGRID.key))
        assertTrue(prefs.loadSavedAccounts().any { it.gridKey == Grid.OSGRID.key })
        assertTrue(prefs.loadSavedAccounts().none { it.gridKey == aliasingCustomGrid.key })
    }

    private fun PerGridTestSharedPreferences.keysContaining(fragment: String): Boolean = data.keys.any { it.contains(fragment) && it != "custom_grids" && it != "saved_account_profiles" }
}
