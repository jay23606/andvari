package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.BLANK_TEXTS
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.KEY
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.NOTES
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.PASSWORD
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.loginJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.recordJson
import io.silencelen.andvari.core.client.items.PasskeyKeptRig.str
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.ItemUpload
import io.silencelen.andvari.core.model.ItemVersionsResponse
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.MutationResult
import io.silencelen.andvari.core.model.PushRequest
import io.silencelen.andvari.core.model.PushResponse
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sync engine's outgoing seal and a stored passkey record whose private key is blank (it cannot sign): every road
 * that pushes a login through that seal sends it without the record, every other field kept, and never refuses for it:
 * the conflict copy and the put that clears a conflict mark, the conflict copy made from a value the server displaced, an
 * undelete, a copy, and an import. A save reads the stored item as the working set shows it, a queued change over it
 * included: once a queued change has dropped the record, a save that carries it again adds one, and is refused.
 */
class SyncEnginePasskeyDeadRecordRoadsTest {
    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun decoded(text: String): ItemDoc = json.decodeFromString(ItemDoc.serializer(), text)

    private fun enroll(email: String): Account {
        return Account.enroll("test-invite", email, email, "pw $email", kdf, null, null, "test-device", crypto).account
    }

    /** An in-memory cache that says it is durable, so a save while offline is queued. */
    private class DurableCache(private val d: InMemoryVaultCache = InMemoryVaultCache()) : VaultCache by d {
        override val durable: Boolean get() = true
    }

    /** A server that grades a push as the real one does (a global rev; a put below the stored rev conflicts). */
    private class Server {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val queue = ArrayDeque<SyncResponse>()
        val pushes = mutableListOf<List<Mutation>>()
        val restored = mutableListOf<ItemUpload>()
        val itemRows = mutableMapOf<String, WireItem>()
        var rev = 1L
        var offline = false

        private fun apply(m: Mutation): MutationResult {
            val existing = itemRows[m.itemId]
            val newRev = ++rev
            val up = m.item ?: return MutationResult(m.mutationId, "applied", newRev)
            val conflict = existing != null && (m.baseItemRev < existing.rev || existing.deleted)
            itemRows[m.itemId] = WireItem(m.itemId, m.vaultId, newRev, existing?.createdAt ?: 0, newRev, false, conflict, up.formatVersion, up.attachmentIds, up.blob)
            return if (conflict) MutationResult(m.mutationId, "conflict", newRev, serverItem = existing) else MutationResult(m.mutationId, "applied", newRev)
        }

        fun api(): AndvariApi {
            val engine = MockEngine { req ->
                if (offline) throw IOException("offline")
                val path = req.url.encodedPath
                val headers = headersOf(HttpHeaders.ContentType, "application/json")
                fun ok(body: String) = respond(body, HttpStatusCode.OK, headers)
                when {
                    path == "/api/v1/sync" -> {
                        val resp = queue.removeFirstOrNull() ?: SyncResponse(rev, false, emptyList(), emptyList(), emptyList(), emptyList())
                        rev = maxOf(rev, resp.rev)
                        ok(json.encodeToString(SyncResponse.serializer(), resp))
                    }
                    path == "/api/v1/sync/push" -> {
                        val body = json.decodeFromString(PushRequest.serializer(), req.body.toByteArray().decodeToString())
                        pushes.add(body.mutations)
                        ok(json.encodeToString(PushResponse.serializer(), PushResponse(rev, body.mutations.map { apply(it) })))
                    }
                    path.startsWith("/api/v1/items/") && path.endsWith("/restore") -> {
                        restored.add(json.decodeFromString(ItemUpload.serializer(), req.body.toByteArray().decodeToString()))
                        ok("""{"rev":${++rev}}""")
                    }
                    path.startsWith("/api/v1/items/") && path.endsWith("/versions") ->
                        ok(json.encodeToString(ItemVersionsResponse.serializer(), ItemVersionsResponse(path.removePrefix("/api/v1/items/").removeSuffix("/versions"), emptyList())))
                    else -> respond("""{"error":"not_found","message":"not_found"}""", HttpStatusCode.NotFound, headers)
                }
            }
            return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
        }
    }

