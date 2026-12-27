package io.github.satiety83.familienkalender

import com.zaxxer.hikari.HikariConfig
import com.zaxxer.hikari.HikariDataSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.slf4j.LoggerFactory
import java.sql.Connection
import java.sql.ResultSet
import java.sql.SQLException
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private val SCHEMA = """
    CREATE SEQUENCE IF NOT EXISTS rev_seq;

    CREATE TABLE IF NOT EXISTS persons (
        id          UUID PRIMARY KEY,
        name        TEXT NOT NULL,
        color       TEXT NOT NULL,
        email       TEXT,
        sort_order  INT NOT NULL DEFAULT 0,
        rev         BIGINT NOT NULL DEFAULT 0
    );

    CREATE TABLE IF NOT EXISTS events (
        id           UUID PRIMARY KEY,
        person_id    UUID NOT NULL REFERENCES persons(id) ON DELETE CASCADE,
        title        TEXT NOT NULL,
        location     TEXT,
        notes        TEXT,
        start_at     TIMESTAMPTZ NOT NULL,
        end_at       TIMESTAMPTZ NOT NULL,
        all_day      BOOLEAN NOT NULL DEFAULT FALSE,
        graph_id     TEXT,
        change_key   TEXT,
        is_recurring BOOLEAN NOT NULL DEFAULT FALSE,
        sync_state   TEXT NOT NULL DEFAULT 'LOCAL',
        body_dirty   BOOLEAN NOT NULL DEFAULT FALSE,
        deleted      BOOLEAN NOT NULL DEFAULT FALSE,
        rev          BIGINT NOT NULL DEFAULT 0
    );

    CREATE UNIQUE INDEX IF NOT EXISTS events_graph_idx ON events(person_id, graph_id) WHERE graph_id IS NOT NULL;

    -- Termin für mehrere Personen: je Person eine Zeile (eigene Outlook-Kopie), verbunden über group_id.
    ALTER TABLE events ADD COLUMN IF NOT EXISTS group_id UUID;
    CREATE INDEX IF NOT EXISTS events_group_idx ON events(group_id) WHERE group_id IS NOT NULL;
    CREATE INDEX IF NOT EXISTS events_range_idx ON events(start_at, end_at);

    CREATE TABLE IF NOT EXISTS sync_state (
        person_id    UUID PRIMARY KEY REFERENCES persons(id) ON DELETE CASCADE,
        delta_link   TEXT,
        full_sync_at TIMESTAMPTZ,
        last_sync    TIMESTAMPTZ,
        last_error   TEXT
    );

    -- Geräte, auf denen sich eine Person angemeldet hat (nur der Hash des Schlüssels).
    CREATE TABLE IF NOT EXISTS devices (
        id           UUID PRIMARY KEY,
        person_id    UUID NOT NULL REFERENCES persons(id) ON DELETE CASCADE,
        name         TEXT NOT NULL,
        token_hash   TEXT NOT NULL UNIQUE,
        created_at   TIMESTAMPTZ NOT NULL DEFAULT now(),
        last_seen    TIMESTAMPTZ NOT NULL DEFAULT now()
    );

    -- Terminserien aus der App. Mit graph_id liegt die Serie in Outlook, sonst rechnet der Server die Termine aus.
    CREATE TABLE IF NOT EXISTS series (
        id             UUID PRIMARY KEY,
        person_id      UUID NOT NULL REFERENCES persons(id) ON DELETE CASCADE,
        group_id       UUID NOT NULL,
        graph_id       TEXT,
        title          TEXT NOT NULL,
        location       TEXT,
        notes          TEXT,
        start_local    TIMESTAMP NOT NULL,
        end_local      TIMESTAMP NOT NULL,
        all_day        BOOLEAN NOT NULL,
        freq           TEXT,
        every          INT NOT NULL DEFAULT 1,
        weekdays       TEXT NOT NULL DEFAULT '',
        until          DATE,
        expanded_until DATE
    );
    CREATE INDEX IF NOT EXISTS series_group_idx ON series(group_id);

    ALTER TABLE events ADD COLUMN IF NOT EXISTS series_id UUID REFERENCES series(id) ON DELETE CASCADE;
    ALTER TABLE events ADD COLUMN IF NOT EXISTS master_id TEXT;
    CREATE INDEX IF NOT EXISTS events_series_idx ON events(series_id) WHERE series_id IS NOT NULL;
    CREATE INDEX IF NOT EXISTS events_master_idx ON events(person_id, master_id) WHERE master_id IS NOT NULL;

    -- Kopie nur zur Info: Name(n) derer, die dabei sind. Steht in Outlook vor dem Titel.
    ALTER TABLE events ADD COLUMN IF NOT EXISTS info_from TEXT;
    ALTER TABLE series ADD COLUMN IF NOT EXISTS info_from TEXT;

    CREATE TABLE IF NOT EXISTS birthdays (
        id    UUID PRIMARY KEY,
        name  TEXT NOT NULL,
        month INT NOT NULL,
        day   INT NOT NULL,
        year  INT
    )
""".trimIndent()

