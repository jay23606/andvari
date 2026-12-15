package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.AssistedRecoveryFields
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The recovery copies' cross-implementation vectors (spec/test-vectors, the file named in the seam), written by the
 * independent oracle under tools/vector-gen/oracle from the specification alone; this is the Kotlin grader, and
 * web/src/crypto/recoverycopy.vectors.test.ts is the web grader of the same rows.
 *
 * The file's shape (the oracle writes exactly this; every byte string is unpadded base64url unless its name ends in Hex):
 * - `oracle`: `description`, `node`, `noble`, `python`, `mlkem` (what computed the rows), each a non-empty string;
 * - `instanceId`;
 * - `sheets[]`: `name`, `seedB64`, `x25519PubB64`, `kemSeedHex`, `ekB64`, `ekSha256Hex`, `recoveryFp`, `oldFormFp`;
 * - `accounts[]`: `name`, `userId`, `emailNorm`, `identityPubB64`, `uvkB64`, `encryptedIdentitySeedB64`, `genesisB64`, `accountId`;
 * - `requests[]`: `name`, `rSecB64`, `rPubB64`, `rKemSeedHex`, `rKemB64`, `rKemSha256Hex`, `requestCode`;
 * - `copies[]` (known answers): `name`, `account`, `sheet`, `issuedAt`, `ephPrivHex`, `mHex`, `frameB64`, `sealedB64`, `sealedBytes`;
 * - `copyOpens[]`: `name`, `why`, `layer` (`opener`, `assist` or `fleet`), `sheet`, `account`, `typedEmail` (assist), `sealedB64`,
 *   `expect` {`verdict`, and for `ok` the `uvkB64`};
 * - `answers[]` (known answers): `name`, `request`, `signer` (a sheet), `account`, `requestId`, `commitB64`, `issuedAt`,
 *   `ephPrivHex`, `mHex`, `frameB64`, `sealedPartB64`, `sealedPartBytes`, `commitHash`, `token`;
 * - `answerOpens[]`: `name`, `why`, `request`, `sheet` (the pinned card's key), `servedEkSha256Hex` (the recovery ML-KEM hash the device is handed), `account`, `requestId`, `tokenVersion`,
 *   `sealedPartB64`, `typedEmail`, `expect` {`verdict`, and for `ok` the `uvkB64`};
 * - `tokens[]`: `name`, `why`, `text`, `requestId`, `requestKey`, `emailNorm`, `expect` (`ok` or the reader's refusal code).
 *
 * If the Kotlin and the file disagree, the work stops; nobody writes the file again from the Kotlin side.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class RecoveryCopyVectorTest {
    private val crypto = createCryptoProvider()
    private val seam = RecoveryCopyTestSeam
    private val v: JsonObject = Json.parseToJsonElement(readVector(seam.VECTOR_FILE)).jsonObject

    private fun JsonObject.s(k: String): String = getValue(k).jsonPrimitive.content
    private fun JsonObject.b(k: String): ByteArray = Bytes.fromB64(s(k))
    private fun JsonObject.h(k: String): ByteArray = Bytes.fromHexLower(s(k)) ?: error("$k is not lowercase hex")
    private fun JsonObject.l(k: String): Long = s(k).toLong()
    private fun rows(k: String): List<JsonObject> = (v.getValue(k) as JsonArray).map { it.jsonObject }
    private fun byName(k: String): Map<String, JsonObject> = rows(k).associateBy { it.s("name") }

    private val sheets = byName("sheets")
    private val accounts = byName("accounts")
    private val requests = byName("requests")
    private val instanceId get() = v.s("instanceId")

    private fun sheetKeys(name: String): RecoverySheetKeys {
        val r = sheets.getValue(name)
        return RecoverySheetKeys(crypto.boxKeypairFromSeed(r.b("seedB64")), seam.recoveryKemOf(crypto, r.b("seedB64")))
    }

    private fun signerOf(name: String): KeyPairBytes = crypto.signKeypairFromSeed(sheets.getValue(name).b("seedB64"))

    private fun identity(name: String): IdentityCheck = accounts.getValue(name).let { IdentityCheck(it.s("encryptedIdentitySeedB64"), it.s("identityPubB64"), it.s("genesisB64")) }

    private fun requestKeys(name: String): RequestKeys {
        val r = requests.getValue(name)
        return RequestKeys(KeyPairBytes(r.b("rPubB64"), r.b("rSecB64")), MlKem768.keypairFromSeed(crypto, r.h("rKemSeedHex")))
    }

    @Test
    fun theFileIsTheOraclesAndCoversEveryCase() {
        val oracle = v.getValue("oracle").jsonObject
        for (k in listOf("description", "node", "noble", "python", "mlkem")) assertTrue(oracle.s(k).isNotBlank(), "oracle.$k is recorded")
        assertTrue(sheets.size >= 2 && accounts.size >= 2 && requests.size >= 2, "at least two of each")
        val copyVerdicts = rows("copyOpens").map { it.getValue("expect").jsonObject.s("verdict") }.toSet()
        for (want in listOf("ok", "unopenable", "old_seal", "needs_newer_andvari", "user_mismatch", "recovery_fp_mismatch", "email_mismatch", "no_address")) {
            assertTrue(want in copyVerdicts, "a copy row answers $want")
        }
        assertEquals(setOf("opener", "assist", "fleet"), rows("copyOpens").map { it.s("layer") }.toSet(), "every layer is graded")
        val answerVerdicts = rows("answerOpens").map { it.getValue("expect").jsonObject.s("verdict") }.toSet()
        for (want in listOf("ok", "unopenable", "old_seal", "signer_not_pinned_key", "request_mismatch")) assertTrue(want in answerVerdicts, "an answer row answers $want")
        val tokenVerdicts = rows("tokens").map { it.s("expect") }.toSet()
        for (want in listOf("ok", "not_an_answer", "answer_cut_short")) assertTrue(want in tokenVerdicts, "a token row answers $want")
        assertTrue(rows("copies").map { it.s("sheet") }.toSet().size >= 2, "known-answer copies to at least two sheets")
    }

    @Test
    fun everySheetGivesItsTwoKeysAndItsFingerprint() {
        for (r in sheets.values) {
            val n = r.s("name")
            val seed = r.b("seedB64")
            assertContentEquals(r.b("x25519PubB64"), crypto.boxKeypairFromSeed(seed).publicKey, n)
            assertContentEquals(r.h("kemSeedHex"), RecoverySpec.kemSeedOf(crypto, seed), "$n: the ML-KEM seed")
            val kem = seam.recoveryKemOf(crypto, seed)
            assertContentEquals(r.b("ekB64"), kem.publicKey, "$n: the product's recovery ML-KEM key")
            assertContentEquals(r.h("ekSha256Hex"), crypto.sha256(kem.publicKey), n)
            assertEquals(r.s("recoveryFp"), seam.recoveryFpOf(crypto, r.b("x25519PubB64"), r.b("ekB64")), "$n: the product's fingerprint over both keys")
            assertEquals(r.s("recoveryFp"), RecoverySpec.recoveryFp(crypto, r.b("x25519PubB64"), r.b("ekB64")), "$n: the specification's construction")
            assertEquals(r.s("oldFormFp"), RecoverySpec.oldFormFp(crypto, r.b("x25519PubB64")), n)
        }
    }

    @Test
    fun everyRequestCodeCoversBothRequestKeys() {
        for (r in requests.values) {
            assertContentEquals(r.b("rPubB64"), crypto.x25519(r.b("rSecB64"), ByteArray(32).also { it[0] = 9 }), "${r.s("name")}: rPub = X25519(rSec, 9)")
            assertContentEquals(r.b("rKemB64"), MlKem768.keypairFromSeed(crypto, r.h("rKemSeedHex")).publicKey, "${r.s("name")}: rKem from its seed")
            assertEquals(r.s("requestCode"), seam.requestCodeOf(crypto, r.b("rPubB64"), r.b("rKemB64")), r.s("name"))
        }
    }

    @Test
    fun everyKnownAnswerCopyIsTheRowsByteForByteAndOpens() {
        for (r in rows("copies")) {
            val n = r.s("name")
            val acc = accounts.getValue(r.s("account"))
            val sheet = sheets.getValue(r.s("sheet"))
            val identitySeed = Envelope.openB64(crypto, acc.b("uvkB64"), acc.s("encryptedIdentitySeedB64"), Ad.idkey(acc.s("userId")))
            val signer = crypto.signKeypairFromSeed(identitySeed)
            val frame = SignedStatement.build(
                crypto, signer, Statement.EscrowUvk(acc.s("userId"), acc.b("identityPubB64"), sheet.s("recoveryFp"), r.l("issuedAt"), acc.b("uvkB64"), acc.s("emailNorm")),
            )
            assertContentEquals(r.b("frameB64"), frame, "$n: the product's version-3 statement is the oracle's")
            val sealed = HybridSeal.sealWithFixedEphAndMessage(
                crypto, HybridPurpose.RECOVERY_COPY, sheet.b("x25519PubB64"), sheet.b("ekB64"), sheet.h("ekSha256Hex"), frame, r.h("ephPrivHex"), r.h("mHex"),
            )
            assertContentEquals(r.b("sealedB64"), sealed, "$n: the hybrid seal under recovery-copy is the oracle's")
            assertEquals(r.l("sealedBytes").toInt(), sealed.size, n)
            assertEquals(RecoverySpec.copyBytes(acc.s("emailNorm")), sealed.size, "$n: 1,544 + E")
            val o = assertIs<CopyOpen.Opened>(seam.open(crypto, sheetKeys(r.s("sheet")), sealed, acc.s("userId"), acc.s("accountId").take(32), identity(r.s("account"))), n).opened
            assertContentEquals(acc.b("uvkB64"), o.uvk, n)
            o.wipe()
        }
    }

    @Test
    fun everyCopyOpenRowIsTheProductsVerdict() {
        for (r in rows("copyOpens")) {
            val n = r.s("name")
            val acc = accounts.getValue(r.s("account"))
            val keys = sheetKeys(r.s("sheet"))
            val sealed = r.b("sealedB64")
            val got = when (r.s("layer")) {
                "opener" -> seam.open(crypto, keys, sealed, acc.s("userId"), acc.s("accountId").take(32), identity(r.s("account")))
                "assist" -> seam.openForAssist(crypto, keys, sealed, acc.s("userId"), r.s("typedEmail"), acc.s("accountId").take(32), identity(r.s("account")))
                "fleet" -> seam.openForFleet(crypto, keys, sealed, acc.s("userId"), identity(r.s("account")))
                else -> error("$n: unknown layer")
            }
            val expect = r.getValue("expect").jsonObject
            when (val verdict = expect.s("verdict")) {
                "ok" -> {
                    val o = assertIs<CopyOpen.Opened>(got, n).opened
                    assertContentEquals(expect.b("uvkB64"), o.uvk, n)
                    o.wipe()
                }
                else -> assertEquals(verdict, assertIs<CopyOpen.Refused>(got, n).code, "$n: ${r.s("why")}")
            }
        }
    }

    @Test
    fun everyKnownAnswerAnswerIsTheRowsByteForByteAndReads() {
        for (r in rows("answers")) {
            val n = r.s("name")
            val acc = accounts.getValue(r.s("account"))
            val req = requests.getValue(r.s("request"))
            val fields = AssistedRecoveryFields(instanceId, acc.s("userId"), r.s("requestId"), req.s("rPubB64"), acc.b("uvkB64"), r.l("issuedAt"), acc.s("emailNorm"), r.b("commitB64"))
            val frame = seam.signAnswer(crypto, signerOf(r.s("signer")), fields)
            assertContentEquals(r.b("frameB64"), frame, "$n: the product's signed answer is the oracle's")
            val blob = HybridSeal.sealWithFixedEphAndMessage(
                crypto, HybridPurpose.RECOVERY_ANSWER, req.b("rPubB64"), req.b("rKemB64"), req.h("rKemSha256Hex"), frame, r.h("ephPrivHex"), r.h("mHex"),
            )
            assertEquals(HybridSeal.ID, blob[0].toInt(), n)
            assertContentEquals(r.b("sealedPartB64"), blob.copyOfRange(1, blob.size), "$n: the sealed part is the seal without its id")
            assertEquals(r.l("sealedPartBytes").toInt(), blob.size - 1, n)
            assertEquals(seam.answerSealedBytes(acc.s("emailNorm")), blob.size - 1, "$n: 1,613 + E")
            assertEquals(r.s("commitHash"), io.silencelen.andvari.core.trust.AssistedRecovery.commitHash(crypto, r.b("commitB64")), n)
            assertEquals(listOf("andvari-answer", "4", r.s("requestId"), req.s("rPubB64"), r.s("commitHash"), r.s("sealedPartB64")).joinToString(":"), r.s("token"), n)
            assertNull(seam.readToken(r.s("token"), r.s("requestId"), req.s("rPubB64"), acc.s("emailNorm")), "$n: the reader takes it")
        }
    }

    @Test
    fun everyAnswerOpenRowIsTheProductsVerdict() {
        for (r in rows("answerOpens")) {
            val n = r.s("name")
            val acc = accounts.getValue(r.s("account"))
            val sheet = sheets.getValue(r.s("sheet"))
            val got = seam.openAnswer(
                crypto, requestKeys(r.s("request")), r.s("tokenVersion"), r.b("sealedPartB64"), sheet.s("recoveryFp"), r.h("servedEkSha256Hex"),
                instanceId, r.s("requestId"), r.s("typedEmail"), identity(r.s("account")), null,
            )
            val expect = r.getValue("expect").jsonObject
            when (val verdict = expect.s("verdict")) {
                "ok" -> {
                    val o = assertIs<AnswerOpen.Opened>(got, n).opened
                    assertContentEquals(expect.b("uvkB64"), o.uvk, n)
                    o.wipe()
                }
                else -> assertEquals(verdict, assertIs<AnswerOpen.Refused>(got, n).code, "$n: ${r.s("why")}")
            }
        }
    }

    @Test
    fun everyTokenRowIsTheReadersVerdict() {
        for (r in rows("tokens")) {
            val got = seam.readToken(r.s("text"), r.s("requestId"), r.s("requestKey"), r.s("emailNorm"))
            assertEquals(r.s("expect"), got ?: "ok", "${r.s("name")}: ${r.s("why")}")
        }
    }
}
