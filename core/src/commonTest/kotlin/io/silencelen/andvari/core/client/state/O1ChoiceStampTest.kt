package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.ALL
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.HEX
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.U
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.recoveryKeys
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.text
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.withAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

/**
 * The time a person's recovery choice made over a record this build cannot read is stamped with: one past that record's
 * integer `at` when it is not below the choice's own time, else the choice's own time; a shape with no integer `at`
 * takes the choice's own time. Either way the choice wins every later merge with the copy that still holds the record.
 */
class O1ChoiceStampTest {
    private val now = 1_000L
    private val noIntegerAt = setOf("private without at", "private with at as text", "a text", "an array", "a number")

    private fun doc(t: String): AccountDocument = assertNotNull(AccountDocumentCodec.decode(U, t), t).document

    /** The choice made at [now] over [raw] (Settings' change), checked stamped at [expectedAt], then merged both ways with the copy that still holds [raw]. */
    private fun choiceOver(name: String, raw: String, expectedAt: Long) {
        for (posture in listOf("private", "operator")) {
            val held = doc(text(raw, seq = 2))
            val chosen = RecoveryRecord(posture, if (posture == "private") "none" else HEX, now)
            val local = O1UnreadableRecoverySeam.settingsChoiceChange(chosen)(held).copy(seq = 3)
            val stamped = assertNotNull(local.recovery, "$name, $posture: the choice is written")
            assertEquals(Triple(posture, chosen.fp, expectedAt), Triple(stamped.posture, stamped.fp, stamped.at), "$name, $posture: the choice's stamp")
            for ((l, s) in listOf(local to held, held to local)) {
                val merged = AccountMerge.merge(l, s).document
                val r = assertNotNull(merged.recovery, "$name, $posture: the choice is in force after the merge")
                assertEquals(Triple(posture, chosen.fp, expectedAt), Triple(r.posture, r.fp, r.at), "$name, $posture: the choice wins the merge")
                val out = AccountDocumentCodec.encode(U, merged)
                assertFalse("\"recovery\":$raw" in out, "$name, $posture: replaced, not kept beside it: $out")
                assertEquals(1, recoveryKeys(out), "$name, $posture: one recovery key")
            }
        }
    }

    @Test fun aChoiceOverARecordWithAnIntegerAtNotBelowNowIsStampedOnePastItAndWinsEveryLaterMerge() {
        for ((at, expected) in listOf(now to now + 1, 9_000L to 9_001L, 5L to now)) {
            for ((name, raw) in withAt(at)) choiceOver("$name, at $at", raw, expected)
        }
    }

    @Test fun aChoiceOverAShapeWithNoIntegerAtIsStampedNowAndWinsEveryLaterMerge() {
        val shapes = ALL.filter { (name, _) -> name in noIntegerAt }
        assertEquals(noIntegerAt.size, shapes.size, "every shape with no integer at is asked")
        for ((name, raw) in shapes) choiceOver(name, raw, now)
    }
}
