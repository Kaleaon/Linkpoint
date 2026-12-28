package app.linkpoint.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class OutboundChatQueueTest {

    @Test
    fun enqueueSupportsPrivateImGroupChatAndLocalChatWithUniqueClientIds() {
        var now = 1_000L
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { now },
            idGenerator = { "msg-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val im = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "  Hello Alice  ")
        val group = queue.enqueue(OutboundChatTarget.GroupChat(groupId, "Builders"), "Hey group!")
        val local = queue.enqueue(OutboundChatTarget.LocalChat(chatType = 1, channel = 0, regionName = "Sandbox"), "Hi nearby")
        val blank = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "   \n\t ")

        assertNotNull(im)
        assertNotNull(group)
        assertNotNull(local)
        assertNull(blank)

        assertEquals("msg-1", im!!.clientId)
        assertEquals("Hello Alice", im.text)
        assertEquals(QueuedChatStatus.PENDING, im.status)
        assertNotEquals(im.clientId, group!!.clientId)
        assertNotEquals(group.clientId, local!!.clientId)
        assertEquals(listOf(im, group, local), queue.pendingMessages.value)
    }

    @Test
    fun flushDeliversInStrictFifoOrderWithoutDuplicateDispatch() {
        var now = 10_000L
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { now },
            idGenerator = { "id-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val first = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "First")!!
        val second = queue.enqueue(OutboundChatTarget.GroupChat(groupId, "Builders"), "Second")!!
        val third = queue.enqueue(OutboundChatTarget.LocalChat(regionName = "Da Boom"), "Third")!!

        val dispatched = mutableListOf<String>()
        val report1 = queue.flush(currentRegionName = "Da Boom") { msg ->
            assertEquals(QueuedChatStatus.SENDING, msg.status)
            dispatched += "${msg.clientId}:${msg.text}"
        }

        assertEquals(listOf(first.clientId, second.clientId, third.clientId), report1.sentIds)
        assertTrue(report1.failedIds.isEmpty())
        assertTrue(report1.expiredIds.isEmpty())
        assertTrue(report1.discardedRegionMismatchIds.isEmpty())
        assertEquals(0, report1.deferredCount)
        assertEquals(listOf("id-1:First", "id-2:Second", "id-3:Third"), dispatched)
        assertTrue(queue.pendingMessages.value.isEmpty())

        // Second flush must be a no-op with zero duplicate dispatches.
        val report2 = queue.flush(currentRegionName = "Da Boom") { msg ->
            dispatched += "DUP:${msg.clientId}"
        }
        assertTrue(report2.sentIds.isEmpty())
        assertEquals(3, dispatched.size)
    }

    @Test
    fun cancelRemovesPendingItemBeforeFlushAndSkipsItOnDelivery() {
        val queue = OutboundChatQueue(clock = { 5_000L })
        val peerId = UUID.randomUUID()
        val first = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Keep me")!!
        val second = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Cancel me")!!
        val third = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Keep me too")!!

        assertTrue(queue.cancel(second.clientId))
        assertFalse(queue.cancel(second.clientId))
        assertFalse(queue.cancel("non-existent"))
        assertEquals(listOf(first.clientId, third.clientId), queue.pendingMessages.value.map { it.clientId })

        val sentTexts = mutableListOf<String>()
        val report = queue.flush { sentTexts += it.text }
        assertEquals(listOf("Keep me", "Keep me too"), sentTexts)
        assertEquals(listOf(first.clientId, third.clientId), report.sentIds)
    }

    @Test
    fun ttlExpiryDiscardsStaleMessagesAndKeepsFreshOnes() {
        var now = 100_000L
        val ttl = 5 * 60_000L
        val queue = OutboundChatQueue(ttlMs = ttl, clock = { now })
        val peerId = UUID.randomUUID()

        val stale = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Old message")!!
        now += ttl - 10_000L
        val fresh = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Fresh message")!!
        now += 10_001L // stale age = ttl + 1ms; fresh age = 10_001ms

        val sent = mutableListOf<String>()
        val report = queue.flush { sent += it.text }

        assertEquals(listOf(stale.clientId), report.expiredIds)
        assertEquals(listOf(fresh.clientId), report.sentIds)
        assertEquals(listOf("Fresh message"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun boundedCapacityRejectsOverflowUntilSpaceIsFreed() {
        var now = 1_000L
        val queue = OutboundChatQueue(maxItems = 3, ttlMs = 60_000L, clock = { now })
        val peerId = UUID.randomUUID()

        val m1 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "1")
        val m2 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "2")
        val m3 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "3")
        val overflow = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "4")

        assertNotNull(m1)
        assertNotNull(m2)
        assertNotNull(m3)
        assertNull(overflow)
        assertEquals(3, queue.pendingMessages.value.size)

        assertTrue(queue.cancel(m2!!.clientId))
        val m4 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "4")
        assertNotNull(m4)
        assertEquals(listOf("1", "3", "4"), queue.pendingMessages.value.map { it.text })
    }

    @Test
    fun localChatIsDiscardedWhenReconnectingInDifferentRegionButImsStillFlush() {
        val queue = OutboundChatQueue(clock = { 1_000L })
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val local = queue.enqueue(OutboundChatTarget.LocalChat(regionName = "Sandbox A"), "Anyone near?")!!
        val im = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Still coming!")!!
        val group = queue.enqueue(OutboundChatTarget.GroupChat(groupId, "Builders"), "Hello group")!!

        val sent = mutableListOf<String>()
        val report = queue.flush(currentRegionName = "Home Region") { sent += it.text }

        assertEquals(listOf(local.clientId), report.discardedRegionMismatchIds)
        assertEquals(listOf(im.clientId, group.clientId), report.sentIds)
        assertEquals(listOf("Still coming!", "Hello group"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun midFlushDisconnectPreservesRemainingItemsAndNonConnectionErrorMarksFailed() {
        val queue = OutboundChatQueue(clock = { 1_000L })
        val peerId = UUID.randomUUID()

        val m1 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "One")!!
        val m2 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Two")!!
        val m3 = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "Three")!!

        val delivered = mutableListOf<String>()
        var attempts = 0
        val report1 = queue.flush { msg ->
            attempts++
            if (attempts == 2) {
                throw IllegalStateException("Socket dropped mid-flush")
            }
            delivered += msg.text
        }
        assertEquals(listOf(m1.clientId), report1.sentIds)
        assertEquals(2, report1.deferredCount)
        assertEquals(listOf(m2.clientId, m3.clientId), queue.pendingMessages.value.map { it.clientId })
        assertTrue(queue.pendingMessages.value.all { it.status == QueuedChatStatus.PENDING })

        // On next reconnect, m2 hits a permanent non-connection error -> marked FAILED, m3 still flushes.
        val report2 = queue.flush { msg ->
            if (msg.clientId == m2.clientId) {
                throw IllegalArgumentException("Bad recipient")
            }
            delivered += msg.text
        }
        assertEquals(listOf(m3.clientId), report2.sentIds)
        assertEquals(listOf(m2.clientId), report2.failedIds)
        assertEquals(listOf("One", "Three"), delivered)
        val remaining = queue.pendingMessages.value
        assertEquals(1, remaining.size)
        assertEquals(m2.clientId, remaining[0].clientId)
        assertEquals(QueuedChatStatus.FAILED, remaining[0].status)
        assertEquals("Bad recipient", remaining[0].failureReason)
        // User can dismiss/cancel the failed item.
        assertTrue(queue.cancel(m2.clientId))
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun clearDiscardsAllQueuedEntriesOnLogoutOrSessionTeardown() {
        val queue = OutboundChatQueue(clock = { 1_000L })
        val peerId = UUID.randomUUID()
        val _ = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "A")
        val _ = queue.enqueue(OutboundChatTarget.LocalChat(regionName = "Da Boom"), "B")
        assertEquals(2, queue.pendingMessages.value.size)

        queue.clear()
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun flushDiscardsCrossGridMessagesAndNormalizesGridKeyCaseAndWhitespace() {
        val queue = OutboundChatQueue(clock = { 2_000L })
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val gridAIm = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "From Grid A",
            gridKey = "  AGNI ",
            accountId = accountId,
        )!!
        val gridBGroup = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Builders"),
            text = "From Grid B",
            gridKey = "aditi",
            accountId = accountId,
        )!!
        assertEquals("agni", gridAIm.gridKey)
        assertEquals(accountId, gridAIm.accountId)

        val sent = mutableListOf<String>()
        val report = queue.flush(
            currentGridKey = "  Aditi  ",
            currentAccountId = accountId,
        ) { sent += it.text }

        assertEquals(listOf(gridAIm.clientId), report.discardedScopeMismatchIds)
        assertEquals(listOf(gridBGroup.clientId), report.sentIds)
        assertEquals(listOf("From Grid B"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun flushDiscardsCrossAccountAndUnscopedMessagesWhenFlushingIntoScopedSession() {
        val queue = OutboundChatQueue(clock = { 3_000L })
        val peerId = UUID.randomUUID()
        val accountA = UUID.randomUUID()
        val accountB = UUID.randomUUID()

        val wrongAccount = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "Account A draft",
            gridKey = "agni",
            accountId = accountA,
        )!!
        val missingScope = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "Legacy unscoped draft",
        )!!
        val matchingAccount = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "Account B draft",
            gridKey = "agni",
            accountId = accountB,
        )!!

        val sent = mutableListOf<String>()
        val report = queue.flush(
            currentGridKey = "agni",
            currentAccountId = accountB,
        ) { sent += it.text }

        assertEquals(listOf(wrongAccount.clientId, missingScope.clientId), report.discardedScopeMismatchIds)
        assertEquals(listOf(matchingAccount.clientId), report.sentIds)
        assertEquals(listOf("Account B draft"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun flushDefersScopedMessagesWhenCurrentScopeIsUnknownInsteadOfDiscarding() {
        val queue = OutboundChatQueue(clock = { 3_500L })
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val queued = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Flaky Group"),
            text = "Survives disconnect",
            gridKey = "agni",
            accountId = accountId,
        )!!

        // Flush racing teardown/reconnect: grid still known, account identity
        // already cleared. The scoped entry must stay PENDING, not be
        // discarded as a scope mismatch.
        val sent = mutableListOf<String>()
        val unknownScopeReport = queue.flush(
            currentGridKey = "agni",
            currentAccountId = null,
        ) { sent += it.text }

        assertTrue(unknownScopeReport.sentIds.isEmpty())
        assertTrue(unknownScopeReport.discardedScopeMismatchIds.isEmpty())
        assertEquals(1, unknownScopeReport.deferredCount)
        assertTrue(sent.isEmpty())
        assertEquals(listOf(queued.clientId), queue.pendingMessages.value.map { it.clientId })
        assertEquals(QueuedChatStatus.PENDING, queue.pendingMessages.value.single().status)

        // Once the reconnected session identity is known, the same entry flushes.
        val reconnectReport = queue.flush(
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += it.text }

        assertEquals(listOf(queued.clientId), reconnectReport.sentIds)
        assertEquals(listOf("Survives disconnect"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun sameGridAutoReconnectDeliversScopedMessagesInStrictFifoOrder() {
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { 4_000L },
            idGenerator = { "reconnect-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val first = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "IM 1",
            gridKey = "osgrid",
            accountId = accountId,
        )!!
        val second = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Builders"),
            text = "Group 2",
            gridKey = " OSGRID ",
            accountId = accountId,
        )!!
        val third = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = "Sandbox"),
            text = "Local 3",
            gridKey = "osgrid",
            accountId = accountId,
        )!!

        val sent = mutableListOf<String>()
        val report = queue.flush(
            currentRegionName = "Sandbox",
            currentGridKey = "OsGrid",
            currentAccountId = accountId,
        ) { sent += "${it.clientId}:${it.text}" }

        assertTrue(report.discardedScopeMismatchIds.isEmpty())
        assertTrue(report.discardedRegionMismatchIds.isEmpty())
        assertEquals(listOf(first.clientId, second.clientId, third.clientId), report.sentIds)
        assertEquals(listOf("reconnect-1:IM 1", "reconnect-2:Group 2", "reconnect-3:Local 3"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun drainAllReturnsEntriesInFifoOrderAndClearsQueue() {
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { 2_000L },
            idGenerator = { "drain-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()

        val first = queue.enqueue(OutboundChatTarget.PrivateIm(peerId, "Alice"), "One")!!
        val second = queue.enqueue(OutboundChatTarget.GroupChat(groupId, "Builders"), "Two")!!
        assertEquals(2, queue.pendingMessages.value.size)

        val drained = queue.drainAll()
        assertEquals(listOf(first, second), drained)
        assertTrue(queue.pendingMessages.value.isEmpty())
        assertTrue(queue.drainAll().isEmpty())
    }

    @Test
    fun flushDefersUnreadyGroupChatWhileFlushingLocalAndPrivateImThenFlushesGroupChatInFifoOrder() {
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { 5_000L },
            idGenerator = { "gated-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val g1 = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Builders"),
            text = "Group 1",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val local = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = "Sandbox"),
            text = "Local 1",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val g2 = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Builders"),
            text = "Group 2",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val im = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "IM 1",
            gridKey = "agni",
            accountId = accountId,
        )!!

        val sent = mutableListOf<String>()
        var capsSettled = false
        val firstReport = queue.flush(
            currentRegionName = "Sandbox",
            currentGridKey = "agni",
            currentAccountId = accountId,
            isItemReady = { it.target !is OutboundChatTarget.GroupChat || capsSettled },
        ) { sent += "${it.clientId}:${it.text}" }

        assertEquals(listOf(local.clientId, im.clientId), firstReport.sentIds)
        assertEquals(2, firstReport.deferredCount)
        assertEquals(listOf("gated-2:Local 1", "gated-4:IM 1"), sent)
        assertEquals(listOf(g1.clientId, g2.clientId), queue.pendingMessages.value.map { it.clientId })
        assertTrue(queue.pendingMessages.value.all { it.status == QueuedChatStatus.PENDING })

        capsSettled = true
        val secondReport = queue.flush(
            currentRegionName = "Sandbox",
            currentGridKey = "agni",
            currentAccountId = accountId,
            isItemReady = { it.target !is OutboundChatTarget.GroupChat || capsSettled },
        ) { sent += "${it.clientId}:${it.text}" }

        assertEquals(listOf(g1.clientId, g2.clientId), secondReport.sentIds)
        assertEquals(0, secondReport.deferredCount)
        assertEquals(
            listOf("gated-2:Local 1", "gated-4:IM 1", "gated-1:Group 1", "gated-3:Group 2"),
            sent,
        )
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun flushDefersRegionTaggedLocalChatWhenCurrentRegionIsNullOrBlankWhileFlushingOtherTargets() {
        var seq = 0
        val queue = OutboundChatQueue(
            clock = { 6_000L },
            idGenerator = { "region-gate-${++seq}" },
        )
        val peerId = UUID.randomUUID()
        val groupId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val local1 = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = "Sandbox"),
            text = "Local 1",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val im = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "IM 1",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val local2 = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = "Sandbox"),
            text = "Local 2",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val group = queue.enqueue(
            target = OutboundChatTarget.GroupChat(groupId, "Builders"),
            text = "Group 1",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val untaggedLocal = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = null),
            text = "Untagged local",
            gridKey = "agni",
            accountId = accountId,
        )!!

        val sent = mutableListOf<String>()
        val nullRegionReport = queue.flush(
            currentRegionName = null,
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += "${it.clientId}:${it.text}" }

        assertEquals(listOf(im.clientId, group.clientId, untaggedLocal.clientId), nullRegionReport.sentIds)
        assertTrue(nullRegionReport.discardedRegionMismatchIds.isEmpty())
        assertEquals(2, nullRegionReport.deferredCount)
        assertEquals(listOf(local1.clientId, local2.clientId), queue.pendingMessages.value.map { it.clientId })
        assertTrue(queue.pendingMessages.value.all { it.status == QueuedChatStatus.PENDING })

        val blankRegionReport = queue.flush(
            currentRegionName = "   ",
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += "${it.clientId}:${it.text}" }

        assertTrue(blankRegionReport.sentIds.isEmpty())
        assertTrue(blankRegionReport.discardedRegionMismatchIds.isEmpty())
        assertEquals(2, blankRegionReport.deferredCount)
        assertEquals(listOf(local1.clientId, local2.clientId), queue.pendingMessages.value.map { it.clientId })

        val matchedRegionReport = queue.flush(
            currentRegionName = "sandbox",
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += "${it.clientId}:${it.text}" }

        assertEquals(listOf(local1.clientId, local2.clientId), matchedRegionReport.sentIds)
        assertTrue(matchedRegionReport.discardedRegionMismatchIds.isEmpty())
        assertEquals(0, matchedRegionReport.deferredCount)
        assertEquals(
            listOf(
                "region-gate-2:IM 1",
                "region-gate-4:Group 1",
                "region-gate-5:Untagged local",
                "region-gate-1:Local 1",
                "region-gate-3:Local 2",
            ),
            sent,
        )
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun flushDiscardsDeferredLocalChatWhenSubsequentRegionMismatches() {
        val queue = OutboundChatQueue(clock = { 7_000L })
        val peerId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val local = queue.enqueue(
            target = OutboundChatTarget.LocalChat(regionName = "Original Region"),
            text = "Only for original region",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val im = queue.enqueue(
            target = OutboundChatTarget.PrivateIm(peerId, "Alice"),
            text = "IM delivers immediately",
            gridKey = "agni",
            accountId = accountId,
        )!!

        val sent = mutableListOf<String>()
        val firstReport = queue.flush(
            currentRegionName = null,
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += it.text }

        assertEquals(listOf(im.clientId), firstReport.sentIds)
        assertEquals(1, firstReport.deferredCount)
        assertTrue(firstReport.discardedRegionMismatchIds.isEmpty())
        assertEquals(listOf(local.clientId), queue.pendingMessages.value.map { it.clientId })
        assertEquals(QueuedChatStatus.PENDING, queue.pendingMessages.value.single().status)

        val secondReport = queue.flush(
            currentRegionName = "Safe Hub",
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { sent += it.text }

        assertTrue(secondReport.sentIds.isEmpty())
        assertEquals(listOf(local.clientId), secondReport.discardedRegionMismatchIds)
        assertEquals(0, secondReport.deferredCount)
        assertEquals(listOf("IM delivers immediately"), sent)
        assertTrue(queue.pendingMessages.value.isEmpty())
    }

    @Test
    fun conferenceChatEnqueuesFlushesInFifoOrderAndMarksFailedWhenSessionEnded() {
        val queue = OutboundChatQueue(clock = { 8_000L })
        val activeConfId = UUID.randomUUID()
        val endedConfId = UUID.randomUUID()
        val accountId = UUID.randomUUID()

        val activeFirst = queue.enqueue(
            target = OutboundChatTarget.ConferenceChat(activeConfId, "Design Sync"),
            text = "  First conference reply  ",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val endedMsg = queue.enqueue(
            target = OutboundChatTarget.ConferenceChat(endedConfId, "Ended Conf"),
            text = "Reply to ended conference",
            gridKey = "agni",
            accountId = accountId,
        )!!
        val activeSecond = queue.enqueue(
            target = OutboundChatTarget.ConferenceChat(activeConfId, "Design Sync"),
            text = "Second conference reply",
            gridKey = "agni",
            accountId = accountId,
        )!!

        assertEquals("First conference reply", activeFirst.text)
        assertEquals(3, queue.pendingMessages.value.size)

        val sent = mutableListOf<Pair<UUID, String>>()
        val report = queue.flush(
            currentGridKey = "agni",
            currentAccountId = accountId,
        ) { queued ->
            val target = queued.target as OutboundChatTarget.ConferenceChat
            if (target.sessionId == endedConfId) {
                throw NoSuchElementException("Conference session ended")
            }
            sent += target.sessionId to queued.text
        }

        assertEquals(listOf(activeFirst.clientId, activeSecond.clientId), report.sentIds)
        assertEquals(listOf(endedMsg.clientId), report.failedIds)
        assertEquals(
            listOf(
                activeConfId to "First conference reply",
                activeConfId to "Second conference reply",
            ),
            sent,
        )
        assertEquals(1, queue.pendingMessages.value.size)
        assertEquals(QueuedChatStatus.FAILED, queue.pendingMessages.value.single().status)
        assertEquals(endedMsg.clientId, queue.pendingMessages.value.single().clientId)
    }
}
