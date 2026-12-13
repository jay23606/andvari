package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridUnopenableException
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The grant's seal (spec 01 section 6.3, section 6.8): a grant's vault key is
 * sealed with the hybrid seal, purpose `grant`, and only to an `ek` whose SHA-256 is the one the member's pin on this
 * device anchors. A key the server serves, a key that replaced the pinned one, no key, or a key FIPS 203 refuses: nothing
 * is sealed, no encapsulation is made, and no X25519-only seal is written in its place. A seal leaves no secret behind.
 *
 * These cases pin required behaviour; change one only with a written security review.
 */
class HybridGrantSealTest {
    private val crypto = createCryptoProvider()
    private val alice = KemParty(crypto, Ids.ALICE, 11)
    private val bob = KemParty(crypto, Ids.BOB, 12)
    private val carol = KemParty(crypto, Ids.CAROL, 13)
    private val grantId = Ids.id16(3)

    private fun sharedLog(): LogBuilder = LogBuilder(crypto).also {
        it.genesis(alice.party)
        it.add(alice.party, bob.party, grantId)
    }

    private fun frameFor(log: LogBuilder): ByteArray =
        VaultGrant.sign(crypto, alice.sign, GrantFields(Ids.ALICE, Ids.BOB, bob.key, Ids.VAULT, grantId, Ids.T0 + 5, log.vk))

