package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Attachments
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountKeys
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
import io.silencelen.andvari.core.newTempDir
import io.silencelen.andvari.core.testNowMs
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A server with the real server's rules for files and conflicts, for one shared vault (spec 03 §5 and §9):
 *
 * - a put whose base is older than the row is applied and the row is marked `conflict`; the displaced row comes back as
 *   `serverItem`; a put at the row's own revision takes the mark off;
 * - an upload is bound to the item it was sent for; a put naming a file the server does not hold, or holds for another
 *   vault, is `rejected` `unknown_attachment`, one naming a file bound to ANOTHER item `rejected` `attachment_mismatch`;
 * - a file the server does not hold for this caller (gone, or [withheld]) is answered 403 `no_grant`, never 404, as the
 *   real server hides it;
 * - the hourly sweep removes every upload older than a day that the item it is bound to does not name while live.
 *
 * Refusal switches, each off by default: [withheld] (403 `no_grant` for a file), [faulty] (a status of the caller's
 * choosing for a file's download, such as 500), [unreachable] (no answer at all for a file's download: a transport
 * failure), [refuseRow] (a row `rejected` for a reason) and [refusePush] (a whole push answered with an HTTP refusal).
 *
 * Added for two devices of one account: each [api] names the device whose calls it carries, and the server keeps the
 * real server's history and one more file rule.
 *
 * - every put over a stored row, every deletion and every write of the co-writer archives the row it replaces as a
 *   version of its item ([versions], newest first, the last ten), served at `GET /api/v1/items/{id}/versions`;
 * - an upload under an id the server holds is taken only when it is the same bytes for the same item; anything else is
 *   `attachment_id_taken` (400), as the real server's check of the stored body refuses it;
 * - a row a device sends again under a mutation id it was answered `applied` or `conflict` for is answered the same from
 *   the server's [journal] and applies nothing, as the real server's dedup window does.
 *
 * Their switches, each off by default: [historyNotKept] (an item whose history the server no longer keeps: its read
 * answers no versions), [historyFault] and [historyUnreachable] (a read of the history answered with a fault, or with
 * nothing); for one device only: [faultyOn] (a download answered with a fault), [garbledOn] (a download served with
 * bytes that do not open), [refuseRowOn] (a row of its push `rejected`), [loseAnswerOf] (its push applied and the answer
 * lost) and [offline] (no answer to anything). [onCall] runs a test's step while a device's call is on its way back.
 */
internal class SyncCopyServer(val vault: WireVault, val grant: WireGrant) {
    companion object {
        /** The name the calls of the rig's own engine carry: the device whose save wins the conflict. */
        const val THIS_DEVICE = "this-device"

        /** The name the calls of a second device of the same account carry ([SyncCopyRig.secondDevice]). */
        const val OTHER_DEVICE = "other-device"
    }

    val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    var rev = 10L
    var now = testNowMs()
    val rows = LinkedHashMap<String, WireItem>()

    class Held(val itemId: String, val vaultId: String, val at: Long, val body: ByteArray)

    val files = LinkedHashMap<String, Held>()

    /** Ids whose download the server answers 403 `no_grant`: it does not hold the file for this caller. */
    val withheld = HashSet<String>()

    /** Id to the HTTP status a download of it is answered with (a fault, such as 500). */
    val faulty = HashMap<String, Int>()

    /** Ids whose download gets no answer at all (a transport failure). */
    val unreachable = HashSet<String>()

    /** A row this answers with a reason is `rejected` for it; null takes the row by the rules above. */
    var refuseRow: ((Mutation) -> String?)? = null

    /** A push this answers with (status, code) is refused whole with that HTTP answer; nothing in it is applied. */
    var refusePush: ((List<Mutation>) -> Pair<Int, String>?)? = null

    /**
     * In order: `download:<id>`, `refused-download:<id>:<status>`, `upload:<id>:<itemId>`, `push-refused:<status>`,
     * `<op>:<itemId>:<status>` per row, `unmarked:<itemId>`. Added for two devices: `garbled-download:<id>`,
     * `refused-upload:<id>:<itemId>:<code>`, `versions:<itemId>`, `refused-versions:<itemId>:<status>`, `answer-lost`,
     * `offline:<device>` and `replayed:<op>:<itemId>:<status>`.
     */
    val trail = ArrayList<String>()

    /** Each item's archived versions, newest first: the row a put, a deletion or a co-writer's write replaced. */
    val versions = LinkedHashMap<String, ArrayList<ItemVersion>>()

