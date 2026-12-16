package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.savedOutcomeLine
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.DELETED
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Mark
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.DeletedItem
import io.silencelen.andvari.core.model.DeletedItemsResponse
import io.silencelen.andvari.core.model.ItemRestoreResponse
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.ItemVersion
import io.silencelen.andvari.core.model.ItemVersionsResponse
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync engine seals above an item's archived versions where its own knowledge is not enough (an edit or a flag clear
 * over a flagged row, a restore through the server's trash route), keeps such a change waiting on the device while the
 * versions cannot be read, lists and restores the items it keeps deleted from its own trash, reads a mark that does not
 * read as the version it holds, and keeps what it holds right across a restart before the next pull. A server of the
 * test's own keeps old versions, serves them, its trash and its restore and purge routes, and grades a push as spec 03
 * section 5 says; each person's device can lose its link on its own.
 */
class SyncEngineSealsAboveArchivedTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long, name: String = "Router") = ItemDoc(type = "login", name = name, login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** A cache that says it is kept on disk, so a save with no answer is kept as queued. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** One device's link to the server. */
    class Link {
        /** Every call gets no answer. */
        var offline = false

        /** Every push gets no answer. */
        var pushDown = false

        /** The next sync after a push gets no answer, once. */
        var syncFailsAfterPush = false
        var pushedSinceSync = false
    }

    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()
        val pushed = ArrayList<Mutation>()
        val restored = ArrayList<Pair<String, ItemUpload>>()
        val purged = ArrayList<String>()

        /** The versions route gets no answer while set. */
        var versionsDown = false

        /** The versions route is refused with this code (403) while set. */
        var versionsRefused: String? = null

        /** The versions route answers with a body that does not decode while set. */
        var versionsUndecodable = false

        /** A reason to refuse a row with, per mutation; null takes it. */
        var rejectIf: ((Mutation) -> String?)? = null

        fun archive(prev: WireItem?) {
            if (prev?.blob == null) return
            versions.getOrPut(prev.itemId) { ArrayList() }.add(0, prev)
        }

        fun write(itemId: String, blob: String, conflict: Boolean = false): WireItem {
            val prev = rows[itemId]
            archive(prev)
            val r = ++rev
            val row = WireItem(itemId, vault.vaultId, r, prev?.createdAt ?: r, r, false, conflict, 1, emptyList(), blob)
            rows[itemId] = row
            return row
        }

        fun delete(itemId: String): WireItem {
            val prev = rows.getValue(itemId)
            archive(prev)
            val r = ++rev
            val row = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
            rows[itemId] = row
            return row
        }

        fun push(req: PushRequest): PushResponse {
            val results = req.mutations.map { m ->
                pushed += m
                rejectIf?.invoke(m)?.let { return@map MutationResult(m.mutationId, "rejected", reason = it) }
                val prev = rows[m.itemId]
                if (m.op == "delete") {
                    if (prev == null || prev.deleted) return@map MutationResult(m.mutationId, "applied")
                    if (m.baseItemRev < prev.rev) return@map MutationResult(m.mutationId, "conflict", prev.rev, serverItem = prev)
                    return@map MutationResult(m.mutationId, "applied", delete(m.itemId).rev)
                }
                val up = m.item!!
                val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
                archive(prev)
                val r = ++rev
                rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && prev?.deleted != true, up.formatVersion, up.attachmentIds, up.blob)
                if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
            }
            return PushResponse(rev, results)
        }

        fun sync(userId: String, since: Long): SyncResponse =
            if (since == 0L) SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            else SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())

        fun api(userId: String, link: Link): AndvariApi {
            val engine = MockEngine { req ->
                if (link.offline) throw IOException("offline")
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                val path = req.url.encodedPath
                val itemPath = Regex("/api/v1/items/([^/]+)/(versions|restore|purge)").matchEntire(path)
                when {
                    path == "/api/v1/sync" -> {
                        if (link.syncFailsAfterPush && link.pushedSinceSync) {
                            link.syncFailsAfterPush = false
                            throw IOException("no answer")
                        }
                        link.pushedSinceSync = false
                        val since = req.url.parameters["since"]?.toLong() ?: 0L
                        ok(json.encodeToString(SyncResponse.serializer(), sync(userId, since)))
                    }
                    path == "/api/v1/sync/push" -> {
                        if (link.pushDown) throw IOException("no answer")
                        link.pushedSinceSync = true
                        ok(json.encodeToString(PushResponse.serializer(), push(json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()))))
                    }
                    path == "/api/v1/items/deleted" -> {
                        val items = rows.values.filter { it.deleted }.map { DeletedItem(it.itemId, it.vaultId, it.updatedAt) }
                        ok(json.encodeToString(DeletedItemsResponse.serializer(), DeletedItemsResponse(items)))
                    }
                    itemPath != null && itemPath.groupValues[2] == "versions" -> {
                        if (versionsDown) throw IOException("no answer")
                        val refusal = versionsRefused
                        if (refusal != null) {
                            respond("""{"error":"$refusal","message":"$refusal"}""", HttpStatusCode.Forbidden, jsonHeaders)
                        } else if (versionsUndecodable) {
                            ok("<html>not the versions</html>")
                        } else {
                            val id = itemPath.groupValues[1]
                            val list = versions[id].orEmpty().map { ItemVersion(it.rev, it.blob!!, it.formatVersion, it.updatedAt) }
                            ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, list)))
                        }
                    }
                    itemPath != null && itemPath.groupValues[2] == "restore" -> {
                        val id = itemPath.groupValues[1]
                        val up = json.decodeFromString(ItemUpload.serializer(), req.body.toByteArray().decodeToString())
                        restored += id to up
                        val prev = rows.getValue(id)
                        val r = ++rev
                        rows[id] = prev.copy(rev = r, updatedAt = r, deleted = false, conflict = false, formatVersion = up.formatVersion, attachmentIds = up.attachmentIds, blob = up.blob)
                        ok(json.encodeToString(ItemRestoreResponse.serializer(), ItemRestoreResponse(r)))
                    }
                    itemPath != null && itemPath.groupValues[2] == "purge" -> {
                        val id = itemPath.groupValues[1]
                        purged += id
                        rows.remove(id)
                        ok(json.encodeToString(ItemRestoreResponse.serializer(), ItemRestoreResponse(++rev)))
                    }
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Device(val account: Account, var engine: SyncEngine, val cache: VaultCache, val link: Link) {
        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password
        fun told(): List<Told> = ItemCounterSeam.told(engine)
        fun mark(itemId: String): Mark? = ItemCounterSeam.markOf(cache, itemId)
    }

    /** The shared vault "Family" of an owner, written by three members (Bob, Alice and Dave), on one [Server]. */
    private inner class Bed {
        val owner = enroll("owner@example.com")
        val bob = enroll("bob@example.com")
        val alice = enroll("alice@example.com")
        val dave = enroll("dave@example.com")
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))

        init {
            for (m in listOf(bob, alice, dave)) {
                server.grants[m.userId] = WireGrant(v, m.userId, "writer", Envelope.sealB64(crypto, m.uvkCopyForPlatformWrap(), vk, Ad.vk(v, m.userId)), 3, null)
            }
        }

        /** [member]'s device with a cache of its own, past its first pull. */
        suspend fun device(member: Account): Device {
            val cache = DurableCache()
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            val link = Link()
            val engine = SyncEngine(server.api(member.userId, link), member, cache)
            engine.sync()
            return Device(member, engine, cache, link)
        }

        /** The app after a restart: a new engine over the device's cache, hydrated. */
        fun restart(d: Device) {
            d.engine = SyncEngine(server.api(d.account.userId, d.link), d.account, d.cache).also { it.hydrate() }
        }

        fun write(itemId: String, n: Long, k: Long, conflict: Boolean = false, name: String = "Router"): WireItem =
            server.write(itemId, sealWithCounter(crypto, vk, v, itemId, itemAt(n, name), k.toString()), conflict)

        /** The archived version of [itemId] at counter [k], written back as the live row under a new rev. */
        fun replay(itemId: String, k: Long, conflict: Boolean = false): WireItem {
            val old = server.versions[itemId].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: no version at $k")
            return server.write(itemId, old.blob!!, conflict)
        }

        fun counterOf(row: WireItem): Long? = counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!)

        fun counterOf(itemId: String, up: ItemUpload): Long? = counterIn(crypto, vk, v, itemId, up.formatVersion, up.blob)

        fun counterOf(m: Mutation): Long? = counterOf(m.itemId, m.item!!)

        fun open(row: WireItem): ItemDoc = Json { ignoreUnknownKeys = true }.decodeFromString(
            ItemDoc.serializer(), Envelope.openB64(crypto, vk, row.blob!!, Ad.item(v, row.itemId, row.formatVersion)).decodeToString(),
        )

        fun openPut(m: Mutation): ItemDoc = open(WireItem(m.itemId, v, 0, 0, 0, false, false, m.item!!.formatVersion, emptyList(), m.item!!.blob))

        fun putsOf(itemId: String): List<Mutation> = server.pushed.filter { it.itemId == itemId && it.op == "put" }

        fun copiesOf(itemId: String): List<WireItem> = server.rows.values.filter { !it.deleted && it.itemId != itemId }
    }

    @Test
    fun aFlagClearByADeviceThatNeverSawTheDisplacedVersion_goesAboveIt_andTheDeviceThatSawItTakesTheClearAndTheEdit() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val alice = bed.device(bed.alice)
        val x = bed.owner.newItemId()
        bed.write(x, 1, 1)
        bob.engine.sync()
        alice.engine.sync()
        // Alice edits version 1 while she is offline.
        alice.link.offline = true
        assertEquals(SaveOutcome.QUEUED, alice.engine.save(x, itemAt(2), bed.v))
        alice.link.offline = false
        // Bob edits up to 5.
        for (n in 2L..5L) bob.engine.save(x, itemAt(n), bed.v)
        assertEquals(Mark(5, false), bob.mark(x))
        // Alice's late edit wins as the flagged row at 2, and she makes her copy; her pull after it gets no answer.
        alice.link.syncFailsAfterPush = true
        runCatching { alice.engine.sync() }
        alice.link.syncFailsAfterPush = false
        val flagged = bed.server.rows.getValue(x)
        assertTrue(flagged.conflict, "rig: Alice's edit is the flagged row")
        assertEquals(2L, bed.counterOf(flagged))
        assertEquals(1, bed.copiesOf(x).size, "rig: Alice made her copy")

        // Dave signs in fresh, takes the flagged row and clears the flag; then he edits.
        val dave = bed.device(bed.dave)
        assertFalse(bed.server.rows.getValue(x).conflict, "Dave cleared the flag")
        assertEquals(6L, bed.counterOf(bed.putsOf(x).last()), "the clear goes above the archived version at 5")
        val daveDoc = assertNotNull(dave.engine.open(x)).doc
        dave.engine.save(x, daveDoc.copy(login = daveDoc.login?.copy(username = "dave")), bed.v)
        assertEquals(7L, bed.counterOf(bed.putsOf(x).last()))

        // Bob takes Dave's clear and edit, and is told nothing.
        bob.engine.sync()
        assertEquals("dave", bob.engine.open(x)?.doc?.login?.username, "Bob shows Dave's edit")
        assertEquals(passwordAt(2), bob.password(x), "Alice's edit is in it")
        assertTrue(bob.told().none { it.reason == OLDER }, "no older notice: ${bob.told()}")
        assertEquals(Mark(7, false), bob.mark(x))

        // Bob's next edit goes from the row Dave left, and keeps what is in it.
        val bobDoc = assertNotNull(bob.engine.open(x)).doc
        bob.engine.save(x, bobDoc.copy(notes = "bob"), bed.v)
        val row = bed.server.rows.getValue(x)
        val opened = bed.open(row)
        assertFalse(row.conflict, "an ordinary edit, no conflict")
        assertEquals("dave", opened.login?.username)
        assertEquals(passwordAt(2), opened.login?.password)
        assertEquals("bob", opened.notes)
    }

    @Test
    fun aRestoreFromTheServersTrashByADeviceThatLastSawAnOlderVersion_goesAboveTheLastVersion_andTheOtherDevicesTakeIt() = runBlocking<Unit> {
        val bed = Bed()
        val alice = bed.device(bed.alice)
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        alice.engine.sync()
        bob.engine.sync()
        alice.engine.save(x, itemAt(4), bed.v)
        alice.engine.save(x, itemAt(5), bed.v)
        alice.engine.remove(x)
        assertEquals(Mark(5, true), alice.mark(x))
        bob.engine.sync()
        assertEquals(Mark(3, true), bob.mark(x), "rig: Bob last saw 3")

        val trashRow = bob.engine.deletedItems().single { it.itemId == x }
        val doc = assertNotNull(trashRow.doc)
        bob.engine.restoreDeleted(x, trashRow.vaultId, doc)
        val (restoredId, upload) = bed.server.restored.last()
        assertEquals(x, restoredId)
        assertEquals(6L, bed.counterOf(x, upload), "the restore goes above Alice's 5")

        alice.engine.sync()
        assertEquals(passwordAt(5), alice.password(x), "Alice takes the restore")
        assertTrue(alice.told().none { it.reason == DELETED }, "and is not told it stays deleted: ${alice.told()}")
        assertEquals(Mark(6, false), alice.mark(x))
    }

    @Test
    fun anEditOverAFlaggedRowWhoseVersionsCannotBeRead_waitsOnTheDevice_andIsSealedAboveThemOnceTheyRead() = runBlocking<Unit> {
        val bed = Bed()
        val x = bed.owner.newItemId()
        for (k in 1L..5L) bed.write(x, k, k)
        val flagged = bed.write(x, 2, 2, conflict = true)
        // Its copy is on the server already: a device that takes the flagged row only clears the flag.
        bed.write(ConflictCopy.id(crypto, x, flagged.rev), 5, 1, name = "Router (conflict)")
        bed.server.versionsDown = true
        val carl = bed.device(bed.dave)
        assertTrue(bed.putsOf(x).isEmpty(), "the clear waits: nothing of x was sent")
        assertTrue(bed.server.rows.getValue(x).conflict)

        val edited = assertNotNull(carl.engine.open(x)).doc.copy(notes = "carl's change")
        assertEquals(SaveOutcome.QUEUED, carl.engine.save(x, edited, bed.v), "the change is kept on the device, as an offline save is")
        assertTrue(x in carl.engine.pendingSyncItemIds(), "it waits in the queue")
        assertEquals("carl's change", carl.engine.item(x)?.doc?.notes, "and is shown")
        assertTrue(bed.putsOf(x).isEmpty(), "nothing of x was sent")

        carl.engine.sync()
        assertEquals(1, carl.cache.pending().count { it.itemId == x }, "still one change of x waits, and no clear was added to it")
        assertTrue(bed.putsOf(x).isEmpty(), "still nothing of x sent")
        assertEquals("carl's change", carl.engine.item(x)?.doc?.notes)

        bed.server.versionsDown = false
        carl.engine.sync()
        val put = bed.putsOf(x).single()
        assertEquals(6L, bed.counterOf(put), "sealed above the archived version at 5")
        assertEquals("carl's change", bed.openPut(put).notes, "the person's change is what went")
        assertFalse(bed.server.rows.getValue(x).conflict)
        assertTrue(x !in carl.engine.pendingSyncItemIds())
    }

    @Test
    fun anEditOverAFlaggedRowWhoseVersionsReadIsRefused_isKeptOnTheDevice_andSaysWhy_neverTheOfflineLine() = runBlocking<Unit> {
        val bed = Bed()
        val x = bed.owner.newItemId()
        for (k in 1L..5L) bed.write(x, k, k)
        val flagged = bed.write(x, 2, 2, conflict = true)
        bed.write(ConflictCopy.id(crypto, x, flagged.rev), 5, 1, name = "Router (conflict)")
        bed.server.versionsRefused = "no_grant"
        val carl = bed.device(bed.dave)
        val edited = assertNotNull(carl.engine.open(x)).doc.copy(notes = "carl's change")
        val outcome = carl.engine.save(x, edited, bed.v)
        assertEquals(SaveOutcome.KEPT_VERSIONS_REFUSED, outcome, "kept on the device, not answered as failed")
        assertEquals(CopyKey.SAVE_KEPT_VERSIONS_REFUSED.english, savedOutcomeLine(outcome), "the line says the server did not let it read the earlier versions")
        assertFalse(savedOutcomeLine(outcome) == HouseholdCopy.SAVE_OFFLINE, "never the offline line")
        assertTrue(x in carl.engine.pendingSyncItemIds(), "it waits in the queue")
        assertTrue(bed.putsOf(x).isEmpty(), "nothing of x was sent")

        bed.server.versionsRefused = null
        carl.engine.sync()
        assertEquals(6L, bed.counterOf(bed.putsOf(x).single()), "sealed above the archived version at 5 once they read")
    }

    @Test
    fun aRestoreFromTheServersTrashWhoseVersionsCannotBeRead_sendsNothing_andTheItemStaysInTheTrash() = runBlocking<Unit> {
        val bed = Bed()
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bed.write(x, 5, 5)
        bed.server.delete(x)
        val bob = bed.device(bed.bob)
        val trashRow = bob.engine.deletedItems().single { it.itemId == x }
        val doc = assertNotNull(trashRow.doc)
        bed.server.versionsDown = true
        assertFailsWith<IOException> { bob.engine.restoreDeleted(x, trashRow.vaultId, doc) }
        bed.server.versionsDown = false
        bed.server.versionsRefused = "no_grant"
        assertEquals(403, assertFailsWith<ApiException> { bob.engine.restoreDeleted(x, trashRow.vaultId, doc) }.status)
        assertTrue(bed.server.restored.isEmpty(), "nothing was sent")
        assertTrue(bob.engine.deletedItems().any { it.itemId == x }, "the item stays in the trash")

        bed.server.versionsRefused = null
        bob.engine.restoreDeleted(x, trashRow.vaultId, doc)
        assertEquals(6L, bed.counterOf(x, bed.server.restored.single().second), "sealed above the archived version at 5 once they read")
    }

    @Test
    fun aVersionsAnswerThatDoesNotDecode_keepsOnlyThatItemsPutWaiting_andAnotherItemsQueuedPutGoesInTheSameSync() = runBlocking<Unit> {
        val bed = Bed()
        val x = bed.owner.newItemId()
        val y = bed.owner.newItemId()
        for (k in 1L..5L) bed.write(x, k, k)
        val flagged = bed.write(x, 2, 2, conflict = true)
        bed.write(ConflictCopy.id(crypto, x, flagged.rev), 5, 1, name = "Router (conflict)")
        bed.write(y, 1, 1, name = "Shed")
        bed.server.versionsUndecodable = true
        val carl = bed.device(bed.dave)
        assertTrue(bed.putsOf(x).isEmpty(), "the clear waits: nothing of x was sent")
        assertTrue(bed.server.rows.getValue(x).conflict)

        // An edit of x over the flagged row, and an edit of another item, are queued while the push gets no answer.
        carl.link.pushDown = true
        val router = assertNotNull(carl.engine.open(x)).doc.copy(notes = "carl's change of x")
        assertEquals(SaveOutcome.QUEUED, carl.engine.save(x, router, bed.v))
        val shed = assertNotNull(carl.engine.open(y)).doc.copy(notes = "carl's change")
        assertEquals(SaveOutcome.QUEUED, carl.engine.save(y, shed, bed.v))
        carl.link.pushDown = false
        assertTrue(bed.putsOf(y).isEmpty(), "rig: the edit of y waits in the queue")

        carl.engine.sync()
        assertTrue(bed.putsOf(x).isEmpty(), "the put of x waits: nothing of x was sent")
        assertTrue(x in carl.engine.pendingSyncItemIds(), "it is kept in the queue")
        assertEquals("carl's change", bed.openPut(bed.putsOf(y).single()).notes, "the queued put of y went in the same sync")
        assertTrue(y !in carl.engine.pendingSyncItemIds())

        bed.server.versionsUndecodable = false
        carl.engine.sync()
        assertEquals(6L, bed.counterOf(bed.putsOf(x).single()), "once the versions read, the put of x goes above the archived version at 5")
        assertFalse(bed.server.rows.getValue(x).conflict)
    }

    @Test
    fun aRestoreFromTheServersTrash_readsTheVersionsAtTheRestore_soAVersionArchivedAfterTheTrashReadCounts() = runBlocking<Unit> {
        val bed = Bed()
        val alice = bed.device(bed.alice)
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bed.write(x, 5, 5)
        bed.server.delete(x)
        alice.engine.sync()
        bob.engine.sync()
        // Bob reads his trash while the newest archived version is the one at 5.
        val bobRow = bob.engine.deletedItems().single { it.itemId == x }
        val doc = assertNotNull(bobRow.doc)

        // Alice restores it, edits it and deletes it again: a version at 7 is archived after Bob's read.
        val aliceRow = alice.engine.deletedItems().single { it.itemId == x }
        alice.engine.restoreDeleted(x, aliceRow.vaultId, assertNotNull(aliceRow.doc))
        assertEquals(6L, bed.counterOf(x, bed.server.restored.last().second), "rig: Alice's restore goes at 6")
        alice.engine.save(x, assertNotNull(alice.engine.open(x)).doc.copy(notes = "alice"), bed.v)
        assertEquals(7L, bed.counterOf(bed.putsOf(x).last()), "rig: Alice's edit goes at 7")
        alice.engine.remove(x)

        bob.engine.restoreDeleted(x, bobRow.vaultId, doc)
        assertEquals(8L, bed.counterOf(x, bed.server.restored.last().second), "the restore goes above the version at 7 archived after Bob's trash read")
    }

    @Test
    fun anItemKeptDeleted_isInThisDevicesTrash_aRestoreSealsAboveTheMarkAndAnotherDeviceTakesIt_andDeleteForeverDropsItHere() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val alice = bed.device(bed.alice)
        val x = bed.owner.newItemId()
        val y = bed.owner.newItemId()
        for (id in listOf(x, y)) {
            bed.write(id, 3, 3)
            bob.engine.sync()
            alice.engine.sync()
            bed.write(id, 5, 5)
            bob.engine.sync()
            alice.engine.sync()
            bed.server.delete(id)
            bob.engine.sync()
            alice.engine.sync()
            bed.replay(id, 3)
        }
        bob.engine.sync()
        alice.engine.sync()
        assertNull(bob.engine.open(x), "rig: the revival is kept deleted")
        assertEquals(Mark(5, true), bob.mark(x))
        assertNotNull(bob.cache.itemKeptDeleted(x))

        val trash = bob.engine.deletedItems()
        assertEquals(setOf(x, y), trash.map { it.itemId }.toSet(), "both are in this device's trash")
        val xRow = trash.single { it.itemId == x }
        assertEquals(passwordAt(3), xRow.doc?.login?.password, "opened from the row kept deleted")

        bob.engine.restoreDeleted(x, xRow.vaultId, assertNotNull(xRow.doc))
        assertTrue(bed.server.restored.isEmpty(), "never the server's trash route")
        val put = bed.putsOf(x).single()
        assertEquals(6L, bed.counterOf(put), "an ordinary edit one above the mark")
        assertEquals(passwordAt(3), bob.password(x), "the item is back here")
        assertEquals(Mark(6, false), bob.mark(x))
        alice.engine.sync()
        assertEquals(passwordAt(3), alice.password(x), "another device takes it")

        bob.engine.purgeDeleted(y)
        assertTrue(bed.server.purged.isEmpty(), "no purge is sent: the server holds a live row")
        assertNull(bob.cache.itemKeptDeleted(y))
        assertTrue(bob.engine.deletedItems().none { it.itemId == y }, "the entry left this device's trash")
        assertEquals(Mark(5, true), bob.mark(y), "the item still stands deleted here")
    }

    @Test
    fun anEditTakenBeforeARestartWithNoPull_isShownWithNothingSaid_andAnOlderVersionServedAfterIsKeptOffAndSaid() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bob.engine.sync()
        bob.link.syncFailsAfterPush = true
        bob.engine.save(x, itemAt(4), bed.v)
        bob.link.syncFailsAfterPush = false
        bed.restart(bob)
        assertEquals(passwordAt(4), bob.password(x))
        assertTrue(bob.told().isEmpty(), "nothing is said: ${bob.told()}")
        assertTrue(bob.engine.setAsideItems().isEmpty(), "nothing is set aside")

        bed.replay(x, 3)
        bob.engine.sync()
        assertEquals(passwordAt(4), bob.password(x), "the newer version is kept")
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), bob.told())
    }

    @Test
    fun aCopyWaitingBeforeARestartAndTakenAfterIt_isSaidOnce() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bob.engine.sync()
        bed.write(x, 5, 5)
        bob.engine.sync()
        bed.replay(x, 3, conflict = true)
        // The pull takes the flagged row; the copy's put gets no answer.
        bob.link.pushDown = true
        runCatching { bob.engine.sync() }
        bob.link.pushDown = false
        assertTrue(bob.cache.clientStates("sync.ccjob.").isNotEmpty(), "rig: the copy waits as its job")

        bed.restart(bob)
        bob.engine.sync()
        assertEquals(1, bob.told().count { it.reason == OLDER_WON }, "said once the copy is taken: ${bob.told()}")
        assertEquals(passwordAt(5), bed.open(bed.copiesOf(x).single()).login?.password)
        bob.engine.sync()
        assertEquals(1, bob.told().count { it.reason == OLDER_WON }, "said once: ${bob.told()}")
    }

    @Test
    fun aCopyTheServerRefused_waits_andIsPutAgainAfterARestart() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bob.engine.sync()
        bed.write(x, 5, 5)
        bob.engine.sync()
        bed.replay(x, 3, conflict = true)
        // The server refuses every put of another item than x: the copy.
        bed.server.rejectIf = { m -> if (m.itemId != x && m.op == "put") "item_attachment_quota" else null }
        bob.engine.sync()
        val copiesSent = bed.server.pushed.count { it.itemId != x && it.op == "put" }
        assertEquals(1, copiesSent, "rig: the copy was put once and refused")

        bed.restart(bob)
        bob.engine.sync()
        assertEquals(copiesSent + 1, bed.server.pushed.count { it.itemId != x && it.op == "put" }, "put again at the first drain after the restart: it waits, never dropped")
        assertNotNull(bob.cache.itemCopySource(x), "the newer version is still held on the device")
        assertTrue(bob.told().none { it.reason == OLDER_WON })
        assertTrue(bed.putsOf(x).isEmpty(), "and the flag is not cleared while the copy is owed")
    }

    @Test
    fun anUnreadableMarkWithAVersionHeld_isReadAsItsCounter_keepsItBelowAndAppliesAbove_andIsNeverWrittenOver() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        bob.engine.sync()
        bed.write(x, 5, 5)
        bob.engine.sync()
        bob.cache.setItemMark(x, "+5")
        bed.replay(x, 3)
        bob.engine.sync()
        assertEquals(passwordAt(5), bob.password(x), "a version below the held one is kept off")
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), bob.told())
        assertEquals("+5", bob.cache.itemMark(x), "the value is left as it is")

        bed.write(x, 6, 6)
        bob.engine.sync()
        assertEquals(passwordAt(6), bob.password(x), "a version above the held one applies")
        assertEquals("+5", bob.cache.itemMark(x), "never written over while it does not read")
    }

    @Test
    fun anUnreadableMarkWithNothingHeld_setsTheRowAside_andSaysIt() = runBlocking<Unit> {
        val bed = Bed()
        val bob = bed.device(bed.bob)
        val y = bed.owner.newItemId()
        bob.cache.setItemMark(y, "5:x")
        bed.write(y, 7, 7)
        bob.engine.sync()
        assertNull(bob.password(y), "never taken as first seen")
        assertEquals(listOf(y), bob.engine.setAsideItems().map { it.itemId }, "set aside")
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), bob.told(), "and said, as a row set aside is")
        assertEquals("5:x", bob.cache.itemMark(y))
    }
}
