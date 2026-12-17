package io.silencelen.andvari.core.iphone

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The row shape of a press in the top bar: a press that opens a menu of presses, choices and gaps, and the four presses the
 * bar draws as their words, each with its role and its edge; and the bar's rules: no danger press, the four words only,
 * one press drawn as words on each edge and never beside a symbol there.
 */
class IphoneBarMenuRowsTest {

    private fun ph(text: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, what).placeholder

    /** The rows [make] builds, drawn by a list read of [key] over the gallery's form: a tap is offered only so. */
    private fun listed(b: RowsBed, key: String, make: () -> List<IphoneRow>): List<IphoneRow> {
        var made: List<IphoneRow>? = null
        b.form.list(key, false, false, false) { make().also { made = it } }
        return assertNotNull(made)
    }

    private fun item(b: RowsBed, id: String, runs: MutableList<String>, enabled: Boolean = true): IphoneRow.Press =
        b.form.menuPress(id, IphoneText.Plain("Case $id"), enabled, "star") { _, run ->
            runs += id
            run.done()
        }

    private fun choice(b: RowsBed, id: String, chosen: Boolean, runs: MutableList<String>): IphoneRow.Pick =
        b.form.choice(id, IphoneText.Plain("Choice $id"), null, chosen, true) { runs += id }

    private fun menu(b: RowsBed, id: String, items: List<IphoneRow>, place: IphonePressPlace = IphonePressPlace.BAR_TRAILING): IphoneRow.Press =
        b.form.barMenu(id, IphoneText.Plain("Menu $id"), IphonePressStyle.QUIET, true, place, "plus", items)

    /** Attack: a menu press that loses its items, its place, its symbol or its words, or whose own tap runs something. */
    @Test
    fun aBarPressCarriesItsMenuInOrderAndItsOwnTapDoesNothing() {
        val b = RowsBed()
        val runs = ArrayList<String>()
        val rows = listed(b, "menu:shape") {
            listOf(menu(b, "case.menu", listOf(item(b, "case.menu.a", runs), IphoneRow.Gap("case.menu.gap"), choice(b, "case.menu.b", true, runs))))
        }
        val press = assertIs<IphoneRow.Press>(rows.single())
        assertEquals(IphonePressPlace.BAR_TRAILING, press.place)
        assertEquals("plus", press.symbol)
        assertNull(press.barRole, "a symbol press has no role")
        assertNull(press.under)
        assertEquals("Menu case.menu", assertIs<IphoneText.Plain>(press.label).text, "its words stay its label")
        assertEquals(listOf("case.menu.a", "case.menu.gap", "case.menu.b"), press.menu.map { it.id }, "the items in their order")
        val a = assertIs<IphoneRow.Press>(press.menu[0])
        assertEquals(IphonePressPlace.LIST, a.place, "an item stands in its menu, not in the bar")
        assertEquals("star", a.symbol, "an item has its symbol")
        assertTrue(a.menu.isEmpty() && a.barRole == null, "an item opens no menu of its own")
        assertTrue(assertIs<IphoneRow.Pick>(press.menu[2]).chosen, "a choice keeps its check mark")
        press.tap.press(emptyMap())
        assertTrue(runs.isEmpty(), "the menu press's own tap runs nothing")
        b.crashes.none()
    }

