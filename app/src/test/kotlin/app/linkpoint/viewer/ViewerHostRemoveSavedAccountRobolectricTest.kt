package app.linkpoint.viewer

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.login.AccountKey
import app.linkpoint.core.login.Grid
import app.linkpoint.core.scene.AssetBlacklistEntry
import app.linkpoint.core.scene.AssetBlacklistType
import app.linkpoint.core.tools.AoProfile
import app.linkpoint.core.tools.AoRuntimeState
import app.linkpoint.core.tools.AoSet
import app.linkpoint.core.tools.AoSlot
import app.linkpoint.core.tools.ContactSet
import app.linkpoint.core.tools.ContactSetState
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.ChatLogStore
import app.linkpoint.viewer.data.NotecardDraft
import app.linkpoint.viewer.data.NotecardDraftKey
import app.linkpoint.viewer.data.SavedAccountProfile
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = TestLinkpointApp::class)
class ViewerHostRemoveSavedAccountRobolectricTest {

    @Test
    fun removeSavedAccountClearsMfaHashAndCanonicalAndLegacyChatLogsOnlyForTargetAccount() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host
        val sp = app.getSharedPreferences("linkpoint", Context.MODE_PRIVATE)

        val aliceAgni = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident")
        val bobAgni = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Bob Resident")
        val aliceAditi = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Alice Resident")

        val _ = host.prefs.upsertSavedAccount(aliceAgni)
        val _ = host.prefs.upsertSavedAccount(bobAgni)
        val _ = host.prefs.upsertSavedAccount(aliceAditi)

        // Seed MFA hashes in SharedPreferences for all three accounts.
        val aliceAgniMfaKey = AccountKey.mfaStorageKey(aliceAgni.gridKey, aliceAgni.residentName)
        val bobAgniMfaKey = AccountKey.mfaStorageKey(bobAgni.gridKey, bobAgni.residentName)
        val aliceAditiMfaKey = AccountKey.mfaStorageKey(aliceAditi.gridKey, aliceAditi.residentName)
        sp.edit()
            .putString(aliceAgniMfaKey, "encrypted-alice-agni-mfa")
            .putString(bobAgniMfaKey, "encrypted-bob-agni-mfa")
            .putString(aliceAditiMfaKey, "encrypted-alice-aditi-mfa")
            .apply()

        // Seed canonical and legacy chat logs for all three accounts.
        val aliceAgniScope = host.prefs.canonicalAccountScope(aliceAgni.gridKey, aliceAgni.residentName)
        val bobAgniScope = host.prefs.canonicalAccountScope(bobAgni.gridKey, bobAgni.residentName)
        val aliceAditiScope = host.prefs.canonicalAccountScope(aliceAditi.gridKey, aliceAditi.residentName)

        val chatLogsRoot = File(app.filesDir, "chat_logs")
        val aliceAgniLegacyDir = File(chatLogsRoot, ChatLogStore.sanitizeKey("${aliceAgni.gridKey}_${aliceAgni.residentName}"))
        val bobAgniLegacyDir = File(chatLogsRoot, ChatLogStore.sanitizeKey("${bobAgni.gridKey}_${bobAgni.residentName}"))
        val aliceAditiLegacyDir = File(chatLogsRoot, ChatLogStore.sanitizeKey("${aliceAditi.gridKey}_${aliceAditi.residentName}"))

        val aliceRecord = ChatLogRecord(
            timestampMs = 1_700_000_000_000L,
            channelKey = "local",
            channelLabel = "Nearby",
            senderName = "Alice",
            message = "Hello Agni",
            outgoing = true,
        )
        val bobRecord = ChatLogRecord(
            timestampMs = 1_700_000_001_000L,
            channelKey = "local",
            channelLabel = "Nearby",
            senderName = "Bob",
            message = "Hello Bob",
            outgoing = true,
        )
        val aditiRecord = ChatLogRecord(
            timestampMs = 1_700_000_002_000L,
            channelKey = "local",
            channelLabel = "Nearby",
            senderName = "Alice",
            message = "Hello Aditi",
            outgoing = true,
        )

