package io.silencelen.andvari.server

import io.ktor.client.statement.bodyAsText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The log fetch of an account cut off by a `remove` or a `leave` (spec 03 section 10.6) reads the cut-off from a value
 * stored when the exit was stored, not from the log: the work it does does not grow with the entries appended after
 * the exit, and it reads no frame beyond the page it serves. Its answer is today's answer, for every way out:
 * removed, left, left while the vault was deleted, and removed, added again and removed again.
 *
 * Change an assertion only with a written security review.
 */
class LogBoundCutOffTest {
    /** How many entries the log grows by between the two measures. A scan visits each of them at least once. */
    private val added = 400

    @Test fun aCutOffMembersLogFetch_doesNotGrowWithTheLogAfterTheirExit() = logBoundTest {
        val x = exits()
        val v = x.v
        val members = x.cutOff
        // One page of one entry each: the page is the same at both measures, so only a scan can make the work grow.
        suspend fun measure(): Map<String, Long> = members.associate { m ->
            val after = x.cut[m.email]!! - 1
            var status = 0
            val n = steps { status = fetch(m, v.vaultId, after).status.value }
            assertEquals(200, status, "${m.email} reads the log after their exit")
            m.email to n
        }
        measure()
        val small = measure()
        val controlSmall = scanSteps(v.vaultId, x.bob.userId)

        churn(v, x.churn, added)

        val large = measure()
        val controlLarge = scanSteps(v.vaultId, x.bob.userId)
        // Control: the counter sees a scan of the log (today's search for a leave visits every row).
        assertTrue(controlLarge - controlSmall >= added, "control: a scan of the log costs at least one step per added entry ($controlSmall, then $controlLarge)")
        val grew = members.filter { m -> large[m.email]!! - small[m.email]!! > added / 8 }
            .map { m -> "${m.email}'s log fetch grew from ${small[m.email]} to ${large[m.email]} steps over $added entries appended after the exit" }
        assertEquals(emptyList(), grew, grew.joinToString("\n"))
    }

    @Test fun aCutOffMembersLogFetch_answersAsToday_forRemoveLeaveLeaveInTheGraceAndRemovedTwice() = logBoundTest {
        val x = exits()
        val v = x.v
        // One entry more after everything, so that no cut-off is simply the head.
        role(v, x.churn)
        val frames = frames(v.vaultId)
        for (m in x.cutOff) {
            val cut = x.cut[m.email]!!
            assertEquals(cut, todayCutOff(v.vaultId, m.userId), "${m.email}: today's reading of the log finds the exit the test stored")
            val p = page(m, v.vaultId)
            assertEquals(headAt(v.vaultId, cut), p.head, "${m.email}: the head they see is their exit")
            assertEquals(frames.take((cut + 1).toInt()), p.entries, "${m.email}: the entries up to and including their exit")
            assertNull(p.deleted, "${m.email}: no deleted (the vault is not deleted)")
            assertNull(p.purged, "${m.email}: no purged")
            val tail = page(m, v.vaultId, cut - 1)
            assertEquals(listOf(frames[cut.toInt()]), tail.entries, "${m.email}: after the entry before the exit, only the exit")
            val none = page(m, v.vaultId, cut)
            assertEquals(emptyList(), none.entries, "${m.email}: nothing after the exit")
            assertEquals(headAt(v.vaultId, cut), none.head, "${m.email}: the head is still the exit")
        }
        // Those who stay read the whole log.
        for (m in listOf(x.owner, x.churn)) {
            assertEquals(frames, wholeLog(m, v.vaultId).first, "${m.email} reads the whole log")
            assertNull(todayCutOff(v.vaultId, m.userId), "${m.email} has no exit")
        }
        // Someone who was never a member reads nothing, as today.
        val stranger = member("stranger@example.com")
        val r = fetch(stranger, v.vaultId)
        assertEquals(403, r.status.value, r.bodyAsText())
        assertEquals("no_grant", r.errorCode())
    }

    @Test fun theCutOffIsStoredWithTheExit_andTheFetchReadsNoFrameBeyondItsPage() = logBoundTest {
        val x = exits()
        val v = x.v
        val wrong = x.observed.filter { (_, expected, stored) -> expected != stored }
            .map { (what, expected, stored) -> "$what: the stored cut-off is $stored, expected $expected" }
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
        for (m in x.cutOff) assertEquals(todayCutOff(v.vaultId, m.userId), storedCutOff(v.vaultId, m.userId), "${m.email}: the stored cut-off is today's")
        for (m in listOf(x.owner, x.churn)) assertNull(storedCutOff(v.vaultId, m.userId), "${m.email} is not cut off")

        churn(v, x.churn, 20)
        for (m in x.cutOff) {
            val cut = x.cut[m.email]!!
            for (after in listOf<Long?>(null, cut - 1, cut)) {
                var served = -1
                val read = framesReadDuring(m, v.vaultId, after) { served = it }
                val n = assertNotNull(read, "the server counts the log frames it reads")
                assertEquals(served.toLong(), n, "${m.email}'s fetch after $after read exactly the $served frames it served")
            }
        }
    }

    /** The frames the server read during one fetch of [m]; [served] gets the number of entries the answer carried. */
    private suspend fun LogBoundWorld.framesReadDuring(m: Me, vaultId: String, after: Long?, served: (Int) -> Unit): Long? =
        LogBoundSeam.framesReadDuring(s) { served(page(m, vaultId, after).entries.size) }
}