    /** Attack: an item of a menu that no walk sees, or whose tap does not act, or acts at another item's place. */
    @Test
    fun theItemsOfAMenuAreWalkedAndActByTheirOwnTaps() {
        val b = RowsBed()
        val runs = ArrayList<String>()
        val make = {
            listOf<IphoneRow>(
                menu(b, "case.lead", listOf(item(b, "case.lead.a", runs)), IphonePressPlace.BAR_LEADING),
                menu(b, "case.trail", listOf(item(b, "case.trail.a", runs), choice(b, "case.trail.b", false, runs))),
            )
        }
        val rows = listed(b, "menu:walk", make)
        val walked = ArrayList<String>().also { out -> IphoneForm.walk(rows) { out += it.id } }
        assertEquals(listOf("case.lead", "case.lead.a", "case.trail", "case.trail.a", "case.trail.b"), walked, "each menu's items follow their press")
        val trail = assertIs<IphoneRow.Press>(rows[1])
        assertIs<IphoneRow.Press>(trail.menu[0]).tap.press(emptyMap())
        assertIs<IphoneRow.Pick>(trail.menu[1]).tap.press(emptyMap())
        assertIs<IphoneRow.Press>(assertIs<IphoneRow.Press>(rows[0]).menu[0]).tap.press(emptyMap())
        assertEquals(listOf("case.trail.a", "case.trail.b", "case.lead.a"), runs, "each item acts once, as itself")
        b.crashes.none()
    }

    /** Attack: an item that is not enabled acting all the same from its menu. */
    @Test
    fun anItemThatIsNotEnabledRunsNothing() {
        val b = RowsBed()
        val runs = ArrayList<String>()
        val rows = listed(b, "menu:off") { listOf(menu(b, "case.off", listOf(item(b, "case.off.a", runs, enabled = false)))) }
        val a = assertIs<IphoneRow.Press>(assertIs<IphoneRow.Press>(rows.single()).menu.single())
        assertFalse(a.enabled)
        a.tap.press(emptyMap())
        assertTrue(runs.isEmpty(), "an item that is not enabled runs nothing")
        b.crashes.none()
    }

    /** Attack: a menu built with nothing in it, in the rows, without a symbol, as a danger, or with an item it cannot draw. */
    @Test
    fun theMenuBuilderRefusesWhatABarMenuCannotDraw() {
        val b = RowsBed()
        val runs = ArrayList<String>()
        val ok = item(b, "case.ok", runs)
        val label = IphoneText.Plain("Case")
        fun refused(what: String, message: String, make: () -> Unit) {
            val e = assertFailsWith<IllegalArgumentException>(what) { make() }
            assertEquals(message, e.message, what)
        }
        refused("in the rows", "a press for the bar stands in the bar") {
            b.form.barMenu("case.m", label, IphonePressStyle.QUIET, true, IphonePressPlace.LIST, "plus", listOf(ok))
        }
        refused("no symbol", "a press in the bar has a symbol") {
            b.form.barMenu("case.m", label, IphonePressStyle.QUIET, true, IphonePressPlace.BAR_TRAILING, "", listOf(ok))
        }
        refused("danger", "no danger press in the bar") {
            b.form.barMenu("case.m", label, IphonePressStyle.DANGER, true, IphonePressPlace.BAR_TRAILING, "plus", listOf(ok))
        }
        refused("empty", "a menu has items") { menu(b, "case.m", emptyList()) }
        val gap = IphoneRow.Gap("case.gap")
        refused("gap first", "a menu's gap stands between two items") { menu(b, "case.m", listOf(gap, ok)) }
        refused("gap last", "a menu's gap stands between two items") { menu(b, "case.m", listOf(ok, gap)) }
        refused("two gaps", "a menu's gap stands between two items") { menu(b, "case.m", listOf(ok, gap, IphoneRow.Gap("case.gap2"), ok)) }
        refused("an on/off", "a menu's choice is one of several") {
            menu(b, "case.m", listOf(b.form.onOff("case.onoff", label, true, true) {}))
        }
        refused("a line", "a menu holds presses, choices and gaps") {
            menu(b, "case.m", listOf(IphoneRow.Line("case.line", label, IphoneLineLook.PLAIN)))
        }
        refused("a press with no symbol", "a menu's press has a symbol") {
            menu(b, "case.m", listOf(b.form.press("case.p", label, null, IphonePressStyle.QUIET, true, false, emptyList()) { _, run -> run.done() }))
        }
        refused("a bar press as an item", "a menu's press stands in its menu") {
            menu(b, "case.m", listOf(b.form.barPress("case.bar", label, IphonePressStyle.QUIET, true, IphonePressPlace.BAR_LEADING, "star") { _, run -> run.done() }))
        }
        refused("a danger item", "no danger press in the bar") {
            val danger = IphoneRow.Press(
                "case.d", label, null, IphonePressStyle.DANGER, true, false, emptyList(), emptyList(),
                returnsFile = false, givesClip = false, printsPage = false, asksFile = false, opensAddress = false,
                tap = ok.tap, symbol = "trash",
            )
            menu(b, "case.m", listOf(danger))
        }
        refused("a menu's press with no symbol", "a menu's press has a symbol") {
            b.form.menuPress("case.e", label, true, "") { _, run -> run.done() }
        }
        b.crashes.none()
    }

