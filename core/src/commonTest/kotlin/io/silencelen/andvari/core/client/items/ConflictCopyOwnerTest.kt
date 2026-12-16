package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.crypto.Bytes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Each record kept at rest for a conflict copy (its job and each of its bodies) names its owner account in the clear
 * beside the seal, and the seal binds that owner. Only a record of THIS account that does not open is given up: once,
 * removed with its bodies, with one notice. A record of another account, one that names no owner (kept before owners
 * were named), and one whose owner was swapped are left as they are: never opened as given up, never removed, never
 * counted as this account's. (KeptBodiesAtRestTest holds another account's record under that account's own seal.)
 *
 * Every case plays [ConflictShape.WINNER_REMOVED_A_FILE] with the lease failing to download: the copy waits with the
 * passport's body kept.
 */
class ConflictCopyOwnerTest {
    private val other = "another-account"

    private fun waiting(): PlayedConflict = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
        val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
        rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
    }

    private fun jobs(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)

    private fun bodies(rig: ConflictFilesRig) = rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX)

    private fun givenUp(rig: ConflictFilesRig) = rig.engine.notices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }

    /** A kept record's name without the owner it names: the copy's id (and file id), as a record that names no owner. */
    private fun unowned(name: String): String = name.substringBefore('@')

    /** The engine started again over the same cache, the server answering nothing: only what the start does is judged. */
    private fun restartOffline(rig: ConflictFilesRig) {
        rig.restart()
        rig.r.server.refuseDownload = null
        rig.server.offline = true
    }

    /** The records as they were, nothing resumed, nothing said, nothing counted, nothing sent. */
    private fun leftAlone(rig: ConflictFilesRig, jobsBefore: List<Pair<String, String>>, bodiesBefore: List<Pair<String, String>>, sentBefore: Int, why: String) {
        assertEquals(jobsBefore, jobs(rig), "the job record stays as it was ($why)")
        assertEquals(bodiesBefore, bodies(rig), "the bodies stay as they were ($why)")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "nothing resumed from it ($why)")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "never counted as this account's ($why)")
        assertTrue(givenUp(rig).isEmpty(), "never given up ($why)")
        assertEquals(sentBefore, rig.server.trail.size, "nothing was sent ($why): ${rig.server.trail}")
    }

    @Test
    fun aDamagedRecordOfThisAccount_isGivenUpOnce_andRemovedWithItsBodies() {
        val rig = waiting().rig
        val (name, _) = jobs(rig).single()
        assertTrue(bodies(rig).isNotEmpty(), "bed: a body is kept")
        rig.r.cache.setClientState(name, Bytes.toB64(ByteArray(80) { 7 }))
        rig.restart()
        rig.settle(1)
        val said = givenUp(rig)
        assertEquals(1, said.size, "one notice: $said")
        assertEquals(ItemNotice.GIVEN_UP_UNREADABLE, said.single().reason)
        assertTrue(jobs(rig).isEmpty(), "the record is removed")
        assertTrue(bodies(rig).isEmpty(), "its bodies are removed with it")
        assertEquals(0, rig.engine.conflictCopiesWaiting())
        rig.settle(2)
        assertEquals(1, givenUp(rig).size, "said once")
    }

    @Test
    fun aRecordOfAnotherAccountThatDoesNotOpen_isLeftAlone() {
        val rig = waiting().rig
        val (name, _) = jobs(rig).single()
        val copyId = unowned(name.removePrefix(ItemStore.CC_JOB_PREFIX))
        // Another account's job and body for a copy of its own, beside this account's waiting one.
        val foreignCopy = "eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee"
        rig.r.cache.setClientState("${ItemStore.CC_JOB_PREFIX}$foreignCopy@$other", Bytes.toB64(ByteArray(80) { 5 }))
        rig.r.cache.setClientState("${ItemStore.CC_BODY_PREFIX}$foreignCopy.ffffffff-ffff-4fff-8fff-ffffffffffff@$other", Bytes.toB64(ByteArray(80) { 6 }))
        val foreign = { states: List<Pair<String, String>> -> states.filter { it.first.endsWith("@$other") } }
        val jobsBefore = foreign(jobs(rig))
        val bodiesBefore = foreign(bodies(rig))
        rig.restart()
        rig.settle(1)
        assertEquals(jobsBefore, foreign(jobs(rig)), "the other account's record stays as it was")
        assertEquals(bodiesBefore, foreign(bodies(rig)), "its body stays as it was")
        assertTrue(givenUp(rig).isEmpty(), "never given up: ${givenUp(rig)}")
        assertEquals(setOf(copyId), rig.engine.waitingConflictCopies(), "only this account's copy waits")
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "only this account's copy is counted")
    }

    @Test
    fun aRecordThatNamesNoOwner_isLeftAlone() {
        val rig = waiting().rig
        // The records as a build before owners were named kept them: the same seals, no owner beside them.
        for ((name, text) in jobs(rig) + bodies(rig)) {
            rig.r.cache.setClientState(name, null)
            rig.r.cache.setClientState(unowned(name), text)
        }
        val jobsBefore = jobs(rig)
        val bodiesBefore = bodies(rig)
        assertTrue(jobsBefore.single().first.none { it == '@' }, "bed: the record names no owner")
        restartOffline(rig)
        val sent = rig.server.trail.size
        rig.settle(1)
        leftAlone(rig, jobsBefore, bodiesBefore, sent, "no owner")
    }

    @Test
    fun aSwappedOwner_failsToOpenUnderThatAccount_andIsLeftAlone() {
        val rig = waiting().rig
        val (name, text) = jobs(rig).single()
        // This account's record with the owner beside it swapped to another account.
        rig.r.cache.setClientState(name, null)
        rig.r.cache.setClientState("${unowned(name)}@$other", text)
        val record = Bytes.fromB64(text)
        assertNotNull(rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, record), "bed: it is this account's by its seal")
        assertNull(FakeKeys(null).also { it.localUserId = other }.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, record), "it does not open as the swapped account's")
        val jobsBefore = jobs(rig)
        val bodiesBefore = bodies(rig)
        restartOffline(rig)
        val sent = rig.server.trail.size
        rig.settle(1)
        leftAlone(rig, jobsBefore, bodiesBefore, sent, "owner swapped")
    }
}
