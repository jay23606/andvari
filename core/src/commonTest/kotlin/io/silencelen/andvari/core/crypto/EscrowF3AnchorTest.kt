package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.trust.G3
import io.silencelen.andvari.core.trust.G3Keys
import io.silencelen.andvari.core.trust.GenesisV3TestSeam as Seam
import io.silencelen.andvari.core.trust.IdentityFileParts
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The operator's anchor is the account ID on the person's kit, which is the short form of F3 (spec 04 §4 step 2; spec 01
 * §5, §5.6). The operator's tool can compute an account's F3 only from that account's version-3 genesis, which names
 * `kemKey` = `SHA-256(ek)`: `F3 = IdentityF3.fromEkHash(identityPub, kemKey, empty place)`. So the anchor moves to F3
 * together with the account ID, and there is never an anchor of either form:
 *
 * 1. A copy whose download carries the account's version-3 genesis opens with the kit's account ID (f3.json's `shortForm`)
 *    and with every longer prefix of F3, 32 to 64 hex, through the tool's check and the shared opener alike.
 * 2. The old form, a prefix of `hex(SHA-256(identityPub))`, is `identity_fp_mismatch`, at 32, 48 and 64 hex; so are a
 *    wrong last digit of F3 and the other account's ID. Decided at the anchor step, before the seal is opened.
 * 3. The anchor F3 is made from the `kemKey` of the genesis of the ANCHORED identity: a version-3 genesis signed by the key
 *    whose X25519 image is the identity file's `identityPub` and naming that same key. No genesis, a version-2 genesis,
 *    one signed by another key, another account's, one naming another identity key, one of another purpose, bytes that
 *    are no frame, a `kemKey` outside its grammar: one refusal ([Seam.NO_F3_ANCHOR]) for the kit's ID AND for the old
 *    form (never a fallback), before the seal is opened. A filled `pqSig` gives no anchor either.
 * 4. The later steps still run after the new anchor: a seed envelope that is not the anchored key's is
 *    `identity_check_failed`; a copy signed by another account is `signer_not_pinned_key`.
 *
 * The F3 values are f3.json's (Bouncy Castle and Python, not this engine). The copies are sealed as clients seal them
 * (`Escrow.sealUvkV3`); every genesis frame is written byte for byte by the test. Change an assertion only with a written
 * security review.
 */
class EscrowF3AnchorTest {
    private val crypto = createCryptoProvider()
    private val rows = G3.f3Rows()
    private val alice: G3Keys = G3.keys(crypto, rows[0].identitySeed)
    private val bob: G3Keys = G3.keys(crypto, rows[1].identitySeed)
    private val org = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
    private val otherOrg = crypto.boxKeypairFromSeed(crypto.randomBytes(32))
    private val email = "alice@example.org"
    private val mismatch = EscrowVerdict.IDENTITY_FP_MISMATCH.code
    private val orgKem = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32))
    private val otherOrgKem = RecoveryKeys.kemFromSeed(crypto, crypto.randomBytes(32))

    /** The ML-KEM pair that belongs with the sheet's X25519 pair [kp]. */
    private fun kemOf(kp: KeyPairBytes): KeyPairBytes = if (kp === org) orgKem else otherOrgKem

    /** An account's recovery copy as its client seals it (spec 04 §3), its UVK, and its sealed identity seed. */
    private inner class Copy(val k: G3Keys) {
        val uvk: ByteArray = crypto.randomBytes(32)
        val sealed: ByteArray = Escrow.sealUvkV3(
            crypto, org.publicKey, orgKem.publicKey, Escrow.recoveryFingerprint(crypto, org.publicKey, orgKem.publicKey), G3.USER, email, k.identityPub,
            crypto.signKeypairFromSeed(k.seed.copyOf()), uvk.copyOf(), 1_791_590_400_000L,
        )
        val encryptedIdentitySeedB64: String = Envelope.sealB64(crypto, uvk.copyOf(), k.seed.copyOf(), Ad.idkey(G3.USER))

        /** The download of this copy, carrying [genesis] as the account's stored genesis (null: none). */
        fun parts(genesis: ByteArray?): IdentityFileParts = IdentityFileParts(encryptedIdentitySeedB64, k.identityB64, genesis?.let { Bytes.toB64(it) })
    }

    /** [k]'s honest version-3 genesis, signed by its own key and naming its own `kemKey`. */
    private fun honest(k: G3Keys): ByteArray = G3.frame(crypto, k.signing, G3.v3(G3.USER, k.identityB64, k.kemKey).render())

    private fun answer(block: () -> EscrowOpened): String = try {
        block().wipe()
        "ok"
    } catch (e: EscrowOpenException) {
        e.verdict.code
    }

    /** `ok` or the verdict code: the tool's check and the shared opener must answer alike. */
    private fun verdict(sealed: ByteArray, anchor: String?, parts: IdentityFileParts, kp: KeyPairBytes = org): String {
        val tool = answer { Seam.openForAssist(crypto, kp, kemOf(kp), sealed.copyOf(), G3.USER, email, anchor, parts) }
        val opener = answer { Seam.open(crypto, kp, kemOf(kp), sealed.copyOf(), G3.USER, anchor, parts) }
        assertEquals(tool, opener, "the tool's check and the shared opener answer alike for anchor $anchor")
        return tool
    }

    private fun verdict(copy: Copy, anchor: String?, genesis: ByteArray?, kp: KeyPairBytes = org): String = verdict(copy.sealed, anchor, copy.parts(genesis), kp)

    // ------------------------------------------------------------------ 1. the kit's account ID opens the copy

    @Test fun theKitsAccountIdAndEveryLongerF3PrefixOpenTheCopy() {
        for ((row, k) in rows.zip(listOf(alice, bob))) {
            val copy = Copy(k)
            val genesis = honest(k)
            val f3 = Bytes.toHexLower(row.f3)
            assertEquals(row.shortForm, f3.take(32), "${row.name}: the kit's account ID is F3's first 32 hex")
            for (n in listOf(32, 33, 40, 48, 63, 64)) {
                val o = Seam.openForAssist(crypto, org, orgKem, copy.sealed.copyOf(), G3.USER, email, f3.take(n), copy.parts(genesis))
                try {
                    assertTrue(o.anchored, "${row.name}, $n hex: anchored")
                    assertTrue(EscrowCheck.IDENTITY_ANCHOR in o.checks, "${row.name}, $n hex: the anchor step ran: ${o.checks}")
                    assertContentEquals(k.identityPub, o.identityKey, "${row.name}, $n hex: the anchored identity is the file's")
                    assertContentEquals(copy.uvk, o.uvk, "${row.name}, $n hex: the account's key")
                } finally {
                    o.wipe()
                }
                assertEquals("ok", verdict(copy, f3.take(n), genesis), "${row.name}: an F3 prefix of $n hex")
            }
            assertEquals("ok", verdict(copy, row.shortForm, genesis), "${row.name}: f3.json's shortForm, as the kit shows it")
        }
    }

    // ------------------------------------------------------------------ 2. the old form is refused

    @Test fun theOldFormIsIdentityFpMismatchBeforeTheSealIsOpened() {
        for ((i, pair) in rows.zip(listOf(alice, bob)).withIndex()) {
            val (row, k) = pair
            val copy = Copy(k)
            val genesis = honest(k)
            val old = Escrow.fingerprint(crypto, k.identityPub)
            assertNotEquals(old.take(32), row.shortForm, "${row.name}: the two forms differ, so the test bites")
            for (n in listOf(32, 48, 64)) {
                assertEquals(mismatch, verdict(copy, old.take(n), genesis), "${row.name}: the old form, $n hex")
                assertEquals(mismatch, verdict(copy, old.take(n), genesis, kp = otherOrg), "${row.name}: the old form, $n hex, decided before the seal")
            }
            val f3 = Bytes.toHexLower(row.f3)
            val wrongLast = f3.dropLast(1) + (if (f3.last() == '0') '1' else '0')
            assertEquals(mismatch, verdict(copy, wrongLast, genesis), "${row.name}: F3 with its last digit changed")
            assertEquals(mismatch, verdict(copy, rows[1 - i].shortForm, genesis), "${row.name}: the other account's ID")
            // Control: the right anchor under a key that does not open the copy is the seal's verdict, so the lines above
            // were decided at the anchor.
            assertEquals("unopenable", verdict(copy, row.shortForm, genesis, kp = otherOrg), "${row.name}: control")
        }
    }

    // ------------------------------------------------------------------ 3. only the anchored identity's version-3 genesis

    @Test fun theAnchorIsMadeOnlyFromTheVersion3GenesisOfTheAnchoredIdentity_neverTheOldForm() {
        val copy = Copy(alice)
        val id = rows[0].shortForm
        val old = Escrow.fingerprint(crypto, alice.identityPub).take(32)
        val good = G3.v3(G3.USER, alice.identityB64, alice.kemKey)
        val cases: List<Pair<String, ByteArray?>> = listOf(
            "no genesis" to null,
            "her own version-2 genesis" to G3.frame(crypto, alice.signing, G3.v2(G3.USER, alice.identityB64).render()),
            "her version-3 statement signed by another key" to G3.frame(crypto, bob.signing, good.render()),
            "another account's honest genesis" to honest(bob),
            "a statement she signed that names another identity key" to G3.frame(crypto, alice.signing, G3.v3(G3.USER, bob.identityB64, alice.kemKey).render()),
            "her statement framed under another purpose" to G3.frame(crypto, alice.signing, good.render(), purpose = 0x04),
            "bytes that are no frame" to byteArrayOf(0x61, 0x76, 0x73, 0x02, 0x05),
            "a kemKey in upper case" to G3.frame(crypto, alice.signing, good.with("kemKey", G3.q(alice.kemKey.uppercase())).render()),
            "the whole ek where kemKey belongs" to G3.frame(crypto, alice.signing, good.with("kemKey", G3.q(Bytes.toB64(alice.ek))).render()),
        )
        for ((what, genesis) in cases) {
            assertEquals(Seam.NO_F3_ANCHOR.code, verdict(copy, id, genesis), "$what: her own account ID has no F3 to match")
            assertEquals(Seam.NO_F3_ANCHOR.code, verdict(copy, old, genesis), "$what: the old form is no fallback")
            assertEquals(Seam.NO_F3_ANCHOR.code, verdict(copy, id, genesis, kp = otherOrg), "$what: decided at the anchor, before the seal")
        }
        // Control: her honest version-3 genesis.
        assertEquals("ok", verdict(copy, id, honest(alice)))
    }

    @Test fun aFilledPqSigGivesNoAnchor() {
        val copy = Copy(alice)
        val filled = G3.frame(crypto, alice.signing, G3.v3(G3.USER, alice.identityB64, alice.kemKey, pqSig = "ed25519").render())
        for (anchor in listOf(rows[0].shortForm, Escrow.fingerprint(crypto, alice.identityPub).take(32))) {
            val v = verdict(copy, anchor, filled)
            assertTrue(v == Seam.NO_F3_ANCHOR.code || v == EscrowVerdict.NEEDS_NEWER_ANDVARI.code, "a filled pqSig is never read as empty: $v")
        }
    }

    // ------------------------------------------------------------------ 4. the later steps still bind the copy

    @Test fun theSeedCheckAndTheCopysSignerStillBindTheAnchoredKey() {
        val copy = Copy(alice)
        val id = rows[0].shortForm
        // Her key and genesis, with an envelope under her account key that holds bob's seed: the anchor passes, the seed
        // check refuses.
        val swappedSeed = IdentityFileParts(Envelope.sealB64(crypto, copy.uvk.copyOf(), bob.seed.copyOf(), Ad.idkey(G3.USER)), alice.identityB64, Bytes.toB64(honest(alice)))
        assertEquals(EscrowVerdict.IDENTITY_CHECK_FAILED.code, verdict(copy.sealed, id, swappedSeed), "the seed is not the anchored key's")
        // Bob's copy (same user id) under her anchored download: the copy's signer is not the anchored key.
        assertEquals(EscrowVerdict.SIGNER_NOT_PINNED_KEY.code, verdict(Copy(bob).sealed, id, copy.parts(honest(alice))), "another account's copy")
    }
}
