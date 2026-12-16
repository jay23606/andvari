package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * An entry's menu as the shared code offers it, over one form: each press acts on the entry it was drawn for, told
 * apart by the entry's id and never by where the entry stands, and only while the newest list of its screen still
 * offers that press for that entry, as every tap of the rows acts. A dialog and a context menu that Swift keeps open
 * across lists hold presses of an older list: these are those presses.
 */
class EntryMenuTapTest {
    private class Bed {
        val crashes = Crashes()
        val m = model(fake(FakeScene.FIRST_RUN), crashes)
        val form = IphoneForm(m, null, {}, {})
        val log = ArrayList<String>()

        /** A press [id] of the menu of entry [entry], drawn with the words "words-[id]": its run notes [tag], the entry and the press. */
        fun spec(entry: String, id: String, tag: String, destructive: Boolean = false, enabled: Boolean = true) =
            EntryMenusSeam.MenuSpec(id, IphoneText.Plain("words-$id"), destructive, enabled) { run ->
                log += "$tag:$entry:$id"
                run.done()
            }

        /** An entry [id] made for the row [row], whose menu holds one press per [presses], each noting [tag]. */
        fun entry(id: String, tag: String, vararg presses: String, row: String = ROW): IphoneEntry =
            EntryMenusSeam.entryWithMenu(form, row, id, IphoneText.Plain("title-$id"), presses.map { spec(id, it, tag) })

        /** A list read of [key] whose one row [ROW] holds what [entries] builds, at the read and again at a tap. */
        fun read(key: String = KEY, entries: () -> List<IphoneEntry>): IphoneRowList =
            form.list(key, false, false, false) { listOf(form.many(ROW, entries())) }

        /** The press "words-[press]" of the menu of the one entry of id [id] in [list]. */
        fun kept(list: IphoneRowList, id: String, press: String): EntryMenusSeam.MenuPress {
            val found = MenuRig.entries(list).filter { it.id == id }
            assertEquals(1, found.size, "the bed: one entry $id")
            return MenuRig.item(found.single(), "words-$press")
        }
    }

    private companion object {
        const val KEY = "menus:a"
        const val ROW = "menus.row"
    }

    /** Attack: a menu press told apart by its entry's place in the row, so that a new order moves it to another entry. */
    @Test
    fun aMenuPressActsOnItsOwnEntryWhereverThatEntryNowStands() {
        val b = Bed()
        val first = b.read { listOf(b.entry("a", "old", "x"), b.entry("b", "old", "x")) }
        val keptA = b.kept(first, "a", "x")
        val keptB = b.kept(first, "b", "x")
        b.read { listOf(b.entry("b", "new", "x"), b.entry("a", "new", "x")) }
        MenuRig.push(keptA)
        assertEquals(listOf("new:a:x"), b.log.toList(), "the kept press of a acts on a, as the newest list's press")
        MenuRig.push(keptB)
        assertEquals(listOf("new:a:x", "new:b:x"), b.log.toList(), "and the kept press of b on b")
        b.crashes.none()
    }

    /** Attack: a kept press of an entry that went acting on the entry that now stands where it stood. */
    @Test
    fun aMenuPressOfAnEntryThatWentDoesNothingWhateverStandsInItsPlace() {
        val b = Bed()
        val first = b.read { listOf(b.entry("a", "old", "x"), b.entry("b", "old", "x")) }
        val keptA = b.kept(first, "a", "x")
        b.read { listOf(b.entry("b", "new", "x")) }
        MenuRig.push(keptA)
        assertEquals(emptyList(), b.log.toList(), "a went; b stands first")
        b.read { listOf(b.entry("c", "newer", "x"), b.entry("b", "newer", "x")) }
        MenuRig.push(keptA)
        assertEquals(emptyList(), b.log.toList(), "c stands where a stood, with the same press")
        b.crashes.none()
    }

    /** Attack: an entry added above or below moving a kept press off its entry. */
    @Test
    fun anEntryAddedAboveOrBelowChangesNothingOfAKeptPress() {
        val b = Bed()
        val first = b.read { listOf(b.entry("a", "old", "x")) }
        val keptA = b.kept(first, "a", "x")
        b.read { listOf(b.entry("c", "new", "x"), b.entry("a", "new", "x"), b.entry("d", "new", "x")) }
        MenuRig.push(keptA)
        assertEquals(listOf("new:a:x"), b.log.toList())
        b.crashes.none()
    }

    /** Attack: a kept press acting as the older list's press, or after the newest list stopped offering it for that entry. */
    @Test
    fun aKeptPressActsOnlyAsTheNewestListsPressAndOnlyWhileThatListOffersItForThatEntry() {
        val b = Bed()
        val first = b.read { listOf(b.entry("a", "old", "x", "y")) }
        val keptX = b.kept(first, "a", "x")
        val keptY = b.kept(first, "a", "y")
        b.read { listOf(b.entry("a", "new", "x", "y")) }
        MenuRig.push(keptX)
        assertEquals(listOf("new:a:x"), b.log.toList(), "the newest list's press acts, never the older one's")

        b.read { listOf(b.entry("a", "newer", "x")) }
        MenuRig.push(keptY)
        assertEquals(listOf("new:a:x"), b.log.toList(), "y is no longer in a's menu")

        b.read { listOf(b.entry("a", "newest", "x"), b.entry("b", "newest", "y")) }
        MenuRig.push(keptY)
        assertEquals(listOf("new:a:x"), b.log.toList(), "y stands again, but in b's menu only")

        b.read { listOf(EntryMenusSeam.entryWithMenu(b.form, ROW, "a", IphoneText.Plain("title-a"), listOf(b.spec("a", "x", "off", enabled = false)))) }
        MenuRig.push(keptX)
        assertEquals(listOf("new:a:x"), b.log.toList(), "x is drawn off in the newest list")
        b.crashes.none()
    }

