package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ItemCopy
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.client.items.ConflictCopyFiles
import io.silencelen.andvari.core.client.items.ItemCounterSeam
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.counterIn
import io.silencelen.andvari.core.client.items.sealWithCounter
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AttachmentMeta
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync engine's copy of the newer version it held, when the server serves an older version of the item with the
 * conflict flag: a conflict-copy job of its own road (held-newer), with its files or without, put directly. Taken only
 * once it landed; then said once, its source dropped and the flag cleared above the archived versions. A refusal, a fault
 * or a file that does not come waits for the next drain; a vault this account now only reads or no longer has, or a
 * record that does not open, gives it up, and nothing makes it again. A server of the test's own keeps old versions and
 * files, and can serve the member's grant again with another role or as removed.
 */
class SyncEngineHeldCopyKeepsTheNewerVersionTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    private fun itemAt(n: Long, files: List<AttachmentRef> = emptyList()) =
        ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = passwordAt(n)), attachments = files)

    private fun passwordAt(n: Long) = "password at $n"

    /** A cache that says it is kept on disk. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    private class Server(val vault: WireVault) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        val rows = LinkedHashMap<String, WireItem>()
        val versions = HashMap<String, MutableList<WireItem>>()
        val grants = HashMap<String, WireGrant>()
        val pushed = ArrayList<Mutation>()
        val files = HashMap<String, ByteArray>()

        /** A download of one of these files is refused with this status. */
        val faulty = HashMap<String, Int>()

        /** Every file asked for, in order. */
        val downloads = ArrayList<String>()

        /** A reason to refuse a row with, per mutation; null takes it. */
        var rejectIf: ((Mutation) -> String?)? = null

        /** The member's grant is served again with each sync from a cursor (its role changed). */
        var grantAgain = false

        /** The vault is no longer the member's: each sync from a cursor serves it as a removed grant, and none of its rows. */
        var removed = false

        fun archive(prev: WireItem?) {
            if (prev?.blob == null) return
            versions.getOrPut(prev.itemId) { ArrayList() }.add(0, prev)
        }

        fun write(itemId: String, blob: String, conflict: Boolean = false, fileIds: List<String> = emptyList()): WireItem {
            val prev = rows[itemId]
            archive(prev)
            val r = ++rev
            val row = WireItem(itemId, vault.vaultId, r, prev?.createdAt ?: r, r, false, conflict, 1, fileIds, blob)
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
                val up = m.item!!
                val conflict = prev != null && (m.baseItemRev < prev.rev || prev.deleted)
                archive(prev)
                val r = ++rev
                rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: r, r, false, conflict && prev?.deleted != true, up.formatVersion, up.attachmentIds, up.blob)
                if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
            }
            return PushResponse(rev, results)
        }

        fun sync(userId: String, since: Long): SyncResponse = when {
            since == 0L -> SyncResponse(rev, true, listOf(vault), listOfNotNull(grants[userId]), rows.values.toList(), emptyList())
            removed -> SyncResponse(rev, false, emptyList(), emptyList(), emptyList(), listOf(vault.vaultId))
            else -> SyncResponse(rev, false, emptyList(), if (grantAgain) listOfNotNull(grants[userId]) else emptyList(), rows.values.filter { it.rev > since }, emptyList())
        }

        fun api(userId: String): AndvariApi {
            val engine = MockEngine { req ->
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                fun refuse(status: Int, code: String) = respond("""{"error":"$code","message":"$code"}""", HttpStatusCode.fromValue(status), jsonHeaders)
                val path = req.url.encodedPath
                val versionsOf = Regex("/api/v1/items/([^/]+)/versions").matchEntire(path)
                when {
                    path == "/api/v1/sync" -> ok(json.encodeToString(SyncResponse.serializer(), sync(userId, req.url.parameters["since"]?.toLong() ?: 0L)))
                    path == "/api/v1/sync/push" ->
                        ok(json.encodeToString(PushResponse.serializer(), push(json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()))))
                    versionsOf != null -> {
                        val id = versionsOf.groupValues[1]
                        val list = versions[id].orEmpty().map { ItemVersion(it.rev, it.blob!!, it.formatVersion, it.updatedAt) }
                        ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(id, list)))
                    }
                    path.startsWith("/api/v1/attachments/") && req.method.value == "POST" -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        val body = req.body.toByteArray().copyOf()
                        files[id] = body
                        ok(json.encodeToString(AttachmentMeta.serializer(), AttachmentMeta(id, req.url.parameters["itemId"].orEmpty(), req.url.parameters["vaultId"].orEmpty(), body.size.toLong(), "", 0)))
                    }
                    path.startsWith("/api/v1/attachments/") -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        downloads += id
                        val fault = faulty[id]
                        val body = files[id]
                        when {
                            fault != null -> refuse(fault, "unavailable")
                            body == null -> refuse(403, "no_grant")
                            else -> respond(body.copyOf(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                        }
                    }
                    else -> refuse(404, "not_found")
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Device(val account: Account, var engine: SyncEngine, val cache: VaultCache) {
        fun told(): List<Told> = ItemCounterSeam.told(engine)
        fun notices(kind: String): List<ItemNotice> = engine.conflictCopyNotices().filter { it.kind == kind }
        fun waiting(): List<ItemNotice> = notices(ItemNotice.CONFLICT_COPY_WAITS)
        fun givenUp(): List<ItemNotice> = notices(ItemNotice.CONFLICT_COPY_GIVEN_UP)
        suspend fun sync() {
            runCatching { engine.sync() }
        }
    }

    private class Played(val x: String, val flagged: WireItem)

    /** The shared vault "Family" of an owner, written by the owner, read and written by one member, on one [Server]. */
    private inner class Bed {
        val owner = enroll("owner@example.com")
        val member = enroll("member@example.com")
        private val nv = owner.buildCreateSharedVault("Family")
        val v: String = nv.vaultId
        val server = Server(WireVault(v, "shared", 2, nv.request.metaBlob, 0))
        val vk: ByteArray = Envelope.openB64(crypto, owner.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, owner.userId))
        val grant = WireGrant(v, member.userId, "writer", Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId)), 3, null)

        init {
            server.grants[member.userId] = grant
        }

        /** The engines' clock: it moves only when a test moves it. */
        var now = 1_763_164_800_000L

        /** The time between two runs of a held copy that does not land. */
        fun aMinuteOn() {
            now += ConflictCopyFiles.HeldRuns.SPACING_MS
        }

        /** The member's device over [cache], past its first pull. */
        suspend fun device(cache: VaultCache = DurableCache()): Device {
            cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
            val engine = SyncEngine(server.api(member.userId), member, cache, clock = { now })
            engine.sync()
            return Device(member, engine, cache)
        }

        /** The app after a restart: a new engine over the device's cache, hydrated. */
        fun restart(d: Device) {
            d.engine = SyncEngine(server.api(member.userId), member, d.cache, clock = { now }).also { it.hydrate() }
        }

        fun file(name: String, size: Int = 1_500): AttachmentRef {
            val plain = ByteArray(size) { (it * 7 + name.length).toByte() }
            val key = crypto.randomBytes(32)
            val id = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
            val e = Attachments.encrypt(crypto, key, plain.copyOf())
            server.files[id] = e.header + e.ciphertext
            return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
        }

        fun write(itemId: String, n: Long, k: Long, files: List<AttachmentRef> = emptyList()): WireItem =
            server.write(itemId, sealWithCounter(crypto, vk, v, itemId, itemAt(n, files), k.toString()), fileIds = files.map { it.id })

        fun replay(itemId: String, k: Long, conflict: Boolean = false): WireItem {
            val old = server.versions[itemId].orEmpty().firstOrNull { counterOf(it) == k } ?: throw AssertionError("rig: no version at $k")
            return server.write(itemId, old.blob!!, conflict, old.attachmentIds)
        }

        fun counterOf(row: WireItem): Long? = counterIn(crypto, vk, v, row.itemId, row.formatVersion, row.blob!!)

        fun open(row: WireItem): ItemDoc = Json { ignoreUnknownKeys = true }.decodeFromString(
            ItemDoc.serializer(), Envelope.openB64(crypto, vk, row.blob!!, Ad.item(v, row.itemId, row.formatVersion)).decodeToString(),
        )

        fun openPut(m: Mutation): ItemDoc = open(WireItem(m.itemId, v, 0, 0, 0, false, false, m.item!!.formatVersion, emptyList(), m.item!!.blob))

        fun putsOf(itemId: String): List<Mutation> = server.pushed.filter { it.itemId == itemId && it.op == "put" }

        fun copyPuts(x: String): List<Mutation> = server.pushed.filter { it.itemId != x && it.op == "put" }

        fun copiesOf(itemId: String): List<WireItem> = server.rows.values.filter { !it.deleted && it.itemId != itemId }

        fun newer(x: String): List<WireItem> = copiesOf(x).filter { runCatching { open(it).login?.password }.getOrNull() == passwordAt(5) }

        /**
         * An item [d] saw at counter 3 and then at 5, the newer version naming [files]; then the server writes version 3 back
         * as the live row with the conflict flag. [arm] runs before [d] pulls that row.
         */
        suspend fun play(d: Device, files: List<AttachmentRef> = emptyList(), arm: (String) -> Unit = {}): Played {
            val x = owner.newItemId()
            write(x, 3, 3)
            d.engine.sync()
            write(x, 5, 5, files)
            d.engine.sync()
            val flagged = replay(x, 3, conflict = true)
            arm(x)
            d.sync()
            return Played(x, flagged)
        }

        fun assertFlagClearedAboveTheArchivedVersions(x: String) {
            val row = server.rows.getValue(x)
            assertFalse(row.conflict, "the flag is cleared")
            assertEquals(6L, counterOf(row), "by a seal above every archived version (the highest is 5)")
            val puts = server.pushed.filter { it.op == "put" }.map { it.itemId }
            assertTrue(puts.indexOfFirst { it != x } in 0 until puts.indexOf(x), "the copy landed before the flag was cleared: $puts")
        }
    }

    private fun filled(key: CopyKey, vararg values: String): String {
        var t = key.english
        values.forEachIndexed { i, s -> t = t.replace("{$i}", s) }
        return t
    }

    @Test
    fun aHeldCopyWithoutFiles_landsThroughTheJob_isSaidOnce_itsSourceDropped_andTheFlagClearedAboveTheArchivedVersions() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val p = bed.play(d)
        val copy = bed.copiesOf(p.x).single()
        assertEquals(passwordAt(5), bed.open(copy).login?.password, "the copy holds the newer version this device held")
        assertEquals(0L, bed.copyPuts(p.x).single().baseItemRev, "put directly, as a new item")
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told())
        assertNull(d.cache.itemCopySource(p.x), "the source is dropped once the copy landed")
        bed.assertFlagClearedAboveTheArchivedVersions(p.x)
        d.sync()
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told(), "said once")
        assertEquals(1, bed.copyPuts(p.x).size, "made once")
    }

    @Test
    fun aHeldCopyWithAFileTheServerNoLongerHolds_landsWithoutIt_withTheHeldNewerLeftOutLine_andNoOlderWon() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.files.remove(lease.id) }
        val copy = bed.copiesOf(p.x).single()
        assertTrue(bed.open(copy).attachments.isEmpty(), "the copy names no file the server no longer holds")
        val leftOut = d.notices(ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT).single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, leftOut.road)
        assertEquals(listOf("lease.pdf"), leftOut.fileNames)
        val tail = CopyKey.NOTICE_CONFLICT_COPY_GONE_ONE.english
            .replace(CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX.english, CopyKey.NOTICE_CONFLICT_COPY_LEFT_OUT_PREFIX_HELD_NEWER.english)
        assertEquals(tail.replace("{0}", "Router").replace("{1}", "lease.pdf"), ContentCopy.notice(leftOut).first)
        assertTrue(d.told().none { it.reason == OLDER_WON }, "told by its own line, not older-won")
        assertNull(d.cache.itemCopySource(p.x))
        bed.assertFlagClearedAboveTheArchivedVersions(p.x)
    }

    @Test
    fun aFileTheServerFailsOn_keepsTheCopyWaiting_theMarkAndTheSourceStay_onlyTheWaitingLineIsSaid_andTheNextDrainLandsIt() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        var before = emptySet<ItemNotice>()
        val p = bed.play(d, listOf(lease)) {
            bed.server.faulty[lease.id] = 500
            before = d.engine.conflictCopyNotices().toSet()
        }
        assertTrue(bed.copiesOf(p.x).isEmpty(), "no copy yet")
        assertTrue(bed.server.rows.getValue(p.x).conflict, "the mark stays")
        assertTrue(bed.putsOf(p.x).isEmpty(), "no flag clear while the copy waits")
        assertNotNull(d.cache.itemCopySource(p.x), "the source stays")
        assertTrue(d.told().isEmpty(), "older-won is not said before the copy lands")
        val said = d.engine.conflictCopyNotices().filter { it !in before }
        assertEquals(listOf(ItemNotice.CONFLICT_COPY_WAITS), said.map { it.kind }, "nothing but the waiting line")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, said.single().road)
        assertFalse(said.single().memoryOnly, "a durable cache keeps it")

        bed.server.faulty.clear()
        bed.aMinuteOn()
        d.sync()
        val file = bed.open(bed.copiesOf(p.x).single()).attachments.single()
        assertEquals("lease.pdf", file.name)
        assertFalse(file.id == lease.id, "the copy's file is its own")
        assertTrue(bed.server.files.containsKey(file.id), "and is on the server")
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told(), "said once it landed")
        assertNull(d.cache.itemCopySource(p.x))
        assertTrue(d.waiting().isEmpty(), "the waiting line goes")
        bed.assertFlagClearedAboveTheArchivedVersions(p.x)
    }

    @Test
    fun aRefusedCopyPut_evenOneThatCanNeverPass_waits_isTriedAgainAtTheNextDrain_andOlderWonIsNotSaid() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val p = bed.play(d) { x -> bed.server.rejectIf = { m -> if (m.op == "put" && m.itemId != x) "item_too_large" else null } }
        assertEquals(1, bed.copyPuts(p.x).size, "tried")
        assertNotNull(d.cache.itemCopySource(p.x), "the source stays: the held copy may be the only copy of that version")
        assertTrue(bed.server.rows.getValue(p.x).conflict, "the mark stays")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, d.waiting().single().road, "it waits, and says so")
        assertTrue(d.givenUp().isEmpty(), "never given up for a refusal on this road")

        bed.aMinuteOn()
        d.sync()
        assertEquals(2, bed.copyPuts(p.x).size, "tried again at the next drain")
        assertTrue(d.told().none { it.reason == OLDER_WON }, "never said while it is not on the server")

        bed.server.rejectIf = null
        bed.aMinuteOn()
        d.sync()
        assertEquals(passwordAt(5), bed.open(bed.copiesOf(p.x).single()).login?.password)
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told())
        bed.assertFlagClearedAboveTheArchivedVersions(p.x)
    }

    @Test
    fun aVaultTurnedReaderOnly_asTheNextPullShowsIt_givesTheCopyUp_dropsItsSource_andNoLaterSyncMakesIt() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.faulty[lease.id] = 500 }
        assertEquals(1, d.waiting().size, "rig: the copy waits")

        bed.server.grants[bed.member.userId] = bed.grant.copy(role = "reader", rev = bed.grant.rev + 1)
        bed.server.grantAgain = true
        d.sync()
        assertNull(d.cache.itemCopySource(p.x), "the source is dropped with the job")
        val n = d.givenUp().single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_READER, n.reason)
        assertEquals(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER, "Router"), ContentCopy.notice(n).first)
        assertTrue(d.cache.clientStates("sync.ccjob.").isEmpty(), "no record of the job is left")

        bed.server.grants[bed.member.userId] = bed.grant.copy(rev = bed.grant.rev + 2)
        bed.server.faulty.clear()
        d.sync()
        d.sync()
        assertTrue(bed.newer(p.x).isEmpty(), "no later sync makes the copy")
        assertEquals(1, d.givenUp().size, "said once")
    }

    @Test
    fun aVaultThatWent_givesTheCopyUp_inTheGoneForm_itsSourceDropped() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.faulty[lease.id] = 500 }
        assertEquals(1, d.waiting().size, "rig: the copy waits")

        bed.server.removed = true
        d.sync()
        d.sync()
        val n = d.givenUp().single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_GONE, n.reason)
        assertTrue(ContentCopy.notice(n).first in setOf(filled(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE, "Router"), CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_GONE_UNKNOWN.english))
        assertNull(d.cache.itemCopySource(p.x), "the source is dropped")
        assertTrue(d.cache.clientStates("sync.ccjob.").isEmpty(), "no record of the job is left")
    }

    @Test
    fun aHeldCopysRecordThatDoesNotOpen_isGivenUpByTheRoadKeptBesideIt_inTheUnreadableForm_itsItemNotKnown() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.faulty[lease.id] = 500 }
        val (recordKey, _) = d.cache.clientStates("sync.ccjob.").single()
        val roadKey = "sync.ccroad." + recordKey.removePrefix("sync.ccjob.")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, d.cache.clientState(roadKey), "only whether it is a held-newer copy's, in the clear beside it")
        d.cache.setClientState(recordKey, Bytes.toB64(ByteArray(80) { 1 }))
        bed.restart(d)
        d.sync()
        val n = d.givenUp().single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, n.road)
        assertEquals(ItemNotice.GIVEN_UP_UNREADABLE, n.reason)
        assertNull(n.itemName, "nothing about the item is known")
        assertEquals(CopyKey.NOTICE_CONFLICT_COPY_GIVEN_UP_HELD_NEWER_UNKNOWN.english, ContentCopy.notice(n).first)
        assertNull(d.cache.itemCopySource(p.x), "its held version goes with it")
        assertNull(d.cache.clientState(recordKey))
        assertNull(d.cache.clientState(roadKey), "and what was kept beside it")

        bed.server.faulty.clear()
        d.sync()
        d.sync()
        assertTrue(bed.newer(p.x).isEmpty(), "nothing makes the copy again")
    }

    @Test
    fun aRestartWhileTheCopyWaits_resumesTheJob_inTheKeptForm_andItLands() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.faulty[lease.id] = 500 }
        bed.restart(d)
        d.sync()
        val w = d.waiting().single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, w.road)
        assertFalse(w.memoryOnly)
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_KEPT_ONE.english,
            ContentCopy.notice(w).first,
        )
        bed.server.faulty.clear()
        bed.aMinuteOn()
        d.sync()
        assertEquals("lease.pdf", bed.open(bed.copiesOf(p.x).single()).attachments.single().name)
        assertEquals(listOf(Told(bed.v, OLDER_WON, 1, null)), d.told())
        bed.assertFlagClearedAboveTheArchivedVersions(p.x)
    }

    @Test
    fun aCopyWaitingOverACacheInMemory_saysTheMemoryOnlyForm() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device(InMemoryVaultCache())
        val lease = bed.file("lease.pdf")
        val p = bed.play(d, listOf(lease)) { bed.server.faulty[lease.id] = 500 }
        val w = d.waiting().single()
        assertEquals(ItemNotice.ROAD_HELD_NEWER, w.road)
        assertTrue(w.memoryOnly, "a cache in memory does not outlive the app")
        assertEquals(
            filled(CopyKey.NOTICE_CONFLICT_COPY_WAITS_HELD_NEWER_ONE, "Router", "Family") + " " + CopyKey.NOTICE_CONFLICT_COPY_WAITS_MEMORY_ONE.english,
            ContentCopy.notice(w).first,
        )
        bed.server.faulty.clear()
        bed.aMinuteOn()
        d.sync()
        assertEquals(passwordAt(5), bed.open(bed.copiesOf(p.x).single()).login?.password)
    }

    /** The copy's two kept bodies, each put under the other's name: both are misfiled. */
    private fun misfileTheBodies(d: Device) {
        val kept = d.cache.clientStates("sync.ccbody.")
        assertEquals(2, kept.size, "rig: a body is kept for each of the copy's two files")
        d.cache.setClientState(kept[0].first, kept[1].second)
        d.cache.setClientState(kept[1].first, kept[0].second)
    }

    @Test
    fun aBodyMisfiledAtEveryTry_isMadeAgainOnlyAtTheSpacedRuns_andAfterFiveFailedRunsInARow_onlyAtTheResyncOrAnUnlock() = runBlocking<Unit> {
        val bed = Bed()
        val d = bed.device()
        val lease = bed.file("lease.pdf")
        val keys = bed.file("keys.txt", 900)
        // The copy's put is refused at every try.
        val p = bed.play(d, listOf(lease, keys)) { x -> bed.server.rejectIf = { m -> if (m.op == "put" && m.itemId != x) "item_too_large" else null } }
        assertEquals(setOf(lease.id, keys.id), bed.server.downloads.toSet(), "rig: the first run read both files")
        misfileTheBodies(d)
        var runs = 1
        suspend fun next(after: Long, runsThen: Boolean, why: String) {
            bed.now += after
            d.sync()
            if (runsThen) {
                runs++
                misfileTheBodies(d)
            }
            assertEquals(runs, bed.copyPuts(p.x).size, why)
            assertEquals(2 * runs, bed.server.downloads.size, "$why: each run makes both misfiled bodies again from their sources, and only a run")
        }
        next(30_000L, false, "no run half a minute after the last")
        next(30_000L, true, "a run a minute after the last")
        for (n in 3..5) next(ConflictCopyFiles.HeldRuns.SPACING_MS, true, "run $n, a minute after the last")
        repeat(4) { next(ConflictCopyFiles.HeldRuns.SPACING_MS, false, "after five failed runs in a row, none a minute later") }
        next(ConflictCopyFiles.HeldRuns.SPACING_MS, true, "the resync, five minutes after the last run, runs it")
        next(ConflictCopyFiles.HeldRuns.SPACING_MS, false, "and the wait for the next resync starts again")

        bed.restart(d)
        d.sync()
        assertEquals(runs + 1, bed.copyPuts(p.x).size, "an unlock runs it at once")
        assertEquals(2 * (runs + 1), bed.server.downloads.size)
        assertTrue(d.givenUp().isEmpty(), "never given up")
        assertEquals(ItemNotice.ROAD_HELD_NEWER, d.waiting().single().road, "it still waits")
        assertTrue(bed.copiesOf(p.x).isEmpty(), "and never landed")
        assertNotNull(d.cache.itemCopySource(p.x), "the newer version is still held")
    }

    private class KeptDeleted(val bed: Bed, val d: Device, val x: String, val onBoth: AttachmentRef, val onlyKept: AttachmentRef)

    /**
     * An item seen at 3 naming one file, then at 5 naming a second file too, deleted elsewhere, and then its version at 3
     * served live again: this device keeps it deleted.
     */
    private suspend fun keptDeletedWithFiles(): KeptDeleted {
        val bed = Bed()
        val d = bed.device()
        val onBoth = bed.file("lease.pdf")
        val onlyKept = bed.file("keys.txt", 900)
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3, listOf(onBoth))
        d.engine.sync()
        bed.write(x, 5, 5, listOf(onBoth, onlyKept))
        d.engine.sync()
        bed.server.delete(x)
        d.engine.sync()
        bed.replay(x, 3)
        d.engine.sync()
        assertNull(d.engine.open(x), "rig: the older version served live again stays deleted")
        return KeptDeleted(bed, d, x, onBoth, onlyKept)
    }

    private suspend fun restore(k: KeptDeleted) = runCatching { k.d.engine.restoreDeleted(k.x, k.bed.v, itemAt(5, listOf(k.onBoth, k.onlyKept))) }

    @Test
    fun aRestoreOfAnItemKeptDeleted_keepsTheLiveRowsFileUnasked_andAFileOnlyTheKeptVersionNames_whenTheServerServesIt() = runBlocking<Unit> {
        val k = keptDeletedWithFiles()
        // The live row's file is never asked for: a download of it would fail.
        k.bed.server.faulty[k.onBoth.id] = 500
        assertTrue(restore(k).isSuccess)
        assertEquals(listOf(k.onBoth.id, k.onlyKept.id), k.bed.openPut(k.bed.putsOf(k.x).single()).attachments.map { it.id })
        assertEquals(0, k.d.engine.keptDeletedFilesLeftOut)
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_leavesOutAndCountsAFileTheServerNoLongerHolds() = runBlocking<Unit> {
        val k = keptDeletedWithFiles()
        k.bed.server.files.remove(k.onlyKept.id)
        assertTrue(restore(k).isSuccess)
        assertEquals(listOf(k.onBoth.id), k.bed.openPut(k.bed.putsOf(k.x).single()).attachments.map { it.id }, "left out")
        assertEquals(1, k.d.engine.keptDeletedFilesLeftOut, "and counted")
    }

    @Test
    fun aRestoreOfAnItemKeptDeleted_stopsOnAnyOtherAnswerForAFile_andQueuesNothing() = runBlocking<Unit> {
        val k = keptDeletedWithFiles()
        k.bed.server.faulty[k.onlyKept.id] = 500
        assertTrue(restore(k).isFailure, "the restore stops")
        assertTrue(k.bed.putsOf(k.x).isEmpty(), "nothing is sent")
        assertTrue(k.d.cache.pending().none { it.itemId == k.x }, "nothing is queued")
    }

    /**
     * An item kept deleted whose kept version names two files its live row does not, [gone] of them no longer held by the
     * server, restored from the trash: what the session says for it ([io.silencelen.andvari.core.app.SessionController]'s
     * restore from the trash says this engine's count of the files left out this way).
     */
    private suspend fun restoredFromTheTrash(gone: Int): String {
        val bed = Bed()
        val d = bed.device()
        val files = listOf(bed.file("lease.pdf"), bed.file("keys.txt", 900))
        val x = bed.owner.newItemId()
        bed.write(x, 3, 3)
        d.engine.sync()
        bed.write(x, 5, 5, files)
        d.engine.sync()
        bed.server.delete(x)
        d.engine.sync()
        bed.replay(x, 3)
        d.engine.sync()
        assertNull(d.engine.open(x), "rig: the older version served live again stays deleted")
        for (f in files.take(gone)) bed.server.files.remove(f.id)
        d.engine.restoreDeleted(x, bed.v, itemAt(5, files))
        assertEquals(gone, d.engine.keptDeletedFilesLeftOut, "rig: the files left out")
        return ItemCopy.trashRestored(d.engine.keptDeletedFilesLeftOut)
    }

    @Test
    fun aRestoreFromTheTrash_thatLeftFilesOut_saysHowMany_oneOrMany_andOneThatLeftNoneOut_saysItWasRestored() = runBlocking<Unit> {
        assertEquals(ItemCopy.TRASH_RESTORED, restoredFromTheTrash(gone = 0))
        assertEquals(ItemCopy.TRASH_RESTORED_FILES_LEFT_OUT_ONE, restoredFromTheTrash(gone = 1))
        assertEquals(ItemCopy.TRASH_RESTORED_FILES_LEFT_OUT_MANY.replace("{0}", "2"), restoredFromTheTrash(gone = 2))
    }

    // ==== the twins name the item alike in the replay notice ====

    /** Each replay notice the device holds, as its reason and the item it names. */
    private fun Device.named(): List<Pair<String?, String?>> = engine.notices().filter { it.kind == ItemCounterSeam.KIND }.map { it.reason to it.itemName }

    /**
     * One item in each of keep-held (an older version served without the flag), keep-deleted (an older version of an
     * item deleted here served live) and older-won (an older version served with the flag, the newer one held here saved
     * as a copy): the notice names the item, as the item engine's does (ItemEngineHeldCopyKeepsTheNewerVersionTest).
     */
    @Test
    fun theReplayNotice_namesTheOneItem_forKeepHeld_keepDeleted_andOlderWon() = runBlocking<Unit> {
        run {
            val bed = Bed()
            val d = bed.device()
            val x = bed.owner.newItemId()
            bed.write(x, 3, 3)
            d.engine.sync()
            bed.write(x, 5, 5)
            d.engine.sync()
            bed.replay(x, 3)
            d.sync()
            assertEquals(listOf(ItemCounterSeam.OLDER to "Router"), d.named(), "keep-held names the item")
        }
        run {
            val bed = Bed()
            val d = bed.device()
            val x = bed.owner.newItemId()
            bed.write(x, 3, 3)
            d.engine.sync()
            bed.write(x, 5, 5)
            d.engine.sync()
            bed.server.delete(x)
            d.engine.sync()
            bed.replay(x, 3)
            d.sync()
            assertEquals(listOf(ItemCounterSeam.DELETED to "Router"), d.named(), "keep-deleted names the item")
        }
        run {
            val bed = Bed()
            val d = bed.device()
            bed.play(d)
            assertEquals(listOf(OLDER_WON to "Router"), d.named(), "older-won names the item")
        }
    }
}