    /** A valid ML-KEM key that no pin anchors: what a server could serve for the member. */
    private val servedEk = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { (0x5a + it).toByte() }).publicKey

    private fun refused(r: GSeal, why: String): GSeal.Refused = assertIs<GSeal.Refused>(r, "$why: nothing may be sealed")

    /** Nothing reached the ML-KEM engine, the AEAD or the X25519-only sealed box, and nothing the attempt drew is left unwiped. */
    private fun nothingSealed(spy: GrantSpy, why: String) {
        assertEquals(0, spy.h.engineEncaps, "$why: no encapsulation before the refusal")
        assertEquals(0, spy.h.aeadEncrypts, "$why: no AEAD")
        assertEquals(0, spy.h.sealTos, "$why: no crypto_box_seal in its place (no fall-back to X25519 alone)")
        assertEquals(emptyList(), spy.h.unwiped(), "$why: what the refused seal drew is wiped")
    }

    @Test
    fun aGrantIsSealedAs02_toTheMembersAnchoredKeys_andOpensOnlyWithBothOfThem() {
        val log = sharedLog()
        val frame = frameFor(log)
        val spy = GrantSpy(crypto)
        val blob = assertIs<GSeal.Blob>(S.seal(spy, bob.box.publicKey, bob.ek, bob.ekSha256, frame), "the member's own anchored keys").blob
        assertEquals(0x02, blob[0].toInt() and 0xff, "the hybrid seal's id")
        assertEquals(frame.size + GrantBytes.OVERHEAD, blob.size, "the hybrid seal's overhead over the frame, nothing more")
        assertEquals(0, spy.h.sealTos, "no X25519-only sealed box is made beside it")
        assertEquals(1, spy.h.engineEncaps, "one encapsulation")
        assertEquals(1, spy.h.aeadEncrypts, "one AEAD")

        // Purpose `grant`, the member's two keys: it opens to the frame, through the hybrid opener itself.
        val opened = HybridSeal.open(crypto, HybridPurpose.GRANT, bob.box.privateKey, bob.box.publicKey, bob.dk, bob.ek, blob)
        assertContentEquals(frame, opened)
        opened.fill(0)
        // Under any other purpose it does not.
        for (p in HybridPurpose.entries.filter { it != HybridPurpose.GRANT }) {
            assertFailsWith<HybridUnopenableException>("purpose ${p.ascii}") {
                HybridSeal.open(crypto, p, bob.box.privateKey, bob.box.publicKey, bob.dk, bob.ek, blob)
            }
        }
        // And through the grant reader: the key, for bob only, and only with both halves of bob's keys.
        val ok = assertIs<Checked.Ok<OpenedGrant>>(S.open(crypto, bob.reader(), Ids.VAULT, blob, log.state)).value
        assertContentEquals(log.vk, ok.vk)
        ok.wipe()
        assertEquals("unopenable", verdict(S.open(crypto, bob.readerWithKemOf(carol), Ids.VAULT, blob, log.state)), "another account's ML-KEM key")
        assertEquals("unopenable", verdict(S.open(crypto, bob.readerWithBoxOf(carol), Ids.VAULT, blob, log.state)), "another account's X25519 key")
        assertEquals("unopenable", verdict(S.open(crypto, carol.reader(), Ids.VAULT, blob, log.state)), "another account")
    }

    @Test
    fun anEkTheMembersAnchorDoesNotCover_isRefused_andNothingIsSealed() {
        val frame = frameFor(sharedLog())
        val replacement = AccountKem.fromIdentitySeed(crypto, ByteArray(32) { (0x33 + it).toByte() }).publicKey
        val cases = listOf(
            Triple("a valid ek the server serves for the member (another account's)", carol.ek, bob.ekSha256),
            Triple("a valid ek the server made, anchored by no one", servedEk, bob.ekSha256),
            Triple("an ek that replaced the pinned one after the pin (the anchor is the pinned key's)", replacement, bob.ekSha256),
            Triple("the pinned ek with another account's anchor", bob.ek, carol.ekSha256),
            Triple("an anchor one bit off", bob.ek, GrantBytes.flipBit(bob.ekSha256, 31, 7)),
            Triple("an anchor over the key's base64url text, not its bytes", bob.ek, crypto.sha256(Bytes.toB64(bob.ek).encodeToByteArray())),
            Triple("an anchor of 31 bytes (a prefix of the right one)", bob.ek, bob.ekSha256.copyOf(31)),
            Triple("an anchor of 33 bytes (the right one and a byte)", bob.ek, bob.ekSha256 + byteArrayOf(0)),
            Triple("an anchor of 32 bytes of one value", bob.ek, ByteArray(32) { 0x11 }),
        )
        for ((why, ek, anchor) in cases) {
            val spy = GrantSpy(crypto)
            val r = refused(S.seal(spy, bob.box.publicKey, ek, anchor, frame), why)
            assertEquals(GSealRefusal.EK_NOT_ANCHORED, r.kind, "$why: the anchor's security fault (${r.refusalType})")
            nothingSealed(spy, why)
        }
    }

    @Test
    fun noEk_orNoAnchor_isRefused_withNoFallBackToX25519Alone() {
        val frame = frameFor(sharedLog())
        val cases = listOf(
            Triple("no ek and no anchor (a contact pinned before keys were bound)", null, null),
            Triple("no ek, the anchor present", null, bob.ekSha256),
            Triple("an ek, no anchor", bob.ek, null),
            Triple("an empty ek, the empty key's own hash as its anchor", ByteArray(0), crypto.sha256(ByteArray(0))),
        )
        for ((why, ek, anchor) in cases) {
            val spy = GrantSpy(crypto)
            val r = refused(S.seal(spy, bob.box.publicKey, ek, anchor, frame), why)
            // The spec does not order the anchor check and the input check for a missing key (spec 01 section 6.8 step 1).
            assertTrue(r.kind == GSealRefusal.EK_NOT_ANCHORED || r.kind == GSealRefusal.EK_INPUT, "$why: refused as the anchor's fault or the input refusal, not ${r.kind}")
            nothingSealed(spy, why)
        }
    }

    @Test
    fun anEkFips203Refuses_isRefusedBeforeEncapsulation_evenWithAMatchingAnchor() {
        val frame = frameFor(sharedLog())
        for (value in listOf(3_329, 4_095)) {
            val bad = GrantBytes.withFirstCoefficient(bob.ek, value)
            val spy = GrantSpy(crypto)
            val r = refused(S.seal(spy, bob.box.publicKey, bad, crypto.sha256(bad), frame), "coefficient $value")
            assertEquals(GSealRefusal.EK_INPUT, r.kind, "coefficient $value: the one FIPS 203 input refusal")
            nothingSealed(spy, "coefficient $value")
        }
        for (size in listOf(1_183, 1_185)) {
            val bad = bob.ek.copyOf(size)
            val spy = GrantSpy(crypto)
            val r = refused(S.seal(spy, bob.box.publicKey, bad, crypto.sha256(bad), frame), "an ek of $size bytes")
            assertEquals(GSealRefusal.EK_INPUT, r.kind, "an ek of $size bytes")
            nothingSealed(spy, "an ek of $size bytes")
        }
    }

    @Test
    fun aMemberKeyNoSealMayGoTo_isRefused_andNothingIsSealed() {
        val frame = frameFor(sharedLog())
        val cases = listOf(
            "a point of small order" to GrantBytes.SMALL_ORDER_POINT,
            "31 bytes" to bob.box.publicKey.copyOf(31),
            "33 bytes" to bob.box.publicKey + byteArrayOf(1),
        )
        for ((why, key) in cases) {
            val spy = GrantSpy(crypto)
            refused(S.seal(spy, key, bob.ek, bob.ekSha256, frame), why)
            assertEquals(0, spy.h.aeadEncrypts, "$why: no AEAD")
            assertEquals(0, spy.h.sealTos, "$why: no crypto_box_seal")
            assertEquals(emptyList(), spy.h.unwiped(), "$why: what the refused seal drew is wiped")
        }
    }

    @Test
    fun aSealWipesEverySecretItMade_andKeepsNoCopyOfTheFrame() {
        val frame = frameFor(sharedLog())
        val spy = GrantSpy(crypto)
        assertIs<GSeal.Blob>(S.seal(spy, bob.box.publicKey, bob.ek, bob.ekSha256, frame))
        // ssK, ssX, ikm, the AEAD key, the ephemeral X25519 secret and the ML-KEM message (spec 01 section 6.8 step 6).
        assertTrue(spy.h.secrets.isNotEmpty(), "the spy saw the seal's secrets")
        assertEquals(emptyList(), spy.h.unwiped(), "every secret of the seal is wiped once it returns")
        // The frame holds the vault key in the clear. The AEAD was given either the caller's own frame (the caller wipes
        // it, as the engine does) or a copy, which must then be wiped before the seal returns.
        assertEquals(1, spy.sealedPlaintexts.size)
        for (seen in spy.sealedPlaintexts) {
            assertTrue(seen.array === frame || GrantBytes.allZero(seen.array), "a copy of the frame (and so of the vault key) is left after the seal")
        }
    }

    @Test
    fun twoSealsOfOneGrantShareNoEphemeralKeyAndNoCiphertext() {
        val frame = frameFor(sharedLog())
        val blobs = (1..4).map { assertIs<GSeal.Blob>(S.seal(crypto, bob.box.publicKey, bob.ek, bob.ekSha256, frame)).blob }
        assertEquals(4, blobs.map { it.copyOfRange(1, 33).toList() }.toSet().size, "each seal draws its own eph")
        assertEquals(4, blobs.map { it.copyOfRange(33, 33 + 1_088).toList() }.toSet().size, "each seal makes its own encapsulation")
    }

    private fun verdict(r: Checked<OpenedGrant, VaultGrantVerdict>): String = when (r) {
        is Checked.Ok -> "ok".also { r.value.wipe() }
        is Checked.Refused -> r.verdict.code
    }
}
