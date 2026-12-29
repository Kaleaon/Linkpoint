package app.linkpoint.viewer

import app.linkpoint.core.model.ConnectionState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class QuickReplyToastWiringTest {
    private val peerId: UUID = UUID.fromString("11111111-1111-1111-1111-111111111111")
    private val groupId: UUID = UUID.fromString("22222222-2222-2222-2222-222222222222")
    private val nowMs = 100_500L

    private fun wiring(
        controller: QuickReplyToastController = QuickReplyToastController(),
        foreground: Boolean = true,
        doNotDisturb: Boolean = false,
        notifications: Boolean = true,
        muted: Set<UUID> = emptySet(),
        groupMuted: Boolean = false,
        openKey: String? = null,
        bubbleKeys: Set<String> = emptySet(),
        shield: Boolean = false,
    ) = QuickReplyToastWiring(
        scope = CoroutineScope(Dispatchers.Unconfined),
        controller = controller,
        chat = MutableStateFlow(emptyList()),
        groupChat = MutableStateFlow(emptyMap()),
        conferenceChat = MutableStateFlow(emptyMap()),
        connectionState = MutableStateFlow(ConnectionState.CONNECTED),
        fallbacksProvider = {
            QuickReplyToastFallbacks("Resident", "Group", "Conference", "Member")
        },
        selfIdProvider = { null },
        appInForeground = { foreground },
        doNotDisturb = { doNotDisturb },
        notificationsEnabled = { notifications },
        mutedIds = { muted },
        isGroupMuted = { groupMuted },
        openConversationKey = { openKey },
        openBubbleConversationKeys = { bubbleKeys },
        isPrivacyShieldActive = { shield },
        canShowNames = { true },
        groupNameProvider = { "Builders" },
        conferenceTitleProvider = { "Call" },
        clock = { nowMs },
    )

    private fun imArrival() = QuickReplyToastArrival(
        candidate = QuickReplyToastCandidate(
            kind = QuickReplyToastKind.PRIVATE_IM,
            conversationKey = "im:$peerId",
            senderId = peerId.toString(),
            messageTimestampMs = 100_000L,
        ),
        title = "Ada Resident",
        text = "hello there",
        replyTargetId = peerId,
        sourceEntryId = 7L,
    )

    private fun groupArrival() = QuickReplyToastArrival(
        candidate = QuickReplyToastCandidate(
            kind = QuickReplyToastKind.GROUP_IM,
            conversationKey = "group:$groupId",
            senderId = peerId.toString(),
            messageTimestampMs = 100_000L,
        ),
        title = "Builders",
        text = "Ada Resident: meeting at noon",
        replyTargetId = groupId,
        sourceEntryId = 11L,
    )

    @Test
    fun foregroundArrivalShowsWithReplyTarget() {
        val controller = QuickReplyToastController()
        val result = wiring(controller).onArrival(imArrival())!!
        assertEquals(QuickReplyToastAction.SHOW, result.decision.action)
        assertEquals(1, controller.items.value.size)
        assertEquals(peerId, controller.items.value.single().replyTargetId)
        assertEquals("Ada Resident", controller.items.value.single().title)
    }

    @Test
    fun backgroundAndDoNotDisturbSuppress() {
        val background = wiring(foreground = false).onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.APP_IN_BACKGROUND,
            background.decision.suppression,
        )
        val dnd = wiring(doNotDisturb = true).onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.DO_NOT_DISTURB,
            dnd.decision.suppression,
        )
        val disabled = wiring(notifications = false).onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.NOTIFICATIONS_DISABLED,
            disabled.decision.suppression,
        )
    }

    @Test
    fun mutedSenderAndSilencedGroupSuppress() {
        val mutedSender = wiring(muted = setOf(peerId)).onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_MUTED,
            mutedSender.decision.suppression,
        )
        val mutedGroupSender = wiring(muted = setOf(peerId)).onArrival(groupArrival())!!
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_MUTED,
            mutedGroupSender.decision.suppression,
        )
        val silencedGroup = wiring(groupMuted = true).onArrival(groupArrival())!!
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_MUTED,
            silencedGroup.decision.suppression,
        )
    }

    @Test
    fun openAndBubbleConversationsSuppress() {
        val open = wiring(openKey = "im:$peerId").onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_OPEN,
            open.decision.suppression,
        )
        val bubble = wiring(bubbleKeys = setOf("im:$peerId")).onArrival(imArrival())!!
        assertEquals(
            QuickReplyToastSuppression.CONVERSATION_OPEN_IN_BUBBLE,
            bubble.decision.suppression,
        )
    }

    @Test
    fun privacyShieldDropsArrivalBeforePolicy() {
        val controller = QuickReplyToastController()
        assertNull(wiring(controller, shield = true).onArrival(imArrival()))
        assertTrue(controller.items.value.isEmpty())
    }

    @Test
    fun sharedDraftStoreChangesSyncIntoVisibleToastAndPauseExpiry() {
        val draftStore = ChatDraftStore()
        val controller = QuickReplyToastController(draftStore = draftStore)
        val w = QuickReplyToastWiring(
            scope = CoroutineScope(Dispatchers.Unconfined),
            controller = controller,
            chat = MutableStateFlow(emptyList()),
            groupChat = MutableStateFlow(emptyMap()),
            conferenceChat = MutableStateFlow(emptyMap()),
            connectionState = MutableStateFlow(ConnectionState.CONNECTED),
            fallbacksProvider = {
                QuickReplyToastFallbacks("Resident", "Group", "Conference", "Member")
            },
            selfIdProvider = { null },
            appInForeground = { true },
            doNotDisturb = { false },
            notificationsEnabled = { true },
            mutedIds = { emptySet() },
            isGroupMuted = { false },
            openConversationKey = { null },
            openBubbleConversationKeys = { emptySet() },
            isPrivacyShieldActive = { false },
            canShowNames = { true },
            groupNameProvider = { "Builders" },
            conferenceTitleProvider = { "Call" },
            clock = { nowMs },
            draftStore = draftStore,
        )
        w.start()
        val shown = w.onArrival(imArrival())!!
        assertEquals(QuickReplyToastAction.SHOW, shown.decision.action)
        assertFalse(controller.items.value.single().expiryPaused)

        draftStore.setDraft(ChatDraftKey.Im(peerId), "draft from ChatScreen")
        val updated = controller.items.value.single()
        assertEquals("draft from ChatScreen", updated.draft)
        assertTrue(updated.expiryPaused)
        assertNull(controller.nextExpiryMs())

        draftStore.clear(ChatDraftKey.Im(peerId))
        assertEquals("", controller.items.value.single().draft)
        assertFalse(controller.items.value.single().expiryPaused)
    }
}
