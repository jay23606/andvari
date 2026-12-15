package io.silencelen.andvari.core.crypto

import io.silencelen.andvari.core.readVector
import io.silencelen.andvari.core.trust.GenesisV3TestSeam
import io.silencelen.andvari.core.trust.IdentityFileParts
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The escrow vector files whose anchors are the account ID over both keys (spec 04 section 4 steps 0 to 10; spec 01 section 6.8), once their copies
 * are written again as recovery copies of today's form. Each anchored row with an opener expectation is graded by the
 * copy's own id byte:
 * - a verdict that steps 0 and 1 decide (the inputs and the anchor, before the seal is looked at) is the row's verdict,
 *   whatever the copy;
 * - a copy whose id is 0x02 gets exactly the file's verdict, and a row the file says opens must open, for the account the
 *   row names;
 * - a copy whose id is 0x01 is `old_seal`, never opened, whatever the file says;
 * - any other id is `needs_newer_andvari`.
 *
 * The file of the version-3 copy's layout must hold at least one row whose copy is 0x02 and which opens: a file whose copies
 * are all of the old form proves nothing about today's opener, and this grader fails on it.
 *
 * If the Kotlin and the file disagree, the work stops; nobody writes the file again from the Kotlin side.
 *
 * These tests pin required behaviour; change one only with a written security review.
 */
class EscrowF3HybridRowsTest {
    private val crypto = createCryptoProvider()
    private val gaps = RecoveryGapsSeam
    private val files = GenesisV3TestSeam

    /** Verdicts that steps 0 and 1 decide before the copy is looked at. */
    private val beforeTheSeal = setOf("bad_user_id", "bad_anchor", "identity_check_required", "identity_fp_mismatch", "unanchored_not_acknowledged")

    private fun JsonObject.s(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.sOrNull(key: String): String? = get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content
    private fun JsonObject.o(key: String): JsonObject = getValue(key).jsonObject
    private fun JsonObject.oOrNull(key: String): JsonObject? = get(key)?.takeIf { it !is JsonNull }?.jsonObject
    private fun JsonObject.flag(key: String): Boolean = get(key)?.jsonPrimitive?.booleanOrNull == true

    private class Row(val name: String, val anchor: String?, val identityFile: JsonObject?, val sealedB64: String, val userId: String, val verdict: String)

    private fun rowsOf(file: String, v: JsonObject): List<Row> = if (file == files.ESCROW_OLD_LAYOUT_VECTORS) {
        v.getValue("open").jsonArray.map { it.jsonObject }.map { r ->
            Row(r.s("name"), r.sOrNull("expectedIdentityFpPrefix"), r.oOrNull("identityCheck"), r.s("sealedB64"), r.s("expectedUserId"), r.sOrNull("verdict") ?: "ok")
        }
    } else {
        val identityFiles = v.o("identityFiles")
        v.getValue("open").jsonArray.map { it.jsonObject }.filter { it.o("input").s("mode") != "verify" }.mapNotNull { r ->
            val i = r.o("input")
            val verdict = r.oOrNull("expectOpener")?.s("verdict") ?: return@mapNotNull null
            Row(
                "open/" + r.s("name"), i.sOrNull("identityFp").takeUnless { i.flag("noIdentityAnchor") },
                i.sOrNull("identityFile")?.let { identityFiles.oOrNull(it) }, i.s("sealedB64"), i.sOrNull("user") ?: "", verdict,
            )
        }
    }

    /** The identity file's key is not 32 bytes: then `identity_check_failed` is step 0's, before the seal. */
    private fun keyIsNot32Bytes(r: Row): Boolean = r.identityFile?.sOrNull("identityPubB64")?.let { Bytes.fromB64Canonical(it)?.size != 32 } ?: true

    private fun opener(r: Row, org: KeyPairBytes, orgKem: KeyPairBytes, copy: ByteArray): String {
        val parts = r.identityFile?.let { IdentityFileParts(it.s("encryptedIdentitySeedB64"), it.s("identityPubB64"), it.sOrNull(files.VECTOR_GENESIS_KEY)) }
        return try {
            val o = files.open(crypto, org, orgKem, copy, r.userId, r.anchor, parts)
            val who = o.userId
            o.wipe()
            if (who == r.userId) "ok" else "opened for $who"
        } catch (e: EscrowOpenException) {
            e.verdict.code
        }
    }

    @Test
    fun everyAnchoredRowIsGradedByItsCopysId_andTheV3FileHasAHybridRowThatOpens() {
        var hybridOpens = 0
        var graded = 0
        for (file in listOf(files.ESCROW_OLD_LAYOUT_VECTORS, files.ESCROW_V3_LAYOUT_VECTORS)) {
            val v = Json.parseToJsonElement(readVector(file)).jsonObject
            val seed = Bytes.fromB64(v.oOrNull("org")?.s("seedB64") ?: v.o("sheet").s("seedB64"))
            val org = crypto.boxKeypairFromSeed(seed.copyOf())
            val orgKem = RecoveryCopyTestSeam.recoveryKemOf(crypto, seed.copyOf())
            val rows = rowsOf(file, v).filter { it.anchor != null }
            assertTrue(rows.isNotEmpty(), "$file: anchored rows with an opener expectation")
            val differences = rows.mapNotNull { r ->
                val copy = gaps.f3RowCopy(r.sealedB64) ?: return@mapNotNull "${r.name}: the copy is not canonical base64url"
                val want = when {
                    r.verdict in beforeTheSeal -> r.verdict
                    r.verdict == "identity_check_failed" && keyIsNot32Bytes(r) -> r.verdict
                    copy[0].toInt() == HybridSeal.ID -> r.verdict
                    copy[0].toInt() == 0x01 -> "old_seal"
                    else -> "needs_newer_andvari"
                }
                val got = opener(r, org, orgKem, copy)
                graded++
                if (file == files.ESCROW_V3_LAYOUT_VECTORS && copy[0].toInt() == HybridSeal.ID && r.verdict == "ok" && got == "ok") hybridOpens++
                if (got != want) "${r.name} (id ${copy[0].toInt() and 0xFF}): the file says ${r.verdict}, so the opener must answer $want; it answers $got" else null
            }
            assertEquals(emptyList(), differences, "$file: anchored rows")
        }
        assertTrue(graded > 0, "rows were graded")
        assertTrue(hybridOpens > 0, "${files.ESCROW_V3_LAYOUT_VECTORS}: at least one row whose copy is 0x02 opens (a file of old copies only proves nothing)")
    }
}
