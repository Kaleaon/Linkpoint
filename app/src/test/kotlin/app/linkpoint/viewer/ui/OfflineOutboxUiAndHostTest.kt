package app.linkpoint.viewer.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onChild
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.inventory.NotecardParser
import app.linkpoint.core.login.Grid
import app.linkpoint.core.model.OutfitActionResult
import app.linkpoint.core.tools.Contact
import app.linkpoint.viewer.R
import app.linkpoint.viewer.TestLinkpointApp
import app.linkpoint.viewer.ViewerHost
import app.linkpoint.viewer.data.CachedOutfitMetadata
import app.linkpoint.viewer.data.ChatLogRecord
import app.linkpoint.viewer.data.OfflineOutboxItem
import app.linkpoint.viewer.data.OfflineOutboxItemStatus
import app.linkpoint.viewer.data.OfflineOutboxPayload
import app.linkpoint.viewer.data.OfflineOutboxResult
import app.linkpoint.viewer.data.OfflineOutboxStore
import app.linkpoint.viewer.data.OfflineOutboxSyncFailureCode
import app.linkpoint.viewer.data.OfflineOutboxSyncGateway
import app.linkpoint.viewer.data.SavedAccountProfile
import app.linkpoint.viewer.theme.LinkpointTheme
import app.linkpoint.viewer.theme.Palettes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.IOException
import java.security.KeyStoreException
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w480dp-h1400dp", application = TestLinkpointApp::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OfflineOutboxUiAndHostTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var app: TestLinkpointApp
    private lateinit var host: ViewerHost

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        host = app.host
    }

    @Test
    fun offlineHubQueuesImNotecardAndOutfitAndIsolatesAccounts() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident", lastLoginMs = 200L)
        val bob = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Bob Resident", lastLoginMs = 100L)
        val _ = host.prefs.upsertSavedAccount(alice)
        val _ = host.prefs.upsertSavedAccount(bob)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val bobScope = host.prefs.canonicalAccountScope(Grid.ADITI.key, "Bob Resident")
        val charlieId = UUID.randomUUID()
        val outfitId = UUID.randomUUID()

        // Seed a cached contact so 1:1 IM log resolves peer UUID offline.
        host.prefs.saveContacts(
            listOf(Contact(id = charlieId.toString(), name = "Charlie Friend", savedAt = 1L, updatedAt = 1L)),
            gridScope = Grid.AGNI.key,
        )
        host.chatLogStore.append(
            aliceScope,
            ChatLogRecord(
                timestampMs = 1_700_000_000_000L,
                channelKey = "im_session_charlie",
                channelLabel = "IM · Charlie Friend",
                senderName = "Charlie Friend",
                message = "Meet me at Ahern?",
                outgoing = false,
            ),
        )
        host.outfitLookbookStore.saveOutfitMetadata(
            aliceScope,
            listOf(CachedOutfitMetadata(outfitId, "Subway Casual", 6)),
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineCompanionHubScreen(
                    host = host,
                    currentGridKey = Grid.AGNI.key,
                    currentResidentName = "Alice Resident",
                    onConnectAndTeleport = { _, _ -> },
                )
            }
        }

        // 1. Queue IM reply from cached 1:1 IM log.
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_chat_queue_im_im_session_charlie").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_chat_queue_im_im_session_charlie").performClick()
        composeRule.onNodeWithTag("offline_outbox_im_body_input").performTextInput("On my way!")
        val _ = composeRule.onNodeWithTag("offline_outbox_im_confirm").performClick()

        // 2. Queue outfit from Outfits tab.
        val _ = composeRule.onNodeWithTag("offline_hub_tab_outfits").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_hub_outfit_wear_next_login_$outfitId").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_hub_outfit_wear_next_login_$outfitId").performClick()

        // 3. Compose notecard draft in Outbox tab.
        val _ = composeRule.onNodeWithTag("offline_hub_tab_outbox").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_outbox_compose_notecard_button").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_outbox_compose_notecard_button").performClick()
        composeRule.onNodeWithTag("offline_outbox_notecard_title_input").performTextInput("Trip Notes")
        composeRule.onNodeWithTag("offline_outbox_notecard_body_input").performTextInput("Pick up coffee")
        val _ = composeRule.onNodeWithTag("offline_outbox_notecard_confirm").performClick()

        awaitComposeCondition {
            host.offlineOutboxStore.loadItems(aliceScope).size == 3
        }
        val aliceItems = host.offlineOutboxStore.loadItems(aliceScope)
        assertEquals(3, aliceItems.size)
        assertTrue(aliceItems.any { it.payload is OfflineOutboxPayload.QueuedImReply })
        assertTrue(aliceItems.any { it.payload is OfflineOutboxPayload.DeferredOutfitEquip })
        assertTrue(aliceItems.any { it.payload is OfflineOutboxPayload.OfflineNotecardDraft })

        // 4. Switch to Bob -> Bob's outbox is empty and isolated.
        val _ = composeRule.onNodeWithTag("offline_hub_account_${Grid.ADITI.key}_Bob Resident").performClick()
        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_outbox_empty").fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(host.offlineOutboxStore.loadItems(bobScope).isEmpty())
    }

    @Test
    fun removeSavedAccountDeletesAllEncryptedOutboxFilesForThatScope() {
        val alice = SavedAccountProfile(Grid.AGNI.key, Grid.AGNI.label, "Alice Resident")
        val bob = SavedAccountProfile(Grid.ADITI.key, Grid.ADITI.label, "Bob Resident")
        val _ = host.prefs.upsertSavedAccount(alice)
        val _ = host.prefs.upsertSavedAccount(bob)
        host.savedAccounts.value = host.prefs.loadSavedAccounts()

        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val bobScope = host.prefs.canonicalAccountScope(Grid.ADITI.key, "Bob Resident")

        assertTrue(host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Alice Note", "", "Secret") is OfflineOutboxResult.Ok)
        assertTrue(host.offlineOutboxStore.enqueueNotecardDraft(bobScope, "Bob Note", "", "Keep") is OfflineOutboxResult.Ok)

        host.removeSavedAccount(alice)

        assertTrue(host.offlineOutboxStore.loadItems(aliceScope).isEmpty())
        assertEquals(1, host.offlineOutboxStore.loadItems(bobScope).size)
    }

    @Test
    fun postLoginReviewSheetSendsOnlyApprovedItemsAndShowsStaleIndicator() {
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceScope = host.activeAccountKey()

        val item1 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Approve Me", "", "Body 1") as OfflineOutboxResult.Ok).value
        val item2 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Keep Queued", "", "Body 2") as OfflineOutboxResult.Ok).value
        host.pendingOutboxItems.value = listOf(item1, item2)

        val sentTitles = mutableListOf<String>()
        host.offlineOutboxGatewayOverride = object : OfflineOutboxSyncGateway {
            override fun isConnected(): Boolean = true
            override fun currentAccountScope(): String = aliceScope
            override suspend fun sendInstantMessage(peerId: UUID, messageBody: String, peerDisplayName: String) {}
            override suspend fun createNotecard(title: String, description: String, bodyText: String) {
                sentTitles += title
            }

            override suspend fun wearOutfitFolder(folderId: UUID, replace: Boolean): OutfitActionResult = OutfitActionResult.Success()
        }

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxReviewSheet(
                    host = host,
                    items = listOf(item1, item2),
                    syncing = false,
                    syncNotice = null,
                    onDismiss = {},
                )
            }
        }

        // Uncheck item2 so only item1 is approved.
        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item2.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("offline_outbox_review_sync_button")
            .performSemanticsAction(SemanticsActions.OnClick)

        awaitComposeCondition {
            sentTitles.size == 1 && host.offlineOutboxStore.loadItems(aliceScope).size == 1
        }
        assertEquals(listOf("Approve Me"), sentTitles)
        assertEquals(item2.id, host.offlineOutboxStore.loadItems(aliceScope).single().id)
    }

    @Test
    fun moreHubShowsPendingOutboxEntryAfterBannerDismissAndOpensReviewSheet() {
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceScope = host.activeAccountKey()

        val item1 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Note 1", "", "Body 1") as OfflineOutboxResult.Ok).value
        val item2 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Note 2", "", "Body 2") as OfflineOutboxResult.Ok).value
        host.pendingOutboxItems.value = listOf(item1, item2)
        host.outboxReviewBannerVisible.value = true
        host.dismissOutboxReviewBanner()
        assertFalse(host.outboxReviewBannerVisible.value)
        assertFalse(host.outboxReviewSheetOpen.value)

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                MoreScreen(host = host)
            }
        }

        val _ = composeRule.onNodeWithTag("more_menu_list")
            .performScrollToNode(hasTestTag("more_item_offline_outbox"))
        val _ = composeRule.onNodeWithTag("more_item_offline_outbox").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("more_item_offline_outbox_badge", useUnmergedTree = true)
            .onChild()
            .assertTextEquals("2")

        val _ = composeRule.onNodeWithTag("more_item_offline_outbox").performClick()
        assertTrue(host.outboxReviewSheetOpen.value)
    }

    @Test
    fun offlineOutboxTabDiscardShowsUndoSnackbarAndRestoresExactItem() {
        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val original = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Keep Me", "Desc", "Important text") as OfflineOutboxResult.Ok).value
        val account = OfflineHubAccountOption(
            gridKey = Grid.AGNI.key,
            gridLabel = Grid.AGNI.label,
            residentName = "Alice Resident",
            canonicalScope = aliceScope,
            legacyAccountKey = aliceScope,
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxTab(host = host, account = account)
            }
        }

        awaitComposeCondition {
            composeRule.onAllNodesWithTag("offline_outbox_discard_${original.id}").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("offline_outbox_discard_${original.id}").performClick()

        awaitComposeCondition {
            host.offlineOutboxStore.loadItems(aliceScope).isEmpty() &&
                composeRule.onAllNodesWithTag("undo_snackbar_action").fetchSemanticsNodes().isNotEmpty()
        }
        val _ = composeRule.onNodeWithTag("undo_snackbar_action").performClick()

        awaitComposeCondition {
            host.offlineOutboxStore.loadItems(aliceScope).size == 1
        }
        val restored = host.offlineOutboxStore.loadItems(aliceScope).single()
        assertEquals(original, restored)
    }

    @Test
    fun reviewSheetDiscardRequiresConfirmDestructiveDialogBeforeDeleting() {
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceScope = host.activeAccountKey()

        val item = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Protected Draft", "", "Body") as OfflineOutboxResult.Ok).value
        host.pendingOutboxItems.value = listOf(item)

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxReviewSheet(
                    host = host,
                    items = listOf(item),
                    syncing = false,
                    syncNotice = null,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_discard_${item.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("offline_outbox_discard_confirm_button").assertIsDisplayed()
        assertEquals(1, host.offlineOutboxStore.loadItems(aliceScope).size)

        // Cancel keeps the item intact.
        val _ = composeRule.onNodeWithTag("offline_outbox_discard_cancel_button")
            .performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, host.offlineOutboxStore.loadItems(aliceScope).size)

        // Confirm deletes the item.
        val _ = composeRule.onNodeWithTag("offline_outbox_discard_${item.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("offline_outbox_discard_confirm_button")
            .performSemanticsAction(SemanticsActions.OnClick)

        awaitComposeCondition {
            host.offlineOutboxStore.loadItems(aliceScope).isEmpty()
        }
    }

    @Test
    fun reviewSheetPreservesDeselectionsAcrossStateRestoration() {
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceScope = host.activeAccountKey()

        val item1 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Send Me", "", "Body 1") as OfflineOutboxResult.Ok).value
        val item2 = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Exclude Me", "", "Body 2") as OfflineOutboxResult.Ok).value
        val items = listOf(item1, item2)

        val restorationTester = StateRestorationTester(composeRule)
        val palette = Palettes.byKey(host.palette.value)
        restorationTester.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxReviewSheet(
                    host = host,
                    items = items,
                    syncing = false,
                    syncNotice = null,
                    onDismiss = {},
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item1.id}").assertIsOn()
        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item2.id}").assertIsOn()

        // Deselect item2, then simulate configuration change / state restoration.
        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item2.id}")
            .performSemanticsAction(SemanticsActions.OnClick)
        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item2.id}").assertIsOff()

        restorationTester.emulateSavedInstanceStateRestore()

        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item1.id}").assertIsOn()
        val _ = composeRule.onNodeWithTag("offline_outbox_select_${item2.id}").assertIsOff()
    }

    @Test
    fun offlineOutboxTabDisablesComposeWhenEncryptionUnavailable() {
        val aliceScope = host.prefs.canonicalAccountScope(Grid.AGNI.key, "Alice Resident")
        val brokenDir = File(app.cacheDir, "outbox_broken_${UUID.randomUUID()}")
        val scopeDir = File(brokenDir, OfflineOutboxStore.sanitizeScope(aliceScope)).apply { mkdirs() }
        File(scopeDir, "outbox.enc").writeBytes(ByteArray(32) { 1 })
        val previousStore = host.offlineOutboxStore
        host.offlineOutboxStore = OfflineOutboxStore(
            rootDir = brokenDir,
            keyProvider = { throw KeyStoreException("Keystore unavailable") },
        )
        try {
            val account = OfflineHubAccountOption(
                gridKey = Grid.AGNI.key,
                gridLabel = Grid.AGNI.label,
                residentName = "Alice Resident",
                canonicalScope = aliceScope,
                legacyAccountKey = aliceScope,
            )
            val palette = Palettes.byKey(host.palette.value)
            composeRule.setContent {
                LinkpointTheme(palette = palette) {
                    OfflineOutboxTab(host = host, account = account)
                }
            }

            awaitComposeCondition {
                composeRule.onAllNodesWithTag("offline_outbox_encryption_error").fetchSemanticsNodes().isNotEmpty()
            }
            val _ = composeRule.onNodeWithTag("offline_outbox_encryption_error").assertIsDisplayed()
            val _ = composeRule.onNodeWithTag("offline_outbox_compose_notecard_button").assertIsNotEnabled()
        } finally {
            host.offlineOutboxStore = previousStore
            val _ = brokenDir.deleteRecursively()
        }
    }

    @Test
    fun syncNoticesUseLocalizedPluralsAndCardsRenderTypedErrorWithoutRawExceptionText() {
        host.prefs.gridKey = Grid.AGNI.key
        host.prefs.rememberedName = "Alice Resident"
        val aliceScope = host.activeAccountKey()

        val okItem = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Succeeds", "", "Body 1") as OfflineOutboxResult.Ok).value
        val failItem = (host.offlineOutboxStore.enqueueNotecardDraft(aliceScope, "Fails", "", "Body 2") as OfflineOutboxResult.Ok).value
        host.pendingOutboxItems.value = listOf(okItem, failItem)

        val rawExceptionText = "RAW_INTERNAL_SOCKET_ERROR_XYZ"
        host.offlineOutboxGatewayOverride = object : OfflineOutboxSyncGateway {
            override fun isConnected(): Boolean = true
            override fun currentAccountScope(): String = aliceScope
            override suspend fun sendInstantMessage(peerId: UUID, messageBody: String, peerDisplayName: String) {}
            override suspend fun createNotecard(title: String, description: String, bodyText: String) {
                if (title == "Fails") {
                    throw IOException(rawExceptionText)
                }
            }

            override suspend fun wearOutfitFolder(folderId: UUID, replace: Boolean): OutfitActionResult = OutfitActionResult.Success()
        }

        host.syncApprovedOutboxItems(setOf(okItem.id, failItem.id))
        awaitComposeCondition {
            !host.outboxSyncing.value && host.outboxSyncNotice.value != null
        }

        val notice = host.outboxSyncNotice.value
        assertNotNull(notice)
        assertFalse("Sync notice must not contain '(s)' suffix: $notice", notice!!.contains("(s)"))
        assertEquals("Synced 1 item; 1 failed and remains in outbox.", notice)

        val failedRemaining = host.offlineOutboxStore.loadItems(aliceScope).single()
        assertEquals(OfflineOutboxItemStatus.FAILED, failedRemaining.status)
        assertEquals(OfflineOutboxSyncFailureCode.NETWORK_ERROR, failedRemaining.lastErrorCode)

        val expectedLocalizedError = app.getString(R.string.offline_outbox_sync_error_network)
        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxItemCard(
                    item = failedRemaining,
                    selectable = false,
                    selected = false,
                    enabled = true,
                    onToggleSelected = null,
                    onEdit = {},
                    onDiscard = {},
                    onRetry = null,
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_error_${failedRemaining.id}")
            .assertTextEquals(expectedLocalizedError)
        assertTrue(composeRule.onAllNodesWithText(rawExceptionText, substring = true).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun bulkSelectionCheckboxExposesItemTitleAndBlankFallbackContentDescription() {
        val imItem = OfflineOutboxItem(
            id = "im-1",
            accountScope = "agni:alice",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
            status = OfflineOutboxItemStatus.PENDING,
            payload = OfflineOutboxPayload.QueuedImReply(
                peerId = UUID.randomUUID().toString(),
                peerDisplayName = "Charlie Friend",
                messageBody = "See you soon",
            ),
        )
        val notecardItem = OfflineOutboxItem(
            id = "note-1",
            accountScope = "agni:alice",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
            status = OfflineOutboxItemStatus.PENDING,
            payload = OfflineOutboxPayload.OfflineNotecardDraft(
                title = "Trip Notes",
                description = "",
                bodyText = "Bring snacks",
            ),
        )
        val blankOutfitItem = OfflineOutboxItem(
            id = "outfit-blank",
            accountScope = "agni:alice",
            createdAtMs = 1_700_000_000_000L,
            updatedAtMs = 1_700_000_000_000L,
            status = OfflineOutboxItemStatus.PENDING,
            payload = OfflineOutboxPayload.DeferredOutfitEquip(
                folderId = UUID.randomUUID().toString(),
                outfitTitle = "   ",
                replace = true,
            ),
        )

        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                Column {
                    listOf(imItem, notecardItem, blankOutfitItem).forEach { item ->
                        OfflineOutboxItemCard(
                            item = item,
                            selectable = true,
                            selected = true,
                            enabled = true,
                            onToggleSelected = {},
                            onEdit = {},
                            onDiscard = {},
                            onRetry = null,
                        )
                    }
                }
            }
        }

        val imCheckbox = composeRule.onNodeWithTag("offline_outbox_select_im-1").fetchSemanticsNode()
        assertEquals(Role.Checkbox, imCheckbox.config.getOrNull(SemanticsProperties.Role))
        val imTitle = app.getString(R.string.offline_outbox_item_im_title, "Charlie Friend")
        assertEquals(
            listOf(app.getString(R.string.offline_outbox_select_item_cd, imTitle)),
            imCheckbox.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val noteCheckbox = composeRule.onNodeWithTag("offline_outbox_select_note-1").fetchSemanticsNode()
        val noteTitle = app.getString(R.string.offline_outbox_item_notecard_title, "Trip Notes")
        assertEquals(
            listOf(app.getString(R.string.offline_outbox_select_item_cd, noteTitle)),
            noteCheckbox.config.getOrNull(SemanticsProperties.ContentDescription),
        )

        val blankCheckbox = composeRule.onNodeWithTag("offline_outbox_select_outfit-blank").fetchSemanticsNode()
        assertEquals(
            listOf(app.getString(R.string.offline_outbox_select_item_fallback_cd)),
            blankCheckbox.config.getOrNull(SemanticsProperties.ContentDescription),
        )
    }

    @Test
    fun imReplyDialogExposesFieldErrorAndAssertiveLiveRegionWithoutDuplicateErrorText() {
        val errorText = "Secure Keystore encryption is unavailable."
        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxImReplyDialog(
                    recipientName = "Charlie Friend",
                    initialBody = "Hello there",
                    isEditing = false,
                    onDismiss = {},
                    onSave = { _, onError -> onError(errorText) },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_im_confirm").performClick()

        val inputNode = composeRule.onNodeWithTag("offline_outbox_im_body_input").fetchSemanticsNode()
        assertEquals(errorText, inputNode.config.getOrNull(SemanticsProperties.Error))

        val errorNode = composeRule.onNodeWithTag("offline_outbox_im_error").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, errorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals(1, composeRule.onAllNodesWithText(errorText).fetchSemanticsNodes().size)
    }

    @Test
    fun notecardDialogExposesLimitFieldErrorAndAssertiveLiveRegions() {
        val oversizedBody = "a".repeat(NotecardParser.MAX_NOTECARD_BODY_BYTES + 1)
        val expectedLimitError = app.getString(
            R.string.offline_outbox_notecard_too_large,
            NotecardParser.MAX_NOTECARD_BODY_BYTES,
        )
        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxNotecardDialog(
                    initialTitle = "Long Note",
                    initialDescription = "",
                    initialBody = oversizedBody,
                    isEditing = false,
                    onDismiss = {},
                    onSave = { _, _, _, _ -> },
                )
            }
        }

        val bodyInputNode = composeRule.onNodeWithTag("offline_outbox_notecard_body_input").fetchSemanticsNode()
        assertEquals(expectedLimitError, bodyInputNode.config.getOrNull(SemanticsProperties.Error))

        val limitErrorNode = composeRule.onNodeWithTag("offline_outbox_notecard_limit_error").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, limitErrorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        assertEquals(1, composeRule.onAllNodesWithText(expectedLimitError).fetchSemanticsNodes().size)
    }

    @Test
    fun notecardDialogSaveErrorExposesAssertiveLiveRegion() {
        val saveError = "Outbox limit reached."
        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxNotecardDialog(
                    initialTitle = "Short Note",
                    initialDescription = "",
                    initialBody = "Body text",
                    isEditing = false,
                    onDismiss = {},
                    onSave = { _, _, _, onError -> onError(saveError) },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_notecard_confirm").performClick()

        val errorNode = composeRule.onNodeWithTag("offline_outbox_notecard_error").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, errorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val _ = composeRule.onNodeWithTag("offline_outbox_notecard_error").assertIsDisplayed()
    }

    @Test
    fun outfitEditDialogSaveErrorExposesAssertiveLiveRegion() {
        val saveError = "Could not update outfit mode."
        val palette = Palettes.byKey(host.palette.value)
        composeRule.setContent {
            LinkpointTheme(palette = palette) {
                OfflineOutboxOutfitEditDialog(
                    outfitTitle = "Subway Casual",
                    initialReplace = true,
                    onDismiss = {},
                    onSave = { _, onError -> onError(saveError) },
                )
            }
        }

        val _ = composeRule.onNodeWithTag("offline_outbox_outfit_confirm").performClick()

        val errorNode = composeRule.onNodeWithTag("offline_outbox_outfit_error").fetchSemanticsNode()
        assertEquals(LiveRegionMode.Assertive, errorNode.config.getOrNull(SemanticsProperties.LiveRegion))
        val _ = composeRule.onNodeWithTag("offline_outbox_outfit_error").assertIsDisplayed()
    }

    private fun awaitComposeCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        composeRule.waitUntil(timeoutMillis = timeoutMs) {
            shadowOf(android.os.Looper.getMainLooper()).idle()
            condition()
        }
    }
}
