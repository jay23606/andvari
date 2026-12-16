package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.GivenUp
import io.silencelen.andvari.core.client.items.ItemCounterSeam.KIND
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.items.ItemNotice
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
import kotlin.test.assertTrue

/**
 * What the sync engine (the engine the iPhone app and the AutoFill vault run on) keeps of the copy of a newer version it
 * held, and which version that record stands for (spec 02 section 3, spec 03 section 5). When a server serves an older
 * version of the item with the conflict flag, the flagged row becomes the item and the version held is put as a conflict
 * copy. Once that copy is settled the device keeps a record of it: its landing (the server took its put), or a mark that
 * it was given up. Each record is filed under the copy's id, which is the id the item and the flagged rev give
 * (ConflictCopy.id) unless that id was taken: the same id for every version held whenever the flag comes at that rev. A
 * server can serve the flag at one rev again after the person changed the item; the version held is then another one.
 * The rules these tests hold the engine to, the same as on the item engine:
 * - A landing, and a mark that a copy was given up, stand only for the version held they were made for. Made for another
 *   version, such a record is a row that is not this version: the copy of the version held now is made, sent, landed and
 *   said as any copy, under an id of its own.
 * - Nothing is lost: after the flag came twice, the vault holds the copy of version 5 and the copy of the person's edit,
 *   one row each; the item's flag is cleared only after the server took the second copy's put; the line that the older
 *   version won is said once for each copy, only after this device had the answer to that copy's put.
 * - Control: the same version held again, after a restart, finds its own landing: no second copy, no second line.
 *
 * The sync engine has no pass of its own for the one attempt before a server's policy removes this device's copy: that
 * attempt runs over the item engine. The rule for it is held on the item engine only (ItemCounterHeldCopyOwnVersionTest).
 *
 * Each test plays a server of its own ([Server]) that keeps old versions, serves them, answers a change sent again from
 * its journal as the real server does, and re-delivers an account's grant when its role changes; it can keep a push from
 * being applied (the device gets a 504), lose one answer, or fail one pull. A member of a shared vault holds the item at
 * counter 5 on a device whose cache is kept on disk; the account that made the vault writes as a co-writer, each row
 * sealed in the test. The person's edit after the first lie is the device's version 7. Every assertion reads the server's
 * rows, the server's log of pushes or the device's own notices.
 *
 * Change an assertion only with a written security review.
 */
