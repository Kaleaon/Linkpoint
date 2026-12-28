package app.linkpoint.core

import app.linkpoint.core.benchmark.BenchmarkReporter
import app.linkpoint.core.group.GroupAdminController
import app.linkpoint.core.model.GroupMember
import app.linkpoint.core.model.GroupRoleMemberPair
import app.linkpoint.core.net.EndpointPolicy
import app.linkpoint.core.net.Incoming
import app.linkpoint.core.net.Outgoing
import app.linkpoint.core.net.UrlConnectionHttp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.management.ManagementFactory
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/**
 * Wall-clock throughput and allocation microbenchmark for 10,000-member / 667-packet
 * group roster coalescing. Kept in `benchmarkTest` so default CI unit tests stay free
 * of tight `System.nanoTime()` latency assertions.
 */
class GroupRosterCoalescingBenchmarkTest {

    private val noopHttp = UrlConnectionHttp(EndpointPolicy.ALLOW_LOCAL)

    private fun member(index: Int, title: String = "Member", isOwner: Boolean = false): GroupMember = GroupMember(
        agentId = UUID(0x1000L, index.toLong()),
        contribution = 0,
        onlineStatus = "Online",
        agentPowers = 0L,
        title = title,
        isOwner = isOwner,
    )

    private fun newAdminController(
        scope: CoroutineScope,
        flushWindowMs: Long = 5_000L,
        maxMembersPerGroup: Int = DeviceTierDefaults.DEFAULT_GROUP_ROSTER_MAX_MEMBERS_PER_GROUP,
        sentPackets: MutableList<Outgoing> = mutableListOf(),
    ): GroupAdminController = GroupAdminController(
        http = noopHttp,
        endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
        banListCapUrl = { null },
        requireConnected = {},
        agentId = { UUID(0x9000L, 1L) },
        sessionId = { UUID(0x9000L, 2L) },
        sendPacket = { packet -> sentPackets.add(packet) },
        requestNames = {},
        requestGroupProfile = {},
        requestGroupRoles = {},
        requestAgentDataUpdate = {},
        onMembersBanned = { _, _ -> },
        onSystemMessage = {},
        onErrorNotice = {},
        scope = scope,
        roleMembersFlushWindowMs = flushWindowMs,
        maxMembersPerGroup = maxMembersPerGroup,
    )

