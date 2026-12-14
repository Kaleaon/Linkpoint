package app.linkpoint.viewer

import app.linkpoint.core.model.NotificationCategory
import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import app.linkpoint.core.model.NotificationStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NotificationPresentationCoordinatorTest {

    private fun alertRecord(
        id: String,
        body: String,
        modal: Boolean = false,
        title: String = "Simulator Alert",
        subtitle: String = "",
    ) = NotificationRecord(
        id = id,
        category = NotificationCategory.ALERTS,
        kind = NotificationKind.SIMULATOR_ALERT,
        title = title,
        subtitle = subtitle,
        body = body,
        timestampMs = 1_000L,
        status = NotificationStatus.UNREAD,
        modal = modal,
    )

    private fun webLinkRecord(
        id: String,
        url: String,
        host: String,
        sender: String = "Info Kiosk Sign",
        body: String = "Visit guide",
    ) = NotificationRecord(
        id = id,
        category = NotificationCategory.LINKS,
        kind = NotificationKind.WEB_LINK,
        title = "Web Link Request",
        subtitle = sender,
        body = body,
        timestampMs = 1_000L,
        status = NotificationStatus.UNREAD,
        url = url,
        host = host,
    )

    @Test
    fun nonModalAlertShowsToastPlaysSoundAndAutoDismissesWithoutMarkingRead() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val soundedRecords = mutableListOf<NotificationRecord>()
        val markedRead = mutableListOf<String>()
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { soundedRecords.add(it) },
            onMarkNotificationRead = { markedRead.add(it) },
            toastAutoDismissMs = 80L,
        )

        val alert = alertRecord(id = "a1", body = "Welcome to Caledon")
        coordinator.onLiveNotification(alert)

        assertEquals(listOf(alert), coordinator.activeAlertToasts.value)
        assertEquals(listOf(alert), soundedRecords)
        assertTrue(markedRead.isEmpty())

        // Wait for auto-dismiss timer to fire.
        delay(160L)
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertTrue("Auto-dismiss must leave notification unread in drawer", markedRead.isEmpty())

        scope.cancel()
    }

    @Test
    fun manualToastDismissCancelsTimerAndMarksReadIncludingCoalescedDuplicates() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var now = 10_000L
        var soundCount = 0
        val markedRead = mutableListOf<String>()
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { _ -> soundCount++ },
            onMarkNotificationRead = { markedRead.add(it) },
            clockMs = { now },
            toastAutoDismissMs = 5_000L,
        )

        val first = alertRecord(id = "a1", body = "Script ping")
        val dup = alertRecord(id = "a2", body = "Script ping")
        coordinator.onLiveNotification(first)
        now += 1_500L
        coordinator.onLiveNotification(dup)

        // Coalesced within 3 seconds: still 1 toast, 1 sound.
        assertEquals(1, coordinator.activeAlertToasts.value.size)
        assertEquals("a1", coordinator.activeAlertToasts.value.first().id)
        assertEquals(1, soundCount)

        coordinator.dismissAlertToast("a1")
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertEquals(listOf("a1", "a2"), markedRead)

        // After 3-second window elapses, an identical message is allowed again.
        now += 3_100L
        val afterWindow = alertRecord(id = "a3", body = "Script ping")
        coordinator.onLiveNotification(afterWindow)
        assertEquals(1, coordinator.activeAlertToasts.value.size)
        assertEquals("a3", coordinator.activeAlertToasts.value.first().id)
        assertEquals(2, soundCount)

        coordinator.reset()
        scope.cancel()
    }

    @Test
    fun visibleToastsAreCappedAtTwoAndEvictOldest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var soundCount = 0
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { _ -> soundCount++ },
            onMarkNotificationRead = {},
            toastAutoDismissMs = 5_000L,
        )

        coordinator.onLiveNotification(alertRecord(id = "a1", body = "Alert 1"))
        coordinator.onLiveNotification(alertRecord(id = "a2", body = "Alert 2"))
        coordinator.onLiveNotification(alertRecord(id = "a3", body = "Alert 3"))

        assertEquals(listOf("a2", "a3"), coordinator.activeAlertToasts.value.map { it.id })
        assertEquals(3, soundCount)

        coordinator.reset()
        scope.cancel()
    }

    @Test
    fun modalAlertsAndWebLinksQueueSequentiallyWithoutOverlapping() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val soundedRecords = mutableListOf<NotificationRecord>()
        val markedRead = mutableListOf<String>()
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { false },
            onPlayAlertSound = { soundedRecords.add(it) },
            onMarkNotificationRead = { markedRead.add(it) },
        )

        val modal1 = alertRecord(id = "m1", body = "Region restart in 5m", modal = true)
        val link1 = webLinkRecord(id = "l1", url = "https://wiki.secondlife.com/1", host = "wiki.secondlife.com")
        val link2 = webLinkRecord(id = "l2", url = "https://wiki.secondlife.com/2", host = "wiki.secondlife.com")
        val modal2 = alertRecord(id = "m2", body = "Estate notice", modal = true)

        coordinator.onLiveNotification(modal1)
        coordinator.onLiveNotification(link1)
        coordinator.onLiveNotification(link2)
        coordinator.onLiveNotification(modal2)

        assertEquals(listOf("m1", "l1", "l2", "m2"), soundedRecords.map { it.id })
        // Only modal1 is active; pendingWebLinkModal stays null while modal alert is open.
        assertEquals("m1", coordinator.activeModalAlert.value?.id)
        assertNull(coordinator.pendingWebLinkModal.value)
        assertEquals(listOf("m1", "m2"), coordinator.pendingModalAlerts.value.map { it.id })

        // Acknowledging modal1 marks it read and promotes modal2.
        coordinator.acknowledgeModalAlert("m1")
        assertEquals(listOf("m1"), markedRead)
        assertEquals("m2", coordinator.activeModalAlert.value?.id)
        assertNull(coordinator.pendingWebLinkModal.value)

        // Acknowledging modal2 promotes queued link1.
        coordinator.acknowledgeModalAlert("m2")
        assertEquals(listOf("m1", "m2"), markedRead)
        assertNull(coordinator.activeModalAlert.value)
        assertEquals("l1", coordinator.pendingWebLinkModal.value?.id)

        // Dismissing link1 (e.g. opened externally so markRead = false) promotes link2 FIFO.
        coordinator.dismissWebLinkCaution(markRead = false)
        assertEquals(listOf("m1", "m2"), markedRead)
        assertEquals("l2", coordinator.pendingWebLinkModal.value?.id)

        // Cancelling link2 marks it read and empties modal state.
        coordinator.dismissWebLinkCaution(markRead = true)
        assertEquals(listOf("m1", "m2", "l2"), markedRead)
        assertNull(coordinator.pendingWebLinkModal.value)
        assertNull(coordinator.activeModalAlert.value)

        scope.cancel()
    }

    @Test
    fun doNotDisturbSuppressesToastsWebLinkPopupsAndChimesButStillSurfacesModalAlerts() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var dnd = true
        var soundCount = 0
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { dnd },
            onPlayAlertSound = { _ -> soundCount++ },
            onMarkNotificationRead = {},
        )

        coordinator.onLiveNotification(alertRecord(id = "t1", body = "Non-modal toast", modal = false))
        coordinator.onLiveNotification(webLinkRecord(id = "l1", url = "https://example.com", host = "example.com"))
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertNull(coordinator.pendingWebLinkModal.value)
        assertEquals(0, soundCount)

        // Critical modal alert still surfaces under DND, silently.
        val urgent = alertRecord(id = "m1", body = "Region shutting down now", modal = true)
        coordinator.onLiveNotification(urgent)
        assertEquals("m1", coordinator.activeModalAlert.value?.id)
        assertEquals(0, soundCount)

        // Reset clears all state cleanly.
        coordinator.reset()
        assertNull(coordinator.activeModalAlert.value)
        assertTrue(coordinator.pendingModalAlerts.value.isEmpty())
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertNull(coordinator.pendingWebLinkModal.value)

        dnd = false
        scope.cancel()
    }

    @Test
    fun groupNoticeRoutesToToastRespectsDndCoalescingAndOptionalMarkRead() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var dnd = false
        var now = 5_000L
        val soundedRecords = mutableListOf<NotificationRecord>()
        val markedRead = mutableListOf<String>()
        val coordinator = NotificationPresentationCoordinator(
            scope = scope,
            isDoNotDisturb = { dnd },
            onPlayAlertSound = { soundedRecords.add(it) },
            onMarkNotificationRead = { markedRead.add(it) },
            clockMs = { now },
            toastAutoDismissMs = 5_000L,
        )

        val notice1 = NotificationRecord(
            id = "group_notice_1",
            category = NotificationCategory.ACTIONABLE,
            kind = NotificationKind.GROUP_NOTICE,
            title = "Weekend Gallery Opening",
            subtitle = "Caledon Arts Collective · From Aria Vance",
            body = "Join us tonight!",
            timestampMs = 5_000L,
            status = NotificationStatus.UNREAD,
            hasAttachment = true,
            attachmentName = "Gallery Welcome Box",
            attachmentTypeLabel = "Object",
        )
        coordinator.onLiveNotification(notice1)
        assertEquals(listOf(notice1), coordinator.activeAlertToasts.value)
        assertEquals(listOf(notice1), soundedRecords)

        // Coalesced identical group notice within 3s window does not duplicate toast or sound.
        val dupNotice = notice1.copy(id = "group_notice_1_dup")
        now += 1_000L
        coordinator.onLiveNotification(dupNotice)
        assertEquals(1, coordinator.activeAlertToasts.value.size)
        assertEquals(1, soundedRecords.size)

        // Tapping toast to open drawer dismisses toast without marking read yet.
        coordinator.dismissAlertToast("group_notice_1", markRead = false)
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertTrue(markedRead.isEmpty())

        // Under DND, incoming group notices are suppressed from floating toasts and sound.
        dnd = true
        now += 5_000L
        val noticeUnderDnd = notice1.copy(id = "group_notice_2", title = "Quiet Announcement")
        coordinator.onLiveNotification(noticeUnderDnd)
        assertTrue(coordinator.activeAlertToasts.value.isEmpty())
        assertEquals(1, soundedRecords.size)

        scope.cancel()
    }
}
