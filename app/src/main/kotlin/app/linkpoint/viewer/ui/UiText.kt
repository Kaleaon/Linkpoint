package app.linkpoint.viewer.ui

import android.content.ActivityNotFoundException
import android.content.Context
import androidx.activity.result.ActivityResultLauncher
import androidx.annotation.PluralsRes
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.linkpoint.core.model.GroupNoticeSummary
import app.linkpoint.viewer.ui.components.LocaleFormatters
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/**
 * Context-free display text model for UI state, coordinators, and pure-Kotlin logic.
 *
 * - [StringResource] resolves an Android `@StringRes` with optional positional format arguments
 *   (including nested [UiText] values).
 * - [PluralResource] resolves an Android `@PluralsRes` using CLDR quantity rules for the active
 *   locale with optional positional format arguments (including nested [UiText] values).
 * - [DynamicString] wraps server-supplied text, user-generated names, or exception details and
 *   must not be used for static English UI prose.
 */
sealed interface UiText {
    data class StringResource(
        @param:StringRes val resId: Int,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(@StringRes resId: Int, vararg args: Any) : this(resId, args.toList())
    }

    data class PluralResource(
        @param:PluralsRes val resId: Int,
        val quantity: Int,
        val args: List<Any> = emptyList(),
    ) : UiText {
        constructor(
            @PluralsRes resId: Int,
            quantity: Int,
            vararg args: Any,
        ) : this(resId, quantity, args.toList())
    }

    data class DynamicString(val value: String) : UiText

    @Composable
    fun asString(): String = when (this) {
        is DynamicString -> value

        is StringResource -> if (args.isEmpty()) {
            stringResource(resId)
        } else {
            val resolved = args.map { arg -> if (arg is UiText) arg.asString() else arg }
            stringResource(resId, *resolved.toTypedArray())
        }

        is PluralResource -> if (args.isEmpty()) {
            pluralStringResource(resId, quantity)
        } else {
            val resolved = args.map { arg -> if (arg is UiText) arg.asString() else arg }
            pluralStringResource(resId, quantity, *resolved.toTypedArray())
        }
    }

    fun asString(context: Context): String = when (this) {
        is DynamicString -> value

        is StringResource -> if (args.isEmpty()) {
            context.getString(resId)
        } else {
            val resolved = args.map { arg -> if (arg is UiText) arg.asString(context) else arg }
            context.getString(resId, *resolved.toTypedArray())
        }

        is PluralResource -> if (args.isEmpty()) {
            context.resources.getQuantityString(resId, quantity)
        } else {
            val resolved = args.map { arg -> if (arg is UiText) arg.asString(context) else arg }
            context.resources.getQuantityString(resId, quantity, *resolved.toTypedArray())
        }
    }
}

/**
 * Mirror c731: nearby-chat sender display under the existing RLVa
 * `@shownames` gate. Callers pass the same decision radar/people/
 * action-sheet already consume (`rlvaEnabled && !rlva.canShowNames()`
 * inverted to [canShowNames]); this policy never re-derives the gate
 * from raw restrictions.
 *
 * Pure display transform only: stored transcripts, ids, and message
 * bodies are never rewritten, so lifting the restriction restores
 * names on the next render with no data migration. Self and object
 * senders are exempt; every other resident collapses to the caller's
 * localized fallback while names are hidden.
 */
internal object NearbyChatNamePolicy {

    fun displaySender(
        name: String?,
        senderId: UUID?,
        selfId: UUID?,
        isObject: Boolean,
        canShowNames: Boolean,
        localizedFallback: String,
    ): String {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return localizedFallback
        if (senderId != null && senderId == selfId) return trimmed
        if (isObject) return trimmed
        return if (canShowNames) trimmed else localizedFallback
    }

    /**
     * Inline-link attribution: absent (null) while hidden for other
     * residents, so no fake fallback-named link is rendered. Self,
     * object, and shown senders keep their name; blank names are null.
     */
    fun inlineLinkSender(
        name: String?,
        senderId: UUID?,
        selfId: UUID?,
        isObject: Boolean,
        canShowNames: Boolean,
    ): String? {
        val trimmed = name?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (senderId != null && senderId == selfId) return trimmed
        if (isObject) return trimmed
        return if (canShowNames) trimmed else null
    }

