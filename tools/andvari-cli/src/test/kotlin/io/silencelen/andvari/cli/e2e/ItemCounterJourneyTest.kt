package io.silencelen.andvari.cli.e2e

import io.silencelen.andvari.cli.AccountSession
import io.silencelen.andvari.cli.Host
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.DELETED
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.K
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.OLDER
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.Told
import io.silencelen.andvari.cli.e2e.ItemCounterCliSeam.told
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemCodec
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.Written
import io.silencelen.andvari.core.client.log.LogAction
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.server.Items
import io.silencelen.andvari.server.exec
import io.silencelen.andvari.server.nextRev
import io.silencelen.andvari.server.queryAll
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The per-item counter against the real server, with no proxy and no added rig: the server's own database plays what a
 * server that keeps old versions can do with them (spec 02 §7), as a host taken over would. It writes an archived
 * version of an item back as the live row under a new rev, or brings a deleted item back with its last version. Bob's
 * device (a durable cache, as a phone has) held a newer version: it keeps it, says so, and its next edit replaces the
 * row written back. A restore from the trash or from the history is sealed above the item's highest counter and is taken
 * with no notice. Two devices that edit the same version seal the same counter: a conflict with one copy, never a
 * replay notice.
 *
 * Counters are read in the test: each stored blob is opened under the vault's key and its top-level key `itemV` read by
 * the rule the counter follows (a whole JSON number from 0 to 2^53-1; anything else 0; no key: none). Nothing here asks
 * the code under test to seal or open a row.
 */
class ItemCounterJourneyTest {
    private fun <T> ItemResult<T>.ok(what: String): T = when (this) {
        is ItemResult.Ok -> value
        is ItemResult.Failed -> throw AssertionError("$what: $why")
    }

    /** The password of the version written at counter [n]. */
    private fun passwordAt(n: Long) = "password at $n"

