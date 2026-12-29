package app.linkpoint.core.tools

import app.linkpoint.core.model.GroupNotice
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Build an iCalendar (.ics) file for one event (RFC 5545), so a notice can go into any calendar app. */
data class IcsEvent(
    val uid: String,
    val summary: String,
    val start: Instant,
    val end: Instant,
    val description: String? = null,
    val location: String? = null,
    val stamp: Instant = Instant.now(),
    /** Minutes before the start for popup reminders. */
    val reminders: List<Int> = emptyList(),
)

object Ics {
    private val FORMAT = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)
    private val SLT_ZONE: ZoneId = ZoneId.of("America/Los_Angeles")
    private val ISO_DATE_TIME = Regex("""\b(20\d{2})-(\d{1,2})-(\d{1,2})(?:[T\s]+(\d{1,2}):(\d{2}))?\b""")
    private val US_DATE_TIME = Regex("""\b(\d{1,2})/(\d{1,2})/(20\d{2})(?:\s+(?:at\s+)?(\d{1,2})(?::(\d{2}))?\s*(am|pm|AM|PM)?)?\b""")
    private val TIME_AMPM = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*(am|pm|AM|PM)\s*(SLT|PST|PDT|UTC|GMT)?\b""")
    private val SLURL_REGEX = Regex("""secondlife://[^\s<>"]+""", RegexOption.IGNORE_CASE)
    private val EVENT_HINT = Regex("""\b(event|party|dj|live|meeting|class|show|concert|set|slt|am|pm|20\d{2}-\d{1,2}-\d{1,2})\b""", RegexOption.IGNORE_CASE)

    fun date(t: Instant): String = FORMAT.format(t)

    fun escape(text: String): String = text.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace("\r\n", "\\n").replace("\r", "\\n").replace("\n", "\\n")

    /** Fold a content line to 75 octets (not characters); continuation lines start with a space. */
    fun fold(line: String): String {
        if (line.toByteArray(Charsets.UTF_8).size <= 75) return line
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var size = 0
        var i = 0
        while (i < line.length) {
            val cp = line.codePointAt(i)
            val ch = String(Character.toChars(cp))
            val bytes = ch.toByteArray(Charsets.UTF_8).size
            if (size + bytes > 75) {
                out.add(cur.toString())
                cur.setLength(0)
                cur.append(' ')
                size = 1
            }
            cur.append(ch)
            size += bytes
            i += Character.charCount(cp)
        }
        out.add(cur.toString())
        return out.joinToString("\r\n")
    }

    fun build(e: IcsEvent): String {
        require(e.uid.isNotEmpty() && e.uid.none { it == '\r' || it == '\n' }) { "The event needs a plain-text id." }
        require(e.end.isAfter(e.start)) { "The event must end after it starts." }
        val lines = mutableListOf(
            "BEGIN:VCALENDAR", "VERSION:2.0", "PRODID:-//Linkpoint Viewer//Group notices//EN", "CALSCALE:GREGORIAN",
            "BEGIN:VEVENT", "UID:${e.uid}", "DTSTAMP:${date(e.stamp)}", "DTSTART:${date(e.start)}", "DTEND:${date(e.end)}",
            "SUMMARY:${escape(e.summary.ifEmpty { "Second Life notice" })}",
        )
        e.description?.takeIf { it.isNotEmpty() }?.let { lines += "DESCRIPTION:${escape(it)}" }
        e.location?.takeIf { it.isNotEmpty() }?.let { lines += "LOCATION:${escape(it)}" }
        for (m in e.reminders) if (m in 0..40320) lines += listOf("BEGIN:VALARM", "ACTION:DISPLAY", "DESCRIPTION:Reminder", "TRIGGER:-PT${m}M", "END:VALARM")
        lines += listOf("END:VEVENT", "END:VCALENDAR")
        return lines.joinToString("\r\n") { fold(it) } + "\r\n"
    }

    fun fileName(summary: String): String {
        val base = summary.replace(Regex("[^A-Za-z0-9]+"), "-").trim('-').take(40)
        return "${base.ifEmpty { "notice" }}.ics"
    }

    /** Heuristic for highlighting calendar export on event-oriented group notices. */
    fun looksLikeEventNotice(subject: String, body: String): Boolean {
        val combined = "$subject\n$body"
        return EVENT_HINT.containsMatchIn(combined) || SLURL_REGEX.containsMatchIn(combined)
    }

    /**
     * Build an [IcsEvent] from a [GroupNotice], extracting any date/time (including SLT/PST/PDT)
     * and SLurl location mentioned in the notice, or defaulting to the next upcoming hour.
     */
    fun fromGroupNotice(
        notice: GroupNotice,
        now: Instant = Instant.now(),
        defaultZone: ZoneId = ZoneOffset.UTC,
        durationMinutes: Long = 60L,
    ): IcsEvent {
        val combined = "${notice.subject}\n${notice.body}"
        val effectiveZone = when {
            Regex("""\b(SLT|PST|PDT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> SLT_ZONE
            Regex("""\b(UTC|GMT)\b""", RegexOption.IGNORE_CASE).containsMatchIn(combined) -> ZoneOffset.UTC
            else -> defaultZone
        }
        val start = parseNoticeStartInstant(combined, now, effectiveZone)
        val location = SLURL_REGEX.find(combined)?.value
        val header = buildString {
            if (notice.groupName.isNotBlank() && notice.groupName != "—") append("Group: ").append(notice.groupName).append('\n')
            if (notice.senderName.isNotBlank()) append("From: ").append(notice.senderName).append('\n')
            if (notice.body.isNotBlank()) {
                if (isNotEmpty()) append('\n')
                append(notice.body.trim())
            }
        }.ifBlank { null }
        return IcsEvent(
            uid = "${notice.id}@linkpoint",
            summary = notice.subject.ifBlank { notice.groupName.takeIf { it != "—" } ?: "Second Life group notice" },
            start = start,
            end = start.plus(durationMinutes.coerceAtLeast(15L), ChronoUnit.MINUTES),
            description = header,
            location = location,
            stamp = now,
            reminders = listOf(15),
        )
    }

    private fun parseNoticeStartInstant(text: String, now: Instant, zone: ZoneId): Instant {
        ISO_DATE_TIME.find(text)?.let { m ->
            val y = m.groupValues[1].toIntOrNull()
            val mo = m.groupValues[2].toIntOrNull()
            val d = m.groupValues[3].toIntOrNull()
            val hh = m.groupValues[4].toIntOrNull() ?: 12
            val mm = m.groupValues[5].toIntOrNull() ?: 0
            if (y != null && mo in 1..12 && d in 1..31 && hh in 0..23 && mm in 0..59) {
                runCatching { return LocalDateTime.of(y, mo!!, d!!, hh, mm).atZone(zone).toInstant() }.getOrNull()
            }
        }
        US_DATE_TIME.find(text)?.let { m ->
            val mo = m.groupValues[1].toIntOrNull()
            val d = m.groupValues[2].toIntOrNull()
            val y = m.groupValues[3].toIntOrNull()
            val rawHour = m.groupValues[4].toIntOrNull()
            val mm = m.groupValues[5].toIntOrNull() ?: 0
            val ampm = m.groupValues[6]
            val hh = if (rawHour != null) to24Hour(rawHour, ampm) else 12
            if (y != null && mo in 1..12 && d in 1..31 && hh in 0..23 && mm in 0..59) {
                runCatching { return LocalDateTime.of(y, mo!!, d!!, hh, mm).atZone(zone).toInstant() }.getOrNull()
            }
        }
        TIME_AMPM.find(text)?.let { m ->
            val rawHour = m.groupValues[1].toIntOrNull()
            val mm = m.groupValues[2].toIntOrNull() ?: 0
            val ampm = m.groupValues[3]
            val tzToken = m.groupValues[4].uppercase()
            val timeZone = when (tzToken) {
                "SLT", "PST", "PDT" -> SLT_ZONE
                "UTC", "GMT" -> ZoneOffset.UTC
                else -> zone
            }
            if (rawHour != null && rawHour in 1..12 && mm in 0..59) {
                val hh = to24Hour(rawHour, ampm)
                val zNow = ZonedDateTime.ofInstant(now, timeZone)
                var candidate = ZonedDateTime.of(LocalDate.from(zNow), LocalTime.of(hh, mm), timeZone)
                if (!candidate.toInstant().isAfter(now)) candidate = candidate.plusDays(1)
                return candidate.toInstant()
            }
        }
        return now.truncatedTo(ChronoUnit.HOURS).plus(1, ChronoUnit.HOURS)
    }

    private fun to24Hour(hour: Int, ampm: String): Int {
        if (ampm.isEmpty()) return hour.coerceIn(0, 23)
        val h = hour % 12
        return if (ampm.equals("pm", ignoreCase = true)) h + 12 else h
    }
}
