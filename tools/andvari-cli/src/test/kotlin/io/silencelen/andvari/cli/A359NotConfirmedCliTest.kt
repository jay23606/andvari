package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.account.RecoveryPostureView
import io.silencelen.andvari.core.client.recovery.EscrowDecision
import io.silencelen.andvari.core.client.state.RecoveryRecord
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `andvari-cli recovery show` with no recovery record this build can read in the account state: the line says the
 * posture is not confirmed yet, in the approved words, and names the command that makes sure (`recovery private`, the
 * one private-posture write); `--json` says `"posture": "unconfirmed"` with `"recorded": false`, never `"private"`.
 * Whatever the card offers. A readable record prints as today.
 */
class A359NotConfirmedCliTest {
    private val hex = "ab".repeat(32)

    private fun view(record: RecoveryRecord?, offered: Boolean) = RecoveryPostureView(record, offered, EscrowDecision.None)

    private fun str(o: kotlinx.serialization.json.JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content

    @Test fun theLineForNoReadableRecordIsTheApprovedOne() {
        for (offered in listOf(true, false)) assertEquals(LINE, A359NotConfirmedCliSeam.postureLine(view(null, offered)), "offered: $offered")
    }

    @Test fun theJsonForNoReadableRecordIsUnconfirmedAndNotRecorded() {
        for (offered in listOf(true, false)) {
            val o = A359NotConfirmedCliSeam.postureJson(view(null, offered))
            assertEquals("unconfirmed", str(o, "posture"), "offered: $offered: $o")
            assertFalse((o["recorded"] as JsonPrimitive).boolean, "offered: $offered: $o")
        }
    }

    /** The inline form that printed "private" for a missing record is gone from the command. */
    @Test fun theCommandNoLongerSaysPrivateForAMissingRecord() {
        val f = File("src/main/kotlin/io/silencelen/andvari/cli/Commands.kt")
        assertTrue(f.isFile, "run from the tool's own directory: ${f.absolutePath}")
        val src = f.readText()
        assertFalse(src.contains("none recorded"), "the old line is gone")
        assertFalse(src.contains("p.record?.posture ?: \"private\""), "the old JSON default is gone")
    }

    // ---- controls: a readable record prints as today ----

    @Test fun controlAReadableRecordPrintsAsToday() {
        val priv = view(RecoveryRecord("private", "none", 5), true)
        assertEquals("posture:  private, key none", A359NotConfirmedCliSeam.postureLine(priv))
        assertEquals("private", str(A359NotConfirmedCliSeam.postureJson(priv), "posture"))
        assertTrue((A359NotConfirmedCliSeam.postureJson(priv)["recorded"] as JsonPrimitive).boolean)
        val op = view(RecoveryRecord("operator", hex, 5), true)
        assertEquals("posture:  operator, key $hex", A359NotConfirmedCliSeam.postureLine(op))
        assertEquals("operator", str(A359NotConfirmedCliSeam.postureJson(op), "posture"))
    }

    companion object {
        const val LINE = "posture:  not confirmed yet: the server may still hold a recovery copy of your account. To make sure no copy is kept, run andvari-cli recovery private."
    }
}
