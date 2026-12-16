package io.silencelen.andvari.core.client

import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.crypto.Bytes
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A job record of [SyncEngine] kept at rest whose own copy id is not the one it was kept under: a flagged row's job is
 * dropped with its bodies, and nothing is said of it, as every line of a flagged row's copy belongs to the pushing device.
 *
 * The scene: this device holds an item with one file; a co-writer's change lands that this device never pulls; another
 * put made from the revision before it wins over it, and the server holds that value marked. The pull's pass makes the
 * flagged job, its files go up, its put is refused, so the job waits, kept at rest.
 */
class SyncEngineConflictCopyRecordKeyTest {
    private val jobPrefix = "sync.ccjob."
    private val bodyPrefix = "sync.ccbody."
    private val recordKind = "sync-conflict-copy"

    private fun givenUp(rig: SyncCopyRig) = rig.engine.conflictCopyNotices().filter { it.kind == ItemNotice.CONFLICT_COPY_GIVEN_UP }

    private suspend fun waiting(): SyncCopyRig {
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
        rig.server.refusePush = { ms -> if (ms.any { it.itemId == copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        rig.server.refusePush = null
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "rig: the flagged job waits")
        return rig
    }

    /** PROVES: a flagged row's job kept under another copy id is dropped with its bodies, and nothing is said of it. */
    @Test
    fun aFlaggedJobWhoseOwnCopyIdIsAnother_isDroppedWithNothingSaid() = runBlocking<Unit> {
        val rig = waiting()
        val (name, text) = rig.cache.clientStates(jobPrefix).single()
        assertTrue(rig.cache.clientStates(bodyPrefix).isNotEmpty(), "rig: a body is kept")
        val plain = assertNotNull(rig.member.openLocalRecord(recordKind, Bytes.fromB64(text)), "rig: the job record opens at rest").decodeToString()
        val parts = plain.split('|', limit = 4)
        assertEquals(4, parts.size, "rig: a header of three fields")
        val copyId = parts[2]
        assertEquals(name.removePrefix(jobPrefix).substringBefore('@'), copyId, "rig: the header names the copy it is kept under")
        val json = parts[3]
        assertTrue("\"copyId\":\"$copyId\"" in json, "rig: the job names its copy")
        val moved = json.replace("\"copyId\":\"$copyId\"", "\"copyId\":\"eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee\"")
        val flagged = if ("\"road\":\"PUSH\"" in moved) moved.replace("\"road\":\"PUSH\"", "\"road\":\"FLAGGED\"") else if ("\"road\":" in moved) moved else moved.replaceFirst("{", "{\"road\":\"FLAGGED\",")
        val again = (parts.take(3) + flagged).joinToString("|").encodeToByteArray()
        rig.cache.setClientState(name, Bytes.toB64(rig.member.sealLocalRecord(recordKind, again)))

        rig.restart()
        rig.server.offline += SyncCopyServer.THIS_DEVICE
        rig.settle(1)

        assertTrue(givenUp(rig).isEmpty(), "a flagged row's copy says nothing: ${givenUp(rig)}")
        assertTrue(rig.cache.clientStates(jobPrefix).isEmpty(), "the record is removed")
        assertTrue(rig.cache.clientStates(bodyPrefix).isEmpty(), "its bodies are removed with it")
        assertEquals(0, rig.engine.conflictCopiesWaiting(), "nothing waits")
    }
}
