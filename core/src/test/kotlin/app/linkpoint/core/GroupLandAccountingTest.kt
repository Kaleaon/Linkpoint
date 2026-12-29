package app.linkpoint.core

import app.linkpoint.core.group.GroupLandAccountingController
import app.linkpoint.core.model.GroupAccountDetailEntry
import app.linkpoint.core.model.GroupAccountDetails
import app.linkpoint.core.model.GroupAccountSummary
import app.linkpoint.core.model.GroupAccountTransaction
import app.linkpoint.core.model.GroupAccountTransactions
import app.linkpoint.core.model.GroupAccountingSubView
import app.linkpoint.core.model.GroupContributionResult
import app.linkpoint.core.model.GroupInfo
import app.linkpoint.core.model.GroupParcelInfo
import app.linkpoint.core.model.GroupPowers
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Messages
import app.linkpoint.core.net.Msg
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.WireReader
import app.linkpoint.core.net.WireWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class GroupLandAccountingTest {
    private val agentId = UUID.fromString("11111111-2222-3333-4444-555555555555")
    private val sessionId = UUID.fromString("66666666-7777-8888-9999-aaaaaaaaaaaa")
    private val groupId = UUID.fromString("aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee")

    @Test
    fun groupPowersAccountableBitmaskAndGroupInfoHelper() {
        assertEquals(1L shl 40, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)
        assertTrue(GroupPowers.hasPower(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE))
        assertTrue(GroupPowers.hasPower(GroupPowers.ALL_POWERS, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE))
        assertFalse(GroupPowers.hasPower(GroupPowers.GP_LAND_DEED, GroupPowers.GP_ACCOUNTING_ACCOUNTABLE))

        val officer = GroupInfo(
            id = groupId,
            name = "Emerald Builders Guild",
            acceptNotices = true,
            powers = GroupPowers.GP_ACCOUNTING_ACCOUNTABLE,
            contribution = 1024,
        )
        val regularMember = officer.copy(powers = GroupPowers.NOTICES_RECEIVE)
        assertTrue(officer.hasPower(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE))
        assertFalse(regularMember.hasPower(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE))
    }

    @Test
    fun groupProfileReplyPreservesMoneyField() {
        val founderId = UUID.randomUUID()
        val insigniaId = UUID.randomUUID()
        val ownerRoleId = UUID.randomUUID()
        val body = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .str1("Emerald Builders Guild")
            .str2("Builders charter")
            .bool(true)
            .str1("Officer")
            .u64(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE)
            .uuid(insigniaId)
            .uuid(founderId)
            .s32(50)
            .bool(false)
            .s32(12_450) // Money
            .s32(42)
            .s32(4)
            .bool(true)
            .bool(false)
            .uuid(ownerRoleId)
            .toByteArray()

        val parsed = Messages.parse(Msg.GroupProfileReply, body) as Incoming.GroupProfileReply
        assertEquals(groupId, parsed.profile.groupId)
        assertEquals(12_450, parsed.profile.money)
        assertEquals(GroupPowers.GP_ACCOUNTING_ACCOUNTABLE, parsed.profile.powersMask)
        assertEquals(ownerRoleId, parsed.profile.ownerRole)
    }

    @Test
    fun placesQueryAndPlacesReplyCodecRoundTrip() {
        val txId = UUID.randomUUID()
        val outgoing = Messages.placesQuery(
            agentId = agentId,
            sessionId = sessionId,
            queryId = groupId,
            transactionId = txId,
            queryText = "",
            queryFlags = Messages.DFQ_GROUP_OWNED,
            category = -1,
            simName = "",
        )
        assertEquals(Msg.PlacesQuery, outgoing.id)
        assertTrue(outgoing.reliable)
        assertTrue(outgoing.zeroCoded)

        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(txId, r.uuid())
        assertEquals("", r.str1())
        assertEquals(0x10L, r.u32())
        assertEquals(0xFF, r.u8())
        assertEquals("", r.str1())

        val snapshotId = UUID.randomUUID()
        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(txId)
            .u8(2)
            .uuid(groupId)
            .str1("Emerald Plaza")
            .str1("Main guild showcase")
            .s32(3072)
            .s32(3072)
            .u8(1)
            .f32(256_128.5f)
            .f32(256_064.25f)
            .f32(24.0f)
            .str1("Caledon Oxbridge")
            .uuid(snapshotId)
            .f32(42.5f)
            .s32(0)
            // Sentinel row indicating more packets follow
            .uuid(Messages.NULL_UUID)
            .str1("")
            .str1("")
            .s32(0)
            .s32(0)
            .u8(0)
            .f32(0f)
            .f32(0f)
            .f32(0f)
            .str1("")
            .uuid(Messages.NULL_UUID)
            .f32(0f)
            .s32(0)
            .toByteArray()

        val parsed = Messages.parse(Msg.PlacesReply, replyBody) as Incoming.PlacesReply
        assertEquals(groupId, parsed.queryId)
        assertEquals(txId, parsed.transactionId)
        assertTrue(parsed.hasMore)
        assertEquals(1, parsed.parcels.size)
        val parcel = parsed.parcels.single()
        assertEquals(groupId, parcel.ownerId)
        assertEquals("Emerald Plaza", parcel.name)
        assertEquals("Main guild showcase", parcel.description)
        assertEquals(3072, parcel.actualArea)
        assertEquals("Caledon Oxbridge", parcel.simName)
        assertEquals(snapshotId, parcel.snapshotId)
        assertTrue(parcel.regionHandle != 0L)
        assertEquals(128.5f, parcel.localX, 0.01f)
        assertEquals(64.25f, parcel.localY, 0.01f)
        assertEquals(24.0f, parcel.localZ, 0.01f)
    }

    @Test
    fun setGroupContributionCodecRoundTrip() {
        val outgoing = Messages.setGroupContribution(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            contribution = 1024,
        )
        assertEquals(Msg.SetGroupContribution, outgoing.id)
        assertTrue(outgoing.reliable)
        assertFalse(outgoing.zeroCoded)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(1024, r.s32())
    }

    @Test
    fun groupAccountSummaryRequestAndReplyCodecRoundTrip() {
        val reqId = UUID.randomUUID()
        val outgoing = Messages.groupAccountSummaryRequest(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            requestId = reqId,
            intervalDays = 7,
            currentInterval = 1,
        )
        assertEquals(Msg.GroupAccountSummaryRequest, outgoing.id)
        assertTrue(outgoing.reliable)
        assertTrue(outgoing.zeroCoded)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(reqId, r.uuid())
        assertEquals(7, r.s32())
        assertEquals(1, r.s32())

        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(reqId)
            .s32(7)
            .s32(1)
            .str1("2026-12-08")
            .s32(12_450)
            .s32(3_200)
            .s32(850)
            .s32(10) // ObjectTaxCurrent
            .s32(5) // LightTaxCurrent
            .s32(90) // LandTaxCurrent
            .s32(15) // GroupTaxCurrent
            .s32(30) // ParcelDirFeeCurrent
            .s32(10) // ObjectTaxEstimate
            .s32(5) // LightTaxEstimate
            .s32(90) // LandTaxEstimate
            .s32(15) // GroupTaxEstimate
            .s32(30) // ParcelDirFeeEstimate
            .s32(40) // NonExemptMembers
            .str1("2026-12-07")
            .str1("2026-12-14")
            .toByteArray()

        val parsed = Messages.parse(Msg.GroupAccountSummaryReply, replyBody) as Incoming.GroupAccountSummaryReply
        val summary = parsed.summary
        assertEquals(groupId, summary.groupId)
        assertEquals(reqId, summary.requestId)
        assertEquals(7, summary.intervalDays)
        assertEquals(1, summary.currentInterval)
        assertEquals("2026-12-08", summary.startDate)
        assertEquals(12_450, summary.balance)
        assertEquals(3_200, summary.totalCredits)
        assertEquals(850, summary.totalDebits)
        assertEquals(120, summary.landAndDirectoryFeesCurrent)
        assertEquals(150, summary.totalEstimatedLiabilities)
        assertEquals(307, summary.projectedStipendPerMember)
        assertEquals("2026-12-07", summary.lastTaxDate)
        assertEquals("2026-12-14", summary.taxDate)
    }

    @Test
    fun groupAccountDetailsRequestAndReplyCodecRoundTrip() {
        val reqId = UUID.randomUUID()
        val outgoing = Messages.groupAccountDetailsRequest(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            requestId = reqId,
            intervalDays = 7,
            currentInterval = 0,
        )
        assertEquals(Msg.GroupAccountDetailsRequest, outgoing.id)
        assertTrue(outgoing.reliable)
        assertTrue(outgoing.zeroCoded)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(reqId, r.uuid())
        assertEquals(7, r.s32())
        assertEquals(0, r.s32())

        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(reqId)
            .s32(7)
            .s32(0)
            .str1("2026-12-08")
            .u8(2)
            .str1("Parcel Directory Fee")
            .s32(-30)
            .str1("Object Sale Share")
            .s32(1500)
            .toByteArray()

        val parsed = Messages.parse(Msg.GroupAccountDetailsReply, replyBody) as Incoming.GroupAccountDetailsReply
        assertEquals(groupId, parsed.details.groupId)
        assertEquals(reqId, parsed.details.requestId)
        assertEquals("2026-12-08", parsed.details.startDate)
        assertEquals(2, parsed.details.items.size)
        assertEquals("Parcel Directory Fee", parsed.details.items[0].description)
        assertEquals(-30, parsed.details.items[0].amount)
        assertEquals("Object Sale Share", parsed.details.items[1].description)
        assertEquals(1500, parsed.details.items[1].amount)
    }

    @Test
    fun groupAccountTransactionsRequestAndReplyCodecRoundTrip() {
        val reqId = UUID.randomUUID()
        val outgoing = Messages.groupAccountTransactionsRequest(
            agentId = agentId,
            sessionId = sessionId,
            groupId = groupId,
            requestId = reqId,
            intervalDays = 7,
            currentInterval = 2,
        )
        assertEquals(Msg.GroupAccountTransactionsRequest, outgoing.id)
        assertTrue(outgoing.reliable)
        assertTrue(outgoing.zeroCoded)
        val r = WireReader(outgoing.body)
        assertEquals(agentId, r.uuid())
        assertEquals(sessionId, r.uuid())
        assertEquals(groupId, r.uuid())
        assertEquals(reqId, r.uuid())
        assertEquals(7, r.s32())
        assertEquals(2, r.s32())

        val replyBody = WireWriter()
            .uuid(agentId)
            .uuid(groupId)
            .uuid(reqId)
            .s32(7)
            .s32(2)
            .str1("2026-11-24")
            .u8(1)
            .str1("2026-11-26 14:30")
            .str1("Alice Resident")
            .s32(5008)
            .str1("Guild Banner")
            .s32(250)
            .toByteArray()

        val parsed = Messages.parse(Msg.GroupAccountTransactionsReply, replyBody) as Incoming.GroupAccountTransactionsReply
        assertEquals(groupId, parsed.transactions.groupId)
        assertEquals(reqId, parsed.transactions.requestId)
        assertEquals("2026-11-24", parsed.transactions.startDate)
        assertEquals(1, parsed.transactions.items.size)
        val entry = parsed.transactions.items.single()
        assertEquals("2026-11-26 14:30", entry.time)
        assertEquals("Alice Resident", entry.user)
        assertEquals(5008, entry.type)
        assertEquals("Guild Banner", entry.item)
        assertEquals(250, entry.amount)
    }

    @Test
    fun controllerAssemblesMultiPacketParcelsAndIgnoresStaleTransactions() {
        val sent = mutableListOf<Outgoing>()
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> true },
            sendPacket = { sent += it },
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
        )

        val staleTx = controller.requestGroupParcels(groupId)
        val activeTx = controller.requestGroupParcels(groupId)
        assertEquals(2, sent.size)
        assertEquals(Msg.PlacesQuery, sent.last().id)

        // Stale reply must be ignored
        controller.onPlacesReply(
            Incoming.PlacesReply(
                queryId = groupId,
                transactionId = staleTx,
                parcels = listOf(GroupParcelInfo(ownerId = groupId, name = "Stale Parcel", actualArea = 512)),
                hasMore = false,
            ),
        )
        assertTrue(controller.groupParcels.value[groupId]!!.parcels.isEmpty())
        assertTrue(controller.groupParcels.value[groupId]!!.loading)

        // Multi-packet active reply chunk 1
        controller.onPlacesReply(
            Incoming.PlacesReply(
                queryId = groupId,
                transactionId = activeTx,
                parcels = listOf(
                    GroupParcelInfo(ownerId = groupId, name = "Emerald Plaza", actualArea = 3072, simName = "Caledon Oxbridge"),
                ),
                hasMore = true,
            ),
        )
        val midState = controller.groupParcels.value[groupId]!!
        assertEquals(1, midState.parcels.size)
        assertEquals(3072, midState.totalLandInUse)
        assertTrue(midState.loading)
        assertFalse(midState.complete)

        // Multi-packet active reply chunk 2 (final)
        controller.onPlacesReply(
            Incoming.PlacesReply(
                queryId = groupId,
                transactionId = activeTx,
                parcels = listOf(
                    GroupParcelInfo(ownerId = groupId, name = "Guild Workshop", actualArea = 1024, simName = "Babbage Palisade"),
                ),
                hasMore = false,
            ),
        )
        val finalState = controller.groupParcels.value[groupId]!!
        assertEquals(2, finalState.parcels.size)
        assertEquals(4096, finalState.totalLandInUse)
        assertFalse(finalState.loading)
        assertTrue(finalState.complete)
        assertTrue(finalState.hasReceivedReply)
    }

    @Test
    fun controllerSetGroupContributionValidatesAndRefreshesAgentData() {
        val sent = mutableListOf<Outgoing>()
        var agentDataRefreshCount = 0
        var profileRefreshCount = 0
        val errors = mutableListOf<String>()

        var connected = true
        val controller = GroupLandAccountingController(
            requireConnected = { check(connected) { "Not connected to Second Life" } },
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> false },
            sendPacket = { sent += it },
            requestAgentDataUpdate = { agentDataRefreshCount++ },
            requestGroupProfile = { profileRefreshCount++ },
            onSystemMessage = {},
            onErrorNotice = { errors += it },
        )

        assertEquals(GroupContributionResult.InvalidAmount, controller.setGroupContribution(groupId, -64))
        assertTrue(sent.isEmpty())
        assertEquals(0, agentDataRefreshCount)
        assertEquals(1, errors.size)

        connected = false
        assertEquals(GroupContributionResult.NotConnected, controller.setGroupContribution(groupId, 2048))
        assertTrue(sent.isEmpty())
        assertEquals(0, agentDataRefreshCount)
        assertEquals(0, profileRefreshCount)
        assertEquals(2, errors.size)

        connected = true
        assertEquals(GroupContributionResult.Submitted, controller.setGroupContribution(groupId, 2048))
        assertEquals(1, sent.size)
        assertEquals(Msg.SetGroupContribution, sent.single().id)
        assertEquals(1, agentDataRefreshCount)
        assertEquals(1, profileRefreshCount)
    }

    @Test
    fun controllerGatesAccountingRequestsBehindAccountablePower() {
        val sent = mutableListOf<Outgoing>()
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> false },
            sendPacket = { sent += it },
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
        )

        assertNull(controller.requestAccountSummary(groupId))
        assertNull(controller.requestAccountDetails(groupId))
        assertNull(controller.requestAccountTransactions(groupId))
        assertTrue("Unauthorized accounting requests must not send packets", sent.isEmpty())
    }

    @Test
    fun controllerCorrelatesAccountingRepliesByRequestIdAndMergesMultiPacketChunks() {
        val sent = mutableListOf<Outgoing>()
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, power -> power == GroupPowers.GP_ACCOUNTING_ACCOUNTABLE },
            sendPacket = { sent += it },
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
        )

        val summaryReq = controller.requestAccountSummary(groupId, intervalDays = 7, currentInterval = 0)
        assertNotNull(summaryReq)
        // Wrong request ID must be ignored
        controller.onGroupAccountSummaryReply(
            Incoming.GroupAccountSummaryReply(
                GroupAccountSummary(
                    groupId = groupId,
                    requestId = UUID.randomUUID(),
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "stale",
                    balance = 1,
                    totalCredits = 1,
                    totalDebits = 1,
                ),
            ),
        )
        assertNull(controller.groupAccounting.value[groupId]?.summary)

        controller.onGroupAccountSummaryReply(
            Incoming.GroupAccountSummaryReply(
                GroupAccountSummary(
                    groupId = groupId,
                    requestId = summaryReq!!,
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "2026-12-08",
                    balance = 12_450,
                    totalCredits = 3_200,
                    totalDebits = 850,
                ),
            ),
        )
        assertEquals(12_450, controller.groupAccounting.value[groupId]?.summary?.balance)
        assertFalse(controller.groupAccounting.value[groupId]!!.loadingSummary)

        val detailsReq = controller.requestAccountDetails(groupId, intervalDays = 7, currentInterval = 0)!!
        controller.onGroupAccountDetailsReply(
            Incoming.GroupAccountDetailsReply(
                GroupAccountDetails(
                    groupId = groupId,
                    requestId = detailsReq,
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "2026-12-08",
                    items = listOf(GroupAccountDetailEntry("Land Tax", -90)),
                ),
            ),
        )
        controller.onGroupAccountDetailsReply(
            Incoming.GroupAccountDetailsReply(
                GroupAccountDetails(
                    groupId = groupId,
                    requestId = detailsReq,
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "2026-12-08",
                    items = listOf(GroupAccountDetailEntry("Object Sales", 1200)),
                ),
            ),
        )
        assertEquals(2, controller.groupAccounting.value[groupId]?.details?.items?.size)

        val txReq = controller.requestAccountTransactions(groupId, intervalDays = 7, currentInterval = 0)!!
        controller.onGroupAccountTransactionsReply(
            Incoming.GroupAccountTransactionsReply(
                GroupAccountTransactions(
                    groupId = groupId,
                    requestId = txReq,
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "2026-12-08",
                    items = listOf(GroupAccountTransaction("10:00", "Alice", 5008, "Sword", 100)),
                ),
            ),
        )
        controller.onGroupAccountTransactionsReply(
            Incoming.GroupAccountTransactionsReply(
                GroupAccountTransactions(
                    groupId = groupId,
                    requestId = txReq,
                    intervalDays = 7,
                    currentInterval = 0,
                    startDate = "2026-12-08",
                    items = listOf(GroupAccountTransaction("11:00", "Bob", 5008, "Shield", 200)),
                ),
            ),
        )
        assertEquals(2, controller.groupAccounting.value[groupId]?.transactions?.items?.size)
    }

    @Test
    fun controllerRecoversCleanlyOnRequestTimeout() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = GroupLandAccountingController(
                requireConnected = {},
                agentId = { agentId },
                sessionId = { sessionId },
                hasGroupPower = { _, _ -> true },
                sendPacket = {},
                requestAgentDataUpdate = {},
                requestGroupProfile = {},
                onSystemMessage = {},
                onErrorNotice = {},
                scope = testScope,
                requestTimeoutMs = 25L,
            )

            val _ = controller.requestGroupParcels(groupId)
            val parcelAfterTimeout = controller.groupParcels.first { map ->
                val state = map[groupId]
                state != null && !state.loading
            }[groupId]!!
            assertEquals(GroupLandAccountingController.TIMEOUT_ERROR_MESSAGE, parcelAfterTimeout.error)

            val _ = controller.requestAccountSummary(groupId)
            val accountingAfterTimeout = controller.groupAccounting.first { map ->
                val state = map[groupId]
                state != null && !state.loadingSummary
            }[groupId]!!
            assertEquals(GroupLandAccountingController.TIMEOUT_ERROR_MESSAGE, accountingAfterTimeout.summaryError)
            assertNull(accountingAfterTimeout.detailsError)
            assertNull(accountingAfterTimeout.transactionsError)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun controllerChangingIntervalClearsAllThreeAccountingSnapshots() {
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> true },
            sendPacket = {},
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
        )

        fun populateAllSnapshots(intervalDays: Int, interval: Int) {
            val sumReq = controller.requestAccountSummary(groupId, intervalDays = intervalDays, currentInterval = interval)!!
            controller.onGroupAccountSummaryReply(
                Incoming.GroupAccountSummaryReply(
                    GroupAccountSummary(
                        groupId = groupId,
                        requestId = sumReq,
                        intervalDays = intervalDays,
                        currentInterval = interval,
                        startDate = "Week $interval",
                        balance = 5000,
                        totalCredits = 1000,
                        totalDebits = 200,
                    ),
                ),
            )
            val detReq = controller.requestAccountDetails(groupId, intervalDays = intervalDays, currentInterval = interval)!!
            controller.onGroupAccountDetailsReply(
                Incoming.GroupAccountDetailsReply(
                    GroupAccountDetails(
                        groupId = groupId,
                        requestId = detReq,
                        intervalDays = intervalDays,
                        currentInterval = interval,
                        startDate = "Week $interval",
                        items = listOf(GroupAccountDetailEntry("Land Tax", -50)),
                    ),
                ),
            )
            val txReq = controller.requestAccountTransactions(groupId, intervalDays = intervalDays, currentInterval = interval)!!
            controller.onGroupAccountTransactionsReply(
                Incoming.GroupAccountTransactionsReply(
                    GroupAccountTransactions(
                        groupId = groupId,
                        requestId = txReq,
                        intervalDays = intervalDays,
                        currentInterval = interval,
                        startDate = "Week $interval",
                        items = listOf(GroupAccountTransaction("10:00", "Alice", 5008, "Banner", 100)),
                    ),
                ),
            )
            val populated = controller.groupAccounting.value[groupId]!!
            assertNotNull(populated.summary)
            assertNotNull(populated.details)
            assertNotNull(populated.transactions)
        }

        // Changing currentInterval via requestAccountSummary clears all three snapshots
        populateAllSnapshots(intervalDays = 7, interval = 0)
        val _ = controller.requestAccountSummary(groupId, intervalDays = 7, currentInterval = 1)
        val afterSummaryPeriodChange = controller.groupAccounting.value[groupId]!!
        assertEquals(1, afterSummaryPeriodChange.currentInterval)
        assertNull(afterSummaryPeriodChange.summary)
        assertNull(afterSummaryPeriodChange.details)
        assertNull(afterSummaryPeriodChange.transactions)
        assertTrue(afterSummaryPeriodChange.loadingSummary)

        // Changing currentInterval via requestAccountDetails clears all three snapshots
        populateAllSnapshots(intervalDays = 7, interval = 1)
        val _ = controller.requestAccountDetails(groupId, intervalDays = 7, currentInterval = 2)
        val afterDetailsPeriodChange = controller.groupAccounting.value[groupId]!!
        assertEquals(2, afterDetailsPeriodChange.currentInterval)
        assertNull(afterDetailsPeriodChange.summary)
        assertNull(afterDetailsPeriodChange.details)
        assertNull(afterDetailsPeriodChange.transactions)
        assertTrue(afterDetailsPeriodChange.loadingDetails)

        // Changing currentInterval via requestAccountTransactions clears all three snapshots
        populateAllSnapshots(intervalDays = 7, interval = 2)
        val _ = controller.requestAccountTransactions(groupId, intervalDays = 7, currentInterval = 3)
        val afterTxPeriodChange = controller.groupAccounting.value[groupId]!!
        assertEquals(3, afterTxPeriodChange.currentInterval)
        assertNull(afterTxPeriodChange.summary)
        assertNull(afterTxPeriodChange.details)
        assertNull(afterTxPeriodChange.transactions)
        assertTrue(afterTxPeriodChange.loadingTransactions)

        // Changing intervalDays also clears all three snapshots
        populateAllSnapshots(intervalDays = 7, interval = 3)
        val _ = controller.requestAccountSummary(groupId, intervalDays = 14, currentInterval = 3)
        val afterIntervalDaysChange = controller.groupAccounting.value[groupId]!!
        assertEquals(14, afterIntervalDaysChange.intervalDays)
        assertNull(afterIntervalDaysChange.summary)
        assertNull(afterIntervalDaysChange.details)
        assertNull(afterIntervalDaysChange.transactions)
    }

    @Test
    fun controllerIsolatesPerSubTabTimeoutAndOfflineErrors() = runBlocking {
        val testScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val controller = GroupLandAccountingController(
                requireConnected = {},
                agentId = { agentId },
                sessionId = { sessionId },
                hasGroupPower = { _, _ -> true },
                sendPacket = {},
                requestAgentDataUpdate = {},
                requestGroupProfile = {},
                onSystemMessage = {},
                onErrorNotice = {},
                scope = testScope,
                requestTimeoutMs = 25L,
            )

            // Timeout on details must not affect planning or sales error slots
            val _ = controller.requestAccountDetails(groupId, intervalDays = 7, currentInterval = 0)
            val afterDetailsTimeout = controller.groupAccounting.first { map ->
                val state = map[groupId]
                state != null && !state.loadingDetails && state.detailsError != null
            }[groupId]!!
            assertEquals(GroupLandAccountingController.TIMEOUT_ERROR_MESSAGE, afterDetailsTimeout.detailsError)
            assertNull(afterDetailsTimeout.summaryError)
            assertNull(afterDetailsTimeout.transactionsError)

            // Offline error recorded on sales must not overwrite detailsError
            controller.recordAccountingError(
                groupId = groupId,
                subView = GroupAccountingSubView.SALES,
                message = "Not connected to simulator",
                currentInterval = 0,
            )
            val afterSalesOffline = controller.groupAccounting.value[groupId]!!
            assertEquals(GroupLandAccountingController.TIMEOUT_ERROR_MESSAGE, afterSalesOffline.detailsError)
            assertEquals("Not connected to simulator", afterSalesOffline.transactionsError)
            assertNull(afterSalesOffline.summaryError)

            // Successful summary request + reply for the same interval must not clear detailsError or transactionsError
            val sumReq = controller.requestAccountSummary(groupId, intervalDays = 7, currentInterval = 0)!!
            controller.onGroupAccountSummaryReply(
                Incoming.GroupAccountSummaryReply(
                    GroupAccountSummary(
                        groupId = groupId,
                        requestId = sumReq,
                        intervalDays = 7,
                        currentInterval = 0,
                        startDate = "2026-12-08",
                        balance = 2500,
                        totalCredits = 500,
                        totalDebits = 100,
                    ),
                ),
            )
            val afterSummaryReply = controller.groupAccounting.value[groupId]!!
            assertNotNull(afterSummaryReply.summary)
            assertNull(afterSummaryReply.summaryError)
            assertEquals(GroupLandAccountingController.TIMEOUT_ERROR_MESSAGE, afterSummaryReply.detailsError)
            assertEquals("Not connected to simulator", afterSummaryReply.transactionsError)

            // Offline error recorded on a different interval clears stale snapshots and isolates the error
            controller.recordAccountingError(
                groupId = groupId,
                subView = GroupAccountingSubView.PLANNING,
                message = "Offline for prior week",
                currentInterval = 1,
            )
            val afterOfflinePeriodChange = controller.groupAccounting.value[groupId]!!
            assertEquals(1, afterOfflinePeriodChange.currentInterval)
            assertNull(afterOfflinePeriodChange.summary)
            assertEquals("Offline for prior week", afterOfflinePeriodChange.summaryError)
            assertNull(afterOfflinePeriodChange.detailsError)
            assertNull(afterOfflinePeriodChange.transactionsError)
        } finally {
            testScope.cancel()
        }
    }

    @Test
    fun groupParcelsAndAccountingEnforceLruCapAndResizeInPlace() {
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> true },
            sendPacket = {},
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
            maxCachedGroups = 3,
        )

        val g1 = UUID.randomUUID()
        val g2 = UUID.randomUUID()
        val g3 = UUID.randomUUID()
        val g4 = UUID.randomUUID()

        for ((idx, gid) in listOf(g1, g2, g3, g4).withIndex()) {
            val tx = controller.requestGroupParcels(gid)
            controller.onPlacesReply(
                Incoming.PlacesReply(
                    queryId = gid,
                    transactionId = tx,
                    parcels = listOf(
                        GroupParcelInfo(
                            ownerId = gid,
                            name = "Parcel $idx",
                            description = "",
                            actualArea = 512,
                            billableArea = 512,
                            flags = 0,
                            globalX = 0f,
                            globalY = 0f,
                            globalZ = 0f,
                            simName = "Sim",
                            snapshotId = Messages.NULL_UUID,
                            dwell = 0f,
                            price = 0,
                        ),
                    ),
                    hasMore = false,
                ),
            )
            val req = controller.requestAccountSummary(gid)!!
            controller.onGroupAccountSummaryReply(
                Incoming.GroupAccountSummaryReply(
                    GroupAccountSummary(
                        groupId = gid,
                        requestId = req,
                        intervalDays = 7,
                        currentInterval = 0,
                        startDate = "2026-12-08",
                        balance = idx * 100,
                        totalCredits = 0,
                        totalDebits = 0,
                    ),
                ),
            )
        }

        // LRU cap of 3 evicts g1 while keeping g2, g3, g4.
        assertEquals(setOf(g2, g3, g4), controller.groupParcels.value.keys)
        assertEquals(setOf(g2, g3, g4), controller.groupAccounting.value.keys)

        // Shrinking capacity to 2 evicts oldest (g2) in place.
        controller.updateMaxCachedGroups(2)
        assertEquals(2, controller.currentMaxCachedGroups)
        assertEquals(setOf(g3, g4), controller.groupParcels.value.keys)
        assertEquals(setOf(g3, g4), controller.groupAccounting.value.keys)
    }

    @Test
    fun trimCachesHandlesAllMemoryTrimTiersWhilePreservingProtectedAndInFlightGroups() {
        val controller = GroupLandAccountingController(
            requireConnected = {},
            agentId = { agentId },
            sessionId = { sessionId },
            hasGroupPower = { _, _ -> true },
            sendPacket = {},
            requestAgentDataUpdate = {},
            requestGroupProfile = {},
            onSystemMessage = {},
            onErrorNotice = {},
            maxCachedGroups = 4,
        )

        val protectedGroup = UUID.randomUUID()
        val idleGroup1 = UUID.randomUUID()
        val idleGroup2 = UUID.randomUUID()
        val inFlightGroup = UUID.randomUUID()

        fun completeGroup(gid: UUID) {
            val tx = controller.requestGroupParcels(gid)
            controller.onPlacesReply(
                Incoming.PlacesReply(
                    queryId = gid,
                    transactionId = tx,
                    parcels = emptyList(),
                    hasMore = false,
                ),
            )
            val req = controller.requestAccountSummary(gid)!!
            controller.onGroupAccountSummaryReply(
                Incoming.GroupAccountSummaryReply(
                    GroupAccountSummary(
                        groupId = gid,
                        requestId = req,
                        intervalDays = 7,
                        currentInterval = 0,
                        startDate = "2026-12-08",
                        balance = 100,
                        totalCredits = 0,
                        totalDebits = 0,
                    ),
                ),
            )
        }

        completeGroup(protectedGroup)
        completeGroup(idleGroup1)
        completeGroup(idleGroup2)
        // Leave inFlightGroup loading without replying.
        val _ = controller.requestGroupParcels(inFlightGroup)
        val _ = controller.requestAccountSummary(inFlightGroup)

        assertEquals(4, controller.groupParcels.value.size)
        assertEquals(4, controller.groupAccounting.value.size)

        // 1. MODERATE halves capacity (4 / 2 = 2), evicting idleGroup1 & idleGroup2 while keeping protectedGroup & inFlightGroup.
        controller.trimCaches(MemoryTrimTier.MODERATE, protectedGroupIds = setOf(protectedGroup))
        assertEquals(setOf(protectedGroup, inFlightGroup), controller.groupParcels.value.keys)
        assertEquals(setOf(protectedGroup, inFlightGroup), controller.groupAccounting.value.keys)

        // Re-add one idle group so NORMAL has something to evict.
        completeGroup(idleGroup1)
        assertTrue(idleGroup1 in controller.groupParcels.value)
        assertTrue(idleGroup1 in controller.groupAccounting.value)

        // 2. NORMAL evicts unprotected idleGroup1 while keeping protectedGroup and inFlightGroup.
        controller.trimCaches(MemoryTrimTier.NORMAL, protectedGroupIds = setOf(protectedGroup))
        assertEquals(setOf(protectedGroup, inFlightGroup), controller.groupParcels.value.keys)
        assertEquals(setOf(protectedGroup, inFlightGroup), controller.groupAccounting.value.keys)

        // 3. AGGRESSIVE evicts protectedGroup too, keeping only actively in-flight inFlightGroup.
        controller.trimCaches(MemoryTrimTier.AGGRESSIVE, protectedGroupIds = setOf(protectedGroup))
        assertEquals(setOf(inFlightGroup), controller.groupParcels.value.keys)
        assertEquals(setOf(inFlightGroup), controller.groupAccounting.value.keys)
    }
}
