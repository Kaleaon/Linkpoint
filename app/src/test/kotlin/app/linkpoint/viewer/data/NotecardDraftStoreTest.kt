package app.linkpoint.viewer.data

import app.linkpoint.core.cache.GridCacheKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.Base64
import java.util.UUID

/** Behavioral tests for the grid- and account-scoped [NotecardDraftStore]. */
class NotecardDraftStoreTest {

    private fun newStore(): Pair<NotecardDraftStore, File> {
        val root = Files.createTempDirectory("notecard-drafts").toFile()
        return NotecardDraftStore(root) to root
    }

    private fun canonicalScope(gridKey: String, hexChar: Char): String = "${gridKey}_${hexChar.toString().repeat(64)}"

    private fun writeLegacyFlatDraft(
        root: File,
        accountKey: String,
        key: NotecardDraftKey,
        draft: NotecardDraft,
    ): File {
        val legacyDir = File(root, NotecardDraftStore.accountDirName(accountKey.trim()))
        assertTrue(legacyDir.isDirectory || legacyDir.mkdirs())
        val file = File(legacyDir, key.storageKey + NotecardDraftStore.FILE_SUFFIX)
        val enc = Base64.getEncoder()
        val content = listOf(
            "linkpoint-notecard-draft-v1",
            key.storageKey,
            draft.updatedAtMs.toString(),
            enc.encodeToString(draft.title.toByteArray(Charsets.UTF_8)),
            enc.encodeToString(draft.bodyText.toByteArray(Charsets.UTF_8)),
        ).joinToString(separator = "\n", postfix = "\n")
        file.writeText(content, Charsets.UTF_8)
        return file
    }

    @Test
    fun roundTripsTitleAndBodyWithUnicodeAndNewlines() {
        val (store, _) = newStore()
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        val draft = NotecardDraft(key, "Título ✎", "line one\nline two\t☃", 1_700_000_000_000L)

        assertTrue(store.save("grid:alice", key, draft))
        assertTrue(store.exists("grid:alice", key))
        assertEquals(draft, store.load("grid:alice", key))
    }

    @Test
    fun draftsAreIsolatedPerAccountAndPerTarget() {
        val (store, _) = newStore()
        val itemId = UUID.randomUUID()
        val edit = NotecardDraftKey.Edit(itemId)
        val create = NotecardDraftKey.Create(itemId)
        val draft = NotecardDraft(edit, "Mine", "secret body", 42L)

        assertTrue(store.save("grid:alice", edit, draft))
        assertNull(store.load("grid:bob", edit))
        assertNull(store.load("other-grid:alice", edit))
        assertNull(store.load("grid:alice", create))
        assertEquals(draft, store.load("grid:alice", edit))
    }

    @Test
    fun canonicalScopeWritesToTwoLevelGridAndAccountHashLayout() {
        val (store, root) = newStore()
        val accountHash = "a".repeat(64)
        val scope = "agni_$accountHash"
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        val draft = NotecardDraft(key, "Grid Scoped", "body text", 123L)

        assertTrue(store.save(scope, key, draft))

        val expectedFile = File(File(File(root, "agni"), accountHash), key.storageKey + NotecardDraftStore.FILE_SUFFIX)
        assertTrue("Expected draft at $expectedFile", expectedFile.isFile)
        assertEquals(draft, store.load(scope, key))
    }

    @Test
    fun nonCanonicalScopeFallsBackToFlatHashedDirectoryWithoutRawNameOnDisk() {
        val (store, root) = newStore()
        val rawKey = "agni:Alice SecretResident"
        val key = NotecardDraftKey.Create(UUID.randomUUID())
        val draft = NotecardDraft(key, "Title", "Body", 99L)

        assertTrue(store.save(rawKey, key, draft))

        val expectedFile = File(
            File(root, NotecardDraftStore.accountDirName(rawKey)),
            key.storageKey + NotecardDraftStore.FILE_SUFFIX,
        )
        assertTrue(expectedFile.isFile)
        assertTrue(root.walkTopDown().none { it.name.contains("Alice", ignoreCase = true) })
        assertTrue(root.walkTopDown().none { it.name.contains("SecretResident", ignoreCase = true) })
    }

    @Test
    fun lazyMigrationOnLoadMovesLegacyFlatDraftIntoCanonicalGridDirectoryAndPrunesEmptyLegacyDir() {
        val (store, root) = newStore()
        val accountHash = "b".repeat(64)
        val scope = "custom_grid_$accountHash"
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        val draft = NotecardDraft(key, "Legacy Note", "migrated body", 777L)
        val legacyFile = writeLegacyFlatDraft(root, scope, key, draft)
        val legacyDir = legacyFile.parentFile!!

        assertEquals(legacyFile.length(), store.sharedLegacyBytesOnDisk())
        assertTrue(store.perGridBytesOnDisk().isEmpty())

        assertEquals(draft, store.load(scope, key))

        val canonicalFile = File(File(File(root, "custom_grid"), accountHash), key.storageKey + NotecardDraftStore.FILE_SUFFIX)
        assertTrue("Legacy draft must be moved to canonical path", canonicalFile.isFile)
        assertFalse("Legacy file must be removed after migration", legacyFile.exists())
        assertFalse("Empty legacy account directory must be pruned", legacyDir.exists())
        assertEquals(0L, store.sharedLegacyBytesOnDisk())
        assertEquals(mapOf("custom_grid" to canonicalFile.length()), store.perGridBytesOnDisk())
    }

