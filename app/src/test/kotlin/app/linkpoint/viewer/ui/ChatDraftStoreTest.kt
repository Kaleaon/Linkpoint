package app.linkpoint.viewer.ui

import app.linkpoint.viewer.ChatDraftKey
import app.linkpoint.viewer.ChatDraftStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/**
 * Unit and source-contract tests for [ChatDraftStore] and per-thread chat draft persistence
 * wired through [app.linkpoint.viewer.ViewerHost] and [ChatScreen].
 */
class ChatDraftStoreTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun maintainsIndependentDraftsPerThreadTypeAndId() {
        val store = ChatDraftStore()
        val peerA = UUID.randomUUID()
        val peerB = UUID.randomUUID()
        val confA = UUID.randomUUID()
        val confB = UUID.randomUUID()
        val groupA = UUID.randomUUID()
        val groupB = UUID.randomUUID()

        store.setDraft(ChatDraftKey.Local, "Hello nearby")
        store.setDraft(ChatDraftKey.Im(peerA), "Hey Alice")
        store.setDraft(ChatDraftKey.Im(peerB), "Hey Bob")
        store.setDraft(ChatDraftKey.Conference(confA), "Conf A note")
        store.setDraft(ChatDraftKey.Conference(confB), "Conf B note")
        store.setDraft(ChatDraftKey.Group(groupA), "Builders update")
        store.setDraft(ChatDraftKey.Group(groupB), "Music event")

