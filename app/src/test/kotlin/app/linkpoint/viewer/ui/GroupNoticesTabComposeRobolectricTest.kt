package app.linkpoint.viewer.ui

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.linkpoint.core.ViewerSession
import app.linkpoint.core.model.ConnectionState
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.core.net.Circuit
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.TestLinkpointApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetSocketAddress
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w411dp-h915dp", application = TestLinkpointApp::class)
class GroupNoticesTabComposeRobolectricTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private var activeCircuit: Circuit? = null

    @After
    fun tearDown() {
        activeCircuit?.close()
        activeCircuit = null
        testScope.cancel()
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> setSessionFlow(session: ViewerSession, fieldName: String, value: T) {
        val field = ViewerSession::class.java.getDeclaredField(fieldName)
        field.isAccessible = true
        val flow = field.get(session) as MutableStateFlow<T>
        flow.value = value
    }

    private fun configureConnectedSession(session: ViewerSession) {
        setSessionFlow(session, "_state", ConnectionState.CONNECTED)
        val agentField = ViewerSession::class.java.getDeclaredField("agentIdBacking")
        agentField.isAccessible = true
        agentField.set(session, UUID.randomUUID())
        val sessionField = ViewerSession::class.java.getDeclaredField("sessionIdBacking")
        sessionField.isAccessible = true
        sessionField.set(session, UUID.randomUUID())
        val circuitField = ViewerSession::class.java.getDeclaredField("circuit")
        circuitField.isAccessible = true
        activeCircuit?.close()
        activeCircuit = Circuit(
            scope = testScope,
            remote = InetSocketAddress("127.0.0.1", 9000),
            endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        )
        circuitField.set(session, activeCircuit)
    }

    @Test
    fun noticesTabShowsDatesAttachmentLabelsSearchFilterSortRefreshAndInlinePreview() {
        val app = ApplicationProvider.getApplicationContext<TestLinkpointApp>()
        val groupId = UUID.fromString("40000000-0000-0000-0000-000000000001")
        val noticeOldId = UUID.fromString("40000000-0000-0000-0000-000000000011")
        val noticeMidId = UUID.fromString("40000000-0000-0000-0000-000000000012")
        val noticeNoDateId = UUID.fromString("40000000-0000-0000-0000-000000000013")

        val noticeOld = GroupNoticeSummary(
            groupId = groupId,
            noticeId = noticeOldId,
            timestamp = 1_700_000_100L,
            fromName = "Zara Officer",
            subject = "Beta Workshop",
            hasAttachment = true,
            assetType = 7, // Notecard
        )
        val noticeMid = GroupNoticeSummary(
            groupId = groupId,
            noticeId = noticeMidId,
            timestamp = 1_700_100_000L,
            fromName = "Alice Builder",
            subject = "Alpha Maintenance",
            hasAttachment = true,
            assetType = 3, // Landmark
        )
        val noticeNoDate = GroupNoticeSummary(
            groupId = groupId,
            noticeId = noticeNoDateId,
            timestamp = 0L,
            fromName = "Bob Member",
            subject = "Gamma Reminder",
            hasAttachment = false,
            assetType = 0,
        )

        configureConnectedSession(app.host.session)
        setSessionFlow(
            app.host.session,
            "_groups",
            listOf(GroupInfo(id = groupId, name = "Builders Guild", acceptNotices = true)),
        )
        setSessionFlow(
            app.host.session,
            "_groupNoticeSummaries",
            mapOf(groupId to listOf(noticeOld, noticeMid, noticeNoDate)),
        )
        setSessionFlow(app.host.session, "_groupNotices", emptyList<GroupNotice>())
        app.host.subViews.select(ScreenSubViewRegistry.SCREEN_GROUPS, "groups")

        composeRule.setContent {
            GroupsScreen(app.host)
        }
        composeRule.waitForIdle()

        // Open group detail and switch to Notices tab.
        val _ = composeRule.onNodeWithTag("group_row_$groupId").performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_tab_notices").performClick()
        composeRule.waitForIdle()

        // Refresh button has >= 48dp touch target.
        val refreshBtn = composeRule.onNodeWithTag("group_notices_refresh_button")
        val _ = refreshBtn.assertIsDisplayed()
        val _ = refreshBtn.assertWidthIsAtLeast(48.dp)
        val _ = refreshBtn.assertHeightIsAtLeast(48.dp)

        // Default order is DATE_DESC: noticeMid (newest) -> noticeOld -> noticeNoDate (timestamp=0).
        val midTop = composeRule.onNodeWithTag("group_notice_row_$noticeMidId").getUnclippedBoundsInRoot().top
        val oldTop = composeRule.onNodeWithTag("group_notice_row_$noticeOldId").getUnclippedBoundsInRoot().top
        val noDateTop = composeRule.onNodeWithTag("group_notice_row_$noticeNoDateId").getUnclippedBoundsInRoot().top
        assertTrue("DATE_DESC must order newest notice above older notice", midTop < oldTop)
        assertTrue("DATE_DESC must order dated notice above missing-timestamp notice", oldTop < noDateTop)

        // Formatted sent date appears for positive timestamp and is omitted for timestamp == 0.
        val expectedMidDate = GroupNoticeSortFilter.formatTimestamp(noticeMid.timestamp)!!
        val _ = composeRule.onNodeWithTag("group_notice_meta_$noticeMidId", useUnmergedTree = true)
            .assertTextContains(expectedMidDate, substring = true)
        val _ = composeRule.onNodeWithTag("group_notice_meta_$noticeNoDateId", useUnmergedTree = true)
            .assertTextContains("By Bob Member", substring = false)

        // Attachment type labels appear only on notices with attachments.
        val _ = composeRule.onNodeWithTag("group_notice_attachment_$noticeMidId", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Landmark", substring = true)
        val _ = composeRule.onNodeWithTag("group_notice_attachment_$noticeOldId", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertTextContains("Notecard", substring = true)
        composeRule.onNodeWithTag("group_notice_attachment_$noticeNoDateId", useUnmergedTree = true)
            .assertDoesNotExist()

        // Sort by SUBJECT_ASC: Alpha Maintenance -> Beta Workshop -> Gamma Reminder.
        val sortBtn = composeRule.onNodeWithTag("group_notices_sort_button")
        val _ = sortBtn.assertHeightIsAtLeast(48.dp)
        val _ = sortBtn.performClick()
        composeRule.waitForIdle()
        val _ = composeRule.onNodeWithTag("group_notices_sort_option_subject_asc").performClick()
        composeRule.waitForIdle()

        val alphaTop = composeRule.onNodeWithTag("group_notice_row_$noticeMidId").getUnclippedBoundsInRoot().top
        val betaTop = composeRule.onNodeWithTag("group_notice_row_$noticeOldId").getUnclippedBoundsInRoot().top
        val gammaTop = composeRule.onNodeWithTag("group_notice_row_$noticeNoDateId").getUnclippedBoundsInRoot().top
        assertTrue("SUBJECT_ASC must order Alpha before Beta", alphaTop < betaTop)
        assertTrue("SUBJECT_ASC must order Beta before Gamma", betaTop < gammaTop)

        // Filter to attachments only hides Gamma Reminder.
        val attachChip = composeRule.onNodeWithTag("group_notices_attachments_filter_chip")
        val _ = attachChip.assertHeightIsAtLeast(48.dp)
        val _ = attachChip.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeMidId").assertIsDisplayed()
        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeOldId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_notice_row_$noticeNoDateId").assertDoesNotExist()

        // Search by sender narrows to Zara Officer; clear button restores; zero-match shows reset.
        val searchInput = composeRule.onNodeWithTag("group_notices_search_input")
        searchInput.performTextInput("zara")
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeOldId").assertIsDisplayed()
        composeRule.onNodeWithTag("group_notice_row_$noticeMidId").assertDoesNotExist()

        val clearBtn = composeRule.onNodeWithTag("group_notices_search_clear")
        val _ = clearBtn.assertWidthIsAtLeast(48.dp)
        val _ = clearBtn.assertHeightIsAtLeast(48.dp)
        val _ = clearBtn.performClick()
        composeRule.waitForIdle()

        searchInput.performTextInput("no-match-xyz")
        composeRule.waitForIdle()
        val resetBtn = composeRule.onNodeWithTag("group_notices_filter_reset_button")
        val _ = resetBtn.assertIsDisplayed()
        val _ = resetBtn.assertHeightIsAtLeast(48.dp)
        val _ = resetBtn.performClick()
        composeRule.waitForIdle()

        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeNoDateId").assertIsDisplayed()

        // Tap archived notice row -> inline loading indicator appears (pause autoAdvance while
        // CrystalLoader's infinite animation is active).
        composeRule.mainClock.autoAdvance = false
        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeMidId").performClick()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("group_notice_loading_$noticeMidId").assertIsDisplayed()

        // When _groupNotices emits the matching noticeId, spinner clears and GroupNoticeCard expands inline
        // without duplicating it in the top Received Notices section.
        setSessionFlow(
            app.host.session,
            "_groupNotices",
            listOf(
                GroupNotice(
                    id = noticeMidId,
                    groupId = groupId,
                    groupName = "Builders Guild",
                    senderName = "Alice Builder",
                    subject = "Alpha Maintenance",
                    body = "Region restart scheduled for 08:00 SLT.",
                    timestampMs = noticeMid.timestamp * 1000L,
                    hasAttachment = true,
                    attachmentAssetType = 3,
                    attachmentName = "Guild HQ",
                ),
            ),
        )
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_notice_loading_$noticeMidId").assertDoesNotExist()
        val _ = composeRule.onNodeWithTag("group_notice_inline_body_$noticeMidId").assertIsDisplayed()
        val _ = composeRule.onNodeWithText("Region restart scheduled for 08:00 SLT.", substring = true)
            .assertIsDisplayed()
        composeRule.onAllNodesWithTag("group_notice_card_$noticeMidId").assertCountEquals(1)

        // Tapping the expanded row again collapses the inline preview.
        val _ = composeRule.onNodeWithTag("group_notice_row_$noticeMidId").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_notice_inline_body_$noticeMidId").assertDoesNotExist()

        // Tapping refresh button triggers brief refresh indicator and completes cleanly.
        composeRule.mainClock.autoAdvance = false
        val _ = refreshBtn.performClick()
        androidx.compose.runtime.snapshots.Snapshot.sendApplyNotifications()
        composeRule.mainClock.advanceTimeBy(100L)
        composeRule.mainClock.advanceTimeByFrame()
        val _ = composeRule.onNodeWithTag("group_notices_refresh_progress", useUnmergedTree = true)
            .assertIsDisplayed()
        composeRule.mainClock.advanceTimeBy(700L)
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("group_notices_refresh_progress", useUnmergedTree = true)
            .assertDoesNotExist()
    }
}
