package io.github.satiety83.familienkalender

import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth
import java.util.UUID

/** Ein Geburtstag. Er steht nur in der App, nicht in Outlook. */
@Serializable
data class BirthdayDto(
    val id: String? = null,
    val name: String,
    val month: Int,
    val day: Int,
    /** Geburtsjahr; ohne wird kein Alter angezeigt. */
    val year: Int? = null,
) {
    fun validated(today: LocalDate): BirthdayDto {
        val n = name.trim()
        if (n.isEmpty() || n.length > 60) throw BadRequest("Name fehlt oder ist zu lang")
        if (year != null && year !in 1900..today.year) throw BadRequest("Das Geburtsjahr stimmt nicht")
        // Ohne Jahr ist der 29. Februar erlaubt.
        if (month !in 1..12 || day !in 1..YearMonth.of(year ?: 2000, month).lengthOfMonth()) throw BadRequest("Dieses Datum gibt es nicht")
        if (year != null && LocalDate.of(year, month, day).isAfter(today)) throw BadRequest("Das Geburtsdatum liegt in der Zukunft")
        return copy(name = n)
    }
}

class BirthdayRepo(private val db: Db) {
    suspend fun list(): List<BirthdayDto> = db.tx { c ->
        c.query("SELECT * FROM birthdays ORDER BY month, day, name") {
            BirthdayDto(it.getString("id"), it.getString("name"), it.getInt("month"), it.getInt("day"), it.getInt("year").takeUnless { _ -> it.wasNull() })
        }
    }

    suspend fun create(b: BirthdayDto): BirthdayDto = db.tx { c ->
        val id = UUID.randomUUID()
        c.exec("INSERT INTO birthdays (id, name, month, day, year) VALUES (?, ?, ?, ?, ?)", id, b.name, b.month, b.day, b.year)
        c.nextRev()
        b.copy(id = id.toString())
    }

    suspend fun update(id: UUID, b: BirthdayDto): BirthdayDto = db.tx { c ->
        if (c.exec("UPDATE birthdays SET name = ?, month = ?, day = ?, year = ? WHERE id = ?", b.name, b.month, b.day, b.year, id) == 0) {
            throw NotFound("Geburtstag nicht gefunden")
        }
        c.nextRev()
        b.copy(id = id.toString())
    }

    suspend fun delete(id: UUID) = db.tx { c ->
        if (c.exec("DELETE FROM birthdays WHERE id = ?", id) == 0) throw NotFound("Geburtstag nicht gefunden")
        c.nextRev()
    }
}
