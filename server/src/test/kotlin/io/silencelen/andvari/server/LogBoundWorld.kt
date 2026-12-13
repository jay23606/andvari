package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.LogPage
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.sqlite.ProgressHandler
import java.sql.Connection
import java.sql.DriverManager
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.assertEquals

/** Everything a vault's rows hold that an append could change, read in one snapshot: compared whole. */
data class LogBoundStored(
    val frames: List<String>,
    val vault: Map<String, Any?>,
    val grants: List<Map<String, Any?>>,
    val rev: Long,
)

/**
 * A shared vault whose members went every way the log knows, and the seq that cut each of them off, as the test saw
 * the server store it:
 * - [alice] removed;
 * - [bob] left;
 * - [carol] left while the vault was deleted (in its grace), and the vault then restored;
 * - [dave] removed, added again, given another role, and removed again;
 * - [churn] an active member whose role the owner keeps changing (the entries that grow the log after the exits).
 */
class LogBoundExits(
    val v: SharedVault, val owner: Me, val alice: Me, val bob: Me, val carol: Me, val dave: Me, val churn: Me,
    val cut: Map<String, Long>,
    /** The frame of [bob]'s leave, as he posted it. */
    val bobLeave: String,
    /** At each step that sets or clears a cut-off: (what, the cut-off expected, the stored cut-off read right after). */
    val observed: List<Triple<String, Long?, Long?>>,
) {
    val cutOff: List<Me> get() = listOf(alice, bob, carol, dave)
}

/**
 * One server for one test, set up, on a clock the test holds, driven through its real routes. The rate limits are
 * emptied before every append the test makes, so that a long log can be built quickly; nothing here touches a row the
 * server writes. Nothing here names a change: those names are in [LogBoundSeam].
 */
class LogBoundWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    private val roles = HashMap<String, MemberRole>()

    suspend fun member(email: String): Me = Flow.member(c, s, email)

    /** A shared vault created by [owner] through the log route. */
    suspend fun vault(owner: Me): SharedVault {
        s.limiter.clear()
        return SharedVault(c, s, owner).create()
    }

    /** The owner adds [m] (a connection first, as a link would make it). */
    suspend fun add(v: SharedVault, m: Me, role: MemberRole = MemberRole.WRITER) {
        s.limiter.clear()
        v.add(m, role)
        roles[v.vaultId + m.userId] = role
    }

    /** The signed frame of [e] by [me]. The signature is deterministic, so the same entry gives the same frame. */
    fun frameOf(v: SharedVault, me: Me, e: LogEntry): String = v.sign(me, e)

    /** `POST /vaults/{vaultId}/log` with [frame] as it is: the raw answer. The vault's tracked head is not moved. */
    suspend fun post(v: SharedVault, me: Me, frame: String, side: String = ""): HttpResponse {
        s.limiter.clear()
        return c.call(HttpMethod.Post, "/api/v1/vaults/${v.vaultId}/log", """{"entry":"$frame"$side}""", me.token)
    }

    /** [post], which must answer 200; the vault's tracked head moves to the answer's. Returns [frame]. */
    suspend fun ok(v: SharedVault, me: Me, frame: String, side: String = ""): String {
        val r = post(v, me, frame, side)
        assertEquals(200, r.status.value, r.bodyAsText())
        val a = WireJson.json.decodeFromString(LogAppendResponse.serializer(), r.bodyAsText())
        v.seq = a.head.seq
        v.head = a.head.hash
        v.lastAt = a.head.at
        return frame
    }

    /** The next role change of [m] in [v] (writer and reader in turn), signed by the owner; not posted. */
    fun nextRole(v: SharedVault, m: Me): Pair<String, MemberRole> {
        val now = roles[v.vaultId + m.userId] ?: MemberRole.WRITER
        val to = if (now == MemberRole.WRITER) MemberRole.READER else MemberRole.WRITER
        return frameOf(v, v.owner, LogEntry.Role(v.vaultId, v.next, v.head, v.owner.userId, v.at, m.userId, to)) to to
    }

    /** The owner changes [m]'s role once; returns the frame. */
    suspend fun role(v: SharedVault, m: Me): String {
        val (frame, to) = nextRole(v, m)
        ok(v, v.owner, frame)
        roles[v.vaultId + m.userId] = to
        return frame
    }

    /** Record that a posted [nextRole] frame was stored (for a caller that posted it with [post]). */
    fun roleStored(v: SharedVault, m: Me, to: MemberRole) { roles[v.vaultId + m.userId] = to }

    /** [n] role changes of [m], one after another. */
    suspend fun churn(v: SharedVault, m: Me, n: Int) { repeat(n) { role(v, m) } }

    suspend fun remove(v: SharedVault, m: Me): String =
        ok(v, v.owner, frameOf(v, v.owner, LogEntry.Remove(v.vaultId, v.next, v.head, v.owner.userId, v.at, m.userId)))

    /** [m] leaves, signed with its own key; returns the frame. */
    suspend fun leave(v: SharedVault, m: Me): String =
        ok(v, m, frameOf(v, m, LogEntry.Leave(v.vaultId, v.next, v.head, m.userId, v.at)))

    /** The owner adds [m] again, as a writer, with a fresh grant. */
    suspend fun reAdd(v: SharedVault, m: Me) {
        ok(v, v.owner, frameOf(v, v.owner, LogEntry.Add(v.vaultId, v.next, v.head, v.owner.userId, v.at, m.userId, m.identity.identityPubB64, MemberRole.WRITER, randomText(16))), ""","grant":"AAAA"""")
        roles[v.vaultId + m.userId] = MemberRole.WRITER
    }

    /** The owner deletes the vault (its grace starts); returns the delete's id. */
    suspend fun delete(v: SharedVault): String {
        val id = randomText(16)
        ok(v, v.owner, frameOf(v, v.owner, LogEntry.Delete(v.vaultId, v.next, v.head, v.owner.userId, v.at, id)))
        return id
    }

    suspend fun restore(v: SharedVault, deleteId: String) {
        ok(v, v.owner, frameOf(v, v.owner, LogEntry.Restore(v.vaultId, v.next, v.head, v.owner.userId, v.at, deleteId)))
    }

    /** The world of [LogBoundExits]: every way out, then [churnAfter] role changes of the active member. */
    suspend fun exits(churnAfter: Int = 8): LogBoundExits {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val dave = member("dave@example.com")
        val churn = member("churn@example.com")
        val v = vault(owner)
        for (m in listOf(alice, bob, carol, dave, churn)) add(v, m)
        val cut = LinkedHashMap<String, Long>()
        val observed = ArrayList<Triple<String, Long?, Long?>>()
        fun look(what: String, m: Me, expected: Long?) {
            observed += Triple(what, expected, s.db.read { db -> LogBoundSeam.storedCutOff(db, v.vaultId, m.userId) })
        }

        remove(v, alice)
        cut[alice.email] = v.seq
        look("alice removed", alice, v.seq)
        val bobLeave = leave(v, bob)
        cut[bob.email] = v.seq
        look("bob left", bob, v.seq)

        remove(v, dave)
        look("dave removed the first time", dave, v.seq)
        reAdd(v, dave)
        look("dave added again", dave, null)
        role(v, dave)
        remove(v, dave)
        cut[dave.email] = v.seq
        look("dave removed the second time", dave, v.seq)

        val deleteId = delete(v)
        look("carol, her grant revoked by the delete", carol, null)
        leave(v, carol)
        cut[carol.email] = v.seq
        look("carol left in the grace", carol, v.seq)
        restore(v, deleteId)
        look("carol after the restore", carol, cut[carol.email])
        look("the owner after the restore", owner, null)

        churn(v, churn, churnAfter)
        return LogBoundExits(v, owner, alice, bob, carol, dave, churn, cut, bobLeave, observed)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Reading what is stored (straight from the tables, never through the server's own log code)
    // ---------------------------------------------------------------------------------------------------------------

    fun frames(vaultId: String): List<String> = s.db.read { db ->
        db.queryAll("SELECT frame FROM vault_log WHERE vaultId=? ORDER BY seq", vaultId) { it.getString(1) }
    }

    /** The count the cap reads, in [LogBoundSeam.CAP_UNIT], over every stored frame of [vaultId]. */
    fun used(vaultId: String): Long = frames(vaultId).sumOf { LogBoundSeam.weight(it) }

    fun headAt(vaultId: String, seq: Long): LogHead = s.db.read { db ->
        db.queryOne("SELECT seq,hash,at FROM vault_log WHERE vaultId=? AND seq=?", vaultId, seq) { LogHead(it.getLong(1), it.getString(2), it.getLong(3)) }!!
    }

    fun stored(vaultId: String): LogBoundStored = s.db.read { db ->
        LogBoundStored(
            db.queryAll("SELECT frame FROM vault_log WHERE vaultId=? ORDER BY seq", vaultId) { it.getString(1) },
            db.queryOne("SELECT * FROM vaults WHERE vaultId=?", vaultId) { rs -> columns(rs) }!!,
            db.queryAll("SELECT * FROM grants ORDER BY vaultId, userId") { rs -> columns(rs) },
            currentRev(db),
        )
    }

    private fun columns(rs: java.sql.ResultSet): Map<String, Any?> {
        val md = rs.metaData
        return (1..md.columnCount).associate { md.getColumnName(it) to rs.getObject(it) }
    }

    fun storedCutOff(vaultId: String, userId: String): Long? = s.db.read { db -> LogBoundSeam.storedCutOff(db, vaultId, userId) }

    /** The cut-off as the server finds it today, by reading the log: kept here as the answer every change must equal. */
    fun todayCutOff(vaultId: String, userId: String): Long? = s.db.read { db -> todayCutOff(db, vaultId, userId) }

    // ---------------------------------------------------------------------------------------------------------------
    // Requests
    // ---------------------------------------------------------------------------------------------------------------

    /** `GET /vaults/{vaultId}/log`, from the genesis or after [after]: the raw answer. */
    suspend fun fetch(me: Me, vaultId: String, after: Long? = null, token: String = me.token): HttpResponse {
        s.limiter.clear()
        return c.call(HttpMethod.Get, "/api/v1/vaults/$vaultId/log" + (after?.let { "?after=$it" } ?: ""), token = token)
    }

    suspend fun page(me: Me, vaultId: String, after: Long? = null): LogPage {
        val r = fetch(me, vaultId, after)
        assertEquals(200, r.status.value, "${me.email} reads the log: ${r.bodyAsText()}")
        return WireJson.json.decodeFromString(LogPage.serializer(), r.bodyAsText())
    }

    /** Every entry the caller may read, page by page. */
    suspend fun wholeLog(me: Me, vaultId: String): Pair<List<String>, LogPage> {
        val out = ArrayList<String>()
        var after: Long? = null
        while (true) {
            val p = page(me, vaultId, after)
            out += p.entries
            val last = (after ?: -1L) + p.entries.size
            if (p.entries.isEmpty() || last >= p.head.seq) return out to p
            after = last
        }
    }

    /** [me]'s pull since [since], parsed. */
    suspend fun pull(me: Me, since: Long): JsonObject {
        s.limiter.clear()
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=$since", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject
    }

    fun revOf(pull: JsonObject): Long = pull["rev"]!!.jsonPrimitive.long

    fun itemsOf(pull: JsonObject, vaultId: String): Int =
        pull["items"]!!.jsonArray.count { it.jsonObject["vaultId"]!!.jsonPrimitive.content == vaultId }

    fun roleOf(pull: JsonObject, vaultId: String): String? =
        pull["grants"]!!.jsonArray.map { it.jsonObject }.firstOrNull { it["vaultId"]!!.jsonPrimitive.content == vaultId }?.get("role")?.jsonPrimitive?.content

    // ---------------------------------------------------------------------------------------------------------------
    // The work the database does
    // ---------------------------------------------------------------------------------------------------------------

    /**
     * The steps SQLite's engine runs on the server's one connection while [block] runs, counted by SQLite's own progress
     * handler, called once per engine step. Scanning a table costs at least one step per row visited; a lookup by key
     * costs the same however many rows the table holds. Only the request under test runs while this counts (the test
     * drives one request at a time, and the background workers are off).
     */
    suspend fun steps(block: suspend () -> Unit): Long {
        val n = AtomicLong()
        val handler = object : ProgressHandler() {
            override fun progress(): Int {
                n.incrementAndGet()
                return 0
            }
        }
        s.db.read { db -> ProgressHandler.setHandler(db, 1, handler) }
        try {
            block()
        } finally {
            s.db.read { db -> ProgressHandler.clearHandler(db) }
        }
        return n.get()
    }

    /** Control: the steps of a query that scans the whole log of [vaultId] (today's search for an account's leave). */
    suspend fun scanSteps(vaultId: String, userId: String): Long = steps {
        s.db.read { db -> db.queryOne("SELECT MAX(seq) FROM vault_log WHERE vaultId=? AND kind='leave' AND actor=?", vaultId, userId) { it.getLong(1) } }
    }
}

/** A random text of [n] random bytes, made at run time. */
fun randomText(n: Int): String = Bytes.toB64(TestKit.crypto.randomBytes(n))

/**
 * The cut-off of [userId] in [vaultId] exactly as the server finds it today, by reading the log in [db]: the larger of
 * the account's own latest `leave` and the latest `remove` that names it; null when there is neither. The tests hold
 * every change to this answer.
 */
fun todayCutOff(db: Connection, vaultId: String, userId: String): Long? {
    val leave = db.queryOne("SELECT MAX(seq) FROM vault_log WHERE vaultId=? AND kind='leave' AND actor=?", vaultId, userId) { rs ->
        rs.getLong(1).let { if (rs.wasNull()) null else it }
    }
    val removes = db.queryAll("SELECT seq,frame FROM vault_log WHERE vaultId=? AND kind='remove' ORDER BY seq DESC", vaultId) { it.getLong(1) to it.getString(2) }
    val remove = removes.firstOrNull { (_, f) ->
        (VaultLog.parse(TestKit.crypto, Bytes.fromB64(f)).valueOrNull()?.entry as? LogEntry.Remove)?.member == userId
    }?.first
    return listOfNotNull(leave, remove).maxOrNull()
}

/** A database file read with a connection of its own. */
fun <T> rawDb(path: String, block: (Connection) -> T): T = DriverManager.getConnection("jdbc:sqlite:$path").use(block)

/** One test on a fresh server (set up unless [setUp] is false) whose clock starts at a fixed time. */
fun logBoundTest(config: Config = TestKit.config(), setUp: Boolean = true, body: suspend LogBoundWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(config, clock)
    application { andvariModule(s) }
    if (setUp) Flow.finishSetup(client, s)
    LogBoundWorld(s, clock, client).body()
}
