package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one attempt before a copy is removed sends each save kept to finish as a finish of it would make it at that
 * moment: where an earlier kept save's change of the same item waits in the queue, the later save's put keeps the files
 * that change adds and the later save did not take off. Each case runs the attempt on one copy and a finish on a twin
 * made by the same steps, and holds the item the server ends with against the twin's: its content, its files, and each
 * file's bytes.
 */
class KeptSaveInTheAttemptAsFinishedTest {
    private class Stores {
        val moves = InMemoryFillSnapshots()
        val keptSaves = InMemoryFillSnapshots()
        val files = InMemoryBlobs()
        val applied = InMemoryFillSnapshots()
        val queue = InMemorySaveQueue()
    }

    private fun unlock(r: ItemRig): OpenedAccount {
        val seed = ByteArray(32) { 4 }
        val identity = r.crypto.boxKeypairFromSeed(seed)
        val genesis = VerifiedGenesis(GenesisFieldsRig.of(r.userId, Bytes.toB64(identity.publicKey), "instance", r.personal, 0), "00".repeat(32))
        return OpenedAccount(r.userId, ByteArray(32) { 1 }, identity, r.crypto.signKeypairFromSeed(seed), genesis, r.personal, ByteArray(32) { 7 })
    }

    private class TestHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
        override fun offlineCacheAllowed(): Boolean = true
    }

    private fun login(name: String) = LoginInput(name, "me", "pw-$name", listOf("https://example.com"), "", "", false)

    private class Walk(val r: ItemRig, val cache: DurableCache, val s: Stores) {
        lateinit var c: EngineVaultContent
        lateinit var account: OpenedAccount
        lateinit var id: String
    }

    /** Every case runs under a bound: nothing here waits on anything, so a wait is a fault. */
    private fun <T> bounded(block: suspend () -> T): T = runBlocking { withTimeout(60_000) { block() } }

    private fun Walk.reopen() {
        c.close()
        account = unlock(r)
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
    }

    /** A save of Bank named [name] with one new file holding [name], kept to finish (its upload gets no answer). [takeOff]: it takes off every file Bank shows. */
    private fun Walk.kept(name: String, takeOff: Boolean = false) = bounded {
        val before = c.keptSavesWaiting() ?: 0
        c.openAttachmentDraft(id)
        if (takeOff) for (f in assertNotNull(c.state.attachmentDraft).kept.map { it.id }) c.removeAttachment(f)
        assertEquals(ActionResult.Ok, c.addAttachment("note.txt", name.encodeToByteArray()))
        assertNotEquals(ActionResult.Ok, c.saveLogin(id, login(name), null))
        assertEquals(before + 1, c.keptSavesWaiting(), "kept to finish")
    }

    /** "Bank" saved and synced, then offline. */
    private fun start(): Walk = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        r.server.checkAttachmentRefs = true
        // A change sent twice is taken once, as the server does.
        r.server.journal = true
        val s = Stores()
        val w = Walk(r, cache, s)
        w.account = unlock(r)
        w.c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(w.account, s.moves, s.keptSaves, s.files, s.applied, s.queue))
        assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Bank"), null))
        w.id = w.c.state.items.single { it.name == "Bank" }.itemId
        r.server.offline = true
        w
    }

    /** Another device's change of Bank at the server (a new revision), with no files. */
    private fun Walk.otherDevice(name: String) {
        val up = r.codec.seal(r.personalKey, r.personal, id, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name")), itemV = (r.server.itemRows[id]?.let { r.codec.openCounted(r.personalKey, it).itemV } ?: 0) + 1)
        val rev = ++r.server.rev
        r.server.itemRows[id] = SyncItem(id, r.personal, rev, 0, rev, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    /**
     * A sync in which every push gets no answer: the first [rows] kept saves are finished, their files go up and their
     * changes wait in the queue; the account closes as the next one's file goes up, so that save is not finished. Then
     * the app is opened again, offline.
     */
    private fun Walk.rowsWait(rows: Int) {
        var uploads = 0
        var closed = false
        r.server.offline = false
        r.server.hold = { route ->
            r.server.offline = route == "push" || closed
            if (route == "upload" && ++uploads == rows + 1 && !closed) {
                closed = true
                r.server.offline = true
                c.close()
            }
        }
        bounded { c.syncQuietly() }
        r.server.hold = null
        assertTrue(closed, "the account closed as the last kept save's file went up")
        assertTrue(cache.pending().any { it.itemId == id }, "the earlier change waits")
        reopen()
        r.server.offline = true
    }

    /** Kept saves [names] of Bank, each followed by the app opened again; [other]: another device changes Bank first; then [rowsWait]. */
    private fun keptAndWaiting(names: List<String>, rows: Int, other: Boolean = false): Walk {
        val w = start()
        for (n in names) { w.kept(n); w.reopen() }
        if (other) w.otherDevice("Bank other")
        w.rowsWait(rows)
        return w
    }

    private fun io.silencelen.andvari.core.model.Mutation.wire() =
        Mutation(mutationId, op, itemId, vaultId, baseItemRev, item?.let { ItemUpload(it.formatVersion, it.attachmentIds, it.blob) })

    /** What the attempt sends first: the changes that wait in the queue, as they are. */
    private fun Walk.sendRows() = bounded {
        val rows = cache.pending().map { it.wire() }
        if (rows.isNotEmpty()) r.server.push(rows)
    }

    /** Then each kept change as the attempt sends it: its files first, then its item. */
    private fun Walk.sendKept(kept: List<ContentController.KeptChange>) = bounded {
        for (k in kept) {
            val put = k.put ?: continue
            for ((f, body) in k.files) r.server.uploadAttachment(f, k.itemId, k.vaultId, body)
            r.server.push(listOf(put))
        }
    }

    /** The one attempt, as a policy's removal runs it: the kept changes built while the account is open, then sent. */
    private fun Walk.attempt(): List<ContentController.KeptChange> {
        val kept = assertNotNull(bounded { c.keptChangesForAttempt() }, "the kept saves can be read")
        r.server.offline = false
        sendRows()
        sendKept(kept)
        return kept
    }

    /** The twin: the server answers and the kept saves are finished by the syncs. */
    private fun Walk.finish() {
        r.server.offline = false
        bounded { repeat(3) { c.syncQuietly() } }
    }

    /** The item as the server holds it: its content, and each file's bytes as the person attached them, sorted. */
    private data class Held(val name: String, val files: List<String>)

    private fun Walk.held(): Held {
        val row = assertNotNull(r.server.itemRows[id])
        val doc = r.codec.open(r.personalKey, row)
        assertEquals(doc.attachments.map { it.id }.sorted(), row.attachmentIds.sorted(), "the envelope names the files the item names")
        val files = doc.attachments.map { ref ->
            val bytes = assertNotNull(r.server.attachments[ref.id], "the server holds ${ref.name}")
            val key = assertNotNull(ItemCodec.fileKeyOf(ref))
            Attachments.decrypt(r.crypto, key, bytes.copyOfRange(0, Attachments.HEADER_BYTES), bytes.copyOfRange(Attachments.HEADER_BYTES, bytes.size)).decodeToString()
        }
        return Held(doc.name, files.sorted())
    }

    private fun asTwin(case: String, attempt: Walk, twin: Walk): Held {
        val a = attempt.held()
        val t = twin.held()
        println("ET8|$case|attempt=$a|twin=$t|attemptConflict=${attempt.r.server.itemRows[attempt.id]?.conflict}|twinConflict=${twin.r.server.itemRows[twin.id]?.conflict}")
        assertEquals(t, a, "$case: the attempt sends what a finish makes")
        return t
    }

    // ---- 1. the earlier save's row waits, the later one is not finished ----

    @Test fun theEarlierRowWaits_theLaterSaveWithBothFiles() {
        val a = keptAndWaiting(listOf("Bank kept 1", "Bank kept 2"), rows = 1)
        assertEquals(1, a.attempt().size, "only the later save is a kept change; the earlier one waits as a row")
        val t = keptAndWaiting(listOf("Bank kept 1", "Bank kept 2"), rows = 1).also { it.finish() }
        assertEquals(Held("Bank kept 2", listOf("Bank kept 1", "Bank kept 2")), asTwin("row-waits", a, t))
    }

    // ---- 2. the later save took the earlier save's file off ----

    /** Kept 1 is finished and its row waits; kept 2's editor shows its file and takes it off; kept 2 is not finished. */
    private fun takenOff(): Walk {
        val w = start()
        w.kept("Bank kept 1")
        w.reopen()
        w.r.server.offline = false
        w.r.server.hold = { route -> w.r.server.offline = route == "push" }
        bounded { w.c.syncQuietly() }
        w.r.server.hold = null
        w.r.server.offline = true
        assertTrue(w.cache.pending().any { it.itemId == w.id }, "kept 1's change waits")
        assertEquals(0, w.c.keptSavesWaiting(), "kept 1 was handed to the queue")
        w.kept("Bank kept 2", takeOff = true)
        w.reopen()
        return w
    }

    @Test fun theLaterSaveTookTheEarlierFileOff_theServerDoesNotNameIt() {
        val a = takenOff()
        a.attempt()
        val t = takenOff().also { it.finish() }
        assertEquals(Held("Bank kept 2", listOf("Bank kept 2")), asTwin("taken-off", a, t))
    }

    // ---- 3. three kept saves, the first two as rows ----

    @Test fun threeKeptTheFirstTwoAsRows_asTheTwin() {
        val names = listOf("Bank kept 1", "Bank kept 2", "Bank kept 3")
        val a = keptAndWaiting(names, rows = 2)
        assertEquals(1, a.attempt().size, "only the last save is a kept change")
        val t = keptAndWaiting(names, rows = 2).also { it.finish() }
        assertEquals(Held("Bank kept 3", names), asTwin("three", a, t))
    }

    // ---- 4. the later save is the older one ----

    @Test fun theLaterSaveIsTheOlderOne_asTheTwin() {
        val names = listOf("Bank kept 1", "Bank kept 2")
        val a = keptAndWaiting(names, rows = 1, other = true)
        a.attempt()
        val t = keptAndWaiting(names, rows = 1, other = true).also { it.finish() }
        assertEquals(Held("Bank other", names), asTwin("older", a, t))
    }

    // ---- 5. the attempt twice ----

    /** The doc a put carries, and the files it names. */
    private fun Walk.docOf(put: Mutation): Pair<String, List<String>> {
        val up = assertNotNull(put.item)
        val doc = r.codec.open(r.personalKey, SyncItem(put.itemId, put.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))
        return doc.name to doc.attachments.map { it.id }.sorted()
    }

    /**
     * The first attempt builds its put and sends the rows (the earlier row lands), and is cut before the put is sent;
     * the attempt then runs again from the copy as it is.
     */
    @Test fun theAttemptTwice_theSameChange() {
        val names = listOf("Bank kept 1", "Bank kept 2")
        val a = keptAndWaiting(names, rows = 1)
        val first = assertNotNull(assertNotNull(bounded { a.c.keptChangesForAttempt() }).single().put)
        a.r.server.offline = false
        a.sendRows()
        val second = a.attempt().single()
        val again = assertNotNull(second.put)
        println("ET8|twice|sameId=${first.mutationId == again.mutationId}|first=${a.docOf(first)}|second=${a.docOf(again)}|base=${first.baseItemRev}/${again.baseItemRev}")
        assertEquals(first.mutationId, again.mutationId, "the second attempt sends the same change")
        assertEquals(a.docOf(first), a.docOf(again), "with the same content")
        val t = keptAndWaiting(names, rows = 1).also { it.finish() }
        assertEquals(Held("Bank kept 2", names), asTwin("twice", a, t))
    }

    // ---- 6. the account locked ----

    @Test fun theAccountLocked_notSentAndNothingThrows() {
        val a = keptAndWaiting(listOf("Bank kept 1", "Bank kept 2"), rows = 1)
        a.r.keys.locked = true
        val kept = assertNotNull(bounded { a.c.keptChangesForAttempt() })
        assertEquals(1, kept.size)
        assertNull(kept.single().put, "nothing is sealed: counted as not sent")
    }
}
