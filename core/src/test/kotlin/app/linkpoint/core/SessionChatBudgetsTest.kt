package app.linkpoint.core

import app.linkpoint.core.model.GroupChatEntry
import app.linkpoint.core.net.HttpResponse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SessionChatBudgetsTest {
    private val noHttp = FakeHttp { _, _ -> HttpResponse(404, ByteArray(0)) }

    private fun sessionForTier(
        tier: DeviceTier,
        scope: CoroutineScope,
    ): ViewerSession {
        val d = DeviceTierDefaults.forTier(tier)
        return ViewerSession(
            http = noHttp,
            scope = scope,
            maxChatEntries = d.maxChatEntries,
            maxGroupChatPerSession = d.maxGroupChatEntriesPerSession,
            maxRetainedGroupChatSessions = d.maxRetainedGroupChatSessions,
            maxRetainedConferenceChatSessions = d.maxRetainedConferenceChatSessions,
            maxTotalGroupAndConferenceChatEntries = d.maxTotalGroupAndConferenceChatEntries,
        )
    }

    @Test
    fun `CONSTRAINED vs STANDARD tiers enforce distinct _chat entry caps`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val constrained = sessionForTier(DeviceTier.CONSTRAINED, scope)
            val standard = sessionForTier(DeviceTier.STANDARD, scope)

            for (i in 1..1_200) {
                constrained.appendSystemMessage("msg-$i")
                standard.appendSystemMessage("msg-$i")
            }

            assertEquals(DeviceTierDefaults.CONSTRAINED.maxChatEntries, constrained.chat.value.size)
            assertEquals("msg-1200", constrained.chat.value.last().text)
            assertEquals("msg-${1_200 - DeviceTierDefaults.CONSTRAINED.maxChatEntries + 1}", constrained.chat.value.first().text)

            assertEquals(DeviceTierDefaults.STANDARD.maxChatEntries, standard.chat.value.size)
            assertEquals("msg-1200", standard.chat.value.last().text)
            assertEquals("msg-${1_200 - DeviceTierDefaults.STANDARD.maxChatEntries + 1}", standard.chat.value.first().text)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `CONSTRAINED tier enforces per-session, map-count LRU, and global group chat caps`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val constrained = sessionForTier(DeviceTier.CONSTRAINED, scope)
            val perSessionCap = DeviceTierDefaults.CONSTRAINED.maxGroupChatEntriesPerSession
            val maxMaps = DeviceTierDefaults.CONSTRAINED.maxRetainedGroupChatSessions
            val globalCap = DeviceTierDefaults.CONSTRAINED.maxTotalGroupAndConferenceChatEntries

            // Hydrate 12 groups (exceeds CONSTRAINED maxRetainedGroupChatSessions = 8),
            // each with 200 entries (exceeds CONSTRAINED maxGroupChatEntriesPerSession = 150,
            // and 8 * 150 = 1200 > globalCap = 1000).
            val groupIds = (1..12).map { UUID(0L, it.toLong()) }
            val byGroup = LinkedHashMap<UUID, List<GroupChatEntry>>()
            var nextHistId = -1L
            for ((idx, gid) in groupIds.withIndex()) {
                val list = ArrayList<GroupChatEntry>(200)
                for (m in 1..200) {
                    list.add(
                        GroupChatEntry(
                            id = nextHistId--,
                            groupId = gid,
                            fromId = null,
                            fromName = "Resident",
                            text = "g$idx-m$m",
                            outgoing = false,
                            timestampMs = 1_000L + idx * 1_000L + m,
                            isHistorical = true,
                        ),
                    )
                }
                byGroup[gid] = list
            }

            constrained.hydrateGroupChatHistory(byGroup)

            val retained = constrained.groupChat.value
            assertTrue("Retained group maps (${retained.size}) must not exceed $maxMaps", retained.size <= maxMaps)
            for ((_, entries) in retained) {
                assertTrue("Per-session entries (${entries.size}) must not exceed $perSessionCap", entries.size <= perSessionCap)
            }
            val totalEntries = retained.values.sumOf { it.size }
            assertTrue("Global group chat entries ($totalEntries) must not exceed $globalCap", totalEntries <= globalCap)
            // Oldest groups (1..4) were evicted by LRU; newest group (12) is retained.
            assertFalse("Oldest group should be evicted", groupIds.first() in retained)
            assertTrue("Most recent group should be retained", groupIds.last() in retained)
        } finally {
            scope.cancel()
        }
    }
}
