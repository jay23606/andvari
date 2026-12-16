package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * One change id per conflict copy job of [ItemEngine], on every road: the job record kept at rest holds the change id
 * its put goes under, kept before the put leaves, and every try of that put is sent under it. A flagged row's copy that
 * moves to a fresh id keeps the change id of that fresh id with the move, before its put leaves.
 */
class ConflictCopyOneChangeIdTest {
    /** Each job record at rest, opened: its copy id and the change id it keeps (null: none kept). */
    private fun records(rig: ConflictFilesRig): List<Pair<String, String?>> = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).map { (_, text) ->
        val plain = assertNotNull(rig.r.keys.openLocal(rig.r.crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(text)), "rig: the job record opens at rest").decodeToString()
        val parts = plain.split('|', limit = 4)
        assertEquals(4, parts.size, "rig: a header of three fields and the job")
        parts[2] to Json.parseToJsonElement(parts[3]).jsonObject["changeId"]?.jsonPrimitive?.contentOrNull
    }

    /**
     * PROVES: the push side's copy job (this device saved over a co-writer's change with files) keeps, in its record at
     * rest, the change id its put goes under, before the put leaves; the put, once it can go, goes under that id.
     *
     * RED BEFORE: only a held-newer job kept a change id; a job of the push side kept none, and its put's id was made
     * again from the copy's id at each try. "The job record keeps the change id" fails: null.
     */
    @Test
    fun aPushSideJob_keepsItsChangeIdInItsRecordBeforeThePut_andThePutGoesUnderIt() {
        val p = playConflict(ConflictShape.WINNER_REMOVED_A_FILE) { rig, x ->
            val lease = rig.open(rig.r.server.itemRows.getValue(x)).attachments.single { it.name == FILE_LEASE.name }
            rig.r.server.refuseDownload = { id -> if (id == lease.id) 500 to "internal" else null }
        }
        val rig = p.rig
        val (copyId, changeId) = records(rig).single()
        assertTrue(rig.r.server.pushes.flatten().none { it.itemId == copyId }, "rig: the copy's put has not left")
        assertNotNull(changeId, "the job record keeps the change id its put goes under, before the put leaves")
        rig.r.server.refuseDownload = null
        rig.settle(2)
        val puts = rig.r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId == copyId }
        assertTrue(puts.isNotEmpty(), "the copy's put went: ${rig.server.trail}")
        assertEquals(listOf(changeId), puts.map { it.mutationId }.distinct(), "every try of the copy's put goes under the change id its record kept")
    }

    /**
     * PROVES: a flagged row's copy keeps its change id in its record before its first put; when a row of another version
     * is then found under the copy's id and the copy moves to a fresh id, the record keeps the fresh id's change id with
     * the move, before the put under the fresh id leaves; every try of that put goes under it, and it is not the first.
     *
     * RED BEFORE: a flagged row's job kept no change id. "The job record keeps the change id" fails: null.
     */
    @Test
    fun aFlaggedJob_keepsOneChangeIdInItsRecord_andTheFreshIdsChangeIdWithTheMove() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val passport = rig.peerFile(x, FILE_PASSPORT)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(passport)))
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_RECEIPT, ageMs = 0))))
        val marked = rig.peerWrites(x, WINNING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_LEASE, ageMs = 0))), conflict = true)
        val copyId = ConflictCopy.id(rig.r.crypto, x, marked.rev)
        val refused = ArrayList<Mutation>()
        // Every put of a copy is refused for now, and kept here as it was sent.
        rig.server.refusePush = { ms ->
            val copies = ms.filter { it.op == MutationOp.PUT && it.itemId != x }
            refused += copies
            if (copies.isNotEmpty()) 503 to "unavailable" else null
        }
        rig.settle(1)
        val (recorded, first) = records(rig).single()
        assertEquals(copyId, recorded, "rig: the flagged job waits under the copy's id")
        assertNotNull(first, "the job record keeps the change id its put goes under")
        assertTrue(refused.any { it.itemId == copyId }, "rig: the copy's first put was sent and refused")
        assertEquals(listOf(first), refused.filter { it.itemId == copyId }.map { it.mutationId }.distinct(), "the first put went under the change id its record kept")

        rig.peerWrites(copyId, LOSING_DOC.copy(name = "${LOSING_DOC.name} (another version)", notes = "another version under the copy id"))
        val sentBefore = refused.size
        rig.settle(1)
        val freshPuts = refused.drop(sentBefore).filter { it.itemId != copyId }
        assertTrue(freshPuts.isNotEmpty(), "rig: the copy moved to a fresh id and its put there was sent and refused: ${rig.server.trail}")
        val freshId = freshPuts.map { it.itemId }.distinct().single()
        val (stillCopyId, fresh) = records(rig).single()
        assertEquals(copyId, stillCopyId, "rig: the job is still kept under its copy id")
        assertNotNull(fresh, "the job record keeps the fresh id's change id with the move")
        assertTrue(fresh != first, "the fresh id's put goes under a change id of its own, not the first")
        assertEquals(listOf(fresh), freshPuts.map { it.mutationId }.distinct(), "the put under the fresh id went under the change id the record kept")

        rig.server.refusePush = null
        rig.settle(2)
        val landed = rig.r.server.pushes.flatten().filter { it.op == MutationOp.PUT && it.itemId == freshId }
        assertTrue(landed.isNotEmpty(), "the copy's put under the fresh id went: ${rig.server.trail}")
        assertEquals(listOf(fresh), landed.map { it.mutationId }.distinct(), "every try under the fresh id goes under the change id its record kept")
    }
}
