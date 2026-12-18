package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemCounterSeam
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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sync engine keeps the newer version of an item a device holds until the server takes a copy of it (never because
 * the copy's put left the queue), never lets a row it could not open replace the envelope it holds, raises its mark from
 * a put the server took, and never moves a held row to a lower rev. A server of the test's own keeps old versions and
 * grades a push as spec 03 section 5 says; it can refuse a put, fail its sync and write an archived blob back as the live row.
 */
class SyncEngineKeepsTheNewerVersionTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()
        val pushed = ArrayList<Mutation>()

        /** A reason to refuse a put with, per mutation; null takes it. */
        var rejectIf: ((Mutation) -> String?)? = null

        /** Every sync answers 503 while set. */
        var syncDown = false

        /** The next sync from a cursor answers `410`, once. */
        var goneNextSync = false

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

        fun push(req: PushRequest): PushResponse {
            val results = req.mutations.map { m ->
                pushed += m
                rejectIf?.invoke(m)?.let { return@map MutationResult(m.mutationId, "rejected", reason = it) }
                val prev = rows[m.itemId]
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

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { req ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                when (req.url.encodedPath) {
                    "/api/v1/sync" -> {
                        val since = req.url.parameters["since"]?.toLong() ?: 0L
                        when {
                            syncDown -> respond("""{"error":"unavailable","message":"unavailable"}""", HttpStatusCode.ServiceUnavailable, jsonHeaders)
                            goneNextSync && since > 0L -> {
                                goneNextSync = false
                                respond("""{"error":"resync_required","message":"resync_required"}""", HttpStatusCode.Gone, jsonHeaders)
                            }
                            else -> respond(json.encodeToString(SyncResponse.serializer(), sync(userId, since)), HttpStatusCode.OK, jsonHeaders)
                        }
                    }
                    "/api/v1/sync/push" ->
                        respond(json.encodeToString(PushResponse.serializer(), push(json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()))), HttpStatusCode.OK, jsonHeaders)
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Device(val account: Account, var engine: SyncEngine, val cache: InMemoryVaultCache) {
        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password
        fun told(): List<Told> = ItemCounterSeam.told(engine)
        fun mark(itemId: String): Mark? = ItemCounterSeam.markOf(cache, itemId)
    }

    /** The shared vault "Family" of an owner, written by one member, on one [Server]. */
    private inner class Bed {
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))

        init {
            server.grants[member.userId] = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
        }

        /** The engines' clock: it moves only when a test moves it. */
        var now = 1_763_164_800_000L

        suspend fun device(): Device {
            val cache = InMemoryVaultCache()
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            val engine = SyncEngine(server.api(member.userId), member, cache, clock = { now })
            engine.sync()
            return Device(member, engine, cache)
        }

        /** The app after a restart: a new engine over the device's cache, hydrated. */
        fun restart(d: Device) {
            d.engine = SyncEngine(server.api(member.userId), member, d.cache, clock = { now }).also { it.hydrate() }
        }

        fun sealAt(itemId: String, n: Long, k: Long): String = sealWithCounter(crypto, vk, v, itemId, itemAt(n), k.toString())

        fun write(itemId: String, n: Long, k: Long, conflict: Boolean = false): WireItem = server.write(itemId, sealAt(itemId, n, k), conflict)

        /** The archived version of [itemId] at counter [k], written back as the live row under a new rev. */
        fun replay(itemId: String, k: Long, conflict: Boolean = false): WireItem {
            val old = server.versions[itemId].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: no version at $k")
            return server.write(itemId, old.blob!!, conflict)
        }

        fun counterOf(row: WireItem): Long? = counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!)

        fun counterOf(m: Mutation): Long? = counterIn(crypto, vk, v, m.itemId, m.item!!.formatVersion, m.item!!.blob)

        fun putsOf(itemId: String): List<Mutation> = server.pushed.filter { it.itemId == itemId && it.op == "put" }

        fun copiesOf(itemId: String): List<WireItem> = server.rows.values.filter { !it.deleted && it.itemId != itemId }

        /** A new item a co-writer wrote at counter 3 and then 5, [d] pulling after each. */
        suspend fun seenAt3And5(d: Device): String {
            val x = owner.newItemId()
            write(x, 3, 3)
            d.engine.sync()
            write(x, 5, 5)
            d.engine.sync()
            return x
        }
    }

    @Test
    fun aRefusedCopyPut_keepsTheSource_saysNoOlderWon_andMakesNoCopyOfTheOlderContent() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.seenAt3And5(d)
        bed.server.rejectIf = { m -> if (m.itemId != x) "item_attachment_quota" else null }
        bed.replay(x, 3, conflict = true)
        runCatching { d.engine.sync() }

        assertTrue(d.told().none { it.reason == OLDER_WON }, "a refused copy is never said as made")
        assertTrue(bed.copiesOf(x).isEmpty(), "no copy is on the server")
        val source = assertNotNull(d.cache.itemCopySource(x), "the newer version is still held on the device")
        assertEquals(5L, bed.counterOf(source))
        assertTrue(bed.putsOf(x).isEmpty(), "no flag clear while the copy is owed")
        assertTrue(bed.server.rows.getValue(x).conflict)

        val copyPuts = bed.server.pushed.count { it.itemId != x }
        bed.now += ConflictCopyFiles.HeldRuns.SPACING_MS
        runCatching { d.engine.sync() }
        assertEquals(copyPuts + 1, bed.server.pushed.count { it.itemId != x }, "a refused copy waits and is put again at the next drain")
        assertTrue(bed.copiesOf(x).isEmpty())
        assertNotNull(d.cache.itemCopySource(x))
    }

    @Test
    fun anUnflaggedReplayWhileTheCopyWaits_keepsTheFlag_andTheCopyTheServerRefusedLandsAfterARestart() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.owner.newItemId()
        bed.write(x, 2, 2)
        d.engine.sync()
        bed.write(x, 3, 3)
        d.engine.sync()
        bed.write(x, 5, 5)
        d.engine.sync()
        bed.server.rejectIf = { m -> if (m.itemId != x) "item_attachment_quota" else null }
        bed.replay(x, 2, conflict = true)
        runCatching { d.engine.sync() }
        assertNotNull(d.cache.itemCopySource(x), "rig: the copy waits")

        val replayed = bed.replay(x, 3)
        runCatching { d.engine.sync() }
        val held = d.cache.envelopes().single { it.itemId == x }
        assertTrue(held.conflict, "keep-held keeps the held row's own flag")
        assertEquals(replayed.rev, held.rev)
        assertEquals(5L, d.cache.itemCopySource(x)?.let { bed.counterOf(it) }, "the source is not dropped for an unflagged row")
        assertTrue(d.told().none { it.reason == OLDER_WON })
        assertTrue(bed.copiesOf(x).isEmpty(), "no copy of the older content")

        bed.server.rejectIf = null
        bed.restart(d)
        runCatching { d.engine.sync() }
        val copy = bed.copiesOf(x).single()
        assertEquals(passwordAt(5), d.account.decryptItem(copy).login?.password, "the refused copy waited, and lands after the restart with the newer version")
        assertTrue(d.cache.envelopes().single { it.itemId == x }.conflict, "rig: the flag's clear is not taken: a put over the flagged row waits for the item's archived versions, which this server does not serve")
        assertEquals(5L, d.cache.itemCopySource(x)?.let { bed.counterOf(it) }, "once it landed, its source stays while the item's flag is held here, said by its landing: it goes with the flag's clear")
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told(), "said once it landed")
    }

    @Test
    fun aPutTheServerTook_raisesTheMark_soTheNextEditSealsAboveItWhenThePullFails() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        d.engine.sync()
        bed.server.syncDown = true
        runCatching { d.engine.save(x, d.engine.open(x)!!.doc.copy(name = "Router (first edit)"), bed.v) }
        assertEquals(4L, bed.counterOf(bed.putsOf(x).single()), "rig: the edit is sealed at 4")
        assertEquals(Mark(4, false), d.mark(x), "the mark rises from the put the server took")
        runCatching { d.engine.save(x, d.engine.open(x)!!.doc.copy(name = "Router (second edit)"), bed.v) }
        assertEquals(5L, bed.counterOf(bed.putsOf(x)[1]), "the next edit is sealed above the taken put, never at the same counter")
    }

    @Test
    fun aRowThatCannotBeOpened_neverReplacesTheHeldNewerEnvelope_andIsParked() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.seenAt3And5(d)
        // A row sealed under a key this device does not hold: it does not open here.
        bed.server.write(x, sealWithCounter(crypto, ByteArray(32) { 1 }, bed.v, x, itemAt(2), "2"))
        d.engine.sync()
        assertEquals(passwordAt(5), d.password(x), "the newer version stays the item")
        assertEquals(5L, bed.counterOf(d.cache.envelopes().single { it.itemId == x }), "its envelope is not replaced")
        assertNotNull(d.cache.itemUnjudged(x), "the row is parked until it can be judged")
        bed.restart(d)
        assertEquals(passwordAt(5), d.password(x), "after a restart too")
        assertNotNull(d.cache.itemUnjudged(x), "a row that still does not open keeps waiting")
    }

    @Test
    fun anOlderListAfterA410_neverMovesTheHeldRowToALowerRev_andIsTold() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val x = bed.owner.newItemId()
        val r3 = bed.write(x, 3, 3)
        d.engine.sync()
        val r5 = bed.write(x, 5, 5)
        d.engine.sync()
        bed.server.rows[x] = r3
        bed.server.goneNextSync = true
        d.engine.sync()
        val held = d.cache.envelopes().single { it.itemId == x }
        assertEquals(r5.rev, held.rev, "the held row keeps the higher rev")
        assertEquals(passwordAt(5), d.password(x))
        assertEquals(listOf(Told(bed.v, OLDER, 1, null)), d.told(), "a row at a lower rev is said too")
    }
}
