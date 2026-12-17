package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The gallery's presses that stand in the top bar, on its page of presses: one at each edge that says it was pressed,
 * and one at the trailing edge that is not enabled. No other row of the gallery stands in the bar or has a symbol.
 */
class IphoneGalleryBarPressTest {
    private val pressesPage = 2
    private val asksPage = 4
    private val bar = listOf(LEADING, TRAILING, DISABLED)

    private companion object {
        const val LEADING = "presses.bar.leading"
        const val TRAILING = "presses.bar.trailing"
        const val DISABLED = "presses.bar.disabled"

        /** The bar's presses drawn as their words: id to its page, edge, role and what its tap says. */
        val BAR_WORDS = mapOf(
            "barItem.bar.edit" to listOf(6, IphonePressPlace.BAR_TRAILING, IphoneBarRole.PRIMARY, "bar edit"),
            "barEditor.bar.cancel" to listOf(7, IphonePressPlace.BAR_LEADING, IphoneBarRole.CANCEL, "bar cancel"),
            "barEditor.bar.save" to listOf(7, IphonePressPlace.BAR_TRAILING, IphoneBarRole.CONFIRM, "bar save"),
        )
    }

    private fun page(b: RowsBed): IphoneRowList = b.screens.gallery(pressesPage)

    private fun said(b: RowsBed): IphoneRow.Line? = b.all(page(b)).filterIsInstance<IphoneRow.Line>().singleOrNull { it.id == "presses.said" }

    private fun saidParts(b: RowsBed): List<String> = (assertNotNull(said(b), "the page's said line").text as IphoneText.Plain).text.split(IphoneGallery.PARTS)

    /** Attack: a bar row missing, moved, inside another row, at the wrong edge, with a wrong symbol or enabled state. */
    @Test
    fun thePressesPageHoldsTheThreeBarPressesDirectlyAfterTheBusyPress() {
        val b = RowsBed()
        val l = page(b)
        val ids = b.all(l).map { it.id }
        val at = ids.indexOf("presses.busy")
        assertTrue(at >= 0, "the bed: the busy press: $ids")
        assertEquals(bar, ids.subList(at + 1, at + 4), "directly after the busy press: $ids")
        for (id in bar) assertEquals(1, ids.count { it == id }, "$id once: $ids")
        val top = l.rows.map { it.id }
        assertTrue(top.containsAll(bar), "each stands at the top level of the page: $top")

        val leading = b.row<IphoneRow.Press>(l, LEADING)
        assertEquals(IphonePressPlace.BAR_LEADING, leading.place)
        assertEquals("star", leading.symbol)
        assertTrue(leading.enabled)
        assertFalse(leading.busy)
        assertNull(leading.under)

        val trailing = b.row<IphoneRow.Press>(l, TRAILING)
        assertEquals(IphonePressPlace.BAR_TRAILING, trailing.place)
        assertEquals("bell", trailing.symbol)
        assertTrue(trailing.enabled)
        assertFalse(trailing.busy)
        assertNull(trailing.under)

        val disabled = b.row<IphoneRow.Press>(l, DISABLED)
        assertEquals(IphonePressPlace.BAR_TRAILING, disabled.place)
        assertEquals("moon", disabled.symbol)
        assertFalse(disabled.enabled)
        assertNull(disabled.under)

        val places = b.pages().flatMap { b.all(it) }.filterIsInstance<IphoneRow.Press>().map { it.place }.toSet()
        assertTrue(places.containsAll(IphonePressPlace.entries), "every place is held by a gallery row: $places")
        b.crashes.none()
    }

