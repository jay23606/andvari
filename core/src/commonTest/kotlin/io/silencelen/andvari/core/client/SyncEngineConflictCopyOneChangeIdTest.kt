package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.Mutation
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
 * One change id per conflict copy job of [SyncEngine], on every road: the job record kept at rest holds the change id its
 * put goes under, kept before the put leaves, and every try of that put is sent under it.
 *
 * The scene: this device holds an item with one file; a co-writer's change lands that this device never pulls; another
 * put made from the revision before it wins over it, and the server holds that value marked. The pull's pass makes the
 * flagged job, its files go up, its put is refused, so the job waits, kept at rest.
 */
class SyncEngineConflictCopyOneChangeIdTest {
    private val jobPrefix = "sync.ccjob."
    private val recordKind = "sync-conflict-copy"

    /** Each job record at rest, opened: its copy id and the change id it keeps (null: none kept). */
    private fun records(rig: SyncCopyRig): List<Pair<String, String?>> = rig.cache.clientStates(jobPrefix).map { (_, text) ->
        val plain = assertNotNull(rig.member.openLocalRecord(recordKind, Bytes.fromB64(text)), "rig: the job record opens at rest").decodeToString()
        val parts = plain.split('|', limit = 4)
        assertEquals(4, parts.size, "rig: a header of three fields and the job")
        parts[2] to Json.parseToJsonElement(parts[3]).jsonObject["changeId"]?.jsonPrimitive?.contentOrNull
    }

    /**
     * PROVES: a flagged row's copy job keeps, in its record at rest, the change id its put goes under; its refused put went
     * under that id, and once the server takes puts again, every try goes under it.
     *
     * RED BEFORE: only a held-newer job kept a change id; a flagged row's job kept none, and its put's id was made again
     * from the copy's id at each try. "The job record keeps the change id" fails: null.
     */
    @Test
    fun aFlaggedJob_keepsItsChangeIdInItsRecord_andEveryTryOfItsPutGoesUnderIt() = runBlocking<Unit> {
        val rig = SyncCopyRig()
        val x = rig.coWriter.newItemId()
        val passport = rig.file(x, "passport-scan.pdf", rig.passportPlain, rig.server.now - 2 * 86_400_000L)
        rig.write(x, rig.base.copy(attachments = listOf(passport)))
        rig.engine.sync()
        val receipt = rig.file(x, "receipt.png", rig.receiptPlain, rig.server.now)
        rig.write(x, rig.losing.copy(attachments = listOf(passport, receipt)))
        val lease = rig.file(x, "lease.pdf", ByteArray(900) { (it * 13 + 1).toByte() }, rig.server.now)
        rig.write(x, rig.winning.copy(attachments = listOf(passport, lease)))
        val marked = rig.server.rows.getValue(x).copy(conflict = true)
        rig.server.rows[x] = marked
        val copyId = rig.copyIdOf(x, marked.rev)
        val refused = ArrayList<Mutation>()
        rig.server.refusePush = { ms ->
            val copies = ms.filter { it.op == "put" && it.itemId == copyId }
            refused += copies
            if (copies.isNotEmpty()) 503 to "unavailable" else null
        }
        rig.settle(1)
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: the flagged job waits")
        val (recorded, changeId) = records(rig).single()
        assertEquals(copyId, recorded, "rig: the job is kept under the copy's id")
        assertNotNull(changeId, "the job record keeps the change id its put goes under")
        assertTrue(refused.isNotEmpty(), "rig: the copy's put was sent and refused")
        assertEquals(listOf(changeId), refused.map { it.mutationId }.distinct(), "the refused put went under the change id the record kept")

        rig.server.refusePush = null
        rig.settle(2)
        val puts = rig.server.pushed.filter { it.m.op == "put" && it.m.itemId == copyId }.map { it.m }
        assertTrue(puts.isNotEmpty(), "the copy's put went: ${rig.server.trail}")
        assertEquals(listOf(changeId), puts.map { it.mutationId }.distinct(), "every try of the copy's put goes under the change id its record kept")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "the job ended")
    }
}
