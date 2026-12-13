package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** How the iPhone's tests read a watched flow's text: an object's default text loses its random number, nothing else. */
class IphoneShownTextTest {
    /** A value whose text is exactly [text], as an object's default text would be. */
    private class Shows(private val text: String) {
        override fun toString() = text
    }

    @Test
    fun anObjectsRandomNumberIsNotRead() {
        val shown = shownText(Shows("x.y.AppSnapshot@4242beef"))
        assertFalse(shown.contains("4242"), "the random number is gone: $shown")
        assertEquals("x.y.AppSnapshot@", shown)
    }

    @Test
    fun digitsShownOnACardStay() {
        val shown = shownText(Shows("card \u2022\u20224242"))
        assertTrue(shown.contains("4242"), "the card's digits are still read: $shown")
    }

    @Test
    fun anEmailAddressIsUnchanged() {
        assertEquals("rowan@bank.example", shownText(Shows("rowan@bank.example")))
    }

    @Test
    fun aNestedValueKeepsItsOwnDigitsAndLosesTheRandomNumber() {
        val shown = shownText(Shows("Foo(a=x.y.Bar@1a4242ff, b=4242)"))
        assertEquals("Foo(a=x.y.Bar@, b=4242)", shown)
        assertTrue(shown.contains("4242"), "the value's own digits are still read: $shown")
    }
}