    /** Attack: a press drawn as words with other words, at the wrong edge or role, a symbol, a danger, or a line under it. */
    @Test
    fun theFourWordsPressesHaveTheirWordsEdgesAndRoles() {
        val b = RowsBed()
        val expected = mapOf(
            IphoneBarWord.CANCEL to Triple(IphonePlaceholder.ITEM_CANCEL, IphonePressPlace.BAR_LEADING, IphoneBarRole.CANCEL),
            IphoneBarWord.SAVE to Triple(IphonePlaceholder.ITEM_SAVE, IphonePressPlace.BAR_TRAILING, IphoneBarRole.CONFIRM),
            IphoneBarWord.DONE to Triple(IphonePlaceholder.DONE, IphonePressPlace.BAR_TRAILING, IphoneBarRole.CONFIRM),
            IphoneBarWord.EDIT to Triple(IphonePlaceholder.ITEM_EDIT_BUTTON, IphonePressPlace.BAR_TRAILING, IphoneBarRole.PRIMARY),
        )
        assertEquals(expected.keys, IphoneBarWord.entries.toSet(), "exactly four presses are drawn as words")
        val words = mapOf(IphoneBarWord.CANCEL to "Cancel", IphoneBarWord.SAVE to "Save", IphoneBarWord.DONE to "Done", IphoneBarWord.EDIT to "Edit")
        for ((word, want) in expected) {
            val p = b.form.barWords("case.${word.name}", word, true, false, emptyList(), emptyList()) { _, run -> run.done() }
            assertEquals(want.first, ph(p.label, word.name), word.name)
            assertEquals(words.getValue(word), p.label.shown(), "${word.name}: its existing words")
            assertEquals(want.second, p.place, word.name)
            assertEquals(want.third, p.barRole, word.name)
            assertNull(p.symbol, "${word.name}: drawn as its words, no symbol")
            assertNull(p.under, word.name)
            assertTrue(p.menu.isEmpty(), word.name)
            assertTrue(p.style != IphonePressStyle.DANGER, "${word.name}: never a danger")
        }
        assertEquals(IphonePressStyle.MAIN, IphoneBarWord.SAVE.style, "Save confirms")
        assertEquals(IphonePressStyle.MAIN, IphoneBarWord.DONE.style, "Done confirms")
        assertEquals(IphonePressStyle.SECOND, IphoneBarWord.EDIT.style, "Edit in the regular weight")
        assertEquals(IphonePressStyle.QUIET, IphoneBarWord.CANCEL.style, "Cancel")
        b.crashes.none()
    }