        host.chatLogStore.append(aliceAgniScope, aliceRecord)
        host.chatLogStore.append(bobAgniScope, bobRecord)
        host.chatLogStore.append(aliceAditiScope, aditiRecord)

        val _ = aliceAgniLegacyDir.mkdirs()
        File(aliceAgniLegacyDir, ChatLogStore.LEGACY_FILENAME).writeText("${ChatLogStore.encodeRecord(aliceRecord)}\n")
        val _ = bobAgniLegacyDir.mkdirs()
        File(bobAgniLegacyDir, ChatLogStore.LEGACY_FILENAME).writeText("${ChatLogStore.encodeRecord(bobRecord)}\n")
        val _ = aliceAditiLegacyDir.mkdirs()
        File(aliceAditiLegacyDir, ChatLogStore.LEGACY_FILENAME).writeText("${ChatLogStore.encodeRecord(aditiRecord)}\n")

        // Seed notecard drafts for all three accounts.
        val draftKey = NotecardDraftKey.Edit(UUID.randomUUID())
        val aliceAgniDraft = NotecardDraft(draftKey, "Alice Agni", "agni draft", 1L)
        val bobAgniDraft = NotecardDraft(draftKey, "Bob Agni", "bob draft", 2L)
        val aliceAditiDraft = NotecardDraft(draftKey, "Alice Aditi", "aditi draft", 3L)
        assertTrue(host.notecardDraftStore.save(aliceAgniScope, draftKey, aliceAgniDraft))
        assertTrue(host.notecardDraftStore.save(bobAgniScope, draftKey, bobAgniDraft))
        assertTrue(host.notecardDraftStore.save(aliceAditiScope, draftKey, aliceAditiDraft))

        // Remove Alice on Agni (with alsoClearPassword = false to verify MFA is still purged).
        host.removeSavedAccount(aliceAgni, alsoClearPassword = false)

        // MFA hash for Alice on Agni must be cleared immediately; other accounts remain intact.
        assertFalse("Removed account MFA hash must be purged", sp.contains(aliceAgniMfaKey))
        assertTrue("Other resident MFA hash on same grid must remain", sp.contains(bobAgniMfaKey))
        assertTrue("Same resident MFA hash on other grid must remain", sp.contains(aliceAditiMfaKey))

        // Wait for asynchronous Dispatchers.IO chat log deletion to complete.
        runBlocking {
            withTimeout(5_000L) {
                host.lastAccountCleanupJob?.join()
            }
        }

        assertTrue("Canonical chat logs for removed account must be empty", host.chatLogStore.loadAll(aliceAgniScope).isEmpty())
        assertFalse("Legacy chat log directory for removed account must be deleted", aliceAgniLegacyDir.exists())

        // Other accounts' canonical and legacy chat logs remain untouched.
        assertEquals(listOf(bobRecord), host.chatLogStore.loadAll(bobAgniScope))
        assertTrue("Other resident legacy chat log dir must remain", bobAgniLegacyDir.exists())
        assertEquals(listOf(aditiRecord), host.chatLogStore.loadAll(aliceAditiScope))
        assertTrue("Other grid legacy chat log dir must remain", aliceAditiLegacyDir.exists())

