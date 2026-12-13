package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A vault's log stops at a fixed size ([LogBoundSeam.CAP_UNIT], [LogBoundSeam.DEFAULT_CAP]). An append that would take
 * it past the cap answers `409 log_full` and writes nothing: no row, no new head, no rev, no grant change. The append
 * that lands just below or on the cap is stored. A full log still lets everyone out and the owner close it: the owner
 * removes members, a member leaves, the owner deletes the vault, and everyone with a right to read it reads it. A retry
 * of a stored frame is not a new entry and is answered as before.
 *
 * Change an assertion only with a written security review.
 */
class LogBoundCapTest {
    private fun capped(): Config = LogBoundSeam.withLogCap(TestKit.config(), LogBoundSeam.testCap())

    @Test fun theCapInForce_isTheNamedOne_andTheSettingSetsIt() {
        assertEquals(LogBoundSeam.DEFAULT_CAP, LogBoundSeam.capInForce(TestKit.config()), "the cap of a server started with no setting")
        assertEquals(LogBoundSeam.testCap(), LogBoundSeam.capInForce(capped()), "the cap the setting sets")
    }

    /** Fills [v]'s log with role changes of [m] up to the cap; the change that would pass it is refused. Returns the last stored frame. */
    private suspend fun LogBoundWorld.fillToTheCap(v: SharedVault, m: Me): String {
        val cap = LogBoundSeam.testCap()
        var last: String? = null
        repeat(10_000) {
            val (frame, to) = nextRole(v, m)
            val used = used(v.vaultId)
            if (used + LogBoundSeam.weight(frame) <= cap) {
                last = ok(v, v.owner, frame)
                roleStored(v, m, to)
            } else {
                // Control: the append before this one landed just below or on the cap, and was stored.
                assertNotNull(last, "the log had room for at least one role change")
                assertTrue(used <= cap && cap - used < LogBoundSeam.weight(frame), "the last stored append landed just below or on the cap ($used of $cap)")
                val before = stored(v.vaultId)
                val r = post(v, v.owner, frame)
                assertEquals(LogBoundSeam.LOG_FULL_STATUS, r.status.value, "the append past the cap is refused: ${r.bodyAsText()}")
                assertEquals(LogBoundSeam.LOG_FULL, r.errorCode(), "the append past the cap")
                assertEquals(before, stored(v.vaultId), "the refused append wrote nothing (log, vault row, grants, rev)")
                return last!!
            }
        }
        error("the log never reached the cap")
    }

    @Test fun anAppendPastTheCapIsRefused_andWritesNothing_andARetryIsStillAnswered() = logBoundTest(capped()) {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val v = vault(owner)
        for (m in listOf(alice, bob, carol)) add(v, m)
        val last = fillToTheCap(v, alice)

        // An add is refused the same way (it would grow the log), and so is a role change of another member.
        val dave = member("dave@example.com")
        s.db.tx { writeConnection(it, owner.userId, dave.userId, clock.now()) }
        val before = stored(v.vaultId)
        val add = post(v, owner, frameOf(v, owner, LogEntry.Add(v.vaultId, v.next, v.head, owner.userId, v.at, dave.userId, dave.identity.identityPubB64, MemberRole.WRITER, randomText(16))), ""","grant":"AAAA"""")
        assertEquals(LogBoundSeam.LOG_FULL_STATUS, add.status.value, add.bodyAsText())
        assertEquals(LogBoundSeam.LOG_FULL, add.errorCode(), "an add past the cap")
        val (other, _) = nextRole(v, bob)
        val role = post(v, owner, other)
        assertEquals(LogBoundSeam.LOG_FULL, role.errorCode(), "a role change of another member past the cap")
        assertEquals(before, stored(v.vaultId), "the refused appends wrote nothing")

        // A retry of a stored frame is not a new entry: 200 and nothing changes.
        val retry = post(v, owner, last)
        assertEquals(200, retry.status.value, retry.bodyAsText())
        assertEquals(before, stored(v.vaultId), "the retry changed nothing")
    }

    @Test fun pastTheCap_theOwnerStillRemovesDeletesAndReads_andMembersStillLeaveAndRead() = logBoundTest(capped()) {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val bob = member("bob@example.com")
        val carol = member("carol@example.com")
        val v = vault(owner)
        for (m in listOf(alice, bob, carol)) add(v, m)
        fillToTheCap(v, alice)

        remove(v, bob)
        val bobCut = v.seq
        assertEquals(bobCut, page(bob, v.vaultId).head.seq, "bob, removed past the cap, reads up to his removal")
        leave(v, carol)
        assertEquals(v.seq, page(carol, v.vaultId).head.seq, "carol, who left past the cap, reads up to her leave")
        // The exits do not open room for anything else.
        val (frame, _) = nextRole(v, alice)
        assertEquals(LogBoundSeam.LOG_FULL, post(v, owner, frame).errorCode(), "still full after the exits")

        val (all, head) = wholeLog(owner, v.vaultId)
        assertEquals(frames(v.vaultId), all, "the owner reads the whole log")
        assertEquals(v.seq, head.head.seq)

        delete(v)
        val (seen, last) = wholeLog(alice, v.vaultId)
        assertEquals(frames(v.vaultId), seen, "alice, revoked by the delete, reads the whole log")
        assertNotNull(last.deleted, "and is told the vault is deleted")
        leave(v, alice)
        assertEquals(v.seq, page(alice, v.vaultId).head.seq, "alice leaves in the grace, past the cap")
        assertTrue(used(v.vaultId) > LogBoundSeam.testCap(), "the exits and the delete were stored past the cap")
    }
}
