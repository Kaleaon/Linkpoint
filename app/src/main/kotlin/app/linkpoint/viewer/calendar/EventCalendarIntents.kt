package app.linkpoint.viewer.calendar

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.CalendarContract
import app.linkpoint.core.model.EventDirectoryInfo
import app.linkpoint.core.model.GroupNotice
import app.linkpoint.core.tools.Ics
import app.linkpoint.core.tools.IcsEvent
import app.linkpoint.core.tools.SlurlParser
import app.linkpoint.viewer.ui.shareCalendarIcs
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/**
 * Normalized event payload used for both native Android Calendar insertion
 * (`Intent.ACTION_INSERT` -> [CalendarContract.Events.CONTENT_URI]), `.ics` fallback export,
 * and local teleport reminder scheduling.
 */
data class CalendarEventDraft(
    val id: String,
    val title: String,
    val description: String,
    val startTimeUtcMs: Long,
    val endTimeUtcMs: Long,
    val regionName: String,
    val localX: Int,
    val localY: Int,
    val localZ: Int,
    val slurl: String,
    val webSlurl: String,
    val rawLocation: String = "",
) {
    /** Human-readable region and coordinate label for calendar `EVENT_LOCATION` and UI cards. */
    fun locationLabel(): String = when {
        regionName.isNotBlank() -> "$regionName ($localX, $localY, $localZ)"
        rawLocation.isNotBlank() -> rawLocation.trim()
        slurl.isNotBlank() -> slurl
        else -> ""
    }

    /** Event description with clickable HTTPS map SLURL and native `secondlife://` SLURL appended. */
    fun descriptionWithSlurls(): String = buildString {
        val trimmed = description.trim()
        if (trimmed.isNotEmpty()) {
            append(trimmed)
        }
        val links = buildList {
            if (webSlurl.isNotBlank() && !trimmed.contains(webSlurl, ignoreCase = true)) {
                add(webSlurl)
            }
            if (slurl.isNotBlank() && !trimmed.contains(slurl, ignoreCase = true)) {
                add(slurl)
            }
        }
        if (links.isNotEmpty()) {
            if (isNotEmpty()) append("\n\n")
            append(links.joinToString("\n"))
        }
    }

    /** Converts this draft into an RFC 5545 [IcsEvent] for `.ics` fallback export. */
    fun toIcsEvent(
        reminders: List<Int> = listOf(15),
        stamp: Instant = Instant.now(),
    ): IcsEvent {
        val safeStart = Instant.ofEpochMilli(startTimeUtcMs)
        val safeEndMs = endTimeUtcMs.coerceAtLeast(startTimeUtcMs + 15L * 60_000L)
        return IcsEvent(
            uid = "${id.ifBlank { UUID.randomUUID().toString() }}@linkpoint",
            summary = title.ifBlank { "Second Life Event" },
            start = safeStart,
            end = Instant.ofEpochMilli(safeEndMs),
            description = descriptionWithSlurls().ifBlank { null },
            location = webSlurl.ifBlank { slurl.ifBlank { locationLabel() } }.ifBlank { null },
            stamp = stamp,
            reminders = reminders,
        )
    }
}

/**
 * Builds native Android Calendar insert intents and canonical Second Life SLURLs without
 * requesting `READ_CALENDAR` or `WRITE_CALENDAR` runtime permissions.
 */
object EventCalendarIntents {
    private const val DEFAULT_DURATION_MINUTES = 60L
    private const val MIN_DURATION_MINUTES = 15L
    private const val MS_PER_MINUTE = 60_000L
    private const val MS_PER_SECOND = 1_000L

    /** Formats a canonical `secondlife://<region>/<x>/<y>/<z>` SLURL with RFC 3986 path encoding. */
    fun formatAppSlurl(regionName: String, localX: Int, localY: Int, localZ: Int): String {
        val trimmed = regionName.trim()
        if (trimmed.isEmpty()) return ""
        val encoded = encodeSlurlRegion(trimmed)
        val cx = localX.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = localY.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = localZ.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        return "secondlife://$encoded/$cx/$cy/$cz"
    }

