package app.linkpoint.viewer.ui

import androidx.compose.ui.semantics.LiveRegionMode
import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.ScreenSubViewRegistry
import app.linkpoint.viewer.ui.components.StateBlockKind
import app.linkpoint.viewer.ui.components.StatePrimitivesDefaults
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

class SharedStateAndParityTest {
    @Test
    fun `StatePrimitivesDefaults clamps progress and maps live region semantics`() {
        assertNull(StatePrimitivesDefaults.clampProgress(null))
        assertEquals(0f, StatePrimitivesDefaults.clampProgress(-0.5f))
        assertEquals(0.42f, StatePrimitivesDefaults.clampProgress(0.42f))
        assertEquals(1f, StatePrimitivesDefaults.clampProgress(1.75f))

        assertEquals(LiveRegionMode.Assertive, StatePrimitivesDefaults.liveRegionMode(StateBlockKind.ERROR))
        assertEquals(LiveRegionMode.Polite, StatePrimitivesDefaults.liveRegionMode(StateBlockKind.EMPTY))
        assertEquals(LiveRegionMode.Polite, StatePrimitivesDefaults.liveRegionMode(StateBlockKind.LOADING))
        assertEquals(LiveRegionMode.Polite, StatePrimitivesDefaults.liveRegionMode(StateBlockKind.OFFLINE))
        assertEquals(LiveRegionMode.Polite, StatePrimitivesDefaults.liveRegionMode(StateBlockKind.STALE))
    }

    @Test
    fun `TransactionsLogic filters subviews, computes totals, and formats receipts`() {
        val notices = listOf(
            PaymentNotice(
                id = 1L,
                direction = PaymentDirection.OUTGOING,
                targetId = UUID.randomUUID(),
                targetName = "Alice Resident",
                isResident = true,
                amount = 150,
                status = PaymentStatus.CONFIRMED,
                timestampMs = 1_700_000_000_000L,
                description = "Mesh outfit",
                balanceAfter = 850,
            ),
            PaymentNotice(
                id = 2L,
                direction = PaymentDirection.INCOMING,
                targetId = UUID.randomUUID(),
                targetName = "Bob Builder",
                isResident = true,
                amount = 400,
                status = PaymentStatus.RECEIVED,
                timestampMs = 1_700_000_100_000L,
                description = "Tip jar",
                balanceAfter = 1250,
            ),
            PaymentNotice(
                id = 3L,
                direction = PaymentDirection.OUTGOING,
                targetId = UUID.randomUUID(),
                targetName = "Failed Vendor",
                isResident = false,
                amount = 999,
                status = PaymentStatus.FAILED,
                timestampMs = 1_700_000_200_000L,
                simulatorMessage = "Insufficient funds",
            ),
        )

        val totals = TransactionsLogic.computeTotals(notices)
        assertEquals(400, totals.inflow)
        assertEquals(150, totals.outflow)

        assertEquals(3, TransactionsLogic.filterNotices(notices, "all", "").size)
        assertEquals(2, TransactionsLogic.filterNotices(notices, "payments", "").size)
        assertEquals(1, TransactionsLogic.filterNotices(notices, "receipts", "").size)
        assertEquals(listOf(2L), TransactionsLogic.filterNotices(notices, "all", "tip jar").map { it.id })

        val receipt = TransactionsLogic.formatReceiptText(notices.first())
        assertTrue(receipt.contains("Transaction ID: 1"))
        assertTrue(receipt.contains("Alice Resident"))
        assertTrue(receipt.contains("-L$ 150"))
        assertTrue(receipt.contains("Balance After: L$ 850"))
    }

    @Test
    fun `canonical CSUB registry and resolveSubViewKey support Transactions, Cache, Notices, and Profile`() {
        val txSubs = ScreenSubViewRegistry.CSUB[ScreenSubViewRegistry.SCREEN_TRANSACTIONS].orEmpty().map { it.id }
        assertEquals(listOf("all", "payments", "receipts"), txSubs)

        assertEquals(ScreenSubViewRegistry.SCREEN_CACHE, resolveSubViewKey(NavDestination.MORE, "CACHE", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_NOTICES, resolveSubViewKey(NavDestination.MORE, "NOTICES", null))
        assertEquals(ScreenSubViewRegistry.SCREEN_PROFILE, resolveSubViewKey(NavDestination.MORE, "PROFILE", null))
    }

    @Test
    fun `UI sources contain zero bare Empty helpers and zero raw LinearProgressIndicator calls`() {
        val uiDir = listOf(
            File("src/main/kotlin/app/linkpoint/viewer/ui"),
            File("app/src/main/kotlin/app/linkpoint/viewer/ui"),
        ).first { it.isDirectory }

        val bareEmptyHits = mutableListOf<String>()
        val rawLinearProgressHits = mutableListOf<String>()
        val emptyRegex = Regex("""(?<![A-Za-z0-9_.])Empty\s*\(""")

        uiDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .forEach { file ->
                file.readLines().forEachIndexed { idx, line ->
                    val trimmed = line.trim()
                    if (trimmed.startsWith("//") || trimmed.startsWith("*")) return@forEachIndexed
                    if (emptyRegex.containsMatchIn(line) && !trimmed.startsWith("data class Empty(")) {
                        bareEmptyHits += "${file.name}:${idx + 1}: $trimmed"
                    }
                    if (line.contains("LinearProgressIndicator(")) {
                        rawLinearProgressHits += "${file.name}:${idx + 1}: $trimmed"
                    }
                }
            }

        assertTrue(
            "Found bare Empty() call(s) that should use LinkpointStateBlock:\n${bareEmptyHits.joinToString("\n")}",
            bareEmptyHits.isEmpty(),
        )
        assertTrue(
            "Found raw LinearProgressIndicator() call(s) that should use Skeleton* or ThemedLinearTrack:\n${rawLinearProgressHits.joinToString("\n")}",
            rawLinearProgressHits.isEmpty(),
        )
    }
}
