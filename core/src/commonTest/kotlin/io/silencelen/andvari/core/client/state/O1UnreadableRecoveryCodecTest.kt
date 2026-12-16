package io.silencelen.andvari.core.client.state

import io.silencelen.andvari.core.client.pin.CardPin
import io.silencelen.andvari.core.client.pin.PinRoot
import io.silencelen.andvari.core.client.recovery.EscrowDecision
import io.silencelen.andvari.core.client.recovery.EscrowInputs
import io.silencelen.andvari.core.client.recovery.EscrowRules
import io.silencelen.andvari.core.client.recovery.RotationFacts
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.ALL
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.U
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.recoveryKeys
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.sealedCharsOf
import io.silencelen.andvari.core.client.state.O1UnreadableRecoveryShapes.text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A recovery record this build cannot read (spec 02 §9, design §4.5, §5.4): it is kept as it came through every read and
 * write of the document, it is never acted on, and the size rule never sheds it alone.
 */
class O1UnreadableRecoveryCodecTest {
    private fun decoded(t: String): AccountDocumentCodec.Decoded = assertNotNull(AccountDocumentCodec.decode(U, t), t)
    private fun again(t: String): String = AccountDocumentCodec.encode(U, decoded(t).document)

    // ---- rule 1: kept, byte for byte ----

    @Test fun everyShapeSurvivesAReadAndAWriteByteForByte() {
        for ((name, raw) in ALL) {
            val out = again(text(raw, seq = 4))
            assertTrue("\"recovery\":$raw" in out, "$name: the whole value as it came: $out")
            assertEquals(1, recoveryKeys(out), "$name: one recovery key")
        }
    }

    @Test fun everyShapeSurvivesTwoReadsAndWrites() {
        for ((name, raw) in ALL) {
            val twice = AccountDocumentCodec.encode(U, decoded(again(text(raw, seq = 4))).document)
            assertTrue("\"recovery\":$raw" in twice, "$name: $twice")
            assertEquals(1, recoveryKeys(twice), name)
        }
    }

    @Test fun theRecordIsKeptBesideEveryOtherRecordAndUnknownKey() {
        val maps = "\"contacts\":{},\"contactTombstones\":{},\"vaults\":{\"22222222-2222-4222-8222-222222222222\":{\"genesisHash\":\"${"c".repeat(64)}\",\"seq\":4,\"hash\":\"${"d".repeat(64)}\",\"parted\":1}},\"accepted\":{}"
        for ((name, raw) in ALL) {
            val out = again(text(raw, seq = 4, maps = maps, tail = ",\"zz\":{\"k\":1}"))
            assertTrue("\"recovery\":$raw" in out, "$name: $out")
            assertTrue("\"zz\":{\"k\":1}" in out, "$name: the unknown key stays too")
            assertTrue("\"parted\":1" in out, "$name: the vault record stays too")
        }
    }

    @Test fun aReadableRecordReadsAndWritesAsToday() {
        val raw = "{\"posture\":\"private\",\"fp\":\"none\",\"at\":5,\"hint\":null}"
        val d = decoded(text(raw))
        assertEquals(RecoveryRecord("private", "none", 5, mapOf("hint" to "null")), d.document.recovery)
        assertEquals(0, d.droppedRecords)
        assertTrue("\"recovery\":$raw" in AccountDocumentCodec.encode(U, d.document))
    }

    // ---- rule 2: never acted on ----

    @Test fun noShapeIsReadAsPrivateOrOperator() {
        for ((name, raw) in ALL) {
            val r = decoded(text(raw)).document.recovery
            assertTrue(r == null || r.posture !in setOf("private", "operator"), "$name: read as $r")
        }
    }

    private val a = "a".repeat(64)
    private val b = "b".repeat(64)
    private fun pin(kind: String = "private") = CardPin("0b6f3c2e-4d5a-4b7c-8d9e-0f1a2b3c4d5e", 1, a, "https://h.example", "Home", kind,
        "1c7f4d3e-5e6b-4c8d-9e0f-1a2b3c4d5e6f", "K".repeat(43), b, PinRoot.TRUST_GATE, null, a)

    @Test fun noShapeMakesTheEscrowRulesSealAskOrWarn() {
        for (follows in listOf(true, false)) {
            val rules = EscrowRules(object : RotationFacts {
                override fun follows(rotations: List<ByteArray>, instanceId: String, fromFp: String, toFp: String) = follows
                override fun chain(rotations: List<ByteArray>, instanceId: String, fromFp: String, toFp: String) = listOf(byteArrayOf(1))
            })
            for ((name, raw) in ALL) {
                val record = decoded(text(raw)).document.recovery
                // The worst case for the device: its own mirror says operator, the served key is the card's, an escrow chain exists.
                val mirror = RecoveryRecord("operator", record?.fp ?: a, record?.at ?: 5)
                val d = rules.decide(EscrowInputs(pin(), record, mirror, a, listOf(byteArrayOf(1)), b))
                assertEquals(EscrowDecision.None, d, "$name (rotations follow: $follows)")
            }
        }
    }

    // ---- rule 6: the size rule never sheds the record alone ----

    private val big = "{\"posture\":\"org\",\"fp\":\"none\",\"at\":5,\"pad\":\"${"x".repeat(2000)}\"}"

    @Test fun overTheSizeTheOtherUnknownKeysGoAndTheRecordStays() {
        val zz = ",\"zz\":\"${"y".repeat(500)}\""
        val zy = ",\"zy\":1"
        val full = text(big, seq = 4, tail = zy + zz)
        // The limit is exactly the document with the record kept and the larger unknown key shed.
        val limits = AccountLimits(sealedChars = sealedCharsOf(text(big, seq = 4, tail = zy)))
        val bounded = AccountMerge.bound(decoded(full).document, limits)
        val out = AccountDocumentCodec.encode(U, bounded.document)
        assertTrue(bounded.fits, "it fits once the other key is shed")
        assertTrue("\"recovery\":$big" in out, "the record is kept: $out")
        assertFalse("\"zz\":" in out, "the larger unknown key is shed")
    }

    @Test fun aDocumentThatFitsOnlyWithoutTheRecordIsNotWrittenAndKeepsIt() {
        val full = text(big, seq = 4)
        val limits = AccountLimits(sealedChars = sealedCharsOf(text(null, seq = 4)) + 1)
        val bounded = AccountMerge.bound(decoded(full).document, limits)
        assertFalse(bounded.fits, "never written by dropping the record (account_state_full)")
        assertTrue("\"recovery\":$big" in AccountDocumentCodec.encode(U, bounded.document), "the document read keeps the record")
        assertEquals(StoredAccountState.FULL, MergeResult(bounded.document, emptyList(), bounded.fits).notWritten)
    }
}