    /** Attack: a menu drawn in a row it was not made for, or two entries of one id whose menus act for each other. */
    @Test
    fun aMenuDrawnInAnotherRowOrForTwoEntriesOfOneIdNeverActs() {
        val b = Bed()
        val other = b.form.list(KEY, false, false, false) { listOf(b.form.many("menus.other", listOf(b.entry("a", "moved", "x", row = ROW)))) }
        MenuRig.push(MenuRig.item(MenuRig.entries(other).single(), "words-x"))
        assertEquals(emptyList(), b.log.toList(), "an entry made for another row")

        val twice = b.read { listOf(b.entry("a", "one", "x"), b.entry("a", "two", "x")) }
        val found = MenuRig.entries(twice)
        assertEquals(2, found.size, "the bed: two entries of one id")
        for (e in found) MenuRig.push(MenuRig.item(e, "words-x"))
        assertEquals(emptyList(), b.log.toList(), "two entries of one id: neither menu acts")
        b.crashes.none()
    }

    /** Attack: a menu press that outlives its screen (a lock, a sign-out: another screen read), or a screen left and read again. */
    @Test
    fun aMenuPressOfAScreenThatMovedOnOrWasLeftAndReadAgainDoesNothing() {
        val b = Bed()
        val first = b.read { listOf(b.entry("a", "old", "x")) }
        val kept = b.kept(first, "a", "x")
        b.read("menus:other") { listOf(b.entry("a", "other", "x")) }
        MenuRig.push(kept)
        assertEquals(emptyList(), b.log.toList(), "another screen is on show")
        b.read { listOf(b.entry("a", "again", "x")) }
        MenuRig.push(kept)
        assertEquals(emptyList(), b.log.toList(), "the first screen read again after it was left")
        b.crashes.none()
    }

    /** Attack: a menu that loses a press's words, order or mark, a press drawn off that acts, or an entry's own tap that runs a press. */
    @Test
    fun theMenuHoldsItsPressesInOrderWithTheirWordsAndMarksAndTheEntrysOwnTapRunsNone() {
        val b = Bed()
        val l = b.read {
            listOf(
                EntryMenusSeam.entryWithMenu(
                    b.form, ROW, "a", IphoneText.Plain("title-a"),
                    listOf(b.spec("a", "keep", "t"), b.spec("a", "lose", "t", destructive = true), b.spec("a", "off", "t", enabled = false)),
                ),
            )
        }
        val e = MenuRig.entries(l).single()
        val menu = MenuRig.menu(e)
        assertEquals(listOf("words-keep", "words-lose", "words-off"), menu.map { it.label.shown() }, "the presses in their order")
        assertEquals(listOf(false, true, false), menu.map { it.destructive }, "the losing one marked")
        assertEquals(listOf(true, true, false), menu.map { it.enabled }, "the one drawn off")
        e.tap.press(emptyMap())
        assertEquals(emptyList(), b.log.toList(), "the entry's own tap runs no press of its menu")
        MenuRig.push(menu[2])
        assertEquals(emptyList(), b.log.toList(), "a press drawn off never acts")
        MenuRig.push(menu[1])
        MenuRig.push(menu[0])
        assertEquals(listOf("t:a:lose", "t:a:keep"), b.log.toList(), "each press acts as itself")
        b.crashes.none()
    }

    /** Attack: a menu press built outside any list read acting. */
    @Test
    fun aMenuPressBuiltOutsideAnyListReadNeverActs() {
        val b = Bed()
        b.read { emptyList() }
        val outside = b.entry("a", "outside", "x")
        val menu = MenuRig.menu(outside)
        assertEquals(1, menu.size, "the menu holds its one press")
        MenuRig.push(menu.single())
        assertEquals(emptyList(), b.log.toList())
        b.crashes.none()
    }

    /** Control (passes today): an entry's own tap is told apart by its id, wherever the entry stands, and does nothing once it went. */
    @Test
    fun controlAnEntrysOwnTapActsByItsIdWhereverItStands() {
        val b = Bed()
        fun e(id: String, tag: String): IphoneEntry = b.form.entry(ROW, id, IphoneText.Plain("title-$id"), null, true) { run ->
            b.log += "$tag:$id"
            run.done()
        }
        val first = b.read { listOf(e("a", "old"), e("b", "old")) }
        val keptA = MenuRig.entries(first).single { it.id == "a" }.tap
        b.read { listOf(e("b", "new"), e("a", "new")) }
        keptA.press(emptyMap())
        assertEquals(listOf("new:a"), b.log.toList(), "the kept tap of a acts on a")
        b.read { listOf(e("b", "newer")) }
        keptA.press(emptyMap())
        assertEquals(listOf("new:a"), b.log.toList(), "a went")
        assertTrue(b.crashes.seen.isEmpty())
    }
}
