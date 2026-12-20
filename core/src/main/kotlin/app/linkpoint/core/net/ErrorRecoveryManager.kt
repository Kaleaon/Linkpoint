package app.linkpoint.core.net

import app.linkpoint.core.diagnostics.BugReportSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.util.UUID

data class TelemetryEntry(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: String = Instant.now().toString(),
    val category: String,
    val code: String,
    val message: String,
    val details: Map<String, String>? = null,
)

/**
 * Pure-JVM typed failure code for [DiagnosticError], mapped exhaustively to localized Android
 * string resources in `:app` while [DiagnosticError.debugMessage] retains raw English for logs.
 */
sealed interface RecoveryErrorCode {
    data class RetriesExhausted(val maxRetries: Int) : RecoveryErrorCode
    data class Custom(val code: String, val maxRetries: Int) : RecoveryErrorCode
}

data class DiagnosticError(
    val code: String,
    val category: String,
    val message: String,
    val attempts: Int,
    val timestamp: String = Instant.now().toString(),
    val details: Map<String, String>? = null,
    val maxRetries: Int = 3,
    val errorCode: RecoveryErrorCode = RecoveryErrorCode.RetriesExhausted(maxRetries),
) {
    /** Raw English diagnostic message preserved for telemetry logs and bug reports. */
    val debugMessage: String get() = message
}

enum class RetryTaskState {
    PENDING,
    RUNNING,
    PAUSED_OFFLINE,
}

data class RetryTask(
    val id: String = UUID.randomUUID().toString(),
    val category: String,
    val code: String,
    val description: String,
    val maxRetries: Int = 3,
    var attempts: Int = 0,
    val reportErrorOnFailure: Boolean = true,
    var state: RetryTaskState = RetryTaskState.PENDING,
    val action: suspend () -> Unit,
)

