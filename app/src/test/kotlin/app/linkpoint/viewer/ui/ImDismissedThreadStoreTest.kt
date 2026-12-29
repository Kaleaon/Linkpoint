package app.linkpoint.viewer.ui

import app.linkpoint.viewer.ImDismissedThreadStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class ImDismissedThreadStoreTest {

    @Test
    fun dismissTracksLatestTimestampAndReopenClearsOnlyTargetPeer() {
        val store = ImDismissedThreadStore()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()

        store.dismiss(peerA, 2_000L)
        store.dismiss(peerB, 3_000L)
        assertEquals(2_000L, store.dismissedAtMs.value[peerA])
        assertEquals(3_000L, store.dismissedAtMs.value[peerB])

        // Earlier timestamp does not move dismissal backwards.
        store.dismiss(peerA, 1_500L)
        assertEquals(2_000L, store.dismissedAtMs.value[peerA])

        // Later timestamp advances dismissal watermark.
        store.dismiss(peerA, 4_000L)
        assertEquals(4_000L, store.dismissedAtMs.value[peerA])

        // Reopen removes only peerA.
        store.reopen(peerA)
        assertFalse(peerA in store.dismissedAtMs.value)
        assertEquals(3_000L, store.dismissedAtMs.value[peerB])
    }

    @Test
    fun bindAccountPreservesSameAccountReconnectAndClearsOnAccountSwitch() {
        val store = ImDismissedThreadStore()
        val peer = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.dismiss(peer, 5_000L)

        // Same-account reconnect keeps dismissed threads intact.
        store.bindAccount("agni_Alice Resident")
        assertEquals(5_000L, store.dismissedAtMs.value[peer])

        // Switching to a different account clears dismissed threads.
        store.bindAccount("agni_Bob Resident")
        assertTrue(store.dismissedAtMs.value.isEmpty())
    }

    @Test
    fun clearAllRemovesDismissedThreadsOnLogout() {
        val store = ImDismissedThreadStore()
        val peer = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.dismiss(peer, 1_000L)
        assertEquals(1, store.dismissedAtMs.value.size)

        store.clearAll()
        assertTrue(store.dismissedAtMs.value.isEmpty())
    }
}
