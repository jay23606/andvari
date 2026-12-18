package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.DeleteDuringSyncSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam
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
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The older-won line of a held copy whose landed source goes before any pass says the line, across a restart, on the
 * sync engine (the engine of the iPhone app and the AutoFill vault). The item engine's twin is
 * ItemEngineOlderWonSaidAfterARestartTest.
 *
 * A member's device holds version 5 and pulls the older version flagged; the copy's put is applied and its answer lost,
 * so the copy is still owed. From then until the restart no pull is answered, so no pass runs: the copy's job runs
 * again at the drain, before the pull, and the copy lands whole with its line still owed; the person then saves an edit
 * of the item, a put the server takes without the flag, and the landed source goes in that drain's own transaction. A
 * delete cannot stage this here: the server takes it in the drain without a row written here, so the flagged row stays
 * held and the source with it until the pull's deletion, inside a pass. A new process opens over the same stores at
 * rest (a new engine over the same durable cache; nothing in the last engine's memory carries over), and its next pass
 * says the older-won line once, with nothing else.
 *
 * The server here grades as the real one does: one revision count for the whole server; a put at a stale base is kept
 * and flagged, the displaced row handed back; a put over a deletion is answered with the deletion; a delete at a stale
 * base is refused with the live row; every applied or conflicting answer is journaled, so a change sent again is
 * answered as the first time.
 *
 * Change an assertion only with a written security review.
 */
class SyncEngineOlderWonSaidAfterARestartTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account = Account.enroll("inv", email, email, "pw", kdf, null, null, "test-device", crypto).account

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "pw$n"

    /** A cache that says it is kept on disk, as a phone's is. It outlives an engine: a new process opens over it. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** One device's way to the server, and what the test does to it. */
    private class Link {
        /** A push carrying a change this picks is applied by the server and its answer is lost on the way back, once. */
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false

        /** While true, a pull gets no answer: no pass runs. */
        var pullsDown = false
    }

    /** The server; see the class comment. */
    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        /** Each item's archived rows, newest first. */
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()
        private val journal = HashMap<String, MutationResult>()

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

        /** The answer to [m]: from the journal where it was answered before, else graded now. */
        fun answer(m: Mutation): MutationResult {
            val done = journal[m.mutationId]
            if (done != null) {
                val live = rows[m.itemId]
                return if (m.op == "delete" && done.status == "conflict") done.copy(newItemRev = live?.rev, serverItem = live) else done
            }
            return apply(m).also { if (it.status == "applied" || it.status == "conflict") journal[m.mutationId] = it }
        }

        fun sync(userId: String, since: Long): SyncResponse =
            if (since == 0L) SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            else SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())

        fun api(userId: String, link: Link): AndvariApi {
            val engine = MockEngine { req ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = req.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" -> {
                        if (link.pullsDown) throw IOException("no answer")
                        respond(json.encodeToString(SyncResponse.serializer(), sync(userId, req.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                    }
                    path == "/api/v1/sync/push" -> {
                        val ms = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()).mutations
                        val answers = ms.map { answer(it) }
                        val lose = link.loseAnswerTo
                        if (lose != null && ms.any(lose)) {
                            link.loseAnswerTo = null
                            link.lost = true
                            throw IOException("no answer")
                        }
                        respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, answers)), HttpStatusCode.OK, jsonHeaders)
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

    // ==== the scene: the owner's shared vault "Family", written by a member on a device of their own ====

    private val owner = enroll("owner@example.com")
    private val member = enroll("member1@example.com")
    private val nv = owner.buildCreateSharedVault("Family")
    private val v: String = nv.vaultId
    private val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

    /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
    private val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
    private val x: String = owner.newItemId()

    /** The engines' clock: it moves only when a test moves it. */
    private var now = 1_763_164_800_000L

    init {
        server.grants[member.userId] = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
    }

    /** A member's device: a real sync engine over a durable cache of its own, past its first pull. [restart] keeps the cache. */
    private inner class Dev(val account: Account) {
        val link = Link()
        val cache = DurableCache()
        lateinit var engine: SyncEngine
            private set

        init {
            // A member from before: this device persisted that the vault came to it as a member.
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            engine = start()
            runBlocking { engine.sync() }
        }

        private fun start() = SyncEngine(server.api(account.userId, link), account, cache, clock = { now })

        /** A new process over the same stores at rest: a new engine over this device's cache. */
        fun restart() {
            engine = start()
        }

        /** One sync, minutes after the last; its outcome is not judged. */
        fun sync() {
            now += MINUTES_APART
            runBlocking { runCatching { engine.sync() } }
        }

        fun syncs(n: Int) = repeat(n) { sync() }

        /** The person saves [doc] over [itemId] in the vault; the outcome is not judged. */
        fun edit(itemId: String, doc: ItemDoc) {
            runBlocking { runCatching { engine.save(itemId, doc, v) } }
        }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        fun said(): List<String> = DeleteDuringSyncSeam.said(engine)
    }

    private val a = Dev(member)

    /** A co-writer's version [n] of the item at counter [n], sealed in the test, as the live row. */
    private fun write(n: Long): WireItem = server.write(x, sealWithCounter(crypto, vk, v, x, itemAt(n), n.toString()))

    /** The server writes its archived version of the item at counter [k] back as the live row, with the flag. */
    private fun replay(k: Long): WireItem {
        val old = server.versions[x].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
        return server.write(x, old.blob!!, conflict = true)
    }

    private fun counterOf(row: WireItem): Long? = runCatching { counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!) }.getOrNull()

    /** [row] opened in the test under the vault key, as a member opens it; null when it does not open. */
    private fun open(row: WireItem?): ItemDoc? {
        val blob = row?.blob ?: return null
        return runCatching {
            Json { ignoreUnknownKeys = true }.decodeFromString(ItemDoc.serializer(), Envelope.openB64(crypto, vk, blob, Ad.item(v, row.itemId, row.formatVersion)).decodeToString())
        }.getOrNull()
    }

    private fun passwordOfPut(m: Mutation): String? = m.item?.let { up -> open(WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))?.login?.password }

    /** Whether [m] is a put of the copy of version 5: another id than the item, in its vault, opening to version 5. */
    private fun isCopyPut(m: Mutation): Boolean = m.op == "put" && m.itemId != x && m.vaultId == v && passwordOfPut(m) == passwordAt(5)

    /** Whether a landing of the item's copy is kept here as landed whole, its older-won line not yet said. */
    private fun landedWhole(): Boolean = a.cache.heldCopyLandings().any { it.itemId == x && it.state == VaultCache.COPY_LANDED }

    /**
     * PROVES: the line owed by a landed copy whose source a write took before any pass said it survives a restart. The
     * device holds version 5 and pulls the older version flagged; the copy's put is applied and its answer lost. With no
     * pull answered, a sync lands the copy at its drain, and the person's edit, taken without the flag, takes the landed
     * source. A new process over the same stores at rest syncs: the older-won line is said once, and nothing else is said.
     *
     * RED TODAY: the pass's end sweep drops the item's landing unsaid, so after the restart nothing is said.
     */
    @Test
    fun aLandedSourceTakenBeforeAnyPassSaidItsLine_thenANewProcess_saysTheOlderWonLineOnce() {
        write(2)
        a.sync()
        write(5)
        a.sync()
        assertEquals(passwordAt(5), a.password(x), "rig: the device holds the item at counter 5")
        replay(2)
        a.link.loseAnswerTo = { isCopyPut(it) }
        repeat(SETTLE) { if (!a.link.lost) a.sync() }
        assertTrue(a.link.lost, "rig: the copy's put was applied and its answer lost")

        a.link.pullsDown = true
        a.syncs(SETTLE)
        assertTrue(landedWhole(), "rig: the copy landed whole at a drain, and no pass said its line")
        a.edit(x, itemAt(EDITED))
        a.syncs(SETTLE)
        assertTrue(a.cache.itemCopySourcesOf(x).isEmpty(), "rig: the edit, taken without the flag, took the landed source")
        assertTrue(landedWhole(), "rig: the landing is still kept as landed whole, its line unsaid")

        a.restart()
        a.link.pullsDown = false
        a.syncs(QUIET)

        assertEquals(listOf(OLDER_WON_LINE), a.said(), "the older-won line is said once after a restart, and nothing else is said")
    }

    private companion object {
        /** The older-won line as the seam names it: the notice kind and its reason. */
        const val OLDER_WON_LINE = ItemCounterSeam.KIND + "/" + ItemCounterSeam.OLDER_WON

        /** Syncs enough for a step to settle. */
        const val SETTLE = 3

        /** Syncs after the last step, in which nothing more may be said. */
        const val QUIET = 4

        const val MINUTES_APART = 6 * 60_000L

        /** The person's edit, as [passwordAt] names it: a password no other version of the item carries. */
        const val EDITED = 7L
    }
}