class Db(cfg: Config) {
    private val log = LoggerFactory.getLogger(Db::class.java)

    private val ds = HikariDataSource(HikariConfig().apply {
        jdbcUrl = cfg.dbUrl
        username = cfg.dbUser
        password = cfg.dbPassword
        maximumPoolSize = 6
        // Beim Start nicht abbrechen, falls die Datenbank noch hochfährt.
        initializationFailTimeout = -1
    })

    suspend fun <T> tx(block: (Connection) -> T): T = withContext(Dispatchers.IO) {
        ds.connection.use { c ->
            c.autoCommit = false
            try {
                block(c).also { c.commit() }
            } catch (e: Throwable) {
                c.rollback()
                throw e
            }
        }
    }

    suspend fun migrate() {
        var attempt = 0
        while (true) {
            try {
                tx { c ->
                    c.createStatement().use { st ->
                        SCHEMA.split(";").map { it.trim() }.filter { it.isNotEmpty() }.forEach { st.execute(it) }
                    }
                }
                log.info("Datenbank bereit")
                return
            } catch (e: SQLException) {
                attempt++
                if (attempt > 30) throw e
                log.warn("Datenbank noch nicht erreichbar ({}), neuer Versuch in 2 s", e.message)
                delay(2000)
            }
        }
    }
}

// ---------- JDBC-Hilfen ----------

internal fun ts(i: Instant): OffsetDateTime = OffsetDateTime.ofInstant(i, ZoneOffset.UTC)

private fun ResultSet.instant(col: String): Instant = getObject(col, OffsetDateTime::class.java).toInstant()
private fun ResultSet.instantOrNull(col: String): Instant? = getObject(col, OffsetDateTime::class.java)?.toInstant()
private fun ResultSet.uuid(col: String): UUID = getObject(col, UUID::class.java)

internal fun ResultSet.toPerson() = PersonRow(
    id = uuid("id"),
    name = getString("name"),
    color = getString("color"),
    email = getString("email"),
    sortOrder = getInt("sort_order"),
)

internal fun ResultSet.toDevice() = DeviceRow(
    id = uuid("id"),
    personId = uuid("person_id"),
    name = getString("name"),
    createdAt = instant("created_at"),
    lastSeen = instant("last_seen"),
)

internal fun ResultSet.toEvent() = EventRow(
    id = uuid("id"),
    personId = uuid("person_id"),
    title = getString("title"),
    location = getString("location"),
    notes = getString("notes"),
    start = instant("start_at"),
    end = instant("end_at"),
    allDay = getBoolean("all_day"),
    graphId = getString("graph_id"),
    changeKey = getString("change_key"),
    recurring = getBoolean("is_recurring"),
    syncState = getString("sync_state"),
    bodyDirty = getBoolean("body_dirty"),
    rev = getLong("rev"),
    groupId = getObject("group_id", UUID::class.java),
    seriesId = getObject("series_id", UUID::class.java),
    masterId = getString("master_id"),
    infoFrom = getString("info_from"),
)

internal fun ResultSet.toSyncState() = SyncStateRow(
    deltaLink = getString("delta_link"),
    fullSyncAt = instantOrNull("full_sync_at"),
)

private fun java.sql.PreparedStatement.bind(args: Array<out Any?>) {
    args.forEachIndexed { i, a ->
        when (a) {
            null -> setNull(i + 1, java.sql.Types.NULL)
            is Instant -> setObject(i + 1, ts(a))
            else -> setObject(i + 1, a)
        }
    }
}

internal fun <T> Connection.query(sql: String, vararg args: Any?, map: (ResultSet) -> T): List<T> =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeQuery().use { rs ->
            buildList { while (rs.next()) add(map(rs)) }
        }
    }

internal fun Connection.exec(sql: String, vararg args: Any?): Int =
    prepareStatement(sql).use { ps ->
        ps.bind(args)
        ps.executeUpdate()
    }

/** Jede Änderung bekommt eine neue Revisionsnummer, damit die App Änderungen günstig erkennen kann. */
internal fun Connection.nextRev(): Long =
    query("SELECT nextval('rev_seq')") { it.getLong(1) }.first()
