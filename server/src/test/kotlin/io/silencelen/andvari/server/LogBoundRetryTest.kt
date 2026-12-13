package io.silencelen.andvari.server

import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.silencelen.andvari.core.model.wire.LogAppendResponse
import io.silencelen.andvari.core.model.wire.LogHead
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * An append's retry (the very frame the caller already stored, sent again) is recognised by the one row its own seq
 * names, compared byte for byte, with no search through the log (spec 03 section 10.3, step 5). Its answer is
 * today's: 200, nothing changes, and the head given is the one the caller may see. A frame that is not a stored
 * frame, at a seq that is not the next one, is refused as today (`409 log_head_moved` with the head), and stores
 * nothing.
 *
 * Change an assertion only with a written security review.
 */
class LogBoundRetryTest {
    private val added = 400

    @Test fun aRetryAndAFreshAppend_costTheSameOnALongLog() = logBoundTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = vault(owner)
        add(v, alice)
        churn(v, alice, 4)
        val retry = role(v, alice)
        suspend fun retrySteps(): Long {
            var status = 0
            val n = steps { status = post(v, owner, retry).status.value }
            assertEquals(200, status, "the retry is answered 200")
            return n
        }
        suspend fun freshSteps(): Long {
            val (frame, to) = nextRole(v, alice)
            var status = 0
            val n = steps { status = post(v, owner, frame).status.value }
            assertEquals(200, status, "a fresh append is stored")
            // Track the head the server now holds.
            val head = headAt(v.vaultId, v.next)
            v.seq = head.seq
            v.head = head.hash
            v.lastAt = head.at
            roleStored(v, alice, to)
            return n
        }
        retrySteps()
        freshSteps()
        val retrySmall = retrySteps()
        val freshSmall = freshSteps()
        // A frame no row holds: the search cannot stop at a match, so it visits every row of the vault's log.
        val absent = "not-a-stored-frame"
        val controlSmall = steps { s.db.read { db -> db.queryOne("SELECT 1 FROM vault_log WHERE vaultId=? AND frame=? AND actor=?", v.vaultId, absent, owner.userId) { 1 } } }

        churn(v, alice, added)

        val retryLarge = retrySteps()
        val freshLarge = freshSteps()
        val controlLarge = steps { s.db.read { db -> db.queryOne("SELECT 1 FROM vault_log WHERE vaultId=? AND frame=? AND actor=?", v.vaultId, absent, owner.userId) { 1 } } }
        // Control: the counter sees a search by frame visit every row of the vault's log.
        assertTrue(controlLarge - controlSmall >= added, "control: a search by frame costs at least one step per added entry ($controlSmall, then $controlLarge)")
        assertTrue(retryLarge - retrySmall <= added / 8, "the retry's work grew from $retrySmall to $retryLarge steps over $added more entries")
        assertTrue(freshLarge - freshSmall <= added / 8, "a fresh append's work grew from $freshSmall to $freshLarge steps over $added more entries")
    }

    @Test fun aRetryAnswersAsToday_andChangesNothing() = logBoundTest {
        val x = exits()
        val v = x.v
        val owner = x.owner
        // Right away: the same frame again.
        val frame = role(v, x.churn)
        val before = stored(v.vaultId)
        val again = post(v, owner, frame)
        assertEquals(200, again.status.value, again.bodyAsText())
        assertEquals(headAt(v.vaultId, v.seq), answerHead(again), "the retry answers the head")
        assertEquals(before, stored(v.vaultId), "the retry changed nothing (log, vault row, grants, rev)")

        // Later, after the head moved: an old frame of the caller, sent again.
        churn(v, x.churn, 3)
        val later = stored(v.vaultId)
        val old = post(v, owner, frame)
        assertEquals(200, old.status.value, old.bodyAsText())
        assertEquals(headAt(v.vaultId, v.seq), answerHead(old), "an old frame sent again answers the head the owner sees")
        assertEquals(later, stored(v.vaultId), "the old frame changed nothing")

        // A member who left sends their leave again: 200, and the head they may see is their exit, as today.
        val bobs = post(v, x.bob, x.bobLeave)
        assertEquals(200, bobs.status.value, bobs.bodyAsText())
        assertEquals(headAt(v.vaultId, x.cut[x.bob.email]!!), answerHead(bobs), "bob's retry answers his exit as the head")
        assertEquals(later, stored(v.vaultId), "bob's retry changed nothing")
    }

    @Test fun aFrameAtAnotherSeqIsRefusedAsToday_andStoresNothing() = logBoundTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = vault(owner)
        add(v, alice)
        churn(v, alice, 5)
        val k = v.seq - 2
        val before = stored(v.vaultId)
        val head = headAt(v.vaultId, v.seq)
        val at = v.at + 1

        // A different frame at a seq already stored (a fork), the same change at an older seq, and one past the next seq.
        val fork = frameOf(v, owner, LogEntry.Role(v.vaultId, k, headAt(v.vaultId, k - 1).hash, owner.userId, at, alice.userId, MemberRole.READER))
        val stale = frameOf(v, owner, LogEntry.Role(v.vaultId, k - 1, headAt(v.vaultId, k - 2).hash, owner.userId, at, alice.userId, MemberRole.WRITER))
        val gap = frameOf(v, owner, LogEntry.Role(v.vaultId, v.seq + 2, v.head, owner.userId, at, alice.userId, MemberRole.READER))
        for ((name, frame) in listOf("a fork at a stored seq" to fork, "the same change at an older seq" to stale, "a seq past the next" to gap)) {
            val r = post(v, owner, frame)
            assertEquals(409, r.status.value, "$name: ${r.bodyAsText()}")
            assertEquals("log_head_moved", r.errorCode(), name)
            val body = WireJson.json.parseToJsonElement(r.bodyAsText()).jsonObject
            assertEquals(head.seq, body["seq"]!!.jsonPrimitive.long, "$name: the refusal names the head")
            assertEquals(head.hash, body["hash"]!!.jsonPrimitive.content, "$name: the refusal names the head's hash")
        }
        assertEquals(before, stored(v.vaultId), "nothing was stored")
    }

    @Test fun aRetryReadsAtMostTheOneRowItsSeqNames() = logBoundTest {
        val owner = member("owner@example.com")
        val alice = member("alice@example.com")
        val v = vault(owner)
        add(v, alice)
        churn(v, alice, 30)
        val frame = role(v, alice)
        churn(v, alice, 30)
        val retry = LogBoundSeam.framesReadDuring(s) { assertEquals(200, post(v, owner, frame).status.value) }
        assertTrue(assertNotNull(retry, "the server counts the log frames it reads") <= 1, "the retry read $retry frames")
        val (next, to) = nextRole(v, alice)
        val fresh = LogBoundSeam.framesReadDuring(s) { ok(v, owner, next) }
        roleStored(v, alice, to)
        assertTrue(assertNotNull(fresh, "the server counts the log frames it reads") <= 1, "a fresh append read $fresh frames")
    }

    private suspend fun answerHead(r: HttpResponse): LogHead =
        WireJson.json.decodeFromString(LogAppendResponse.serializer(), r.bodyAsText()).head
}
