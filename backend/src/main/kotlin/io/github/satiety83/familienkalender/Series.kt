package io.github.satiety83.familienkalender

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.time.DayOfWeek
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

enum class Freq { DAILY, WEEKLY, MONTHLY, YEARLY }

/** Wie sich eine Serie wiederholt. [until] ist der letzte mögliche Tag (einschließlich), null = ohne Ende. */
data class Rule(val freq: Freq, val interval: Int, val weekdays: Set<DayOfWeek>, val until: LocalDate?) {

    /** Alle Tage der Serie ab [start] bis höchstens [to]. */
    fun dates(start: LocalDate, to: LocalDate): Sequence<LocalDate> {
        val last = if (until != null && until < to) until else to
        val all: Sequence<LocalDate> = when (freq) {
            Freq.DAILY -> generateSequence(0L) { it + interval }.map { start.plusDays(it) }
            Freq.WEEKLY -> {
                val days = weekdays.ifEmpty { setOf(start.dayOfWeek) }.sorted()
                generateSequence(start.with(DayOfWeek.MONDAY)) { it.plusWeeks(interval.toLong()) }
                    .flatMap { week -> days.asSequence().map { week.with(it) } }
                    .filter { it >= start }
            }
            // Gibt es den Tag im Monat nicht (31.), zählt wie in Outlook der letzte Tag des Monats.
            Freq.MONTHLY -> generateSequence(YearMonth.from(start)) { it.plusMonths(interval.toLong()) }
                .map { it.atDay(minOf(start.dayOfMonth, it.lengthOfMonth())) }
            Freq.YEARLY -> generateSequence(0L) { it + interval }.map { start.plusYears(it) }
        }
        return all.takeWhile { it <= last }
    }
}

/** Inhalt einer Serie: der erste Termin in Ortszeit und die Wiederholung (null = in Outlook festgelegt, hier nicht darstellbar). */
data class SeriesContent(
    val title: String,
    val location: String?,
    val notes: String?,
    val start: LocalDateTime,
    val end: LocalDateTime,
    val allDay: Boolean,
    val rule: Rule?,
) {
    /** Verschiebt den ersten Termin auf den ersten passenden Wochentag. */
    fun normalized(): SeriesContent {
        val r = rule ?: return this
        val first = r.dates(start.toLocalDate(), start.toLocalDate().plusYears(2)).firstOrNull()
            ?: throw BadRequest("Die Serie endet, bevor sie beginnt")
        val shift = Duration.between(start.toLocalDate().atStartOfDay(), first.atStartOfDay())
        return copy(start = start + shift, end = end + shift)
    }

    fun sameSchedule(o: SeriesContent, ignoreUntil: Boolean = false): Boolean =
        start == o.start && end == o.end && allDay == o.allDay &&
            if (ignoreUntil) rule?.copy(until = null) == o.rule?.copy(until = null) else rule == o.rule
}

/** Die Serie, wie sie in Outlook stehen soll. */
fun SeriesContent.forOutlook(infoFrom: String?) = copy(title = outlookTitle(title, infoFrom))

/** Gespeicherte Serie einer Person. Ohne [graphId] rechnet der Server die Termine selbst aus. */
data class SeriesRow(
    val id: UUID,
    val personId: UUID,
    val groupId: UUID,
    val graphId: String?,
    val content: SeriesContent,
    val expandedUntil: LocalDate?,
    /** Kopie nur zur Info: wessen Serie es ist (in Outlook vor dem Titel, in [content] ohne). */
    val infoFrom: String? = null,
)

/** Kennung, die alle Kopien eines Serientermins am selben Tag verbindet. */
fun occurrenceGroup(series: UUID, day: LocalDate): UUID = UUID.nameUUIDFromBytes("$series|$day".toByteArray())

// ---------- Übersetzung API ----------

fun RecurrenceDto.toRule(start: LocalDate): Rule {
    val f = runCatching { Freq.valueOf(freq) }.getOrElse { throw BadRequest("Unbekannte Wiederholung") }
    if (interval !in 1..99) throw BadRequest("Der Abstand der Wiederholung muss zwischen 1 und 99 liegen")
    if (weekdays.any { it !in 1..7 }) throw BadRequest("Ungültiger Wochentag")
    val end = until?.let { runCatching { LocalDate.parse(it) }.getOrElse { throw BadRequest("Ungültiges Enddatum") } }
    if (end != null && end < start) throw BadRequest("Die Serie endet, bevor sie beginnt")
    val days = if (f == Freq.WEEKLY) weekdays.map { DayOfWeek.of(it) }.toSet().ifEmpty { setOf(start.dayOfWeek) } else emptySet()
    return Rule(f, interval, days, end)
}