        // Notecard drafts for Alice on Agni must be purged while other accounts remain intact.
        assertFalse("Removed account notecard draft must be purged", host.notecardDraftStore.exists(aliceAgniScope, draftKey))
        assertEquals(bobAgniDraft, host.notecardDraftStore.load(bobAgniScope, draftKey))
        assertEquals(aliceAditiDraft, host.notecardDraftStore.load(aliceAditiScope, draftKey))
    }

    @Test
    fun removeSavedAccountResetsActiveInMemoryStateWhenRemovingActiveAccount() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val activeProfile = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident")
        val _ = host.prefs.upsertSavedAccount(activeProfile)

        val populatedContacts = ContactSetState(
            sets = listOf(ContactSet(id = "vip", name = "VIP", memberIds = listOf(UUID.randomUUID().toString()))),
            aliases = mapOf(UUID.randomUUID().toString() to "Bestie"),
        )
        val populatedAo = AoProfile(
            enabled = true,
            activeSetId = "walk_set",
            sets = listOf(AoSet(id = "walk_set", name = "Walk Set")),
        )
        val populatedRuntime = AoRuntimeState(
            enabled = true,
            activeSetId = "walk_set",
            activeSetName = "Walk Set",
            detectedSlot = AoSlot.WALK,
            playingAssetId = UUID.randomUUID(),
            playingName = "Walk Anim",
        )
        val permanentEntry = AssetBlacklistEntry(
            id = UUID.randomUUID(),
            name = "Permanent Spammer",
            type = AssetBlacklistType.OBJECT,
            regionName = "Sandbox",
            timestampMs = 1_700_000_000_000L,
        )
        val temporaryEntry = AssetBlacklistEntry(
            id = UUID.randomUUID(),
            name = "Temp Derender",
            type = AssetBlacklistType.OBJECT,
            regionName = "Sandbox",
            timestampMs = 1_700_000_001_000L,
        )

        host.contactSetState.value = populatedContacts
        host.aoProfile.value = populatedAo
        host.aoRuntime.value = populatedRuntime
        val _ = host.assetBlacklistStore.addPermanent(permanentEntry)
        val _ = host.assetBlacklistStore.addTemporary(temporaryEntry)

        host.removeSavedAccount(activeProfile)

        assertEquals(ContactSetState.EMPTY, host.contactSetState.value)
        assertEquals(AoProfile(), host.aoProfile.value)
        assertEquals(AoRuntimeState(), host.aoRuntime.value)
        assertTrue(
            "Permanent asset blacklist entries must be cleared when active account is removed",
            host.assetBlacklistStore.state.value.permanentEntries.isEmpty(),
        )
        assertEquals(
            "Session-only temporary derenders should be preserved without forcing a disconnect",
            listOf(temporaryEntry),
            host.assetBlacklistStore.state.value.temporaryEntries,
        )
    }

    @Test
    fun removeSavedAccountLeavesActiveInMemoryStateUnchangedWhenRemovingInactiveAccount() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val host = app.host

        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceAgni = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident")
        val bobAgni = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Bob Resident")
        val aliceAditi = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Alice Resident")
        val _ = host.prefs.upsertSavedAccount(aliceAgni)
        val _ = host.prefs.upsertSavedAccount(bobAgni)
        val _ = host.prefs.upsertSavedAccount(aliceAditi)

        val populatedContacts = ContactSetState(
            sets = listOf(ContactSet(id = "friends", name = "Close Friends")),
        )
        val populatedAo = AoProfile(
            enabled = true,
            activeSetId = "alice_set",
            sets = listOf(AoSet(id = "alice_set", name = "Alice AO")),
        )
        val populatedRuntime = AoRuntimeState(
            enabled = true,
            activeSetId = "alice_set",
            activeSetName = "Alice AO",
            detectedSlot = AoSlot.STAND,
        )
        val permanentEntry = AssetBlacklistEntry(
            id = UUID.randomUUID(),
            name = "Active Account Blacklist",
            type = AssetBlacklistType.AVATAR,
            regionName = "Welcome Hub",
            timestampMs = 1_700_000_005_000L,
        )

        host.contactSetState.value = populatedContacts
        host.aoProfile.value = populatedAo
        host.aoRuntime.value = populatedRuntime
        val _ = host.assetBlacklistStore.addPermanent(permanentEntry)

        // Remove another resident on the same grid, and the same resident on a different grid.
        host.removeSavedAccount(bobAgni)
        host.removeSavedAccount(aliceAditi)

        assertEquals(populatedContacts, host.contactSetState.value)
        assertEquals(populatedAo, host.aoProfile.value)
        assertEquals(populatedRuntime, host.aoRuntime.value)
        assertEquals(listOf(permanentEntry), host.assetBlacklistStore.state.value.permanentEntries)
    }
}