    /** Items whose history the server no longer keeps: a read of it answers no versions. */
    val historyNotKept = HashSet<String>()

    /**
     * The HTTP status a read of any item's history is answered with (a fault, such as 503; 404 with `not_found`, 403 with
     * `no_grant`, any other with `unavailable`); null serves it.
     */
    var historyFault: Int? = null

    /** A read of any item's history gets no answer at all while true (a transport failure). */
    var historyUnreachable = false

    /**
     * Every `conflict` answer leaves out the served item while true: it holds the rev the put was stored at and no
     * `serverItem`, so the device must read what its put displaced from the item's history. Off by default.
     */
    var omitServerItems = false

    /** `<device>|<id>` to the HTTP status that device's download of that file is answered with: a fault there only. */
    val faultyOn = HashMap<String, Int>()

    /** `<device>|<id>`: that device's download of that file is served its body with one byte changed, so it does not open. */
    val garbledOn = HashSet<String>()

    /** A row of a device's push this answers with a reason is `rejected` for it, before [refuseRow] and the file rules. */
    var refuseRowOn: ((device: String, m: Mutation) -> String?)? = null

    /** A push of a device this answers true for is applied as usual, and then its answer is lost: the device gets none. */
    var loseAnswerOf: ((device: String, ms: List<Mutation>) -> Boolean)? = null

    /** Devices that get no answer to anything while listed (a transport failure). */
    val offline = HashSet<String>()

    /** Each conflicting put the server applied, in order: the item, and the revision it was stored and marked at. */
    val conflicts = ArrayList<Pair<String, Long>>()

    /** One row of a device's push as the server decided it; [replayed]: answered from [journal], nothing applied. */
    class PushedRow(val device: String, val m: Mutation, val status: String, val replayed: Boolean)

    /** Every row of every push, in order, with the device that sent it. */
    val pushed = ArrayList<PushedRow>()

    /**
     * `<device>|<mutationId>` to the answer an applied or conflicting row got: the real server's journal (spec 03 §5). A
     * row a device sends again under the same id is answered from it and applies nothing (trail `replayed:<op>:<itemId>:<status>`).
     */
    val journal = HashMap<String, MutationResult>()

    /** The rows of [device] that put a new item [itemId] (base revision 0) and that the server applied, as `applied` or `conflict`. */
    fun newItemPutsTaken(device: String, itemId: String): List<PushedRow> =
        pushed.filter { it.device == device && !it.replayed && it.m.op == "put" && it.m.itemId == itemId && it.m.baseItemRev == 0L && (it.status == "applied" || it.status == "conflict") }

    /** The entries of [trail] each device's calls added, by the device's name ([api]). */
    val trailBy = LinkedHashMap<String, ArrayList<String>>()

    /**
     * Run for each entry a device's call added to [trail], once the server has handled the call and before its answer
     * goes back to that device: a test runs another device here, as if it acted while that call was on its way.
     */
    var onCall: (suspend (device: String, entry: String) -> Unit)? = null

    /** The entries [device]'s calls added to the trail, in order. */
    fun trailOf(device: String): List<String> = trailBy[device].orEmpty().toList()

    /** The revision the server stored [itemId] at, marked, the first time a put over it conflicted; null if none did. */
    fun markedRevOf(itemId: String): Long? = conflicts.firstOrNull { it.first == itemId }?.second

    /** [prev], a stored row, archived as a version of its item, newest first; the real server keeps the last ten. */
    fun archive(prev: WireItem) {
        if (prev.deleted) return
        val blob = prev.blob ?: return
        val kept = versions.getOrPut(prev.itemId) { ArrayList() }
        kept.add(0, ItemVersion(prev.rev, blob, prev.formatVersion, now))
        while (kept.size > 10) kept.removeAt(kept.size - 1)
    }

    fun lift() {
        withheld.clear()
        faulty.clear()
        unreachable.clear()
        refuseRow = null
        refusePush = null
        historyNotKept.clear()
        historyFault = null
        historyUnreachable = false
        faultyOn.clear()
        garbledOn.clear()
        refuseRowOn = null
        loseAnswerOf = null
        offline.clear()
    }

    fun bindingRefusal(m: Mutation): String? {
        val ids = m.item?.attachmentIds.orEmpty()
        if (ids.size != ids.toSet().size) return "duplicate_attachment"
        for (id in ids) {
            val f = files[id] ?: return "unknown_attachment"
            if (f.vaultId != m.vaultId) return "unknown_attachment"
            if (f.itemId != m.itemId) return "attachment_mismatch"
        }
        return null
    }

