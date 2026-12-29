package app.linkpoint.viewer

import app.linkpoint.viewer.ui.GroupListSortMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/**
 * Pure-JVM unit tests for [ChatNavigationStateStore] verifying thread selection mutual
 * exclusivity, inbox/group filters, per-conversation transcript search and scroll anchor
 * persistence, account binding, and logout reset.
 */
class ChatNavigationStateStoreTest {

    @Test
    fun imAndConferenceSelectionsAreMutuallyExclusiveWhileGroupStaysIndependent() {
        val store = ChatNavigationStateStore()
        val peerA = UUID.randomUUID()
        val confA = UUID.randomUUID()
        val groupA = UUID.randomUUID()

        store.openImPeer(peerA, "Alice Resident")
        store.openGroup(groupA, "Builders Collective")
        assertEquals(ActiveImThread(peerA, "Alice Resident"), store.state.value.activeImPeer)
        assertNull(store.state.value.activeConferenceId)
        assertEquals(ActiveGroupThread(groupA, "Builders Collective"), store.state.value.activeGroup)
        assertTrue(store.state.value.hasOpenImOrConference)

        // Opening a conference clears the active IM peer without touching activeGroup.
        store.openConference(confA)
        assertNull(store.state.value.activeImPeer)
        assertEquals(confA, store.state.value.activeConferenceId)
        assertEquals(ActiveGroupThread(groupA, "Builders Collective"), store.state.value.activeGroup)
        assertTrue(store.state.value.hasOpenImOrConference)

        // Opening an IM peer clears the active conference without touching activeGroup.
        store.openImPeer(peerA, "Alice Resident")
        assertEquals(ActiveImThread(peerA, "Alice Resident"), store.state.value.activeImPeer)
        assertNull(store.state.value.activeConferenceId)
        assertEquals(ActiveGroupThread(groupA, "Builders Collective"), store.state.value.activeGroup)
    }

    @Test
    fun conditionalAndExplicitClearMethodsResetOnlyMatchingSelections() {
        val store = ChatNavigationStateStore()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val confA = UUID.randomUUID()
        val confB = UUID.randomUUID()
        val groupA = UUID.randomUUID()
        val groupB = UUID.randomUUID()

        store.openImPeer(peerA, "Alice")
        store.openGroup(groupA, "Builders")

        store.clearActiveImPeerIf(peerB)
        assertEquals(peerA, store.state.value.activeImPeer?.peerId)
        store.clearActiveImPeerIf(peerA)
        assertNull(store.state.value.activeImPeer)
        assertFalse(store.state.value.hasOpenImOrConference)

        store.openConference(confA)
        store.clearActiveConferenceIf(confB)
        assertEquals(confA, store.state.value.activeConferenceId)
        store.clearActiveConferenceIf(confA)
        assertNull(store.state.value.activeConferenceId)

        store.clearActiveGroupIf(groupB)
        assertEquals(groupA, store.state.value.activeGroup?.groupId)
        store.clearActiveGroupIf(groupA)
        assertNull(store.state.value.activeGroup)
    }

    @Test
    fun persistsInboxSearchGroupSearchAndGroupSortMode() {
        val store = ChatNavigationStateStore()

        assertEquals("", store.state.value.imInboxSearchQuery)
        assertEquals("", store.state.value.groupSearchQuery)
        assertEquals(GroupListSortMode.RECENT_ACTIVITY, store.state.value.groupSortMode)

        store.setImInboxSearchQuery("Cordova")
        store.setGroupSearchQuery("Builders")
        store.setGroupSortMode(GroupListSortMode.ALPHABETICAL)

        assertEquals("Cordova", store.state.value.imInboxSearchQuery)
        assertEquals("Builders", store.state.value.groupSearchQuery)
        assertEquals(GroupListSortMode.ALPHABETICAL, store.state.value.groupSortMode)

        store.setGroupSortMode(GroupListSortMode.UNREAD_FIRST)
        assertEquals(GroupListSortMode.UNREAD_FIRST, store.state.value.groupSortMode)
    }

    @Test
    fun storesPrunesAndEvictsPerConversationTranscriptSearchState() {
        val store = ChatNavigationStateStore(maxEntries = 2)
        val peerA = ChatConversationKey.Im(UUID.randomUUID())
        val confA = ChatConversationKey.Conference(UUID.randomUUID())
        val groupA = ChatConversationKey.Group(UUID.randomUUID())

        store.setTranscriptSearch(ChatConversationKey.Local, isOpen = true, query = "Cordova", activeMatchIndex = 1)
        store.setTranscriptSearch(peerA, isOpen = true, query = "Teleport", activeMatchIndex = 0)
        assertEquals(
            PersistedTranscriptSearchState(isOpen = true, query = "Cordova", activeMatchIndex = 1),
            store.transcriptSearchFor(ChatConversationKey.Local),
        )
        assertEquals(
            PersistedTranscriptSearchState(isOpen = true, query = "Teleport", activeMatchIndex = 0),
            store.transcriptSearchFor(peerA),
        )

        // Adding a third open search evicts the oldest entry (Local) under maxEntries = 2.
        store.setTranscriptSearch(confA, isOpen = true, query = "Skybox", activeMatchIndex = 2)
        assertEquals(2, store.state.value.transcriptSearchStates.size)
        assertTrue(store.transcriptSearchFor(ChatConversationKey.Local).isDefault)
        assertEquals("Teleport", store.transcriptSearchFor(peerA).query)
        assertEquals("Skybox", store.transcriptSearchFor(confA).query)

        // Closing search prunes the map entry back to default.
        store.setTranscriptSearch(peerA, isOpen = false, query = "ignored", activeMatchIndex = 4)
        assertFalse(peerA in store.state.value.transcriptSearchStates)
        assertTrue(store.transcriptSearchFor(peerA).isDefault)

        // Clearing by key removes only that conversation.
        store.setTranscriptSearch(groupA, isOpen = true, query = "Notice", activeMatchIndex = 0)
        store.clearTranscriptSearch(confA)
        assertFalse(confA in store.state.value.transcriptSearchStates)
        assertEquals("Notice", store.transcriptSearchFor(groupA).query)
    }

