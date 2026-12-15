package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.HybridSeal
import io.silencelen.andvari.core.trust.SignedFrame
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * The server keeps its own values for the escrow's sealed form (spec 01 §6.7, §6.8): the hybrid seal's id byte and the
 * sizes of the seals of the shortest and the longest frame ([Caps]). It checks that shape only and never opens the blob,
 * so its main code names no seal of the shared code. This test reads the shared seal and the shared frame and pins each
 * of the server's values to them, so the two cannot drift apart.
 */
class EscrowSealedFormCapsTest {
    @Test
    fun theIdByteIsTheHybridSeals_andNotTheOldOne() {
        assertEquals(HybridSeal.ID, Caps.ESCROW_HYBRID_SEAL_ID.toInt() and 0xFF)
        assertEquals(0x02, Caps.ESCROW_HYBRID_SEAL_ID.toInt() and 0xFF, "spec 01 §6.7")
        assertNotEquals(Caps.ESCROW_OLD_SEAL_ID, Caps.ESCROW_HYBRID_SEAL_ID)
    }

    @Test
    fun theSizesAreTheHybridSealsOfTheShortestAndTheLongestFrame() {
        val shortestFrame = SignedFrame.STATEMENT_OFFSET + SignedFrame.MIN_STATEMENT_BYTES
        assertEquals(103, shortestFrame)
        assertEquals(1_125, SignedFrame.MAX_FRAME_BYTES)
        assertEquals(HybridSeal.MIN_BLOB_BYTES + shortestFrame, Caps.ESCROW_SEALED_MIN_BYTES)
        assertEquals(HybridSeal.OVERHEAD + SignedFrame.MAX_FRAME_BYTES, Caps.ESCROW_SEALED_MAX_BYTES)
        // The bounds as spec 03 §3.1 and §3.2 state them.
        assertEquals(1_240, Caps.ESCROW_SEALED_MIN_BYTES)
        assertEquals(2_262, Caps.ESCROW_SEALED_MAX_BYTES)
    }
}
