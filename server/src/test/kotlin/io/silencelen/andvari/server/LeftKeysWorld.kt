package io.silencelen.andvari.server

import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpMethod
import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.KnownHashes
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.VaultLog
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What a member's grant row holds of the vault key: the owner's signed grant and the member's own wrap. */
class MemberKeys(val grant: String, val wrap: String)

/** A shared vault and the owner's own wrap of its key, as the genesis stored it. */
class OwnedVault(val v: SharedVault, val ownerWrap: String) {
    val vaultId: String get() = v.vaultId
}

/**
 * One server for one test, set up, on a clock the test holds, driven through its real routes. Every key text a test
 * plants is fresh random base64url made at run time, so a search for it in an answer or a file finds only that copy.
 * Nothing here names a change: the blank form is in [LeftKeysSeam].
 */
class LeftKeysWorld(val s: Services, val clock: MutableClock, val c: HttpClient) {
    suspend fun member(email: String): Me = Flow.member(c, s, email)

    /** A shared vault created by [owner] through the log route, with a wrap of its own. */
    suspend fun vault(owner: Me): OwnedVault {
        val wrap = b32()
        val v = SharedVault(c, s, owner)
        v.ok(owner, LogEntry.Genesis(v.vaultId, owner.userId, v.at, owner.identity.identityPubB64, "a".repeat(64)), ""","metaBlob":"AAAA","wrappedVk":"$wrap"""")
        return OwnedVault(v, wrap)
    }

    /**
     * The owner adds [m] with a fresh signed grant, and [m] then puts a fresh self-wrap: the row holds both, as every
     * member's row does once its devices took the grant in.
     */
    suspend fun join(o: OwnedVault, m: Me, role: MemberRole = MemberRole.WRITER): MemberKeys {
        val grant = b32()
        s.db.tx { writeConnection(it, o.v.owner.userId, m.userId, clock.now()) }
        o.v.ok(o.v.owner, LogEntry.Add(o.vaultId, o.v.next, o.v.head, o.v.owner.userId, o.v.at, m.userId, m.identity.identityPubB64, role, b16()), ""","grant":"$grant"""")
        val wrap = b32()
        val r = selfWrap(o, m, wrap)
        assertEquals(200, r.status.value, r.bodyAsText())
        return MemberKeys(grant, wrap)
    }

    /** The owner adds [m] again, with a fresh signed grant: the raw head moves. Returns the new grant. */
    suspend fun reAdd(o: OwnedVault, m: Me): String {
        val grant = b32()
        o.v.ok(o.v.owner, LogEntry.Add(o.vaultId, o.v.next, o.v.head, o.v.owner.userId, o.v.at, m.userId, m.identity.identityPubB64, MemberRole.WRITER, b16()), ""","grant":"$grant"""")
        return grant
    }

    /** `PUT /vaults/{vaultId}/grant/self-wrap` by [m] with [wrap]: the raw answer. */
    suspend fun selfWrap(o: OwnedVault, m: Me, wrap: String) =
        c.call(HttpMethod.Put, "/api/v1/vaults/${o.vaultId}/grant/self-wrap", """{"wrappedVk":"$wrap"}""", m.token)

    suspend fun remove(o: OwnedVault, m: Me) = o.v.remove(m)

    /** [m] leaves, at the head, signed with its own key. */
    suspend fun leave(o: OwnedVault, m: Me) = o.v.ok(m, LogEntry.Leave(o.vaultId, o.v.next, o.v.head, m.userId, o.v.at))

    /** The owner deletes the vault (its grace starts); returns the delete's id. */
    suspend fun delete(o: OwnedVault): String {
        val deleteId = b16()
        o.v.ok(o.v.owner, LogEntry.Delete(o.vaultId, o.v.next, o.v.head, o.v.owner.userId, o.v.at, deleteId))
        return deleteId
    }

    /** The owner restores the vault in its grace. */
    suspend fun restore(o: OwnedVault, deleteId: String) =
        o.v.ok(o.v.owner, LogEntry.Restore(o.vaultId, o.v.next, o.v.head, o.v.owner.userId, o.v.at, deleteId))

    /** Every column of one grant row, by column name, as SQLite returns it; null when there is no such row. */
    fun row(vaultId: String, userId: String): Map<String, Any?>? = s.db.read { db -> rowOf(db, vaultId, userId) }

    /** Every grant row of the database, each as [row] gives it, in a fixed order. */
    fun allRows(): List<Map<String, Any?>> = s.db.read { db -> rowsOf(db) }

    /** Every vault log frame of [vaultId], in order, as stored. */
    fun frames(vaultId: String): List<String> = s.db.read { db -> VaultLogs.frames(s, db, vaultId).map { it.second } }

    /** The stored head seq and hash of [vaultId]. */
    fun storedHead(vaultId: String): Pair<Long, String> = s.db.read { db ->
        val v = VaultLogs.vault(db, vaultId)!!
        v.logSeq!! to v.logHash!!
    }

    /**
     * The verdict of replaying every stored frame of [vaultId] from its genesis with the shared verifier, holding no hash
     * of its own (null when every frame verifies), and the head seq and hash the replay reaches.
     */
    fun replay(vaultId: String): Triple<String?, Long?, String?> {
        val all = frames(vaultId).map { Bytes.fromB64(it) }
        val r = VaultLog.replay(TestKit.crypto, vaultId, all, from = null, known = KnownHashes.NONE_HELD)
        return Triple(r.verdict?.name, r.state?.head?.seq, r.state?.head?.hash)
    }

    /**
     * The raw text of every answer that could carry a grant row's key texts, for [me]: the full pull, the vault's member
     * list and log, the deleted vaults list and the account keys. A refused answer is kept too (its text is searched the
     * same way).
     */
    suspend fun answers(me: Me, vaultId: String): Map<String, String> = linkedMapOf(
        "pull" to c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token).bodyAsText(),
        "members" to c.call(HttpMethod.Get, "/api/v1/vaults/$vaultId/members", token = me.token).bodyAsText(),
        "log" to c.call(HttpMethod.Get, "/api/v1/vaults/$vaultId/log", token = me.token).bodyAsText(),
        "deleted" to c.call(HttpMethod.Get, "/api/v1/vaults/deleted", token = me.token).bodyAsText(),
        "keys" to c.call(HttpMethod.Get, "/api/v1/account/keys", token = me.token).bodyAsText(),
    )

    /** [me]'s full pull, parsed. */
    suspend fun pull(me: Me): JsonObject {
        val r = c.call(HttpMethod.Get, "/api/v1/sync?since=0", token = me.token)
        assertEquals(200, r.status.value, r.bodyAsText())
        return WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject
    }

    /**
     * A backup as `andvari admin backup` makes it (SQLite's `VACUUM INTO`, from a connection of its own beside the running
     * server), written as `andvari.db` in a new folder; returns that file.
     */
    fun backup(): File {
        val folder = TestKit.tempDir("left-keys-backup")
        val file = File(folder, "andvari.db")
        DriverManager.getConnection("jdbc:sqlite:${s.config.dbPath}").use { db ->
            db.prepareStatement("VACUUM INTO ?").use { st ->
                st.setString(1, file.path)
                st.execute()
            }
        }
        assertTrue(file.isFile && file.length() > 0, "the backup was written")
        return file
    }

    /** `andvari admin restored` run on [file] put back as a server's database, with this test's clock; the lines it printed. */
    fun restored(file: File): String {
        val out = java.io.ByteArrayOutputStream()
        RestoredStart.run(TestKit.config(dir = file.parentFile), clock, java.io.PrintStream(out, true))
        return out.toString()
    }

    /** Every grant row of the database [file], read with a connection of its own. */
    fun rowsIn(file: File): List<Map<String, Any?>> = DriverManager.getConnection("jdbc:sqlite:${file.path}").use { db -> rowsOf(db) }

    /** One grant row of the database [file], or null. */
    fun rowIn(file: File, vaultId: String, userId: String): Map<String, Any?>? =
        DriverManager.getConnection("jdbc:sqlite:${file.path}").use { db -> rowOf(db, vaultId, userId) }

    /** Whether the bytes of [file] hold [text] anywhere, as ASCII (every key text is base64url, so ASCII). */
    fun fileHolds(file: File, text: String): Boolean {
        val bytes = file.readBytes()
        val needle = text.encodeToByteArray()
        if (needle.isEmpty() || bytes.size < needle.size) return false
        outer@ for (i in 0..bytes.size - needle.size) {
            for (j in needle.indices) if (bytes[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    /** Asserts that [m]'s row in [o] is kept, blanked, with [reason], and otherwise as it was in [before]. */
    fun assertBlanked(o: OwnedVault, m: Me, reason: String, before: Map<String, Any?>, what: String) {
        val now = assertNotNull(row(o.vaultId, m.userId), "$what: the row is kept (the cut-off member still reads the log up to it)")
        assertEquals(reason, now["revokedReason"], "$what: the reason")
        assertNotNull(now["revokedAt"], "$what: revoked")
        assertEquals(before["role"], now["role"], "$what: the role is kept")
        assertEquals(before["addedAt"], now["addedAt"], "$what: addedAt is kept")
        assertEquals(LeftKeysSeam.BLANK_WRAP, now["wrappedVk"], "$what: the member's wrap of the vault key is blanked")
        assertEquals(LeftKeysSeam.BLANK_GRANT, now["signedGrant"], "$what: the owner's signed grant is blanked")
    }

    private fun rowOf(db: Connection, vaultId: String, userId: String): Map<String, Any?>? =
        db.queryOne("SELECT * FROM grants WHERE vaultId=? AND userId=?", vaultId, userId) { rs ->
            val md = rs.metaData
            (1..md.columnCount).associate { md.getColumnName(it) to rs.getObject(it) }
        }

    private fun rowsOf(db: Connection): List<Map<String, Any?>> =
        db.queryAll("SELECT * FROM grants ORDER BY vaultId, userId") { rs ->
            val md = rs.metaData
            (1..md.columnCount).associate { md.getColumnName(it) to rs.getObject(it) }
        }
}

/** One test on a fresh server whose instance is set up, with a clock at a fixed start. */
fun leftKeysTest(body: suspend LeftKeysWorld.() -> Unit) = testApplication {
    val clock = MutableClock(1_800_000_000_000L)
    val s = TestKit.services(clock = clock)
    application { andvariModule(s) }
    Flow.finishSetup(client, s)
    LeftKeysWorld(s, clock, client).body()
}
