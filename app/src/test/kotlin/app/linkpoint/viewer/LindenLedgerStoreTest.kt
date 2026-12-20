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
    fun blankClearGridNeverPurgesDefaultGridHistory() {
        val root = tempFolder.newFolder("linden_ledger_blank_clear")
        val defaultAccount = canonicalAccount("default", 'd')
        val agniAccount = canonicalAccount("agni", 'e')
        val store = LindenLedgerStore(root)
        val record = LindenLedgerRecord(
            recordKey = "run_blank_1",
            direction = PaymentDirection.OUTGOING,
            status = PaymentStatus.CONFIRMED,
            targetId = null,
            targetName = "Vendor",
            isResident = false,
            amount = 10,
            timestampMs = 1_700_000_000_000L,
        )
        val _ = store.upsert(defaultAccount, record)
        val _ = store.upsert(agniAccount, record)

        // Blank names no grid; it must not resolve to the default
        // grid's directory and delete its accounts' history.
        store.clearGrid("")
        store.clearGrid("   ")
        assertEquals(1, store.loadAll(defaultAccount).size)
        assertEquals(1, store.loadAll(agniAccount).size)

        // Naming the default grid explicitly still purges only it.
        store.clearGrid("default")
        assertTrue(store.loadAll(defaultAccount).isEmpty())
        assertEquals(1, store.loadAll(agniAccount).size)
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

    @Test
    fun neutralizesSpreadsheetFormulaPrefixesInCsvExport() {
        val notices = listOf(
            PaymentNotice(
                id = 1L,
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = UUID.randomUUID(),
                targetName = "=1+1",
                isResident = false,
                ownerName = "+1+1",
                amount = 100,
                description = "-1+1",
                balanceAfter = 900,
                timestampMs = 1_700_000_000_000L,
            ),
            PaymentNotice(
                id = 2L,
                direction = PaymentDirection.INCOMING,
                status = PaymentStatus.RECEIVED,
                targetId = UUID.randomUUID(),
                targetName = "@SUM(1,1)",
                isResident = true,
                ownerName = "\t=1+1",
                amount = 200,
                description = "",
                simulatorMessage = "  =1+1 ",
                balanceAfter = 1100,
                timestampMs = 1_700_000_060_000L,
            ),
            PaymentNotice(
                id = 3L,
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = UUID.randomUUID(),
                targetName = "=1+1,promo",
                isResident = false,
                ownerName = "\tplain",
                amount = 50,
                description = "=HYPERLINK(\"https://example.com\",\"click\")",
                balanceAfter = 1050,
                timestampMs = 1_700_000_120_000L,
            ),
            PaymentNotice(
                id = 4L,
                direction = PaymentDirection.OUTGOING,
                status = PaymentStatus.CONFIRMED,
                targetId = null,
                targetName = "",
                isResident = false,
                ownerName = null,
                amount = 25,
                description = "",
                simulatorMessage = "\n=1+1",
                balanceAfter = 1025,
                timestampMs = 1_700_000_180_000L,
            ),
        )

        val out = ByteArrayOutputStream()
        val count = LindenLedgerStore.exportCsv(notices, out, zoneId = ZoneOffset.UTC)
        assertEquals(4, count)

        val lines = out.toString(Charsets.UTF_8.name()).trimEnd().lines()
        assertEquals(5, lines.size)
        assertEquals(LindenLedgerStore.CSV_HEADER, lines[0])

        // Raw RFC-4180 format checks: leading quote is applied inside CSV double quotes
        assertEquals(
            "2023-11-14 22:13:20,OUTGOING,CONFIRMED,'=1+1,'+1+1,100,900,'-1+1",
            lines[1],
        )
        assertEquals(
            "2023-11-14 22:14:20,INCOMING,RECEIVED,\"'@SUM(1,1)\",'\t=1+1,200,1100,'  =1+1 ",
            lines[2],
        )
        assertEquals(
            "2023-11-14 22:15:20,OUTGOING,CONFIRMED,\"'=1+1,promo\",'\tplain,50,1050,\"'=HYPERLINK(\"\"https://example.com\"\",\"\"click\"\")\"",
            lines[3],
        )
        assertEquals(
            "2023-11-14 22:16:20,OUTGOING,CONFIRMED,—,,25,1025,' =1+1",
            lines[4],
        )

        // Parse every data row as RFC-4180 CSV and verify no text cell triggers spreadsheet formula evaluation
        for (line in lines.drop(1)) {
            val cells = parseCsvLine(line)
            assertEquals("Expected 8 CSV columns per row", 8, cells.size)
            for (index in listOf(3, 4, 7)) {
                val cell = cells[index]
                val trimmed = cell.trimStart(' ', '\t')
                val isFormula = cell.startsWith('\t') ||
                    (trimmed.isNotEmpty() && trimmed[0] in charArrayOf('=', '+', '-', '@'))
                assertFalse("Unneutralized formula cell: $cell", isFormula)
            }
        }
    }

    private fun parseCsvLine(line: String): List<String> {
        val cells = mutableListOf<String>()
        val current = StringBuilder()
        var inQuotes = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < line.length && line[i + 1] == '"') {
                        current.append('"')
                        i += 2
                        continue
                    } else {
                        inQuotes = false
                    }
                } else {
                    current.append(ch)
                }
            } else {
                when (ch) {
                    ',' -> {
                        cells.add(current.toString())
                        current.setLength(0)
                    }

                    '"' -> inQuotes = true

                    else -> current.append(ch)
                }
            }
            i++
        }
        assertFalse("Unclosed quote in CSV line: $line", inQuotes)
        cells.add(current.toString())
        return cells
    }
}
