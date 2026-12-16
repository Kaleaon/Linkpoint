package app.linkpoint.viewer

import app.linkpoint.core.model.PaymentDirection
import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.core.model.PaymentStatus
import app.linkpoint.viewer.data.LindenLedgerRecord
import app.linkpoint.viewer.data.LindenLedgerStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.time.ZoneOffset
import java.util.UUID

class LindenLedgerStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun canonicalAccount(grid: String, hexChar: Char): String = "${grid}_${hexChar.toString().repeat(64)}"

    @Test
    fun persistsAcrossRestartAndIsolatesByGridAndAccount() {
        val root = tempFolder.newFolder("linden_ledger")
        val accountA = canonicalAccount("agni", 'a')
        val accountB = canonicalAccount("agni", 'b')
        val accountAOnOsgrid = canonicalAccount("osgrid", 'a')

        val store = LindenLedgerStore(root)
        val recA = LindenLedgerRecord(
            recordKey = "run1_1",
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = UUID.fromString("11111111-1111-1111-1111-111111111111"),
            targetName = "Vendor Alpha",
            isResident = false,
            ownerName = "Merchant One",
            amount = 250,
            description = "Mesh jacket",
            simulatorMessage = "You paid L$250",
            balanceAfter = 1750,
            timestampMs = 1_700_000_100_000L,
        )
        val recB = recA.copy(
            recordKey = "run2_1",
            targetName = "Alt Vendor",
            amount = 50,
            balanceAfter = 950,
            timestampMs = 1_700_000_200_000L,
        )
        val recOsgrid = recA.copy(
            recordKey = "run3_1",
            targetName = "OpenSim Tip Jar",
            amount = 10,
            balanceAfter = 490,
            timestampMs = 1_700_000_300_000L,
        )

        val _ = store.upsert(accountA, recA)
        val _ = store.upsert(accountB, recB)
        val _ = store.upsert(accountAOnOsgrid, recOsgrid)

        // Directories must be isolated by <grid>/<accountHash>
        assertNotEquals(store.dirForAccount(accountA), store.dirForAccount(accountB))
        assertNotEquals(store.dirForAccount(accountA), store.dirForAccount(accountAOnOsgrid))
        assertEquals("agni", store.dirForAccount(accountA).parentFile?.name)
        assertEquals("osgrid", store.dirForAccount(accountAOnOsgrid).parentFile?.name)

        // Simulate app restart with a fresh LindenLedgerStore instance
        val restartedStore = LindenLedgerStore(root)
        val loadedA = restartedStore.loadAll(accountA)
        val loadedB = restartedStore.loadAll(accountB)
        val loadedOs = restartedStore.loadAll(accountAOnOsgrid)

        assertEquals(listOf(recA), loadedA)
        assertEquals(listOf(recB), loadedB)
        assertEquals(listOf(recOsgrid), loadedOs)
    }

    @Test
    fun reconcilesSentToConfirmedAndFailedInPlaceWithoutDuplicates() {
        val root = tempFolder.newFolder("linden_ledger_reconcile")
        val account = canonicalAccount("agni", 'c')
        val store = LindenLedgerStore(root)

        val sent1 = LindenLedgerRecord(
            recordKey = "sess1_10",
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.SENT,
            targetId = UUID.randomUUID(),
            targetName = "Tip Jar",
            isResident = false,
            amount = 100,
            timestampMs = 1_700_001_000_000L,
        )
        val sent2 = LindenLedgerRecord(
            recordKey = "sess1_11",
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.SENT,
            targetId = UUID.randomUUID(),
            targetName = "Broken Vendor",
            isResident = false,
            amount = 500,
            timestampMs = 1_700_001_010_000L,
        )
        val _ = store.upsertAll(account, listOf(sent1, sent2))
        assertEquals(2, store.loadAll(account).size)

        // Reconcile sent1 -> CONFIRMED and sent2 -> FAILED
        val confirmed1 = sent1.copy(
            status = PaymentStatus.CONFIRMED,
            balanceAfter = 900,
            simulatorMessage = "Paid L$100",
        )
        val failed2 = sent2.copy(
            status = PaymentStatus.FAILED,
            balanceAfter = 900,
            simulatorMessage = "Insufficient funds",
        )
        val _ = store.upsert(account, confirmed1)
        val _ = store.upsert(account, failed2)

        val all = store.loadAll(account)
        assertEquals("Reconciliation must update in place without duplicates", 2, all.size)
        val byKey = all.associateBy { it.recordKey }
        assertEquals(PaymentStatus.CONFIRMED, byKey["sess1_10"]?.status)
        assertEquals(900, byKey["sess1_10"]?.balanceAfter)
        assertEquals(PaymentStatus.FAILED, byKey["sess1_11"]?.status)
        assertEquals("Insufficient funds", byKey["sess1_11"]?.simulatorMessage)
    }

    @Test
    fun boundsRetentionAndClearsOnlyTargetAccountOrGrid() {
        val root = tempFolder.newFolder("linden_ledger_prune")
        val accountA = canonicalAccount("agni", '1')
        val accountB = canonicalAccount("agni", '2')
        val store = LindenLedgerStore(root, maxRecords = 3)

        val batch = (1..5).map { idx ->
            LindenLedgerRecord(
                recordKey = "run_$idx",
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = null,
                targetName = "Vendor $idx",
                isResident = false,
                amount = idx * 10,
                timestampMs = 1_700_000_000_000L + idx * 1_000L,
            )
        }
        val _ = store.upsertAll(accountA, batch)
        val _ = store.upsert(accountB, batch.first())

        val keptA = store.loadAll(accountA)
        assertEquals(3, keptA.size)
        assertEquals(listOf("run_5", "run_4", "run_3"), keptA.map { it.recordKey })

        // Clearing accountA must not affect accountB
        store.clear(accountA)
        assertTrue(store.loadAll(accountA).isEmpty())
        assertEquals(1, store.loadAll(accountB).size)

        // Clearing grid purges accountB as well
        store.clearGrid("agni")
        assertTrue(store.loadAll(accountB).isEmpty())
    }

    @Test
    fun exportsValidUtf8CsvWithExpectedColumnsAndEscaping() {
        val notices = listOf(
            PaymentNotice(
                id = 1L,
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = UUID.randomUUID(),
                targetName = "Bob, \"The Builder\"",
                isResident = false,
                ownerName = "Owner Co.",
                amount = 350,
                description = "Line 1\nLine 2, special \"quote\"",
                balanceAfter = 1650,
                timestampMs = 1_700_000_000_000L, // 2023-11-14 22:13:20 UTC
            ),
            PaymentNotice(
                id = 2L,
                direction = PaymentDirection.INCOMING,
                status = PaymentStatus.RECEIVED,
                targetId = UUID.randomUUID(),
                targetName = "Alice Resident",
                isResident = true,
                ownerName = null,
                amount = 100,
                description = "",
                simulatorMessage = "Alice Resident paid you L$100",
                balanceAfter = 1750,
                timestampMs = 1_700_000_060_000L,
            ),
        )

        val out = ByteArrayOutputStream()
        val count = LindenLedgerStore.exportCsv(notices, out, zoneId = ZoneOffset.UTC)
        assertEquals(2, count)

        val csv = out.toString(Charsets.UTF_8.name())
        val lines = csv.trimEnd().lines()
        assertEquals(3, lines.size)
        assertEquals(LindenLedgerStore.CSV_HEADER, lines[0])
        assertTrue(lines[1].startsWith("2023-11-14 22:13:20,OUTGOING,CONFIRMED,\"Bob, \"\"The Builder\"\"\",Owner Co.,350,1650,"))
        assertTrue(lines[1].contains("\"Line 1 Line 2, special \"\"quote\"\"\""))
        assertEquals(
            "2023-11-14 22:14:20,INCOMING,RECEIVED,Alice Resident,,100,1750,Alice Resident paid you L$100",
            lines[2],
        )
        assertFalse(csv.contains("password", ignoreCase = true))
    }
}