    /** Formats a clickable `https://maps.secondlife.com/secondlife/<region>/<x>/<y>/<z>` SLURL. */
    fun formatWebSlurl(regionName: String, localX: Int, localY: Int, localZ: Int): String {
        val trimmed = regionName.trim()
        if (trimmed.isEmpty()) return ""
        val encoded = encodeSlurlRegion(trimmed)
        val cx = localX.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cy = localY.coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val cz = localZ.coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        return "https://maps.secondlife.com/secondlife/$encoded/$cx/$cy/$cz"
    }

    private fun encodeSlurlRegion(regionName: String): String = Uri.encode(regionName).replace("+", "%20")

    /** Builds a [CalendarEventDraft] from an Event Directory [EventDirectoryInfo] record. */
    fun fromEventDirectoryInfo(
        info: EventDirectoryInfo,
        nowMs: Long = System.currentTimeMillis(),
    ): CalendarEventDraft {
        val startMs = if (info.dateUtc > 0L) info.dateUtc * MS_PER_SECOND else nowMs
        val durationMin = if (info.durationMinutes > 0L) {
            info.durationMinutes.coerceAtLeast(MIN_DURATION_MINUTES)
        } else {
            DEFAULT_DURATION_MINUTES
        }
        val endMs = startMs + durationMin * MS_PER_MINUTE
        val region = info.simName.trim()
        val x = info.localX.toInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val y = info.localY.toInt().coerceIn(SlurlParser.MIN_XY, SlurlParser.MAX_XY)
        val z = info.localZ.toInt().coerceIn(SlurlParser.MIN_Z, SlurlParser.MAX_Z)
        val slurl = formatAppSlurl(region, x, y, z)
        val webSlurl = formatWebSlurl(region, x, y, z)
        val description = buildString {
            val body = info.description.trim()
            if (body.isNotEmpty()) append(body)
            val metadata = buildList {
                if (info.category.isNotBlank()) add("Category: ${info.category.trim()}")
                if (info.creator.isNotBlank()) add("Host: ${info.creator.trim()}")
                if (info.cover > 0L && info.amount > 0L) add("Cover: L$${info.amount}")
            }
            if (metadata.isNotEmpty()) {
                if (isNotEmpty()) append("\n\n")
                append(metadata.joinToString(" · "))
            }
        }
        return CalendarEventDraft(
            id = "event_${info.eventId}",
            title = info.name.trim().ifBlank { "Event #${info.eventId}" },
            description = description,
            startTimeUtcMs = startMs,
            endTimeUtcMs = endMs,
            regionName = region,
            localX = x,
            localY = y,
            localZ = z,
            slurl = slurl,
            webSlurl = webSlurl,
        )
    }

    /** Builds a [CalendarEventDraft] from a [GroupNotice] using [Ics.fromGroupNotice] date/SLURL parsing. */
    fun fromGroupNotice(
        notice: GroupNotice,
        defaultZone: ZoneId = ZoneId.systemDefault(),
        now: Instant = Instant.now(),
    ): CalendarEventDraft {
        val icsEvent = Ics.fromGroupNotice(notice, now = now, defaultZone = defaultZone)
        val parsedDest = icsEvent.location?.let { SlurlParser.parseUrl(it) }
            ?: SlurlParser.parseUrl("${notice.subject}\n${notice.body}")
        val region = parsedDest?.region?.trim().orEmpty()
        val x = parsedDest?.x ?: SlurlParser.DEFAULT_X
        val y = parsedDest?.y ?: SlurlParser.DEFAULT_Y
        val z = parsedDest?.z ?: SlurlParser.DEFAULT_Z
        val appSlurl = if (region.isNotBlank()) {
            formatAppSlurl(region, x, y, z)
        } else {
            icsEvent.location.orEmpty()
        }
        val webSlurl = if (region.isNotBlank()) {
            formatWebSlurl(region, x, y, z)
        } else {
            ""
        }
        return CalendarEventDraft(
            id = "notice_${notice.id}",
            title = icsEvent.summary,
            description = icsEvent.description.orEmpty(),
            startTimeUtcMs = icsEvent.start.toEpochMilli(),
            endTimeUtcMs = icsEvent.end.toEpochMilli(),
            regionName = region,
            localX = x,
            localY = y,
            localZ = z,
            slurl = appSlurl,
            webSlurl = webSlurl,
            rawLocation = icsEvent.location.orEmpty(),
        )
    }