class SyncEngineItemCounterHeldCopyOwnVersionTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long) = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)))

    private fun passwordAt(n: Long) = "password at $n"

    /** The password of the version the device holds when the server first lies: a co-writer's, at counter 5. */
    private val five = passwordAt(5)

    /** The password the person writes in the edit made after the copy of version 5 was settled: the device's version 7. */
    private val edit = "the password the person wrote after the first copy"

    /** A cache that says it is kept on disk, as a phone's is. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /**
     * A server that keeps old versions and serves them, and answers a change sent again from its journal (the first answer
     * again, nothing applied twice), as the real one does. A test can have it serve rows of its choosing in the next pull
     * whatever their rev ([alsoServeNext]), and grant rows in the next pull ([grantsNext]: a role change, re-delivered as
     * the real server does); keep pushes from being applied while [drop] picks a change of one (the device gets a 504, the
     * change is logged in [dropped]); apply a push and lose its answer on the way back, once ([loseAnswerTo]); answer the
     * next pull with a 504, once ([failNextPull]); and run [atNextPull] once at the start of the next pull it answers.
     * [onCall] runs at the start of every call.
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
         * Every change of every push the server applied or answered, in order, logged as it arrives whatever happened to the
         * answer: stored, answered again from the journal, or lost on the way back.
         */
        val pushed = ArrayList<Sent>()

        /** Every change of a push that [drop] kept from being applied, in order. */
        val dropped = ArrayList<Mutation>()
        private val journal = HashMap<String, MutationResult>()
        val alsoServeNext = ArrayList<WireItem>()
        val grantsNext = ArrayList<WireGrant>()
        var drop: ((Mutation) -> Boolean)? = null
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false
        var failNextPull = false
        var atNextPull: (() -> Unit)? = null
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
            atNextPull?.let {
                atNextPull = null
                it()
            }
            if (since == 0L) return SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            val extra = alsoServeNext.toList()
            alsoServeNext.clear()
            val roles = grantsNext.toList()
            grantsNext.clear()
            return SyncResponse(rev, false, emptyList(), roles, rows.values.filter { it.rev > since } + extra, emptyList())
        }

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { call ->
                onCall?.invoke()
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                val path = call.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" ->
                        if (failNextPull) {
                            failNextPull = false
                            respond(GATEWAY_TIMEOUT, HttpStatusCode.GatewayTimeout, jsonHeaders)
                        } else {
                            respond(json.encodeToString(SyncResponse.serializer(), sync(userId, call.url.parameters["since"]?.toLong() ?: 0L)), HttpStatusCode.OK, jsonHeaders)
                        }
                    path == "/api/v1/sync/push" -> {
                        val req = json.decodeFromString(PushRequest.serializer(), call.body.toByteArray().decodeToString())
                        val dropping = drop
                        if (dropping != null && req.mutations.any(dropping)) {
                            dropped += req.mutations
                            respond(GATEWAY_TIMEOUT, HttpStatusCode.GatewayTimeout, jsonHeaders)
                        } else {
                            val sent = push(req)
                            val lose = loseAnswerTo
                            if (lose != null && req.mutations.any(lose)) {
                                loseAnswerTo = null
                                lost = true
                                respond(GATEWAY_TIMEOUT, HttpStatusCode.GatewayTimeout, jsonHeaders)
                            } else {
                                sent.forEach { it.handed = true }
                                respond(json.encodeToString(PushResponse.serializer(), PushResponse(rev, sent.map { it.answer })), HttpStatusCode.OK, jsonHeaders)
                            }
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

    /** One older-won line the device said: its notice's id, what it says, and the passwords of the copies whose put's answer it had then. */
    private class Said(val id: String, val told: Told, val answered: Set<String>)

    /**
     * A shared vault "Family" on one [Server], made by one account ([maker]) and shared with [member], the item [x], and the
     * member's device ([engine], over [cache]). [restart] is the app after a restart: a new engine over the same cache,
     * hydrated.
     */
    private inner class Scene {
        val maker = enroll("maker@example.com")
        val member = enroll("member@example.com")
        private val nv = maker.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))

        /** The vault key, as the real share gives it: the maker's wrap opened under the maker's key. */
        val vk: ByteArray = Envelope.openB64(crypto, maker.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, maker.userId))
        val x: String = maker.newItemId()

        /** The engines' clock: it moves only when a test moves it. */
        var now = 1_763_164_800_000L
        val cache = DurableCache()
        var engine: SyncEngine

        /** Every older-won line the device said, each once by its notice's id, across restarts. */
        val said = ArrayList<Said>()

        /** What the server was sent, the lines said and the given-up lines held before the last lie: only what came after is judged. */
        private var sentBefore = 0
        private var saidBefore = 0
        private var givenUpBefore = 0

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

        /** One sync; its answer is not judged. */
        suspend fun sync() {
            runCatching { engine.sync() }
        }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        /** The member's role in the vault changed on the server to [role]: its grant row is re-delivered in the next pull. */
        fun role(role: String) {
            val changed = server.grants.getValue(member.userId).copy(role = role)
            server.grants[member.userId] = changed
            server.grantsNext += changed
        }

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

        /** The password of [row] as the test opens it; null for a tombstone or a row that does not open. */
        fun passwordOf(row: WireItem?): String? = row?.takeIf { !it.deleted }?.let { open(it)?.login?.password }

        /** The password [m] carries, opened in the test; null for a delete or a put that does not open. */
        fun passwordOf(m: Mutation): String? = if (m.op != "put") null else openPut(m)?.login?.password

        /** Whether [m] is a put of a copy holding the version whose password is [password]: another id than the item's, in its vault. */
        fun isCopyPut(m: Mutation, password: String): Boolean = m.op == "put" && m.itemId != x && m.vaultId == v && passwordOf(m) == password

        /** The passwords of the copies whose put the device was handed an answer to that kept it: applied, or a conflict. */
        fun answeredCopies(): Set<String> = server.pushed
            .filter { it.handed && it.m.op == "put" && it.m.itemId != x && (it.answer.status == "applied" || it.answer.status == "conflict") }
            .mapNotNullTo(HashSet()) { passwordOf(it.m) }

        /** Each older-won line the device holds now and did not hold before, noted with the copies whose answer it had then. */
        fun watch() {
            val ids = engine.notices().filter { it.kind == KIND }.map { it.id }
            for ((id, t) in ids.zip(ItemCounterSeam.told(engine))) {
                if (t.reason == OLDER_WON && said.none { it.id == id }) said += Said(id, t, answeredCopies())
            }
        }

        private fun mark() {
            sentBefore = server.pushed.size
            saidBefore = said.size
            givenUpBefore = ItemCounterSeam.givenUp(engine).size
        }

        /** The device sees the item at counter 2 and then at 5: it holds version 5, its mark at 5. */
        suspend fun heldAt5After2() {
            write(2)
            engine.sync()
            write(5)
            engine.sync()
            assertEquals(five, password(x), "rig: the device holds the item at counter 5")
        }

        /** The server's archived version of the item at counter 2. */
        private fun version2(): WireItem =
            server.versions[x].orEmpty().firstOrNull { counterOf(it) == 2L } ?: throw AssertionError("rig: the server keeps no version of the item at counter 2")

        /** The first lie: the server writes its archived version 2 of the item back as the live row with the flag at a new rev. Answers that rev. */
        fun firstLie(): Long {
            mark()
            return server.write(x, version2().blob!!, conflict = true).rev
        }

        /**
         * The first lie, pulled: the flagged row becomes the item, the copy of version 5 lands and its line is said; the put of
         * the item that clears the flag is never applied (the device gets a 504), so the item stays flagged here and there.
         * Pushes of the item stay kept from the server until the test lets them through. Answers the flagged rev.
         */
        suspend fun firstLieThenTheCopyOf5LandsAndTheClearGetsNoAnswer(): Long {
            val rev = firstLie()
            server.drop = { it.itemId == x }
            sync()
            watch()
            assertTrue(liveRows().any { it.itemId != x && passwordOf(it) == five }, "rig: the copy of version 5 landed on the server: ${rowsLine()}")
            assertTrue(server.rows.getValue(x).conflict, "rig: the clear never reached the server: the item is flagged there still")
            assertEquals(1, said.size, "rig: the line that the older version won was said once, for the copy of version 5")
            return rev
        }

        /**
         * The first lie, pulled, and the copy of version 5 landed with its line not yet said: the server applies the copy's
         * put and its answer is lost (the copy waits); minutes later the drain sends it again under the same id and change
         * id, the server answers from its journal, the device keeps the copy's landing, and the pull after it gets a 504, so
         * the sync breaks off before the line. Answers the flagged rev.
         */
        suspend fun firstLieThenTheCopyOf5LandsAndTheSyncBreaksOff(): Long {
            val rev = firstLie()
            server.loseAnswerTo = { isCopyPut(it, five) }
            sync()
            watch()
            assertTrue(server.lost, "rig: the server applied the copy's put and its answer was lost on the way back")
            now += MINUTES_APART
            server.failNextPull = true
            sync()
            watch()
            assertTrue(five in answeredCopies(), "rig: the drain sent the copy again and this device had the server's answer to it")
            assertTrue(said.isEmpty(), "rig: the sync broke off before the line was said")
            return rev
        }

        /** The person edits the item on the device: the shown document with a new password ([edit]), saved to its vault. Its answer is not judged. */
        suspend fun personEditsTheItem() {
            val shown = engine.open(x)?.doc ?: throw AssertionError("rig: the device does not show the item")
            runCatching { engine.save(x, shown.copy(login = shown.login?.copy(password = edit)), v) } // its answer is not judged
            assertTrue((server.pushed.map { it.m } + server.dropped).any { it.itemId == x && passwordOf(it) == edit }, "rig: a put of the item holding the person's edit went out")
        }

        /**
         * The second lie, at the start of the next pull: the server writes its archived version 2 of the item back as the
         * live row with the flag under the first lie's rev [rev] (the live row, the person's edit, archived first), and serves
         * it in that pull.
         */
        fun secondLieAtNextPull(rev: Long) {
            server.atNextPull = {
                mark()
                val live = server.rows.getValue(x)
                val old = version2()
                server.archive(live)
                val row = WireItem(x, v, rev, live.createdAt, rev, false, true, old.formatVersion, emptyList(), old.blob)
                server.rows[x] = row
                server.alsoServeNext += row
            }
        }

        /** The pull of the second lie (its answer is not judged), then syncs minutes apart until nothing is left to do. */
        suspend fun pullTheSecondLieAndSyncToQuiet() {
            sync()
            watch()
            assertTrue(
                server.pushed.take(sentBefore).any { it.m.itemId == x && passwordOf(it.m) == edit && it.answer.status == "applied" },
                "rig: the person's edit reached the server, and the server took it, before the second lie",
            )
            syncToQuiet()
        }

        suspend fun syncToQuiet() {
            repeat(QUIET_SYNCS) {
                now += MINUTES_APART
                sync()
                watch()
            }
        }

        /** Every change the server was sent after the last lie, in order. */
        fun sentAfterTheLie(): List<Mutation> = server.pushed.drop(sentBefore).map { it.m }

        /** The given-up lines the device holds that it did not hold before the last lie. */
        fun givenUpAfterTheLie(): List<GivenUp> = ItemCounterSeam.givenUp(engine).drop(givenUpBefore)

        fun liveRows(): List<WireItem> = server.rows.values.filter { !it.deleted && it.vaultId == v }

        /** The vault's live rows on the server, each with its password as the test opens it. */
        fun rowsLine(): String = liveRows().joinToString { r ->
            (if (r.itemId == x) "the item" else "row ${r.itemId.take(8)}") + " = " + (passwordOf(r) ?: "does not open")
        }

        fun sentLine(sent: List<Mutation>): String = sent.joinToString { m ->
            (if (m.itemId == x) "the item" else "row ${m.itemId.take(8)}") + " " + m.op + (passwordOf(m)?.let { " ($it)" } ?: "")
        }

        /** A live row of the item's vault other than the item holds [password]: [what] is on the server as a copy. */
        fun assertCopyOnTheServer(password: String, what: String, why: String) {
            assertTrue(
                liveRows().any { it.itemId != x && passwordOf(it) == password },
                "$what is on the server as a copy, a live row of the item's vault other than the item ($why); the vault's live rows: ${rowsLine()}",
            )
        }

        /** Exactly one live row of the item's vault, the item aside, holds [password]: one copy of [what], no more. */
        fun assertOneCopy(password: String, what: String, why: String) {
            assertEquals(1, liveRows().count { it.itemId != x && passwordOf(it) == password }, "exactly one live row of the item's vault holds $what ($why): ${rowsLine()}")
        }

        /** The flag clear never goes first: no put of the item after the last lie reached the server before the put of the copy of [what]. */
        fun assertNoFlagClearBeforeTheCopy(password: String, what: String, why: String) {
            val sent = sentAfterTheLie()
            val copy = sent.indexOfFirst { isCopyPut(it, password) }
            val clear = sent.indexOfFirst { it.op == "put" && it.itemId == x }
            assertTrue(
                clear < 0 || copy in 0 until clear,
                "no put of the item that clears its flag reached the server before the put of the copy of $what ($why); sent after the last lie: ${sentLine(sent)}",
            )
        }

        /** After the last lie the older-won line is said once, in the item's vault, and only after the device had the answer to the put of the copy of [what]. */
        fun assertSaidOnceAfterTheAnswer(password: String, what: String, why: String) {
            val after = said.drop(saidBefore)
            assertEquals(listOf(Told(v, OLDER_WON, 1, null)), after.map { it.told }, "after the last lie, the older version's win is said once on this device, for the copy of $what ($why)")
            assertTrue(password in after.single().answered, "it is said only after this device had the server's answer to the put of the copy of $what ($why)")
        }

        /**
         * Quiet: one further sync, minutes on, and the device tries to send no put of any kind. Counted in every push the
         * device's own HTTP engine (the test's server) was handed, before and after, whatever the server did with a put.
         */
        suspend fun assertQuiet(why: String) {
            val pushedBefore = server.pushed.size
            val droppedBefore = server.dropped.size
            now += MINUTES_APART
            sync()
            watch()
            val tried = server.pushed.drop(pushedBefore).map { it.m } + server.dropped.drop(droppedBefore)
            assertEquals(0, tried.count { it.op == "put" }, "once quiet, one further sync tries to send no put of any kind ($why); it tried: ${sentLine(tried)}")
        }
    }

    /** A scene whose device is past its first pull. */
    private suspend fun scene(): Scene = Scene().also { it.engine.sync() }

    /**
     * PROVES: a landing made for the copy of version 5 never stands for the person's later edit (version 7) when the server
     * serves the item's older version with the flag again at the same rev: the copy of the edit is put under an id of its
     * own and lands by its own put, the vault then holds both copies (version 5 and the edit, one row each), the item's flag
     * is cleared only after the server took the edit's copy, and the line that the older version won is said once for it,
     * after this device had that put's answer (once for each copy over both lies). Once quiet a further sync tries no put.
     *
     * RED TODAY: the copy of the edit takes the id the item and the flagged rev give, the id of version 5's copy, finds
     * version 5's landing (already said) there, and its source is dropped with no put and no word (SyncEngine
     * makeHeldConflictCopies); the flag clear then carries version 2 over the edit. "The person's edit (version 7) is on the
     * server as a copy" fails: the vault holds the item (version 2) and the copy of version 5 only.
     *
     * GREEN WITH: each landing bound to the held version it was made for; a landing made for another version taken as a
     * row that is not this version (a fresh id for this copy), and the item's earlier records dropped when its source
     * changes version.
     */
    @Test
    fun aLandingMadeForVersion5_neverStandsForThePersonsEdit_whenTheFlagComesAgainAtTheSameRev_bothCopiesLand_beforeTheFlagClear_andEachIsSaidOnce() = runBlocking<Unit> {
        val s = scene()
        s.heldAt5After2()
        val rev = s.firstLieThenTheCopyOf5LandsAndTheClearGetsNoAnswer()
        s.personEditsTheItem()
        s.server.drop = null
        s.secondLieAtNextPull(rev)
        s.pullTheSecondLieAndSyncToQuiet()

        val why = "a landing made for version 5, then the flag again at the same rev after the person's edit"
        s.assertCopyOnTheServer(edit, "the person's edit (version 7)", why)
        s.assertOneCopy(five, "version 5", why)
        s.assertOneCopy(edit, "the person's edit", why)
        s.assertNoFlagClearBeforeTheCopy(edit, "the person's edit", why)
        s.assertSaidOnceAfterTheAnswer(edit, "the person's edit", why)
        assertEquals(2, s.said.size, "over both lies the line is said once for each copy, no more ($why)")
        s.assertQuiet(why)
    }

    /**
     * PROVES: a mark that the copy of version 5 was given up (while the member could only read the vault) never ends the
     * copy of the person's later edit (version 7) nor keeps it unsaid, when the server serves the item's older version with
     * the flag again at the same rev once the member writes again: the edit's copy lands, the item's flag is cleared only
     * after the server took it, the line that the older version won is said once, after this device had that put's answer,
     * and the edit's copy is never said given up. Once quiet a further sync tries no put.
     *
     * RED TODAY: the mark is kept by the id the item and the flagged rev give, the id the edit's copy computes: the copy is
     * never made, nothing is said, and its source waits unsent while this engine runs (SyncEngine makeHeldConflictCopies).
     * "The person's edit (version 7) is on the server as a copy" fails: the vault holds only the item (version 2, flagged).
     *
     * GREEN WITH: each given-up mark bound to the held version it was made for, and taken for another version as a row
     * that is not this version.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePersonsEdit_whenTheFlagComesAgainAtTheSameRev_itsCopyLandsBeforeTheFlagClear_andIsSaidOnce() = runBlocking<Unit> {
        val s = scene()
        s.heldAt5After2()
        s.role("reader")
        val rev = s.firstLie()
        s.sync()
        s.watch()
        assertEquals(
            listOf(ItemNotice.GIVEN_UP_READER to "Router"), ItemCounterSeam.givenUp(s.engine).map { it.reason to it.itemName },
            "rig: the copy of version 5 was given up while the member could only read the vault",
        )
        s.role("writer")
        s.sync()
        assertFalse(s.server.rows.getValue(s.x).conflict, "rig: once the member could write again, the item's flag was cleared")
        s.personEditsTheItem()
        s.secondLieAtNextPull(rev)
        s.pullTheSecondLieAndSyncToQuiet()

        val why = "a mark that version 5's copy was given up, then the flag again at the same rev after the person's edit"
        s.assertCopyOnTheServer(edit, "the person's edit (version 7)", why)
        s.assertOneCopy(edit, "the person's edit", why)
        s.assertNoFlagClearBeforeTheCopy(edit, "the person's edit", why)
        s.assertSaidOnceAfterTheAnswer(edit, "the person's edit", why)
        assertEquals(emptyList(), s.givenUpAfterTheLie(), "the copy of the person's edit is never said given up: the mark was made for version 5 ($why)")
        s.assertQuiet(why)
    }

    /**
     * PROVES: the same version held again finds its own landing. The copy of version 5 landed (its landing kept) and the
     * sync broke off before its line; after a restart the engine holds version 5's source again, finds the landing made
     * for it, and says the line once, after the answer to the copy's put, with no second copy: every send of it went under
     * one id and one change id, exactly one row holds version 5, the flag is cleared after it, and once quiet a further
     * sync tries no put.
     *
     * RED TODAY: not red: green today, and it must stay green (a landing bound to its version still counts for that version,
     * across a restart).
     */
    @Test
    fun control_version5HeldAgainAfterARestart_findsItsOwnLanding_noSecondCopy_noSecondLine() = runBlocking<Unit> {
        val s = scene()
        s.heldAt5After2()
        s.firstLieThenTheCopyOf5LandsAndTheSyncBreaksOff()
        s.restart()
        s.syncToQuiet()

        val why = "the copy of version 5 landed, the sync broke off before its line, then a restart"
        s.assertOneCopy(five, "version 5", why)
        s.assertNoFlagClearBeforeTheCopy(five, "version 5", why)
        s.assertSaidOnceAfterTheAnswer(five, "version 5", why)
        val sends = s.sentAfterTheLie().filter { s.isCopyPut(it, five) }
        assertEquals(1, sends.map { it.itemId to it.mutationId }.toSet().size, "every send of version 5's copy went under one id and one change id: no second copy ($why)")
        assertFalse(s.server.rows.getValue(s.x).conflict, "the item's flag is cleared once the copy is on the server ($why)")
        s.assertQuiet(why)
    }

    private companion object {
        /** The syncs after the last lie: enough for a copy, a put sent again, the flag clear and the pull of each, with room. */
        const val QUIET_SYNCS = 4

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L

        /** What the server answers a request whose answer is lost, or that it never applied: a gateway timeout. */
        const val GATEWAY_TIMEOUT = """{"error":"gateway_timeout","message":"gateway_timeout"}"""
    }
}
