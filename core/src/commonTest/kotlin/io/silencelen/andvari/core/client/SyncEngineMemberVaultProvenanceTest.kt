package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Where a member's key came from, on the sync engine. A key now comes only from the account's own wrap, so no
 * fresh row marks a vault as received by a member grant; the engine's readers then rest on what is persisted.
 *
 * - A vault the vault-log engine adopted as a member carries a self-wrap bound to the vault's genesis, which the
 *   sync engine never opens: such a device holds no key for it, and so never counts it as a vault it created.
 * - A mark persisted before (a vault this device received as a member) is kept, and still keeps the vault from
 *   being counted as one this account created, so its arrival is told as an addition.
 */
class SyncEngineMemberVaultProvenanceTest {

    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)
    private val masterPhrase = "correct horse battery staple"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private class Enrolled(val reg: RegisterRequest, val account: Account)

    private fun enroll(email: String): Enrolled {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp = Escrow.fingerprint(crypto, recovery.publicKey)
        val (reg, account) = Account.enroll("inv", email, email, masterPhrase, kdf, recovery.publicKey, fp, "dev", crypto)
        return Enrolled(reg, account)
    }

    /** Serves [full] on the first pull, then each of [deltas] once, then empty deltas; records every self-wrap PUT. */
    private class FakeServer(val full: SyncResponse, deltas: List<SyncResponse>) {
        val deltas = ArrayDeque(deltas)
        val selfWraps = mutableListOf<String>()
    }

    private fun api(server: FakeServer): AndvariApi {
        val engine = MockEngine { req ->
            val path = req.url.encodedPath
            val jsonHeaders = headersOf(HttpHeaders.ContentType, "application/json")
            when {
                path == "/api/v1/sync" -> {
                    val since = req.url.parameters["since"]?.toLongOrNull() ?: 0L
                    val resp = if (since == 0L) server.full else server.deltas.removeFirstOrNull() ?: SyncResponse(
                        rev = since, full = false, vaults = emptyList(), grants = emptyList(),
                        items = emptyList(), removedGrants = emptyList(),
                    )
                    respond(json.encodeToString(SyncResponse.serializer(), resp), HttpStatusCode.OK, jsonHeaders)
                }
                req.method == HttpMethod.Put && path.endsWith("/grant/self-wrap") -> {
                    server.selfWraps.add(path)
                    respond("""{"rev":99}""", HttpStatusCode.OK, jsonHeaders)
                }
                else -> respond("""{"error":"not_found","message":"unexpected $path"}""", HttpStatusCode.NotFound, jsonHeaders)
            }
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
    }

    private class Shared(val member: Enrolled, val vaultId: String, val metaBlob: String, val vk: ByteArray)

    /** A housemate creates "Household"; [Shared.vk] is its key, read from the housemate's own wrap. */
    private fun household(tag: String): Shared {
        val member = enroll("prov-member-$tag@example.com")
        val mate = enroll("prov-mate-$tag@example.com")
        val shared = mate.account.buildCreateSharedVault("Household")
        val vk = Envelope.openB64(crypto, mate.account.uvkCopyForPlatformWrap(), shared.request.wrappedVk, Ad.vk(shared.vaultId, mate.reg.userId))
        return Shared(member, shared.vaultId, shared.request.metaBlob, vk)
    }

    /** The first pull holds only the member's personal vault; the next one brings the shared vault's member row. */
    private fun serverFor(s: Shared, wrappedVk: String): FakeServer = FakeServer(
        SyncResponse(
            rev = 7, full = true,
            vaults = listOf(WireVault(s.member.account.personalVaultId, "personal", 1, "", 0)),
            grants = emptyList(), items = emptyList(), removedGrants = emptyList(),
        ),
        listOf(
            SyncResponse(
                rev = 8, full = false,
                vaults = listOf(WireVault(s.vaultId, "shared", 8, s.metaBlob, 0)),
                grants = listOf(WireGrant(s.vaultId, s.member.reg.userId, "writer", wrappedVk, 8, null)),
                items = emptyList(), removedGrants = emptyList(),
            ),
        ),
    )

    @Test
    fun aVaultTheLogEngineAdoptedGivesThisDeviceNoKeyAndIsNeverCountedOwnCreated() = runBlocking<Unit> {
        val s = household("engine")
        val genesisHash = Bytes.toHexLower(crypto.sha256("household genesis".encodeToByteArray()))
        val engineWrap = Envelope.sealB64(crypto, s.member.account.uvkCopyForPlatformWrap(), s.vk, Ad.vkShared(s.vaultId, s.member.reg.userId, genesisHash))
        val server = serverFor(s, engineWrap)
        val device = s.member.account
        val engine = SyncEngine(api(server), device, InMemoryVaultCache())
        engine.sync()
        engine.sync()

        assertFalse(device.hasVault(s.vaultId), "a genesis-bound self-wrap is not opened here")
        assertFalse(device.keyFromOwnUvkWrap(s.vaultId), "no key from the account's own wrap, so not a vault this account created")
        assertTrue(engine.notices().none { it.vaultId == s.vaultId && it.kind == "added" })
        assertTrue(server.selfWraps.isEmpty(), "nothing is wrapped from a key this device does not hold")
    }

    @Test
    fun aPersistedMemberReceivedMarkIsKeptAndStillCountsTheVaultAsReceived() = runBlocking<Unit> {
        // The mark a device persisted before, for a vault whose own wrap it already holds.
        val marked = household("marked")
        val markedWrap = Envelope.sealB64(crypto, marked.member.account.uvkCopyForPlatformWrap(), marked.vk, Ad.vk(marked.vaultId, marked.member.reg.userId))
        val cache = InMemoryVaultCache()
        cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(marked.vaultId)))
        val engine = SyncEngine(api(serverFor(marked, markedWrap)), marked.member.account, cache)
        engine.sync()
        engine.sync()

        assertTrue(marked.member.account.hasVault(marked.vaultId), "the account's own wrap opens")
        assertFalse(marked.member.account.keyArrivedByMemberGrant(marked.vaultId), "no fresh row sets the in-memory mark")
        assertTrue(engine.receivedAsMember(marked.vaultId), "the persisted mark is read")
        assertEquals(listOf("added"), engine.notices().filter { it.vaultId == marked.vaultId }.map { it.kind }, "not counted as created here")
        assertTrue(assertNotNull(cache.clientState(SyncEngine.MEMBER_GRANTED_KEY)).contains(marked.vaultId), "the mark is kept")
        assertTrue(engine.accountState.doc.receivedAsMember(marked.vaultId), "and joins the account state's record")
        val restarted = SyncEngine(api(serverFor(marked, markedWrap)), marked.member.account, cache)
        assertTrue(restarted.receivedAsMember(marked.vaultId), "and read again after a restart")

        // The same row with no mark: the key from the account's own wrap is counted as created here, so nothing is told.
        val unmarked = household("unmarked")
        val unmarkedWrap = Envelope.sealB64(crypto, unmarked.member.account.uvkCopyForPlatformWrap(), unmarked.vk, Ad.vk(unmarked.vaultId, unmarked.member.reg.userId))
        val plain = SyncEngine(api(serverFor(unmarked, unmarkedWrap)), unmarked.member.account, InMemoryVaultCache())
        plain.sync()
        plain.sync()
        assertTrue(unmarked.member.account.hasVault(unmarked.vaultId))
        assertFalse(plain.receivedAsMember(unmarked.vaultId))
        assertTrue(plain.notices().none { it.vaultId == unmarked.vaultId })
    }

    @Test
    fun theAccountStatesMemberReceivedRecordAloneStillCountsTheVaultAsReceived() = runBlocking<Unit> {
        // Another device of this account recorded the vault as received as a member; this device has no mark of its own.
        val s = household("account")
        val wrap = Envelope.sealB64(crypto, s.member.account.uvkCopyForPlatformWrap(), s.vk, Ad.vk(s.vaultId, s.member.reg.userId))
        val cache = InMemoryVaultCache()
        val engine = SyncEngine(api(serverFor(s, wrap)), s.member.account, cache)
        engine.accountState.updateLocal { AccountState.withMemberReceived(it, listOf(s.vaultId), 1L) }
        engine.sync()
        engine.sync()

        assertTrue(s.member.account.hasVault(s.vaultId), "the account's own wrap opens")
        assertFalse(cache.clientState(SyncEngine.MEMBER_GRANTED_KEY).orEmpty().contains(s.vaultId), "this device holds no mark of its own")
        assertTrue(engine.receivedAsMember(s.vaultId), "the account state's record is read")
        assertEquals(listOf("added"), engine.notices().filter { it.vaultId == s.vaultId }.map { it.kind }, "not counted as created here")
    }
}
