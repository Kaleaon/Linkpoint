package app.linkpoint.viewer

import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import androidx.core.content.IntentCompat
import app.linkpoint.core.tools.PairingPayloadCodec
import app.linkpoint.core.tools.SlurlParser

/** Checks whether the current device exposes NFC hardware via [NfcAdapter.getDefaultAdapter]. */
fun interface NfcAvailabilityChecker {
    fun isNfcAvailable(context: Context): Boolean
}

/** Default production [NfcAvailabilityChecker] backed by Android's [NfcAdapter.getDefaultAdapter]. */
object DefaultNfcAvailabilityChecker : NfcAvailabilityChecker {
    override fun isNfcAvailable(context: Context): Boolean = runCatching {
        NfcAdapter.getDefaultAdapter(context) != null
    }.getOrDefault(false)
}

/** Outcome of writing a pairing URI record to an NFC NDEF tag. */
sealed interface NfcWriteResult {
    data object Success : NfcWriteResult
    data object InvalidPayload : NfcWriteResult
    data object TagNotWritable : NfcWriteResult
    data class TagTooSmall(val requiredBytes: Int, val maxBytes: Int) : NfcWriteResult
    data class IoError(val message: String) : NfcWriteResult
}

/**
 * Zero-dependency Android NFC NDEF read/write helpers over [PairingPayloadCodec].
 */
object NfcPairingHelper {
    const val READER_MODE_FLAGS: Int =
        NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V or
            NfcAdapter.FLAG_READER_NFC_BARCODE

    /**
     * Returns `true` when [rawUri] is a supported Linkpoint NDEF URI: a pairing payload,
     * a routine trigger URI (`linkpoint://routine/<routineId>`), or a SLurl/viewer URI.
     */
    fun isSupportedNdefUri(rawUri: String): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return false
        return PairingPayloadCodec.parse(trimmed) != null || SlurlParser.parseAction(trimmed) != null
    }

    /**
     * Builds an [NdefMessage] containing a single [NdefRecord.createUri] record for [rawUri]
     * if [rawUri] is a valid [PairingPayloadCodec] payload (including routine triggers) or SLurl.
     */
    fun createUriNdefMessage(rawUri: String): NdefMessage? {
        val trimmed = rawUri.trim()
        if (!isSupportedNdefUri(trimmed)) return null
        return runCatching {
            NdefMessage(arrayOf(NdefRecord.createUri(trimmed)))
        }.getOrNull()
    }

    /**
     * Extracts a Linkpoint pairing URI, routine trigger URI, or SLurl from an incoming
     * [NfcAdapter.ACTION_NDEF_DISCOVERED] [Intent], checking [NfcAdapter.EXTRA_NDEF_MESSAGES]
     * URI records first and falling back to [Intent.getDataString].
     */
    fun extractUriFromNdefIntent(intent: Intent): String? {
        if (intent.action != NfcAdapter.ACTION_NDEF_DISCOVERED) return null
        val messages = readNdefMessages(intent)
        for (message in messages) {
            for (record in message.records) {
                val uri = runCatching { record.toUri()?.toString() }.getOrNull()?.trim()
                if (!uri.isNullOrEmpty() && isSupportedNdefUri(uri)) {
                    return uri
                }
            }
        }
        return intent.dataString?.trim()?.takeIf { it.isNotEmpty() && isSupportedNdefUri(it) }
    }

    /**
     * Writes [rawUri] as an NDEF URI record to [tag], formatting blank [NdefFormatable] tags
     * automatically when needed.
     */
    fun writeUriToTag(tag: Tag, rawUri: String): NfcWriteResult {
        val message = createUriNdefMessage(rawUri) ?: return NfcWriteResult.InvalidPayload
        val requiredBytes = message.toByteArray().size

        val ndef = Ndef.get(tag)
        if (ndef != null) {
            return try {
                ndef.connect()
                if (!ndef.isWritable) {
                    NfcWriteResult.TagNotWritable
                } else if (ndef.maxSize < requiredBytes) {
                    NfcWriteResult.TagTooSmall(requiredBytes = requiredBytes, maxBytes = ndef.maxSize)
                } else {
                    ndef.writeNdefMessage(message)
                    NfcWriteResult.Success
                }
            } catch (e: Exception) {
                NfcWriteResult.IoError(e.message ?: "NFC write failed")
            } finally {
                val _ = runCatching { ndef.close() }
            }
        }

        val formatable = NdefFormatable.get(tag) ?: return NfcWriteResult.TagNotWritable
        return try {
            formatable.connect()
            formatable.format(message)
            NfcWriteResult.Success
        } catch (e: Exception) {
            NfcWriteResult.IoError(e.message ?: "NFC format failed")
        } finally {
            val _ = runCatching { formatable.close() }
        }
    }

    private fun readNdefMessages(intent: Intent): List<NdefMessage> {
        val raw = IntentCompat.getParcelableArrayExtra(
            intent,
            NfcAdapter.EXTRA_NDEF_MESSAGES,
            NdefMessage::class.java,
        ) ?: return emptyList()
        return raw.mapNotNull { it as? NdefMessage }
    }
}
