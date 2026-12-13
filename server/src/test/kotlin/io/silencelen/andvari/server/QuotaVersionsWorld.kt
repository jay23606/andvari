package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.sql.Connection
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One kept version as the server stores it: which item, at which rev, and its blob's length. */
data class KeptVersion(val itemId: String, val rev: Long, val length: Long)

/**
 * One server, on a clock the test moves by hand, driven through its real routes. [op] is the operator account. People
 * made with [member] (or brought back with [adopt] after a restart) get a fresh access token on the same device whenever
 * [later] moves the clock (an access token lives one hour).
 *
 * The test's own recount of what an owner stores is [stored]: plain sums over the item rows, the kept versions and the
 * file rows of the vaults the owner owns. It reads stored data only and never calls the server's counting code, so a
 * test can hold the server's count ([counted], through the seam) against it.
 */
class QuotaVersionsWorld(val s: Services, val clock: MutableClock, val c: HttpClient, val op: Me) {
    private val people = ArrayList<Me>()

    suspend fun member(email: String): Me = Flow.member(c, s, email).also { people += it }

    /** Take people made before a restart: their sessions are in the database, so their tokens still work. */
    fun adopt(vararg who: Me) { people += who }

    /** Move the clock by [ms] and give every person (and the operator) a fresh access token on the same device. */
    fun later(ms: Long) {
        clock.advance(ms)
        for (me in people + op) {
            val token = s.db.tx { db -> s.sessions.issue(db, me.userId, me.deviceId, "linux", passwordLogin = true).accessToken }
            me.session = me.session!!.copy(accessToken = token)
        }
    }

    /** Live until [t] as a server does: the clock moves at most a day at a time, and the janitor's whole sweep runs after each move. */
    fun liveUntil(t: Long) {
        while (clock.now() < t) {
            later(minOf(Clock.DAY_MS, t - clock.now()))
            s.janitor.sweep(clock.now())
        }
    }

    /** A shared vault owned by [owner], with each of [others] added as [role]. Its id. */
    suspend fun sharedVault(owner: Me, vararg others: Me, role: MemberRole = MemberRole.WRITER): String =
        SharedVault(c, s, owner).create().also { v -> for (w in others) v.add(w, role) }.vaultId

    /** Set [me]'s own storage override to [accountBytes] (what `andvari admin quota` writes); null clears it. */
    fun setAccountBytes(me: Me, accountBytes: Long?) {
        s.db.tx { db -> db.exec("UPDATE users SET quotaAccountBytes=? WHERE userId=?", accountBytes, me.userId) }
    }

    /** The limit [me]'s counted bytes are checked against now. */
    fun limitOf(me: Me): Long = QuotaVersionsSeam.countedLimit(s.db.read { db -> s.policy.quotaOf(db, me.userId).accountBytes })

    /** A blob of [n] characters, all [ch]. */
    fun text(ch: Char, n: Long): String = ch.toString().repeat(n.toInt())

    fun putJson(vaultId: String, itemId: String, base: Long, blob: String): String =
        """{"mutationId":"${uuid()}","op":"put","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":$base,"item":{"formatVersion":2,"attachmentIds":[],"blob":"$blob"}}"""

    fun deleteJson(vaultId: String, itemId: String, base: Long): String =
        """{"mutationId":"${uuid()}","op":"delete","itemId":"$itemId","vaultId":"$vaultId","baseItemRev":$base}"""

