package app.linkpoint.wear.ui

import androidx.core.text.BidiFormatter
import java.util.Locale

/**
 * Isolates dynamic user or world identifiers (such as Second Life region or avatar names)
 * with [BidiFormatter] so mixed-script or Latin names do not scramble surrounding RTL/LTR text.
 */
internal fun isolateWearDynamicName(
    name: String,
    locale: Locale = Locale.getDefault(),
): String {
    if (name.isEmpty()) return name
    return BidiFormatter.getInstance(locale).unicodeWrap(name)
}
