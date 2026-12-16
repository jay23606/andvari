package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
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
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The sync engine's copy of the newer version it held (the engine the iPhone app and the AutoFill vault run on), when the
 * server serves an older version of the item with the conflict flag and nothing is under the copy's id then: the job is
 * made for that id, and its put goes at base 0. A row of another document comes under that id after the job was made,
 * before its put reaches the server (another device's write, a person's edit of a copy). The put goes over that row and
 * is answered conflict. That answer is settled as any copy put's conflict answer is: the row the put displaced is
 * compared with the copy as put, and a row that differs is kept once as an item of its own, under the id the copy and
 * the put's revision give, never copied again. The same rule as on the item engine.
 *
 * The scene plays a server of its own ([Server]) that keeps old versions, serves them, and answers a change sent again
 * from its journal; [Server.beforePush] writes the other row under the copy's id just before the first push that carries
 * the copy's put. A member of the owner's shared vault holds the item at counter 5 on a device whose cache is kept on
 * disk. Every assertion reads the server's rows, the server's log of pushes, the device's notices or what it shows.
 */
class SyncEngineHeldCopyPutOverAnotherRowTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** The version the device holds when the server lies: the co-writer's document at counter 5. */
    private val held = itemAt(5)

    /** The row that comes under the copy's id after the job was made: another document. */
    private val other = ItemDoc(type = "login", name = "Router (edited elsewhere)", login = LoginData(username = "admin", password = "a person's edit under the copy's id"))

    /** Whether [doc] is the held version's document, its name (a copy is renamed) and the stamps a seal adds aside. */
    private fun isHeld(doc: ItemDoc?): Boolean = doc != null && doc.copy(name = held.name, extras = held.extras) == held

    /** Whether [doc] is the other row's document, the stamps a seal adds aside. */
    private fun isOther(doc: ItemDoc?): Boolean = doc != null && doc.copy(extras = other.extras) == other

    /** A cache that says it is kept on disk, as a phone's is. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /**
     * A server that keeps old versions and serves them, and answers a change sent again from its journal (the first answer
     * again, nothing applied twice), as the real one does. [beforePush] sees every push before it is applied.
     */
    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        /** Each item's archived rows, newest first. */
        val versions = HashMap<String, MutableList<WireItem>>()

        /** Each account's own grant of the vault. */
        val grants = HashMap<String, WireGrant>()

        /** Every change of every push the device sent, in order. */
        val pushed = ArrayList<Mutation>()
        private val journal = HashMap<String, MutationResult>()
        var beforePush: ((List<Mutation>) -> Unit)? = null

        fun archive(prev: WireItem?) {
            if (prev?.blob == null) return
            versions.getOrPut(prev.itemId) { ArrayList() }.add(0, prev)
        }

        /** [blob] as the live row of [itemId] at a new rev, the row before it archived. */
        fun write(itemId: String, blob: String, conflict: Boolean = false): WireItem {
            val prev = rows[itemId]
            archive(prev)
            val r = ++rev
            val row = WireItem(itemId, vault.vaultId, r, prev?.createdAt ?: r, r, false, conflict, 1, emptyList(), blob)
            rows[itemId] = row
            return row
        }

        /** A put is kept and flagged when its base is below the stored row's rev, the displaced row handed back (spec 03 section 5). */
        private fun apply(m: Mutation): MutationResult {
            val prev = rows[m.itemId]
            val up = m.item
            if (m.op != "put" || up == null) {
                if (prev == null || prev.deleted) return MutationResult(m.mutationId, "applied")
                if (m.baseItemRev < prev.rev) return MutationResult(m.mutationId, "conflict", prev.rev, serverItem = prev)
                archive(prev)
                val r = ++rev
                rows[m.itemId] = prev.copy(rev = r, updatedAt = r, deleted = true, conflict = false, attachmentIds = emptyList(), blob = null)
                return MutationResult(m.mutationId, "applied", r)
            }
            val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
            archive(prev)
            val r = ++rev
            rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && prev?.deleted != true, up.formatVersion, up.attachmentIds, up.blob)
            return if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
        }

        fun push(req: PushRequest): List<MutationResult> {
            beforePush?.invoke(req.mutations)
            return req.mutations.map { m -> journal.getOrPut(m.mutationId) { apply(m) }.also { pushed += m } }
        }

        fun sync(userId: String, since: Long): SyncResponse {
            if (since == 0L) return SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            return SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())
        }

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { call ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = call.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" ->
                        respond(json.encodeToString(SyncResponse.serializer(), sync(userId, call.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                    path == "/api/v1/sync/push" -> {
                        val req = json.decodeFromString(PushRequest.serializer(), call.body.toByteArray().decodeToString())
                        respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, push(req))), HttpStatusCode.OK, jsonHeaders)
                    }
                    versionsOf != null -> {
                        val id = versionsOf.groupValues[1]
                        val list = versions[id].orEmpty().map { ItemVersion(it.rev, it.blob!!, it.formatVersion, it.updatedAt) }
                        respond(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, list)), HttpStatusCode.OK, jsonHeaders)
                    }
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, jsonHeaders)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    /** The owner's shared vault "Family" on one [Server], the item [x], and the member's device ([engine], over [cache]). */
    private inner class Scene {
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

        /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
        val x: String = owner.newItemId()

        /** The engine's clock: it moves only when a test moves it. */
        var now = 1_763_164_800_000L
        val cache = DurableCache()
        val engine: SyncEngine

        init {
            // The member's row carries its own self-wrap of the vault key, sealed under the member's key.
            server.grants[member.userId] = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
            // A member from before: this device persisted that the vault came to it as a member.
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            engine = SyncEngine(server.api(member.userId), member, cache, clock = { now })
        }

        /** The co-writer's version [n] of the item at counter [n], sealed in the test, as the live row. */
        fun write(n: Long): WireItem = server.write(x, sealWithCounter(crypto, vk, v, x, itemAt(n), n.toString()))

        fun counterOf(row: WireItem): Long? = runCatching { counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!) }.getOrNull()

        /** [row] opened in the test under the vault key, as a member opens it; null when it does not open. */
        fun open(row: WireItem?): ItemDoc? {
            val blob = row?.takeIf { !it.deleted }?.blob ?: return null
            return runCatching {
                Json { ignoreUnknownKeys = true }.decodeFromString(ItemDoc.serializer(), Envelope.openB64(crypto, vk, blob, Ad.item(v, row.itemId, row.formatVersion)).decodeToString())
            }.getOrNull()
        }

        fun liveRows(): List<WireItem> = server.rows.values.filter { !it.deleted && it.vaultId == v }

        fun rowsLine(): String = liveRows().joinToString { r -> (if (r.itemId == x) "the item" else "row ${r.itemId.take(8)}") + " = " + (open(r)?.login?.password ?: "does not open") }

        fun putsAfter(before: Int): List<Mutation> = server.pushed.drop(before).filter { it.op == "put" }
    }

    /**
     * PROVES: the held version's copy, its job made with nothing under its id, whose put at base 0 goes over a row of
     * another document that came under that id after the job was made: the put's conflict answer keeps that row once, as
     * an item of its own under the id the copy and the put's revision give, on the server and on this device. Version 5
     * is the copy, on one row only; the older version's win is said once; the item's flag is cleared; every job ends, and
     * once quiet a further sync tries to send no put.
     *
     * RED BEFORE: a held-newer copy's conflict answer counted as its landing, with nothing compared: the other row is gone
     * from every live row, kept only in the copy's history. "The row the copy's put displaced is kept once" fails.
     *
     * GREEN WITH: the held-newer copy's conflict answer settled as every copy put's conflict answer is.
     */
    @Test
    fun aRowOfAnotherDocumentUnderTheCopysIdAfterTheJobWasMade_isKeptOnce_andVersion5IsTheCopy() = runBlocking<Unit> {
        val s = Scene()
        s.engine.sync()
        s.write(2)
        s.engine.sync()
        s.write(5)
        s.engine.sync()
        assertEquals(passwordAt(5), s.engine.open(s.x)?.doc?.login?.password, "rig: the device holds the item at counter 5")
        val old = s.server.versions[s.x].orEmpty().firstOrNull { s.counterOf(it) == 2L } ?: throw AssertionError("rig: the server keeps version 2")
        val flagged = s.server.write(s.x, old.blob!!, conflict = true)
        val copyId = ConflictCopy.id(crypto, s.x, flagged.rev)
        assertTrue(copyId !in s.server.rows, "rig: nothing is under the copy's id when the job is made")
        var planted: WireItem? = null
        s.server.beforePush = { ms ->
            if (planted == null && ms.any { it.op == "put" && it.itemId == copyId }) planted = s.server.write(copyId, sealWithCounter(crypto, s.vk, s.v, copyId, other, null))
        }
        val before = s.server.pushed.size
        repeat(SYNCS) {
            s.now += MINUTES_APART
            runCatching { s.engine.sync() }
        }

        val row = assertNotNull(planted, "rig: a row of another document came under the copy's id after the job was made, before its put")
        assertTrue(s.putsAfter(before).any { it.itemId == copyId && it.baseItemRev == 0L }, "rig: the copy's put went under the copy's id at base 0, over that row")
        val copyRow = s.server.rows[copyId]
        val putRev = (s.server.versions[copyId].orEmpty().map { it.rev } + listOfNotNull(copyRow?.rev)).filter { it > row.rev }.minOrNull()
        assertTrue(isHeld(s.open(copyRow)), "the copy's id holds version 5: ${s.rowsLine()}")
        val kept = s.liveRows().filter { isOther(s.open(it)) }
        assertEquals(1, kept.size, "the row the copy's put displaced is kept once, as an item of its own: ${s.rowsLine()}")
        val keepId = ConflictCopy.id(crypto, copyId, assertNotNull(putRev, "rig: the copy's put is stored under its id"))
        assertEquals(keepId, kept.single().itemId, "kept under the id the copy and the revision of its put give")
        assertEquals(other.login?.password, s.engine.open(keepId)?.doc?.login?.password, "this device shows the kept row")
        assertEquals(1, s.liveRows().count { isHeld(s.open(it)) }, "exactly one live row carries version 5: ${s.rowsLine()}")
        assertEquals(1, ItemCounterSeam.told(s.engine).count { it.reason == OLDER_WON }, "the older version's win is said once")
        assertFalse(s.server.rows.getValue(s.x).conflict, "the item's flag is cleared")
        assertEquals(0, s.engine.conflictCopiesWaiting(), "every copy job ended")
        val quiet = s.server.pushed.size
        s.now += MINUTES_APART
        runCatching { s.engine.sync() }
        assertEquals(0, s.putsAfter(quiet).size, "once quiet, one further sync tries to send no put: ${s.putsAfter(quiet).map { it.itemId.take(8) }}")
    }

    private companion object {
        /** The syncs after the lie: enough for the copy, the keep, the flag clear and the pull of each, with room. */
        const val SYNCS = 5

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }
}
