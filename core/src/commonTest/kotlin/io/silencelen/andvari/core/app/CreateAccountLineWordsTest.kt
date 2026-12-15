package io.silencelen.andvari.core.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/**
 * The public server's line under "Create an account": it says where the service is offered and
 * claims no check of a country, which the server does not make.
 */
class CreateAccountLineWordsTest {
    @Test
    fun theLineSaysOfferedInTheUsByteForByte() {
        assertEquals("Free · best effort · offered in the US · 13+", CopyKey.FIRST_CREATE_ACCOUNT_LINE.english)
        assertFalse(CopyKey.FIRST_CREATE_ACCOUNT_LINE.english.contains("US only"))
    }
}