    @Test
    fun lazyMigrationOnExistsSaveAndClearCleansUpLegacyFiles() {
        val (store, root) = newStore()
        val accountHash = "c".repeat(64)
        val scope = "aditi_$accountHash"

        // 1) exists() migrates legacy file into canonical dir
        val existsKey = NotecardDraftKey.Edit(UUID.randomUUID())
        val existsDraft = NotecardDraft(existsKey, "Exists", "body", 10L)
        val existsLegacy = writeLegacyFlatDraft(root, scope, existsKey, existsDraft)
        assertTrue(store.exists(scope, existsKey))
        val existsCanonical = File(File(File(root, "aditi"), accountHash), existsKey.storageKey + NotecardDraftStore.FILE_SUFFIX)
        assertTrue(existsCanonical.isFile)
        assertFalse(existsLegacy.exists())
        assertFalse(existsLegacy.parentFile!!.exists())

        // 2) save() writes canonical file and removes legacy duplicate + prunes legacy dir
        val saveKey = NotecardDraftKey.Edit(UUID.randomUUID())
        val oldDraft = NotecardDraft(saveKey, "Old", "old body", 20L)
        val newDraft = NotecardDraft(saveKey, "New", "new body", 30L)
        val saveLegacy = writeLegacyFlatDraft(root, scope, saveKey, oldDraft)
        assertTrue(store.save(scope, saveKey, newDraft))
        assertEquals(newDraft, store.load(scope, saveKey))
        assertFalse(saveLegacy.exists())
        assertFalse(saveLegacy.parentFile!!.exists())

        // 3) clear() removes legacy file and prunes empty legacy dir
        val clearKey = NotecardDraftKey.Create(UUID.randomUUID())
        val clearLegacy = writeLegacyFlatDraft(root, scope, clearKey, NotecardDraft(clearKey, "Bye", "body", 40L))
        assertTrue(store.clear(scope, clearKey))
        assertFalse(clearLegacy.exists())
        assertFalse(clearLegacy.parentFile!!.exists())
        assertFalse(store.exists(scope, clearKey))
    }

    @Test
    fun clearAccountDeletesCanonicalAndLegacyDirsAndPrunesEmptyGridParent() {
        val (store, root) = newStore()
        val aliceScope = canonicalScope("agni", '1')
        val bobScope = canonicalScope("agni", '2')
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        val aliceDraft = NotecardDraft(key, "Alice", "alice body", 1L)
        val bobDraft = NotecardDraft(key, "Bob", "bob body", 2L)

        assertTrue(store.save(aliceScope, key, aliceDraft))
        assertTrue(store.save(bobScope, key, bobDraft))
        val aliceLegacy = writeLegacyFlatDraft(root, aliceScope, NotecardDraftKey.Create(UUID.randomUUID()), aliceDraft)

        // Removing Alice leaves Bob and the agni grid directory intact
        store.clearAccount(aliceScope)
        assertFalse(store.exists(aliceScope, key))
        assertFalse(aliceLegacy.parentFile!!.exists())
        assertEquals(bobDraft, store.load(bobScope, key))
        assertTrue(File(root, "agni").isDirectory)

        // Removing the last account on agni prunes the empty agni grid directory
        store.clearAccount(bobScope)
        assertFalse(store.exists(bobScope, key))
        assertFalse("Empty grid parent directory should be pruned", File(root, "agni").exists())
    }

    @Test
    fun clearGridDeletesOnlyTargetGridAndIgnoresBlankKeys() {
        val (store, root) = newStore()
        val defaultScope = canonicalScope(GridCacheKey.DEFAULT, 'd')
        val agniScope = canonicalScope("agni", 'a')
        val customScope = canonicalScope("custom_grid", 'e')
        val key = NotecardDraftKey.Edit(UUID.randomUUID())

        assertTrue(store.save(defaultScope, key, NotecardDraft(key, "Def", "default body", 1L)))
        assertTrue(store.save(agniScope, key, NotecardDraft(key, "Agni", "agni body", 2L)))
        assertTrue(store.save(customScope, key, NotecardDraft(key, "Custom", "custom body", 3L)))

        // Blank grid key must be ignored so GridCacheKey.DEFAULT is protected
        store.clearGrid("")
        store.clearGrid("   ")
        assertTrue(store.exists(defaultScope, key))

        store.clearGrid("custom_grid")
        assertFalse(store.exists(customScope, key))
        assertFalse(File(root, "custom_grid").exists())
        assertTrue(store.exists(defaultScope, key))
        assertTrue(store.exists(agniScope, key))
    }

