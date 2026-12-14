package io.silencelen.andvari.cli

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The two-step code `upgrade-sign-in` reads is taken as text once, and the typed characters are wiped right after. */
class TypedCodeWipeTest {
    @Test
    fun theTypedCodeIsReadOnce_andItsCharactersAreWiped() {
        val typed = "123456".toCharArray()
        assertEquals("123456", typedCodeOnce(typed))
        assertTrue(typed.all { it == '\u0000' }, "the typed characters are wiped")
    }
}
