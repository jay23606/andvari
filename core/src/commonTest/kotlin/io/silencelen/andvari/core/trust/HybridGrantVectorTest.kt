package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.HybridPurpose
import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.crypto.HybridUnopenableException
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.trust.HybridGrantTestSeam as S
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The grant vectors of the hybrid seal, in the file [S.GRANT_VECTOR_FILE] that the independent
 * oracle writes (never the Kotlin reference): the decision rows of `next/sharedgrant-v2.json` sealed again as 0x02 to the
 * accounts' X25519 and ML-KEM keys, refusal rows of the seal itself, and every 0x01 row of that file kept as found, which
 * every reader refuses as `old_seal` and never opens.
 *
 * Each case: account `me` reads `sealedB64` (the WHOLE blob, its id byte included) from its grant row for `rowVaultId`,
 * with the vault's log as served; the log is replayed first and, where it does not verify, its own verdict decides.
 *
 * The file's shape (one JSON object; base64url values unpadded; every field listed is required):
 * - `_about`; `spec` (the spec sections and commit it was written from); `oracle`: `description`, `python`,
 *   `cryptography`, `openssl`, `mlkem`, `xchacha`, `x25519`, `hkdf` (as `hybrid-seal.json` records them) and `provenOn`
 *   (a non-empty list of the known-answer sets the oracle reproduced first);
 * - `vaultId`, `otherVaultId`, `vkB64`, `vkCommitHex`, `logs`: as `next/sharedgrant-v2.json`;
 * - `accounts`: by name, `userId`, `seedB64` (the identity seed), `identityPubB64`, `signPubB64`, and `ekSha256Hex`, the
 *   SHA-256 of the account's ML-KEM key that the oracle derived from the seed as spec 01 section 5.6 says;
 * - `cases`: each `name` (unique), `why`, `me`, `rowVaultId`, `log`, `form` and `sealedB64`, and `expect` (`verdict`;
 *   with `ok` also `vkB64`, `from`, `grantId`, `issuedAt`):
 *   - `form` `"hybrid"`: a 0x02 blob from the oracle, with `kind`: `"grant"` (purpose `grant` to `me`'s own keys, the
 *     decision rows), `"purpose-recovery-copy"`, `"purpose-recovery-answer"`, `"purpose-device-link-outer"` (the same
 *     frame sealed to `me`'s keys under another purpose), `"flip-ct"`, `"flip-tag"` (one bit changed), `"other-recipient"`
 *     (sealed to another account's keys), `"x25519-only-other"`, `"mlkem-only-other"` (one half sealed to another
 *     account's key); every decision of spec 01 section 6.3 appears at least once among the rows whose log verifies;
 *   - `form` `"old"`: a 0x01 row of `next/sharedgrant-v2.json` with the id byte in front, as found; `oldVerdict` is the
 *     verdict that file gave it; `expect.verdict` is `old_seal` where its log verifies; at least one was `ok` there;
 *   - `form` `"other"`: id 0x00, 0x03, 0xff and the empty blob at least; `needs_newer_andvari` where the log verifies.
 *
 * A row may also carry the seal-level fields `seal`, `changed`, `sealOpens` and `sealInput` (the known answers and the
 * anchor rows); [HybridGrantKnownAnswerTest] grades them, and the web grades the same rows.
 *
 * These cases pin required behaviour; change one only with a written security review. A row the product disagrees with
 * stops the work: nobody writes the file again from the Kotlin side.
 */
class HybridGrantVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector(S.GRANT_VECTOR_FILE)
    private val accounts = v.o("accounts")
    private val cases = v.rows("cases")
    private val replays by lazy {
        v.o("logs").mapValues { (_, log) ->
            VaultLog.replay(crypto, v.s("vaultId"), log.jsonObject.getValue("frames").jsonArray.map { Bytes.fromB64(it.jsonPrimitive.content) }, from = null, known = KnownHashes.NONE_HELD)
        }
    }

    /** True when the row's log verifies, so that the blob, not the log, decides its verdict. */
    private fun logVerifies(c: JsonObject) = replays.getValue(c.s("log")).verdict == null

    /** The ten checks of spec 01 section 6.3 and the log's own verdicts are the old file's; these must all appear under 0x02. */
    private val decisionVerdicts = setOf(
        "ok", "unopenable", "bad_frame", "unknown_format", "non_canonical", "bad_statement", "misaddressed",
        "vault_mismatch", "no_add_entry", "not_authorized", "bad_signature", "vk_commit_mismatch", "removed",
    )

    private fun form(c: JsonObject) = c.s("form")
    private fun blob(c: JsonObject) = c.b64("sealedB64")

    private fun readerOf(name: String): ReaderKeys {
        val a = accounts.o(name)
        val seed = a.b64("seedB64")
        return ReaderKeys(a.s("userId"), crypto.boxKeypairFromSeed(seed), AccountKem.fromIdentitySeed(crypto, seed))
    }

    @Test
    fun theFileHasItsSections_andNamesItsOracle() {
        assertSections(v, "_about", "spec", "oracle", "vaultId", "otherVaultId", "vkB64", "vkCommitHex", "accounts", "logs", "cases")
        val oracle = v.o("oracle")
        for (k in listOf("description", "python", "cryptography", "openssl", "mlkem", "xchacha", "x25519", "hkdf")) {
            assertTrue(oracle.s(k).isNotBlank(), "oracle.$k is recorded")
        }
        assertTrue(oracle.getValue("provenOn").jsonArray.isNotEmpty(), "oracle.provenOn names what the oracle reproduced first")
        assertTrue(v.s("spec").contains("6.8"), "the spec section it was written from")
    }

    @Test
    fun everyAccountsKeysAreWhatItsSeedGives_theMlKemKeyBySpec01Section56() {
        gradeEvery("grant.accounts", accounts.entries.toList()) { (name, element) ->
            val a = element.jsonObject
            val seed = a.b64("seedB64")
            assertEquals(a.s("identityPubB64"), Bytes.toB64(crypto.boxKeypairFromSeed(seed).publicKey), "identity key of $name")
            assertEquals(a.s("signPubB64"), Bytes.toB64(crypto.signKeypairFromSeed(seed).publicKey), "signing key of $name")
            // The oracle derived the account's ML-KEM key from the seed as spec 01 section 5.6 says, and so does the product.
            val ek = AccountKem.fromIdentitySeed(crypto, seed).publicKey
            assertEquals(a.s("ekSha256Hex"), Bytes.toHexLower(crypto.sha256(ek)), "SHA-256(ek) of $name")
        }
    }

    @Test
    fun theRowsCoverEveryForm_andEveryDecisionUnder02() {
        val forms = cases.groupBy(::form)
        assertEquals(setOf("hybrid", "old", "other"), forms.keys, "the three forms, and no other")
        assertEquals(cases.size, cases.map { it.s("name") }.toSet().size, "every case has its own name")
        for (c in forms.getValue("hybrid")) assertEquals(0x02, blob(c)[0].toInt() and 0xff, "${c.s("name")}: a hybrid row starts with 0x02")
        for (c in forms.getValue("old")) {
            assertEquals(0x01, blob(c)[0].toInt() and 0xff, "${c.s("name")}: an old row starts with 0x01")
            if (logVerifies(c)) assertEquals("old_seal", c.o("expect").s("verdict"), "${c.s("name")}: an old row is old_seal")
            assertTrue(c.s("oldVerdict").isNotBlank(), "${c.s("name")}: the verdict the old file gave it is kept")
        }
        for (c in forms.getValue("other")) {
            val b = blob(c)
            assertTrue(b.isEmpty() || (b[0].toInt() and 0xff) !in setOf(1, 2), "${c.s("name")}: another id, or none")
            if (logVerifies(c)) assertEquals("needs_newer_andvari", c.o("expect").s("verdict"), c.s("name"))
        }
        val hybridVerdicts = forms.getValue("hybrid").filter(::logVerifies).map { it.o("expect").s("verdict") }.toSet()
        assertTrue(hybridVerdicts.containsAll(decisionVerdicts), "missing under 0x02: ${decisionVerdicts - hybridVerdicts}")
        // The seal's own refusals, each at least once: another purpose (each of the three), a changed byte in ct and in the
        // tag, another recipient, one wrong half of each kind.
        val kinds = forms.getValue("hybrid").map { it.s("kind") }.toSet()
        for (k in listOf("grant", "purpose-recovery-copy", "purpose-recovery-answer", "purpose-device-link-outer", "flip-ct", "flip-tag", "other-recipient", "x25519-only-other", "mlkem-only-other")) {
            assertTrue(k in kinds, "a hybrid row of kind $k")
        }
        // Every 0x01 row the old file had is kept; at least one of them is a grant the old reader adopted.
        assertTrue(forms.getValue("old").any { it.s("oldVerdict") == "ok" && logVerifies(it) }, "an old row the old reader would have adopted")
        val otherFirsts = forms.getValue("other").map { blob(it).firstOrNull()?.let { b -> b.toInt() and 0xff } }.toSet()
        assertTrue(otherFirsts.containsAll(listOf(null, 0x00, 0x03, 0xff)), "other ids 0x00, 0x03, 0xff and the empty blob")
    }

    @Test
    fun everyRowGetsItsExactVerdict() {
        gradeEvery("grant.cases", cases) { c ->
            val name = c.s("name")
            val me = readerOf(c.s("me"))
            val expect = c.o("expect")
            val expected = expect.s("verdict")
            val replay = replays.getValue(c.s("log"))
            // The log decides alone where it does not verify, whatever the blob (spec 01 section 6.3 step 6).
            replay.verdict?.let {
                assertEquals(expected, it.code, "$name: ${c.s("why")}")
                return@gradeEvery
            }
            val spy = GrantSpy(crypto)
            val result = S.open(spy, me, c.s("rowVaultId"), blob(c), replay.state)
            if (expected == "ok") {
                val opened = assertIs<Checked.Ok<OpenedGrant>>(result, "$name: ${c.s("why")}").value
                assertEquals(expect.s("vkB64"), Bytes.toB64(opened.vk), name)
                assertEquals(expect.s("from"), opened.from, name)
                assertEquals(expect.s("grantId"), opened.grantId, name)
                assertEquals(expect.l("issuedAt"), opened.issuedAt, name)
                assertEquals(replay.state?.latestAdd(me.userId), opened.add, name)
                opened.wipe()
            } else {
                assertEquals(expected, assertIs<Checked.Refused<VaultGrantVerdict>>(result, "$name: ${c.s("why")}").verdict.code, "$name: ${c.s("why")}")
            }
            assertEquals(0, spy.h.sealOpens, "$name: the X25519-only sealed box is never opened")
            if (form(c) != "hybrid") assertEquals(0, spy.h.engineDecaps + spy.h.x25519Calls + spy.h.aeadDecrypts, "$name: no key used before the id")
            assertEquals(emptyList(), spy.h.unwiped(), "$name: every secret of the open is wiped")
        }
    }

    @Test
    fun everyOldRowTheOldReaderAdopted_isAWorkingOldGrant_andTheProductRefusesIt() {
        val old = cases.filter { form(it) == "old" && it.s("oldVerdict") == "ok" }
        gradeEvery("grant.cases (old, adopted before)", old) { c ->
            val me = accounts.o(c.s("me"))
            val box = crypto.boxKeypairFromSeed(me.b64("seedB64"))
            val b = blob(c)
            // In the test, not in the product: the sealed box under the id opens to a signed grant frame.
            val frame = crypto.sealOpen(box.publicKey, box.privateKey, b.copyOfRange(1, b.size))
            assertTrue(GrantBytes.isGrantFrame(frame), "${c.s("name")}: a signed grant under the old id")
            frame.fill(0)
        }
    }

    @Test
    fun everyHybridRowThatOpens_opensOnlyUnderPurposeGrant() {
        val opening = cases.filter { form(it) == "hybrid" && it.o("expect").s("verdict") == "ok" }
        gradeEvery("grant.cases (hybrid, opens)", opening) { c ->
            val me = readerOf(c.s("me"))
            val b = blob(c)
            val frame = HybridSeal.open(crypto, HybridPurpose.GRANT, me.skX, me.pkX, me.dk, me.ek, b)
            assertTrue(GrantBytes.isGrantFrame(frame), "${c.s("name")}: purpose grant opens to the signed frame")
            frame.fill(0)
            for (p in HybridPurpose.entries.filter { it != HybridPurpose.GRANT }) {
                assertFailsWith<HybridUnopenableException>("${c.s("name")} under ${p.ascii}") {
                    HybridSeal.open(crypto, p, me.skX, me.pkX, me.dk, me.ek, b)
                }
            }
        }
    }

    @Test
    fun theKeysTheHybridRowsAreSealedToAreTheAccounts_notAnyOtherKey() {
        // Each account's ML-KEM key is distinct, so no row can open under another account's ML-KEM key by accident.
        val eks = accounts.keys.map { Bytes.toHexLower(crypto.sha256(AccountKem.fromIdentitySeed(crypto, accounts.o(it).b64("seedB64")).publicKey)) }
        assertEquals(eks.size, eks.toSet().size, "every account has its own ML-KEM key")
    }
}