    fun push(req: PushRequest, device: String = THIS_DEVICE): PushResponse {
        val results = req.mutations.map { m ->
            val again = journal["$device|${m.mutationId}"]
            if (again != null) {
                trail += "replayed:${m.op}:${m.itemId}:${again.status}"
                pushed += PushedRow(device, m, again.status, replayed = true)
                return@map again
            }
            val prev = rows[m.itemId]
            val result = if (m.op == "put") {
                val up = m.item!!
                val reason = refuseRowOn?.invoke(device, m) ?: refuseRow?.invoke(m) ?: bindingRefusal(m)
                if (reason != null) {
                    MutationResult(m.mutationId, "rejected", reason = reason)
                } else {
                    val r = ++rev
                    val conflict = prev != null && !prev.deleted && m.baseItemRev < prev.rev
                    if (prev != null) archive(prev)
                    rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: now, now, false, conflict, up.formatVersion, up.attachmentIds, up.blob)
                    if (conflict) conflicts += m.itemId to r
                    if (prev?.conflict == true && !conflict) trail += "unmarked:${m.itemId}"
                    if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = if (omitServerItems) null else prev) else MutationResult(m.mutationId, "applied", r)
                }
            } else {
                if (prev != null) {
                    archive(prev)
                    rows[m.itemId] = prev.copy(rev = ++rev, deleted = true, updatedAt = now)
                }
                MutationResult(m.mutationId, "applied", rev)
            }
            trail += "${m.op}:${m.itemId}:${result.status}"
            pushed += PushedRow(device, m, result.status, replayed = false)
            if ((result.status == "applied" || result.status == "conflict") && (prev != null || m.op == "put")) journal["$device|${m.mutationId}"] = result
            result
        }
        return PushResponse(rev, results)
    }

    fun sync(since: Long): SyncResponse =
        if (since == 0L) {
            SyncResponse(rev, true, listOf(vault), listOf(grant), rows.values.toList(), emptyList())
        } else {
            SyncResponse(rev, false, emptyList(), emptyList(), rows.values.filter { it.rev > since }, emptyList())
        }

    /** The real server's hourly sweep, at [now]. The ids removed. */
    fun sweep(): List<String> {
        val cutoff = now - 24L * 3_600_000
        val gone = files.filter { (id, f) -> f.at < cutoff && rows[f.itemId]?.let { !it.deleted && id in it.attachmentIds } != true }.keys.toList()
        gone.forEach { files.remove(it) }
        return gone
    }

    /** An api whose calls reach this server as [device]'s ([trailBy], the per-device switches, [onCall]). */
    fun api(device: String = THIS_DEVICE): AndvariApi {
        val engine = MockEngine { req ->
            val mark = trail.size
            val answered = runCatching<HttpResponseData> {
                val path = req.url.encodedPath
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                fun refuse(status: HttpStatusCode, code: String) = respond("""{"error":"$code","message":"$code"}""", status, jsonHeaders)
                if (device in offline) {
                    trail += "offline:$device"
                    throw IOException("offline")
                }
                when {
                    path == "/api/v1/sync" -> ok(json.encodeToString(SyncResponse.serializer(), sync(req.url.parameters["since"]?.toLong() ?: 0L)))
                    path == "/api/v1/sync/push" -> {
                        val pushed = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString())
                        val whole = refusePush?.invoke(pushed.mutations)
                        if (whole != null) {
                            trail += "push-refused:${whole.first}"
                            refuse(HttpStatusCode.fromValue(whole.first), whole.second)
                        } else {
                            val done = ok(json.encodeToString(PushResponse.serializer(), push(pushed, device)))
                            if (loseAnswerOf?.invoke(device, pushed.mutations) == true) {
                                trail += "answer-lost"
                                throw IOException("the answer was lost")
                            }
                            done
                        }
                    }
                    path.startsWith("/api/v1/items/") && path.endsWith("/versions") -> {
                        val itemId = path.removePrefix("/api/v1/items/").removeSuffix("/versions")
                        val fault = historyFault
                        when {
                            historyUnreachable -> {
                                trail += "refused-versions:$itemId:offline"
                                throw IOException("offline")
                            }
                            fault != null -> {
                                trail += "refused-versions:$itemId:$fault"
                                refuse(HttpStatusCode.fromValue(fault), when (fault) { 404 -> "not_found"; 403 -> "no_grant"; else -> "unavailable" })
                            }
                            else -> {
                                trail += "versions:$itemId"
                                val kept = if (itemId in historyNotKept) emptyList() else versions[itemId].orEmpty().toList()
                                ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(itemId, kept)))
                            }
                        }
                    }
                    path.startsWith("/api/v1/attachments/") && req.method.value == "POST" -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        val itemId = req.url.parameters["itemId"].orEmpty()
                        val vaultId = req.url.parameters["vaultId"].orEmpty()
                        val had = files[id]
                        val body = req.body.toByteArray().copyOf()
                        when {
                            had != null && had.vaultId != vaultId -> {
                                trail += "refused-upload:$id:$itemId:no_grant"
                                refuse(HttpStatusCode.Forbidden, "no_grant")
                            }
                            had != null && (had.itemId != itemId || !had.body.contentEquals(body)) -> {
                                trail += "refused-upload:$id:$itemId:attachment_id_taken"
                                refuse(HttpStatusCode.BadRequest, "attachment_id_taken")
                            }
                            else -> {
                                if (had == null) files[id] = Held(itemId, vaultId, now, body)
                                trail += "upload:$id:$itemId"
                                ok(json.encodeToString(AttachmentMeta.serializer(), AttachmentMeta(id, itemId, vaultId, body.size.toLong(), "", now)))
                            }
                        }
                    }
                    path.startsWith("/api/v1/attachments/") -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        if (id in unreachable) {
                            trail += "refused-download:$id:offline"
                            throw IOException("offline")
                        }
                        val fault = faulty[id] ?: faultyOn["$device|$id"]
                        val f = files[id]
                        when {
                            fault != null -> {
                                trail += "refused-download:$id:$fault"
                                refuse(HttpStatusCode.fromValue(fault), "unavailable")
                            }
                            f == null || id in withheld -> {
                                trail += "refused-download:$id:403"
                                refuse(HttpStatusCode.Forbidden, "no_grant")
                            }
                            "$device|$id" in garbledOn -> {
                                trail += "garbled-download:$id"
                                val garbled = f.body.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 0x5a).toByte() }
                                respond(garbled, HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                            }
                            else -> {
                                trail += "download:$id"
                                respond(f.body.copyOf(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                            }
                        }
                    }
                    else -> refuse(HttpStatusCode.NotFound, "not_found")
                }
            }
            // What this call added to the trail is this device's; a test's step then runs before the answer goes back.
            val added = trail.subList(mark, trail.size).toList()
            trailBy.getOrPut(device) { ArrayList() } += added
            for (entry in added) onCall?.invoke(device, entry)
            answered.getOrThrow()
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
    }
}

