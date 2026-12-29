package app.linkpoint.viewer.security

import android.content.ClipData
import android.content.ClipDescription
import android.os.Build
import android.os.PersistableBundle

/**
 * Shared clipboard helper that marks copied secrets with [ClipDescription.EXTRA_IS_SENSITIVE]
 * so Android 13+ hides secret values in clipboard overlays and history previews.
 */
object SensitiveClipboard {
    internal const val LEGACY_EXTRA_IS_SENSITIVE: String = "android.content.extra.IS_SENSITIVE"

    /**
     * Builds a plain-text [ClipData]. When [isSensitive] is `true`, attaches a [PersistableBundle]
     * with [ClipDescription.EXTRA_IS_SENSITIVE] on API 33+ and
     * `"android.content.extra.IS_SENSITIVE"` on API 29-32.
     */
    fun newPlainText(
        label: CharSequence,
        text: CharSequence,
        isSensitive: Boolean = false,
    ): ClipData = newPlainText(
        label = label,
        text = text,
        isSensitive = isSensitive,
        sdkInt = Build.VERSION.SDK_INT,
    )

    internal fun newPlainText(
        label: CharSequence,
        text: CharSequence,
        isSensitive: Boolean,
        sdkInt: Int,
    ): ClipData = ClipData.newPlainText(label, text).apply {
        if (isSensitive) {
            description.extras =
                PersistableBundle().apply {
                    putBoolean(sensitiveExtraKey(sdkInt), true)
                }
        }
    }

    internal fun sensitiveExtraKey(sdkInt: Int = Build.VERSION.SDK_INT): String = if (sdkInt >= Build.VERSION_CODES.TIRAMISU && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        ClipDescription.EXTRA_IS_SENSITIVE
    } else {
        LEGACY_EXTRA_IS_SENSITIVE
    }
}