    /** The login as Alice writes it at counter [n]: its password names the version. */
    private fun version(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    /** One blob the server stores for an item: a kept version, or the live row. */
    private class Stored(val rev: Long, val formatVersion: Int, val blob: String)

    /**
     * Alice (a device that keeps its copy in memory) and Bob (a device with a durable cache) share "Family", Bob as a
     * writer. Alice wrote the login [x] three times (a new item, then two edits); Bob holds the third version.
     */
    private class Family(val s: TestServer, val ah: Host, val a: AccountSession, val bh: Host, var b: AccountSession, val v: String, val x: String)

    private suspend fun TestServer.family(): Family {
        val s = this
        Steps.registerThrough(s.device("operator"), s.origin, s.setupLink, "op@example.com")
        val ah = s.device("alice")
        Steps.registerThrough(ah, s.origin, Steps.enrolLink(s), "alice@example.com", trustGate = true)
        val bh = s.switchedDevice("bob phone")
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
        val x = a.items.save(null, version(1), v).ok("Alice's new login").itemId
        for (n in 2L..3L) a.items.save(x, version(n), v).ok("Alice's edit to $n")
        b.synced()
        assertEquals(passwordAt(3), b.items.open(x)?.doc?.login?.password, "rig: Bob holds the version at 3")
        return Family(s, ah, a, bh, b, v, x)
    }

    /** The document [blob] of [itemId] holds, opened in the test under the vault's key (as Alice's session holds it). */
    private fun Family.plain(itemId: String, formatVersion: Int, blob: String): JsonObject {
        val bytes = assertNotNull(a.vaultKeys.withKey(v) { k -> Envelope.openB64(ah.crypto, k, blob, Ad.item(v, itemId, formatVersion)) }, "the vault's key")
        try {
            return Json.parseToJsonElement(bytes.decodeToString()).jsonObject
        } finally {
            bytes.fill(0)
        }
    }

    /** The counter [doc] carries by the counter's rule; null when it has no counter key at all. */
    private fun counterIn(doc: JsonObject): Long? {
        if (!doc.containsKey(K)) return null
        val p = doc[K] as? JsonPrimitive ?: return 0L
        return if (p.isString) 0L else ItemCodec.parseMetaV(p.content)
    }

    private fun passwordIn(doc: JsonObject): String? = (doc["login"] as? JsonObject)?.get("password")?.jsonPrimitive?.content

    /** The server's live row of [itemId], as its own database holds it. */
    private fun Family.live(itemId: String) = s.services.db.read { c -> Items.byId(c, itemId) }

    /** The live row's document, opened in the test. */
    private fun Family.liveDoc(itemId: String): JsonObject {
        val row = assertNotNull(live(itemId), "the server holds $itemId")
        return plain(itemId, row.formatVersion, assertNotNull(row.blob, "$itemId is live on the server"))
    }

    /** The versions the server keeps of [itemId], oldest first. */
    private fun Family.history(itemId: String): List<Stored> = s.services.db.read { c ->
        c.queryAll("SELECT rev, formatVersion, blob FROM item_versions WHERE itemId=? ORDER BY rev", itemId) { Stored(it.getLong(1), it.getInt(2), it.getString(3)) }
    }

    /** The ids of the live items the server holds in the vault. */
    private fun Family.liveItems(): List<String> = s.services.db.read { c ->
        c.queryAll("SELECT itemId FROM items WHERE vaultId=? AND deleted=0 ORDER BY itemId", v) { it.getString(1) }
    }

    /**
     * The counter of the first blob the server stored for [itemId] that holds [password]: a kept version or the live row,
     * in the order of their revs.
     */
    private fun Family.firstSealOf(itemId: String, password: String): Long? {
        val row = assertNotNull(live(itemId))
        val all = history(itemId) + listOfNotNull(row.blob?.let { Stored(row.rev, row.formatVersion, it) })
        val first = assertNotNull(all.sortedBy { it.rev }.firstOrNull { passwordIn(plain(itemId, it.formatVersion, it.blob)) == password }, "a blob with $password")
        return counterIn(plain(itemId, first.formatVersion, first.blob))
    }

    /**
     * What a server that keeps old versions can do with them, in one transaction of its own database: the newest kept
     * version of [itemId] that holds [password] is written back as the live row under a new rev, not deleted and not
     * marked. A live row is kept as a version first, as a put keeps it. Answers the new rev.
     */
    private fun Family.writeBack(itemId: String, password: String): Long {
        val old = assertNotNull(history(itemId).lastOrNull { passwordIn(plain(itemId, it.formatVersion, it.blob)) == password }, "a kept version with $password")
        val now = s.now()
        return s.services.db.tx { c ->
            val row = assertNotNull(Items.byId(c, itemId))
            if (!row.deleted) Items.archive(c, row, now)
            val rev = nextRev(c, "item", itemId, row.vaultId, now)
            c.exec(
                "UPDATE items SET rev=?, updatedAt=?, deleted=0, conflict=0, formatVersion=?, attachmentIds='[]', blob=?, blobSize=? WHERE itemId=?",
                rev, now, old.formatVersion, old.blob, old.blob.length.toLong(), itemId,
            )
            rev
        }
    }

    /** The server stops: [itemId] is deleted on it again, as its own delete leaves a row (under a new rev). */
    private fun Family.deletedAgainOnTheServer(itemId: String): Long {
        val now = s.now()
        return s.services.db.tx { c ->
            val row = assertNotNull(Items.byId(c, itemId))
            val rev = nextRev(c, "item", itemId, row.vaultId, now)
            c.exec("UPDATE items SET rev=?, updatedAt=?, deleted=1, conflict=0, blob=NULL, blobSize=0, attachmentIds='[]' WHERE itemId=?", rev, now, itemId)
            rev
        }
    }

    @Test fun control_aVersionWrittenBackOnTheServer_reachesTheDeviceUnderItsNewRev() {
        TestServer().use { it.journey { val f = family()
            val rev = f.writeBack(f.x, passwordAt(1))
            assertEquals(passwordAt(1), passwordIn(f.liveDoc(f.x)), "the server holds the version at 1 as the item")
            f.b.synced()
            assertEquals(rev, f.b.items.envelopes().single { it.itemId == f.x }.rev, "the row written back reached Bob's device under its new rev")
        } }
    }

    @Test fun anOlderVersionWrittenBackOnTheServer_isNotTakenByADeviceThatHeldANewerOne_whichSaysSo_andItsNextEditReplacesIt() {
        TestServer().use { it.journey { val f = family()
            assertEquals(listOf<Long?>(1L, 2L), f.history(f.x).map { counterIn(f.plain(f.x, it.formatVersion, it.blob)) }, "the kept versions: sealed at 1, then 2")
            assertEquals(3L, counterIn(f.liveDoc(f.x)), "the live row: sealed at 3")

            val rev = f.writeBack(f.x, passwordAt(1))
            f.b.synced()
            assertEquals(rev, f.b.items.envelopes().single { it.itemId == f.x }.rev, "the row written back reached Bob's device under its new rev")
            assertEquals(passwordAt(3), f.b.items.open(f.x)?.doc?.login?.password, "Bob's device keeps the newer version")
            assertTrue(
                f.b.items.items().none { it.vaultId == f.v && f.b.items.open(it.itemId)?.doc?.login?.password == passwordAt(1) },
                "the older version is shown nowhere",
            )
            assertEquals(listOf(Told(f.v, OLDER, 1, "Router")), told(f.b.items), "Bob is told once, for the vault, naming the item")
            assertTrue(f.b.items(f.v).none { K in it.doc }, "what the tool prints for an item carries no counter")

            // The app restarts on the same cache: the newer version again, and the same row is not said twice.
            f.b.items.close()
            f.b = AccountSession(f.bh, f.b.held)
            f.b.synced()
            assertEquals(passwordAt(3), f.b.items.open(f.x)?.doc?.login?.password, "after a restart the newer version is still kept")
            assertTrue(told(f.b.items).isEmpty(), "nothing is said again for a row already said")

            // Bob's next edit is made over the version his device holds and replaces the row written back: no conflict.
            val shown = assertNotNull(f.b.items.open(f.x)).doc
            assertEquals(Written.APPLIED, f.b.items.save(f.x, shown.copy(notes = "edited by Bob"), f.v).ok("Bob's edit").outcome, "applied, not a conflict")
            assertFalse(assertNotNull(f.live(f.x)).conflict, "the server's row carries no conflict mark")
            val doc = f.liveDoc(f.x)
            assertEquals(passwordAt(3), passwordIn(doc), "the server holds the newer version again")
            assertEquals("edited by Bob", doc["notes"]?.jsonPrimitive?.content)
            assertEquals(4L, counterIn(doc), "sealed one above the version it was made over")
            assertEquals(listOf(f.x), f.liveItems(), "no conflict copy was made")
            f.a.synced()
            assertEquals("edited by Bob", f.a.items.open(f.x)?.doc?.notes, "Alice takes Bob's edit")
            assertTrue(told(f.a.items).isEmpty())
        } }
    }

    @Test fun aDeletedItemWrittenBackLive_staysDeletedOnADeviceThatSawItDeleted_whichSaysSo_andARestoreFromTheTrashBringsItBack() {
        TestServer().use { it.journey { val f = family()
            assertEquals(Written.APPLIED, f.a.items.remove(f.x).ok("Alice deletes the login"))
            f.b.synced()
            assertNull(f.b.items.item(f.x), "rig: the deletion reached Bob's device")

            // The deleted item's last version, live again under a new rev.
            f.writeBack(f.x, passwordAt(3))
            f.b.synced()
            assertNull(f.b.items.item(f.x), "the item stays deleted on Bob's device")
            assertTrue(f.b.items.items().none { it.itemId == f.x }, "it is not listed")
            assertNull(f.b.items.open(f.x), "it is not opened, so it is not filled")
            assertEquals(listOf(Told(f.v, DELETED, 1, "Router")), told(f.b.items), "Bob is told, naming the item")

            // The server stops: the deletion stands there again. Alice restores the login from her trash.
            f.deletedAgainOnTheServer(f.x)
            f.b.synced()
            f.a.synced()
            val trashed = f.a.items.deletedItems().ok("Alice's trash").single { it.itemId == f.x }
            f.a.items.restoreDeleted(f.x, f.v, assertNotNull(trashed.doc, "the trash names the login")).ok("Alice's restore")
            assertEquals(4L, counterIn(f.liveDoc(f.x)), "a restore is sealed one above the item's highest counter, never at an old one")
            f.b.synced()
            assertEquals(passwordAt(3), f.b.items.open(f.x)?.doc?.login?.password, "Bob's device takes the restore")
            assertEquals(listOf(Told(f.v, DELETED, 1, "Router")), told(f.b.items), "nothing more is said")
        } }
    }

    @Test fun aVersionRestoredFromTheHistory_isSealedAboveTheItemsHighestCounter_andIsTakenWithNoNotice() {
        TestServer().use { it.journey { val f = family()
            val revs = f.a.items.itemVersions(f.x, f.v).ok("Alice reads the history").map { it.rev }
            val first = revs.single { f.a.items.openItemVersion(f.x, f.v, it)?.login?.password == passwordAt(1) }
            val whole = assertNotNull(f.a.items.openItemVersion(f.x, f.v, first))
            assertFalse(K in whole.extras, "the version handed to a restore carries no counter")
            f.a.items.save(f.x, f.a.items.versionDocForRestore(f.x, whole), f.v).ok("Alice restores the version at 1")
            val doc = f.liveDoc(f.x)
            assertEquals(passwordAt(1), passwordIn(doc), "the server holds the restored version")
            assertEquals(4L, counterIn(doc), "one above the item's highest counter, never the restored version's own 1")
            f.b.synced()
            assertEquals(passwordAt(1), f.b.items.open(f.x)?.doc?.login?.password, "Bob's device takes the restore")
            assertTrue(told(f.b.items).isEmpty(), "a restore is a newer version: nothing is said")
        } }
    }

    @Test fun twoDevicesEditingTheSameVersion_sealTheSameCounter_aConflictWithOneCopy_neverAReplayNotice() {
        TestServer().use { it.journey { val f = family()
            val alices = version(3).copy(login = LoginData(username = "admin", password = "Alice's password"))
            val bobs = version(3).copy(login = LoginData(username = "admin", password = "Bob's password"))
            f.a.items.save(f.x, alices, f.v).ok("Alice's edit")
            f.b.items.save(f.x, bobs, f.v) // made over the version at 3, which Alice's edit replaced: its answer is not judged here
            f.b.sync()
            f.b.sync()
            f.a.sync()

            assertEquals(4L, f.firstSealOf(f.x, "Alice's password"), "Alice's edit: one above the version at 3")
            assertEquals(4L, f.firstSealOf(f.x, "Bob's password"), "Bob's edit: one above the same version, the same number")
            assertFalse(assertNotNull(f.live(f.x)).conflict, "the conflict mark was cleared")
            val doc = f.liveDoc(f.x)
            assertEquals("Bob's password", passwordIn(doc), "the later write is the item")
            assertEquals(5L, counterIn(doc), "the write that cleared the mark is an ordinary seal: one above the pair")
            val copies = f.liveItems() - f.x
            assertEquals(1, copies.size, "exactly one conflict copy: $copies")
            val copy = f.liveDoc(copies.single())
            assertEquals("Alice's password", passwordIn(copy), "the copy holds the version the later write displaced")
            assertTrue(copy["name"]?.jsonPrimitive?.content.orEmpty().startsWith("Router (conflict "), "${copy["name"]}")
            assertEquals(1L, counterIn(copy), "a copy's counter belongs to its own id: it starts at 1")
            for ((who, session) in listOf("Alice" to f.a, "Bob" to f.b)) {
                assertEquals("Bob's password", session.items.open(f.x)?.doc?.login?.password, "$who's device shows the later write")
                assertEquals("Alice's password", session.items.open(copies.single())?.doc?.login?.password, "$who's device shows the copy")
                assertTrue(told(session.items).isEmpty(), "$who: an equal counter is a conflict, never a replay: ${told(session.items)}")
            }
        } }
    }
}
