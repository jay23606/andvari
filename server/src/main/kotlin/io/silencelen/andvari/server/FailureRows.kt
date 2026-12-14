package io.silencelen.andvari.server

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The failures of callers who proved nothing (a sign-in or a kit check without a valid proof, a wrong sign-up code, a
 * wrong recovery request code), counted instead of written one audit row each. One row each, every one in a
 * transaction of its own under the database's one lock and kept a year, let one caller write rows as fast as its rate
 * budgets allowed. Now each failure is noted in memory ([note]) under its kind and the caller's WIDEST key (the /48 of an
 * IPv6 caller, the address of an IPv4 one: [widestCallerKey]), so moving between the /64s of a /48 makes no more rows;
 * [flush] writes one row per kind and caller with the count in its `meta` (`count=N`, read by [countOf]) and the
 * caller's key as its address. The server's background work flushes once a [PERIOD_MS], so a kind leaves about one row
 * per caller and period, whatever the flood. The row names no account: a member's address and an unknown one leave the
 * same record. Events of a caller who proved something (a session, the password) are still written one by one.
 *
 * A note never touches the database: it is made on the request, often inside the route's own transaction. At most
 * [MAX_KEYS] callers are held; a failure of a new caller past that is added to one count per kind, kept in memory and
 * written at the next flush with no address, so the memory stays bounded and no failure goes unrecorded. When the
 * counting is full or a count is older than [PERIOD_MS], the note asks the background work to flush now ([awaitDue]).
 * The only writes are [flush]: the background work, the server's stop, and tests. A crash loses the counts not yet
 * written.
 */
class FailureRows(private val db: Db, private val audit: Audit, private val clock: Clock) {
    private class Entry(val kind: String, val key: String, val periodStart: Long) {
        var count: Long = 0
    }

    private val lock = Any()
    private val entries = HashMap<String, Entry>()

    /** Failures of callers past [MAX_KEYS], one count per kind, written at the next [flush] with no address. */
    private val overflow = HashMap<String, Long>()

    /** A note's request for a flush now; holds at most one, however many notes ask. */
    private val due = Channel<Unit>(Channel.CONFLATED)

    /** Counts one failure of [kind] by the caller [ip], in memory only. */
    fun note(kind: String, ip: String) {
        val key = widestCallerKey(ip)
        val id = "$kind|$key"
        val now = clock.now()
        val flushNow = synchronized(lock) {
            val held = entries[id]
            when {
                held != null -> {
                    held.count++
                    now - held.periodStart >= PERIOD_MS
                }
                entries.size >= MAX_KEYS -> {
                    overflow[kind] = (overflow[kind] ?: 0L) + 1
                    true
                }
                else -> {
                    entries[id] = Entry(kind, key, now).also { it.count = 1 }
                    false
                }
            }
        }
        if (flushNow) due.trySend(Unit)
    }

    /**
     * For the background work: waits until a note asks for a flush ([note]) or [timeoutMs] passes, whichever is first.
     */
    suspend fun awaitDue(timeoutMs: Long) {
        withTimeoutOrNull(timeoutMs) { due.receive() }
    }

    /** Writes every count not yet on record, one row per kind and caller (and one per kind past the bound), and starts afresh. */
    fun flush() {
        val (rows, over) = synchronized(lock) {
            val r = entries.values.filter { it.count > 0 }
            val o = overflow.filterValues { it > 0 }
            entries.clear()
            overflow.clear()
            r to o
        }
        if (rows.isEmpty() && over.isEmpty()) return
        db.tx { c ->
            // `type` is the name the audit kinds' source scan reads as a kind passed on (each one comes from a note).
            for (e in rows) {
                val type = e.kind
                audit.on(c, type, null, null, e.key, "$COUNT_META${e.count}")
            }
            for ((type, n) in over) audit.on(c, type, null, null, null, "$COUNT_META$n")
        }
    }

    /** Callers the counting holds now. */
    fun size(): Int = synchronized(lock) { entries.size }

    companion object {
        /** The counting period, and how often the server's background work flushes. */
        const val PERIOD_MS = 10 * Clock.MINUTE_MS

        /** The most callers held at once. */
        const val MAX_KEYS = 10_000

        private const val COUNT_META = "count="
        private val COUNT = Regex("""(?:^|[ ,])count=(\d{1,18})(?:$|[ ,])""")

        /** How many failures one row stands for: its `count=N`, or 1 for a row written for a single failure. */
        fun countOf(meta: String?): Long = meta?.let { m -> COUNT.find(m)?.groupValues?.get(1)?.toLongOrNull() } ?: 1
    }
}