    private class Seed(val account: Account, val server: Server, val engine: SyncEngine, val cache: VaultCache) {
        val personal: String get() = account.personalVaultId
    }

    /** An enrolled member past its first pull, its personal vault delivered. */
    private fun seeded(cache: VaultCache = InMemoryVaultCache()): Seed {
        val account = enroll("member@example.com")
        val server = Server()
        val engine = SyncEngine(server.api(), account, cache)
        server.queue.add(SyncResponse(5, true, listOf(WireVault(account.personalVaultId, "personal", 1, "", 0)), emptyList(), emptyList(), emptyList()))
        runBlocking { engine.sync() }
        return Seed(account, server, engine, cache)
    }

    /** A row of the personal vault holding the login [docJson], sealed from the document as it reads. */
    private fun row(s: Seed, itemId: String, docJson: String, rev: Long, conflict: Boolean = false): WireItem {
        val up = s.account.encryptItem(s.personal, itemId, decoded(docJson))
        return WireItem(itemId, s.personal, rev, 0, rev, false, conflict, up.formatVersion, up.attachmentIds, up.blob)
    }

    /** [s] holding the login [docJson] at rev 6, delivered by a pull; its id. */
    private fun stored(s: Seed, docJson: String, conflict: Boolean = false): String {
        val id = s.account.newItemId()
        val r = row(s, id, docJson, 6, conflict)
        s.server.itemRows[id] = r
        s.server.rev = maxOf(s.server.rev, 6)
        s.server.queue.add(SyncResponse(6, false, emptyList(), emptyList(), listOf(r), emptyList()))
        runBlocking { s.engine.sync() }
        return id
    }

    private fun opened(s: Seed, itemId: String, up: ItemUpload, vaultId: String = s.personal): ItemDoc =
        s.account.decryptItem(WireItem(itemId, vaultId, 0, 0, 0, false, false, up.formatVersion, up.attachmentIds, up.blob))

    private fun puts(s: Seed): List<Mutation> = s.server.pushes.flatten().filter { it.op == "put" && it.item != null }

    private fun assertNoneCarries(label: String, docs: List<ItemDoc>) {
        assertTrue(docs.isNotEmpty(), "$label: the road pushed a put")
        for (doc in docs) {
            val login = assertNotNull(doc.login, "$label: ${doc.name} is a login")
            assertNull(login.passkey, "$label: ${doc.name} is sent without the record")
            assertNull(login.extras["passkey"], "$label: ${doc.name} is sent without any passkey value")
            assertEquals(listOf("sam", PASSWORD, NOTES), listOf(login.username, login.password, doc.notes), "$label: ${doc.name} keeps every other field")
        }
    }

    private fun sentDocs(s: Seed): List<ItemDoc> = puts(s).map { opened(s, it.itemId, it.item!!, it.vaultId) }