    /** One push of [mutations] (each a JSON object); it must be answered 200. The results in order. */
    suspend fun push(me: Me, vararg mutations: String): List<MutationResult> {
        val r = c.call(HttpMethod.Post, "/api/v1/sync/push", mutations.joinToString(",", """{"mutations":[""", "]}"), me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(PushResponse.serializer(), r.bodyAsText()).results
    }

    /** One `put` of [itemId] with [blob]: the single result. */
    suspend fun put(me: Me, vaultId: String, itemId: String, base: Long, blob: String): MutationResult =
        push(me, putJson(vaultId, itemId, base, blob)).single()

    /** A put that must be applied: its new rev. */
    suspend fun save(me: Me, vaultId: String, itemId: String, base: Long, blob: String): Long {
        val r = put(me, vaultId, itemId, base, blob)
        assertEquals(MutationStatus.APPLIED, r.status, "the save is applied: ${r.reason}")
        return r.newItemRev!!
    }

    /** A move into the trash that must be applied: the tombstone's rev. */
    suspend fun delete(me: Me, vaultId: String, itemId: String, base: Long): Long {
        val r = push(me, deleteJson(vaultId, itemId, base)).single()
        assertEquals(MutationStatus.APPLIED, r.status, "the delete is applied: ${r.reason}")
        return r.newItemRev!!
    }

    /** `POST /items/{itemId}/restore` with [blob]: the raw answer. */
    suspend fun restore(me: Me, itemId: String, blob: String): HttpResponse =
        c.call(HttpMethod.Post, "/api/v1/items/$itemId/restore", """{"formatVersion":2,"attachmentIds":[],"blob":"$blob"}""", me.token)

    /** "Delete forever" (`POST /items/{itemId}/purge`): the raw answer. */
    suspend fun deleteForever(me: Me, itemId: String): HttpResponse = c.call(HttpMethod.Post, "/api/v1/items/$itemId/purge", null, me.token)

    /** A file of [cipher] stored bytes for [itemId] in [vaultId]: the raw answer of the upload, and the id it used. */
    suspend fun send(me: Me, vaultId: String, itemId: String, cipher: Int): Pair<HttpResponse, String> {
        val id = uuid()
        return c.upload(me.token, id, vaultId, itemId, attachmentBytes(cipher)) to id
    }

    /** The server's count for [owner] (through the seam), in one snapshot. */
    fun counted(owner: Me): Long = s.db.read { db -> QuotaVersionsSeam.countedBytes(db, owner.userId) }

    /** The test's own recount of what [owner] stores: live blobs, kept versions and files, in the vaults it owns. */
    fun stored(owner: Me): Long = s.db.read { db -> storedBytes(db, owner.userId) }

    /** The meter [me] is told on its own `GET /sync`: (used, limit). */
    suspend fun told(me: Me): Pair<Long, Long> {
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        return QuotaVersionsSeam.told(WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["quota"]!!.jsonObject)
    }

    /** The raw body of [me]'s own full `GET /sync`. */
    suspend fun syncText(me: Me): String {
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        return r.bodyAsText()
    }

    /** The meter on [who]'s row of the operator's `GET /admin/accounts`: (used, limit). */
    suspend fun operatorTold(who: Me): Pair<Long, Long> {
        val r = c.call(HttpMethod.Get, "/api/v1/admin/accounts", token = op.token)
        assertEquals(200, r.status.value, r.bodyAsText().take(300))
        val row = WireJson.json.parseToJsonElement(r.bodyAsText()).jsonArray.map { it.jsonObject }
            .single { it["userId"]!!.jsonPrimitive.content == who.userId }
        return QuotaVersionsSeam.told(row["quota"] as JsonObject)
    }

    /**
     * [owner]'s storage is [expected] bytes everywhere it is read: the test's own recount (which checks the test's
     * arithmetic), the server's count, and the meter the owner is told (with the limit in force).
     */
    suspend fun assertCount(owner: Me, expected: Long, what: String) {
        assertEquals(expected, stored(owner), "$what: what ${owner.email} stores (the test's own recount)")
        assertEquals(expected, counted(owner), "$what: the server's count for ${owner.email}")
        assertEquals(expected to limitOf(owner), told(owner), "$what: the meter ${owner.email} is told")
    }

    /** Every kept version on the server, in one snapshot. */
    fun keptVersions(): Set<KeptVersion> = s.db.read { db ->
        db.queryAll("SELECT itemId, rev, LENGTH(blob) FROM item_versions") { KeptVersion(it.getString(1), it.getLong(2), it.getLong(3)) }.toSet()
    }

    /** The kept versions of [itemId], oldest first. */
    fun keptVersionsOf(itemId: String): List<KeptVersion> = keptVersions().filter { it.itemId == itemId }.sortedBy { it.rev }

    /** Whatever the server stores for [itemId] in its item rows, or null. */
    fun storedRow(itemId: String): SyncItem? = s.db.read { db -> Items.byId(db, itemId) }

    /** The global rev now. */
    fun globalRev(): Long = s.db.read { currentRev(it) }

    /** Rows of the push journal, all devices. */
    fun journalRows(): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM mutations") }

    /** Rows of stored files, all vaults. */
    fun fileRows(): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM attachments") }

    /** Nothing that the server stores about items, versions and files differs from [before] ([snapshot]). */
    fun assertUnchanged(before: Snapshot, what: String) {
        val now = snapshot()
        assertEquals(before.items, now.items, "$what: no item row changed")
        assertEquals(before.versions, now.versions, "$what: no kept version was added or removed")
        assertEquals(before.files, now.files, "$what: no file row was added or removed")
        assertEquals(before.rev, now.rev, "$what: the global rev did not move")
    }

    /** What the server stores about items, versions and files, in one snapshot. */
    class Snapshot(val items: Set<List<Any?>>, val versions: Set<KeptVersion>, val files: Set<String>, val rev: Long)

    fun snapshot(): Snapshot = s.db.read { db ->
        Snapshot(
            db.queryAll("SELECT itemId, vaultId, rev, deleted, LENGTH(blob), blobSize FROM items") { rs -> (1..6).map { rs.getObject(it) } }.toSet(),
            db.queryAll("SELECT itemId, rev, LENGTH(blob) FROM item_versions") { KeptVersion(it.getString(1), it.getLong(2), it.getLong(3)) }.toSet(),
            db.queryAll("SELECT attachmentId FROM attachments") { it.getString(1) }.toSet(),
            currentRev(db),
        )
    }

    /** [r] is the quota refusal of a push mutation. */
    fun assertQuotaRefused(r: MutationResult, what: String) {
        assertEquals(MutationStatus.REJECTED, r.status, "$what: the push mutation is refused")
        assertEquals("quota_exceeded", r.reason, "$what: with the quota reason")
    }

    /** [r] is the quota refusal of a single-request route: 413 with the quota code. */
    suspend fun assertQuotaRefused(r: HttpResponse, what: String) {
        assertEquals(413, r.status.value, "$what: ${r.bodyAsText()}")
        assertEquals("quota_exceeded", r.errorCode(), "$what: with the quota code")
    }

    companion object {
        const val START = 1_800_000_000_000L

        /** The vaults [ownerId] owns, as the quota rules read ownership: its owner grant, live or revoked by the vault's delete. */
        private const val OWNED =
            "SELECT vaultId FROM grants WHERE userId=? AND role='owner' AND (revokedAt IS NULL OR revokedReason='vault_delete')"

        /** The test's own recount, inside [db]: live blobs, kept versions (of live and deleted items) and files. */
        fun storedBytes(db: Connection, ownerId: String): Long {
            val live = db.count("SELECT COALESCE(SUM(LENGTH(blob)),0) FROM items WHERE deleted=0 AND vaultId IN ($OWNED)", ownerId)
            val kept = db.count(
                "SELECT COALESCE(SUM(LENGTH(v.blob)),0) FROM item_versions v JOIN items i ON i.itemId=v.itemId WHERE i.vaultId IN ($OWNED)",
                ownerId,
            )
            val files = db.count("SELECT COALESCE(SUM(size),0) FROM attachments WHERE vaultId IN ($OWNED)", ownerId)
            assertTrue(live >= 0 && kept >= 0 && files >= 0)
            return live + kept + files
        }
    }
}

/** One test on a fresh server whose instance is set up, on a clock at a fixed start. */
fun quotaVersionsTest(config: Config = TestKit.config(), body: suspend QuotaVersionsWorld.() -> Unit) = testApplication {
    val clock = MutableClock(QuotaVersionsWorld.START)
    val s = TestKit.services(config, clock = clock)
    application { andvariModule(s) }
    val op = Flow.finishSetup(client, s)
    QuotaVersionsWorld(s, clock, client, op).body()
}

/**
 * One run of a server on the database in [dir], for tests that stop a server and start another on the same files. The
 * first run ([op] null) sets the instance up; a later run is handed the operator the first one made. The database is
 * closed at the end of the run, as a stopping server closes it.
 */
fun quotaVersionsRun(dir: File, clock: MutableClock, op: Me?, body: suspend QuotaVersionsWorld.() -> Unit) = testApplication {
    val s = TestKit.services(TestKit.config(dir = dir), clock = clock)
    application { andvariModule(s) }
    val operator = op ?: Flow.finishSetup(client, s)
    QuotaVersionsWorld(s, clock, client, operator).body()
    s.db.close()
}
