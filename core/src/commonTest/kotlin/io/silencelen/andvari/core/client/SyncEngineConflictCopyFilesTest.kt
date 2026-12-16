package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import io.silencelen.andvari.core.testNowMs
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The conflict road of [SyncEngine] (the engine the session binder and the autofill vault still build), over an item with
 * files, against a server that keeps the real server's rules for files and conflicts (spec 03 §5 and §9):
 *
 * - a put whose base is older than the row is applied and the row is marked `conflict`; the displaced row comes back as
 *   `serverItem`; a put at the row's own revision takes the mark off;
 * - an upload is bound to the item it was sent for; a put naming a file the server does not hold, or holds for another
 *   vault, is `rejected` `unknown_attachment`, one naming a file bound to ANOTHER item `rejected` `attachment_mismatch`;
 * - every row a put or a deletion replaces (the co-writer's writes too) is archived as a version of its item, newest
 *   first, the last ten, and `GET /api/v1/items/{id}/versions` answers 200 with them;
 * - the hourly sweep removes every upload older than a day that the item it is bound to does not name while live.
 *
 * The co-writer's version lands first and loses; this device's save, from the older revision, wins. The conflict copy of
 * the losing version must land as a new item whose files are fresh uploads bound to the copy, byte for byte the losing
 * version's; the winner keeps its own file; the mark comes off only after the copy is applied; and after the sweep every
 * file of both versions is still there and opens.
 */
class SyncEngineConflictCopyFilesTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)

    private val passport = ByteArray(70_000) { (it * 7 + 3).toByte() }
    private val receipt = ByteArray(1_234) { (it * 31 + 17).toByte() }
    private val base = ItemDoc(type = "login", name = "Router", login = LoginData(username = "admin", password = "base-pw"))
    private val losing = base.copy(login = LoginData(username = "peer-admin", password = "peer-pw"), notes = "changed by the co-writer")
    private val winning = base.copy(login = LoginData(username = "admin", password = "mine-pw"))

    // The older enrol line seals no recovery copy any more: a waived invite, no recovery key.
    private fun enroll(email: String): Account =
        Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account

    /** A server with the real server's rules for files and conflicts, for one shared vault; see the class comment. */
    private class BoundServer(val vault: WireVault, val grant: WireGrant) {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        var rev = 10L
        var now = testNowMs()
        val rows = LinkedHashMap<String, WireItem>()

        class Held(val itemId: String, val vaultId: String, val at: Long, val body: ByteArray)

        val files = LinkedHashMap<String, Held>()

        /** Each item's archived versions, newest first, the last ten, as the real server keeps them. */
        val versions = LinkedHashMap<String, MutableList<ItemVersion>>()

        /** The revision each item was stored at, marked, the first time a put over it conflicted. */
        val marks = LinkedHashMap<String, Long>()

        /**
         * In order: `download:<id>`, `upload:<id>:<itemId>`, `<op>:<itemId>:<status>` per row, `unmarked:<itemId>`,
         * `versions:<itemId>`.
         */
        val trail = ArrayList<String>()

        /** [prev], a stored row, archived as a version of its item at revision [at]. */
        fun archive(prev: WireItem?, at: Long) {
            if (prev == null || prev.deleted) return
            val blob = prev.blob ?: return
            val kept = versions.getOrPut(prev.itemId) { ArrayList() }
            kept.add(0, ItemVersion(prev.rev, blob, prev.formatVersion, at))
            while (kept.size > 10) kept.removeAt(kept.size - 1)
        }

        fun refusal(m: Mutation): String? {
            val ids = m.item?.attachmentIds.orEmpty()
            if (ids.size != ids.toSet().size) return "duplicate_attachment"
            for (id in ids) {
                val f = files[id] ?: return "unknown_attachment"
                if (f.vaultId != m.vaultId) return "unknown_attachment"
                if (f.itemId != m.itemId) return "attachment_mismatch"
            }
            return null
        }

        fun push(req: PushRequest): PushResponse {
            val results = req.mutations.map { m ->
                val prev = rows[m.itemId]
                val result = if (m.op == "put") {
                    val up = m.item!!
                    val reason = refusal(m)
                    if (reason != null) {
                        MutationResult(m.mutationId, "rejected", reason = reason)
                    } else {
                        val r = ++rev
                        val conflict = prev != null && !prev.deleted && m.baseItemRev < prev.rev
                        archive(prev, r)
                        rows[m.itemId] = WireItem(m.itemId, m.vaultId, r, prev?.createdAt ?: now, now, false, conflict, up.formatVersion, up.attachmentIds, up.blob)
                        if (conflict) marks.getOrPut(m.itemId) { r }
                        if (prev?.conflict == true && !conflict) trail += "unmarked:${m.itemId}"
                        if (conflict) MutationResult(m.mutationId, "conflict", r, serverItem = prev) else MutationResult(m.mutationId, "applied", r)
                    }
                } else {
                    if (prev != null) {
                        val r = ++rev
                        archive(prev, r)
                        rows[m.itemId] = prev.copy(rev = r, deleted = true, updatedAt = now)
                    }
                    MutationResult(m.mutationId, "applied", rev)
                }
                trail += "${m.op}:${m.itemId}:${result.status}"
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

        fun api(): AndvariApi {
            val engine = MockEngine { req ->
                val path = req.url.encodedPath
                val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, jsonHeaders)
                fun refuse(status: HttpStatusCode, code: String) = respond("""{"error":"$code","message":"$code"}""", status, jsonHeaders)
                when {
                    path == "/api/v1/sync" -> ok(json.encodeToString(SyncResponse.serializer(), sync(req.url.parameters["since"]?.toLong() ?: 0L)))
                    path == "/api/v1/sync/push" ->
                        ok(json.encodeToString(PushResponse.serializer(), push(json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString()))))
                    path.startsWith("/api/v1/items/") && path.endsWith("/versions") -> {
                        val itemId = path.removePrefix("/api/v1/items/").removeSuffix("/versions")
                        trail += "versions:$itemId"
                        ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(itemId, versions[itemId].orEmpty().toList())))
                    }
                    path.startsWith("/api/v1/attachments/") && req.method.value == "POST" -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        val itemId = req.url.parameters["itemId"].orEmpty()
                        val vaultId = req.url.parameters["vaultId"].orEmpty()
                        val had = files[id]
                        when {
                            had != null && had.vaultId != vaultId -> refuse(HttpStatusCode.Forbidden, "no_grant")
                            had != null && had.itemId != itemId -> refuse(HttpStatusCode.BadRequest, "attachment_id_taken")
                            else -> {
                                val body = req.body.toByteArray().copyOf()
                                if (had == null) files[id] = Held(itemId, vaultId, now, body)
                                trail += "upload:$id:$itemId"
                                ok(json.encodeToString(AttachmentMeta.serializer(), AttachmentMeta(id, itemId, vaultId, body.size.toLong(), "", now)))
                            }
                        }
                    }
                    path.startsWith("/api/v1/attachments/") -> {
                        val id = path.removePrefix("/api/v1/attachments/")
                        trail += "download:$id"
                        val f = files[id]
                        if (f == null) refuse(HttpStatusCode.NotFound, "not_found") else respond(f.body.copyOf(), HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/octet-stream"))
                    }
                    else -> refuse(HttpStatusCode.NotFound, "not_found")
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    @Test
    fun aConflictOverAnItemWithFiles_landsTheCopyBoundToItsOwnFiles_andTheMarkComesOffOnlyAfterIt() = runBlocking<Unit> {
        val coWriter = enroll("owner@example.com")
        val member = enroll("member@example.com")
        val nv = coWriter.buildCreateSharedVault("Family")
        val v = nv.vaultId
        // The member's grant row carries its own UVK self-wrap: the owner's wrap opened under the owner's UVK, sealed under the member's.
        val memberSelfWrap = Envelope.sealB64(crypto, member.uvkCopyForPlatformWrap(),
            Envelope.openB64(crypto, coWriter.uvkCopyForPlatformWrap(), nv.request.wrappedVk, Ad.vk(v, coWriter.userId)), Ad.vk(v, member.userId))
        val server = BoundServer(WireVault(v, "shared", 2, nv.request.metaBlob, 0), WireGrant(v, member.userId, "writer", memberSelfWrap, 3, null))

        fun file(itemId: String, name: String, plain: ByteArray, at: Long): AttachmentRef {
            val key = crypto.randomBytes(32)
            val id = Bytes.uuidV4FromBytes(crypto.randomBytes(16))
            val e = Attachments.encrypt(crypto, key, plain.copyOf())
            server.files[id] = BoundServer.Held(itemId, v, at, e.header + e.ciphertext)
            return AttachmentRef(id, name, plain.size.toLong(), Bytes.toB64(key))
        }
        fun write(itemId: String, doc: ItemDoc) {
            val prev = server.rows[itemId]
            val r = ++server.rev
            server.archive(prev, r)
            server.rows[itemId] = WireItem(itemId, v, r, prev?.createdAt ?: server.now, server.now, false, false, 1, doc.attachments.map { it.id }, coWriter.encryptItem(v, itemId, doc).blob)
        }
        fun plainOf(ref: AttachmentRef): ByteArray? {
            val body = server.files[ref.id]?.body ?: return null
            return runCatching {
                Attachments.decrypt(crypto, Bytes.fromB64(ref.fileKey), body.copyOfRange(0, Attachments.HEADER_BYTES), body.copyOfRange(Attachments.HEADER_BYTES, body.size))
            }.getOrNull()
        }

        // The item with its file, as this device first pulls it.
        val x = coWriter.newItemId()
        val p = file(x, "passport-scan.pdf", passport, server.now - 2 * 86_400_000L)
        write(x, base.copy(attachments = listOf(p)))
        // A member from before: this device recorded that the vault came to it as a member.
        val cache = InMemoryVaultCache().also { it.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(v))) }
        val engine = SyncEngine(server.api(), member, cache)
        engine.sync()
        assertNotNull(engine.item(x), "this device holds the item before the conflict")

        // The co-writer's version lands first (a new file, new text); this device then saves from the older revision.
        val r = file(x, "receipt.png", receipt, server.now)
        write(x, losing.copy(attachments = listOf(p, r)))
        runCatching { engine.saveWithUploads(x, winning.copy(attachments = listOf(p)), emptyList(), v) } // its answer is not judged here
        repeat(2) { runCatching { engine.sync() } }

        val row = assertNotNull(server.rows[x])
        assertFalse(row.conflict, "the mark is cleared once the copy landed: ${server.trail}")
        assertEquals(listOf(p.id), row.attachmentIds, "the item names its own file, and only it")
        assertEquals("mine-pw", coWriter.decryptItem(row).login?.password, "this device's version is the item")
        assertEquals(x, server.files[p.id]?.itemId, "its file is still bound to it")

        val others = server.rows.values.filter { it.itemId != x && it.vaultId == v && !it.deleted }
        assertEquals(1, others.size, "exactly one copy landed: ${others.map { runCatching { coWriter.decryptItem(it).name }.getOrNull() }}")
        val copyRow = others.single()
        val copy = coWriter.decryptItem(copyRow)
        assertTrue(copy.name.startsWith("Router (conflict "), copy.name)
        assertEquals("peer-pw", copy.login?.password, "the copy carries the losing version")
        assertEquals("changed by the co-writer", copy.notes)
        assertEquals(copy.attachments.map { it.id }, copyRow.attachmentIds, "the copy's row names exactly the files its document names")
        val expected = mapOf("passport-scan.pdf" to passport, "receipt.png" to receipt)
        assertEquals(expected.keys.sorted(), copy.attachments.map { it.name }.sorted(), "every file of the losing version, and no other")
        val t = server.trail
        val put = t.indexOf("put:${copyRow.itemId}:applied")
        assertTrue(put >= 0 && t.subList(0, put).none { it.startsWith("put:${copyRow.itemId}:") }, "the copy was put once, after its files were up: $t")
        assertTrue(t.indexOf("unmarked:$x") > put, "the mark came off only after the copy was applied: $t")
        for (ref in copy.attachments) {
            val original = listOf(p, r).single { it.name == ref.name }
            assertFalse(ref.id == p.id || ref.id == r.id, "${ref.name}: a fresh id")
            assertEquals(copyRow.itemId, server.files[ref.id]?.itemId, "${ref.name}: bound to the copy itself")
            assertContentEquals(expected.getValue(ref.name), plainOf(ref), "${ref.name}: byte for byte the losing version's")
            val read = t.indexOf("download:${original.id}")
            val up = t.indexOf("upload:${ref.id}:${copyRow.itemId}")
            assertTrue(read in 0 until up && up < put, "${ref.name}: read, then uploaded, then the copy put: $t")
        }
        // The version the conflict displaced, as the item's history keeps it: the newest archived version below the
        // revision the server marked. Whichever device makes the copy, it holds that version's text and a file of its own
        // for each of that version's files.
        val markedRev = assertNotNull(server.marks[x], "the server marked the item at the conflict: $t")
        val kept = assertNotNull(server.versions[x]?.filter { it.rev < markedRev }?.maxByOrNull { it.rev }, "the item's history keeps a version below the mark: ${server.versions[x]?.map { it.rev }}")
        val displaced = coWriter.decryptItemVersion(v, x, kept)
        assertEquals(
            listOf(displaced.login?.username, displaced.login?.password, displaced.notes),
            listOf(copy.login?.username, copy.login?.password, copy.notes),
            "the copy holds the text of the version the item's history keeps below the mark",
        )
        assertEquals(displaced.attachments.map { it.name }.sorted(), copy.attachments.map { it.name }.sorted(), "and a file of its own for each file of that version")

        // A day and more later the server's sweep runs: every file of both versions stays and opens on this device.
        server.now += 25L * 3_600_000
        server.sweep()
        for (doc in listOf(copy, coWriter.decryptItem(assertNotNull(server.rows[x])))) {
            for (ref in doc.attachments) {
                assertContentEquals(expected.getValue(ref.name), engine.downloadAttachment(ref), "${doc.name}, ${ref.name}: still on the server and opens")
            }
        }
    }
}
