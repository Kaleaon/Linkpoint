package app.linkpoint.viewer.data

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
