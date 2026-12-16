package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.ALL
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.HEX
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.U
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.recoveryKeys
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.text
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.withAt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A recovery record this build cannot read that holds no integer `at`, met in a merge by another record: the record of
 * the copy with the higher seq is kept, the local copy's on a tie, as for unknown keys. So a stale record held on this
 * device never wins over the newer one the server serves (the device never shows that stale choice, and its next write
 * never erases the served record), and the person's choice made over it in Settings still wins every later merge.
 */
class RecoveryNoIntegerAtMergeTest {
    private val noIntegerAt = setOf("private without at", "private with at as text", "a text", "an array", "a number")
    private val shapes = ALL.filter { (name, _) -> name in noIntegerAt }
    private val stale = listOf(RecoveryRecord("private", "none", 5), RecoveryRecord("operator", HEX, 5))
    private val now = 1_000L

    private fun doc(t: String): AccountDocument = assertNotNull(AccountDocumentCodec.decode(U, t), t).document
    private fun readable(r: RecoveryRecord, seq: Long): AccountDocument =
        doc(text("{\"posture\":\"${r.posture}\",\"fp\":\"${r.fp}\",\"at\":${r.at}}", seq = seq))
    private fun unreadable(raw: String, seq: Long): AccountDocument = doc(text(raw, seq = seq))

    /** [local] merged with [served] keeps [raw] as it came, and no record this build acts on. */
    private fun keepsRaw(local: AccountDocument, served: AccountDocument, raw: String, why: String) {
        val merged = AccountMerge.merge(local, served).document
        val out = AccountDocumentCodec.encode(U, merged)
        assertNull(merged.recovery, "$why: no record this build acts on: $out")
        assertTrue("\"recovery\":$raw" in out, "$why: kept as it came: $out")
        assertEquals(1, recoveryKeys(out), "$why: one recovery key: $out")
    }

    /** [local] merged with [served] keeps the readable record [r], and nothing this build cannot read beside it. */
    private fun keepsReadable(local: AccountDocument, served: AccountDocument, r: RecoveryRecord, why: String) {
        val merged = AccountMerge.merge(local, served).document
        val out = AccountDocumentCodec.encode(U, merged)
        assertEquals(r to null, merged.recovery to merged.unreadableRecovery, "$why: $out")
        assertEquals(1, recoveryKeys(out), "$why: one recovery key: $out")
    }

    @Test fun aStaleReadableRecordHeldHereNeverWinsOverTheUnreadableOneServed() {
        for ((name, raw) in shapes) for (r in stale) for ((ls, ss) in listOf(2L to 3L, 1L to 9L)) {
            keepsRaw(readable(r, ls), unreadable(raw, ss), raw, "$name served at seq $ss, ${r.posture} held at seq $ls")
        }
    }

    @Test fun theUnreadableRecordHeldHereAtTheHigherSeqStaysOverAStaleReadableOneServed() {
        for ((name, raw) in shapes) for (r in stale) for ((ls, ss) in listOf(3L to 2L, 9L to 1L)) {
            keepsRaw(unreadable(raw, ls), readable(r, ss), raw, "$name held at seq $ls, ${r.posture} served at seq $ss")
        }
    }

    @Test fun onTheSameSeqTheLocalCopysRecordStays() {
        for ((name, raw) in shapes) for (r in stale) {
            keepsRaw(unreadable(raw, 3), readable(r, 3), raw, "$name held, ${r.posture} served")
            keepsReadable(readable(r, 3), unreadable(raw, 3), r, "${r.posture} held, $name served")
        }
    }

    @Test fun aReadableRecordAtTheHigherSeqWinsWhicheverSideHoldsIt() {
        for ((name, raw) in shapes) for (r in stale) {
            keepsReadable(readable(r, 3), unreadable(raw, 2), r, "${r.posture} held at seq 3, $name served at seq 2")
            keepsReadable(unreadable(raw, 2), readable(r, 3), r, "$name held at seq 2, ${r.posture} served at seq 3")
        }
    }

    @Test fun betweenTwoUnreadableRecordsOneWithNoIntegerAtTheHigherSeqCopysIsKept() {
        val all = ALL + withAt(9_000).map { (name, raw) -> "$name, at 9000" to raw }
        for ((a, ra) in all) for ((b, rb) in all) {
            if (ra == rb || (a !in noIntegerAt && b !in noIntegerAt)) continue
            keepsRaw(unreadable(ra, 2), unreadable(rb, 3), rb, "$a held at seq 2, $b served at seq 3")
            keepsRaw(unreadable(ra, 3), unreadable(rb, 2), ra, "$a held at seq 3, $b served at seq 2")
            keepsRaw(unreadable(ra, 3), unreadable(rb, 3), ra, "$a held, $b served, the same seq")
        }
    }

    @Test fun twoUnreadableRecordsThatBothHoldAnIntegerAtStillGoByTheNewestAt() {
        for ((a, newer) in withAt(9_000)) for ((b, older) in ALL.filter { (name, _) -> name !in noIntegerAt }) {
            keepsRaw(unreadable(newer, 2), unreadable(older, 3), newer, "$a at 9000 held at seq 2, $b served at seq 3")
            keepsRaw(unreadable(older, 3), unreadable(newer, 2), newer, "$b held at seq 3, $a at 9000 served at seq 2")
        }
    }

    @Test fun aChoiceMadeInSettingsOverTheServedRecordStillWinsEveryLaterMerge() {
        for ((name, raw) in shapes) for (r in stale) for (choice in listOf(RecoveryRecord("private", "none", now), RecoveryRecord("operator", HEX, now))) {
            val held = readable(r, 1)
            val served = unreadable(raw, 2)
            keepsRaw(held, served, raw, "$name: the read keeps the served record over the ${r.posture} one held")
            val chosen = AccountMerge.settingsChoiceChange(choice)(AccountMerge.merge(held, served).document).copy(seq = 3)
            for ((l, s) in listOf(chosen to served, served to chosen, chosen to held, held to chosen)) {
                keepsReadable(l, s, choice, "$name, ${choice.posture} chosen over it: local seq ${l.seq}, served seq ${s.seq}")
            }
        }
    }
}