class ErrorRecoveryManager(
    val networkMonitor: NetworkMonitor,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default),
) {
    private val _isRetrying = MutableStateFlow(false)
    val isRetrying: StateFlow<Boolean> = _isRetrying.asStateFlow()

    private val _activeError = MutableStateFlow<DiagnosticError?>(null)
    val activeError: StateFlow<DiagnosticError?> = _activeError.asStateFlow()

    private val _telemetryLogs = MutableStateFlow<List<TelemetryEntry>>(emptyList())
    val telemetryLogs: StateFlow<List<TelemetryEntry>> = _telemetryLogs.asStateFlow()

    private val retryQueue = mutableListOf<RetryTask>()

    companion object {
        private val SENSITIVE_KEYS = setOf(
            "password", "passwd", "pwd", "pass", "passphrase", "token", "mfatoken", "mfahash", "auth",
            "authorization", "bearer", "cookie", "setcookie", "secret", "credential", "credentials",
            "channelcredentials", "email", "ssn", "seedcapability", "capability", "capurl",
            "sessionid", "viewersession", "circuitcode", "apikey", "accesskey", "privatekey",
            "signingkey", "id0",
        )

        private fun normalizeKey(key: String): String = key.lowercase().filterNot { it == '_' || it == '-' || it == '.' }

        fun isNonRetryable(throwable: Throwable): Boolean = generateSequence<Throwable>(throwable) { it.cause }.any { cause ->
            cause is PermanentFailureException || (cause is HttpStatusException && cause.isPermanentClientError)
        }

        fun sanitizeMap(data: Map<String, Any?>?): Map<String, String> {
            if (data == null) return emptyMap()
            val sanitized = mutableMapOf<String, String>()
            for ((key, value) in data) {
                val normalizedKey = normalizeKey(key)
                if (SENSITIVE_KEYS.contains(normalizedKey) ||
                    normalizedKey.contains("pass") ||
                    normalizedKey.contains("token") ||
                    normalizedKey.contains("secret") ||
                    normalizedKey.contains("session") ||
                    normalizedKey.contains("credential") ||
                    normalizedKey.contains("capability") ||
                    normalizedKey.contains("capurl") ||
                    normalizedKey.contains("seedcap") ||
                    normalizedKey.contains("mfahash") ||
                    normalizedKey.contains("circuitcode")
                ) {
                    sanitized[key] = "[REDACTED]"
                } else {
                    sanitized[key] = value?.toString()?.let { BugReportSanitizer.sanitize(it) } ?: "null"
                }
            }
            return sanitized
        }
    }

    private val _isOnline = MutableStateFlow(networkMonitor.isOnline.value)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    init {
        scope.launch {
            networkMonitor.isOnline.collect { online ->
                setOnlineStatus(online)
            }
        }
    }

    suspend fun setOnlineStatus(online: Boolean) {
        val previousOnline = _isOnline.value
        if (previousOnline == online && _telemetryLogs.value.isNotEmpty()) return

        _isOnline.value = online
        if (!previousOnline && online) {
            logTelemetry("network", "NET_RESTORED", "Network connectivity restored")
            processRetryQueue()
        } else if (previousOnline && !online) {
            logTelemetry("network", "NET_DISCONNECTED", "Network connectivity lost")
        }
    }

    fun logTelemetry(category: String, code: String, message: String, details: Map<String, Any?>? = null): TelemetryEntry {
        val entry = TelemetryEntry(
            category = category,
            code = code,
            message = BugReportSanitizer.sanitize(message),
            details = sanitizeMap(details),
        )
        val current = _telemetryLogs.value.toMutableList()
        current.add(0, entry)
        if (current.size > 100) current.removeAt(current.size - 1)
        _telemetryLogs.value = current
        return entry
    }

    suspend fun enqueueRetry(
        category: String,
        code: String,
        description: String,
        maxRetries: Int = 3,
        reportErrorOnFailure: Boolean = true,
        action: suspend () -> Unit,
    ) {
        val cappedMax = minOf(maxRetries, 3)
        val task = RetryTask(
            category = category,
            code = code,
            description = description,
            maxRetries = cappedMax,
            reportErrorOnFailure = reportErrorOnFailure,
            action = action,
        )

        synchronized(retryQueue) {
            retryQueue.add(task)
        }

        logTelemetry(category, code, "Queued task: $description")
        executeTask(task)
    }

    fun enqueueRetryAsync(
        category: String,
        code: String,
        description: String,
        maxRetries: Int = 3,
        reportErrorOnFailure: Boolean = true,
        action: suspend () -> Unit,
    ) {
        scope.launch {
            enqueueRetry(category, code, description, maxRetries, reportErrorOnFailure, action)
        }
    }

    private fun updateRetryingState() {
        _isRetrying.value = synchronized(retryQueue) {
            retryQueue.any { it.state == RetryTaskState.RUNNING }
        }
    }

    private fun pauseTaskIfOffline(task: RetryTask): Boolean {
        val paused = synchronized(retryQueue) {
            if (!_isOnline.value) {
                if (task in retryQueue) {
                    task.state = RetryTaskState.PAUSED_OFFLINE
                }
                true
            } else {
                false
            }
        }
        if (paused) {
            updateRetryingState()
        }
        return paused
    }

    private suspend fun executeTask(task: RetryTask) {
        var pausedOfflineAtEntry = false
        val claimed = synchronized(retryQueue) {
            if (task !in retryQueue || task.state == RetryTaskState.RUNNING) {
                false
            } else if (!_isOnline.value) {
                task.state = RetryTaskState.PAUSED_OFFLINE
                pausedOfflineAtEntry = true
                false
            } else {
                task.state = RetryTaskState.RUNNING
                true
            }
        }
        if (!claimed) {
            if (pausedOfflineAtEntry) {
                updateRetryingState()
                logTelemetry(task.category, "NET_OFFLINE", "Cannot execute ${task.description}: offline")
            }
            return
        }

        updateRetryingState()

        while (task.attempts < task.maxRetries) {
            if (pauseTaskIfOffline(task)) {
                logTelemetry(task.category, "NET_OFFLINE", "Paused ${task.description}: offline")
                return
            }

            task.attempts++
            val backoffMs = minOf(1000L * (1 shl (task.attempts - 1)), 4000L)

            logTelemetry(
                task.category,
                "${task.code}_ATTEMPT",
                "Executing ${task.description} (attempt ${task.attempts}/${task.maxRetries})",
                mapOf("attempt" to task.attempts, "backoffMs" to backoffMs),
            )

            try {
                task.action()
                synchronized(retryQueue) { retryQueue.remove(task) }
                updateRetryingState()
                logTelemetry(task.category, "${task.code}_SUCCESS", "Task ${task.description} succeeded")

                if (_activeError.value?.code == task.code) {
                    _activeError.value = null
                }
                return
            } catch (e: kotlinx.coroutines.CancellationException) {
                synchronized(retryQueue) { retryQueue.remove(task) }
                updateRetryingState()
                throw e
            } catch (e: Exception) {
                if (isNonRetryable(e)) {
                    // Retrying the identical request cannot succeed (e.g. a capability
                    // URL the simulator has deleted or a permanent HTTP 4xx response).
                    // Stop at once and do not raise the active error: that path files a
                    // bug report, and a known grid condition is not a client crash.
                    synchronized(retryQueue) { retryQueue.remove(task) }
                    updateRetryingState()
                    logTelemetry(
                        task.category,
                        "${task.code}_GONE",
                        "${task.description} cannot succeed by retrying: ${e.message}",
                        mapOf("error" to (e.message ?: e::class.java.simpleName)),
                    )
                    return
                }

                logTelemetry(
                    task.category,
                    "${task.code}_FAILURE",
                    "Attempt ${task.attempts} failed for ${task.description}: ${e.message}",
                    mapOf("error" to (e.message ?: e::class.java.simpleName)),
                )

                if (task.attempts < task.maxRetries) {
                    delay(backoffMs)
                    if (pauseTaskIfOffline(task)) {
                        logTelemetry(task.category, "NET_OFFLINE", "Paused ${task.description} after backoff: offline")
                        return
                    }
                }
            }
        }

        synchronized(retryQueue) { retryQueue.remove(task) }
        updateRetryingState()

        if (task.reportErrorOnFailure) {
            val error = DiagnosticError(
                code = task.code,
                category = task.category,
                message = "Operation failed after ${task.maxRetries} retries",
                attempts = task.attempts,
                details = sanitizeMap(mapOf("description" to task.description)),
                maxRetries = task.maxRetries,
                errorCode = RecoveryErrorCode.RetriesExhausted(task.maxRetries),
            )
            _activeError.value = error
        }
        logTelemetry(task.category, "${task.code}_EXHAUSTED", "Max retries reached for ${task.description}")
    }

    suspend fun processRetryQueue() {
        if (!_isOnline.value) return
        val tasks = synchronized(retryQueue) {
            retryQueue.filter { it.state != RetryTaskState.RUNNING && it.attempts < it.maxRetries }
        }
        if (tasks.isEmpty()) return

        for (task in tasks) {
            if (!_isOnline.value) break
            executeTask(task)
        }
    }

    fun clearActiveError() {
        _activeError.value = null
    }

    fun clearTelemetry() {
        _telemetryLogs.value = emptyList()
    }
}
