package io.silencelen.andvari.core.client

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.CryptoException
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.Escrow
import io.silencelen.andvari.core.crypto.KdfParams
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.AccountKeys
import io.silencelen.andvari.core.model.PersonalWrap
import io.silencelen.andvari.core.model.PersonalWrapPut
import io.silencelen.andvari.core.model.RegisterRequest
import io.silencelen.andvari.core.model.SyncResponse
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireVault
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Security review 2026-10, root cause A §4 / §8.5 (branch A5): "personal" is a client-held, UVK-authenticated
 * property (`AccountKeys.personalWrap`), never a server `type` label or `role`.
 *
 * The A1 residue this closes: a hostile server that strips a vault's seal and relabels `role=owner`, or (the
 * simplest form) relabels an OWNER-created shared vault `type=personal`, used to make that vault the
 * default save destination, the import target and the usage-ledger key, all readable by co-members.
 */
class PersonalVaultIdentityTest {

    private val crypto = createCryptoProvider()
    private val kdf = KdfParams(ops = 1, memBytes = 8192)
    private val password = "correct horse battery staple"
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private class Enrolled(val reg: RegisterRequest, val account: Account, val keys: AccountKeys)

    /** The unlock floor: an in-session proof derives only under it. */
    private val floor = KdfParams(ops = KdfUpgrade.MIN_OPS, memBytes = KdfUpgrade.MIN_MEM_BYTES)

    private fun enroll(email: String, params: KdfParams = kdf): Enrolled {
        val recovery = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
        val fp = Escrow.fingerprint(crypto, recovery.publicKey)
        val (reg, account) = Account.enroll("inv", email, email, password, params, recovery.publicKey, fp, "dev", crypto)
        return Enrolled(
            reg, account,
            AccountKeys(
                kdfSalt = reg.kdfSalt, kdfParams = reg.kdfParams, wrappedUvk = reg.wrappedUvk,
                encryptedIdentitySeed = reg.encryptedIdentitySeed, identityPub = reg.identityPub,
                escrowFingerprint = reg.escrow!!.fingerprint,
            ),
        )
    }

    /** A scripted server: the sync feed, plus capture of every personal-wrap PUT. */
    private class FakeServer(val feed: SyncResponse, val keys: AccountKeys? = null) {
        val personalWrapPuts = mutableListOf<String>()
        /** The proof header each personal-wrap PUT carried (null: none). */
        val personalWrapProofs = mutableListOf<String?>()
        var personalWrapStatus = HttpStatusCode.OK
        /** Every request the server saw, as method and path. */
        val requests = mutableListOf<String>()
    }

    private val proofs = io.silencelen.andvari.core.client.onboard.FakeProofs(crypto, "http://fake")

    private fun api(server: FakeServer): AndvariApi {
        val json = this.json
        val proofs = this.proofs
        val engine = MockEngine { req ->
            val path = req.url.encodedPath
            server.requests.add("${req.method.value} $path")
            val ct = headersOf(HttpHeaders.ContentType, "application/json")
            val text = when (val b = req.body) {
                is TextContent -> b.text
                is io.ktor.http.content.OutgoingContent.ByteArrayContent -> b.bytes().decodeToString()
                else -> ""
            }
            when {
                path == "/api/v1/sync" -> respond(json.encodeToString(SyncResponse.serializer(), server.feed), HttpStatusCode.OK, ct)
                path.startsWith("/api/v1/vaults/") && path.endsWith("/members") && req.method == HttpMethod.Get -> respond("[]", HttpStatusCode.OK, ct)
                path == "/api/v1/account/keys" && server.keys != null ->
                    respond(json.encodeToString(AccountKeys.serializer(), server.keys), HttpStatusCode.OK, ct)
                path == "/api/v1/account/challenge" && req.method == HttpMethod.Post -> {
                    val c = json.decodeFromString(io.silencelen.andvari.core.model.wire.ChallengeRequest.serializer(), text)
                    val answer = io.silencelen.andvari.core.model.wire.ChallengeResponse(proofs.issue(c.purpose), 0)
                    respond(json.encodeToString(io.silencelen.andvari.core.model.wire.ChallengeResponse.serializer(), answer), HttpStatusCode.OK, ct)
                }
                path == "/api/v1/account/personal-wrap" && req.method == HttpMethod.Put -> {
                    server.personalWrapProofs.add(req.headers[io.silencelen.andvari.core.crypto.AuthProof.HEADER])
                    server.personalWrapPuts.add(text)
                    if (server.personalWrapStatus == HttpStatusCode.OK) respond("ok", HttpStatusCode.OK)
                    else respond("""{"error":"personal_wrap_exists","message":"conflict"}""", server.personalWrapStatus, ct)
                }
                else -> respond("""{"error":"not_found","message":"unexpected $path"}""", HttpStatusCode.NotFound, ct)
            }
        }
        return AndvariApi("http://fake", HttpClient(engine), Tokens("access", "refresh"))
    }

