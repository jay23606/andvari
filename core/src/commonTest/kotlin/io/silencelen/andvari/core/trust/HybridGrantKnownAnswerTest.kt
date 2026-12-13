package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HOpen
import io.silencelen.andvari.core.crypto.HSeal
import io.silencelen.andvari.core.crypto.HSealRefusal
import io.silencelen.andvari.core.crypto.HVerdict
import io.silencelen.andvari.core.crypto.HybridSealTestSeam
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The grant vectors at the level of the seal, from the same file the grant reader is graded on ([S.GRANT_VECTOR_FILE],
 * written by the independent oracle, never by the Kotlin reference); the web grades the same rows the same way.
 *
 * - Known answers: every hybrid row a seal wrote names its inputs (the purpose, whose X25519 key, whose ML-KEM key or
 *   the key itself, the ephemeral X25519 secret, the ML-KEM message and the plaintext). The product's test-only
 *   deterministic sealer, given them, writes the row's blob byte for byte, and the product's hybrid opener gives the
 *   plaintext back under purpose `grant` with the keys of `me`.
 * - Negative rows: another purpose, a changed byte in each part of the blob (eph, ct, the AEAD ciphertext, the tag;
 *   the id byte is an `other` row), truncations, a byte added, another recipient, one wrong half, an ML-KEM key the
 *   member no longer holds, one no anchor covers: each is `unopenable` under purpose `grant`; a 0x01 row is `old_seal`
 *   and any other id `needs_newer_andvari`, with no key used.
 * - The anchor: a row with `sealInput` is a seal the grant sealer and the hybrid seal must refuse (the key does not hash
 *   to the anchor), before any encapsulation and with nothing sealed.
 *
 * These cases pin required behaviour; change one only with a written security review. A row the product disagrees with
 * stops the work: nobody writes the file again from the Kotlin side.
 */
class HybridGrantKnownAnswerTest {
    private val crypto = createCryptoProvider()
    private val v = vector(S.GRANT_VECTOR_FILE)
    private val accounts = v.o("accounts")
    private val cases = v.rows("cases")
    private val byName = cases.associateBy { it.s("name") }

    private fun seedOf(name: String) = accounts.o(name).b64("seedB64")
    private fun pkXOf(name: String) = crypto.boxKeypairFromSeed(seedOf(name)).publicKey

    private fun readerOf(name: String): ReaderKeys {
        val seed = seedOf(name)
        return ReaderKeys(accounts.o(name).s("userId"), crypto.boxKeypairFromSeed(seed), AccountKem.fromIdentitySeed(crypto, seed))
    }

    /** The ML-KEM key a row's seal went to: the key the row carries, or the named account's from its seed. */
    private fun sealEk(seal: JsonObject): ByteArray =
        seal.sOrNull("ekB64")?.let { Bytes.fromB64(it) } ?: AccountKem.fromIdentitySeed(crypto, seedOf(seal.s("mlkem"))).publicKey

    private fun blob(c: JsonObject) = c.b64("sealedB64")
    private fun hybrid() = cases.filter { it.s("form") == "hybrid" }

    /** The blob of [c] made from its base row by the change it names (in the test, from the file's own words). */
    private fun changed(c: JsonObject): ByteArray {
        val ch = c.o("changed")
        val base = blob(byName.getValue(ch.s("from")))
        return when (ch.s("how")) {
            "flip" -> GrantBytes.flipBit(base, ch.l("at").toInt(), ch.l("bit").toInt())
            "truncate" -> base.copyOf(ch.l("length").toInt())
            "append" -> base + ch.b64("bytesB64")
            "set-id" -> byteArrayOf(ch.l("id").toByte()) + base.copyOfRange(1, base.size)
            "empty" -> ByteArray(0)
            else -> error("${c.s("name")}: a change this test does not know: ${ch.s("how")}")
        }
    }

