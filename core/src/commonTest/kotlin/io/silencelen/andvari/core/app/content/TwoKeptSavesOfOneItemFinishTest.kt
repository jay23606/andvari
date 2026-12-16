package io.silencelen.andvari.core.app.content

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.InMemoryBlobs
import io.silencelen.andvari.core.app.InMemoryFillSnapshots
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.client.Backup
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.DurableCache
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.trust.GenesisFieldsRig
import io.silencelen.andvari.core.trust.VerifiedGenesis
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Two saves of one item kept to finish (each new file's upload got no answer, the app opened again between them): the
 * second is the later one. When the first lands, the second still lands over it with its own content and the files of
 * both, each once; where another device changed the item between the two landings, the second is the older one and only
 * its file goes onto the other device's change. A record kept by a build before this rule reads as before.
 */
class TwoKeptSavesOfOneItemFinishTest {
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
        lateinit var id: String
        val fileIds = ArrayList<String>()
    }

    /** A content over a restarted engine of the same copy and stores (the app opened again). */
    private fun Walk.reopen() {
        c.close()
        c = EngineVaultContent(r.restarted(), r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
    }

    /** "Bank" saved and synced; then, offline, one kept save for each of [names] in their order, the app opened again after each. */
    private fun walk(vararg names: String): Walk = bounded {
        val cache = DurableCache()
        val r = ItemRig(cache)
        r.server.echo = true
        val s = Stores()
        val w = Walk(r, cache, s)
        w.c = EngineVaultContent(r.engine, r.crypto, TestHost(r), ContentKeeping(unlock(r), s.moves, s.keptSaves, s.files, s.applied, s.queue)).also { it.gate = TestOnlyOpenGate }
        assertEquals(ActionResult.Ok, w.c.saveLogin(null, login("Bank"), null))
        w.id = w.c.state.items.single { it.name == "Bank" }.itemId
        r.server.offline = true
        for (name in names) {
            val before = w.c.keptSavesWaiting() ?: 0
            w.c.openAttachmentDraft(w.id)
            assertEquals(ActionResult.Ok, w.c.addAttachment("note.txt", name.encodeToByteArray()))
            w.fileIds += assertNotNull(w.c.state.attachmentDraft).added.single().id
            assertNotEquals(ActionResult.Ok, w.c.saveLogin(w.id, login(name), null))
            assertEquals(before + 1, w.c.keptSavesWaiting(), "kept to finish")
            w.reopen()
        }
        w
    }

    /** Every case runs under a bound: nothing here waits on anything, so a wait is a fault. */
    private fun <T> bounded(block: suspend () -> T): T = runBlocking { withTimeout(60_000) { block() } }

    private fun Walk.sync(times: Int = 2) = bounded { repeat(times) { c.syncQuietly() } }

    /** Another device's change of the item at the server (a new revision), with no files. */
    private fun Walk.otherDevice(name: String) {
        val up = r.codec.seal(r.personalKey, r.personal, id, ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-$name")), itemV = (r.server.itemRows[id]?.let { r.codec.openCounted(r.personalKey, it).itemV } ?: 0) + 1)
        val rev = ++r.server.rev
        r.server.itemRows[id] = SyncItem(id, r.personal, rev, 0, rev, false, false, up.formatVersion, up.attachmentIds, up.blob)
    }

    /** The uploads answer in their order as [answers] says (null: answered; a status and code: refused); later ones are answered. */
    private fun Walk.uploadsAnswer(vararg answers: Pair<Int, String>?) {
        var n = 0
        r.server.hold = { route -> if (route == "upload") r.server.uploadRefuseWith = answers.getOrNull(n++) }
    }

    /**
     * The server holds the item once, as [name] made it, naming [files] and holding each; the device shows [name]; one
     * change carried that content; nothing waits or stays kept.
     */
    private fun Walk.ends(name: String, files: Set<String>) {
        val rows = r.server.itemRows.values.filter { !it.deleted }
        assertEquals(1, rows.size, "one item at the server: no conflict copy")
        val row = rows.single()
        assertFalse(row.conflict, "not marked as a conflict")
        val doc: ItemDoc = r.codec.open(r.personalKey, row)
        assertEquals(name, doc.name, "the item's content at the server")
        assertEquals("pw-$name", doc.login?.password)
        assertEquals(files, row.attachmentIds.toSet(), "the files on the item")
        assertEquals(row.attachmentIds.size, row.attachmentIds.distinct().size, "each file once")
        for (f in files) assertTrue(r.server.attachments.containsKey(f), "the server holds $f")
        val carried = r.server.pushes.flatten().filter { m ->
            val up = m.item ?: return@filter false
            m.itemId == id && up.attachmentIds.toSet() == files && r.codec.open(r.personalKey, SyncItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)).name == name
        }
        assertEquals(1, carried.map { it.mutationId }.distinct().size, "one change carried it with its files: ${carried.map { it.mutationId }}")
        assertEquals(name, c.state.items.single { it.itemId == id }.name, "the device shows it")
        assertTrue(cache.pending().isEmpty(), "nothing waits")
        assertEquals(0, c.keptSavesWaiting(), "nothing stays kept")
    }

    // ---- the first kept save lands, then the second ----

    @Test fun twoKeptSaves_theSecondWithTheFilesOfBoth() {
        val w = walk("Bank kept 1", "Bank kept 2")
        w.r.server.offline = false
        w.sync()
        println("ET3|K1K2|files=${w.fileIds}|uploads=${w.r.server.uploads}|pushes=${w.r.server.pushes.map { b -> b.map { it.item?.attachmentIds } }}|notice=${w.c.state.notice}")
        w.ends("Bank kept 2", w.fileIds.toSet())
        for (f in w.fileIds) assertEquals(1, w.r.server.uploads.count { it == f }, "$f went up once")
        assertEquals(1, w.r.server.pushes.flatten().count { it.itemId == w.id && it.item?.attachmentIds?.size == 2 }, "the item with both files was sent once")
        assertEquals("2 ${ContentCopy.KEPT_SAVES_DONE}", w.c.state.notice, "both done; no line of a save of which only the file was kept")
    }

    // ---- the other orders of answers ----

    /** The first save's file is refused for good, the second's answered: the second, with its file; the first is let go. */
    @Test fun theFirstUploadRefused_theSecondWithItsFile() {
        val w = walk("Bank kept 1", "Bank kept 2")
        w.uploadsAnswer(403 to "no_grant")
        w.r.server.offline = false
        w.sync()
        w.r.server.hold = null
        w.ends("Bank kept 2", setOf(w.fileIds[1]))
        assertFalse(w.r.server.attachments.containsKey(w.fileIds[0]), "the refused file is not at the server")
        assertNotEquals(ContentCopy.filesOnly("Bank kept 2", false), w.c.state.notice)
    }

    /**
     * The first save's file gets no answer at first and the second's is answered, so the second lands first; the first
     * lands at the next sync as the older one: only its file goes onto the second, which keeps its content.
     */
    @Test fun theSecondLandsFirst_theFirstAddsOnlyItsFile() {
        val w = walk("Bank kept 1", "Bank kept 2")
        w.uploadsAnswer(503 to "unavailable")
        w.r.server.offline = false
        w.sync(1)
        assertEquals(1, w.c.keptSavesWaiting(), "the first still waits")
        assertEquals("Bank kept 2", w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name, "the second landed first")
        // A kept save that could not get through is tried again at the next unlock: the app opened again.
        w.reopen()
        w.sync()
        w.r.server.hold = null
        w.ends("Bank kept 2", w.fileIds.toSet())
        assertEquals(ContentCopy.filesOnly("Bank kept 1", false), w.c.state.notice, "the first save's content is the older: said")
    }

    // ---- another device between the two landings ----

    /** The first lands, another device changes the item, then the second finishes: the older one, its file only, said. */
    @Test fun anotherDeviceBetweenTheLandings_theSecondIsTheOlder() {
        val w = walk("Bank kept 1", "Bank kept 2")
        w.uploadsAnswer(null, 503 to "unavailable")
        w.r.server.offline = false
        w.sync(1)
        println("ET3|other|files=${w.fileIds}|uploads=${w.r.server.uploads}|tried=${w.r.server.uploadsTried}|kept=${w.c.keptSavesWaiting()}|notice=${w.c.state.notice}")
        assertEquals("Bank kept 1", w.r.codec.open(w.r.personalKey, assertNotNull(w.r.server.itemRows[w.id])).name, "the first landed")
        assertEquals(1, w.c.keptSavesWaiting(), "the second still waits")
        w.otherDevice("Bank other")
        w.reopen()
        w.sync()
        w.r.server.hold = null
        w.ends("Bank other", setOf(w.fileIds[1]))
        assertEquals(ContentCopy.filesOnly("Bank kept 2", false), w.c.state.notice, "the second save's content is not applied: said")
    }

    // ---- records kept by a build before this rule ----

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** The kept saves' records made again by hand without the fields of [dropped]. */
    private fun Walk.recordsWithout(dropped: Set<String>) {
        val records = LocalRecords(unlock(r), r.crypto)
        val opened = records.open(LocalRecords.KEPT_SAVES, assertNotNull(s.keptSaves.bytes))
        val saves = json.parseToJsonElement((opened as Unsealed.Plain).bytes.decodeToString()).jsonArray
        assertTrue(saves.all { x -> dropped.all { it in x.jsonObject } }, "a record of this build names them: ${saves.map { it.jsonObject.keys }}")
        assertEquals(listOf(emptyList(), listOf(saves[0].jsonObject["id"].toString())), saves.map { x -> x.jsonObject.getValue("keptBefore").jsonArray.map { it.toString() } })
        val older = JsonArray(saves.map { x -> JsonObject(x.jsonObject.filterKeys { it !in dropped }) })
        assertTrue(s.keptSaves.write(assertNotNull(records.seal(LocalRecords.KEPT_SAVES, older.toString().encodeToByteArray()))))
    }

    /**
     * Records in an older form: the start, the count, a backup and the policy's attempt while offline do not throw; the
     * finish ends as before this rule: the first save's content with both files, the second's file only, said.
     */
    private fun olderForm(dropped: Set<String>) {
        val w = walk("Bank kept 1", "Bank kept 2")
        w.recordsWithout(dropped)
        w.reopen()
        bounded {
            w.c.syncQuietly()
            assertEquals(2, w.c.keptSavesWaiting())
            assertEquals(ActionResult.Ok, w.c.openExport(ExportKind.BACKUP))
            w.c.setExportAttachments(true)
            val file = assertNotNull(w.c.backupFile("correct horse battery staple", "correct horse battery staple"))
            w.c.closeExport()
            val p = Backup.open(w.r.crypto, "correct horse battery staple", file.bytes).payload
            assertEquals(listOf("Bank kept 2"), p.items.map { it.doc.name }, "the backup holds the second, once")
            assertEquals(2, assertNotNull(w.c.keptChangesForAttempt()).size)
        }
        w.r.server.offline = false
        w.sync()
        w.ends("Bank kept 1", w.fileIds.toSet())
        assertEquals(ContentCopy.filesOnly("Bank kept 2", false), w.c.state.notice)
    }

    @Test fun recordsWithoutTheEarlierKeptSaves_readAsBefore() = olderForm(setOf("keptBefore"))

    @Test fun recordsWithoutWhatWaited_readAsBefore() = olderForm(setOf("before", "beforeSeals", "keptBefore"))
}
