package app.linkpoint.viewer.data

import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException
import java.io.OutputStream
import java.nio.charset.Charset

/**
 * Shared Storage Access Framework (SAF) document writer that always opens target URIs in
 * write-truncate (`"wt"`) mode so overwriting an existing shorter file on Android 10+ (API 29+)
 * never leaves stale trailing bytes behind.
 */
object SafDocumentWriter {
    const val WRITE_TRUNCATE_MODE: String = "wt"
    const val DEFAULT_OPEN_ERROR_MESSAGE: String = "Unable to open destination file"

    /**
     * Opens [uri] with [WRITE_TRUNCATE_MODE] (`"wt"`), passes the [OutputStream] to [writer],
     * flushes and closes the stream, and returns [Result.success] with [writer]'s return value.
     *
     * Any [CancellationException] is rethrown rather than wrapped in [Result.failure].
     */
    inline fun <T> writeStream(
        context: Context,
        uri: Uri,
        openErrorMessage: String = DEFAULT_OPEN_ERROR_MESSAGE,
        writer: (OutputStream) -> T,
    ): Result<T> = try {
        val stream = context.contentResolver.openOutputStream(uri, WRITE_TRUNCATE_MODE)
            ?: error(openErrorMessage)
        val value = stream.use { out ->
            val result = writer(out)
            out.flush()
            result
        }
        Result.success(value)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    /** Writes [bytes] to [uri] in `"wt"` mode, flushing and closing the stream safely. */
    fun writeBytes(
        context: Context,
        uri: Uri,
        bytes: ByteArray,
        openErrorMessage: String = DEFAULT_OPEN_ERROR_MESSAGE,
    ): Result<Unit> = writeStream(context, uri, openErrorMessage) { out ->
        out.write(bytes)
    }

    /** Writes [content] encoded with [charset] (UTF-8 by default) to [uri] in `"wt"` mode. */
    fun writeText(
        context: Context,
        uri: Uri,
        content: String,
        charset: Charset = Charsets.UTF_8,
        openErrorMessage: String = DEFAULT_OPEN_ERROR_MESSAGE,
    ): Result<Unit> = writeBytes(
        context = context,
        uri = uri,
        bytes = content.toByteArray(charset),
        openErrorMessage = openErrorMessage,
    )
}

/**
 * Pure-Kotlin one-time migration from legacy `notify_im_group` into separate
 * `notify_private_im` and `notify_group_chat` preferences.
 *
 * Idempotent: once `notify_im_group_migrated` is written, subsequent calls are a no-op
 * and any explicit per-channel preference changes are preserved.
 */
internal fun migrateLegacyNotificationPrefs(
    contains: (String) -> Boolean,
    getBoolean: (String, Boolean) -> Boolean,
    writeAll: (Map<String, Boolean>) -> Unit,
): Boolean {
    if (contains(Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED)) return false
    val updates = LinkedHashMap<String, Boolean>()
    if (contains(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY)) {
        val legacyValue = getBoolean(Prefs.KEY_NOTIFY_IM_GROUP_LEGACY, true)
        if (!contains(Prefs.KEY_NOTIFY_PRIVATE_IM)) {
            updates[Prefs.KEY_NOTIFY_PRIVATE_IM] = legacyValue
        }
        if (!contains(Prefs.KEY_NOTIFY_GROUP_CHAT)) {
            updates[Prefs.KEY_NOTIFY_GROUP_CHAT] = legacyValue
        }
    }
    updates[Prefs.KEY_NOTIFY_IM_GROUP_MIGRATED] = true
    writeAll(updates)
    return true
}

/**
 * Pure-Kotlin idempotent one-time migration for existing installs whose active `radar_alerts_vN`
 * Android `NotificationChannel` was registered at legacy [NotificationManager.IMPORTANCE_LOW].
 *
 * When not yet migrated:
 * - If the active channel exists with [NotificationManager.IMPORTANCE_LOW], invokes [onRotate]
 *   to advance `vN -> v(N+1)` at [NotificationManager.IMPORTANCE_DEFAULT], marks migrated, and
 *   returns `true`.
 * - Otherwise (fresh install or already non-LOW importance), marks migrated without rotating and
 *   returns `false`.
 *
 * Subsequent calls are a no-op so later user OS importance overrides are preserved across future
 * tone rotations.
 */
internal fun migrateRadarAlertChannelImportance(
    isMigrated: () -> Boolean,
    markMigrated: () -> Unit,
    currentRevision: () -> Int,
    currentChannelImportance: (revision: Int) -> Int?,
    onRotate: (previousRevision: Int, nextRevision: Int) -> Unit,
): Boolean {
    if (isMigrated()) return false
    val rev = currentRevision().coerceAtLeast(1)
    val importance = currentChannelImportance(rev)
    if (importance == NotificationManager.IMPORTANCE_LOW) {
        onRotate(rev, rev + 1)
        markMigrated()
        return true
    }
    markMigrated()
    return false
}
