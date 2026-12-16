package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.core.client.AttachmentRef
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.NewAttachment
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.Items
import io.silencelen.andvari.server.queryOne
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Restores of an item with files against the real server (its own restore route, its own file rules, its own sweep):
 * the server keeps a trashed item's files and every file a kept version names (spec 02 §6, §7), so a restore from the
 * trash and a restore of an archived version both bring the item back with those files, bound to it, and each opens on
 * every member's device. Neither uploads a file again. Uses only what the engine and the server already offer; the
 * version restore takes the shared content's own steps (read the history, open the version, `versionDocForRestore`,
 * save over the live item).
 */
class TrashRestoreFilesJourneyTest {
    private fun <T> ItemResult<T>.ok(what: String): T = when (this) {
        is ItemResult.Ok -> value
        is ItemResult.Failed -> throw AssertionError("$what: $why")
    }

    private val passport = ByteArray(70_000) { (it * 7 + 3).toByte() }
    private val receipt = ByteArray(1_234) { (it * 31 + 17).toByte() }
    private val locker = ItemDoc(type = "login", name = "Locker", login = LoginData(username = "locker-admin", password = "pw-a"), notes = "the code is on the card")

    private fun audits(s: TestServer, type: String): Long =
        s.services.db.read { c -> c.queryOne("SELECT COUNT(*) FROM audit WHERE type=?", type) { it.getLong(1) } } ?: 0L

    /** The server's own sweep, driven past its limit on the server's own clock (its day compressed to a minute). */
    private fun sweep(s: TestServer) {
        s.services.attachments.orphanTtlMs = 60_000
        s.advance(120_000)
        s.services.attachments.sweepOrphans()
    }