    @Test
    fun clearAllAndByteReportingSeparateCanonicalPerGridAndSharedLegacyBytes() {
        val (store, root) = newStore()
        val agniAlice = canonicalScope("agni", 'a')
        val agniBob = canonicalScope("agni", 'b')
        val osgridAlice = canonicalScope("osgrid", 'c')
        val key = NotecardDraftKey.Edit(UUID.randomUUID())

        assertTrue(store.save(agniAlice, key, NotecardDraft(key, "A", "agni alice", 1L)))
        assertTrue(store.save(agniBob, key, NotecardDraft(key, "B", "agni bob", 2L)))
        assertTrue(store.save(osgridAlice, key, NotecardDraft(key, "O", "osgrid alice", 3L)))
        val legacyFile = writeLegacyFlatDraft(root, "legacy:user", key, NotecardDraft(key, "L", "legacy body", 4L))

        val perGrid = store.perGridBytesOnDisk()
        assertEquals(setOf("agni", "osgrid"), perGrid.keys)
        assertTrue((perGrid["agni"] ?: 0L) > 0L)
        assertTrue((perGrid["osgrid"] ?: 0L) > 0L)
        assertEquals(legacyFile.length(), store.sharedLegacyBytesOnDisk())

        store.clearAll()
        assertTrue(store.perGridBytesOnDisk().isEmpty())
        assertEquals(0L, store.sharedLegacyBytesOnDisk())
        assertFalse(store.exists(agniAlice, key))
        assertFalse(store.exists(osgridAlice, key))
    }

    @Test
    fun corruptOrMismatchedContentFailsClosed() {
        val (store, root) = newStore()
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        assertTrue(store.save("grid:alice", key, NotecardDraft(key, "T", "B", 1L)))
        val file = root.walkTopDown().first { it.name.endsWith(NotecardDraftStore.FILE_SUFFIX) }

        file.writeText("not a draft\n")
        assertNull(store.load("grid:alice", key))

        file.writeText(
            "linkpoint-notecard-draft-v1\nedit-${UUID.randomUUID()}\n1\nVA==\nQg==\n",
        )
        assertNull(store.load("grid:alice", key))
    }

    @Test
    fun clearRemovesDraftAndMissingClearSucceeds() {
        val (store, _) = newStore()
        val key = NotecardDraftKey.Create(UUID.randomUUID())
        assertTrue(store.clear("grid:alice", key))
        assertTrue(store.save("grid:alice", key, NotecardDraft(key, "T", "B", 1L)))
        assertTrue(store.clear("grid:alice", key))
        assertFalse(store.exists("grid:alice", key))
        assertNull(store.load("grid:alice", key))
    }

    @Test
    fun blankAccountAndOverCapBodyAreRejected() {
        val (store, _) = newStore()
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        val draft = NotecardDraft(key, "T", "B", 1L)
        assertFalse(store.save("  ", key, draft))
        assertNull(store.load("", key))
        assertFalse(store.exists("", key))
        assertFalse(store.clear("", key))

        val overCap = NotecardDraft(
            key,
            "T",
            "x".repeat(NotecardDraftStore.MAX_BODY_CHARS + 1),
            1L,
        )
        assertFalse(store.save("grid:alice", key, overCap))
        assertFalse(store.exists("grid:alice", key))
    }

    @Test
    fun saveLeavesNoTempFileAndOverwritesAtomically() {
        val (store, root) = newStore()
        val key = NotecardDraftKey.Edit(UUID.randomUUID())
        assertTrue(store.save("grid:alice", key, NotecardDraft(key, "Old", "old", 1L)))
        val updated = NotecardDraft(key, "New", "new", 2L)
        assertTrue(store.save("grid:alice", key, updated))
        assertEquals(updated, store.load("grid:alice", key))
        assertTrue(root.walkTopDown().none { it.name.endsWith(".tmp") })
    }

    @Test
    fun meaningfulChangesTruthTable() {
        val create = NotecardDraftKey.Create(UUID.randomUUID())
        val edit = NotecardDraftKey.Edit(UUID.randomUUID())
        fun draft(key: NotecardDraftKey, title: String, body: String) = NotecardDraft(key, title, body, 0L)

        assertFalse(draft(create, "New Notecard", "").hasMeaningfulChanges(true, "New Notecard", ""))
        assertFalse(draft(create, "New Notecard", "  \n").hasMeaningfulChanges(true, "New Notecard", ""))
        assertTrue(draft(create, "Renamed", "").hasMeaningfulChanges(true, "New Notecard", ""))
        assertTrue(draft(create, "New Notecard", "hi").hasMeaningfulChanges(true, "New Notecard", ""))
        assertFalse(draft(edit, "Card", "same").hasMeaningfulChanges(false, "New Notecard", "same"))
        assertTrue(draft(edit, "Card", "changed").hasMeaningfulChanges(false, "New Notecard", "same"))
    }
}
