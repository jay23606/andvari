package io.silencelen.andvari.core.iphone

/**
 * Every row of [rows] as [IphoneForm.walk] gives them, each press of an entry's menu right after the row of entries that
 * holds it, entry by entry in the order drawn (the walk itself gives them): for the tests that read a page's presses by
 * id, wherever Swift draws them.
 */
internal fun walkWithMenus(rows: List<IphoneRow>, each: (IphoneRow) -> Unit) {
    IphoneForm.walk(rows, each)
}

/** The rows of [list] with the presses of its entries' menus, as [walkWithMenus] gives them. */
internal fun rowsWithMenus(list: IphoneRowList): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> walkWithMenus(list.rows) { out += it } }
