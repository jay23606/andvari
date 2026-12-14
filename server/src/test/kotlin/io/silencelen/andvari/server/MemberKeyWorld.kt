package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.AccountDeletePreview
import io.silencelen.andvari.core.model.wire.DeleteMembership
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.assertEquals

/** One grant row as the server stores it: the role, when it was revoked and why (both null while active). */
data class MemberKeyGrant(val role: String, val revokedAt: Long?, val revokedReason: String?)

/**
 * One server for one test, set up, on a clock the test holds, driven through its real routes. Nothing here names a
 * server change: the refusal's names are in [MemberKeySeam].
 */
class MemberKeyWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    suspend fun member(email: String): Me = Flow.member(c, s, email)

    /** A fresh 16-byte id, as an add's `grantId`. */
    fun grantId(): String = Bytes.toB64(TestKit.crypto.randomBytes(16))

    /** A shared vault created by [owner] through the log route. */
    suspend fun sharedVault(owner: Me): SharedVault = SharedVault(c, s, owner).create()

    /** [a] and [b] are connected on the server, as a contact link leaves them: the server's gate for an add. */
    fun connect(a: Me, b: Me) {
        s.db.tx { writeConnection(it, a.userId, b.userId, clock.now()) }
    }

    /** The add entry of [member] under [memberKey] at [v]'s head, by its owner. */
    fun addEntry(v: SharedVault, member: Me, memberKey: String, role: MemberRole = MemberRole.WRITER): LogEntry.Add =
        LogEntry.Add(v.vaultId, v.next, v.head, v.owner.userId, v.at, member.userId, memberKey, role, grantId())

    /** The owner posts an add of [member] under [memberKey], with its grant: the raw answer ([v]'s head is not moved). */
    suspend fun postAdd(v: SharedVault, member: Me, memberKey: String, role: MemberRole = MemberRole.WRITER): HttpResponse =
        v.append(v.owner, addEntry(v, member, memberKey, role), ""","grant":"AAAA"""")

    /** The owner adds [member] under [memberKey]; it must be taken ([v]'s head moves). */
    suspend fun addTaken(v: SharedVault, member: Me, memberKey: String, role: MemberRole = MemberRole.WRITER) {
        v.ok(v.owner, addEntry(v, member, memberKey, role), ""","grant":"AAAA"""")
    }

    /** How many entries the server stores in [vaultId]'s log. */
    fun logCount(vaultId: String): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM vault_log WHERE vaultId=?", vaultId) }

    /** The stored head seq of [vaultId]. */
    fun storedSeq(vaultId: String): Long = s.db.read { db -> VaultLogs.vault(db, vaultId)!!.logSeq!! }

    /** [member]'s grant row in [vaultId], or null when there is none. */
    fun grantRow(vaultId: String, member: Me): MemberKeyGrant? = s.db.read { db ->
        db.queryOne("SELECT role,revokedAt,revokedReason FROM grants WHERE vaultId=? AND userId=?", vaultId, member.userId) {
            MemberKeyGrant(it.getString(1), it.longOrNull("revokedAt"), it.getString(3))
        }
    }

    /** Every grant row [member] holds, in any vault. */
    fun grantRows(member: Me): Long = s.db.read { db -> db.count("SELECT COUNT(*) FROM grants WHERE userId=?", member.userId) }

    /** [member]'s active shared vault memberships, counted as the server counts them against its limit. */
    fun memberships(member: Me): Long = s.db.read { db ->
        db.count(
            "SELECT COUNT(*) FROM grants g JOIN vaults v ON v.vaultId=g.vaultId WHERE g.userId=? AND v.type='shared' AND g.revokedAt IS NULL",
            member.userId,
        )
    }

    /** The global rev: a refusal that stores nothing takes none. */
    fun globalRev(): Long = s.db.read { currentRev(it) }

    /** The key under which [vaultId]'s verified log lists [member], or null when it does not list them. */
    fun keyInLog(vaultId: String, member: Me): String? = s.db.read { db ->
        VaultLogs.state(s, db, VaultLogs.vault(db, vaultId)!!)?.members?.get(member.userId)?.key
    }

    /** Whether the server still holds an account row for [me]. */
    fun accountStored(me: Me): Boolean = s.db.read { db -> db.queryOne("SELECT 1 FROM users WHERE userId=?", me.userId) { 1 } } != null

    /**
     * Store, without the route, an add of [member] under [memberKey] at [v]'s head, exactly as a server before the
     * change stored it when the owner posted it: the owner and the member connected, the signed frame appended at the
     * head plus one after the shared verifier accepted it, the grant row written or re-activated as the route writes it,
     * and the vault's head, state and rev moved. This is the state a member caught before the change is in.
     */
    fun plantAdd(v: SharedVault, member: Me, memberKey: String, role: MemberRole = MemberRole.WRITER) {
        connect(v.owner, member)
        val at = v.at
        val e = addEntry(v, member, memberKey, role).copy(at = at)
        val frame = v.sign(v.owner, e)
        val hash = s.db.tx { db ->
            val row = VaultLogs.vault(db, v.vaultId)!!
            val step = when (val r = VaultLogs.verify(v.vaultId, VaultLogs.state(s, db, row), Bytes.fromB64(frame))) {
                is Checked.Ok -> r.value
                is Checked.Refused -> error("the stored add does not verify: ${r.verdict}")
            }
            val now = clock.now()
            val rev = nextRev(db, "vault", v.vaultId, v.vaultId, now)
            db.exec(
                """INSERT INTO grants(vaultId,userId,role,addedAt,wrappedVk,signedGrant,rev) VALUES(?,?,?,?,'',?,?)
                   ON CONFLICT(vaultId,userId) DO UPDATE SET role=excluded.role, addedAt=excluded.addedAt, wrappedVk='',
                     signedGrant=excluded.signedGrant, rev=excluded.rev, revokedAt=NULL, revokedReason=NULL""",
                v.vaultId, member.userId, role.literal, now, "AAAA", rev,
            )
            db.exec(
                "INSERT INTO vault_log(vaultId,seq,hash,frame,actor,kind,at,storedAt) VALUES(?,?,?,?,?,?,?,?)",
                v.vaultId, e.seq, step.hash, frame, v.owner.userId, "add", at, now,
            )
            db.exec(
                "UPDATE vaults SET rev=?, logSeq=?, logHash=?, logAt=?, logState=? WHERE vaultId=?",
                rev, e.seq, step.hash, at, step.state.encode(), v.vaultId,
            )
            step.hash
        }
        v.seq = e.seq
        v.head = hash
        v.lastAt = at
    }

    /** [me]'s full pull. */
    suspend fun pull(me: Me): SyncResponse {
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(SyncResponse.serializer(), r.bodyAsText())
    }

    /** [me]'s account deletion preview. */
    suspend fun preview(me: Me): AccountDeletePreview {
        val r = c.call(HttpMethod.Get, "/api/v1/account/delete/preview", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.decodeFromString(AccountDeletePreview.serializer(), r.bodyAsText())
    }

    /** [me]'s leave of the vault [m] names, at its served head, signed with [me]'s own key: what a client sends. */
    fun leaveAt(me: Me, m: DeleteMembership): String = Bytes.toB64(
        VaultLog.sign(TestKit.crypto, me.identity.sign, LogEntry.Leave(m.vaultId, m.head.seq + 1, m.head.hash, me.userId, maxOf(clock.now(), m.head.at))),
    )

    /** `POST /account/delete` for [me] with [leaves]: the raw answer. */
    suspend fun deleteAccount(me: Me, leaves: List<String>): HttpResponse = c.proved(
        HttpMethod.Post, "/api/v1/account/delete",
        """{"confirmEmail":"${me.email}","currentAuthKey":"${me.authKey}","leaves":${leaves.joinToString(",", "[", "]") { "\"$it\"" }}}""",
        me.token,
    )

    /** The `vaultIds` of an `account_delete_log_stale` answer. */
    suspend fun staleVaults(r: HttpResponse): Set<String> =
        WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject["vaultIds"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
}

/** One test on a fresh server whose instance is set up, with a clock at a fixed start. */
fun memberKeyTest(body: suspend MemberKeyWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    Flow.finishSetup(client, s)
    MemberKeyWorld(s, clock, client).body()
}