    @Test
    fun benchmark10000Members667PacketsEliminatesQuadraticAllocationsAndThrottlesEmissions() = runBlocking<Unit> {
        val totalMembers = 10_000
        val packetSize = 15
        val groupId = UUID.randomUUID()
        val roleId = UUID.randomUUID()
        val reqMembersId = UUID.randomUUID()
        val reqRolesId = UUID.randomUUID()

        val allMembers = List(totalMembers) { i -> member(i + 1) }
        val memberPackets = allMembers.chunked(packetSize).map { chunk ->
            Incoming.GroupMembersReply(
                groupId = groupId,
                requestId = reqMembersId,
                totalMemberCount = totalMembers,
                members = chunk,
            )
        }
        val roleMemberPackets = allMembers.chunked(packetSize).map { chunk ->
            Incoming.GroupRoleMembersReply(
                groupId = groupId,
                requestId = reqRolesId,
                totalPairs = totalMembers,
                pairs = chunk.map { m -> GroupRoleMemberPair(roleId = roleId, memberId = m.agentId) },
            )
        }
        assertEquals(667, memberPackets.size)
        assertEquals(667, roleMemberPackets.size)

        val threadBean = ManagementFactory.getThreadMXBean() as? com.sun.management.ThreadMXBean

        data class BenchSample(
            val elapsedMs: Double,
            val allocatedBytes: Long,
            val memberEmissions: Int,
            val roleMemberEmissions: Int,
        )

        fun runSinglePass(): BenchSample {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val memberUpdates = AtomicInteger(0)
            val roleMemberUpdates = AtomicInteger(0)
            try {
                val session = ViewerSession(
                    http = noopHttp,
                    scope = scope,
                    groupRosterFlushWindowMs = OBJECT_METADATA_FLUSH_WINDOW_MS,
                    endpointPolicy = EndpointPolicy.ALLOW_LOCAL,
                ).apply {
                    tierDefaults = tierDefaults.copy(groupRosterMaxMembersPerGroup = totalMembers)
                }
                val controller = newAdminController(
                    scope = scope,
                    flushWindowMs = OBJECT_METADATA_FLUSH_WINDOW_MS,
                    maxMembersPerGroup = totalMembers,
                )

                val memberCollector = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    var first = true
                    session.groupMembers.collect {
                        if (first) {
                            first = false
                        } else {
                            memberUpdates.incrementAndGet()
                        }
                    }
                }
                val roleCollector = scope.launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
                    var first = true
                    controller.groupRoleMembers.collect {
                        if (first) {
                            first = false
                        } else {
                            roleMemberUpdates.incrementAndGet()
                        }
                    }
                }

                val allocBefore = threadBean?.getCurrentThreadAllocatedBytes() ?: 0L
                val startNs = System.nanoTime()

                for (packet in memberPackets) {
                    session.handleGroupMembersReply(packet)
                }
                for (packet in roleMemberPackets) {
                    controller.onGroupRoleMembersReply(packet)
                }

                val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
                val allocAfter = threadBean?.getCurrentThreadAllocatedBytes() ?: 0L

                memberCollector.cancel()
                roleCollector.cancel()

                val finalMembers = session.groupMembers.value[groupId]!!
                assertEquals(totalMembers, finalMembers.members.size)
                assertTrue(finalMembers.complete)
                assertEquals(totalMembers, controller.groupRoleMembers.value[groupId]?.size)

                return BenchSample(
                    elapsedMs = elapsedMs,
                    allocatedBytes = (allocAfter - allocBefore).coerceAtLeast(0L),
                    memberEmissions = memberUpdates.get(),
                    roleMemberEmissions = roleMemberUpdates.get(),
                )
            } finally {
                scope.cancel()
            }
        }

        // Warmup JIT
        repeat(3) { runSinglePass() }

        val samples = List(9) { runSinglePass() }
        val medianMs = samples.map { it.elapsedMs }.sorted()[samples.size / 2]
        val medianAllocMiB = samples.map { it.allocatedBytes }.sorted()[samples.size / 2] / (1024.0 * 1024.0)
        val maxMemberEmissions = samples.maxOf { it.memberEmissions }
        val maxRoleMemberEmissions = samples.maxOf { it.roleMemberEmissions }
        val maxCombinedEmissions = samples.maxOf { it.memberEmissions + it.roleMemberEmissions }

        BenchmarkReporter.recordSamples(
            suite = "GroupRosterCoalescingBenchmarkTest",
            metric = "coalesce_10k_members_latency",
            unit = "ms",
            samples = samples.map { it.elapsedMs },
        )
        if (threadBean != null && threadBean.isThreadAllocatedMemorySupported) {
            BenchmarkReporter.recordSamples(
                suite = "GroupRosterCoalescingBenchmarkTest",
                metric = "coalesce_10k_members_alloc",
                unit = "MiB",
                samples = samples.map { it.allocatedBytes / (1024.0 * 1024.0) },
            )
        }

        assertTrue(
            "Expected combined StateFlow emissions < 30 for 667+667 packets, was $maxCombinedEmissions " +
                "(members=$maxMemberEmissions, roleMembers=$maxRoleMemberEmissions)",
            maxCombinedEmissions < 30,
        )
        assertTrue(
            "Expected combined median time < 25.0 ms for 10,000 members, was %.3f ms".format(medianMs),
            medianMs < 25.0,
        )
        if (threadBean != null && threadBean.isThreadAllocatedMemorySupported) {
            assertTrue(
                "Expected combined allocations < 15.0 MiB for 10,000 members, was %.2f MiB".format(medianAllocMiB),
                medianAllocMiB < 15.0,
            )
        }
    }
}