    @Test
    fun theRowsHoldKnownAnswersAndEveryNegativeKind() {
        val kat = hybrid().filter { it.oOrNull("seal") != null }
        assertTrue(kat.any { it.s("kind") == "grant" && it.o("expect").s("verdict") == "ok" }, "a known-answer row the reader adopts")
        for (c in kat) {
            val seal = c.o("seal")
            assertEquals(32, seal.b64("ephPrivB64").size, "${c.s("name")}: a 32-byte ephemeral secret")
            assertEquals(32, seal.b64("mB64").size, "${c.s("name")}: a 32-byte ML-KEM message")
        }
        assertEquals(kat.size, kat.map { Bytes.toHexLower(it.o("seal").b64("ephPrivB64")) }.toSet().size, "every seal has its own ephemeral secret")
        assertEquals(kat.size, kat.map { Bytes.toHexLower(it.o("seal").b64("mB64")) }.toSet().size, "every seal has its own ML-KEM message")
        val kinds = hybrid().map { it.s("kind") }.toSet()
        for (k in listOf(
            "grant", "purpose-recovery-copy", "purpose-recovery-answer", "purpose-device-link-outer",
            "flip-eph", "flip-ct", "flip-body", "flip-tag", "truncated", "extended",
            "other-recipient", "x25519-only-other", "mlkem-only-other", "stale-ek", "unanchored-ek",
        )) assertTrue(k in kinds, "a hybrid row of kind $k")
        assertTrue(cases.any { it.s("form") == "other" && it.s("kind") == "flip-id" }, "the id byte changed")
        for (k in listOf("stale-ek", "unanchored-ek", "mlkem-only-other")) {
            assertTrue(hybrid().filter { it.s("kind") == k }.all { it.oOrNull("sealInput") != null }, "$k: the seal a sender must refuse")
        }
        for (c in hybrid()) assertTrue(c.oOrNull("seal") != null || c.oOrNull("changed") != null, "${c.s("name")}: says where its bytes come from")
    }

    @Test
    fun everyRowASealWrote_isTheDeterministicSealOfItsInputs_byteForByte() {
        gradeEvery("grant.cases (sealed)", hybrid().filter { it.oOrNull("seal") != null }) { c ->
            val seal = c.o("seal")
            val ek = sealEk(seal)
            // The known answer anchors the key it seals to; the anchor rule has its own rows (sealInput).
            val r = HybridSealTestSeam.sealDeterministic(
                crypto, seal.s("purpose"), pkXOf(seal.s("x25519")), ek, crypto.sha256(ek), seal.b64("plaintextB64"),
                seal.b64("ephPrivB64"), seal.b64("mB64"),
            )
            val sealed = assertIs<HSeal.Blob>(r, c.s("name")).blob
            assertContentEquals(blob(c), sealed, "${c.s("name")}: the product's seal of the row's inputs")
            assertEquals(seal.b64("plaintextB64").size + GrantBytes.OVERHEAD, sealed.size, "${c.s("name")}: 1,137 bytes over the plaintext")
        }
    }

    @Test
    fun everyChangedRow_isItsBaseRowChangedAsItSays() {
        gradeEvery("grant.cases (changed)", cases.filter { it.oOrNull("changed") != null }) { c ->
            assertContentEquals(changed(c), blob(c), c.s("name"))
        }
    }

    @Test
    fun everyHybridRowOpensUnderPurposeGrantExactlyWhenItSays_andToItsPlaintext() {
        gradeEvery("grant.cases (hybrid, seal level)", hybrid()) { c ->
            val me = readerOf(c.s("me"))
            val out = HybridSealTestSeam.open(crypto, "grant", me.skX, me.pkX, me.dk, me.ek, blob(c))
            if (c.bool("sealOpens")) {
                val opened = assertIs<HOpen.Opened>(out, c.s("name")).plaintext
                assertContentEquals(c.o("seal").b64("plaintextB64"), opened, "${c.s("name")}: opens to the plaintext it was sealed from")
            } else {
                assertEquals(HVerdict.UNOPENABLE, assertIs<HOpen.Refused>(out, c.s("name")).verdict, "${c.s("name")}: ${c.s("why")}")
            }
        }
    }