    @Test fun anItemWithFiles_keptInTheTrashThroughTheSweep_restoredByAWriter_opensOnBothDevices() {
        TestServer().use { it.journey { val s = this
            Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.com")
            val ah = s.device("alice")
            Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.com", trustGate = true)
            val bh = s.device("bob")
            Steps.registerThrough(bh, s.origin, Steps.enrolLink(s), "bob@example.com", trustGate = true)
            connect(ah, bh, s.origin)
            val a = ah.account(s.origin)!!
            val b = bh.account(s.origin)!!
            a.synced()
            val v = a.ok(null, LogAction.Create("Family"))
            a.ok(v, LogAction.Add(b.userId, "writer"))
            a.synced()
            accept(b, v)
            b.synced()

            fun refOf(name: String, bytes: ByteArray) =
                AttachmentRef(Bytes.uuidV4FromBytes(ah.crypto.randomBytes(16)), name, bytes.size.toLong(), Bytes.toB64(ah.crypto.randomBytes(32)))
            val pRef = refOf("passport-scan.pdf", passport)
            val rRef = refOf("receipt.png", receipt)
            val expected = mapOf("passport-scan.pdf" to passport, "receipt.png" to receipt)
            val deleted = locker.copy(attachments = listOf(pRef, rRef))
            val x = a.items.save(null, deleted, v, uploads = listOf(NewAttachment(pRef, passport.copyOf()), NewAttachment(rRef, receipt.copyOf()))).ok("Alice's item with its files").itemId
            b.synced()
            assertNotNull(b.items.item(x), "Bob holds Alice's item")
            val stored = listOf(pRef, rRef).associate { ref ->
                ref.id to assertNotNull(s.services.db.read { c -> s.services.attachments.rowById(c, ref.id) }, "${ref.name} is on the server").let { it.sha256 to it.createdAt }
            }

            // Alice deletes it. Its files stay while it is in the trash, also through the server's sweep.
            a.items.remove(x).ok("Alice deletes the item")
            b.synced()
            assertTrue(assertNotNull(s.services.db.read { c -> Items.byId(c, x) }).deleted, "the item is in the trash")
            sweep(s)
            for (ref in listOf(pRef, rRef)) {
                val row = assertNotNull(s.services.db.read { c -> s.services.attachments.rowById(c, ref.id) }, "${ref.name} is kept while the item is in the trash")
                assertEquals(x, row.itemId, "${ref.name} is still bound to the item")
            }

            // Bob, a writer, restores it from his trash.
            val uploadsBefore = audits(s, "attachment_upload")
            val entry = b.items.deletedItems().ok("Bob's trash").single { it.itemId == x }
            b.items.restoreDeleted(x, entry.vaultId, assertNotNull(entry.doc, "the trash names the item")).ok("Bob restores the item")
            b.synced()
            a.synced()

            val held = assertNotNull(s.services.db.read { c -> Items.byId(c, x) })
            assertFalse(held.deleted, "the item is live again")
            assertEquals(listOf(pRef.id, rRef.id), held.attachmentIds, "the server's row names the item's files")
            for (ref in listOf(pRef, rRef)) {
                val row = assertNotNull(s.services.db.read { c -> s.services.attachments.rowById(c, ref.id) }, "${ref.name} is on the server")
                assertEquals(x, row.itemId, "${ref.name} is bound to the item")
                assertEquals(stored.getValue(ref.id), row.sha256 to row.createdAt, "${ref.name} is the same stored file, not a new upload")
            }
            assertEquals(uploadsBefore, audits(s, "attachment_upload"), "no file was uploaded again")

            val doc = assertNotNull(a.items.open(x), "Alice holds the item again").doc
            assertEquals(deleted.name, doc.name)
            assertEquals(deleted.login, doc.login, "the item's login is as deleted")
            assertEquals(deleted.notes, doc.notes, "the item's notes are as deleted")
            assertEquals(deleted.attachments, doc.attachments, "every file ref is as deleted")
            for (ref in doc.attachments) {
                assertContentEquals(expected.getValue(ref.name), a.items.downloadAttachment(ref).ok("${ref.name} on Alice's device"))
                assertContentEquals(expected.getValue(ref.name), b.items.downloadAttachment(ref).ok("${ref.name} on Bob's device"))
            }
            assertTrue(b.items.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${b.items.notices().map { it.kind }}")

            // And the next sweep keeps them: the live item names them.
            sweep(s)
            for (ref in doc.attachments) {
                assertContentEquals(expected.getValue(ref.name), b.items.downloadAttachment(ref).ok("${ref.name} on Bob's device after the next sweep"))
            }
        } }
    }

    @Test fun restoringAnArchivedVersion_keepsTheFileOnlyThatVersionNamed() {
        TestServer().use { it.journey { val s = this
            Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.com")
            val ah = s.device("alice")
            Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.com", trustGate = true)
            val a = ah.account(s.origin)!!
            a.synced()
            val p = assertNotNull(a.personalVaultId, "the personal vault is in force")

            fun refOf(name: String, bytes: ByteArray) =
                AttachmentRef(Bytes.uuidV4FromBytes(ah.crypto.randomBytes(16)), name, bytes.size.toLong(), Bytes.toB64(ah.crypto.randomBytes(32)))
            val pRef = refOf("passport-scan.pdf", passport)
            val rRef = refOf("receipt.png", receipt)
            val expected = mapOf("passport-scan.pdf" to passport, "receipt.png" to receipt)

            val x = a.items.save(null, locker.copy(attachments = listOf(pRef)), p, uploads = listOf(NewAttachment(pRef, passport.copyOf()))).ok("the first save").itemId
            val second = locker.copy(notes = "the second save, with the receipt", attachments = listOf(pRef, rRef))
            a.items.save(x, second, p, uploads = listOf(NewAttachment(rRef, receipt.copyOf()))).ok("the second save")
            a.synced()
            val secondRev = assertNotNull(s.services.db.read { c -> Items.byId(c, x) }).rev
            a.items.save(x, locker.copy(login = LoginData(username = "locker-admin", password = "pw-c"), notes = "the third save, receipt removed", attachments = listOf(pRef)), p).ok("the third save")
            a.synced()
            assertEquals(listOf(pRef.id), assertNotNull(s.services.db.read { c -> Items.byId(c, x) }).attachmentIds, "the live item names the passport only")

            // The receipt is named by a kept version only: the server's sweep keeps it.
            sweep(s)
            assertNotNull(s.services.db.read { c -> s.services.attachments.rowById(c, rRef.id) }, "the receipt is kept while a version in the history names it")

            // The shared content's version restore: read the history, open the version whole, the engine's own document
            // for the restore, a save over the live item.
            val uploadsBefore = audits(s, "attachment_upload")
            a.items.itemVersions(x, p).ok("the history")
            val whole = assertNotNull(a.items.openItemVersion(x, p, secondRev), "the second version opens")
            a.items.save(x, a.items.versionDocForRestore(x, whole), p).ok("the version restore")
            a.synced()

            val held = assertNotNull(s.services.db.read { c -> Items.byId(c, x) })
            assertEquals(listOf(pRef.id, rRef.id), held.attachmentIds, "the restored item names every file the version named")
            assertEquals(x, s.services.db.read { c -> s.services.attachments.rowById(c, rRef.id)?.itemId }, "the receipt is bound to the item")
            assertEquals(uploadsBefore, audits(s, "attachment_upload"), "no file was uploaded again")
            val doc = assertNotNull(a.items.open(x)).doc
            assertEquals(second.notes, doc.notes, "the item holds the restored version's text")
            assertEquals(second.attachments, doc.attachments, "every file ref of the version, as it was")
            for (ref in doc.attachments) assertContentEquals(expected.getValue(ref.name), a.items.downloadAttachment(ref).ok("${ref.name} after the restore"))
            assertTrue(a.items.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${a.items.notices().map { it.kind }}")

            sweep(s)
            for (ref in doc.attachments) assertContentEquals(expected.getValue(ref.name), a.items.downloadAttachment(ref).ok("${ref.name} after the next sweep"))
        } }
    }
}