    @Test
    fun theConflictCopyAndThePutThatClearsTheMarkAreSentWithoutADeadRecord() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded()
            val id = stored(s, loginJson("Shed", recordJson(str(text))), conflict = true)
            assertTrue(puts(s).any { it.itemId == id }, "$label: the mark was cleared by a put")
            assertTrue(sentDocs(s).any { it.name.startsWith("Shed (conflict") }, "$label: a conflict copy was made")
            assertNoneCarries(label, sentDocs(s))
        }
    }

    @Test
    fun theConflictCopyMadeFromADisplacedValueIsSentWithoutADeadRecord() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded()
            val id = stored(s, loginJson("Shed", recordJson(str(text))))
            // Another device wrote the item since: the server holds a newer row this device has not pulled.
            s.server.itemRows[id] = row(s, id, loginJson("Shed elsewhere", recordJson(str(text))), 9)
            s.server.rev = maxOf(s.server.rev, 9)
            val before = assertNotNull(s.engine.open(id), label)
            s.engine.save(id, before.doc.copy(name = "Shed 2"), s.personal)
            assertTrue(sentDocs(s).any { it.name.startsWith("Shed elsewhere (conflict") }, "$label: the displaced value was kept as a copy")
            assertNoneCarries(label, sentDocs(s))
        }
    }

    @Test
    fun anUndeleteIsSentWithoutADeadRecord() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded()
            val id = s.account.newItemId()
            s.engine.restoreDeleted(id, s.personal, decoded(loginJson("Shed", recordJson(str(text)))))
            assertNoneCarries(label, listOf(opened(s, id, s.server.restored.single())))
        }
    }

    @Test
    fun aCopyIsSentWithoutADeadRecord() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded()
            val id = stored(s, loginJson("Shed", recordJson(str(text))))
            val g = s.engine.newMoveGesture(id, s.personal, del = false)
            s.engine.runGesture(g)
            val sent = puts(s).filter { it.itemId == g.newItemId }
            assertEquals(1, sent.size, "$label: the copy was pushed")
            assertNoneCarries(label, sent.map { opened(s, it.itemId, it.item!!) })
        }
    }

    @Test
    fun anImportIsSentWithoutADeadRecord() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded()
            val planned = CsvImport.PlannedItem(s.account.newItemId(), decoded(loginJson("Shed", recordJson(str(text)))))
            s.engine.importAll(listOf(planned))
            val sent = puts(s).filter { it.itemId == planned.itemId }
            assertEquals(1, sent.size, "$label: the row was pushed")
            assertNoneCarries(label, sent.map { opened(s, it.itemId, it.item!!) })
        }
    }

    @Test
    fun controlAKeyedRecordIsSentWithItsKeyOnACopy() = runBlocking<Unit> {
        val s = seeded()
        val id = stored(s, loginJson("Shed", recordJson(str(KEY))))
        val g = s.engine.newMoveGesture(id, s.personal, del = false)
        s.engine.runGesture(g)
        val sent = puts(s).single { it.itemId == g.newItemId }
        assertEquals(KEY, opened(s, sent.itemId, sent.item!!).login?.passkey?.privateKey)
    }

    @Test
    fun aSaveReadsTheStoredItemWithItsQueuedChange_aDeadRecordDroppedThereIsNotAddedBack() = runBlocking<Unit> {
        for ((text, label) in BLANK_TEXTS) {
            val s = seeded(DurableCache())
            val id = stored(s, loginJson("Shed", recordJson(str(text))))
            val first = assertNotNull(s.engine.open(id), label).doc
            assertEquals(text, first.login?.passkey?.privateKey, "$label: the stored login holds the dead record")
            s.server.offline = true
            assertEquals(SaveOutcome.QUEUED, s.engine.save(id, first.copy(name = "Shed 2"), s.personal), "$label: the first save is queued")
            assertNull(s.engine.open(id)?.doc?.login?.passkey, "$label: the queued change holds no record")
            val pending = s.cache.pending().map { it.mutationId }
            assertFailsWith<IllegalArgumentException>("$label: a save carrying the record again adds one") {
                s.engine.save(id, first.copy(name = "Shed 3"), s.personal)
            }
            assertEquals(pending, s.cache.pending().map { it.mutationId }, "$label: nothing more is queued")
            assertEquals("Shed 2", s.engine.open(id)?.doc?.name, "$label: the item stays as the queue left it")
            val later = assertNotNull(s.engine.open(id), label).doc
            assertEquals(SaveOutcome.QUEUED, s.engine.save(id, later.copy(name = "Shed 4"), s.personal), "$label: a save of the item as it shows goes")
            assertTrue(s.server.pushes.isEmpty(), "$label: nothing reached the server")
        }
    }
}
