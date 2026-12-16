package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.KIND
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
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
 * The copy of the newer version the sync engine held (the engine the iPhone app and the AutoFill vault run on), when a
 * server serves an older version of the item with the conflict flag (spec 02 section 3, spec 03 section 5). The flagged
 * row becomes the item, and the version held is put as a conflict copy of it under the id the item and the flagged rev
 * give (ConflictCopy.id). A server can compute that id: it can serve a row of its own under it in the same pull, or serve
 * the flag at the rev of an earlier conflict of the item, whose copy this device already holds under that very id. The
 * rules these tests hold the engine to, the same as on the item engine:
 * - The copy's job ends only on this device's own answer that the server kept the copy's put: applied, or a conflict
 *   that kept it, a put sent again under its own change id and answered from the server's journal included. A row under
 *   the copy's id, served or held, that opens or does not, never ends the job.
 * - Where this device holds a row under that id that is not the version held (it does not open, or it opens to another
 *   document), the copy takes a fresh id, kept with its job before its put leaves, so that a restart sends it again under
 *   the same id and the same change id. It never goes over that row: a row that does not open here may be another
 *   device's copy, sealed under a key this device does not hold.
 * - The item's flag is never cleared before the server took the copy's put, and the line that the older version won is
 *   said once on this device, only after this device had the answer to the copy's put.
 * - One copy of the version held, and no more: exactly one live row of the vault carries it, and once the device is
 *   quiet a further sync tries to send no put of any kind (no copy made again at every sync).
 *
 * Each test plays a server of its own ([Server]) that keeps old versions, serves them, and answers a change sent again
 * from its journal as the real server does; it lies in one pull, then is honest. A member of the owner's shared vault
 * holds the item at counter 5 on a device whose cache is kept on disk; the owner writes as a co-writer, each row sealed
 * in the test. Every assertion reads the server's rows, the server's log of pushes or the device's own notices.
 *
 * Change an assertion only with a written security review.
 */