    /** Mention completion is suppressed entirely while names are hidden. */
    fun <T> mentionCandidates(
        candidates: List<T>,
        canShowNames: Boolean,
    ): List<T> = if (canShowNames) candidates else emptyList()
}

enum class GroupNoticeSortMode {
    DATE_DESC,
    DATE_ASC,
    SUBJECT_ASC,
    SENDER_ASC,
}

/**
 * Pure filtering, sorting, and timestamp-formatting helper for archived group notices
 * displayed in `GroupDetailTab.NOTICES`.
 */
object GroupNoticeSortFilter {

    private val shortDateTimeFmt: DateTimeFormatter =
        DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

    fun filterAndSort(
        notices: List<GroupNoticeSummary>,
        query: String = "",
        attachmentsOnly: Boolean = false,
        sortMode: GroupNoticeSortMode = GroupNoticeSortMode.DATE_DESC,
        locale: Locale = Locale.getDefault(),
    ): List<GroupNoticeSummary> {
        val normalizedQuery = query.trim()
        val filtered = notices.filter { notice ->
            val matchesAttachment = !attachmentsOnly || notice.hasAttachment
            val matchesQuery = normalizedQuery.isEmpty() ||
                notice.subject.contains(normalizedQuery, ignoreCase = true) ||
                notice.fromName.contains(normalizedQuery, ignoreCase = true)
            matchesAttachment && matchesQuery
        }
        if (filtered.size <= 1) return filtered

        val textComparator = LocaleFormatters.stringComparator(locale = locale)
        val comparator = Comparator<GroupNoticeSummary> { a, b ->
            val primary = when (sortMode) {
                GroupNoticeSortMode.DATE_DESC -> b.timestamp.compareTo(a.timestamp)
                GroupNoticeSortMode.DATE_ASC -> a.timestamp.compareTo(b.timestamp)
                GroupNoticeSortMode.SUBJECT_ASC -> textComparator.compare(a.subject, b.subject)
                GroupNoticeSortMode.SENDER_ASC -> textComparator.compare(a.fromName, b.fromName)
            }
            if (primary != 0) return@Comparator primary

            val tsTie = b.timestamp.compareTo(a.timestamp)
            if (tsTie != 0) return@Comparator tsTie

            val subjectTie = textComparator.compare(a.subject, b.subject)
            if (subjectTie != 0) return@Comparator subjectTie

            val senderTie = textComparator.compare(a.fromName, b.fromName)
            if (senderTie != 0) return@Comparator senderTie

            a.noticeId.toString().compareTo(b.noticeId.toString())
        }

        return filtered.sortedWith(comparator)
    }

    /**
     * Formats Unix epoch seconds for display on an archived notice row, returning `null`
     * when [timestampSec] is non-positive so missing timestamps never render 1970 dates.
     */
    fun formatTimestamp(
        timestampSec: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        locale: Locale = Locale.getDefault(),
    ): String? {
        if (timestampSec <= 0L) return null
        return Instant.ofEpochSecond(timestampSec)
            .atZone(zoneId)
            .format(shortDateTimeFmt.withLocale(locale))
    }
}

/**
 * Safely launches an [ActivityResultLauncher], catching [ActivityNotFoundException] when the
 * device has no system document picker, photo picker, or target activity installed (for example on
 * XR headsets, minimal AOSP builds, or restricted work profiles).
 *
 * Unrelated runtime exceptions (such as [IllegalStateException] from an uninitialized launcher)
 * are intentionally not caught so programming bugs remain visible.
 *
 * @param input The input passed to [ActivityResultLauncher.launch].
 * @param onUnavailable Optional callback invoked when [ActivityNotFoundException] is caught.
 * @return `true` if [ActivityResultLauncher.launch] succeeded without throwing, or `false` if
 * [ActivityNotFoundException] was caught.
 */
fun <I> ActivityResultLauncher<I>.safeLaunch(
    input: I,
    onUnavailable: (ActivityNotFoundException) -> Unit = {},
): Boolean = try {
    launch(input)
    true
} catch (e: ActivityNotFoundException) {
    onUnavailable(e)
    false
}