    /** Attack: a tap on an enabled bar press that says nothing, or a tap on the one that is not enabled that runs. */
    @Test
    fun aTapOnAnEnabledBarPressIsSaidAndOnTheOneNotEnabledNothing() {
        val b = RowsBed()
        b.row<IphoneRow.Press>(page(b), DISABLED).tap.press(emptyMap())
        assertNull(said(b), "the press that is not enabled says nothing")
        assertFalse(b.form.running(DISABLED), "and starts no run")

        b.row<IphoneRow.Press>(page(b), LEADING).tap.press(emptyMap())
        assertEquals(listOf("pressed", "bar leading"), saidParts(b))
        assertFalse(b.form.running(LEADING), "its run ended")

        b.row<IphoneRow.Press>(page(b), TRAILING).tap.press(emptyMap())
        assertEquals(listOf("pressed", "bar trailing"), saidParts(b))
        assertFalse(b.form.running(TRAILING), "its run ended")

        b.row<IphoneRow.Press>(page(b), DISABLED).tap.press(emptyMap())
        assertEquals(listOf("pressed", "bar trailing"), saidParts(b), "the press that is not enabled changed nothing")
        b.crashes.none()
    }

    /** Attack: another row of the gallery, a press inside a notice or a question among them, put in the bar or given a symbol. */
    @Test
    fun noOtherGalleryRowStandsInTheBarOrHasASymbol() {
        val b = RowsBed()
        b.row<IphoneRow.Press>(b.screens.gallery(asksPage), "asks.over.open").tap.press(emptyMap())
        val over = b.all(b.screens.gallery(asksPage))
        assertTrue(over.any { it is IphoneRow.Ask && it.over }, "the bed: the question over the screen is open")
        val rows = over + b.pages().flatMap { b.all(it) }
        // The bar's presses drawn as their words stand in the bar too, on pages of their own after the long list, so that
        // the gallery holds every role of the bar (IphoneRowsEveryKindTest); they are held by the test below.
        val others = rows.filterIsInstance<IphoneRow.Press>().filter { it.id !in bar && it.id !in BAR_WORDS.keys }
        assertTrue(others.size > 20, "the bed: the gallery's other presses: ${others.size}")
        assertTrue(others.any { p -> rows.any { it is IphoneRow.Notice && (it.dismiss === p || it.action === p) } }, "the bed: a notice's press is checked")
        assertTrue(others.any { p -> rows.any { it is IphoneRow.Ask && (it.yes === p || it.no === p) } }, "the bed: a question's press is checked")
        for (p in others) {
            assertEquals(IphonePressPlace.LIST, p.place, "${p.id} stands in the rows")
            assertNull(p.symbol, "${p.id} has no symbol")
            assertNull(p.barRole, "${p.id} is not drawn as the bar's words")
        }
        b.crashes.none()
    }

    /**
     * Attack: a bar press drawn as its words missing, on another page or edge, with another role, a symbol or the app's own
     * word, or a tap that says nothing.
     */
    @Test
    fun theLastTwoPagesHoldTheBarsPressesDrawnAsTheirWordsOneOfEachRole() {
        val b = RowsBed()
        assertEquals(10, IphoneGallery.PAGES)
        val roles = HashSet<IphoneBarRole>()
        for ((id, want) in BAR_WORDS) {
            val pageAt = want[0] as Int
            val place = want[1] as IphonePressPlace
            val role = want[2] as IphoneBarRole
            val says = want[3] as String
            val l = b.screens.gallery(pageAt)
            assertTrue(l.rows.any { it.id == id }, "$id at the top level of page $pageAt")
            val p = b.row<IphoneRow.Press>(l, id)
            assertEquals(place, p.place, id)
            assertEquals<IphoneBarRole?>(role, p.barRole, id)
            assertNull(p.symbol, id)
            assertNull(p.under, id)
            assertTrue(p.enabled, id)
            assertTrue(p.label is IphoneText.Plain, "$id: the gallery's plain words")
            roles += role
            p.tap.press(emptyMap())
            val said = b.all(b.screens.gallery(pageAt)).filterIsInstance<IphoneRow.Line>().single { it.id.endsWith(".said") }
            assertEquals(listOf("pressed", says), (said.text as IphoneText.Plain).text.split(IphoneGallery.PARTS), id)
        }
        assertEquals(IphoneBarRole.entries.toSet(), roles, "every role of the bar")
        b.crashes.none()
    }
}
