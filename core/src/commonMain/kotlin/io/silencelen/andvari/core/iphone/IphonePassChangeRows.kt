package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.PasswordChangeResult

/**
 * Settings' card Change master password, in Android's order. Closed, it is one quiet press that opens it
 * ([IphoneActions.openPasswordChange]). Open, it is the title; the line on what the change does; the current master
 * password; the new one, with the strength lines; the new one again; the answer said at the card; the main press
 * ([IphoneActions.changeMasterPassword]); and Close ([IphoneActions.closePasswordChange]). After a change that is done,
 * it is the title, the lines on what happened, and Close. Every field is hidden and never echoed.
 */
internal object IphonePassChangeRows {
    const val ROOT = "vault.settings.passChange"
    const val OPEN = "$ROOT.open"
    const val TITLE = "$ROOT.title"
    const val EFFECT = "$ROOT.effect"
    const val CURRENT_FIELD = "$ROOT.current"
    const val NEW_FIELD = "$ROOT.new"
    const val AGAIN_FIELD = "$ROOT.again"
    const val SAID = "$ROOT.said"
    const val CHANGE = "$ROOT.change"
    const val CLOSE = "$ROOT.close"
    const val CHANGED = "$ROOT.changed"
    const val THIS_PHONE = "$ROOT.thisPhone"
    const val NO_KIT = "$ROOT.noKit"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "key.horizontal"

    /** The card is offered as Android offers it: the cards that ask the server are offered and the server is not stopped. */
    fun offered(account: AccountSnapshot): Boolean = IphoneTwoStepRows.offered(account) && !account.serverStopped

    /** The card for the snapshot [s], open and done as [model] holds it, with what [model] says in its section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.PASSWORD_CHANGE)?.let { IphoneSentences.said(it) }
        return card(form, model.passwordChangeOpen, model.passwordChangeDone, s.busy, model.passwordChangeUnderWay, said, actions)
    }

    fun card(form: IphoneForm, open: Boolean, done: Boolean, appBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (!open) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openPasswordChange()
                run.done()
            }
            return rows
        }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), true, false)
        if (done) {
            // Android's lines on what happened, in its order; this phone has no quick unlock yet, so its two lines are not drawn.
            rows += IphoneRow.Line(CHANGED, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line(THIS_PHONE, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED_THIS_PHONE), IphoneLineLook.PLAIN)
            rows += IphoneRow.Line(NO_KIT, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_CHANGED_NO_KIT), IphoneLineLook.PLAIN)
            rows += closePress(form, !awaited, actions)
            return rows
        }
        rows += IphoneRow.Line(EFFECT, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD_EFFECT), IphoneLineLook.QUIET)
        rows += form.input(CURRENT_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, NEW_FIELD)
        rows += form.input(NEW_FIELD, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, true, false, AGAIN_FIELD)
        rows += form.input(AGAIN_FIELD, IphoneSentences.placeholder(IphonePlaceholder.NEW_PASSWORD_AGAIN_FIELD), IphoneInputKind.NEW_MASTER_PASSWORD,false, true, false, false, CHANGE)
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        val sent = listOf(CURRENT_FIELD, NEW_FIELD, AGAIN_FIELD)
        rows += form.press(CHANGE, IphoneSentences.placeholder(IphonePlaceholder.CHANGE_PASSWORD), null, IphonePressStyle.MAIN, !appBusy && !awaited, awaited, sent) { texts, run ->
            val current = texts[CURRENT_FIELD].orEmpty()
            val first = texts[NEW_FIELD].orEmpty()
            when {
                current.isEmpty() || first.isEmpty() -> run.done()
                first != texts[AGAIN_FIELD].orEmpty() -> {
                    actions.passwordsDiffer()
                    run.done()
                }
                else -> actions.changeMasterPassword(current, first) { result -> run.answered(if (keepsNew(result)) listOf(CURRENT_FIELD) else sent) }
            }
        }
        rows += closePress(form, !appBusy && !awaited, actions)
        return rows
    }

    /**
     * After [result] the new password and its repeat stay, as on Android, so that only the current one is typed again:
     * every answer but a done change, a new one too weak and a change in force while this phone still opens with the
     * previous one. With no answer (a fault, a lock, nothing asked) they go.
     */
    private fun keepsNew(result: PasswordChangeResult?): Boolean =
        result != null && !result.done && result != PasswordChangeResult.WEAK_PASSWORD && result != PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE

    private fun closePress(form: IphoneForm, enabled: Boolean, actions: IphoneActions): IphoneRow.Press =
        form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.closePasswordChange()
            run.done()
        }
}