class SyncEngineItemCounterHeldCopyOwnAnswerTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** The version the device holds when the server lies: the co-writer's document at counter 5. */
    private val held = itemAt(5)

    /** The password this device writes in its own edit of version 1, in the earlier conflict. */
    private val ownEdit = "the password this device wrote over version 1"

    /** Whether [doc] is the held version's document, its name (a copy is renamed) and the stamps a seal adds aside. */
    private fun isHeld(doc: ItemDoc?): Boolean = doc != null && doc.copy(name = held.name, extras = held.extras) == held

    /** A cache that says it is kept on disk, as a phone's is. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /**
     * A server that keeps old versions and serves them, and answers a change sent again from its journal (the first answer
     * again, nothing applied twice), as the real one does. Once each, a test can have it serve rows of its choosing in the
     * next pull whatever their rev ([alsoServeNext]), and apply a push and lose its answer on the way back ([loseAnswerTo]:
     * the device gets a 504 and no result). [onCall] runs at the start of every call.
     */
    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()

        /** Each item's archived rows, newest first. */
        val versions = HashMap<String, MutableList<WireItem>>()

        /** Each account's own grant of the vault. */
        val grants = HashMap<String, WireGrant>()

        /** One change a push carried, the answer the server gave it, and whether that answer reached the device. */
        class Sent(val m: Mutation, val answer: MutationResult) {
            var handed = false
        }

        /**
         * Every change of every push the device sent, in order, logged as it arrives whatever the answer: stored, answered
         * again from the journal, or lost on the way back.
         */
        val pushed = ArrayList<Sent>()
        private val journal = HashMap<String, MutationResult>()
        val alsoServeNext = ArrayList<WireItem>()
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false
        var onCall: (() -> Unit)? = null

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

        fun push(req: PushRequest): List<Sent> = req.mutations.map { m -> Sent(m, journal.getOrPut(m.mutationId) { apply(m) }).also { pushed += it } }

        fun sync(userId: String, since: Long): SyncResponse {
            if (since == 0L) return SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            val extra = alsoServeNext.toList()
            alsoServeNext.clear()
            return SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since } + extra, emptyList())
        }

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { call ->
                onCall?.invoke()
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = call.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" ->
                        respond(json.encodeToString(SyncResponse.serializer(), sync(userId, call.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                    path == "/api/v1/sync/push" -> {
                        val req = json.decodeFromString(PushRequest.serializer(), call.body.toByteArray().decodeToString())
                        val sent = push(req)
                        val lose = loseAnswerTo
                        if (lose != null && req.mutations.any(lose)) {
                            loseAnswerTo = null
                            lost = true
                            respond("""{"error":"gateway_timeout","message":"gateway_timeout"}""", HttpStatusCode.GatewayTimeout, jsonHeaders)
                        } else {
                            sent.forEach { it.handed = true }
                            respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, sent.map { it.answer })), HttpStatusCode.OK, jsonHeaders)
                        }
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

    /** One older-won line the device said: its notice's id, what it says, and whether the device had the copy's answer then. */
    private class Said(val id: String, val told: Told, val afterTheAnswer: Boolean)

    /** The earlier conflict of the item: the rev the server kept it at, and the row of its copy as the server held it then. */
    private class Earlier(val rev: Long, val row: WireItem)

    /**
     * The owner's shared vault "Family" on one [Server], the item [x], and the member's device ([engine], over [cache]).
     * [restart] is the app after a restart: a new engine over the same cache, hydrated.
     */
    private inner class Scene {
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

        /** The vault key, as the real share gives it: the owner's wrap opened under the owner's key. */
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
        val x: String = owner.newItemId()

        /** The engines' clock: it moves only when a test moves it. */
        var now = 1_763_164_800_000L
        val cache = DurableCache()
        var engine: SyncEngine

        /** Every older-won line the device said, each once by its notice's id, across restarts. */
        val said = ArrayList<Said>()

        /** How many changes the server was sent before the lie: only the ones after it are judged. */
        private var before = 0

        init {
            // The member's row carries its own self-wrap of the vault key, sealed under the member's key.
            server.grants[member.userId] = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)
            // A member from before: this device persisted that the vault came to it as a member.
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            engine = start()
            // Each call the device makes, it is first looked at: a line it says is seen before the next call goes out. A look
            // that fails never fails the call; the look after the sync sees the line then.
            server.onCall = { runCatching { watch() } }
        }

        private fun start() = SyncEngine(server.api(member.userId), member, cache, clock = { now })

        fun restart() {
            engine = start().also { it.hydrate() }
        }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        /** The co-writer's version [n] of the item at counter [n], sealed in the test, as the live row. */
        fun write(n: Long): WireItem = server.write(x, sealWithCounter(crypto, vk, v, x, itemAt(n), n.toString()))

        fun counterOf(row: WireItem): Long? = runCatching { counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!) }.getOrNull()

        /** [row] opened in the test under the vault key, as a member opens it; null when it does not open. */
        fun open(row: WireItem?): ItemDoc? {
            val blob = row?.blob ?: return null
            return runCatching {
                Json { ignoreUnknownKeys = true }.decodeFromString(ItemDoc.serializer(), Envelope.openB64(crypto, vk, blob, Ad.item(v, row.itemId, row.formatVersion)).decodeToString())
            }.getOrNull()
        }

        fun openPut(m: Mutation): ItemDoc? = m.item?.let { up -> open(WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }

        /** Whether [m] is a put of the copy: a put of another id than the item, into its vault, holding the version held. */
        fun isCopyPut(m: Mutation): Boolean = m.op == "put" && m.itemId != x && m.vaultId == v && isHeld(openPut(m))

        /** Whether [row] is live and holds the version held. */
        fun holdsTheHeldVersion(row: WireItem?): Boolean = row != null && !row.deleted && isHeld(open(row))

        /** Whether the device was handed the server's answer to a put of the copy that kept it: applied, or a conflict. */
        fun answeredCopyPut(): Boolean = server.pushed.any { it.handed && isCopyPut(it.m) && (it.answer.status == "applied" || it.answer.status == "conflict") }

        /** Each older-won line the device holds now and did not hold before, noted with whether it had the copy's answer. */
        fun watch() {
            val ids = engine.notices().filter { it.kind == KIND }.map { it.id }
            for ((id, t) in ids.zip(ItemCounterSeam.told(engine))) {
                if (t.reason == OLDER_WON && said.none { it.id == id }) said += Said(id, t, answeredCopyPut())
            }
        }

        /** The device sees the item at counter 2 and then at 5: it holds version 5, its mark at 5. */
        suspend fun heldAt5After2() {
            write(2)
            engine.sync()
            write(5)
            engine.sync()
            assertEquals(passwordAt(5), password(x), "rig: the device holds the item at counter 5")
        }

        /** The server writes its archived version of the item at counter [k] back as the live row with the flag, at a new rev. */
        fun replay(k: Long): WireItem {
            val old = server.versions[x].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
            return server.write(x, old.blob!!, conflict = true)
        }

        /**
         * An earlier conflict of the item, a genuine one: the device holds version 1, a co-writer's version 2 lands, and the
         * device's own edit of version 1 reaches the server after it. The server keeps the edit with the flag (at a rev r0)
         * and hands back version 2, which the device puts as a copy under ConflictCopy.id(item, r0); the flag is then
         * cleared. Then a co-writer writes versions 4 and 5 and the device holds 5.
         */
        suspend fun earlierConflictThenHeldAt5(): Earlier {
            write(1)
            engine.sync()
            write(2)
            val asked = server.pushed.size
            val edited = engine.open(x)?.doc ?: throw AssertionError("rig: the device does not show the item")
            runCatching { engine.save(x, edited.copy(login = edited.login?.copy(password = ownEdit)), v) } // its answer is not judged
            engine.sync()
            // The copy and the flag clear may take a sync more: a few, minutes apart, until the server holds the item unflagged.
            repeat(SETUP_SYNCS) {
                if (server.rows.getValue(x).conflict) {
                    now += MINUTES_APART
                    engine.sync()
                }
            }
            val r0 = assertNotNull(
                server.pushed.drop(asked).firstOrNull { it.m.itemId == x && it.m.op == "put" && it.answer.status == "conflict" }?.answer?.newItemRev,
                "rig: the server kept the device's edit as a conflict",
            )
            val c0 = ConflictCopy.id(crypto, x, r0)
            val row = assertNotNull(server.rows[c0]?.takeIf { !it.deleted }, "rig: the earlier conflict's copy is on the server under the id its rev gives")
            assertEquals(passwordAt(2), open(row)?.login?.password, "rig: the earlier copy holds the version that conflict displaced")
            assertEquals(passwordAt(2), password(c0), "rig: the device holds the earlier copy")
            assertFalse(server.rows.getValue(x).conflict, "rig: the earlier conflict's flag was cleared")
            write(4)
            engine.sync()
            write(5)
            engine.sync()
            assertEquals(passwordAt(5), password(x), "rig: the device holds the item at counter 5")
            return Earlier(r0, row)
        }

        /**
         * The server writes its archived version of the item at counter [k] back as the live row with the conflict flag,
         * under the old rev [rev] (the live row archived first), and serves that row in the next pull.
         */
        fun replayUnderTheRev(k: Long, rev: Long): WireItem {
            val live = server.rows.getValue(x)
            val old = server.versions[x].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: the server keeps no version of the item at counter $k")
            server.archive(live)
            val row = WireItem(x, v, rev, live.createdAt, rev, false, true, old.formatVersion, emptyList(), old.blob)
            server.rows[x] = row
            server.alsoServeNext += row
            return row
        }

        /**
         * The device's pull of the lie (its answer is not judged), then [after] (a restart, where a test says so), then
         * syncs with the server honest again, minutes apart, until nothing is left to do.
         */
        suspend fun pullTheLieAndSyncToQuiet(after: () -> Unit = {}) {
            before = server.pushed.size
            runCatching { engine.sync() }
            watch()
            after()
            repeat(QUIET_SYNCS) {
                now += MINUTES_APART
                runCatching { engine.sync() }
                watch()
            }
        }

        /** Every change the server was sent after the lie, in order. */
        fun sentAfterTheLie(): List<Mutation> = server.pushed.drop(before).map { it.m }

        fun liveRows(): List<WireItem> = server.rows.values.filter { !it.deleted && it.vaultId == v }

        /** The vault's live rows on the server, each with its password as the test opens it. */
        fun rowsLine(named: Map<String, String> = emptyMap()): String = liveRows().joinToString { r ->
            val who = if (r.itemId == x) "the item" else named[r.itemId] ?: "row ${r.itemId.take(8)}"
            who + " = " + (open(r)?.login?.password ?: "does not open")
        }

        fun sentLine(sent: List<Mutation>): String =
            sent.joinToString { m -> (if (m.itemId == x) "the item" else if (isCopyPut(m)) "the copy" else "row ${m.itemId.take(8)}") + " " + m.op }

        /**
         * Version 5 is never dropped: a live row of the item's vault, other than the item and the rows [named] (the junk row,
         * the earlier copy), opens under the vault key to version 5's document, the copy's name aside.
         */
        fun assertVersion5IsACopyOnTheServer(named: Map<String, String>, why: String) {
            val rows = liveRows().filter { it.itemId != x && it.itemId !in named }
            assertTrue(
                rows.any { holdsTheHeldVersion(it) },
                "the version this device held (counter 5) is on the server as a copy, under an id other than ${named.values} ($why); the vault's live rows: ${rowsLine(named)}",
            )
        }

        /** The flag clear never goes first: no put of the item after the lie reached the server before the copy's put did. */
        fun assertNoFlagClearBeforeTheCopy(why: String) {
            val sent = sentAfterTheLie()
            val copy = sent.indexOfFirst { isCopyPut(it) }
            val clear = sent.indexOfFirst { it.op == "put" && it.itemId == x }
            assertTrue(
                clear < 0 || copy in 0 until clear,
                "no put of the item that clears its flag is applied before the server applied the copy's put ($why); sent after the lie: ${sentLine(sent)}",
            )
        }

        /** The older-won line is said once on this device, in the item's vault, and only after it had the copy's answer. */
        fun assertSaidOnceAfterTheAnswer(why: String) {
            assertEquals(listOf(Told(v, OLDER_WON, 1, null)), said.map { it.told }, "the older version's win is said once on this device ($why)")
            assertTrue(said.single().afterTheAnswer, "it is said only after this device had the server's answer to the copy's put ($why)")
        }

        /** [row] ([what]) is on the server as it was stored: the same rev, the same blob. */
        fun assertUnchanged(row: WireItem, what: String, why: String) {
            val stored = server.rows[row.itemId]
            assertEquals(row.rev, stored?.rev, "$what keeps its rev on the server ($why)")
            assertEquals(row.blob, stored?.blob, "$what keeps its blob on the server ($why)")
        }

        /** No second copy: exactly one live row of the item's vault carries version 5's document, the copy's name aside. */
        fun assertOneRowCarriesVersion5(named: Map<String, String>, why: String) {
            assertEquals(1, liveRows().count { holdsTheHeldVersion(it) }, "exactly one live row of the item's vault carries version 5 ($why): ${rowsLine(named)}")
        }

        /**
         * Quiet: one further sync, minutes on, and the device tries to send no put of any kind. Counted in every push the
         * device's own HTTP engine (the test's server) was handed, before and after ([Server.pushed]), whatever the server
         * did with a put: stored it, answered it again from its journal, or lost its answer (a put sent again at every sync
         * counts).
         */
        suspend fun assertQuiet(why: String) {
            val triedBefore = server.pushed.size
            now += MINUTES_APART
            runCatching { engine.sync() }
            watch()
            val tried = server.pushed.drop(triedBefore).map { it.m }
            assertEquals(0, tried.count { it.op == "put" }, "once quiet, one further sync tries to send no put of any kind ($why); it tried: ${sentLine(tried)}")
        }
    }

    /** A scene whose device is past its first pull. */
    private suspend fun scene(): Scene = Scene().also { it.engine.sync() }

    /**
     * PROVES: a row the server serves under the copy's id in the same pull as the flagged older version, whose blob is
     * random bytes, never ends the copy's job: version 5 lands as a copy under an id other than that row's, the item's
     * flag is cleared only after the server applied the copy's put, and the older version's win is said once, after this
     * device had the answer to that put. The junk row stays on the server as it was (the same rev, the same blob): the copy
     * never goes over a row this device cannot open. Exactly one row carries version 5, and once quiet a further sync
     * tries to send no put.
     *
     * RED TODAY: the junk row, stored here unopened, is taken as the copy on the server: the job ends before any put, the
     * version held is dropped with no word, and the flag clear carries version 2 over it at counter 6. "The version this
     * device held (counter 5) is on the server as a copy" fails: the vault holds only the item (version 2) and the junk row.
     *
     * GREEN WITH: the job ended only on this device's own answer to the copy's put, and a fresh id for the copy where this
     * device holds a row under the computed id that is not the version held.
     */
    @Test
    fun aJunkRowServedUnderTheCopysId_neverEndsTheCopy_version5LandsUnderAnotherId_beforeTheFlagClear_andIsSaidOnce() = runBlocking<Unit> {
        val s = scene()
        s.heldAt5After2()
        val flagged = s.replay(2)
        val junk = ConflictCopy.id(crypto, s.x, flagged.rev)
        val junkRow = s.server.write(junk, Bytes.toB64(crypto.randomBytes(96)))
        s.pullTheLieAndSyncToQuiet()

        val why = "a row of random bytes served under the copy's id"
        s.assertVersion5IsACopyOnTheServer(mapOf(junk to "the junk row"), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertUnchanged(junkRow, "the junk row", why)
        s.assertOneRowCarriesVersion5(mapOf(junk to "the junk row"), why)
        s.assertQuiet(why)
    }

    /**
     * PROVES: the flag served at the rev of an earlier, genuine conflict of the item (so the copy's id is the id of the copy
     * that conflict left, which this device holds and which opens to another document) never ends the copy's job on that
     * row: version 5 lands as a copy under another id, before the flag clear, the line is said once after the answer to
     * its put, and the earlier copy's row stays on the server as it was. Exactly one row carries version 5, and once quiet
     * a further sync tries to send no put.
     *
     * RED TODAY: the earlier copy's row is taken as the copy on the server: the job ends before any put, the version held
     * is dropped with no word, and the flag clear carries version 4 over it at counter 6. "The version this device held
     * (counter 5) is on the server as a copy" fails: the vault holds only the item (version 4) and the earlier copy
     * (version 2). The engine takes the row at the old rev: a flagged row below the mark becomes the item whatever its rev
     * (SyncEngine applyCounted, its case for apply and conflict-copy-held).
     *
     * GREEN WITH: as the test above; a row that opens to another document is not the version held.
     */
    @Test
    fun aFlagServedAtTheRevOfAnEarlierConflict_neverEndsTheCopyOnTheEarlierCopy_version5LandsBeforeTheFlagClear_andTheEarlierCopyStays() = runBlocking<Unit> {
        val s = scene()
        val e = s.earlierConflictThenHeldAt5()
        s.replayUnderTheRev(4, e.rev)
        s.pullTheLieAndSyncToQuiet()

        val why = "the flag served at the rev of an earlier conflict"
        s.assertVersion5IsACopyOnTheServer(mapOf(e.row.itemId to "the earlier copy"), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertUnchanged(e.row, "the earlier copy's row", why)
        s.assertOneRowCarriesVersion5(mapOf(e.row.itemId to "the earlier copy"), why)
        s.assertQuiet(why)
    }

    /**
     * PROVES: in the scene of the test above, the server applies the copy's put and its answer is lost on the way back
     * (the device gets a 504 and no result); the device restarts and syncs. The copy is sent again under the same id and
     * the same change id and answered from the server's journal: exactly one row carries version 5, the flag is cleared
     * only after the copy's put was applied, the line is said once over both runs and only after the device had an answer
     * to the copy's put, and the earlier copy's row stays as it was. Once quiet, a further sync tries to send no put.
     *
     * RED TODAY: as the test above, at the same assertion: the earlier copy's row ends the job before any put goes out, so
     * no answer is ever lost and the restart changes nothing. "The version this device held (counter 5) is on the server
     * as a copy" fails.
     *
     * GREEN WITH: the copy's id and change id kept with its job before the put leaves (today each send of a copy's put
     * takes a new change id), and the job ended only by the answer to that put, the journal's answer to a put sent again
     * included.
     */
    @Test
    fun aCopyPutWhoseAnswerIsLost_isSentAgainAfterARestartUnderTheSameIdAndChangeId_oneRowCarriesVersion5_andItIsSaidOnce() = runBlocking<Unit> {
        val s = scene()
        val e = s.earlierConflictThenHeldAt5()
        s.replayUnderTheRev(4, e.rev)
        s.server.loseAnswerTo = { s.isCopyPut(it) }
        s.pullTheLieAndSyncToQuiet(after = { s.restart() })

        val why = "the copy's put applied and its answer lost, then a restart"
        s.assertVersion5IsACopyOnTheServer(mapOf(e.row.itemId to "the earlier copy"), why)
        assertTrue(s.server.lost, "rig: the server applied the copy's put and its answer was lost on the way back ($why)")
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer("$why; over both runs")
        s.assertUnchanged(e.row, "the earlier copy's row", why)
        s.assertOneRowCarriesVersion5(mapOf(e.row.itemId to "the earlier copy"), why)
        val sends = s.sentAfterTheLie().filter { s.isCopyPut(it) }
        assertEquals(
            1, sends.map { it.itemId to it.mutationId }.toSet().size,
            "every send of the copy's put went under one id and one change id ($why): ${sends.map { it.itemId.take(8) + "/" + it.mutationId.take(8) }}",
        )
        s.assertQuiet(why)
    }

    /**
     * PROVES: the same pull with nothing under the copy's id (a fresh rev, no junk row): the copy of version 5 lands under
     * the id the item and the flagged rev give, before the flag clear, and the line is said once, after the answer.
     * Exactly one row carries version 5, and once quiet a further sync tries to send no put.
     *
     * TODAY: green; it must stay green.
     */
    @Test
    fun control_aFlaggedOlderVersionWithNothingUnderTheCopysId_landsTheCopyUnderThatId_beforeTheFlagClear_andIsSaidOnce() = runBlocking<Unit> {
        val s = scene()
        s.heldAt5After2()
        val flagged = s.replay(2)
        s.pullTheLieAndSyncToQuiet()

        val why = "nothing under the copy's id"
        val copyId = ConflictCopy.id(crypto, s.x, flagged.rev)
        assertTrue(s.holdsTheHeldVersion(s.server.rows[copyId]), "the copy of version 5 lands under the id the item and the flagged rev give ($why): ${s.rowsLine()}")
        s.assertVersion5IsACopyOnTheServer(emptyMap(), why)
        s.assertNoFlagClearBeforeTheCopy(why)
        s.assertSaidOnceAfterTheAnswer(why)
        s.assertOneRowCarriesVersion5(emptyMap(), why)
        s.assertQuiet(why)
    }

    private companion object {
        /** The syncs after the lie: enough for a copy, a put sent again, the flag clear and the pull of each, with room. */
        const val QUIET_SYNCS = 4

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L

        /** The most syncs the earlier, genuine conflict is given to put its copy and clear its flag. */
        const val SETUP_SYNCS = 3
    }
}
