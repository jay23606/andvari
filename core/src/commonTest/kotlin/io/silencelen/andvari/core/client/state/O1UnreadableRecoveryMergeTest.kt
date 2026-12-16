package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.ALL
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.U
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.recoveryKeys
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.text
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.withAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The merge of a served copy with the local one (design §5.4) never loses a recovery record this build cannot read: not
 * when both copies hold it, not when only one does (whichever seq is larger), not to an older record this build reads.
 * Only the person's explicit choice made over it wins against the copy that still holds it. Every merged document
 * writes exactly one recovery key.
 */
class O1UnreadableRecoveryMergeTest {
    private fun doc(t: String): AccountDocument = assertNotNull(AccountDocumentCodec.decode(U, t), t).document
    private fun written(local: AccountDocument, served: AccountDocument): String =
        AccountDocumentCodec.encode(U, AccountMerge.merge(local, served).document)

    private fun keeps(out: String, raw: String, why: String) {
        assertTrue("\"recovery\":$raw" in out, "$why: kept as it came: $out")
        assertEquals(1, recoveryKeys(out), "$why: one recovery key")
    }

    // ---- rule 1 and rule 3 ----

    @Test fun bothCopiesHoldingTheRecordKeepIt() {
        for ((name, raw) in ALL) for ((ls, ss) in listOf(3L to 2L, 2L to 3L, 3L to 3L)) {
            keeps(written(doc(text(raw, seq = ls)), doc(text(raw, seq = ss))), raw, "$name, local seq $ls, served seq $ss")
        }
    }

    @Test fun oneCopyHoldingTheRecordKeepsItWhicheverSideAndSeq() {
        for ((name, raw) in ALL) for ((withSeq, withoutSeq) in listOf(3L to 2L, 2L to 3L, 3L to 3L)) {
            val with = doc(text(raw, seq = withSeq))
            val without = doc(text(null, seq = withoutSeq))
            keeps(written(with, without), raw, "$name, held locally (seq $withSeq, other $withoutSeq)")
            keeps(written(without, with), raw, "$name, served (seq $withSeq, other $withoutSeq)")
        }
    }

    @Test fun anOlderReadableRecordLosesToTheUnreadableOne() {
        val older = "{\"posture\":\"private\",\"fp\":\"none\",\"at\":5}"
        for ((name, raw) in withAt(9_000)) for ((rs, us) in listOf(3L to 2L, 2L to 3L)) {
            val readable = doc(text(older, seq = rs))
            val unreadable = doc(text(raw, seq = us))
            keeps(written(readable, unreadable), raw, "$name served, readable local")
            keeps(written(unreadable, readable), raw, "$name local, readable served")
        }
    }

    // ---- rule 4: the person's explicit choice is the one road that replaces it ----

    @Test fun aChoiceMadeOverTheRecordWinsAgainstTheCopyThatStillHoldsIt() {
        for ((name, raw) in withAt(9_000)) for (posture in listOf("private", "operator")) {
            val held = doc(text(raw, seq = 2))
            val chosen = RecoveryRecord(posture, if (posture == "private") "none" else O1UnreadableRecoveryShapes.HEX, 1_000)
            val local = O1UnreadableRecoverySeam.settingsChoiceChange(chosen)(held).copy(seq = 3)
            for ((l, s) in listOf(local to held, held to local)) {
                val merged = AccountMerge.merge(l, s).document
                val r = assertNotNull(merged.recovery, "$name: the choice is in force")
                assertEquals(posture to chosen.fp, r.posture to r.fp, "$name: the chosen record")
                assertTrue(r.at >= chosen.at, "$name: stamped at or after the choice")
                val out = AccountDocumentCodec.encode(U, merged)
                assertFalse("\"recovery\":$raw" in out, "$name: replaced, not kept beside it: $out")
                assertEquals(1, recoveryKeys(out), "$name: one recovery key")
            }
        }
    }
}
