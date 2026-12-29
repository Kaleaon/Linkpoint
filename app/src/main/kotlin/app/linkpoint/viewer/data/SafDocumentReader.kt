package app.linkpoint.viewer.data

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import app.linkpoint.viewer.R
import kotlinx.coroutines.CancellationException
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.IOException

/** Outcome of reading a Storage Access Framework (SAF) or local file [Uri] with a byte cap. */
sealed interface SafDocumentReadResult {
    data class Success(
        val displayName: String,
        val bytes: ByteArray,
    ) : SafDocumentReadResult {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Success) return false
            return displayName == other.displayName && bytes.contentEquals(other.bytes)
        }

        override fun hashCode(): Int {
            var result = displayName.hashCode()
            result = 31 * result + bytes.contentHashCode()
            return result
        }
    }

    data class TooLarge(
        val displayName: String,
        val maxBytes: Long,
        val reportedBytes: Long? = null,
    ) : SafDocumentReadResult

    data class Unreadable(
        val displayName: String,
        val message: String,
        val cause: Throwable? = null,
    ) : SafDocumentReadResult
}

/**
 * Shared Storage Access Framework (SAF) document reader that guards metadata queries and stream
 * reads against provider exceptions and enforces a strict byte cap via chunked reading so virtual,
 * offline, or oversized documents never crash the app or exhaust memory.
 */
object SafDocumentReader {
    const val DEFAULT_MAX_BYTES: Long = 32L * 1024L * 1024L
    const val DEFAULT_FALLBACK_DISPLAY_NAME: String = "asset"
    private const val CHUNK_SIZE_BYTES: Int = 8 * 1024
    private const val MAX_INITIAL_BUFFER_BYTES: Long = 64L * 1024L

    private data class DocumentMetadata(
        val displayName: String?,
        val reportedSize: Long?,
    )

    /**
     * Reads [uri] via [Context.getContentResolver], enforcing [maxBytes].
     *
     * Any [CancellationException] is rethrown rather than converted to [SafDocumentReadResult.Unreadable].
     */
    fun readDocument(
        context: Context,
        uri: Uri,
        maxBytes: Long = DEFAULT_MAX_BYTES,
        overrideDisplayName: String? = null,
        fallbackDisplayName: String = DEFAULT_FALLBACK_DISPLAY_NAME,
    ): SafDocumentReadResult {
        require(maxBytes > 0L) { "maxBytes must be positive, got $maxBytes" }

        val metadata = queryMetadata(context, uri)
        val displayName = overrideDisplayName?.trim()?.takeIf { it.isNotEmpty() }
            ?: metadata.displayName?.takeIf { it.isNotEmpty() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackDisplayName

        val reportedSize = metadata.reportedSize
        if (reportedSize != null && reportedSize > maxBytes) {
            return SafDocumentReadResult.TooLarge(
                displayName = displayName,
                maxBytes = maxBytes,
                reportedBytes = reportedSize,
            )
        }

        return try {
            val stream = context.contentResolver.openInputStream(uri)
                ?: return SafDocumentReadResult.Unreadable(
                    displayName = displayName,
                    message = context.getString(R.string.picker_file_error_unable_to_open),
                )
            stream.use { input ->
                val initialCapacity = reportedSize
                    ?.takeIf { it in 1L..maxBytes }
                    ?.coerceAtMost(MAX_INITIAL_BUFFER_BYTES)
                    ?.toInt()
                    ?: CHUNK_SIZE_BYTES
                val output = ByteArrayOutputStream(initialCapacity)
                val buffer = ByteArray(CHUNK_SIZE_BYTES)
                var totalRead = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    totalRead += read
                    if (totalRead > maxBytes) {
                        return SafDocumentReadResult.TooLarge(
                            displayName = displayName,
                            maxBytes = maxBytes,
                            reportedBytes = reportedSize,
                        )
                    }
                    output.write(buffer, 0, read)
                }
                SafDocumentReadResult.Success(
                    displayName = displayName,
                    bytes = output.toByteArray(),
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: FileNotFoundException) {
            SafDocumentReadResult.Unreadable(
                displayName = displayName,
                message = context.getString(R.string.picker_file_error_not_found_offline),
                cause = e,
            )
        } catch (e: SecurityException) {
            SafDocumentReadResult.Unreadable(
                displayName = displayName,
                message = context.getString(R.string.picker_file_error_permission_denied),
                cause = e,
            )
        } catch (e: IllegalArgumentException) {
            SafDocumentReadResult.Unreadable(
                displayName = displayName,
                message = context.getString(R.string.picker_file_error_invalid_uri),
                cause = e,
            )
        } catch (e: IOException) {
            SafDocumentReadResult.Unreadable(
                displayName = displayName,
                message = e.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.picker_file_error_read_failed),
                cause = e,
            )
        } catch (e: Exception) {
            SafDocumentReadResult.Unreadable(
                displayName = displayName,
                message = e.message?.takeIf { it.isNotBlank() }
                    ?: context.getString(R.string.picker_file_error_could_not_be_read),
                cause = e,
            )
        }
    }

    private fun queryMetadata(
        context: Context,
        uri: Uri,
    ): DocumentMetadata {
        val queryResult = runCatching {
            var queriedName: String? = null
            var queriedSize: Long? = null
            context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE),
                null,
                null,
                null,
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (nameIdx >= 0 && !cursor.isNull(nameIdx)) {
                        queriedName = cursor.getString(nameIdx)?.trim()
                    }
                    val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                    if (sizeIdx >= 0 && !cursor.isNull(sizeIdx)) {
                        val size = cursor.getLong(sizeIdx)
                        if (size >= 0L) {
                            queriedSize = size
                        }
                    }
                }
            }
            DocumentMetadata(displayName = queriedName, reportedSize = queriedSize)
        }
        val err = queryResult.exceptionOrNull()
        if (err is CancellationException) {
            throw err
        }
        return queryResult.getOrElse { DocumentMetadata(displayName = null, reportedSize = null) }
    }
}
