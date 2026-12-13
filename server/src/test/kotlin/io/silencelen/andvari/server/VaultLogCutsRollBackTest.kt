package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.trust.Checked
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import io.silencelen.andvari.core.trust.VaultState
import java.io.File
import java.sql.Connection
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The stored cut-offs of the vault logs are kept in a table of their own, `vault_log_cuts`, never in a new column of a
 * table the build before knows, so that the build before starts on a database this build has run on: a roll-back of the
 * server stays possible (spec 02 section 5.1).
 *
 * **The build before** is the server as it stood just before the table. Its schema is `Db.SCHEMA` without the table (the
 * first test holds the derived schema to that). Its start-up step is [BaselineCatchUp.differences] against that schema,
 * the same code this build runs: it takes a database as it is exactly when that list is empty, and does not look at
 * tables it does not name. What it writes is done here in SQL, statement for statement as its log append runs them for
 * the log, the grant and the vault rows, none of it touching the new table. That the check is the one both builds
 * shipped is held by [RollBackCheckSourceTest].
 */
class VaultLogCutsRollBackTest {
    private val buildBefore: List<String> = Db.SCHEMA.filterNot { "vault_log_cuts" in it }

    private fun raw(path: String): Connection = DriverManager.getConnection("jdbc:sqlite:$path")

    /** The grants a `remove` or a `leave` ended, as (vault, account). */
    private fun ended(c: Connection): Set<Pair<String, String>> =
        c.queryAll("SELECT vaultId, userId FROM grants WHERE revokedAt IS NOT NULL AND revokedReason IN ('member_remove','member_leave')") {
            it.getString(1) to it.getString(2)
        }.toSet()

    /** Every stored cut-off, as (vault, account) to seq. */
    private fun stored(c: Connection): Map<Pair<String, String>, Long> =
        c.queryAll("SELECT vaultId, userId, cutSeq FROM vault_log_cuts") { (it.getString(1) to it.getString(2)) to it.getLong(3) }.toMap()

    /** The cut-off of every ended grant as the log gives it today. */
    private fun fromTheLog(c: Connection): Map<Pair<String, String>, Long?> = ended(c).associateWith { (v, u) -> todayCutOff(c, v, u) }

    /**
     * Appends [e], signed by [signer], as the build before does: the effect on the grant (by [effect], with the new rev),
     * then the log row and the vault's head, all in SQL on [c]. The vault's tracked head moves.
     */
    private fun asTheBuildBefore(c: Connection, v: SharedVault, signer: Me, e: LogEntry, now: Long, effect: (Long) -> Unit) {
        val frame = v.sign(signer, e)
        val row = VaultLogs.vault(c, v.vaultId)!!
        val prior = VaultState.decode(row.logState!!)
        val step = when (val r = VaultLogs.verify(v.vaultId, prior, Bytes.fromB64(frame))) {
            is Checked.Ok -> r.value
            is Checked.Refused -> error("the log refuses the entry: ${r.verdict}")
        }
        val rev = nextRev(c, "vault", v.vaultId, v.vaultId, now)
        effect(rev)
        c.exec(
            "INSERT INTO vault_log(vaultId,seq,hash,frame,actor,kind,at,storedAt) VALUES(?,?,?,?,?,?,?,?)",
            v.vaultId, e.seq, step.hash, frame, signer.userId, e.kind.literal, e.at, now,
        )
        c.exec("UPDATE vaults SET rev=?, logSeq=?, logHash=?, logAt=?, logState=? WHERE vaultId=?", rev, e.seq, step.hash, e.at, step.state.encode(), v.vaultId)
        v.seq = e.seq
        v.head = step.hash
        v.lastAt = e.at
    }

    private fun addAgain(c: Connection, v: SharedVault, m: Me, now: Long) =
        asTheBuildBefore(c, v, v.owner, LogEntry.Add(v.vaultId, v.next, v.head, v.owner.userId, v.at, m.userId, m.identity.identityPubB64, MemberRole.WRITER, randomText(16)), now) { rev ->
            c.exec(
                """INSERT INTO grants(vaultId,userId,role,addedAt,wrappedVk,signedGrant,rev) VALUES(?,?,?,?,'',?,?)
                   ON CONFLICT(vaultId,userId) DO UPDATE SET role=excluded.role, addedAt=excluded.addedAt, wrappedVk='',
                     signedGrant=excluded.signedGrant, rev=excluded.rev, revokedAt=NULL, revokedReason=NULL""",
                v.vaultId, m.userId, MemberRole.WRITER.literal, now, "AAAA", rev,
            )
        }