        assertEquals("Hello nearby", store.draftFor(ChatDraftKey.Local))
        assertEquals("Hey Alice", store.draftFor(ChatDraftKey.Im(peerA)))
        assertEquals("Hey Bob", store.draftFor(ChatDraftKey.Im(peerB)))
        assertEquals("Conf A note", store.draftFor(ChatDraftKey.Conference(confA)))
        assertEquals("Conf B note", store.draftFor(ChatDraftKey.Conference(confB)))
        assertEquals("Builders update", store.draftFor(ChatDraftKey.Group(groupA)))
        assertEquals("Music event", store.draftFor(ChatDraftKey.Group(groupB)))
        assertEquals(7, store.drafts.value.size)
    }

    @Test
    fun prunesBlankEntriesToKeepMapCompact() {
        val store = ChatDraftStore()
        val peer = UUID.randomUUID()
        val imKey = ChatDraftKey.Im(peer)

        store.setDraft(ChatDraftKey.Local, "   ")
        store.setDraft(imKey, "\t\n")
        assertTrue(store.drafts.value.isEmpty())

        store.setDraft(imKey, "Draft text")
        assertEquals("Draft text", store.draftFor(imKey))

        store.setDraft(imKey, "")
        assertEquals("", store.draftFor(imKey))
        assertFalse(imKey in store.drafts.value)

        store.setDraft(imKey, "Another draft")
        store.setDraft(imKey, "   ")
        assertEquals("", store.draftFor(imKey))
        assertTrue(store.drafts.value.isEmpty())
    }

    @Test
    fun clearRemovesOnlyTargetDraftForSendOrSessionLeave() {
        val store = ChatDraftStore()
        val peer = UUID.randomUUID()
        val conf = UUID.randomUUID()
        val group = UUID.randomUUID()

        store.setDraft(ChatDraftKey.Local, "Local msg")
        store.setDraft(ChatDraftKey.Im(peer), "IM msg")
        store.setDraft(ChatDraftKey.Conference(conf), "Conf msg")
        store.setDraft(ChatDraftKey.Group(group), "Group msg")

        store.clear(ChatDraftKey.Im(peer))
        assertEquals("", store.draftFor(ChatDraftKey.Im(peer)))
        assertEquals("Local msg", store.draftFor(ChatDraftKey.Local))
        assertEquals("Conf msg", store.draftFor(ChatDraftKey.Conference(conf)))
        assertEquals("Group msg", store.draftFor(ChatDraftKey.Group(group)))

        store.clear(ChatDraftKey.Conference(conf))
        assertEquals("", store.draftFor(ChatDraftKey.Conference(conf)))
        assertEquals("Group msg", store.draftFor(ChatDraftKey.Group(group)))

        store.clear(ChatDraftKey.Group(group))
        assertEquals("", store.draftFor(ChatDraftKey.Group(group)))
        assertEquals("Local msg", store.draftFor(ChatDraftKey.Local))
    }

    @Test
    fun bindAccountRetainsDraftsOnSameAccountReconnectAndClearsOnAccountChange() {
        val store = ChatDraftStore()
        val peer = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.setDraft(ChatDraftKey.Local, "Still typing when dropped")
        store.setDraft(ChatDraftKey.Im(peer), "Unsent IM")

        // Same-account reconnect keeps drafts intact.
        store.bindAccount("agni_Alice Resident")
        assertEquals("Still typing when dropped", store.draftFor(ChatDraftKey.Local))
        assertEquals("Unsent IM", store.draftFor(ChatDraftKey.Im(peer)))

        // Different account login clears previous resident's drafts.
        store.bindAccount("agni_Bob Resident")
        assertTrue(store.drafts.value.isEmpty())
        assertEquals("", store.draftFor(ChatDraftKey.Local))
        assertEquals("", store.draftFor(ChatDraftKey.Im(peer)))
    }

    @Test
    fun clearAllRemovesAllDraftsOnLogoutOrAccountSwitch() {
        val store = ChatDraftStore()
        val peer = UUID.randomUUID()
        val group = UUID.randomUUID()

        store.bindAccount("agni_Alice Resident")
        store.setDraft(ChatDraftKey.Local, "Local")
        store.setDraft(ChatDraftKey.Im(peer), "Peer")
        store.setDraft(ChatDraftKey.Group(group), "Group")

        store.clearAll()
        assertTrue(store.drafts.value.isEmpty())
        assertEquals("", store.draftFor(ChatDraftKey.Local))
        assertEquals("", store.draftFor(ChatDraftKey.Im(peer)))
        assertEquals("", store.draftFor(ChatDraftKey.Group(group)))
    }

    @Test
    fun evictsLeastRecentlyUpdatedDraftAboveCapacityCap() {
        val store = ChatDraftStore(maxEntries = 3)
        val k1 = ChatDraftKey.Im(UUID.randomUUID())
        val k2 = ChatDraftKey.Im(UUID.randomUUID())
        val k3 = ChatDraftKey.Im(UUID.randomUUID())
        val k4 = ChatDraftKey.Im(UUID.randomUUID())

        store.setDraft(k1, "one")
        store.setDraft(k2, "two")
        store.setDraft(k3, "three")
        // Refresh k1 so k2 becomes the oldest entry.
        store.setDraft(k1, "one updated")
        store.setDraft(k4, "four")

        assertEquals(3, store.drafts.value.size)
        assertEquals("", store.draftFor(k2))
        assertEquals("one updated", store.draftFor(k1))
        assertEquals("three", store.draftFor(k3))
        assertEquals("four", store.draftFor(k4))
    }

    @Test
    fun viewerHostAndChatScreenWirePerThreadDraftsAndLifecycleGuards() {
        val viewerHostSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val chatScreenSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/ChatScreen.kt").readText()

        assertTrue(viewerHostSource.contains("val chatDrafts = ChatDraftStore()"))
        assertTrue(viewerHostSource.contains("chatDrafts.bindAccount(accountKey)"))
        assertTrue(viewerHostSource.contains("chatDrafts.clearAll()"))

        // All four composers read/write host.chatDrafts instead of local remember state.
        assertTrue(chatScreenSource.contains("ChatDraftKey.Local"))
        assertTrue(chatScreenSource.contains("ChatDraftKey.Im(id)"))
        assertTrue(chatScreenSource.contains("ChatDraftKey.Conference(conference.sessionId)"))
        assertTrue(chatScreenSource.contains("ChatDraftKey.Group(gid)"))
        assertTrue(chatScreenSource.contains("host.chatDrafts.setDraft(ChatDraftKey.Local, it)"))
        assertTrue(chatScreenSource.contains("host.chatDrafts.setDraft(imDraftKey, it)"))
        assertTrue(chatScreenSource.contains("host.chatDrafts.setDraft(conferenceDraftKey, it)"))
        assertTrue(chatScreenSource.contains("host.chatDrafts.setDraft(groupDraftKey, it)"))

        // Session leave clears conference and group drafts.
        assertTrue(chatScreenSource.contains("host.chatDrafts.clear(ChatDraftKey.Conference(activeConfId))"))
        assertTrue(chatScreenSource.contains("host.chatDrafts.clear(groupDraftKey)"))

        // Slash-command error with clearInput=false preserves local draft.
        assertTrue(chatScreenSource.contains("if (result.clearInput) host.chatDrafts.clear(ChatDraftKey.Local)"))

        // No ephemeral remember text variables left in the four composers.
        assertFalse(chatScreenSource.contains("var text by remember { mutableStateOf(\"\") }"))
        assertFalse(chatScreenSource.contains("var text by remember(id) { mutableStateOf(\"\") }"))
        assertFalse(chatScreenSource.contains("var text by remember(conference.sessionId) { mutableStateOf(\"\") }"))
        assertFalse(chatScreenSource.contains("var text by remember(gid) { mutableStateOf(\"\") }"))
    }
}
