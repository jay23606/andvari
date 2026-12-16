package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The header sealed inside each record kept at rest for a conflict copy carries the whole record key: a job's kind, owner
 * and copy; a body's kind, owner, copy and file. Opened, a header that names another owner is left alone (never given up,
 * never removed); one that names this owner with any other part of the key different is given up as unreadable, once,
 * with its record and bodies removed. So is a job whose own copy id is not the one it was kept under.
 *
 * Every case plays [ConflictShape.WINNER_REMOVED_A_FILE] with the lease failing to download: the copy waits with the
 * passport's body kept. Each record is sealed again under this account's own seal with its header changed, so only the
 * header is judged.
 */
class ConflictCopyRecordKeyTest {
    private val other = "another-account"

    private fun waiting(): ConflictFilesRig = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
        val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }.rig

    private fun jobs(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun bodies(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX)

    private fun givenUp(rig: ConflictFilesRig) = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }

    /** [text] opened, its first [n] header fields changed by [change] (and the rest by [rest]), sealed again under this account. */
    private fun resealed(rig: ConflictFilesRig, text: String, n: Int, change: (List<String>) -> List<String>, rest: (String) -> String = { it }): String {
        val plain = rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text))!!
        val s = plain.decodeToString()
        val parts = s.split('|', limit = n + 1)
        assertEquals(n + 1, parts.size, "bed: a header of $n fields")
        val again = (change(parts.take(n)) + rest(parts[n])).joinToString("|").encodeToByteArray()
        return Bytes.toB64(rig.r.keys.sealLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, again)!!)
    }

    private fun swapped(fields: List<String>, at: Int, value: String) = fields.mapIndexed { i, f -> if (i == at) value else f }

    private fun givenUpOnce(rig: ConflictFilesRig, why: String) {
        val said = givenUp(rig)
        assertEquals(1, said.size, "one notice ($why): $said")
        assertEquals(ItemNotice.GIVEN_UP_UNREADABLE, said.single().reason, why)
        assertTrue(jobs(rig).isEmpty(), "the record is removed ($why)")
        assertTrue(bodies(rig).isEmpty(), "its bodies are removed with it ($why)")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "nothing waits ($why)")
        rig.settle(2)
        assertEquals(1, givenUp(rig).size, "said once ($why)")
    }

    // ---- the job ----

    private fun jobChanged(change: (List<String>) -> List<String>, rest: (String) -> String = { it }): ConflictFilesRig {
        val rig = waiting()
        val (name, text) = jobs(rig).single()
        assertEquals(listOf(ItemEngine.JOB_KIND, rig.r.keys.localUserId, name.removePrefix(ItemStore.CC_JOB_PREFIX).substringBefore('@')), rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text))!!.decodeToString().split('|').take(3), "bed: the job's header is its whole record key")
        rig.r.cache.setClientState(name, resealed(rig, text, 3, change, rest))
        rig.restart()
        rig.settle(1)
        return rig
    }

    @Test
    fun aJobWhoseHeaderNamesAnotherOwner_isLeftAlone() {
        var before: List<Pair<String, String>> = emptyList()
        val rig = waiting()
        val (name, text) = jobs(rig).single()
        rig.r.cache.setClientState(name, resealed(rig, text, 3, { swapped(it, 1, other) }))
        before = jobs(rig)
        val bodiesBefore = bodies(rig)
        rig.restart()
        rig.r.server.refuseDownload = null
        rig.server.offline = true
        val sent = rig.server.trail.size
        rig.settle(1)
        assertEquals(before, jobs(rig), "the record stays as it was")
        assertEquals(bodiesBefore, bodies(rig), "the bodies stay as they were")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "nothing resumed from it")
        assertTrue(givenUp(rig).isEmpty(), "never given up")
        assertEquals(sent, rig.server.trail.size, "nothing was sent")
    }

    @Test
    fun aJobWhoseHeaderNamesAnotherCopy_isGivenUpAsUnreadable() {
        givenUpOnce(jobChanged({ swapped(it, 2, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee") }), "another copy in the header")
    }

    @Test
    fun aJobWhoseHeaderNamesAnotherKind_isGivenUpAsUnreadable() {
        givenUpOnce(jobChanged({ swapped(it, 0, ItemEngine.BODY_KIND) }), "another kind in the header")
    }

    @Test
    fun aJobWhoseOwnCopyIdIsAnother_isGivenUpAsUnreadable() {
        var copyId = ""
        val rig = jobChanged({ copyId = it[2]; it }) { json ->
            assertTrue("\"copyId\":\"$copyId\"" in json, "bed: the job names its copy")
            json.replace("\"copyId\":\"$copyId\"", "\"copyId\":\"eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee\"")
        }
        givenUpOnce(rig, "the job's own copy id")
    }

    /** PROVES: a flagged row's job kept under another copy id is dropped with its bodies, and nothing is said of it. */
    @Test
    fun aFlaggedJobWhoseOwnCopyIdIsAnother_isDroppedWithNothingSaid() {
        var copyId = ""
        val rig = jobChanged({ copyId = it[2]; it }) { json ->
            assertTrue("\"copyId\":\"$copyId\"" in json, "bed: the job names its copy")
            val moved = json.replace("\"copyId\":\"$copyId\"", "\"copyId\":\"eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee\"")
            if ("\"road\":\"PUSH\"" in moved) moved.replace("\"road\":\"PUSH\"", "\"road\":\"FLAGGED\"") else moved.replaceFirst("{", "{\"road\":\"FLAGGED\",")
        }
        assertTrue(givenUp(rig).isEmpty(), "a flagged row's copy says nothing: ${givenUp(rig)}")
        assertTrue(jobs(rig).isEmpty(), "the record is removed")
        assertTrue(bodies(rig).isEmpty(), "its bodies are removed with it")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "nothing waits")
    }

    // ---- a body ----

    private fun bodyChanged(change: (List<String>) -> List<String>): ConflictFilesRig {
        val rig = waiting()
        val (name, text) = bodies(rig).first()
        val key = name.removePrefix(ItemStore.CC_BODY_PREFIX).substringBefore('@')
        assertEquals(listOf(ItemEngine.BODY_KIND, rig.r.keys.localUserId, key.substringBefore('.'), key.substringAfter('.')), rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text))!!.decodeToString().split('|').take(4), "bed: the body's header is its whole record key")
        rig.r.cache.setClientState(name, resealed(rig, text, 4, change))
        rig.restart()
        rig.settle(1)
        return rig
    }

    @Test
    fun aBodyWhoseHeaderNamesAnotherOwner_isNeverGivenUpFor_andTheCopyStillWaits() {
        val rig = bodyChanged { swapped(it, 1, other) }
        assertTrue(givenUp(rig).isEmpty(), "never given up: ${givenUp(rig)}")
        assertEquals(1, rig.engine.waitingConflictCopies().size, "the copy still waits")
        assertEquals(1, jobs(rig).size, "its job is kept")
    }

    @Test
    fun aBodyWhoseHeaderNamesAnotherCopy_givesTheCopyUpAsUnreadable() {
        givenUpOnce(bodyChanged { swapped(it, 2, "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee") }, "another copy in a body's header")
    }

    @Test
    fun aBodyWhoseHeaderNamesAnotherFile_givesTheCopyUpAsUnreadable() {
        givenUpOnce(bodyChanged { swapped(it, 3, "ffffffff-ffff-4fff-8fff-ffffffffffff") }, "another file in a body's header")
    }

    @Test
    fun aBodyWhoseHeaderNamesAnotherKind_givesTheCopyUpAsUnreadable() {
        givenUpOnce(bodyChanged { swapped(it, 0, ItemEngine.JOB_KIND) }, "another kind in a body's header")
    }
}
