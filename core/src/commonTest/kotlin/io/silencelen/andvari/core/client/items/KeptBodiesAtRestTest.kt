package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * What this device keeps at rest for a change with files that has not reached the server: a conflict copy's job and its
 * file bodies, and a save's own upload bodies until the put naming them is answered. Each is sealed with the account's
 * local seal, for its own purpose: it never opens under another purpose or for another account, never holds plaintext,
 * and goes once its change landed.
 */
class KeptBodiesAtRestTest {
    private val crypto = createCryptoProvider()

    @Test
    fun theTestKeysLocalSeal_opensOnlyForTheSamePurposeAndAccount_andHoldsNoPlaintext() {
        val keys = FakeKeys(null)
        val plain = ByteArray(200) { (it * 3 + 1).toByte() }
        val sealed = keys.sealLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, plain.copyOf())
        assertContentEquals(plain, keys.openLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, sealed), "opens for its own purpose")
        assertNull(keys.openLocal(crypto, ItemEngine.LOCAL_UPLOAD_BODIES, sealed), "never under another purpose")
        val other = FakeKeys(null).also { it.localUserId = "another-account" }
        assertNull(other.openLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, sealed), "never for another account")
        val changed = sealed.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() }
        assertNull(keys.openLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, changed), "never once changed at rest")
        assertFalse(ConflictFilesRig().holdsPlain(sealed, plain), "not an identity function: no plaintext in it")
        assertFalse(sealed.contentEquals(keys.sealLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, plain.copyOf())), "a fresh nonce each time")
    }

    @Test
    fun aWaitingCopysJobAndBodies_areSealedForTheirPurpose_andAnotherAccountResumesNothing() {
        val p = playConflict(ConflictShape.LOSER_ADDED_A_FILE) { rig, x -> rig.server.refuseUpload = { itemId -> if (itemId != x) 413 to WireErrors.QUOTA_EXCEEDED else null } }
        val rig = p.rig
        rig.settle()
        val jobs = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)
        val bodies = rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX)
        assertEquals(1, jobs.size, "one job kept at rest")
        assertEquals(p.losing.attachments.size, bodies.size, "one kept body per file of the losing version")
        for ((_, text) in jobs + bodies) {
            val record = Bytes.fromB64(text)
            assertNotNull(rig.r.keys.openLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, record), "opens for its own purpose")
            assertNull(rig.r.keys.openLocal(crypto, ItemEngine.LOCAL_UPLOAD_BODIES, record), "never under another purpose")
        }
        assertEquals(1, rig.engine.conflictCopiesWaiting(), "counted as one change not sent")

        // The same cache opened by an engine whose seal is another account's (the server answering nothing, so only what
        // the start of the session does is judged): nothing of it opens, nothing resumes, and the records stay as they were.
        rig.r.keys.localUserId = "another-account"
        rig.restart()
        rig.server.refuseUpload = null
        rig.server.offline = true
        val before = rig.server.trail.size
        rig.settle(1)
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "no job resumed from a record that does not open")
        assertEquals(jobs, rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX), "the record stays as it was")
        assertEquals(bodies, rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX), "the bodies stay as they were")
        assertEquals(before, rig.server.trail.size, "nothing was sent: ${rig.server.trail}")

        // Back under its own account the copy resumes and lands; job and bodies go together.
        rig.r.keys.localUserId = FakeKeys(null).localUserId
        rig.restart()
        rig.server.offline = false
        rig.settle()
        assertCopyLanded(p, p.losingPlain, expectLosing = true, why = "resumed")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "the job is gone once the copy landed")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX).isEmpty(), "its bodies are gone with it")
        assertEquals(0, rig.engine.conflictCopiesWaiting())
    }

    /** A save whose put waited past the server's sweep of its upload: the upload goes up again from the kept body, the put once more. */
    @Test
    fun aSavesPutThatWaitedPastTheSweep_reuploadsItsKeptBody_andIsSentAgainOnce() {
        val receipt = FILE_RECEIPT.bytes
        for (refusedAgain in listOf(false, true)) {
            val why = if (refusedAgain) "refused again" else "lands"
            val rig = ConflictFilesRig()
            val x = rig.r.id()
            val ref = AttachmentRef(rig.r.id(), FILE_RECEIPT.name, receipt.size.toLong(), Bytes.toB64(crypto.randomBytes(32)))
            rig.server.refusePush = { 503 to "unavailable" }
            runBlocking { rig.engine.save(null, BASE_DOC.copy(attachments = listOf(ref)), rig.shared, uploads = listOf(NewAttachment(ref, receipt.copyOf())), draftItemId = x) }
            assertTrue(rig.r.cache.pending().any { it.itemId == x && it.op == MutationOp.PUT }, "the put waits in the queue ($why)")
            val kept = rig.r.cache.clientStates(ItemStore.UPLOAD_BODY_PREFIX)
            assertEquals(listOf(ItemStore.UPLOAD_BODY_PREFIX + ref.id), kept.map { it.first }, "the upload's body is kept ($why)")
            assertFalse(rig.holdsPlain(Bytes.fromB64(kept.single().second), receipt), "kept sealed, never as plaintext ($why)")
            assertNull(rig.r.keys.openLocal(crypto, ItemEngine.LOCAL_CONFLICT_COPY, Bytes.fromB64(kept.single().second)), "sealed for its own purpose ($why)")
            val firstBody = rig.r.server.attachments.getValue(ref.id).copyOf()

            rig.r.now += 2 * ConflictFilesRig.DAY_MS
            assertTrue(ref.id in rig.server.sweepAsTheServerDoes(), "the server swept the upload no item names ($why)")
            rig.server.refusePush = null
            if (refusedAgain) rig.server.refuseRow = { m -> if (m.itemId == x) WireErrors.UNKNOWN_ATTACHMENT else null }
            rig.settle(2)

            val t = rig.server.trail
            val puts = t.filter { it.startsWith("put:$x:") }
            if (refusedAgain) {
                assertEquals(listOf("put:$x:rejected", "put:$x:rejected"), puts, "sent again once, never twice ($why): $t")
                assertNull(rig.r.server.itemRows[x], why)
            } else {
                assertEquals(listOf("put:$x:rejected", "put:$x:applied"), puts, "refused, then sent again once and applied ($why): $t")
                val up = t.lastIndexOf("upload:${ref.id}:$x")
                assertTrue(up in t.indexOf("put:$x:rejected") until t.indexOf("put:$x:applied"), "uploaded again between the two sends ($why): $t")
                assertEquals(listOf(ref.id), rig.r.server.itemRows.getValue(x).attachmentIds, why)
                assertContentEquals(firstBody, rig.r.server.attachments[ref.id], "byte for byte the body first sent ($why)")
                assertContentEquals(receipt, rig.plainOnServer(ref), "the file opens ($why)")
                assertTrue(rig.r.cache.clientStates(ItemStore.UPLOAD_BODY_PREFIX).isEmpty(), "the body goes once the put was applied ($why)")
            }
        }
    }

    @Test
    fun aSavesKeptBody_goesOnceThePutNamingItIsApplied() {
        val rig = ConflictFilesRig()
        val ref = AttachmentRef(rig.r.id(), FILE_LEASE.name, FILE_LEASE.bytes.size.toLong(), Bytes.toB64(crypto.randomBytes(32)))
        runBlocking { rig.engine.save(null, BASE_DOC.copy(attachments = listOf(ref)), rig.shared, uploads = listOf(NewAttachment(ref, FILE_LEASE.bytes.copyOf()))) }
        assertTrue(rig.liveRows().any { ref.id in it.attachmentIds }, "the save landed")
        assertTrue(rig.r.cache.clientStates(ItemStore.UPLOAD_BODY_PREFIX).isEmpty(), "nothing stays kept")
    }
}
