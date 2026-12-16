package io.silencelen.andvari.core.iphone

import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What the tests of entry menus read of a list, an entry, its menu and an alert, and how they press as Swift would. It
 * holds no rule of the product's: every press goes through the product's own tap.
 */
internal object MenuRig {
    /** Every row of [list], those inside a question, a notice and a field too (an entry's menu is not a row). */
    fun rows(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }

    /** Every entry of every row of entries of [list], in the order drawn. */
    fun entries(list: IphoneRowList): List<IphoneEntry> = rows(list).filterIsInstance<IphoneRow.Many>().flatMap { it.entries }

    private fun titles(list: IphoneRowList): List<String> = entries(list).map { it.title.shown() }

    /** The one entry of [list] whose title holds [label]; fails where none or several do. */
    fun entry(list: IphoneRowList, label: String): IphoneEntry {
        val found = entries(list).filter { it.title.shown().contains(label) }
        assertEquals(1, found.size, "one entry says '$label': ${titles(list)}")
        return found.single()
    }

    /** As [entry], or null where no entry's title holds [label]; fails where several do. */
    fun entryOrNull(list: IphoneRowList, label: String): IphoneEntry? {
        val found = entries(list).filter { it.title.shown().contains(label) }
        assertTrue(found.size <= 1, "at most one entry says '$label': ${titles(list)}")
        return found.singleOrNull()
    }

    fun menu(entry: IphoneEntry): List<EntryMenusSeam.MenuPress> = EntryMenusSeam.menu(entry)

    /** The one press of [entry]'s menu whose words are [words]; fails where none or several are. */
    fun item(entry: IphoneEntry, words: String): EntryMenusSeam.MenuPress {
        val found = menu(entry).filter { it.label.shown() == words }
        assertEquals(1, found.size, "one press '$words' in the menu of '${entry.title.shown()}': ${menu(entry)}")
        return found.single()
    }

    /** Fails unless the title of [entry]'s dialog says [label]. */
    fun dialogNames(entry: IphoneEntry, label: String) {
        val title = EntryMenusSeam.dialogTitle(entry)
        assertTrue(title != null && title.shown().contains(label), "the dialog of '${entry.title.shown()}' is titled with '$label': ${title?.shown()}")
    }

    /** The words of the presses of [entry]'s menu that are drawn enabled. */
    fun enabledWords(entry: IphoneEntry): Set<String> = menu(entry).filter { it.enabled }.map { it.label.shown() }.toSet()

    /** The words of every press of [entry]'s menu, enabled or not. */
    fun drawnWords(entry: IphoneEntry): Set<String> = menu(entry).map { it.label.shown() }.toSet()

    /** Every question of [list] drawn as the system's alert. */
    fun alerts(list: IphoneRowList): List<IphoneRow.Ask> = rows(list).filterIsInstance<IphoneRow.Ask>().filter { EntryMenusSeam.isAlert(it) }

    /** The one alert of [list]; fails where none or several stand, naming every question of the list and how it is drawn. */
    fun alert(list: IphoneRowList): IphoneRow.Ask {
        val found = alerts(list)
        val asks = rows(list).filterIsInstance<IphoneRow.Ask>().map { it.id + " over=" + it.over + " sheet=" + it.sheet }
        assertEquals(1, found.size, "one alert stands: $asks")
        return found.single()
    }

    /** [ask]'s question or one of its lines says [label]. */
    fun names(ask: IphoneRow.Ask, label: String): Boolean =
        (listOf(ask.question) + ask.body.filterIsInstance<IphoneRow.Line>().map { it.text }).any { it.shown().contains(label) }

    /** The texts Swift hands a press: [text] in every input the press sends or may send. */
    fun typed(sends: List<String>, mayBeEmpty: List<String>, text: String): Map<String, String> = (sends + mayBeEmpty).associateWith { text }

    /** A press of a menu, as the dialog and the context menu both make it, with [text] typed where the press reads one. */
    fun push(p: EntryMenusSeam.MenuPress, text: String = "") = p.tap.press(typed(p.sends, p.mayBeEmpty, text))

    /** A press of a row (an alert's yes or no), with [text] typed where the press reads one. */
    fun pushRow(p: IphoneRow.Press, text: String = "") = p.tap.press(typed(p.sends, p.mayBeEmpty, text))
}
