package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The operator console's row for a request made before the hybrid answer (no ML-KEM request key, spec 03 §18.6): it shows
 * the earlier-request row and its stop in the approved words, byte for byte, and offers NO fulfil control, no value to copy
 * and no outgoing-key line. Read from the screen's source, as this module's console tests read it (no UI runner here).
 */
class EarlierRequestRowTest {
    private val screens = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/OperatorScreens.kt").readText()

    private fun body(of: String): String {
        val start = screens.indexOf("private fun $of(")
        assertTrue(start >= 0, "$of is on the screen")
        return screens.substring(start).substringBefore("\n}\n")
    }

    @Test
    fun theWordsAreTheApprovedOnes() {
        assertEquals("Made with an earlier version of andvari: can't be answered", OperatorDesignWords.EARLIER_REQUEST_ROW)
        assertEquals(
            "This request was made with an earlier version of andvari and can't be answered. If the person kept operator recovery " +
                "after the move, they can make a new request; otherwise only their recovery kit can get them back in.",
            OperatorDesignWords.EARLIER_REQUEST_STOP,
        )
    }

    @Test
    fun aRequestWithoutRKemShowsTheRowAndItsStopAndNoFulfilControl() {
        val rows = body("RequestRows")
        // The branch comes first in the loop and ends the row there: nothing after it is drawn for that request.
        val branch = Regex("""if \(!c\.answerable\(r\)\) \{\s*EarlierRequestRow\(r\)\s*continue\s*\}""").find(rows)
        assertTrue(branch != null, "a row without a good rKem is drawn by EarlierRequestRow and the loop goes on to the next request")
        val loop = rows.indexOf("for (r in c.recoveryRequests)")
        assertTrue(loop in 0 until branch!!.range.first, "the branch is inside the loop over the requests")
        for (later in listOf("FulfilControl(", "CopyableValue(", "requestValues(", "outgoingKeyLine(")) {
            val at = rows.indexOf(later)
            assertTrue(at > branch.range.last, "$later only after the branch, so never for a row without rKem")
        }

        val earlier = body("EarlierRequestRow")
        assertTrue(earlier.contains("OperatorDesignWords.EARLIER_REQUEST_ROW"), "the row")
        assertTrue(earlier.contains("OperatorDesignWords.EARLIER_REQUEST_STOP"), "its stop")
        assertTrue(earlier.indexOf("EARLIER_REQUEST_ROW") < earlier.indexOf("EARLIER_REQUEST_STOP"), "the row, then its stop")
        for (none in listOf("FulfilControl", "CopyableValue", "requestValues", "outgoingKeyLine", "OP_FULFIL", "requestState", "rPub")) {
            assertFalse(earlier.contains(none), "no $none on the earlier-request row")
        }
        // The screen draws the earlier-request row nowhere else.
        assertEquals(1, Regex("""EarlierRequestRow\(r\)""").findAll(screens).count())
    }

    @Test
    fun aRequestWithoutRKemOffersNoValueToCopy() {
        val r = io.silencelen.andvari.core.model.wire.AdminRecoveryRequest(
            "req-1", "user-1", "bo@example.com", "a".repeat(32), "k".repeat(43), "cli", 1L, 2L, 3L, rKem = null,
        )
        assertEquals(listOf("request" to "req-1"), requestValues(r), "no request key: there is none to copy")
    }

    /**
     * A row whose rKem fails the check andvari-cli runs (1,184 bytes of canonical base64url that pass the FIPS 203 input
     * check) is not answerable either: the earlier-request row, no value to copy. A good one offers its key.
     */
    @Test
    fun aRequestWithABadRKemIsNotAnswerableAndOffersNoValueToCopy() {
        val good = io.silencelen.andvari.core.model.wire.AdminRecoveryRequest(
            "req-1", "user-1", "bo@example.com", "a".repeat(32), "k".repeat(43), "cli", 1L, 2L, 3L,
            rKem = io.silencelen.andvari.core.crypto.Bytes.toB64(ByteArray(1184)),
        )
        val pick = io.silencelen.andvari.core.app.OperatorConsole.Companion
        assertTrue(pick.requestAnswerable(good), "the bed: all-zero coefficients pass the check")
        assertEquals(listOf("request" to "req-1", "request key" to "${good.rPub}.${good.rKem}"), requestValues(good))
        val badKems = listOf(
            io.silencelen.andvari.core.crypto.Bytes.toB64(ByteArray(1184) { 0xff.toByte() }), // a coefficient of q or more
            io.silencelen.andvari.core.crypto.Bytes.toB64(ByteArray(1183)), // one byte short
            io.silencelen.andvari.core.crypto.Bytes.toB64(ByteArray(1184)) + "A", // not canonical
            "m".repeat(1579), // the right length, its last character not canonical
        )
        for (kem in badKems) {
            val bad = good.copy(rKem = kem)
            assertFalse(pick.requestAnswerable(bad), kem.takeLast(8))
            assertEquals(listOf("request" to "req-1"), requestValues(bad), "a key that fails its check is never offered to copy")
        }
    }
}