    private fun personalRow(e: Enrolled, type: String = "personal") =
        WireVault(e.reg.personalVault.vaultId, type, 2, e.reg.personalVault.metaBlob, 0)

    private fun personalGrant(e: Enrolled) =
        WireGrant(e.reg.personalVault.vaultId, e.reg.userId, "owner", e.reg.personalVault.wrappedVk, 2, null)

    /**
     * THE A1 RESIDUE, in its simplest form: the victim OWNS a shared vault (its grant is a bare UVK wrap on
     * an owner row, exactly like the personal one), the server relabels it `personal` and withholds the
     * real personal row. Before A5 that vault became the personal vault. Now there is no personal wrap
     * and the §8.5 rule does not auto-pick a vault not named "Personal": no personal vault, fail closed.
     */
    @Test
    fun aRelabelledOwnerSharedVaultIsNotPersonal_onSyncOrHydrate() = runBlocking<Unit> {
        val victim = enroll("owner-relabel@example.com")
        val shared = victim.account.buildCreateSharedVault("Household")
        val feed = SyncResponse(
            rev = 9, full = true,
            vaults = listOf(WireVault(shared.vaultId, "personal", 4, shared.request.metaBlob, 0)),
            grants = listOf(WireGrant(shared.vaultId, victim.reg.userId, "owner", shared.request.wrappedVk, 4, null)),
            items = emptyList(), removedGrants = emptyList(),
        )
        val server = FakeServer(feed)
        val cache = InMemoryVaultCache()

        val fresh = Account.unlock(victim.reg.userId, password, victim.keys, crypto)
        SyncEngine(api(server), fresh, cache).sync()
        assertTrue(fresh.hasVault(shared.vaultId))
        assertNotEquals(shared.vaultId, fresh.personalVaultId, "a server label must never make an owned shared vault personal")
        assertEquals("", fresh.personalVaultId)
        assertTrue(runCatching { fresh.sealUsage("{}".encodeToByteArray()) }.isFailure, "no personal vault ⇒ no ledger under a shared VK")

        val restarted = Account.unlock(victim.reg.userId, password, victim.keys, crypto)
        SyncEngine(api(server), restarted, cache).hydrate()
        assertNotEquals(shared.vaultId, restarted.personalVaultId, "hydrate() must refuse the same relabel")
    }

    /** With the personal wrap in AccountKeys, the server's labels are irrelevant: it can swap them both. */
    @Test
    fun thePersonalWrapDecidesEvenWhenTheServerSwapsLabels() = runBlocking<Unit> {
        val victim = enroll("wrap-decides@example.com")
        val housemate = enroll("wrap-mate@example.com")
        val owned = victim.account.buildCreateSharedVault("Personal") // even NAMED Personal
        val memberVault = housemate.account.buildCreateSharedVault("Household")
        // The A1 residue proper: a member self-wrap (bare UVK wrap of OURS) whose seal the server stripped
        // and whose role it relabelled owner.
        val selfWrap = Envelope.sealB64(crypto, victim.account.uvkCopyForPlatformWrap(), crypto.randomBytes(32), Ad.vk(memberVault.vaultId, victim.reg.userId))
        val feed = SyncResponse(
            rev = 9, full = true,
            vaults = listOf(
                personalRow(victim, type = "shared"),
                WireVault(owned.vaultId, "personal", 4, owned.request.metaBlob, 0),
                WireVault(memberVault.vaultId, "personal", 5, memberVault.request.metaBlob, 0),
            ),
            grants = listOf(
                personalGrant(victim),
                WireGrant(owned.vaultId, victim.reg.userId, "owner", owned.request.wrappedVk, 4, null),
                WireGrant(memberVault.vaultId, victim.reg.userId, "owner", selfWrap, 5, null),
            ),
            items = emptyList(), removedGrants = emptyList(),
        )
        val keys = victim.keys.copy(personalWrap = victim.reg.personalWrap)
        val account = Account.unlock(victim.reg.userId, password, keys, crypto)
        assertEquals(Account.PersonalStatus.CONFIRMED, account.personalStatus)
        val engine = SyncEngine(api(FakeServer(feed)), account, InMemoryVaultCache())
        engine.sync()
        // A9 (M-2): a fresh device with no designation on record confirms the served wrap once; the labels still decide nothing.
        assertEquals(Account.PersonalStatus.PROPOSED, account.personalStatus)
        engine.describePersonalChange()
        engine.acceptPersonalChange()
        assertEquals(victim.reg.personalVault.vaultId, account.personalVaultId)
        val types = engine.vaultInfos().associate { it.vaultId to it.type }
        assertEquals("personal", types[victim.reg.personalVault.vaultId], "type is derived from the wrap, not the label")
        assertEquals("shared", types[owned.vaultId])
        assertEquals("shared", types[memberVault.vaultId])
        assertNull(engine.personalVaultChoices)
    }

