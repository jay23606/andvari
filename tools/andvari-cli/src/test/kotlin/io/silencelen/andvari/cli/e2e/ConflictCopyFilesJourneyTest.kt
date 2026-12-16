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
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A conflict over an item with files, against the real server (its own `attachmentRefReason`, its own sweep), two members
 * of a shared vault: Alice adds a file and changes the text; Bob, from the older revision, changes the password and wins.
 * The conflict copy of Alice's version lands as a new item whose files are fresh uploads bound to the copy, byte for byte
 * Alice's; Bob's item keeps its file; the mark comes off; and after the server's sweep every file of both versions is
 * still there and opens on both devices. Uses only what the engine and the server already offer.
 */
class ConflictCopyFilesJourneyTest {
    private fun <T> ItemResult<T>.ok(what: String): T = when (this) {
        is ItemResult.Ok -> value
        is ItemResult.Failed -> throw AssertionError("$what: $why")
    }

    private val passport = ByteArray(70_000) { (it * 7 + 3).toByte() }
    private val receipt = ByteArray(1_234) { (it * 31 + 17).toByte() }
    private val base = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = "base-pw"))
    private val alices = base.copy(login = LoginData(username = "alice-admin", password = "alice-pw"), notes = "changed by Alice")
    private val bobs = base.copy(login = LoginData(username = "admin", password = "bob-pw"))

    @Test fun aConflictOverAnItemWithFiles_landsTheCopyWithFilesOfItsOwn_andEveryFileOutlivesTheSweep() {
        TestServer().use { it.journey { val s = this
            Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.org")
            val ah = s.device("alice")
            Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.org", trustGate = true)
            val bh = s.device("bob")
            Steps.registerThrough(bh, s.origin, Steps.enrolLink(s), "bob@example.org", trustGate = true)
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
            val x = a.items.save(null, base.copy(attachments = listOf(pRef)), v, uploads = listOf(NewAttachment(pRef, passport.copyOf()))).ok("the item with its file").itemId
            b.synced()
            assertNotNull(b.items.item(x), "Bob holds the item")

            // Alice's version lands first: a new file and new text. Bob's, from the older revision, wins the row.
            val rRef = refOf("receipt.png", receipt)
            a.items.save(x, alices.copy(attachments = listOf(pRef, rRef)), v, uploads = listOf(NewAttachment(rRef, receipt.copyOf()))).ok("Alice's edit")
            b.items.save(x, bobs.copy(attachments = listOf(pRef)), v) // its answer is not what this test judges
            b.sync()
            b.sync()
            a.sync()

            val held = s.services.db.read { c -> Items.byId(c, x) }
            assertNotNull(held)
            assertFalse(held.conflict, "the mark is cleared once the copy landed")
            assertEquals(listOf(pRef.id), held.attachmentIds, "Bob's item names its own file, and only it")
            assertEquals("bob-pw", assertNotNull(a.items.open(x)).doc.login?.password, "Bob's version is the item")

            val others = a.items.items().filter { it.vaultId == v && it.itemId != x }
            assertEquals(1, others.size, "exactly one copy landed: ${others.map { it.doc.name }}")
            val copyId = others.single().itemId
            val copy = assertNotNull(a.items.open(copyId)).doc
            assertTrue(copy.name.startsWith("Router (conflict "), copy.name)
            assertEquals("alice-pw", copy.login?.password, "the copy keeps Alice's version")
            assertEquals("changed by Alice", copy.notes)
            assertEquals(listOf("passport-scan.pdf", "receipt.png"), copy.attachments.map { it.name }.sorted())
            val expected = mapOf("passport-scan.pdf" to passport, "receipt.png" to receipt)
            for (ref in copy.attachments) {
                assertFalse(ref.id == pRef.id || ref.id == rRef.id, "${ref.name}: a fresh id")
                val boundTo = s.services.db.read { c -> s.services.attachments.rowById(c, ref.id)?.itemId }
                assertEquals(copyId, boundTo, "${ref.name}: bound to the copy itself")
                assertContentEquals(expected.getValue(ref.name), b.items.downloadAttachment(ref).ok("${ref.name} on Bob's device"))
            }
            assertTrue(b.items.notices().none { it.kind == ItemNotice.WRITE_REJECTED }, "nothing was refused: ${b.items.notices().map { it.kind }}")

            // The server's sweep, driven past its limit on the server's own clock: the original receipt that no live item
            // names goes; every file of both versions stays and opens on both devices.
            s.services.attachments.orphanTtlMs = 60_000
            s.advance(120_000)
            s.services.attachments.sweepOrphans()
            assertNotNull(s.services.db.read { c -> s.services.attachments.rowById(c, rRef.id) }, "the original stays while an archived version names it")
            a.sync()
            b.sync()
            val bobsDoc = assertNotNull(a.items.open(x)).doc
            for ((doc, name) in listOf(copy to "the copy", bobsDoc to "Bob's item")) {
                for (ref in doc.attachments) {
                    assertContentEquals(expected.getValue(ref.name), a.items.downloadAttachment(ref).ok("$name, ${ref.name}, on Alice's device"))
                    assertContentEquals(expected.getValue(ref.name), b.items.downloadAttachment(ref).ok("$name, ${ref.name}, on Bob's device"))
                }
            }
        } }
    }
}
