package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Core holds the recovery screen's words ([CopyKey]); the apps show a key's [CopyKey.english] as it is. The words for
 * the not-confirmed state are the approved ones, byte for byte, ASCII: the line itself (every app), and the second
 * sentence Android and desktop add. The iPhone's short form and its own second sentence are checked on a device.
 */
class A359NotConfirmedWordsTest {
    @Test fun theNotConfirmedLineIsTheApprovedOneByteForByte() {
        val key = assertNotNull(CopyKey.entries.singleOrNull { it.english == LINE }, "one key holds the approved line")
        assertFalse(key.awaitingOwner, "worded, not awaiting")
        assertTrue(LINE.all { it.code in 0x20..0x7E }, "ASCII")
    }

    @Test fun theSecondSentenceForAndroidAndDesktopIsTheApprovedOneByteForByte() {
        // Held alone, or with the line before it in one key (the apps' tests pin the text shown either way).
        val key = assertNotNull(CopyKey.entries.singleOrNull { it.english == CHOOSE_ONLY_ME || it.english == "$LINE $CHOOSE_ONLY_ME" }, "one key holds the second sentence")
        assertFalse(key.awaitingOwner, "worded, not awaiting")
    }

    /** Control: "Only me" keeps its words; the new line does not replace them. */
    @Test fun controlOnlyMeKeepsItsWords() {
        assertEquals("Only me", CopyKey.RECOVERY_ONLY_ME.english)
    }

    companion object {
        const val LINE = "andvari can't confirm this yet: the server may still hold a recovery copy of your account, which would let whoever runs it help you get back in."
        const val CHOOSE_ONLY_ME = "To make sure no copy is kept, choose Only me."
    }
}