    /** A served personal wrap that does not open is an anomaly: no personal vault, no label fallback, and no
     *  migration auto-pick papering over it (only a re-designation with a password reauth replaces it). */
    @Test
    fun anUnreadablePersonalWrapFailsClosed() = runBlocking<Unit> {
        val victim = enroll("unreadable@example.com")
        // The server re-serves the OWNER wrap (Ad.vk) as the personal wrap: it never opens under vk-personal.
        val forged = PersonalWrap(victim.reg.personalVault.vaultId, victim.reg.personalVault.wrappedVk)
        val account = Account.unlock(victim.reg.userId, password, victim.keys.copy(personalWrap = forged), crypto)
        assertEquals(Account.PersonalStatus.UNREADABLE, account.personalStatus)
        val server = FakeServer(SyncResponse(9, true, listOf(personalRow(victim)), listOf(personalGrant(victim)), emptyList(), emptyList()))
        SyncEngine(api(server), account, InMemoryVaultCache()).sync()
        assertEquals("", account.personalVaultId)
        assertTrue(server.personalWrapPuts.isEmpty(), "no automatic re-mint over an unreadable wrap")
    }

    /** §8.5 as amended by the A5 review (H-1): even the honest single "Personal" vault is NOT picked
     *  automatically. The client asks; the human's answer mints the wrap, which then opens under
     *  vk-personal to that vault's key and is cached on the device. */
    @Test
    fun theMigrationAsksAndOnlyTheHumansAnswerMintsTheWrap() = runBlocking<Unit> {
        val victim = enroll("migrate@example.com")
        val other = victim.account.buildCreateSharedVault("Household")
        val server = FakeServer(
            SyncResponse(
                9, true,
                listOf(personalRow(victim), WireVault(other.vaultId, "shared", 3, other.request.metaBlob, 0)),
                listOf(personalGrant(victim), WireGrant(other.vaultId, victim.reg.userId, "owner", other.request.wrappedVk, 3, null)),
                emptyList(), emptyList(),
            ),
        )
        val account = Account.unlock(victim.reg.userId, password, victim.keys, crypto) // pre-A5 account: no wrap
        assertEquals(Account.PersonalStatus.ABSENT, account.personalStatus)
        val stored = mutableListOf<PersonalWrap>()
        val cache = InMemoryVaultCache()
        val engine = SyncEngine(api(server), account, cache).also { it.onPersonalWrapStored = { w -> stored.add(w) } }
        engine.sync()
        assertEquals("", account.personalVaultId, "no automatic pick")
        assertTrue(server.personalWrapPuts.isEmpty(), "nothing minted without the human")
        assertEquals(setOf(victim.reg.personalVault.vaultId, other.vaultId), engine.personalVaultChoices!!.map { it.vaultId }.toSet())

        engine.confirmPersonalVault(engine.proposePersonalVault(victim.reg.personalVault.vaultId), null)
        assertEquals(victim.reg.personalVault.vaultId, account.personalVaultId)
        assertEquals(Account.PersonalStatus.CONFIRMED, account.personalStatus)
        val put = json.decodeFromString(PersonalWrapPut.serializer(), server.personalWrapPuts.single())
        assertNull(put.currentAuthKey, "a first set needs no reauth")
        val vk = Envelope.openB64(crypto, victim.account.uvkCopyForPlatformWrap(), put.wrappedVk, Ad.vkPersonal(put.vaultId, victim.reg.userId))
        val ownerVk = Envelope.openB64(crypto, victim.account.uvkCopyForPlatformWrap(), victim.reg.personalVault.wrappedVk, Ad.vk(put.vaultId, victim.reg.userId))
        assertTrue(vk.contentEquals(ownerVk))
        assertEquals(1, stored.size)
        assertTrue(cache.clientState("personal.wrap")!!.contains(put.vaultId), "the device caches the wrap it now holds")
    }