    private fun remove(c: Connection, v: SharedVault, m: Me, now: Long) =
        asTheBuildBefore(c, v, v.owner, LogEntry.Remove(v.vaultId, v.next, v.head, v.owner.userId, v.at, m.userId), now) { rev ->
            c.exec("UPDATE grants SET revokedAt=?, revokedReason='member_remove', rev=? WHERE vaultId=? AND userId=? AND revokedAt IS NULL", now, rev, v.vaultId, m.userId)
        }

    private fun leave(c: Connection, v: SharedVault, m: Me, now: Long) =
        asTheBuildBefore(c, v, m, LogEntry.Leave(v.vaultId, v.next, v.head, m.userId, v.at), now) { rev ->
            c.exec(
                "UPDATE grants SET revokedAt=COALESCE(revokedAt,?), revokedReason='member_leave', rev=? WHERE vaultId=? AND userId=? AND (revokedAt IS NULL OR revokedReason='vault_delete')",
                now, rev, v.vaultId, m.userId,
            )
        }

    @Test
    fun theBuildBefore_isThisSchemaWithoutTheTable() {
        val dropped = Db.SCHEMA.filter { it !in buildBefore }.map { it.trimStart().substringBefore('(').trim() }
        assertEquals(listOf("CREATE TABLE vault_log_cuts"), dropped)
    }

    /**
     * A database this build ran on, with removed and departed members: the build before takes it as it is. It then adds
     * a removed member again, removes an active one, adds a departed member again who then leaves, and adds a member
     * removed twice again and removes them once more, none of which writes a cut-off. When this build starts again,
     * every grant a `remove` or a `leave` ended has its stored cut-off equal to today's reading of the log, no live
     * member has one, its own check finds nothing, and the build before still takes the database as it is.
     */
    @Test
    fun aDatabaseThisBuildRanOn_isTakenByTheBuildBefore_andItsExitsAreStoredWhenThisBuildReturns() {
        val dir = TestKit.tempDir("log-cuts-roll-back")
        val path = File(dir, "andvari.db").path
        var exits: LogBoundExits? = null
        logBoundTest(TestKit.config(dir = dir)) {
            exits = exits()
            s.db.close()
        }
        val x = exits!!
        val v = x.v

        raw(path).use { c ->
            assertEquals(fromTheLog(c), stored(c), "this build stored the cut-off of every exit")
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes a database this build ran on")
            val now = 1_800_000_500_000L
            addAgain(c, v, x.alice, now)
            remove(c, v, x.churn, now)
            addAgain(c, v, x.bob, now)
            leave(c, v, x.bob, now)
            addAgain(c, v, x.dave, now)
            remove(c, v, x.dave, now)
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before still takes the database after its writes")
            // Control: what the build before wrote left the table behind the log.
            val behind = stored(c)
            assertTrue((v.vaultId to x.alice.userId) in behind, "alice, added again, still has the row the build before left")
            assertTrue((v.vaultId to x.churn.userId) !in behind, "churn, removed by the build before, has no row")
            assertNotEquals(todayCutOff(c, v.vaultId, x.dave.userId), behind[v.vaultId to x.dave.userId], "dave's row is the older removal")
            assertNotEquals(todayCutOff(c, v.vaultId, x.bob.userId), behind[v.vaultId to x.bob.userId], "bob's row is the older leave")
        }

        Db(path, durable = false).use { db ->
            assertEquals(emptyList(), db.read { c -> BaselineCatchUp.differences(c) }, "this build finds its own layout")
            db.read { c ->
                val reading = fromTheLog(c)
                assertTrue(reading.values.all { it != null }, "the log gives every ended grant a cut-off: $reading")
                assertEquals(reading, stored(c), "every ended grant has today's cut-off stored, and no other account has one")
                assertTrue((v.vaultId to x.alice.userId) !in stored(c), "alice, a live member again, has no stored cut-off")
            }
        }

        raw(path).use { c ->
            assertEquals(emptyList(), BaselineCatchUp.differences(c, buildBefore), "the build before takes the database again")
            assertEquals(fromTheLog(c), stored(c))
        }
    }
}
