package io.silencelen.andvari.core.trust

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The incoming operator's acceptance of a handover card (spec 01 section 5.8, purpose 0x0D), graded off
 * `next/operator-accept.json`, which the independent oracle wrote from the specification text alone: every valid row
 * verifies against the card it carries and [OperatorAccept.sign] makes its frame byte for byte; every refused row gets
 * exactly its verdict, in the order of the section.
 */
class OperatorRoleAcceptVectorTest {
    private val crypto = createCryptoProvider()
    private val v = vector("next/operator-accept.json")

    private fun JsonObject.s(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.n(key: String): Long = getValue(key).jsonPrimitive.long
    private fun JsonObject.b(key: String): ByteArray = Bytes.fromB64(s(key))
    private fun JsonObject.rowsOf(key: String): List<JsonObject> = getValue(key).jsonArray.map { it.jsonObject }

    private fun verify(row: JsonObject): Checked<VerifiedOperatorAccept, OperatorAcceptVerdict> = OperatorAccept.verify(
        crypto, row.b("frameB64"), row.s("instanceId"), row.n("seq"), row.s("prev"), row.s("operator"), row.b("operatorSignKeyB64"),
        row.getValue("genesisSignKeyB64").takeIf { it !is JsonNull }?.let { Bytes.fromB64(it.jsonPrimitive.content) }, row.n("nowMs"),
    )

    private fun verdict(row: JsonObject): String = verify(row).verdictOrNull()?.code ?: "ok"

    @Test
    fun constants_matchTheFile() {
        assertEquals(v.n("purposeCode").toInt(), OperatorAccept.PURPOSE_CODE)
        assertEquals(v.s("literal"), OperatorAccept.LITERAL)
        assertEquals(v.n("version").toInt(), OperatorAccept.VERSION)
        assertEquals(v.n("windowMaxMs"), OperatorAccept.WINDOW_MAX_MS)
        assertEquals(v.n("skewMs"), OperatorAccept.SKEW_MS)
        assertEquals(null, TrustPurpose.fromCode(OperatorAccept.PURPOSE_CODE), "no other purpose's verifier splits a 0x0D frame")
    }

    @Test
    fun valid_everyRowVerifies_andSignMakesItsFrameByteForByte() {
        val rows = v.rowsOf("valid")
        assertTrue(rows.isNotEmpty())
        val bob = crypto.signKeypairFromSeed(v.getValue("keys").jsonObject.getValue("bob").jsonObject.b("seedB64"))
        for (row in rows) {
            val why = row.s("why")
            val ok = assertIs<Checked.Ok<VerifiedOperatorAccept>>(verify(row), why).value
            assertEquals(row.s("frameHash"), ok.hash, why)
            val made = OperatorAccept.sign(crypto, bob, ok.fields)
            assertContentEquals(row.b("frameB64"), made, why)
            assertEquals(row.s("statementUtf8"), made.copyOfRange(SignedFrame.STATEMENT_OFFSET, made.size).decodeToString(), why)
            // The acceptance never passes as a statement of another purpose.
            assertEquals(FrameVerdict.BAD_FRAME, SignedFrame.split(made).verdictOrNull(), why)
        }
    }

    @Test
    fun refused_everyRowGetsItsExactVerdict() {
        val rows = v.rowsOf("refused")
        assertTrue(rows.size >= 30)
        val wrong = rows.filter { verdict(it) != it.s("verdict") }.map { "${it.s("why")}: ${verdict(it)}, the file says ${it.s("verdict")}" }
        assertEquals(emptyList(), wrong)
        assertTrue(rows.none { it.s("verdict") == "ok" })
    }

    @Test
    fun sign_refusesAnotherKeyAndAWindowTheVerifierWouldRefuse() {
        val bob = crypto.signKeypairFromSeed(v.getValue("keys").jsonObject.getValue("bob").jsonObject.b("seedB64"))
        val carol = crypto.signKeypairFromSeed(v.getValue("keys").jsonObject.getValue("carol").jsonObject.b("seedB64"))
        val fields = assertIs<Checked.Ok<VerifiedOperatorAccept>>(verify(v.rowsOf("valid").first())).value.fields
        assertFailsWith<IllegalArgumentException> { OperatorAccept.sign(crypto, carol, fields) }
        assertFailsWith<IllegalArgumentException> { OperatorAccept.sign(crypto, bob, fields.copy(expiresAt = fields.issuedAt)) }
        assertFailsWith<IllegalArgumentException> { OperatorAccept.sign(crypto, bob, fields.copy(expiresAt = fields.issuedAt + OperatorAccept.WINDOW_MAX_MS + 1)) }
    }
}