/** What [SyncCopyRig.playConflict] made: the item, its first file (both versions keep it) and the file only the losing version added. */
internal class PlayedSyncConflict(val itemId: String, val passport: AttachmentRef, val receipt: AttachmentRef)

/** One more device of the member ([SyncCopyRig.secondDevice]): its name on the server, its cache and its engine. */
internal class SyncCopyDevice(val name: String, val cache: VaultCache, val engine: SyncEngine) {
    /** Syncs whose outcome is not judged (a refused copy may fail one); the server says what landed. */
    suspend fun settle(times: Int = 2) = repeat(times) { runCatching { engine.sync() } }
}

/**
 * A member device (a writer in the shared vault "Family", built by its owner, the co-writer) running [SyncEngine] over a
 * durable cache (a real SQLite file, [durable] true: the offline copy on) or one in memory ([durable] false: memory only).
 * [restart] gives a new engine over the same cache file, hydrated, as the app after a restart.
 */
internal class SyncCopyRig(val durable: Boolean = true) {
    val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    val passportPlain = ByteArray(70_000) { (it * 7 + 3).toByte() }
    val receiptPlain = ByteArray(1_234) { (it * 31 + 17).toByte() }
    val base = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = "base-pw"))
    val losing = base.copy(login = LoginData(username = "peer-admin", password = "peer-pw"), notes = "changed by the co-writer")
    val winning = base.copy(login = LoginData(username = "admin", password = "mine-pw"))

    // The older enrol line seals no recovery copy any more: a waived invite, no recovery key.
    private fun enrolled(email: String): EnrollResult =
        Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto)

    private fun enroll(email: String): Account = enrolled(email).account

    val coWriter = enroll("owner@example.com")

    /** The member's enrolment, kept so that a second device can unlock the same account ([secondDevice]). */
    private val memberEnrolled = enrolled("member@example.com")
    val member = memberEnrolled.account
    private val nv = coWriter.buildCreateSharedVault("Family")
    val v: String = nv.vaultId

    /** The member's grant row carries its own UVK self-wrap: the owner's wrap opened under the owner's UVK, sealed under the member's. */
    private fun memberSelfWrap(): String {
        val vk = Envelope.openB64(crypto, coWriter.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, coWriter.userId))
        return Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(), vk, Ad.vk(v, member.userId))
    }

    val server = SyncCopyServer(WireVault(v, "shared", 2, nv.request.metaBlob, 0), WireGrant(v, member.userId, "writer", memberSelfWrap(), 3, null))

    private val cachePath: String? = if (durable) newTempDir("sync-copy-") + "/cache.db" else null
    var cache: VaultCache = openCache().also {
        // A member from before: this device recorded that the vault came to it as a member.
        it.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
    }
        private set
    var engine = SyncEngine(server.api(), member, cache)
        private set

    private fun openCache(): VaultCache = cachePath?.let { sqliteVaultCache(it, member.userId) } ?: InMemoryVaultCache()

    /** The app after a restart: the cache file closed and opened again, a new engine over it, hydrated. Durable only. */
    fun restart() {
        check(durable) { "a cache in memory does not outlive the engine" }
        cache.close()
        cache = openCache()
        engine = SyncEngine(server.api(), member, cache)
        engine.hydrate()
    }

    /**
     * A second device of the member: the same account unlocked again from its password and keys, with an engine of its
     * own over a cache of its own (a new SQLite file, [durable] true, or memory), a member from before as this device is,
     * its calls named [name] on the server. It syncs nothing until it is asked to.
     */
    fun secondDevice(name: String = SyncCopyServer.OTHER_DEVICE, durable: Boolean = true): SyncCopyDevice {
        val req = memberEnrolled.request
        val keys = AccountKeys(req.kdfSalt, req.kdfParams, req.wrappedUvk, req.encryptedIdentitySeed, req.identityPub, "", personalWrap = req.personalWrap)
        val account = Account.unlock(member.userId, "pw member@example.com", keys, crypto)
        val its: VaultCache = if (durable) sqliteVaultCache(newTempDir("sync-copy-other-") + "/cache.db", account.userId) else InMemoryVaultCache()
        its.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v)))
        return SyncCopyDevice(name, its, SyncEngine(server.api(name), account, its))
    }

    /** The conflict copy's id for the item [itemId] marked at [rev]: the UUID-shaped sha256 of "conflict|itemId|rev" (spec 03 §5). */
    fun copyIdOf(itemId: String, rev: Long): String = Bytes.uuidV4FromBytes(crypto.sha256("conflict|$itemId|$rev".encodeToByteArray()))

    fun file(itemId: String, name: String, plain: ByteArray, at: Long): AttachmentRef {
        val key = crypto.randomBytes(32)
        val id = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
        val e = Attachments.encrypt(crypto, key, plain.copyOf())
        server.files[id] = SyncCopyServer.Held(itemId, v, at, e.header + e.ciphertext)
        return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
    }

    /** The co-writer writes [doc] as [itemId] straight onto the server (the row it replaces is archived, as any put's). */
    fun write(itemId: String, doc: ItemDoc) {
        val prev = server.rows[itemId]
        prev?.let { server.archive(it) }
        val r = ++server.rev
        server.rows[itemId] = WireItem(itemId, v, r, prev?.createdAt ?: server.now, server.now, false, false, 1, doc.attachments.map { it.id }, coWriter.encryptItem(v, itemId, doc).blob)
    }

    /** The plaintext of [ref] as the server holds it, opened with the ref's key; null when it is not there or does not open. */
    fun plainOf(ref: AttachmentRef): ByteArray? {
        val body = server.files[ref.id]?.body ?: return null
        return runCatching {
            Attachments.decrypt(crypto, Bytes.fromB64(ref.fileKey), body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
        }.getOrNull()
    }

    suspend fun settle(times: Int = 2) = repeat(times) { runCatching { engine.sync() } }

    /**
     * The item with its file, as this device first pulls it; then the co-writer's version lands first (a new file, new
     * text) and this device saves from the older revision, so the co-writer's version loses. [arm] runs just before this
     * device's save, with the item and its two files, to set the server's refusals. The save's own answer is not judged.
     */
    suspend fun playConflict(arm: (PlayedSyncConflict) -> Unit = {}): PlayedSyncConflict {
        val x = coWriter.newItemId()
        val p = file(x, "passport-scan.pdf", passportPlain, server.now - 2 * 86_400_000L)
        write(x, base.copy(attachments = listOf(p)))
        engine.sync()
        assertNotNull(engine.item(x), "this device holds the item before the conflict")
        val r = file(x, "receipt.png", receiptPlain, server.now)
        write(x, losing.copy(attachments = listOf(p, r)))
        val played = PlayedSyncConflict(x, p, r)
        arm(played)
        runCatching { engine.saveWithUploads(x, winning.copy(attachments = listOf(p)), emptyList(), v) }
        return played
    }

    /** Live rows of the vault other than [itemId]: a copy, or anything standing in its place. */
    fun others(itemId: String): List<WireItem> = server.rows.values.filter { it.itemId != itemId && it.vaultId == v && !it.deleted }

    fun namesOf(rows: List<WireItem>): List<String?> = rows.map { runCatching { coWriter.decryptItem(it).name }.getOrNull() }

    fun marked(itemId: String): Boolean = assertNotNull(server.rows[itemId]).conflict

    fun carriesLosingText(doc: ItemDoc): Boolean = doc.login?.password == "peer-pw" && doc.notes == "changed by the co-writer"

    /** The puts waiting in this device's queue, each opened whole. */
    fun queuedVersions(): List<ItemDoc> = cache.pending().filter { it.op == "put" }.mapNotNull { m ->
        val up = m.item ?: return@mapNotNull null
        runCatching { member.decryptItem(WireItem(m.itemId, m.vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob)) }.getOrNull()
    }

    /** The winner is untouched: this device's text, its own file only, still bound to it. */
    fun assertWinnerKept(p: PlayedSyncConflict, why: String) {
        val row = assertNotNull(server.rows[p.itemId])
        assertEquals(listOf(p.passport.id), row.attachmentIds, "the item names its own file, and only it ($why)")
        assertEquals("mine-pw", coWriter.decryptItem(row).login?.password, "this device's version is the item ($why)")
        assertEquals(p.itemId, server.files[p.passport.id]?.itemId, "its file is still bound to it ($why)")
    }

    /**
     * Exactly one copy landed: the losing version's text, named "Router (conflict ...)", its row naming exactly the files
     * its document names, which are [expected] by name and no other; each a fresh id bound to the copy, byte for byte the
     * losing version's, read then uploaded before the copy's one put; and the mark came off only after that put.
     */
    fun assertCopyLanded(p: PlayedSyncConflict, expected: Map<String, ByteArray>, why: String): Pair<WireItem, ItemDoc> {
        val others = others(p.itemId)
        assertEquals(1, others.size, "exactly one copy landed ($why): ${namesOf(others)}; trail ${server.trail}")
        val copyRow = others.single()
        val copy = coWriter.decryptItem(copyRow)
        assertTrue(copy.name.startsWith("Router (conflict "), "${copy.name} ($why)")
        assertTrue(carriesLosingText(copy), "the copy carries the losing version's text ($why)")
        assertEquals(copy.attachments.map { it.id }, copyRow.attachmentIds, "the copy's row names exactly the files its document names ($why)")
        assertEquals(expected.keys.sorted(), copy.attachments.map { it.name }.sorted(), "the copy's files ($why)")
        val t = server.trail
        val put = t.indexOf("put:${copyRow.itemId}:applied")
        assertTrue(put >= 0 && t.count { it == "put:${copyRow.itemId}:applied" } == 1, "the copy was applied once ($why): $t")
        for (ref in copy.attachments) {
            val original = listOf(p.passport, p.receipt).single { it.name == ref.name }
            assertFalse(ref.id == p.passport.id || ref.id == p.receipt.id, "${ref.name}: a fresh id ($why)")
            assertEquals(copyRow.itemId, server.files[ref.id]?.itemId, "${ref.name}: bound to the copy itself ($why)")
            assertContentEquals(expected.getValue(ref.name), plainOf(ref), "${ref.name}: byte for byte the losing version's ($why)")
            val read = t.indexOf("download:${original.id}")
            val up = (0 until put).lastOrNull { t[it] == "upload:${ref.id}:${copyRow.itemId}" } ?: -1
            assertTrue(read in 0 until up, "${ref.name}: read, then uploaded, then the copy put ($why): $t")
        }
        assertFalse(marked(p.itemId), "the mark is cleared once the copy landed ($why): $t")
        assertTrue(t.indexOf("unmarked:${p.itemId}") > put, "the mark came off only after the copy was applied ($why): $t")
        return copyRow to copy
    }
}