    /** Ambiguity asks; the answer and a later re-designation (Q9) only accept a vault keyed from our own UVK
     *  wrap, and a re-designation carries the fresh password proof. */
    @Test
    fun ambiguityAsksAndReDesignationIsAllowedWithReauth() = runBlocking<Unit> {
        val victim = enroll("ask@example.com", floor)
        val housemate = enroll("ask-mate@example.com")
        val owned = victim.account.buildCreateSharedVault("Personal")
        val sealedVault = housemate.account.buildCreateSharedVault("Personal")
        // The victim's row carries its own UVK self-wrap of the housemate's vault key (the housemate's wrap opened
        // under the housemate's UVK).
        val housemateVk = Envelope.openB64(crypto, housemate.account.uvkCopyForPlatformWrap(), sealedVault.request.wrappedVk, Ad.vk(sealedVault.vaultId, housemate.reg.userId))
        val memberSelfWrap = Envelope.sealB64(crypto, victim.account.uvkCopyForPlatformWrap(), housemateVk, Ad.vk(sealedVault.vaultId, victim.reg.userId))
        val server = FakeServer(
            SyncResponse(
                9, true,
                listOf(personalRow(victim), WireVault(owned.vaultId, "personal", 3, owned.request.metaBlob, 0), WireVault(sealedVault.vaultId, "personal", 4, sealedVault.request.metaBlob, 0)),
                listOf(
                    personalGrant(victim),
                    WireGrant(owned.vaultId, victim.reg.userId, "owner", owned.request.wrappedVk, 3, null),
                    WireGrant(sealedVault.vaultId, victim.reg.userId, "writer", memberSelfWrap, 4, null),
                ),
                emptyList(), emptyList(),
            ),
            keys = victim.keys,
        )
        val account = Account.unlock(victim.reg.userId, password, victim.keys, crypto)
        // A member from before: this device persisted that the housemate's vault came to it as a member.
        val cache = InMemoryVaultCache()
        cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(sealedVault.vaultId)))
        val engine = SyncEngine(api(server), account, cache)
        engine.sync()
        assertEquals("", account.personalVaultId, "two candidates: no automatic pick, no default destination")
        assertEquals(setOf(victim.reg.personalVault.vaultId, owned.vaultId), engine.personalVaultChoices!!.map { it.vaultId }.toSet(), "the vault received as a member is never offered")
        assertTrue(server.personalWrapPuts.isEmpty())
        assertFailsWith<Exception> { engine.proposePersonalVault(sealedVault.vaultId) }

        engine.confirmPersonalVault(engine.proposePersonalVault(victim.reg.personalVault.vaultId), null)
        assertEquals(victim.reg.personalVault.vaultId, account.personalVaultId)
        assertNull(engine.personalVaultChoices)

        // The re-designation road is closed: it refuses before any key is derived, sends nothing and changes nothing.
        assertEquals(setOf(victim.reg.personalVault.vaultId, owned.vaultId), engine.redesignationChoices().map { it.vaultId }.toSet())
        val proposal = engine.proposePersonalVault(owned.vaultId)
        val putsBefore = server.personalWrapPuts.toList()
        val seenBefore = server.requests.size
        assertFailsWith<UnsupportedOperationException> { engine.redesignatePersonalVault(proposal, password) }
        assertEquals(seenBefore, server.requests.size, "the closed road sends no request at all")
        assertEquals(putsBefore, server.personalWrapPuts, "no replacement wrap is sent")
        assertEquals(victim.reg.personalVault.vaultId, account.personalVaultId, "the designation in force is unchanged")
        assertNull(engine.personalVaultChoices)
    }

    /** The proved personal-wrap call refuses before it signs or sends anything, and leaves the caller's key alone. */
    @Test
    fun theProvedPersonalWrapCallIsClosed() = runBlocking<Unit> {
        val server = FakeServer(SyncResponse(1, true, emptyList(), emptyList(), emptyList(), emptyList()))
        val signSecret = ByteArray(32) { (it + 1).toByte() }
        val put = PersonalWrapPut("vault-a1", "wrapped-a1")
        assertFailsWith<UnsupportedOperationException> { api(server).putPersonalWrapProved(put, signSecret, "user-a1") }
        assertTrue(server.requests.isEmpty(), "no challenge and no PUT: ${server.requests}")
        assertTrue(server.personalWrapPuts.isEmpty())
        assertEquals(ByteArray(32) { (it + 1).toByte() }.toList(), signSecret.toList(), "the caller still owns the key it passed")
    }

    private class MemberVaultBed(val engine: SyncEngine, val personalId: String, val memberVaultId: String)

    /** The account's personal vault, plus a housemate's vault whose row carries the account's own self-wrap and which
     *  this device persisted as received as a member. */
    private suspend fun memberVaultBed(tag: String): MemberVaultBed {
        val victim = enroll("member-bed-$tag@example.com")
        val housemate = enroll("member-bed-mate-$tag@example.com")
        val shared = housemate.account.buildCreateSharedVault("Household")
        val vk = Envelope.openB64(crypto, housemate.account.uvkCopyForPlatformWrap(), shared.request.wrappedVk, Ad.vk(shared.vaultId, housemate.reg.userId))
        val selfWrap = Envelope.sealB64(crypto, victim.account.uvkCopyForPlatformWrap(), vk, Ad.vk(shared.vaultId, victim.reg.userId))
        val server = FakeServer(
            SyncResponse(
                9, true,
                listOf(personalRow(victim), WireVault(shared.vaultId, "shared", 4, shared.request.metaBlob, 0)),
                listOf(personalGrant(victim), WireGrant(shared.vaultId, victim.reg.userId, "writer", selfWrap, 4, null)),
                emptyList(), emptyList(),
            ),
        )
        val account = Account.unlock(victim.reg.userId, password, victim.keys, crypto)
        val cache = InMemoryVaultCache()
        cache.setClientState(SyncEngine.MEMBER_GRANTED_KEY, TrustRecords.encodeIdSet(listOf(shared.vaultId)))
        val engine = SyncEngine(api(server), account, cache)
        engine.sync()
        assertTrue(account.hasVault(shared.vaultId), "the account's own wrap opens")
        assertTrue(engine.receivedAsMember(shared.vaultId), "the persisted mark is read")
        return MemberVaultBed(engine, victim.reg.personalVault.vaultId, shared.vaultId)
    }

    /** A vault received as a member is never among the personal-vault choices, though its key is in the account's own wrap. */
    @Test
    fun aVaultReceivedAsAMemberIsNeverOfferedAsThePersonalVault() = runBlocking<Unit> {
        val bed = memberVaultBed("choices")
        assertFalse(bed.engine.personalCandidates().single { it.vaultId == bed.memberVaultId }.ownUvkWrap)
        assertTrue(bed.engine.personalCandidates().single { it.vaultId == bed.personalId }.ownUvkWrap)
        assertTrue(bed.engine.personalVaultChoices.orEmpty().none { it.vaultId == bed.memberVaultId })
    }

    /** A vault received as a member is never proposed as the personal vault; the account's own vault still is. */
    @Test
    fun aVaultReceivedAsAMemberIsNeverProposedAsThePersonalVault() = runBlocking<Unit> {
        val bed = memberVaultBed("propose")
        assertFailsWith<CryptoException> { bed.engine.proposePersonalVault(bed.memberVaultId) }
        assertEquals(bed.personalId, bed.engine.proposePersonalVault(bed.personalId).vaultId)
    }

    /** A vault received as a member is never listed for a re-designation; the account's own vault still is. */
    @Test
    fun aVaultReceivedAsAMemberIsNeverListedForReDesignation() = runBlocking<Unit> {
        val bed = memberVaultBed("redesignate")
        val choices = bed.engine.redesignationChoices().map { it.vaultId }
        assertTrue(bed.personalId in choices)
        assertFalse(bed.memberVaultId in choices)
    }

    /** Enrolment sends the wrap with the register, and it opens under vk-personal for the new account. */
    @Test
    fun enrolmentSendsThePersonalWrap() {
        val e = enroll("enrol-wrap@example.com")
        val pw = e.reg.personalWrap!!
        assertEquals(e.reg.personalVault.vaultId, pw.vaultId)
        val account = Account.unlock(e.reg.userId, password, e.keys.copy(personalWrap = pw), crypto)
        assertEquals(Account.PersonalStatus.CONFIRMED, account.personalStatus)
        assertEquals(pw.vaultId, account.personalVaultId)
        assertEquals(Account.PersonalStatus.CONFIRMED, e.account.personalStatus)
    }

    // ---- H-1 (A5 review): a WITHHELD wrap must never hand "personal" back to the server's label ----

    /**
     * The hostile feed of H-1: the wrap is withheld, the real personal vault is relabelled `shared`, and a
     * housemate's vault NAMED "Personal" reaches the victim as a bare UVK self-wrap on an owner-labelled row
     * whose seal the server stripped, labelled `personal`. Every pre-fix §8.5 condition holds for it.
     */
    private class H1Feed(val victim: Enrolled, val decoyId: String, val feed: SyncResponse)

    private fun h1Feed(): H1Feed {
        val victim = enroll("h1-victim-${crypto.randomBytes(4).joinToString("") { (it.toInt() and 0xff).toString(16) }}@example.com")
        val mate = enroll("h1-mate-${crypto.randomBytes(4).joinToString("") { (it.toInt() and 0xff).toString(16) }}@example.com")
        val decoy = mate.account.buildCreateSharedVault("Personal")
        val decoyVk = Envelope.openB64(crypto, mate.account.uvkCopyForPlatformWrap(), decoy.request.wrappedVk, Ad.vk(decoy.vaultId, mate.reg.userId))
        val selfWrap = Envelope.sealB64(crypto, victim.account.uvkCopyForPlatformWrap(), decoyVk, Ad.vk(decoy.vaultId, victim.reg.userId))
        val feed = SyncResponse(
            rev = 9, full = true,
            vaults = listOf(personalRow(victim, type = "shared"), WireVault(decoy.vaultId, "personal", 5, decoy.request.metaBlob, 0)),
            grants = listOf(personalGrant(victim), WireGrant(decoy.vaultId, victim.reg.userId, "owner", selfWrap, 5, null)),
            items = emptyList(), removedGrants = emptyList(),
        )
        return H1Feed(victim, decoy.vaultId, feed)
    }

    @Test
    fun h1_freshDevice_aWithheldWrapNeverLetsTheLabelPickOrMintAWrap() = runBlocking<Unit> {
        val h = h1Feed()
        val server = FakeServer(h.feed)
        val account = Account.unlock(h.victim.reg.userId, password, h.victim.keys, crypto) // wrap withheld
        val engine = SyncEngine(api(server), account, InMemoryVaultCache())
        engine.sync()
        assertNotEquals(h.decoyId, account.personalVaultId, "the server's label must not choose personal")
        assertEquals("", account.personalVaultId, "a fresh device with no wrap ASKS")
        assertTrue(server.personalWrapPuts.isEmpty(), "no wrap is minted without an explicit human choice")
        // The question offers every vault on our own UVK wrap, label or not.
        assertEquals(setOf(h.victim.reg.personalVault.vaultId, h.decoyId), engine.personalVaultChoices!!.map { it.vaultId }.toSet())
        engine.hydrate()
        assertEquals("", account.personalVaultId)
    }

    @Test
    fun h1_existingDevice_aWithheldWrapIsAnAnomalyAndKeepsTheCachedPersonal() = runBlocking<Unit> {
        val h = h1Feed()
        val cache = InMemoryVaultCache()
        // Earlier session: the wrap was served, so this device has seen it.
        val first = Account.unlock(h.victim.reg.userId, password, h.victim.keys.copy(personalWrap = h.victim.reg.personalWrap), crypto)
        SyncEngine(api(FakeServer(h.feed)), first, cache).also { it.sync(); it.describePersonalChange(); it.acceptPersonalChange() } // A9: confirmed once
        assertEquals(h.victim.reg.personalVault.vaultId, first.personalVaultId)

        // Now the server withholds it and serves the hostile labels (as a delta: the cursor has moved).
        val server = FakeServer(h.feed.copy(rev = 10, full = false))
        val again = Account.unlock(h.victim.reg.userId, password, h.victim.keys, crypto)
        val engine = SyncEngine(api(server), again, cache)
        engine.hydrate()
        engine.sync()
        assertEquals("WITHHELD", again.personalStatus.name, "an absent wrap after one was seen is an anomaly, not 'unmigrated'")
        assertEquals(h.victim.reg.personalVault.vaultId, again.personalVaultId, "the device keeps the wrap it already authenticated")
        assertTrue(server.personalWrapPuts.isEmpty())
        assertNull(engine.personalVaultChoices, "no migration question over a withheld wrap")
    }
}