    @Test
    fun storesScrollAnchorsWithEpochGuardAgainstPostResetDisposalWrites() {
        val store = ChatNavigationStateStore(maxEntries = 2)
        val peerA = ChatConversationKey.Im(UUID.randomUUID())
        val groupA = ChatConversationKey.Group(UUID.randomUUID())

        val epochBeforeReset = store.resetEpoch.value
        store.setScrollAnchor(
            key = ChatConversationKey.Local,
            firstVisibleItemIndex = 12,
            firstVisibleItemScrollOffset = 48,
            isAtBottom = false,
            expectedResetEpoch = epochBeforeReset,
        )
        store.setScrollAnchor(
            key = peerA,
            firstVisibleItemIndex = 3,
            firstVisibleItemScrollOffset = 10,
            isAtBottom = true,
            expectedResetEpoch = epochBeforeReset,
        )
        assertEquals(
            ChatScrollAnchor(firstVisibleItemIndex = 12, firstVisibleItemScrollOffset = 48, isAtBottom = false),
            store.scrollAnchorFor(ChatConversationKey.Local),
        )
        assertEquals(
            ChatScrollAnchor(firstVisibleItemIndex = 3, firstVisibleItemScrollOffset = 10, isAtBottom = true),
            store.scrollAnchorFor(peerA),
        )

        // LRU eviction keeps the 2 most recently updated anchors.
        store.setScrollAnchor(groupA, firstVisibleItemIndex = 7, firstVisibleItemScrollOffset = 0, isAtBottom = false)
        assertNull(store.scrollAnchorFor(ChatConversationKey.Local))
        assertEquals(2, store.state.value.scrollAnchors.size)

        // After clearAll(), a stale onDispose write using the old resetEpoch is ignored.
        store.clearAll()
        assertTrue(store.resetEpoch.value > epochBeforeReset)
        store.setScrollAnchor(
            key = peerA,
            firstVisibleItemIndex = 99,
            firstVisibleItemScrollOffset = 12,
            isAtBottom = false,
            expectedResetEpoch = epochBeforeReset,
        )
        assertNull(store.scrollAnchorFor(peerA))
        assertTrue(store.state.value.scrollAnchors.isEmpty())
    }

    @Test
    fun bindAccountPreservesStateOnSameAccountReconnectAndClearsOnAccountSwitch() {
        val store = ChatNavigationStateStore()
        val peer = UUID.randomUUID()
        val group = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.openImPeer(peer, "Elena Vance")
        store.openGroup(group, "Builders Collective")
        store.setImInboxSearchQuery("Elena")
        store.setGroupSearchQuery("Builders")
        store.setGroupSortMode(GroupListSortMode.UNREAD_FIRST)
        store.setTranscriptSearch(ChatConversationKey.Local, isOpen = true, query = "Cordova", activeMatchIndex = 1)
        store.setScrollAnchor(ChatConversationKey.Local, firstVisibleItemIndex = 5, firstVisibleItemScrollOffset = 20, isAtBottom = false)

        // Same-account reconnect preserves all hoisted navigation state.
        store.bindAccount("agni_Alice Resident")
        assertEquals(peer, store.state.value.activeImPeer?.peerId)
        assertEquals(group, store.state.value.activeGroup?.groupId)
        assertEquals("Elena", store.state.value.imInboxSearchQuery)
        assertEquals("Builders", store.state.value.groupSearchQuery)
        assertEquals(GroupListSortMode.UNREAD_FIRST, store.state.value.groupSortMode)
        assertEquals("Cordova", store.transcriptSearchFor(ChatConversationKey.Local).query)
        assertEquals(5, store.scrollAnchorFor(ChatConversationKey.Local)?.firstVisibleItemIndex)

        // Switching to a different account clears all state and advances resetEpoch.
        val epochBeforeSwitch = store.resetEpoch.value
        store.bindAccount("agni_Bob Resident")
        assertEquals(ChatNavigationState(), store.state.value)
        assertTrue(store.resetEpoch.value > epochBeforeSwitch)
    }

    @Test
    fun clearAllResetsAllStateOnUserInitiatedLogout() {
        val store = ChatNavigationStateStore()
        val conf = UUID.randomUUID()
        val group = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.openConference(conf)
        store.openGroup(group, "Music Club")
        store.setImInboxSearchQuery("Skybox")
        store.setGroupSearchQuery("Music")
        store.setGroupSortMode(GroupListSortMode.ALPHABETICAL)
        store.setTranscriptSearch(ChatConversationKey.Group(group), isOpen = true, query = "Live", activeMatchIndex = 0)
        store.setScrollAnchor(ChatConversationKey.Conference(conf), firstVisibleItemIndex = 4, firstVisibleItemScrollOffset = 8, isAtBottom = false)

        store.clearAll()

        assertEquals(ChatNavigationState(), store.state.value)
        assertNull(store.state.value.activeImPeer)
        assertNull(store.state.value.activeConferenceId)
        assertNull(store.state.value.activeGroup)
        assertEquals("", store.state.value.imInboxSearchQuery)
        assertEquals("", store.state.value.groupSearchQuery)
        assertEquals(GroupListSortMode.RECENT_ACTIVITY, store.state.value.groupSortMode)
        assertTrue(store.state.value.transcriptSearchStates.isEmpty())
        assertTrue(store.state.value.scrollAnchors.isEmpty())
    }
}