    @Test
    fun everyOldRowIsOldSeal_andEveryOtherIdNeedsANewerAndvari_atTheSealLevel() {
        val me = readerOf("bob")
        gradeEvery("grant.cases (old and other, seal level)", cases.filter { it.s("form") != "hybrid" }) { c ->
            val spy = GrantSpy(crypto)
            val out = assertIs<HOpen.Refused>(HybridSealTestSeam.open(spy, "grant", me.skX, me.pkX, me.dk, me.ek, blob(c)), c.s("name"))
            assertEquals(if (c.s("form") == "old") HVerdict.OLD_SEAL else HVerdict.NEEDS_NEWER_ANDVARI, out.verdict, c.s("name"))
            assertEquals(0, spy.h.engineDecaps + spy.h.x25519Calls + spy.h.aeadDecrypts + spy.h.sealOpens, "${c.s("name")}: no key used before the id")
        }
    }

    @Test
    fun aKeyTheAnchorDoesNotCover_isRefusedByTheGrantSealerAndTheHybridSeal_withNothingDrawn() {
        gradeEvery("grant.cases (sealInput)", cases.filter { it.oOrNull("sealInput") != null }) { c ->
            val input = c.o("sealInput")
            val ek = sealEk(c.o("seal"))
            val anchor = hexBytes(input.s("anchorEkSha256Hex"))
            assertEquals(input.s("ekSha256Hex"), Bytes.toHexLower(crypto.sha256(ek)), "${c.s("name")}: the row's key is the one it names")
            assertNotEquals(input.s("ekSha256Hex"), input.s("anchorEkSha256Hex"), "${c.s("name")}: the anchor covers another key")
            assertEquals("ek_not_anchored", input.s("expect"))
            val member = input.b64("memberKeyB64")
            val frame = c.o("seal").b64("plaintextB64")

            val spy = GrantSpy(crypto)
            val r = assertIs<GSeal.Refused>(S.seal(spy, member, ek, anchor, frame), "${c.s("name")}: the grant sealer")
            assertEquals(GSealRefusal.EK_NOT_ANCHORED, r.kind, "${c.s("name")}: ${c.s("why")}")
            assertEquals(0, spy.h.engineEncaps, "${c.s("name")}: no encapsulation")
            assertEquals(0, spy.h.aeadEncrypts, "${c.s("name")}: no AEAD")
            assertEquals(0, spy.h.sealTos, "${c.s("name")}: no X25519-only seal in its place")
            assertEquals(emptyList(), spy.h.unwiped(), "${c.s("name")}: nothing drawn is left unwiped")

            val h = assertIs<HSeal.Refused>(HybridSealTestSeam.seal(crypto, "grant", member, ek, anchor, frame), "${c.s("name")}: the hybrid seal")
            assertEquals(HSealRefusal.EK_NOT_ANCHORED, h.kind, c.s("name"))
        }
    }

    @Test
    fun theStaleAndUnanchoredKeys_areNoAccountsKey() {
        val accountKeys = accounts.keys.map { Bytes.toHexLower(crypto.sha256(AccountKem.fromIdentitySeed(crypto, seedOf(it)).publicKey)) }.toSet()
        for (c in hybrid().filter { it.s("kind") == "stale-ek" || it.s("kind") == "unanchored-ek" }) {
            val ek = sealEk(c.o("seal"))
            assertEquals(1_184, ek.size, c.s("name"))
            assertTrue(Bytes.toHexLower(crypto.sha256(ek)) !in accountKeys, "${c.s("name")}: a key no account of the file holds")
        }
    }
}