    /** Attack: a words press that runs while a field it sends is empty, while busy, or that hands on more than it sends. */
    @Test
    fun aWordsPressSendsItsInputsAndRunsNothingWhileBusy() {
        val b = RowsBed()
        val got = ArrayList<Map<String, String>>()
        val make = {
            listOf<IphoneRow>(
                b.form.input("case.name", IphoneText.Plain("Name"), IphoneInputKind.NAME, false, false, false, false, null),
                b.form.input("case.note", IphoneText.Plain("Note"), IphoneInputKind.PLAIN, false, false, false, false, null),
                b.form.barWords("case.save", IphoneBarWord.SAVE, true, false, listOf("case.name"), listOf("case.note")) { typed, run ->
                    got += typed
                    run.done()
                },
            )
        }
        val save = assertIs<IphoneRow.Press>(listed(b, "words:save", make).last())
        assertEquals(listOf("case.name"), save.sends)
        assertEquals(listOf("case.note"), save.mayBeEmpty)
        save.tap.press(mapOf("case.name" to "", "case.note" to ""))
        assertTrue(got.isEmpty(), "a field it sends is empty: nothing runs")
        save.tap.press(mapOf("case.name" to "Ada", "case.note" to "", "case.other" to "x"))
        assertEquals(listOf(mapOf("case.name" to "Ada", "case.note" to "")), got, "the texts it sends and may send empty, no other")

        val busy = b.form.barWords("case.busy", IphoneBarWord.SAVE, true, true, emptyList(), emptyList()) { _, run -> run.done() }
        assertTrue(busy.busy, "busy as asked")
        val off = assertIs<IphoneRow.Press>(listed(b, "words:off") {
            listOf(b.form.barWords("case.cancel", IphoneBarWord.CANCEL, false, false, emptyList(), emptyList()) { _, _ -> got += emptyMap<String, String>() })
        }.single())
        off.tap.press(emptyMap())
        assertEquals(1, got.size, "a Cancel that is off runs nothing")
        b.crashes.none()
    }

    /** Attack: a danger press built for the bar. */
    @Test
    fun theBarRefusesADangerPress() {
        val b = RowsBed()
        for (place in listOf(IphonePressPlace.BAR_LEADING, IphonePressPlace.BAR_TRAILING)) {
            val e = assertFailsWith<IllegalArgumentException>(place.name) {
                b.form.barPress("case.danger", IphoneText.Plain("Delete"), IphonePressStyle.DANGER, true, place, "trash") { _, run -> run.done() }
            }
            assertEquals("no danger press in the bar", e.message, place.name)
        }
        b.crashes.none()
    }

    /** Attack: two words presses on one edge, or a words press beside a symbol press there, drawn all the same. */
    @Test
    fun eachEdgeHoldsOneWordsPressAndNeverBesideASymbol() {
        val b = RowsBed()
        fun words(word: IphoneBarWord, id: String = "case.${word.name}") = b.form.barWords(id, word, true, false, emptyList(), emptyList()) { _, run -> run.done() }
        fun symbol(place: IphonePressPlace) = b.form.barPress("case.sym.${place.name}", IphoneText.Plain("Case"), IphonePressStyle.QUIET, true, place, "star") { _, run -> run.done() }

        // One words press on each edge is drawn.
        val both = listed(b, "edges:both") { listOf(words(IphoneBarWord.CANCEL), words(IphoneBarWord.SAVE)) }
        assertEquals(2, both.size)
        // A words press on one edge and symbols on the other is drawn.
        val apart = listed(b, "edges:apart") { listOf(symbol(IphonePressPlace.BAR_LEADING), words(IphoneBarWord.EDIT)) }
        assertEquals(2, apart.size)

        fun refused(what: String, message: String, make: () -> List<IphoneRow>) {
            val e = assertFailsWith<IllegalStateException>(what) { b.form.list("edges:$what", false, false, false, make) }
            assertEquals(message, e.message, what)
        }
        refused("twoTrailing", "one press drawn as words on each edge of the bar") { listOf(words(IphoneBarWord.SAVE), words(IphoneBarWord.EDIT)) }
        refused("twoLeading", "one press drawn as words on each edge of the bar") { listOf(words(IphoneBarWord.CANCEL), words(IphoneBarWord.CANCEL, "case.cancel2")) }
        refused("besideTrailing", "a press drawn as words stands alone on its edge of the bar") { listOf(symbol(IphonePressPlace.BAR_TRAILING), words(IphoneBarWord.DONE)) }
        refused("besideLeading", "a press drawn as words stands alone on its edge of the bar") { listOf(words(IphoneBarWord.CANCEL), symbol(IphonePressPlace.BAR_LEADING)) }
        b.crashes.none()
    }
}