    /** Builds a [CalendarEventDraft] from the manual event form on `CalendarScreen`. */
    fun fromManualEvent(
        title: String,
        startAt: Instant,
        durationMinutes: Long,
        where: String,
        details: String,
        id: String = "manual_${UUID.randomUUID()}",
    ): CalendarEventDraft {
        val startMs = startAt.toEpochMilli()
        val endMs = startMs + durationMinutes.coerceAtLeast(MIN_DURATION_MINUTES) * MS_PER_MINUTE
        val trimmedWhere = where.trim()
        val parsedDest = if (trimmedWhere.isNotEmpty()) SlurlParser.parse(trimmedWhere) else null
        val region = parsedDest?.region?.trim().orEmpty()
        val x = parsedDest?.x ?: SlurlParser.DEFAULT_X
        val y = parsedDest?.y ?: SlurlParser.DEFAULT_Y
        val z = parsedDest?.z ?: SlurlParser.DEFAULT_Z
        val appSlurl = if (region.isNotBlank()) formatAppSlurl(region, x, y, z) else ""
        val webSlurl = if (region.isNotBlank()) formatWebSlurl(region, x, y, z) else ""
        return CalendarEventDraft(
            id = id,
            title = title.trim(),
            description = details.trim(),
            startTimeUtcMs = startMs,
            endTimeUtcMs = endMs,
            regionName = region,
            localX = x,
            localY = y,
            localZ = z,
            slurl = appSlurl,
            webSlurl = webSlurl,
            rawLocation = trimmedWhere,
        )
    }

    /** Builds a [CalendarEventDraft] from a persisted [ScheduledEventReminder]. */
    fun fromReminder(reminder: ScheduledEventReminder): CalendarEventDraft {
        val webSlurl = if (reminder.regionName.isNotBlank()) {
            formatWebSlurl(reminder.regionName, reminder.localX, reminder.localY, reminder.localZ)
        } else {
            ""
        }
        return CalendarEventDraft(
            id = reminder.id,
            title = reminder.title,
            description = reminder.description,
            startTimeUtcMs = reminder.startTimeUtcMs,
            endTimeUtcMs = reminder.endTimeUtcMs,
            regionName = reminder.regionName,
            localX = reminder.localX,
            localY = reminder.localY,
            localZ = reminder.localZ,
            slurl = reminder.slurl,
            webSlurl = webSlurl,
        )
    }

    /**
     * Builds a native `Intent.ACTION_INSERT` targeting [CalendarContract.Events.CONTENT_URI].
     * Begin and end times are UTC epoch milliseconds as required by `CalendarContract`.
     */
    fun buildCalendarInsertIntent(draft: CalendarEventDraft): Intent = Intent(Intent.ACTION_INSERT)
        .setData(CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, draft.startTimeUtcMs)
        .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, draft.endTimeUtcMs)
        .putExtra(CalendarContract.Events.TITLE, draft.title)
        .putExtra(CalendarContract.Events.DESCRIPTION, draft.descriptionWithSlurls())
        .apply {
            val location = draft.locationLabel()
            if (location.isNotBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            }
        }

    /**
     * Launches the user's native calendar editor prefilled with [draft]. If no installed calendar
     * app resolves `Intent.ACTION_INSERT` (or launching fails), falls back to [fallbackIcs].
     *
     * @return `true` if a native calendar activity was launched, `false` if `.ics` fallback ran.
     */
    suspend fun openNativeCalendarOrFallbackIcs(
        context: Context,
        draft: CalendarEventDraft,
        fallbackIcs: suspend (Context, String, String) -> Result<Unit> = ::shareCalendarIcs,
    ): Boolean {
        val intent = buildCalendarInsertIntent(draft).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val resolved = intent.resolveActivity(context.packageManager)
        if (resolved != null) {
            val launched = try {
                context.startActivity(intent)
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
            if (launched) return true
        }
        val ics = Ics.build(draft.toIcsEvent())
        val _ = fallbackIcs(context, Ics.fileName(draft.title), ics)
        return false
    }
}
