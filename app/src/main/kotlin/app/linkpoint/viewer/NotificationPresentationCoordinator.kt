package app.linkpoint.viewer

import app.linkpoint.core.model.NotificationKind
import app.linkpoint.core.model.NotificationRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Coordinates live on-screen presentation of incoming simulator alerts and scripted `LoadURL` links.
 *
 * - Non-modal `SIMULATOR_ALERT` records (`modal = false`) are shown as floating toasts capped at
 *   [MAX_VISIBLE_TOASTS] simultaneous cards, coalescing identical messages within
 *   [COALESCE_WINDOW_MS], and auto-dismissing after [TOAST_AUTO_DISMISS_MS].
 * - Modal `SIMULATOR_ALERT` records (`modal = true`) are queued into [pendingModalAlerts] and
 *   surfaced via [activeModalAlert], even when Do Not Disturb is enabled (silently under DND).
 * - Live `WEB_LINK` records are queued FIFO and auto-opened via [pendingWebLinkModal] when Do Not
 *   Disturb is off.
 * - [activeModalAlert] and [pendingWebLinkModal] are strictly mutually exclusive so only one modal
 *   dialog displays at a time; dismissing one automatically promotes the next queued modal.
 */
class NotificationPresentationCoordinator(
    private val scope: CoroutineScope,
    private val isDoNotDisturb: () -> Boolean,
    private val onPlayAlertSound: (NotificationRecord) -> Unit,
    private val onMarkNotificationRead: (String) -> Unit,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val toastAutoDismissMs: Long = TOAST_AUTO_DISMISS_MS,
    private val isPrivacyShieldActive: () -> Boolean = { false },
    private val redactToast: (NotificationRecord) -> NotificationRecord = {
        PrivacyShieldPolicy.redactNotificationToast(it)
    },
) {
    private val lock = Any()

    private val _activeAlertToasts = MutableStateFlow<List<NotificationRecord>>(emptyList())
    val activeAlertToasts: StateFlow<List<NotificationRecord>> = _activeAlertToasts.asStateFlow()

    private val _pendingModalAlerts = MutableStateFlow<List<NotificationRecord>>(emptyList())
    val pendingModalAlerts: StateFlow<List<NotificationRecord>> = _pendingModalAlerts.asStateFlow()

    private val _activeModalAlert = MutableStateFlow<NotificationRecord?>(null)
    val activeModalAlert: StateFlow<NotificationRecord?> = _activeModalAlert.asStateFlow()

    private val _pendingWebLinkModal = MutableStateFlow<NotificationRecord?>(null)
    val pendingWebLinkModal: StateFlow<NotificationRecord?> = _pendingWebLinkModal.asStateFlow()

    private val modalAlertQueue = ArrayDeque<NotificationRecord>()
    private val webLinkQueue = ArrayDeque<NotificationRecord>()
    private val toastJobs = HashMap<String, Job>()
    private val coalescedToastIds = HashMap<String, MutableList<String>>()
    private val lastToastAtByKey = HashMap<String, Long>()
    private val toastKeyById = HashMap<String, String>()

    fun onLiveNotification(record: NotificationRecord) {
        when (record.kind) {
            NotificationKind.SIMULATOR_ALERT -> {
                if (record.modal) {
                    enqueueModalAlert(record)
                } else {
                    enqueueAlertToast(record)
                }
            }

            NotificationKind.GROUP_NOTICE,
            NotificationKind.FRIEND_PRESENCE,
            -> enqueueAlertToast(record)

            NotificationKind.WEB_LINK -> enqueueWebLink(record)

            else -> Unit
        }
    }

    /**
     * Enqueues a non-modal floating toast for a live radar presence alert without triggering
     * [onPlayAlertSound] (radar chime playback is routed independently via [ForegroundAlertRouter]).
     */
    fun enqueueRadarAlertToast(record: NotificationRecord) {
        enqueueAlertToast(record, playSound = false)
    }

    private fun enqueueModalAlert(record: NotificationRecord) {
        val shouldPlaySound = synchronized(lock) {
            if (modalAlertQueue.any { it.id == record.id } || _activeModalAlert.value?.id == record.id) {
                return
            }
            modalAlertQueue.addLast(record)
            syncModalStateLocked()
            !isDoNotDisturb()
        }
        if (shouldPlaySound) {
            onPlayAlertSound(record)
        }
    }

    private fun enqueueWebLink(record: NotificationRecord) {
        if (isDoNotDisturb()) return
        val shouldPlaySound = synchronized(lock) {
            if (isDoNotDisturb()) return
            if (_pendingWebLinkModal.value?.id == record.id || webLinkQueue.any { it.id == record.id }) {
                return
            }
            webLinkQueue.addLast(record)
            syncModalStateLocked()
            true
        }
        if (shouldPlaySound) {
            onPlayAlertSound(record)
        }
    }

    private fun enqueueAlertToast(record: NotificationRecord, playSound: Boolean = true) {
        if (isDoNotDisturb()) return
        val privacyActive = isPrivacyShieldActive()
        val key = coalesceKey(record)
        val shouldPlaySound = synchronized(lock) {
            if (isDoNotDisturb()) return
            val now = clockMs()
            pruneExpiredCoalesceKeysLocked(now)

            val lastShown = lastToastAtByKey[key]
            if (lastShown != null && now - lastShown < COALESCE_WINDOW_MS) {
                // Attach duplicate ID to the currently visible matching toast so manual
                // dismissal clears the unread badge for coalesced duplicates too. When no
                // matching toast is still on screen (dismissed, evicted by the cap, or
                // auto-expired), fall through and present this record: the coalesce window
                // must not silently swallow a live alert nobody can see.
                val visibleMatch = _activeAlertToasts.value.lastOrNull { toastKeyById[it.id] == key }
                if (visibleMatch != null) {
                    coalescedToastIds.getOrPut(visibleMatch.id) { mutableListOf() }.add(record.id)
                    return
                }
            }

            lastToastAtByKey[key] = now
            val current = _activeAlertToasts.value.toMutableList()
            while (current.size >= MAX_VISIBLE_TOASTS) {
                val evicted = current.removeAt(0)
                cancelToastTimerLocked(evicted.id)
                coalescedToastIds.remove(evicted.id)
                toastKeyById.remove(evicted.id)
            }
            val presentedRecord = if (privacyActive) {
                redactToast(record)
            } else {
                record
            }
            current.add(presentedRecord)
            toastKeyById[presentedRecord.id] = key
            _activeAlertToasts.value = current
            scheduleToastAutoDismissLocked(presentedRecord.id)
            playSound && !privacyActive
        }
        if (shouldPlaySound) {
            onPlayAlertSound(record)
        }
    }

    /** Manually dismiss a floating toast card, cancelling its timer and optionally marking it read. */
    fun dismissAlertToast(id: String, markRead: Boolean = true) {
        val idsToMarkRead = synchronized(lock) {
            cancelToastTimerLocked(id)
            toastKeyById.remove(id)
            val extras = coalescedToastIds.remove(id).orEmpty()
            val updated = _activeAlertToasts.value.filterNot { it.id == id }
            if (updated.size == _activeAlertToasts.value.size) {
                emptyList()
            } else {
                _activeAlertToasts.value = updated
                listOf(id) + extras
            }
        }
        if (markRead) {
            for (readId in idsToMarkRead) {
                onMarkNotificationRead(readId)
            }
        }
    }

    /** Acknowledge the active modal simulator alert, marking it read and promoting the next queued modal. */
    fun acknowledgeModalAlert(id: String) {
        val acknowledged = synchronized(lock) {
            val active = _activeModalAlert.value
            if (active?.id == id) {
                if (modalAlertQueue.firstOrNull()?.id == id) {
                    modalAlertQueue.removeFirst()
                } else {
                    modalAlertQueue.removeAll { it.id == id }
                }
                _activeModalAlert.value = null
                syncModalStateLocked()
                true
            } else {
                val removed = modalAlertQueue.removeAll { it.id == id }
                if (removed) {
                    syncModalStateLocked()
                }
                removed
            }
        }
        if (acknowledged) {
            onMarkNotificationRead(id)
        }
    }

    /** Manually open `LoadUrlCautionModal` (e.g. from the Notification Center drawer). */
    fun openWebLinkCaution(record: NotificationRecord) {
        synchronized(lock) {
            val current = _pendingWebLinkModal.value
            if (current?.id == record.id) return
            webLinkQueue.removeAll { it.id == record.id }
            if (current != null) {
                webLinkQueue.addFirst(current)
            }
            // User explicitly requested the web link modal from the drawer; pause any modal alert
            // while it is open (keeping it at the head of modalAlertQueue) so modals never overlap.
            if (_activeModalAlert.value != null) {
                _activeModalAlert.value = null
            }
            _pendingWebLinkModal.value = record
        }
    }

    /** Close the current `LoadUrlCautionModal` and promote the next queued modal (if any). */
    fun dismissWebLinkCaution(markRead: Boolean = true) {
        val dismissedId = synchronized(lock) {
            val current = _pendingWebLinkModal.value ?: return
            _pendingWebLinkModal.value = null
            syncModalStateLocked()
            current.id
        }
        if (markRead) {
            onMarkNotificationRead(dismissedId)
        }
    }

    /** Clear all active toasts, timers, and modal queues (called on disconnect, logout, and account switch). */
    fun reset() {
        synchronized(lock) {
            for (job in toastJobs.values) {
                job.cancel()
            }
            toastJobs.clear()
            coalescedToastIds.clear()
            lastToastAtByKey.clear()
            toastKeyById.clear()
            modalAlertQueue.clear()
            webLinkQueue.clear()
            _activeAlertToasts.value = emptyList()
            _pendingModalAlerts.value = emptyList()
            _activeModalAlert.value = null
            _pendingWebLinkModal.value = null
        }
    }

    private fun expireToast(id: String) {
        synchronized(lock) {
            toastJobs.remove(id)
            toastKeyById.remove(id)
            coalescedToastIds.remove(id)
            val current = _activeAlertToasts.value
            if (current.any { it.id == id }) {
                _activeAlertToasts.value = current.filterNot { it.id == id }
            }
        }
    }

    private fun scheduleToastAutoDismissLocked(id: String) {
        cancelToastTimerLocked(id)
        toastJobs[id] = scope.launch {
            delay(toastAutoDismissMs)
            expireToast(id)
        }
    }

    private fun cancelToastTimerLocked(id: String) {
        toastJobs.remove(id)?.cancel()
    }

    private fun syncModalStateLocked() {
        _pendingModalAlerts.value = modalAlertQueue.toList()
        if (_activeModalAlert.value != null || _pendingWebLinkModal.value != null) {
            return
        }
        val nextAlert = modalAlertQueue.firstOrNull()
        if (nextAlert != null) {
            _activeModalAlert.value = nextAlert
            return
        }
        val nextLink = webLinkQueue.removeFirstOrNull()
        if (nextLink != null) {
            _pendingWebLinkModal.value = nextLink
        }
    }

    private fun pruneExpiredCoalesceKeysLocked(now: Long) {
        val iter = lastToastAtByKey.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            if (now - entry.value >= COALESCE_WINDOW_MS) {
                iter.remove()
            }
        }
    }

    private fun coalesceKey(record: NotificationRecord): String = if (record.kind == NotificationKind.FRIEND_PRESENCE) {
        val friendKey = record.senderId?.trim()?.takeIf { it.isNotEmpty() } ?: record.title.trim()
        "friend_presence\u0000$friendKey"
    } else {
        // Kind and source are part of the identity: identical wording from a different
        // group, sender, or alert kind is a distinct live alert, not a duplicate of the
        // toast already on screen (and must not be marked read by dismissing that toast).
        val sourceKey = record.groupId?.trim()?.takeIf { it.isNotEmpty() }
            ?: record.senderId?.trim()?.takeIf { it.isNotEmpty() }
            ?: ""
        "${record.kind.name}\u0000$sourceKey\u0000${record.title.trim()}" +
            "\u0000${record.subtitle.trim()}\u0000${record.body.trim()}"
    }

    companion object {
        const val MAX_VISIBLE_TOASTS = 2
        const val COALESCE_WINDOW_MS = 3_000L
        const val TOAST_AUTO_DISMISS_MS = 6_000L
    }
}
