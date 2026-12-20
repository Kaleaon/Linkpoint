package app.linkpoint.viewer.data

import app.linkpoint.core.inventory.NotecardParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.KeyStoreException
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class OfflineOutboxStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun newAesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    @Test
    fun encryptsAtRestAndPersistsAcrossStoreReinstantiation() {
        val rootDir = File(tempFolder.root, "offline_outbox")
        val key = newAesKey()
        val peerId = UUID.randomUUID()
        val folderId = UUID.randomUUID()
        val scope = "agni_alice_hash"

        val store1 = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val imRes = store1.enqueueImReply(scope, peerId, "Bob Resident", "Secret subway IM reply")
        val noteRes = store1.enqueueNotecardDraft(scope, "Shopping List", "Weekend", "Buy boots and hair")
        val outfitRes = store1.enqueueOutfitEquip(scope, folderId, "Gala Dress", replace = true)

        assertTrue(imRes is OfflineOutboxResult.Ok)
        assertTrue(noteRes is OfflineOutboxResult.Ok)
        assertTrue(outfitRes is OfflineOutboxResult.Ok)

        // Verify raw file on disk contains no plaintext secrets.
        val encFile = File(File(rootDir, OfflineOutboxStore.sanitizeScope(scope)), "outbox.enc")
        assertTrue(encFile.isFile)
        val rawText = String(encFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse(rawText.contains("Secret subway IM reply"))
        assertFalse(rawText.contains("Buy boots and hair"))
        assertFalse(rawText.contains("Shopping List"))

        // Re-instantiate store (simulating force-stop and relaunch).
        val store2 = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val loaded = store2.loadItems(scope)
        assertEquals(3, loaded.size)
        assertTrue(loaded[0].payload is OfflineOutboxPayload.QueuedImReply)
        assertEquals("Secret subway IM reply", (loaded[0].payload as OfflineOutboxPayload.QueuedImReply).messageBody)
        assertTrue(loaded[1].payload is OfflineOutboxPayload.OfflineNotecardDraft)
        assertEquals("Buy boots and hair", (loaded[1].payload as OfflineOutboxPayload.OfflineNotecardDraft).bodyText)
        assertTrue(loaded[2].payload is OfflineOutboxPayload.DeferredOutfitEquip)
        assertEquals(folderId.toString(), (loaded[2].payload as OfflineOutboxPayload.DeferredOutfitEquip).folderId)
    }

    @Test
    fun failsClosedWithoutWritingPlaintextWhenKeystoreUnavailable() {
        val rootDir = File(tempFolder.root, "offline_outbox_fail_closed")
        val store = OfflineOutboxStore(
            rootDir = rootDir,
            keyProvider = { throw KeyStoreException("Hardware keystore unavailable") },
        )

        val res = store.enqueueNotecardDraft(
            accountScope = "agni_alice",
            title = "Private Draft",
            bodyText = "Must never touch disk in plaintext",
        )
        assertTrue(res is OfflineOutboxResult.Error)
        assertEquals(OfflineOutboxError.ENCRYPTION_UNAVAILABLE, (res as OfflineOutboxResult.Error).code)
        assertFalse(File(rootDir, "agni_alice/outbox.enc").exists())
    }

    @Test
    fun isolatesItemsStrictlyByCanonicalAccountScope() {
        val rootDir = File(tempFolder.root, "offline_outbox_isolation")
        val key = newAesKey()
        val store = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })

        val mainScope = "agni_main_avatar"
        val altScope = "agni_alt_avatar"
        val aditiScope = "aditi_main_avatar"

        assertTrue(store.enqueueNotecardDraft(mainScope, "Main Note", "", "Main body") is OfflineOutboxResult.Ok)
        assertTrue(store.enqueueNotecardDraft(altScope, "Alt Note", "", "Alt body") is OfflineOutboxResult.Ok)

        assertEquals(1, store.loadItems(mainScope).size)
        assertEquals("Main Note", (store.loadItems(mainScope)[0].payload as OfflineOutboxPayload.OfflineNotecardDraft).title)
        assertEquals(1, store.loadItems(altScope).size)
        assertEquals("Alt Note", (store.loadItems(altScope)[0].payload as OfflineOutboxPayload.OfflineNotecardDraft).title)
        assertTrue(store.loadItems(aditiScope).isEmpty())
    }

    @Test
    fun enforcesNotecard65536ByteUtf8Limit() {
        val rootDir = File(tempFolder.root, "offline_outbox_limit")
        val key = newAesKey()
        val store = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val scope = "agni_alice"

        val exactLimitBody = "a".repeat(NotecardParser.MAX_NOTECARD_BODY_BYTES)
        val exactRes = store.enqueueNotecardDraft(scope, "Exact", "", exactLimitBody)
        assertTrue(exactRes is OfflineOutboxResult.Ok)

        val overLimitBody = "a".repeat(NotecardParser.MAX_NOTECARD_BODY_BYTES + 1)
        val overRes = store.enqueueNotecardDraft(scope, "TooBig", "", overLimitBody)
        assertTrue(overRes is OfflineOutboxResult.Error)
        assertEquals(OfflineOutboxError.NOTECARD_TOO_LARGE, (overRes as OfflineOutboxResult.Error).code)

        // Multi-byte UTF-8 character (3 bytes each) exceeding 65,536 bytes.
        val multiByteOver = "\u2603".repeat(21_846) // 65,538 bytes
        val multiRes = store.enqueueNotecardDraft(scope, "MultiByteTooBig", "", multiByteOver)
        assertTrue(multiRes is OfflineOutboxResult.Error)
        assertEquals(OfflineOutboxError.NOTECARD_TOO_LARGE, (multiRes as OfflineOutboxResult.Error).code)
    }

    @Test
    fun replaceOutfitReplacesPriorPendingReplaceOutfitEntryOnly() {
        val rootDir = File(tempFolder.root, "offline_outbox_outfit")
        val key = newAesKey()
        val store = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val scope = "agni_alice"

        val outfit1 = UUID.randomUUID()
        val outfit2 = UUID.randomUUID()
        val addAccessory = UUID.randomUUID()

        assertTrue(store.enqueueOutfitEquip(scope, outfit1, "Outfit One", replace = true) is OfflineOutboxResult.Ok)
        assertTrue(store.enqueueOutfitEquip(scope, addAccessory, "Glasses", replace = false) is OfflineOutboxResult.Ok)
        assertTrue(store.enqueueOutfitEquip(scope, outfit2, "Outfit Two", replace = true) is OfflineOutboxResult.Ok)

        val loaded = store.loadItems(scope)
        assertEquals(2, loaded.size)
        val payloads = loaded.map { it.payload as OfflineOutboxPayload.DeferredOutfitEquip }
        assertTrue(payloads.any { it.folderId == addAccessory.toString() && !it.replace })
        assertTrue(payloads.any { it.folderId == outfit2.toString() && it.replace })
        assertFalse(payloads.any { it.folderId == outfit1.toString() })
    }

    @Test
    fun enforcesBoundedQueueLimitAndStaleDetectionAndClearAccount() {
        val rootDir = File(tempFolder.root, "offline_outbox_bounds")
        val key = newAesKey()
        var fakeNow = 1_700_000_000_000L
        val store = OfflineOutboxStore(
            rootDir = rootDir,
            clockMs = { fakeNow },
            keyProvider = { key },
        )
        val scope = "agni_alice"

        repeat(OfflineOutboxStore.MAX_ITEMS_PER_ACCOUNT) { idx ->
            val res = store.enqueueNotecardDraft(scope, "Note $idx", "", "Body $idx")
            assertTrue("Expected item $idx to succeed", res is OfflineOutboxResult.Ok)
        }
        val overflow = store.enqueueNotecardDraft(scope, "Overflow", "", "Body")
        assertTrue(overflow is OfflineOutboxResult.Error)
        assertEquals(OfflineOutboxError.QUEUE_FULL, (overflow as OfflineOutboxResult.Error).code)

        // Stale indicator (> 24h)
        val firstItem = store.loadItems(scope).first()
        assertFalse(firstItem.isStale(nowMs = fakeNow + OfflineOutboxStore.STALE_ITEM_AGE_MS - 1L))
        assertTrue(firstItem.isStale(nowMs = fakeNow + OfflineOutboxStore.STALE_ITEM_AGE_MS))

        // Peer directory + clearAccount purges all encrypted files for that scope.
        assertTrue(store.recordImPeer(scope, "im_123", UUID.randomUUID(), "Friend"))
        assertEquals(1, store.loadImPeers(scope).size)
        assertTrue(store.clearAccount(scope))
        assertTrue(store.loadItems(scope).isEmpty())
        assertTrue(store.loadImPeers(scope).isEmpty())
        assertFalse(File(rootDir, OfflineOutboxStore.sanitizeScope(scope)).exists())
    }

    @Test
    fun restoreItemPreservesOriginalIdTimestampsStatusAndPayload() {
        val rootDir = File(tempFolder.root, "offline_outbox_restore")
        val key = newAesKey()
        var fakeNow = 1_700_000_000_000L
        val store = OfflineOutboxStore(
            rootDir = rootDir,
            clockMs = { fakeNow },
            keyProvider = { key },
        )
        val scope = "agni_alice"

        val first = (store.enqueueNotecardDraft(scope, "First Note", "Desc 1", "Body 1") as OfflineOutboxResult.Ok).value
        fakeNow += 5_000L
        val second = (store.enqueueNotecardDraft(scope, "Second Note", "Desc 2", "Body 2") as OfflineOutboxResult.Ok).value
        val markedFirst = (
            store.markStatus(
                accountScope = scope,
                itemId = first.id,
                status = OfflineOutboxItemStatus.FAILED,
                lastError = null,
                lastErrorCode = OfflineOutboxSyncFailureCode.NETWORK_TIMEOUT,
            ) as OfflineOutboxResult.Ok
            ).value

        assertTrue(store.removeItem(scope, markedFirst.id))
        assertEquals(listOf(second.id), store.loadItems(scope).map { it.id })

        val restoredRes = store.restoreItem(scope, markedFirst)
        assertTrue(restoredRes is OfflineOutboxResult.Ok)
        val reloaded = store.loadItems(scope)
        assertEquals(listOf(markedFirst.id, second.id), reloaded.map { it.id })
        assertEquals(markedFirst, reloaded[0])

        // Idempotent when called again for the same item ID.
        val duplicateRestore = store.restoreItem(scope, markedFirst)
        assertTrue(duplicateRestore is OfflineOutboxResult.Ok)
        assertEquals(2, store.loadItems(scope).size)
    }

    @Test
    fun deserializesLegacyEncryptedItemWithLastErrorAndNoFailureCode() {
        val rootDir = File(tempFolder.root, "offline_outbox_legacy")
        val key = newAesKey()
        val scope = "agni_alice"

        val store1 = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val item = (store1.enqueueNotecardDraft(scope, "Legacy Note", "", "Body") as OfflineOutboxResult.Ok).value
        val marked = store1.markStatus(
            accountScope = scope,
            itemId = item.id,
            status = OfflineOutboxItemStatus.FAILED,
            lastError = "Legacy raw error message",
            lastErrorCode = null,
        )
        assertTrue(marked is OfflineOutboxResult.Ok)

        val store2 = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val loaded = store2.loadItems(scope)
        assertEquals(1, loaded.size)
        assertEquals(OfflineOutboxItemStatus.FAILED, loaded[0].status)
        assertEquals("Legacy raw error message", loaded[0].lastError)
        assertEquals(null, loaded[0].lastErrorCode)
    }

    @Test
    fun cachesPeersInMemoryAndSkipsRedundantWritesWhenUnchanged() {
        val rootDir = File(tempFolder.root, "offline_outbox_peer_cache")
        val key = newAesKey()
        val keyLookups = AtomicInteger(0)
        val diskWrites = AtomicInteger(0)
        val scheduledTasks = CopyOnWriteArrayList<() -> Unit>()
        var fakeNow = 1_700_000_000_000L
        val scope = "agni_alice"
        val peerId = UUID.randomUUID()

        val store = OfflineOutboxStore(
            rootDir = rootDir,
            clockMs = { fakeNow },
            keyProvider = {
                val _ = keyLookups.incrementAndGet()
                key
            },
            peerFlushScheduler = { _, task ->
                val _ = scheduledTasks.add(task)
            },
            peerFileWriter = { file, bytes ->
                val _ = diskWrites.incrementAndGet()
                OfflineOutboxStore.writeEncryptedAtomically(file, bytes)
            },
        )

        // First record marks dirty and schedules one background flush without blocking on disk.
        assertTrue(store.recordImPeer(scope, "im_bob", peerId, "Bob Resident"))
        assertEquals(0, diskWrites.get())
        assertEquals(1, scheduledTasks.size)

        // Run the coalesced flush.
        scheduledTasks.removeAt(0).invoke()
        assertEquals(1, diskWrites.get())
        assertEquals(1, keyLookups.get())

        val encFile = File(File(rootDir, OfflineOutboxStore.sanitizeScope(scope)), "peers.enc")
        assertTrue(encFile.isFile)
        val rawText = String(encFile.readBytes(), Charsets.ISO_8859_1)
        assertFalse(rawText.contains("Bob Resident"))
        assertFalse(rawText.contains(peerId.toString()))

        // Repeated messages for the same unchanged peer must not schedule flushes or rewrite disk.
        repeat(50) {
            fakeNow += 5_000L
            assertTrue(store.recordImPeer(scope, "im_bob", peerId, "Bob Resident"))
        }
        assertEquals(0, scheduledTasks.size)
        assertEquals(1, diskWrites.get())

        // Cached reads serve directly from memory with original timestamp preserved.
        val peers = store.loadImPeers(scope)
        assertEquals(1, peers.size)
        assertEquals("Bob Resident", peers[0].displayName)
        assertEquals(1_700_000_000_000L, peers[0].updatedAtMs)
    }

    @Test
    fun updatesPeerMetadataAndCoalescesBurstWritesOffCriticalPath() {
        val rootDir = File(tempFolder.root, "offline_outbox_peer_coalesce")
        val key = newAesKey()
        val diskWrites = AtomicInteger(0)
        val scheduledTasks = CopyOnWriteArrayList<() -> Unit>()
        var fakeNow = 1_700_000_000_000L
        val scope = "agni_alice"

        val store = OfflineOutboxStore(
            rootDir = rootDir,
            clockMs = { fakeNow },
            keyProvider = { key },
            peerFlushScheduler = { _, task ->
                val _ = scheduledTasks.add(task)
            },
            peerFileWriter = { file, bytes ->
                val _ = diskWrites.incrementAndGet()
                OfflineOutboxStore.writeEncryptedAtomically(file, bytes)
            },
        )

        val peer1 = UUID.randomUUID()
        val peer2 = UUID.randomUUID()
        val peer2Replacement = UUID.randomUUID()
        val peer3 = UUID.randomUUID()

        assertTrue(store.recordImPeer(scope, "im_1", peer1, "Alice"))
        fakeNow += 100L
        assertTrue(store.recordImPeer(scope, "im_2", peer2, "Bob"))
        fakeNow += 100L
        assertTrue(store.recordImPeer(scope, "im_3", peer3, "Charlie"))
        fakeNow += 100L
        // Rename peer1 and update peer2's UUID within the same coalescing window.
        assertTrue(store.recordImPeer(scope, "im_1", peer1, "Alice Renamed"))
        fakeNow += 100L
        assertTrue(store.recordImPeer(scope, "im_2", peer2Replacement, "Bob"))

        // No synchronous disk writes on the critical path, and only one coalesced flush scheduled.
        assertEquals(0, diskWrites.get())
        assertEquals(1, scheduledTasks.size)

        // In-memory cache reflects the latest metadata immediately.
        val inMemory = store.loadImPeers(scope).associateBy { it.channelKey }
        assertEquals(3, inMemory.size)
        assertEquals("Alice Renamed", inMemory["im_1"]?.displayName)
        assertEquals(peer2Replacement.toString(), inMemory["im_2"]?.peerId)
        assertEquals("Charlie", inMemory["im_3"]?.displayName)

        // Execute the single coalesced flush.
        scheduledTasks.removeAt(0).invoke()
        assertEquals(1, diskWrites.get())

        // Re-instantiate store to confirm all coalesced changes persisted encrypted on disk.
        val reloaded = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val persisted = reloaded.loadImPeers(scope).associateBy { it.channelKey }
        assertEquals(3, persisted.size)
        assertEquals("Alice Renamed", persisted["im_1"]?.displayName)
        assertEquals(peer2Replacement.toString(), persisted["im_2"]?.peerId)
        assertEquals("Charlie", persisted["im_3"]?.displayName)
    }

    @Test
    fun peerFlushDoesNotBlockOutboxLockOrInFlightPeerMutations() {
        val rootDir = File(tempFolder.root, "offline_outbox_peer_concurrency")
        val key = newAesKey()
        val scope = "agni_alice"
        val peer1 = UUID.randomUUID()
        val peer2 = UUID.randomUUID()

        val firstWriteEntered = CountDownLatch(1)
        val allowFirstWriteToFinish = CountDownLatch(1)
        val blockFirstWrite = AtomicBoolean(true)
        val scheduledTasks = CopyOnWriteArrayList<() -> Unit>()

        val store = OfflineOutboxStore(
            rootDir = rootDir,
            keyProvider = { key },
            peerFlushScheduler = { _, task ->
                val _ = scheduledTasks.add(task)
            },
            peerFileWriter = { file, bytes ->
                if (blockFirstWrite.compareAndSet(true, false)) {
                    firstWriteEntered.countDown()
                    val _ = allowFirstWriteToFinish.await(5, TimeUnit.SECONDS)
                }
                OfflineOutboxStore.writeEncryptedAtomically(file, bytes)
            },
        )

        assertTrue(store.recordImPeer(scope, "im_1", peer1, "Peer One"))
        assertEquals(1, scheduledTasks.size)

        val flushSucceeded = AtomicBoolean(false)
        val flushThread = Thread {
            scheduledTasks.removeAt(0).invoke()
            flushSucceeded.set(true)
        }.apply { start() }

        assertTrue("Expected background flush to enter disk write", firstWriteEntered.await(5, TimeUnit.SECONDS))

        // While the peer flush is blocked in disk I/O (simulating fd.sync()),
        // outbox operations and cached peer operations must not block.
        val enqueueRes = store.enqueueNotecardDraft(scope, "Concurrent Note", "", "Body while peer flushes")
        assertTrue(enqueueRes is OfflineOutboxResult.Ok)
        assertEquals(1, store.loadItems(scope).size)
        assertEquals(1, store.loadImPeers(scope).size)
        assertTrue(store.recordImPeer(scope, "im_1", peer1, "Peer One"))
        assertTrue(store.recordImPeer(scope, "im_2", peer2, "Peer Two"))
        // Mutation during an in-flight flush must schedule a follow-up flush.
        assertEquals(1, scheduledTasks.size)

        allowFirstWriteToFinish.countDown()
        flushThread.join(5_000L)
        assertTrue(flushSucceeded.get())

        // Execute the follow-up flush and confirm both peers persisted.
        scheduledTasks.removeAt(0).invoke()
        val reloaded = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        val persisted = reloaded.loadImPeers(scope).associateBy { it.channelKey }
        assertEquals(2, persisted.size)
        assertEquals("Peer One", persisted["im_1"]?.displayName)
        assertEquals("Peer Two", persisted["im_2"]?.displayName)
    }

    @Test
    fun clearAccountAndClearGridCancelPendingUnflushedPeerWrites() {
        val rootDir = File(tempFolder.root, "offline_outbox_clear_pending")
        val key = newAesKey()
        val scheduledTasks = CopyOnWriteArrayList<() -> Unit>()

        val store = OfflineOutboxStore(
            rootDir = rootDir,
            keyProvider = { key },
            peerFlushScheduler = { _, task ->
                val _ = scheduledTasks.add(task)
            },
        )

        assertTrue(store.recordImPeer("agni_alice", "im_a", UUID.randomUUID(), "Friend A"))
        assertTrue(store.recordImPeer("agni_bob", "im_b", UUID.randomUUID(), "Friend B"))
        assertTrue(store.recordImPeer("aditi_alice", "im_c", UUID.randomUUID(), "Friend C"))
        assertEquals(1, scheduledTasks.size)

        assertTrue(store.clearAccount("agni_alice"))
        assertTrue(store.loadImPeers("agni_alice").isEmpty())

        assertEquals(1, store.clearGrid("agni"))
        assertTrue(store.loadImPeers("agni_bob").isEmpty())

        // Running the previously scheduled flush must not recreate cleared accounts on disk.
        scheduledTasks.removeAt(0).invoke()
        assertFalse(File(rootDir, OfflineOutboxStore.sanitizeScope("agni_alice")).exists())
        assertFalse(File(rootDir, OfflineOutboxStore.sanitizeScope("agni_bob")).exists())
        assertTrue(File(File(rootDir, OfflineOutboxStore.sanitizeScope("aditi_alice")), "peers.enc").isFile)

        val reloaded = OfflineOutboxStore(rootDir = rootDir, keyProvider = { key })
        assertTrue(reloaded.loadImPeers("agni_alice").isEmpty())
        assertTrue(reloaded.loadImPeers("agni_bob").isEmpty())
        assertEquals(1, reloaded.loadImPeers("aditi_alice").size)
    }

    @Test
    fun peerFlushFailsClosedWithoutWritingPlaintextWhenKeystoreUnavailable() {
        val rootDir = File(tempFolder.root, "offline_outbox_peer_fail_closed")
        val scheduledTasks = CopyOnWriteArrayList<() -> Unit>()
        val store = OfflineOutboxStore(
            rootDir = rootDir,
            keyProvider = { throw KeyStoreException("Hardware keystore unavailable") },
            peerFlushScheduler = { _, task ->
                val _ = scheduledTasks.add(task)
            },
        )

        assertTrue(store.recordImPeer("agni_alice", "im_secret", UUID.randomUUID(), "Secret Peer"))
        assertFalse(store.flushPendingPeers())
        assertFalse(File(rootDir, "agni_alice/peers.enc").exists())
    }
}