fun Rule.toDto() = RecurrenceDto(freq.name, interval, weekdays.map { it.value }.sorted(), until?.toString())

// ---------- Übersetzung Outlook ----------

private val localFmt: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
private const val NO_DATE = "0001-01-01"

/**
 * Serie für Microsoft Graph. Mit [old] nur die Unterschiede: Titel ändern soll einzeln verschobene
 * Termine der Serie nicht zurücksetzen, das passiert in Outlook bei jeder Änderung an Zeit oder Wiederholung.
 * Die Zeiten stehen in der Familien-Zeitzone, damit die Uhrzeit über die Zeitumstellung gleich bleibt.
 */
fun SeriesContent.toGraph(timeZone: String, old: SeriesContent? = null): JsonObject = buildJsonObject {
    val c = this@toGraph
    if (old == null || old.title != c.title) put("subject", c.title)
    if (old == null || old.location != c.location) putJsonObject("location") { put("displayName", c.location ?: "") }
    if (old == null || old.notes != c.notes) {
        putJsonObject("body") {
            put("contentType", "text")
            put("content", c.notes ?: "")
        }
    }
    if (old != null && old.sameSchedule(c)) return@buildJsonObject
    put("isAllDay", c.allDay)
    putJsonObject("start") { put("dateTime", c.start.format(localFmt)); put("timeZone", timeZone) }
    putJsonObject("end") { put("dateTime", c.end.format(localFmt)); put("timeZone", timeZone) }
    val r = c.rule ?: return@buildJsonObject
    putJsonObject("recurrence") {
        putJsonObject("pattern") {
            put("interval", r.interval)
            when (r.freq) {
                Freq.DAILY -> put("type", "daily")
                Freq.WEEKLY -> {
                    put("type", "weekly")
                    put("firstDayOfWeek", "monday")
                    putJsonArray("daysOfWeek") { r.weekdays.sorted().forEach { add(it.name.lowercase()) } }
                }
                Freq.MONTHLY -> {
                    put("type", "absoluteMonthly")
                    put("dayOfMonth", c.start.dayOfMonth)
                }
                Freq.YEARLY -> {
                    put("type", "absoluteYearly")
                    put("month", c.start.monthValue)
                    put("dayOfMonth", c.start.dayOfMonth)
                }
            }
        }
        putJsonObject("range") {
            put("type", if (r.until != null) "endDate" else "noEnd")
            put("startDate", c.start.toLocalDate().toString())
            r.until?.let { put("endDate", it.toString()) }
            put("recurrenceTimeZone", timeZone)
        }
    }
}

/** Wiederholung einer Outlook-Serie; null, wenn die App sie nicht darstellen kann (z. B. „jeden 2. Dienstag im Monat“). */
fun ruleFromGraph(master: JsonObject, start: LocalDate): Rule? {
    val rec = master["recurrence"] as? JsonObject ?: return null
    val p = rec["pattern"] as? JsonObject ?: return null
    val range = rec["range"] as? JsonObject ?: return null
    fun int(key: String) = (p[key] as? JsonPrimitive)?.intOrNull
    val until = when (range.str("type")) {
        "noEnd" -> null
        "endDate" -> range.str("endDate")?.takeIf { it != NO_DATE }?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: return null
        else -> return null
    }
    val interval = int("interval") ?: 1
    return when (p.str("type")) {
        "daily" -> Rule(Freq.DAILY, interval, emptySet(), until)
        "weekly" -> {
            val days = p["daysOfWeek"]?.jsonArray.orEmpty()
                .mapNotNull { d -> runCatching { DayOfWeek.valueOf(d.jsonPrimitive.content.uppercase()) }.getOrNull() }.toSet()
            // Bei „alle 2 Wochen“ zählt, wo die Woche beginnt. Mit nur einem Tag ist es egal.
            if (interval > 1 && days.size > 1 && p.str("firstDayOfWeek") != "monday") null
            else Rule(Freq.WEEKLY, interval, days.ifEmpty { setOf(start.dayOfWeek) }, until)
        }
        "absoluteMonthly" -> Rule(Freq.MONTHLY, interval, emptySet(), until).takeIf { int("dayOfMonth") == start.dayOfMonth }
        "absoluteYearly" -> Rule(Freq.YEARLY, interval, emptySet(), until)
            .takeIf { int("dayOfMonth") == start.dayOfMonth && int("month") == start.monthValue }
        else -> null
    }
}

fun GraphEvent.toSeriesContent(master: JsonObject, zone: ZoneId): SeriesContent {
    val s = start.atZone(zone).toLocalDateTime()
    return SeriesContent(title, location, notes, s, end.atZone(zone).toLocalDateTime(), allDay, ruleFromGraph(master, s.toLocalDate()))
}
