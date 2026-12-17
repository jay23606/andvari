package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/**
 * A stored secret kept as it is in an item's editor carries the fixed stand-in Swift draws while its field stays empty:
 * the same eight bullets every hidden secret shows in its place, beside the kept hint a screen reader hears instead.
 */
class IphoneKeptStandInTest {
    /**
     * Attack: a kept field drawn empty with no stand-in, or with bullets of its own; a stand-in on a field that is not
     * kept; a stand-in left on a field whose stored secret was shown through the ask.
     */
    @Test
    fun aKeptFieldCarriesTheEightBulletsOfAHiddenSecret() {
        val b = SheetBed()
        for ((item, kept, plain) in listOf(
            Triple(b.login, listOf("password", "totp"), listOf("name", "username", "address")),
            Triple(b.card, listOf("cardNumber", "cardCode"), listOf("name", "cardholder", "expMonth", "expYear", "postalCode")),
        )) {
            val root = b.edit(item)
            fun input(name: String) = assertIs<IphoneRow.Input>(b.row("$root.$name"), "$item: $name")
            for (name in kept) {
                val r = input(name)
                assertNotNull(r.kept, "$item: $name is kept")
                assertEquals(IphoneItemRows.MASK, r.keptFace, "$item: $name draws the stand-in of a hidden secret")
                assertEquals(8, r.keptFace?.length, "$item: $name: eight bullets")
            }
            for (name in plain) assertNull(input(name).keptFace, "$item: $name is not kept: no stand-in")
            // Shown through the ask, the field starts with the stored secret and is kept no more.
            b.tapThroughTheAsk("$root.${kept.first()}.show")
            assertNull(input(kept.first()).kept, "$item: ${kept.first()} shown: no longer kept")
            assertNull(input(kept.first()).keptFace, "$item: ${kept.first()} shown: no stand-in")
            b.leave(root)
        }
        b.crashes.none()
    }
}
