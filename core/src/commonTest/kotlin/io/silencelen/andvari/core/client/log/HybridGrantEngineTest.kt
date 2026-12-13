package io.silencelen.andvari.core.client.log

import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridUnopenableException
import io.silencelen.andvari.core.crypto.KeyPairBytes
import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.GrantBytes
import io.silencelen.andvari.core.trust.GrantFields
import io.silencelen.andvari.core.trust.GrantSpy
import io.silencelen.andvari.core.trust.LogEntry
import io.silencelen.andvari.core.trust.PinAsHeld
import io.silencelen.andvari.core.trust.VaultGrant
import io.silencelen.andvari.core.trust.VaultLog
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The grants through the vault-log engine every app and the command-line tool use,
 * over [SentPlaceBed]'s trimmed server (only its `Server`, `SharedState`, `Person` and clock are used):
 *
 * - an addition seals the grant as 0x02 to the member's pinned X25519 key and the ML-KEM key the pin anchors, and the
 *   member's own engine opens it; the grant frame the engine sealed is wiped;
 * - an `ek` the anchor does not cover (one the server serves, one that replaced the pinned key), and a pin with no `ek`
 *   ("link again"), are refused before any encapsulation, and NOTHING is sent: no entry, no grant, nothing held;
 * - a held addition whose member's pinned `ek` changed since it was signed is let go, never sent again;
 * - a grant row in the 0x01 form is `old_seal` and is never opened, even when the old reader would have taken it;
 * - a served grant of exactly 3,551 characters is read; one of 3,552 is refused before any key is used; nothing the
 *   engine posts is longer than 3,551.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantEngineTest : SentPlaceBed() {

    private companion object {
        const val BOUND_MS = 60_000L
        const val OWNER = "11111111-1111-4111-8111-111111111111"
        const val MEMBER = "22222222-2222-4222-8222-222222222222"
        const val OTHER = "33333333-3333-4333-8333-333333333333"
    }

    private fun bounded(body: suspend () -> Unit) = runBlocking<Unit> { withTimeout(BOUND_MS) { body() } }

    // Each person's ML-KEM pair comes from the same 32-byte seed as the bed derives its X25519 and Ed25519 keys from.
    private val owner = Person(crypto, OWNER, 41)
    private val member = Person(crypto, MEMBER, 42)
    private val other = Person(crypto, OTHER, 43)
    private fun kemOf(seed: Int): KeyPairBytes = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { seed.toByte() })
    private val ownerKem = kemOf(41)
    private val memberKem = kemOf(42)
    private val otherKem = kemOf(43)

    /** The member's ML-KEM key after linking again with a new key (the same identity key): seed 44. */
    private val memberKemAfterRelink = kemOf(44)

    private fun sha(a: ByteArray) = crypto.sha256(a)

    /** The pin of [p] as it was made through a link: its own ek, anchored by the identity fingerprint the device compared. */
    private fun pinOf(p: Person, kem: KeyPairBytes) = PinAsHeld(p.pub, true, kem.publicKey, sha(kem.publicKey))

    private fun engineOf(server: Server, p: Person, kem: KeyPairBytes, pins: Map<String, PinAsHeld?>, provider: CryptoProvider = crypto): StoredVaultLogs =
        S.engine(
            p.userId, p.sign, p.box, kem, p.uvk, server.client(p.userId), provider, MemoryDeviceState(), SharedState(),
            S.host({ v -> server.grants[v to p.userId] }, { u -> pins[u] }), { now },
        )

    /** The owner's engine, with [pins] for the member, and a new vault it created. */
    private suspend fun ownerWithVault(server: Server, pins: Map<String, PinAsHeld?>, provider: CryptoProvider = crypto): Pair<StoredVaultLogs, String> {
        val a = engineOf(server, owner, ownerKem, pins, provider)
        val v = assertIs<AppendOutcome.Appended>(a.append(null, LogAction.Create("Family"))).state.vaultId
        now += 1000
        return a to v
    }

    /** Nothing about an addition reached the server, and nothing is held to be sent later. */
    private fun nothingSent(server: Server, a: StoredVaultLogs, v: String, appendsBefore: Int, why: String) {
        assertEquals(appendsBefore, server.appends, "$why: no request was sent")
        assertEquals(1, server.logs.getValue(v).size, "$why: the log holds the genesis only")
        assertNull(server.grants[v to MEMBER], "$why: no grant row")
        assertNull(a.heldChange(v), "$why: nothing is held to be sent later")
    }

    private fun theAdd(server: Server, v: String): LogEntry.Add =
        server.logs.getValue(v).mapNotNull { VaultLog.parse(crypto, Bytes.fromB64(it)).valueOrNull()?.entry as? LogEntry.Add }.single()

    // ------------------------------------------------------------------ the seal through the engine

    @Test
    fun anAdditionSealsTheGrantAs02ToTheAnchoredKeys_andTheMemberIsAsked() = bounded {
        val server = Server()
        val spy = GrantSpy(crypto)
        val (a, v) = ownerWithVault(server, mapOf(MEMBER to pinOf(member, memberKem)), spy)
        spy.reset() // what the vault's creation drew (its key, which the vault keeps) is not the addition's
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(MEMBER, "writer")))

        val text = assertNotNull(server.grants.getValue(v to MEMBER).signedGrant, "the add carries its grant")
        assertTrue(text.length <= S.CLIENT_GRANT_MAX_CHARS, "the grant posted is within the cap: ${text.length}")
        val blob = Bytes.fromB64(text)
        assertEquals(0x02, blob[0].toInt() and 0xff, "the grant is the hybrid seal")
        assertEquals(0, spy.h.sealTos, "no X25519-only seal is made by the addition")
        // Sealed to the member's X25519 key AND the ML-KEM key the pin anchors: it opens with both, and with neither alone.
        val frame = HybridSeal.open(crypto, HybridPurpose.GRANT, member.box.privateKey, member.box.publicKey, memberKem.privateKey, memberKem.publicKey, blob)
        frame.fill(0)
        assertFailsWith<HybridUnopenableException>("another account's ML-KEM key") {
            HybridSeal.open(crypto, HybridPurpose.GRANT, member.box.privateKey, member.box.publicKey, otherKem.privateKey, otherKem.publicKey, blob)
        }
        assertFailsWith<HybridUnopenableException>("another account's X25519 key") {
            HybridSeal.open(crypto, HybridPurpose.GRANT, other.box.privateKey, other.box.publicKey, memberKem.privateKey, memberKem.publicKey, blob)
        }
        // the grant frame (the vault key in the clear) the engine handed the seal is wiped once the add is signed.
        val grantFrames = spy.sealedPlaintexts.filter { GrantBytes.isGrantFrame(it.atCall) }
        assertEquals(1, grantFrames.size, "the engine sealed one grant frame")
        assertTrue(grantFrames.single().array.all { it == 0.toByte() }, "the sealed grant frame is wiped after the addition")
        assertEquals(emptyList(), spy.h.unwiped().filter { it != "randomBytes(16)" }, "every secret of the seal is wiped (16 random bytes are the grant id, no secret)")

        // The member's own engine opens it and is asked.
        val b = engineOf(server, member, memberKem, mapOf(OWNER to pinOf(owner, ownerKem)))
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        assertIs<Adoption.AskAccept>(b.adoption(v), "the member's engine opened the 0x02 grant")
    }

    @Test
    fun anEkTheAnchorDoesNotCover_isRefusedBeforeAnyEncapsulation_andNothingIsSent() = bounded {
        val badCoefficient = memberKem.publicKey.copyOf().also { it[0] = 0x01; it[1] = ((it[1].toInt() and 0xf0) or 0x0d).toByte() }
        val cases = listOf(
            "a valid ek the server serves for the member (another account's), the anchor the member's" to PinAsHeld(member.pub, true, otherKem.publicKey, sha(memberKem.publicKey)),
            "the member's ek replaced after the pin by another valid key, the anchor the pinned key's" to PinAsHeld(member.pub, true, memberKemAfterRelink.publicKey, sha(memberKem.publicKey)),
            "the pinned ek with an anchor one bit off" to PinAsHeld(member.pub, true, memberKem.publicKey, sha(memberKem.publicKey).also { it[0] = (it[0].toInt() xor 1).toByte() }),
            "an ek but no anchor" to PinAsHeld(member.pub, true, memberKem.publicKey, null),
            "an ek FIPS 203 refuses, its own hash as anchor" to PinAsHeld(member.pub, true, badCoefficient, sha(badCoefficient)),
        )
        for ((why, pin) in cases) {
            val server = Server()
            val spy = GrantSpy(crypto)
            val (a, v) = ownerWithVault(server, mapOf(MEMBER to pin), spy)
            val before = server.appends
            val out = a.append(v, LogAction.Add(MEMBER, "writer"))
            assertEquals(S.LINK_AGAIN, assertIs<AppendOutcome.NotAllowed>(out, "$why: refused on the device").reason, "$why: connect again")
            nothingSent(server, a, v, before, why)
            assertEquals(0, spy.h.engineEncaps, "$why: no encapsulation to a key the pin does not anchor")
            assertEquals(0, spy.h.sealTos, "$why: no X25519-only seal in its place")
        }
    }

    @Test
    fun aPinWithNoEk_isLinkAgain_andNothingIsSent() = bounded {
        for (compared in listOf(true, false)) {
            val server = Server()
            val spy = GrantSpy(crypto)
            val (a, v) = ownerWithVault(server, mapOf(MEMBER to PinAsHeld(member.pub, compared, null, null)), spy)
            val before = server.appends
            val out = a.append(v, LogAction.Add(MEMBER, "writer", releaseUncompared = !compared))
            assertEquals(AppendOutcome.NotAllowed(S.LINK_AGAIN), out, "a contact pinned before keys were bound (compared = $compared)")
            nothingSent(server, a, v, before, "no ek (compared = $compared)")
            assertEquals(0, spy.h.engineEncaps + spy.h.sealTos, "no seal of either kind")
        }
    }

    @Test
    fun aHeldAdditionIsLetGo_whenTheMembersPinnedEkChangedSinceItWasSigned() = bounded {
        val server = Server()
        val pins = HashMap<String, PinAsHeld?>().also { it[MEMBER] = pinOf(member, memberKem) }
        val (a, v) = ownerWithVault(server, pins)
        server.dropAppends = 1
        val out = a.append(v, LogAction.Add(MEMBER, "writer"))
        assertTrue(out !is AppendOutcome.Appended, "the answer was lost: $out")
        assertNotNull(a.heldChange(v), "the addition is held to be sent again")
        val posted = server.posted.size
        // The member linked again with a new ML-KEM key (the same identity key): the held grant is sealed to the old one.
        pins[MEMBER] = pinOf(member, memberKemAfterRelink)
        val r = a.resendHeld()
        assertIs<HeldResend.ContactChanged>(r.single(), "let go: the pinned key changed since it was signed ($r)")
        assertEquals(posted, server.posted.size, "the held addition is not sent again")
        assertNull(server.grants[v to MEMBER], "no grant row")
        assertNull(a.heldChange(v), "nothing is held any more")
    }

    @Test
    fun aHeldAdditionIsSentAgain_whenThePinIsUnchanged_control() = bounded {
        val server = Server()
        val pins = mapOf(MEMBER to pinOf(member, memberKem))
        val (a, v) = ownerWithVault(server, pins)
        server.dropAppends = 1
        a.append(v, LogAction.Add(MEMBER, "writer"))
        assertNotNull(a.heldChange(v))
        assertIs<HeldResend.Stored>(a.resendHeld().single(), "the same pin: sent again and stored")
        val blob = Bytes.fromB64(assertNotNull(server.grants.getValue(v to MEMBER).signedGrant))
        HybridSeal.open(crypto, HybridPurpose.GRANT, member.box.privateKey, member.box.publicKey, memberKem.privateKey, memberKem.publicKey, blob).fill(0)
    }

    // ------------------------------------------------------------------ the 0x01 form through the engine

    @Test
    fun aGrantRowInThe01FormIsOldSeal_andIsNeverOpened_evenOneTheOldReaderWouldHaveTaken() = bounded {
        val server = Server()
        val (a, v) = ownerWithVault(server, mapOf(MEMBER to pinOf(member, memberKem)))
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(MEMBER, "writer")))
        // The test plays the server: the row now carries a 0x01 grant for the same add, signed by the owner, sealed to the
        // member's X25519 key alone. Every check of spec 01 section 6.3 after the seal would pass for it.
        val add = theAdd(server, v)
        val vk = assertNotNull(a.keyFor(v))
        val frame = VaultGrant.sign(crypto, owner.sign, GrantFields(OWNER, MEMBER, member.pub, v, add.grantId, add.at, vk))
        vk.fill(0)
        val old = byteArrayOf(1) + crypto.sealTo(member.box.publicKey, frame)
        assertContentEquals(frame, crypto.sealOpen(member.box.publicKey, member.box.privateKey, old.copyOfRange(1, old.size)), "a working 0x01 grant")
        frame.fill(0)
        server.grants[v to MEMBER] = server.grants.getValue(v to MEMBER).copy(signedGrant = Bytes.toB64(old))

        val spy = GrantSpy(crypto)
        val b = engineOf(server, member, memberKem, mapOf(OWNER to pinOf(owner, ownerKem)), spy)
        assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
        val adoption = b.adoption(v)
        assertEquals("old_seal", S.adoptionCode(adoption), "a 0x01 grant row: $adoption")
        assertEquals(0, spy.h.sealOpens, "the X25519-only sealed box is never opened")
        assertNull(b.keyFor(v), "no key is taken")
    }

    // ------------------------------------------------------------------ the size on the client

    @Test
    fun theClientsCapIs3551_derivedFromTheSpec_andTheSizesFile() {
        val bytes = (1_575 - 49) + (1 + 32 + 1_088 + 16)
        assertEquals(2_663, bytes)
        assertEquals(3_551, (4 * bytes + 2) / 3)
        assertEquals(3_551, S.CLIENT_GRANT_MAX_CHARS)
        val row = Json.parseToJsonElement(readVector("hybrid-sizes.json")).jsonObject.getValue("caps").jsonArray
            .map { it.jsonObject }.single { it.getValue("name").jsonPrimitive.content == "GRANT_MAX" }
        assertEquals(S.CLIENT_GRANT_MAX_CHARS, row.getValue("new").jsonPrimitive.int)
        assertEquals(S.CLIENT_GRANT_MAX_CHARS, row.getValue("atLimit").jsonPrimitive.int)
        assertEquals(S.CLIENT_GRANT_MAX_CHARS + 1, row.getValue("onePast").jsonPrimitive.int)
        assertEquals(bytes, row.getValue("bytes").jsonPrimitive.int)
    }

    @Test
    fun aServedGrantOfExactlyTheCapIsRead_oneByteOverIsRefusedBeforeAnyKeyIsUsed() = bounded {
        val server = Server()
        val (a, v) = ownerWithVault(server, mapOf(MEMBER to pinOf(member, memberKem)))
        assertIs<AppendOutcome.Appended>(a.append(v, LogAction.Add(MEMBER, "writer")))
        fun served(bytes: Int): String = Bytes.toB64(crypto.randomBytes(bytes).also { it[0] = 2 })
        val atCap = served(2_663)
        val over = served(2_664)
        assertEquals(3_551, atCap.length)
        assertEquals(3_552, over.length)
        for ((text, read) in listOf(atCap to true, over to false)) {
            server.grants[v to MEMBER] = server.grants.getValue(v to MEMBER).copy(signedGrant = text)
            val spy = GrantSpy(crypto)
            val b = engineOf(server, member, memberKem, mapOf(OWNER to pinOf(owner, ownerKem)), spy)
            assertIs<VaultLogStatus.Verified>(b.refresh(v, null, null, force = true))
            val adoption = b.adoption(v)
            assertTrue(adoption !is Adoption.AskAccept && adoption !is Adoption.Adopted, "${text.length} characters of noise: $adoption")
            if (read) {
                assertEquals(1, spy.h.engineDecaps, "3,551 characters: within the cap, the grant reaches the hybrid opener")
            } else {
                assertEquals(0, spy.h.engineDecaps + spy.h.x25519Calls + spy.h.aeadDecrypts + spy.h.sealOpens, "3,552 characters: refused by its size before any key is used")
            }
            assertNull(b.keyFor(v), "no key either way")
        }
    }
}
