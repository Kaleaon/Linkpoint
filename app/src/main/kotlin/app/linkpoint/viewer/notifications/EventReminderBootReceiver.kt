package app.linkpoint.viewer.notifications

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.linkpoint.viewer.calendar.EventReminderScheduler
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.coroutines.coroutineContext

/**
 * Reschedules persisted future event teleport reminders and prunes expired reminders
 * after device reboot (`BOOT_COMPLETED`), app package update (`MY_PACKAGE_REPLACED`),
 * or Android 12+ exact-alarm permission changes (`SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED`).
 *
 * Uses [goAsync] and a bounded [Dispatchers.IO] coroutine so reminder disk I/O,
 * [AlarmManager] IPCs, notification delivery, and [android.content.pm.PackageManager]
 * updates never block the Main thread.
 */
class EventReminderBootReceiver internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val timeoutMs: Long,
    private val beginAsync: (EventReminderBootReceiver) -> (() -> Unit)?,
    private val workHandler: suspend (Context) -> Unit,
) : BroadcastReceiver() {

    constructor() : this(
        ioDispatcher = Dispatchers.IO,
        timeoutMs = DEFAULT_TIMEOUT_MS,
        beginAsync = { receiver ->
            val pendingResult: PendingResult? = receiver.goAsync()
            pendingResult?.let { pending -> { pending.finish() } }
        },
        workHandler = ::handleBootWork,
    )

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val shouldReschedule =
            action == Intent.ACTION_BOOT_COMPLETED ||
                action == Intent.ACTION_MY_PACKAGE_REPLACED ||
                (
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                        action == AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
                    )
        if (!shouldReschedule) return

        val appContext = context.applicationContext ?: context
        val finishPendingResult = beginAsync(this)
        try {
            // LAZY so the job is registered in activeJobs (and its removal
            // handler installed) before it can run: launching first left a
            // window where awaitPendingWorkForTesting could observe an
            // empty list while work was already in flight, and where a
            // fast completion raced registration.
            val job = receiverScope.launch(ioDispatcher, CoroutineStart.LAZY) {
                try {
                    withTimeout(timeoutMs) {
                        workHandler(appContext)
                    }
                } catch (_: Throwable) {
                    // Prevent uncaught exceptions or timeouts from crashing the process;
                    // pendingResult.finish() still runs in finally below.
                } finally {
                    finishPendingResult?.invoke()
                }
            }
            val _ = activeJobs.add(job)
            val _ = job.invokeOnCompletion {
                val _ = activeJobs.remove(job)
            }
            val _ = job.start()
        } catch (_: Throwable) {
            finishPendingResult?.invoke()
        }
    }

    companion object {
        internal const val DEFAULT_TIMEOUT_MS = 8_000L

        private val receiverScope = CoroutineScope(SupervisorJob())
        private val activeJobs = CopyOnWriteArrayList<Job>()

        internal suspend fun awaitPendingWorkForTesting() {
            while (true) {
                // Snapshot through the CopyOnWriteArrayList iterator, which
                // traverses the array as of iterator creation. Kotlin's
                // Collection.toList() instead sizes the list and then reads
                // elementAt(0) for the single-element case, so a job
                // completing (and removing itself) between the size check
                // and the read throws ArrayIndexOutOfBoundsException.
                val snapshot = buildList { for (job in activeJobs) add(job) }
                if (snapshot.isEmpty()) return
                for (job in snapshot) {
                    job.join()
                }
            }
        }

        internal suspend fun handleBootWork(context: Context) {
            coroutineContext.ensureActive()
            val _ = EventReminderScheduler.rescheduleAllFutureReminders(context)
        }
    }
}
