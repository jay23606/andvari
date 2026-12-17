package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.client.onboard.AccountOpen
import io.silencelen.andvari.core.client.onboard.AccountOpenResult
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.Ad
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.Envelope
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.PersonalWrap
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The operator account's identity step (spec 01 §5.7), graded off `identity-step.json` from the independent oracle.
 * Every row is one open of a version-2 (or version-3) genesis on a device (§5.7.2), through the open production runs
 * ([AccountOpen.check]), with the keys derived from the row's seed (never taken from a server), the operator pairs and
 * kept step hash the row hands, the pinned card's instance and a served personal wrap naming the personal vault. Where
 * the row has the server's answer, the server's checks of a posted step (§5.7.4, in the route's order) are graded too:
 * a card naming the caller, then a stored version-3 genesis, then [IdentityStep.checkAtServer].
 */
class IdentityStepVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector("identity-step.json")
    private val userId = v.s("userId")
    private val personalVaultId = v.s("personalVaultId")
    private val accounts = v.rows("accounts").associateBy { it.s("seedRow") }

    @Test
    fun theFileHasTheSectionsThisSuiteGrades_andNoOther() {
        assertSections(v, "_about", "userId", "otherUserId", "instanceId", "personalVaultId", "createdAt", "issuedAt", "accounts", "rows")
    }

    /** Each account's keys, as the seed makes them, are the ones the file names. */
    @Test
    fun accounts_theSeedsMakeTheNamedKeys() {
        gradeEvery("identity-step.accounts", v.rows("accounts")) { a ->
            val seed = hexBytes(a.s("identitySeedHex"))
            val identity = crypto.boxKeypairFromSeed(seed.copyOf())
            val signing = crypto.signKeypairFromSeed(seed.copyOf())
            val kem = AccountKem.fromIdentitySeed(crypto, seed.copyOf())
            assertEquals(a.s("identityPubB64"), Bytes.toB64(identity.publicKey), a.s("seedRow"))
            assertEquals(a.s("signPubB64"), Bytes.toB64(signing.publicKey), a.s("seedRow"))
            assertEquals(a.s("kemKey"), Bytes.toHexLower(crypto.sha256(kem.publicKey)), a.s("seedRow"))
            assertEquals(a.s("shortForm"), IdentityF3Short.of(crypto, identity.publicKey, kem.publicKey), a.s("seedRow"))
            identity.privateKey.fill(0)
            signing.privateKey.fill(0)
            kem.privateKey.fill(0)
        }
    }

    @Test
    fun rows_everyOpenGetsItsExactVerdict_andTheServerItsAnswer() {
        val known = setOf("name", "why", "seedRow", "genesisB64", "stepB64", "operators", "keptStepHash", "stepStatementUtf8", "stepSigner", "expect")
        gradeEvery("identity-step.rows", v.rows("rows")) { r ->
            val name = r.s("name")
            assertInputsKnown(r, known, name)
            val expect = r.o("expect")
            val account = accounts.getValue(r.s("seedRow"))
            val seed = hexBytes(account.s("identitySeedHex"))
            val operators = r.getValue("operators").jsonArray.map { it.jsonObject }.map { it.s("userId") to Bytes.fromB64(it.s("operatorSignKeyB64")) }
            val stepB64 = r.sOrNull("stepB64")
            val uvk = ByteArray(32) { 1 }
            val wrap = PersonalWrap(personalVaultId, Envelope.sealB64(crypto, uvk, ByteArray(32) { 2 }, Ad.vkPersonal(personalVaultId, userId)))
            val result = AccountOpen.check(
                crypto, userId, uvk.copyOf(), crypto.boxKeypairFromSeed(seed.copyOf()), crypto.signKeypairFromSeed(seed.copyOf()),
                AccountKem.fromIdentitySeed(crypto, seed.copyOf()), account.s("identityPubB64"), r.s("genesisB64"), wrap, v.s("instanceId"), null,
                stepB64, operators, r.sOrNull("keptStepHash"),
            )
            val graded = mutableSetOf("verdict")
            if (expect.s("verdict") == "ok") {
                val opened = assertIs<AccountOpenResult.Opened>(result, "$name: ${(result as? AccountOpenResult.IdentityFault)?.reason}").account
                assertEquals(expect.s("stepHash"), opened.identityStepHash, "$name: the step hash the device keeps")
                assertEquals(expect.s("shortForm"), opened.accountId(crypto), "$name: the account ID, from the step")
                graded += setOf("stepHash", "shortForm")
            } else {
                assertEquals(expect.s("verdict"), assertIs<AccountOpenResult.IdentityFault>(result, name).reason, "$name: the first failing check")
            }
            if (expect["server"] != null && expect["server"] !is JsonNull) {
                assertEquals(expect.s("server"), serverAnswer(r, account, operators, stepB64), "$name: the server's answer to the step")
                graded += "server"
            }
            assertExpectGraded(expect, graded, name)
        }
    }

    /** §5.7.4 in order, on a server holding the row's genesis, the seed's identityPub, cards naming [operators], and no step. */
    private fun serverAnswer(r: JsonObject, account: JsonObject, operators: List<Pair<String, ByteArray>>, stepB64: String?): String {
        val naming = operators.filter { it.first == userId }.map { it.second }
        if (naming.isEmpty()) return "not_operator"
        val genesis = Bytes.fromB64(r.s("genesisB64"))
        if (AccountGenesis.isVersion3(genesis)) return "step_taken"
        val frame = stepB64?.let { Bytes.fromB64Canonical(it) } ?: return "bad_step"
        return if (IdentityStep.checkAtServer(crypto, frame, Bytes.fromB64(account.s("identityPubB64")), naming, genesis, userId)) "stored" else "bad_step"
    }

    /** The F3 short form of an identity key and an ML-KEM key with the empty place (spec 01 §5.6). */
    private object IdentityF3Short {
        fun of(crypto: io.silencelen.andvari.core.crypto.CryptoProvider, identityPub: ByteArray, ek: ByteArray): String =
            io.silencelen.andvari.core.crypto.IdentityF3.shortForm(io.silencelen.andvari.core.crypto.IdentityF3.ofEmptyPlace(crypto, identityPub, ek))
    }
}
