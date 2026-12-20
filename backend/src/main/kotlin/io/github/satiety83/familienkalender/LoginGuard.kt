package io.github.satiety83.familienkalender

import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.header
import org.slf4j.LoggerFactory
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap

/**
 * Schutz gegen Durchprobieren des Familien-Codes: Nach [maxFailures] falschen Versuchen innerhalb von
 * [window] wird die Adresse für [block] gesperrt (auch für den richtigen Code). Damit sind auch kurze
 * Codes übers Internet praktisch nicht zu erraten.
 */
class LoginGuard(
    private val maxFailures: Int = 10,
    private val window: Duration = Duration.ofMinutes(15),
    private val block: Duration = Duration.ofMinutes(15),
) {
    private class Entry(var count: Int, var windowStart: Long, var blockedUntil: Long = 0)

    private val log = LoggerFactory.getLogger(LoginGuard::class.java)
    private val entries = ConcurrentHashMap<String, Entry>()

    /** Adresse des Geräts. Hinter dem Reverse Proxy der letzte Eintrag in X-Forwarded-For (den setzt der Proxy). */
    fun clientOf(call: ApplicationCall): String =
        call.request.header("X-Forwarded-For")?.split(',')?.lastOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: call.request.local.remoteAddress

    /** Verbleibende Sperrzeit in Sekunden, 0 wenn nicht gesperrt. */
    fun blockedSeconds(client: String): Long {
        val e = entries[client] ?: return 0
        val left = e.blockedUntil - System.currentTimeMillis()
        return if (left > 0) (left + 999) / 1000 else 0
    }

    fun failure(client: String) {
        val now = System.currentTimeMillis()
        val e = entries.compute(client) { _, old ->
            if (old == null || now - old.windowStart > window.toMillis()) Entry(1, now, old?.blockedUntil ?: 0)
            else old.also { it.count++ }
        }!!
        if (e.count >= maxFailures && e.blockedUntil <= now) {
            e.blockedUntil = now + block.toMillis()
            e.count = 0
            e.windowStart = now
            log.warn("{} falsche Familien-Codes von {}: für {} Minuten gesperrt", maxFailures, client, block.toMinutes())
        }
        if (entries.size > 10_000) entries.entries.removeIf { now - it.value.windowStart > window.toMillis() && it.value.blockedUntil < now }
    }

    fun success(client: String) {
        entries.remove(client)
    }
}
