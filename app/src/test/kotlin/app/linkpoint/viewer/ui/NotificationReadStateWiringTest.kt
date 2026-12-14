package app.linkpoint.viewer.ui

import app.linkpoint.viewer.closeNotificationDrawerIfOpen
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class NotificationReadStateWiringTest {

    private fun resolveAppFile(relativePath: String): File {
        val direct = File(relativePath)
        if (direct.exists()) return direct
        return File("app/$relativePath")
    }

    @Test
    fun closeNotificationDrawerIfOpenMarksReadOnlyOnOpenToClosedTransition() {
        val drawerOpen = MutableStateFlow(false)
        var markAllReadCalls = 0

        // Repeated close calls while already closed must not mark newly arrived alerts read.
        assertFalse(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(0, markAllReadCalls)

        // Opening and then closing triggers mark-all-read exactly once.
        drawerOpen.value = true
        assertTrue(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(1, markAllReadCalls)

        // A second close call without reopening does not re-trigger mark-all-read.
        assertFalse(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertEquals(1, markAllReadCalls)

        // Reopening and closing again triggers mark-all-read again.
        drawerOpen.value = true
        assertTrue(closeNotificationDrawerIfOpen(drawerOpen) { markAllReadCalls++ })
        assertFalse(drawerOpen.value)
        assertEquals(2, markAllReadCalls)
    }

    @Test
    fun viewerHostCloseNotificationDrawerDelegatesToGuardedMarkAllRead() {
        val hostSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ViewerHost.kt").readText()
        val openFn = hostSource.substringAfter("fun openNotificationDrawer()").substringBefore("fun closeNotificationDrawer()")
        val closeFn = hostSource.substringAfter("fun closeNotificationDrawer()").substringBefore("fun openWebLinkCaution(")

        assertTrue(openFn.contains("notificationDrawerOpen.value = true"))
        assertFalse("openNotificationDrawer must preserve UNREAD styling while scanning", openFn.contains("markAllNotificationsRead"))
        assertTrue(closeFn.contains("closeNotificationDrawerIfOpen(notificationDrawerOpen, session::markAllNotificationsRead)"))
    }

    @Test
    fun notificationDrawerAndCardsWireMarkAllReadCardTapAndOpenLinkReadState() {
        val uiSource = resolveAppFile("src/main/kotlin/app/linkpoint/viewer/ui/NotificationCenterUi.kt").readText()
        val stringsSource = resolveAppFile("src/main/res/values/strings_shell.xml").readText()

        assertTrue(stringsSource.contains("""<string name="shell_notification_center_mark_all_read">Mark All Read</string>"""))

        // Drawer collects unread count and wires Mark All Read + Clear Read utility row.
        assertTrue(uiSource.contains("val unreadCount by host.session.unreadNotificationCount.collectAsState()"))
        assertTrue(uiSource.contains("testTag(\"notification_mark_all_read\")"))
        assertTrue(uiSource.contains("enabled = unreadCount > 0"))
        assertTrue(uiSource.contains("onClick = { host.session.markAllNotificationsRead() }"))
        assertTrue(uiSource.contains("R.string.shell_notification_center_mark_all_read"))
        assertTrue(uiSource.contains("testTag(\"notification_clear_read\")"))
        assertTrue(uiSource.contains("onClick = { host.session.clearReadNotifications() }"))

        // Unread NotificationCard surface is clickable and marks the notification read.
        val cardSource = uiSource.substringAfter("private fun NotificationCard(")
        assertTrue(cardSource.contains("val isUnread = item.status == NotificationStatus.UNREAD"))
        assertTrue(cardSource.contains("Modifier.clickable(role = Role.Button) { host.session.markNotificationRead(item.id) }"))

        // Open Link button marks the notification read before opening the caution modal.
        val actionsSection = cardSource.substringAfter("// Interactive card actions when active")
        val webLinkSection = actionsSection.substringAfter("NotificationKind.WEB_LINK ->").substringBefore("NotificationKind.OFFER ->")
        assertTrue(webLinkSection.contains("host.session.markNotificationRead(item.id)"))
        assertTrue(webLinkSection.contains("host.openWebLinkCaution(item)"))
    }
}
