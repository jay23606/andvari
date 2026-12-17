package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.VaultContent

// What the sheet tests read of a list and tell a content through, kept in one place so that the tests build before the
// list carries a sheet: each answers nothing here, and the build of the sheet turns each into the call it stands for.

/** The key of the sheet [l] is drawn in; null where it is drawn in no sheet. */
internal fun sheetOf(l: IphoneRowList): String? = l.sheet

/** The base [l] carries under its sheet, drawn with every shown value hidden; null where it carries none. */
internal fun sheetBaseOf(l: IphoneRowList): IphoneRowList? = l.sheetBase

/** The open editor tells [content] that it holds work not saved yet. */
internal fun editorHoldsUnsavedWork(content: VaultContent) = content.editorUnsaved(true)
