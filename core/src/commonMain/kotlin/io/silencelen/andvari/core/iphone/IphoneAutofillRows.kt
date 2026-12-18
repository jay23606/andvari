package io.silencelen.andvari.core.iphone

/**
 * Settings' card AutoFill, in Android's order after the vault backup and before quick unlock: its title; one line with
 * whether andvari is the phone's AutoFill provider as the phone last said it ([IphoneTrustModel.autofillProvider]): on,
 * off, or a mark while the phone said nothing yet; and, only where it is off, one quiet row led by the symbol
 * [SYMBOL_OPEN] that asks the phone to open its own AutoFill settings ([IphoneActions.openAutofillSettings]). The press
 * asks the engine nothing: the phone makes the call when it takes the ask from the model
 * ([IphoneTrustModel.takeAutofillSettingsAsk]). It opens the phone's own settings, not a page of the app, so the row
 * acts where it stands. It is enabled while neither the engine nor the content is busy.
 */
internal object IphoneAutofillRows {
    const val ROOT = "vault.settings.autofill"
    const val TITLE = "$ROOT.title"
    const val LINE = "$ROOT.line"
    const val OPEN = "$ROOT.open"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "key"

    /** The card for the fact [model] holds, its press enabled only while neither the engine ([appBusy]) nor the content is busy. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, appBusy: Boolean, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> =
        card(form, model.autofillProvider.value, appBusy, contentBusy, actions)

    fun card(form: IphoneForm, on: Boolean?, appBusy: Boolean, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.AUTOFILL_TITLE), true, false)
        val state = when (on) {
            true -> IphonePlaceholder.AUTOFILL_ON
            false -> IphonePlaceholder.AUTOFILL_OFF
            null -> IphonePlaceholder.AUTOFILL_NOT_KNOWN
        }
        rows += IphoneRow.Line(LINE, IphoneSentences.placeholder(state), IphoneLineLook.PLAIN)
        if (on == false) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.AUTOFILL_OPEN_SETTINGS), null, IphonePressStyle.QUIET, !appBusy && !contentBusy, false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openAutofillSettings()
                run.done()
            }
        }
        return rows
    }
}
