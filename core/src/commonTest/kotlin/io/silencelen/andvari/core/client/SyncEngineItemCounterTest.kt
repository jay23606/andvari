package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.DELETED
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Mark
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The per-item counter on [SyncEngine], the engine the iPhone app and the AutoFill vault run on, against a server of its
 * own that keeps old versions as the real server does (the last 10 of each item, and the last of a deleted one) and
 * grades a push as spec 03 §5 says (a put whose base is below the stored row's rev is kept and flagged, and the row it
 * displaced is handed back; a put over a deletion brings the item back unflagged). The server can also do what the
 * counter guards against: write an archived blob back as the live row under a new rev, a deleted item included, and
 * answer `410` whenever it likes.
 *
 * The same rules as on the item engine: every push seal writes the counter one above the highest this device knows; a
 * version below the mark is kept off the screen and off the AutoFill vault, a deleted item stays deleted, the held rows
 * are read before a resync clears them, and the person is told through the engine's own notices, which the vault screen
 * lists, never only through a log line.
 */
class SyncEngineItemCounterTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long, name: String = "Router") = ItemDoc(type = "login", name = name, login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** A server that keeps old versions; see the class comment. Each device dials it as its own account ([api]). */
    private class CounterServer(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        class Archived(val rev: Long, val blob: String, val formatVersion: Int)

        /** Each item's archived versions, newest first, at most [VERSIONS_KEPT]. */
        val versions = HashMap<String, MutableList<Archived>>()

        /** Each account's own grant of the vault. */
        val grants = HashMap<String, WireGrant>()

        /** Every mutation a push carried, in order. */
        val pushed = ArrayList<Mutation>()

        /** The `since` of every sync asked for, in order. */
        val sinces = ArrayList<Long>()

        /** The next sync from a cursor answers `410`, once. */
        var goneNextSync = false

        fun archive(prev: WireItem?) {
            val blob = prev?.blob ?: return
            val list = versions.getOrPut(prev.itemId) { ArrayList() }
            list.add(0, Archived(prev.rev, blob, prev.formatVersion))
            while (list.size > VERSIONS_KEPT) list.removeAt(list.size - 1)
        }

        /** [blob] as the live row of [itemId] at a new rev, the row before it archived. */
        fun write(itemId: String, blob: String, formatVersion: Int = 1, conflict: Boolean = false): WireItem {
            val prev = rows[itemId]
            archive(prev)
            val r = ++rev
            val row = WireItem(itemId, vault.vaultId, r, prev?.createdAt ?: r, r, false, conflict, formatVersion, emptyList(), blob)
            rows[itemId] = row
            return row
        }

        /** [itemId] deleted by a co-writer: its last blob archived, a tombstone at a new rev. */
        fun tombstone(itemId: String): WireItem {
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
                val prev = rows[m.itemId]
                if (m.op == "put") {
                    val up = m.item!!
                    val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
                    archive(prev)
                    val r = ++rev
                    val flagged = conflict && prev?.deleted != true
                    rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, flagged, up.formatVersion, up.attachmentIds, up.blob)
                    if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
                } else if (prev == null || prev.deleted) {
                    MutationResult(m.mutationId, "applied")
                } else if (m.baseItemRev < prev.rev) {
                    MutationResult(m.mutationId, "conflict", prev.rev, serverItem = prev) // an edit beats a delete
                } else {
                    archive(prev)
                    val r = ++rev
                    rows[m.itemId] = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
                    MutationResult(m.mutationId, "applied", r)
                }
            }
            return PushResponse(rev, results)
        }

        fun sync(userId: String, since: Long): SyncResponse =
            if (since == 0L) {
                SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            } else {
                SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())
            }

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { req ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                when (req.url.encodedPath) {
                    "/api/v1/sync" -> {
                        val since = req.url.parameters["since"]?.toLong() ?: 0L
                        sinces += since
                        if (goneNextSync && since > 0L) {
                            goneNextSync = false
                            respond("""{"error":"resync_required","message":"resync_required"}""", HttpStatusCode.Gone, jsonHeaders)
                        } else {
                            respond(json.encodeToString(SyncResponse.serializer(), sync(userId, since)), HttpStatusCode.OK, jsonHeaders)
                        }
                    }
                    "/api/v1/sync/push" ->
                        respond(json.encodeToString(PushResponse.serializer(), push(json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()))), HttpStatusCode.OK, jsonHeaders)
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }

        companion object {
            /** The server keeps the last 10 versions of an item. */
            const val VERSIONS_KEPT = 10
        }
    }

    /** A client that cannot reach any server: what the AutoFill vault dials. */
    private fun offlineApi(): AndvariApi {
        val engine = MockEngine { _ ->
            respond("""{"error":"offline","message":"offline"}""", HttpStatusCode.ServiceUnavailable, headersOf(HttpHeaders.ContentType, "application/json"))
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
    }

    private class Device(val account: Account, val engine: SyncEngine, val cache: InMemoryVaultCache) {
        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password
        fun told(): List<Told> = ItemCounterSeam.told(engine)
        fun mark(itemId: String): Mark? = ItemCounterSeam.markOf(cache, itemId)
    }

    /** The shared vault "Family" of an owner, written by [memberCount] members on one [CounterServer]. */
    private inner class Bed(memberCount: Int = 1) {
        val owner = enroll("owner@example.com")
        val members = (1..memberCount).map { enroll("member$it@example.com") }
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = CounterServer(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

        /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))

        init {
            // Each member's row carries its own self-wrap of the same vault key, sealed under that member's key.
            for (m in members) server.grants[m.userId] = WireGrant(v, m.userId, "writer", Envelope.sealB64(crypto, m.uvkCopyForPlatformWrap(), vk, Ad.vk(v, m.userId)), 3, null)
        }

        suspend fun device(member: Account = members.first()): Device {
            val cache = InMemoryVaultCache()
            // A member from before: this device persisted that the vault came to it as a member.
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            val engine = SyncEngine(server.api(member.userId), member, cache)
            engine.sync()
            return Device(member, engine, cache)
        }

        /** A co-writer's version [n] of [itemId] at counter [k] (null: no counter), sealed in the test. */
        fun write(itemId: String, n: Long, k: Long?): WireItem = server.write(itemId, sealWithCounter(crypto, vk, v, itemId, itemAt(n), k?.toString()))

        /** The archived version of [itemId] at counter [k], written back as the live row under a new rev. */
        fun replay(itemId: String, k: Long): WireItem {
            val old = server.versions[itemId].orEmpty().firstOrNull { counterIn(crypto, vk, v, itemId, it.formatVersion, it.blob) == k }
                ?: throw AssertionError("rig: the server keeps no version of $itemId at counter $k")
            return server.write(itemId, old.blob, old.formatVersion)
        }

        fun counterOf(row: WireItem): Long? = counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!)

        fun counterOf(m: Mutation): Long? = counterIn(crypto, vk, v, m.itemId, m.item!!.formatVersion, m.item!!.blob)

        fun putsOf(itemId: String): List<Mutation> = server.pushed.filter { it.itemId == itemId && it.op == "put" }

        fun copiesOf(itemId: String): List<WireItem> = server.rows.values.filter { !it.deleted && it.itemId != itemId }

        /** A new item a co-writer wrote at counter 3 and then 5, [d] pulling after each; then the version at 3 written back. */
        suspend fun replayedAfterSeeing(d: Device): Pair<String, WireItem> {
            val x = owner.newItemId()
            write(x, 3, 3)
            d.engine.sync()
            write(x, 5, 5)
            d.engine.sync()
            val replayed = replay(x, 3)
            d.engine.sync()
            return x to replayed
        }
    }

    @Test
    fun aSave_sealsTheCounter_aNewItemAtOne_andAnEditOneAboveTheCounterItWasMadeOver() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        d.engine.save(null, itemAt(1), bed.v)
        val created = bed.server.pushed.last { it.op == "put" }
        assertEquals(1L, bed.counterOf(created), "a new item's first seal carries 1")

        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        d.engine.sync()
        d.engine.save(x, d.engine.open(x)!!.doc.copy(name = "Router (edited)"), bed.v)
        assertEquals(4L, bed.counterOf(bed.putsOf(x).single()), "an edit is sealed one above the counter it was made over")
        assertTrue(ItemCounterSeam.K !in d.engine.open(x)!!.doc.extras, "the document handed to callers does not carry the counter")
    }

    @Test
    fun anOlderVersionServedUnderANewRev_keepsTheNewerOne_andIsToldThroughTheEnginesNotices() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val (x, replayed) = bed.replayedAfterSeeing(d)
        assertEquals(passwordAt(5), d.password(x), "the newer version stays the item")
        val held = d.cache.envelopes().single { it.itemId == x }
        assertEquals(replayed.rev, held.rev, "the delivered rev applies")
        assertEquals(5L, bed.counterOf(held), "the envelope this device holds is the newer one")
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), d.told(), "a notice the screens read, not only a log line")
        assertEquals(Mark(5, false), d.mark(x))
    }

    @Test
    fun anOlderVersionInTheWholeListAfterA410_keepsTheNewerOne() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        d.engine.sync()
        bed.write(x, 5, 5)
        d.engine.sync()
        val cursor = d.cache.cursor()
        val replayed = bed.replay(x, 3)
        bed.server.goneNextSync = true
        d.engine.sync()
        assertEquals(listOf(cursor, 0L), bed.server.sinces.takeLast(2), "rig: 410, then the whole list")
        assertEquals(passwordAt(5), d.password(x), "the held rows are read before a resync clears them")
        assertEquals(replayed.rev, d.cache.envelopes().single { it.itemId == x }.rev)
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), d.told())
        assertEquals(Mark(5, false), d.mark(x), "the mark outlives the resync")
    }

    @Test
    fun aDeletedItemServedLiveAgainAtItsMark_staysDeleted_andIsTold() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        d.engine.sync()
        bed.write(x, 5, 5)
        d.engine.sync()
        bed.server.tombstone(x)
        d.engine.sync()
        assertNull(d.engine.item(x), "rig: the deletion applied")
        bed.replay(x, 5)
        d.engine.sync()
        assertNull(d.engine.item(x), "the item stays deleted")
        assertTrue(d.engine.items().none { it.itemId == x })
        assertEquals(listOf(Told(bed.v, DELETED, 1, null)), d.told())
        assertEquals(Mark(5, true), d.mark(x))
    }

    @Test
    fun twoDevicesEditingTheSameVersion_bothSealTheSameNumber_noNotice_oneCopy() = runBlocking<Unit> {
        val bed = Bed(memberCount = 2)
        val one = bed.device(bed.members[0])
        val two = bed.device(bed.members[1])
        val x = bed.owner.newItemId()
        bed.write(x, 4, 4)
        one.engine.sync()
        two.engine.sync()
        one.engine.save(x, one.engine.open(x)!!.doc.copy(login = LoginData(username = "admin", password = "the first device's password")), bed.v)
        runCatching { two.engine.save(x, two.engine.open(x)!!.doc.copy(login = LoginData(username = "admin", password = "the second device's password")), bed.v) }
        one.engine.sync()
        two.engine.sync()
        val puts = bed.putsOf(x)
        assertEquals(5L, bed.counterOf(puts[0]), "the first device sealed one above 4")
        assertEquals(5L, bed.counterOf(puts[1]), "the second device sealed one above 4 as well")
        assertTrue(one.told().isEmpty(), "an equal counter is not a regression")
        assertTrue(two.told().isEmpty())
        val copies = bed.copiesOf(x)
        assertEquals(1, copies.size, "one conflict copy")
        assertEquals("the first device's password", bed.owner.decryptItem(copies.single()).login?.password, "the copy holds the displaced version")
        assertEquals(1L, bed.counterOf(copies.single()), "the copy starts at 1 under its own id")
    }

    @Test
    fun theAutoFillVaultBuiltAfterAReplay_offersTheNewerPassword_neverTheReplayedOne() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val (x, _) = bed.replayedAfterSeeing(d)
        // What the app writes for the AutoFill vault: the logins and cards its engine shows, their vault and grant rows,
        // and their envelopes as held; the AutoFill vault opens them in a cache of its own and hydrates an engine on it.
        val shown = d.engine.items().filter { it.doc.type == "login" || it.doc.type == "card" }
        val ids = shown.mapTo(HashSet()) { it.itemId }
        val vaultIds = shown.mapTo(HashSet()) { it.vaultId }
        val fillCache = InMemoryVaultCache()
        d.engine.vaultRows().filter { it.vaultId in vaultIds }.forEach(fillCache::upsertVault)
        d.engine.grants().filter { it.vaultId in vaultIds }.forEach(fillCache::upsertGrant)
        d.engine.envelopes().filter { it.itemId in ids }.forEach { fillCache.upsertItem(it, null) }
        val fill = SyncEngine(offlineApi(), d.account, fillCache).also { it.hydrate() }
        assertEquals(passwordAt(5), fill.open(x)?.doc?.login?.password, "a fill offers the newer password")
        assertTrue(fill.items().none { fill.open(it.itemId)?.doc?.login?.password == passwordAt(3) }, "never the replayed one")
    }

    @Test
    fun theVaultScreenListsTheNotice_asAWarningOfItsOwn() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        bed.replayedAfterSeeing(d)
        // The vault screen (iPhone and Android alike) lists every notice of the engine through LifecycleNoticeCopy.body.
        val n = d.engine.notices().single { it.kind == ItemCounterSeam.KIND }
        val (line, warning) = LifecycleNoticeCopy.body(n)
        assertTrue(warning, "a replay is said in a warning tone: the server may be misbehaving")
        assertNotEquals(LifecycleNoticeCopy.body(n.copy(kind = "anomaly")).first, line, "it has a line of its own, not the lost-access fallback")
    }
}
