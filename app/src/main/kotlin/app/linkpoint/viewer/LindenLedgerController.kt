package app.linkpoint.viewer

import app.linkpoint.core.model.PaymentNotice
import app.linkpoint.viewer.data.LindenLedgerRecord
import app.linkpoint.viewer.data.LindenLedgerStore
import app.linkpoint.viewer.data.LindenSpendGuardrailConfig
import app.linkpoint.viewer.data.Prefs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.OutputStream
import java.time.ZoneId
import java.util.UUID

/**
 * Coordinates per-account L$ ledger hydration, in-place `SENT` -> `CONFIRMED` / `FAILED`
 * persistence, spend guardrail preferences, CSV export, and history clearing for [ViewerHost].
 */
class LindenLedgerController(
    private val store: LindenLedgerStore,
    private val loadGuardrails: (String) -> LindenSpendGuardrailConfig,
    private val saveGuardrails: (String, LindenSpendGuardrailConfig) -> Unit,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    constructor(
        store: LindenLedgerStore,
        prefs: Prefs,
        scope: CoroutineScope,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        store = store,
        loadGuardrails = prefs::loadLindenSpendGuardrails,
        saveGuardrails = prefs::saveLindenSpendGuardrails,
        scope = scope,
        ioDispatcher = ioDispatcher,
    )

    private val lock = Any()
    private var activeAccountKey: String = ""
    private var sessionRunId: String = UUID.randomUUID().toString()
    private val sessionNoticeToRecordKey = HashMap<Long, String>()
    private val lastPersistedByRecordKey = HashMap<String, LindenLedgerRecord>()
    private val hydratedRecords = LinkedHashMap<String, LindenLedgerRecord>()
    private val historicalDisplayIds = HashMap<String, Long>()
    private var nextHistoricalDisplayId = -1L
    private var currentSessionNotices: List<PaymentNotice> = emptyList()
    private var hydrationJob: Job? = null

    private val _ledgerEntries = MutableStateFlow<List<PaymentNotice>>(emptyList())
    val ledgerEntries: StateFlow<List<PaymentNotice>> = _ledgerEntries.asStateFlow()

    private val _currentSessionNoticeIds = MutableStateFlow<Set<Long>>(emptySet())
    val currentSessionNoticeIds: StateFlow<Set<Long>> = _currentSessionNoticeIds.asStateFlow()

    private val _spendGuardrails = MutableStateFlow(LindenSpendGuardrailConfig())
    val spendGuardrails: StateFlow<LindenSpendGuardrailConfig> = _spendGuardrails.asStateFlow()

    /**
     * Binds [accountKey] as the active ledger scope, immediately loading its spend guardrail
     * configuration and asynchronously hydrating its persisted transaction history.
     */
    fun bindAccount(accountKey: String) {
        val normalizedKey = accountKey.trim()
        val jobToLaunch: Job
        synchronized(lock) {
            val accountChanged = activeAccountKey != normalizedKey
            activeAccountKey = normalizedKey
            _spendGuardrails.value = loadGuardrails(normalizedKey)
            if (accountChanged) {
                sessionRunId = UUID.randomUUID().toString()
                sessionNoticeToRecordKey.clear()
                lastPersistedByRecordKey.clear()
                hydratedRecords.clear()
                historicalDisplayIds.clear()
                nextHistoricalDisplayId = -1L
                currentSessionNotices = emptyList()
                _currentSessionNoticeIds.value = emptySet()
                _ledgerEntries.value = emptyList()
            }
            hydrationJob?.cancel()
            jobToLaunch = scope.launch(ioDispatcher) {
                val loaded = store.loadAll(normalizedKey)
                synchronized(lock) {
                    if (activeAccountKey != normalizedKey) return@launch
                    for (record in loaded) {
                        hydratedRecords.putIfAbsent(record.recordKey, record)
                        lastPersistedByRecordKey.putIfAbsent(record.recordKey, record)
                    }
                    rebuildMergedStateLocked()
                }
            }
            hydrationJob = jobToLaunch
        }
    }

    /** Reloads per-account spend guardrail preferences (e.g. after settings backup restore/reset). */
    fun reloadGuardrails(accountKey: String) {
        val normalizedKey = accountKey.trim()
        synchronized(lock) {
            if (activeAccountKey == normalizedKey || activeAccountKey.isEmpty()) {
                _spendGuardrails.value = loadGuardrails(normalizedKey)
            }
        }
    }

    /** Updates and persists spend guardrail preferences for [accountKey]. */
    fun updateSpendGuardrails(
        accountKey: String,
        config: LindenSpendGuardrailConfig,
    ) {
        val normalizedKey = accountKey.trim()
        val clamped = config.clamped()
        saveGuardrails(normalizedKey, clamped)
        synchronized(lock) {
            if (activeAccountKey == normalizedKey || activeAccountKey.isEmpty()) {
                _spendGuardrails.value = clamped
            }
        }
    }

    /**
     * Reconciles the latest [sessionNotices] snapshot from `ViewerSession.paymentNotices`:
     * - When [sessionNotices] becomes empty (disconnect / session reset), retains hydrated history
     *   and rotates the session run ID so future sessions never collide with older notice IDs.
     * - When notices are added or updated (`SENT` -> `CONFIRMED` / `FAILED`), persists only
     *   changed records asynchronously in place without creating duplicates.
     */
    fun onSessionNoticesChanged(
        accountKey: String,
        sessionNotices: List<PaymentNotice>,
    ) {
        val normalizedKey = accountKey.trim()
        val toPersist: List<LindenLedgerRecord>
        synchronized(lock) {
            if (activeAccountKey != normalizedKey) {
                // Re-bind if caller transitioned accounts before bindAccount ran.
                activeAccountKey = normalizedKey
                _spendGuardrails.value = loadGuardrails(normalizedKey)
                sessionRunId = UUID.randomUUID().toString()
                sessionNoticeToRecordKey.clear()
                lastPersistedByRecordKey.clear()
                hydratedRecords.clear()
                historicalDisplayIds.clear()
                nextHistoricalDisplayId = -1L
            }
            if (sessionNotices.isEmpty()) {
                if (currentSessionNotices.isNotEmpty()) {
                    sessionRunId = UUID.randomUUID().toString()
                    sessionNoticeToRecordKey.clear()
                    currentSessionNotices = emptyList()
                    _currentSessionNoticeIds.value = emptySet()
                    rebuildMergedStateLocked()
                }
                return
            }

            currentSessionNotices = sessionNotices
            _currentSessionNoticeIds.value = sessionNotices.mapTo(HashSet(sessionNotices.size)) { it.id }

            val changed = ArrayList<LindenLedgerRecord>()
            for (notice in sessionNotices) {
                val recordKey = sessionNoticeToRecordKey.getOrPut(notice.id) {
                    "${sessionRunId}_${notice.id}"
                }
                val record = LindenLedgerRecord.fromPaymentNotice(recordKey, notice)
                hydratedRecords[recordKey] = record
                if (lastPersistedByRecordKey[recordKey] != record) {
                    lastPersistedByRecordKey[recordKey] = record
                    changed.add(record)
                }
            }
            toPersist = changed
            rebuildMergedStateLocked()
        }

        if (toPersist.isNotEmpty()) {
            val _ = scope.launch(ioDispatcher) {
                val _ = store.upsertAll(normalizedKey, toPersist)
            }
        }
    }

    /** Deletes persisted ledger history for [accountKey] and clears in-memory history for that account. */
    suspend fun clearHistory(accountKey: String) {
        val normalizedKey = accountKey.trim()
        withContext(ioDispatcher) {
            store.clear(normalizedKey)
        }
        synchronized(lock) {
            if (activeAccountKey == normalizedKey) {
                hydrationJob?.cancel()
                hydrationJob = null
                sessionRunId = UUID.randomUUID().toString()
                sessionNoticeToRecordKey.clear()
                lastPersistedByRecordKey.clear()
                hydratedRecords.clear()
                historicalDisplayIds.clear()
                nextHistoricalDisplayId = -1L
                currentSessionNotices = emptyList()
                _currentSessionNoticeIds.value = emptySet()
                _ledgerEntries.value = emptyList()
            }
        }
    }

    /** Purges all persisted ledger directories belonging to a deleted custom grid. */
    fun clearGrid(gridCacheKey: String) {
        store.clearGrid(gridCacheKey)
    }

    /** Exports [notices] to [output] as UTF-8 CSV off the UI thread. */
    suspend fun exportCsv(
        notices: List<PaymentNotice>,
        output: OutputStream,
        zoneId: ZoneId = ZoneId.systemDefault(),
    ): Int = withContext(ioDispatcher) {
        LindenLedgerStore.exportCsv(notices, output, zoneId)
    }

    private fun rebuildMergedStateLocked() {
        val activeKeys = HashSet<String>(sessionNoticeToRecordKey.values)
        val merged = ArrayList<PaymentNotice>(hydratedRecords.size)
        for (notice in currentSessionNotices) {
            merged.add(notice)
        }
        for ((recordKey, record) in hydratedRecords) {
            if (recordKey in activeKeys) continue
            val syntheticId = historicalDisplayIds.getOrPut(recordKey) {
                val assigned = nextHistoricalDisplayId
                nextHistoricalDisplayId -= 1L
                assigned
            }
            merged.add(record.toPaymentNotice(displayId = syntheticId))
        }
        merged.sortWith(
            compareByDescending<PaymentNotice> { it.timestampMs }.thenByDescending { it.id },
        )
        _ledgerEntries.value = merged
    }
}
