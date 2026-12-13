package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * What still passes a full vault log (spec 03 section 10.2). Past the cap, a `delete` is stored up to a hard margin of
 * 1,000 entries over the cap; a `restore`, a `remove` and a `leave` are always stored, so a deleted vault can always come
 * back in its grace and everyone can still get out. A restore only follows a delete, and a delete stops at the margin, so
 * deleting and restoring in turn cannot grow the log without end. Every other kind answers `409 log_full`.
 */
class LogBoundMarginTest {
    /** The hard margin over the cap, in entries. */
    private val margin = 1_000

    private fun capped(): Config = LogBoundSeam.withLogCap(TestKit.config(), LogBoundSeam.testCap())

    /** Fills [v]'s log with role changes of [m] up to the cap; the next role change must be refused, and store nothing. */
    private suspend fun LogBoundWorld.fill(v: SharedVault, m: Me) {
        val cap = LogBoundSeam.testCap()
        for (i in 0 until 10_000) {
            if (v.seq + 1 >= cap) break
            role(v, m)
        }
        assertEquals(cap, frames(v.vaultId).size.toLong(), "the log holds as many entries as the cap")
        val (frame, _) = nextRole(v, m)
        val before = stored(v.vaultId)
        val r = post(v, v.owner, frame)
        assertEquals(LogBoundSeam.LOG_FULL_STATUS, r.status.value, "control: the log is full at the cap: ${r.bodyAsText()}")
        assertEquals(LogBoundSeam.LOG_FULL, r.errorCode(), "control: the log is full at the cap")
        assertEquals(before, stored(v.vaultId), "the refused role change stored nothing")
    }

    /** [pairs] times: the owner deletes the vault, then restores it. */
    private suspend fun LogBoundWorld.deleteAndRestore(v: SharedVault, pairs: Int) {
        repeat(pairs) { restore(v, delete(v)) }
    }

    @Test fun aRestoreAfterADeleteAtTheCap_passes() = logBoundTest(capped()) {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = vault(owner)
        add(v, alice)
        fill(v, alice)

        val id = delete(v)
        restore(v, id)
        assertEquals(LogBoundSeam.testCap() + 2, frames(v.vaultId).size.toLong(), "the delete and the restore were stored past the cap")
        assertEquals(alice.userId, s.db.read { c -> c.queryOne("SELECT userId FROM grants WHERE vaultId=? AND userId=? AND revokedAt IS NULL", v.vaultId, alice.userId) { it.getString(1) } }, "the restore gave alice her grant back")
        val (frame, _) = nextRole(v, alice)
        assertEquals(LogBoundSeam.LOG_FULL, post(v, owner, frame).errorCode(), "the log is still full for a role change")
    }

    @Test fun aRestorePastTheMarginPasses_andTheVaultComesBack_andAMemberStillLeaves() = logBoundTest(capped()) {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val v = vault(owner)
        for (m in listOf(alice, bob, carol)) add(v, m)
        fill(v, alice)
        val cap = LogBoundSeam.testCap()

        // One leave, then deletes and restores in turn: the last delete lands on the margin.
        leave(v, carol)
        deleteAndRestore(v, (margin - 2) / 2)
        val deleteId = delete(v)
        assertEquals(cap + margin, frames(v.vaultId).size.toLong(), "the log holds the cap and the margin")

        // Refused, the restore would leave the vault to be purged at the end of its grace, with every item in it.
        restore(v, deleteId)
        assertEquals(cap + margin + 1, frames(v.vaultId).size.toLong(), "the restore past the margin was stored")
        assertEquals(
            bob.userId,
            s.db.read { c -> c.queryOne("SELECT userId FROM grants WHERE vaultId=? AND userId=? AND revokedAt IS NULL", v.vaultId, bob.userId) { it.getString(1) } },
            "the restore past the margin gave bob his grant back",
        )

        leave(v, bob)
        assertEquals(v.seq, page(bob, v.vaultId).head.seq, "bob leaves past the margin and reads up to his leave")
        assertEquals(cap + margin + 2, frames(v.vaultId).size.toLong(), "the leave was stored past the margin")
    }

    @Test fun pastTheMargin_removeAndLeaveStillPass_andDeleteIsRefused() = logBoundTest(capped()) {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val v = vault(owner)
        for (m in listOf(alice, bob, carol)) add(v, m)
        fill(v, alice)
        val cap = LogBoundSeam.testCap()

        deleteAndRestore(v, margin / 2)
        assertEquals(cap + margin, frames(v.vaultId).size.toLong(), "the log holds the cap and the margin")

        val before = stored(v.vaultId)
        val del = post(v, owner, frameOf(v, owner, io.silencelen.andvari.core.trust.LogEntry.Delete(v.vaultId, v.next, v.head, owner.userId, v.at, randomText(16))))
        assertEquals(LogBoundSeam.LOG_FULL_STATUS, del.status.value, "a delete past the margin is refused: ${del.bodyAsText()}")
        assertEquals(LogBoundSeam.LOG_FULL, del.errorCode(), "a delete past the margin")
        assertEquals(before, stored(v.vaultId), "the refused delete wrote nothing")

        remove(v, bob)
        assertEquals(v.seq, page(bob, v.vaultId).head.seq, "bob, removed past the margin, reads up to his removal")
        leave(v, carol)
        assertEquals(v.seq, page(carol, v.vaultId).head.seq, "carol, who left past the margin, reads up to her leave")
        assertEquals(cap + margin + 2, frames(v.vaultId).size.toLong(), "the remove and the leave were stored past the margin")
        val (frame, _) = nextRole(v, alice)
        assertEquals(LogBoundSeam.LOG_FULL, post(v, owner, frame).errorCode(), "a role change past the margin is refused")
    }
}
