package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OperatorHelpStage
import io.silencelen.andvari.core.app.OperatorRecoveryWarning
import io.silencelen.andvari.core.app.RecoveryRequestRow
import io.silencelen.andvari.core.app.RecoveryScreen
import io.silencelen.andvari.core.app.WhoCanRecover

/**
 * Settings' card Recovery in its first form, in Android's order. Closed, it is one quiet press that asks the engine to
 * open the recovery screen ([IphoneActions.openRecovery]), with the answer said under it. Open, it is the title; the
 * takeover lines in the error look, only while the screen holds no warning; who can recover the account; where there
 * are live requests for the operator's help, the alert, then for each its line, its flag lines and a quiet Cancel
 * ([IphoneActions.cancelRecoveryRequest]); the lines under the list; the answer said at the card; for the choice its one
 * press ([IphoneActions.openOperatorRecoveryWarning]), for a standing warning its rows ([warningRows]); the engine's note
 * where Android draws Turn off's; with no warning standing, the master password, Turn off while the operator can
 * recover, and Make a new kit ([changeRows]); and Close last ([IphoneActions.closeRecovery]).
 */
internal object IphoneRecoveryRows {
    const val ROOT = "vault.settings.recovery"
    const val OPEN = "$ROOT.open"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "doc.text"
    const val SAID = "$ROOT.said"
    const val TITLE = "$ROOT.title"
    const val TAKEOVER_TITLE = "$ROOT.takeover.title"
    const val TAKEOVER_BODY = "$ROOT.takeover.body"
    const val WHO = "$ROOT.who"
    const val ALERT = "$ROOT.alert"
    const val REQUEST = "$ROOT.request"
    const val FLAG = "$ROOT.flag"
    const val CANCEL = "$ROOT.cancel"
    const val UNREADABLE = "$ROOT.unreadable"
    const val NOT_READ = "$ROOT.notRead"
    const val NOT_DRAWN = "$ROOT.notDrawn"
    const val TURN_OFF_NOTE = "$ROOT.turnOffNote"
    const val FIELD = "$ROOT.password"
    const val TURN_OFF = "$ROOT.turnOff"
    const val KIT_VOIDS = "$ROOT.kitVoids"
    const val MAKE_KIT = "$ROOT.makeKit"
    const val CLOSE = "$ROOT.close"
    const val CHOICE = "$ROOT.choice"
    const val WARNING = "$ROOT.warning"
    const val WARNING_TAKEOVER = "$WARNING.takeover"
    const val WARNING_TAKEOVER_BODY = "$WARNING.takeoverBody"
    const val WARNING_TITLE = "$WARNING.title"
    const val WARNING_P = "$WARNING.p"
    const val WARNING_TICK = "$WARNING.tick"
    const val WARNING_FIELD = "$WARNING.password"
    const val WARNING_TURN_ON = "$WARNING.turnOn"
    const val WARNING_KEEP_PRIVATE = "$WARNING.keepPrivate"

    /** The card is offered where the two-step card is: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = IphoneTwoStepRows.offered(account)

    /** The closed card's press is enabled: neither the engine nor the content is busy and no ask of the card is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the recovery screen [screen] of the snapshot [s], with what [model] says in the recovery section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: RecoveryScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.RECOVERY)?.let { IphoneSentences.said(it) }
        return card(form, screen, s.busy, contentBusy, model.recoveryAwaited, said, actions, model.promptAsking())
    }

    /**
     * The card for [screen]. [promptAsking]: an answer of the section of prompts above the vault's pages runs
     * ([IphoneTrustModel.promptAsking]), so each request's Cancel is drawn off, as its act refuses meanwhile.
     */
    fun card(form: IphoneForm, screen: RecoveryScreen?, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, said: IphoneText?, actions: IphoneActions, promptAsking: Boolean = false): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openRecovery { run.done() }
            }
            said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
            return rows
        }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_SETTINGS), true, false)
        if (screen.warning == null) {
            screen.question?.takeoverTitle?.let { title ->
                rows += IphoneRow.Line(TAKEOVER_TITLE, IphoneSentences.line(title), IphoneLineLook.ERROR)
                rows += IphoneRow.Line(TAKEOVER_BODY, IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY), IphoneLineLook.ERROR)
            }
        }
        rows += IphoneRow.Line(WHO, whoCanRecover(screen), IphoneLineLook.PLAIN)
        if (screen.requests.isNotEmpty()) {
            rows += IphoneRow.Line(ALERT, IphoneSentences.key(CopyKey.RECOVERY_REQUEST_ALERT), IphoneLineLook.ERROR)
            for (r in screen.requests) rows += requestRows(form, r, appBusy, awaited || promptAsking, actions)
        }
        screen.unreadableLine?.let { rows += IphoneRow.Line(UNREADABLE, IphoneSentences.line(it), IphoneLineLook.ERROR) }
        screen.notReadLine?.let { rows += IphoneRow.Line(NOT_READ, IphoneSentences.key(it), IphoneLineLook.ERROR) }
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        when (offer(screen)) {
            Offer.WARNING -> screen.warning?.let { rows += warningRows(form, screen, it, appBusy, contentBusy, awaited, actions) }
            Offer.CHOICE -> screen.question?.let { question ->
                rows += form.press(CHOICE, IphoneSentences.line(question.meOrOperator), null, IphonePressStyle.SECOND, !appBusy && !contentBusy && !awaited, false, emptyList()) { _, run ->
                    actions.openOperatorRecoveryWarning()
                    run.done()
                }
            }
            Offer.TURN_OFF -> rows += IphoneRow.Line(TURN_OFF_NOTE, IphoneSentences.key(CopyKey.RECOVERY_TURN_OFF_NOTE), IphoneLineLook.QUIET)
            Offer.NOTHING -> Unit
        }
        if (screen.warning == null) rows += changeRows(form, screen, appBusy, contentBusy, awaited, actions)
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, emptyList()) { _, run ->
            actions.closeRecovery()
            run.done()
        }
        return rows
    }

    /** What the open card offers under the requests, as Android decides it: the warning first, then Turn off, then the choice. */
    enum class Offer { WARNING, TURN_OFF, CHOICE, NOTHING }

    fun offer(screen: RecoveryScreen): Offer = when {
        screen.warning != null -> Offer.WARNING
        screen.whoCanRecover == WhoCanRecover.ME_OR_OPERATOR -> Offer.TURN_OFF
        screen.question != null -> Offer.CHOICE
        else -> Offer.NOTHING
    }

    /**
     * With no warning standing, in Android's order: the master password, hidden from the list, one field for the two
     * presses; Turn off, only while the operator can recover the account ([IphoneActions.turnOffOperatorRecovery]); the
     * engine's line that the kit held now stops working; and Make a new kit ([IphoneActions.makeRecoveryKit]). Each press
     * sends the field, is drawn off by the form while it is empty, and is enabled while neither the engine nor the
     * content is busy and no ask of the card is awaited. The field has no return key, so a return presses neither; it
     * forgets its text when the work of either press ends, whatever its end.
     */
    private fun changeRows(form: IphoneForm, screen: RecoveryScreen, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        val enabled = !appBusy && !contentBusy && !awaited
        val sent = listOf(FIELD)
        rows += form.input(FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, null)
        if (screen.whoCanRecover == WhoCanRecover.ME_OR_OPERATOR) {
            rows += form.press(TURN_OFF, IphoneSentences.placeholder(IphonePlaceholder.TURN_OFF), null, IphonePressStyle.SECOND, enabled, false, sent) { texts, run ->
                actions.turnOffOperatorRecovery(texts[FIELD].orEmpty()) { run.answered(sent) }
            }
        }
        rows += IphoneRow.Line(KIT_VOIDS, IphoneSentences.line(screen.kitVoidsOldLine), IphoneLineLook.QUIET)
        rows += form.press(MAKE_KIT, IphoneSentences.placeholder(IphonePlaceholder.KIT_AFTER_MOVE_MAKE), null, IphonePressStyle.SECOND, enabled, false, sent) { texts, run ->
            actions.makeRecoveryKit(texts[FIELD].orEmpty()) { run.answered(sent) }
        }
        return rows
    }

    /**
     * The warning that stands before operator recovery is turned on, in Android's order: the takeover lines in the error
     * look, only where the warning has a takeover title; its title; each paragraph; the tick; the master password, hidden
     * from the list, with no return key; Turn on in the main look ([IphoneActions.turnOnOperatorRecovery]), enabled only
     * with the tick on, drawn off by the form while the field is empty and never drawn busy; and a quiet way out
     * ([IphoneActions.closeOperatorRecoveryWarning]), labelled as Android and the desktop label it: Cancel while not
     * confirmed (nothing proves the account private then), else the warning's Keep it private. Every id of the tick, the
     * field and the presses carries the warning's own number ([IphoneActions.recoveryWarningNumber]), so a tick or a
     * password set under one warning never counts under a newer one. Turn on hands the engine the tick as the form holds
     * it at the tap; the field forgets its text when the work ends, whatever its end.
     */
    private fun warningRows(form: IphoneForm, screen: RecoveryScreen, warning: OperatorRecoveryWarning, appBusy: Boolean, contentBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val n = actions.recoveryWarningNumber(warning)
        val enabled = !appBusy && !contentBusy && !awaited
        val tick = "$WARNING_TICK.$n"
        val field = "$WARNING_FIELD.$n"
        val sent = listOf(field)
        val rows = ArrayList<IphoneRow>()
        warning.takeoverTitle?.let { title ->
            rows += IphoneRow.Line(WARNING_TAKEOVER, IphoneSentences.line(title), IphoneLineLook.ERROR)
            rows += IphoneRow.Line(WARNING_TAKEOVER_BODY, IphoneSentences.key(CopyKey.RECOVERY_KEY_CHANGED_BODY), IphoneLineLook.ERROR)
        }
        rows += IphoneRow.Title(WARNING_TITLE, IphoneSentences.line(warning.title), false, false)
        warning.paragraphs.forEachIndexed { i, p -> rows += IphoneRow.Line("$WARNING_P.$i", IphoneSentences.line(p), IphoneLineLook.PLAIN) }
        rows += form.tickRow(tick, IphoneSentences.key(warning.understand), enabled)
        rows += form.input(field, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, null)
        rows += form.press("$WARNING_TURN_ON.$n", IphoneSentences.key(warning.turnOn), null, IphonePressStyle.MAIN, enabled && form.ticked(tick), false, sent) { texts, run ->
            actions.turnOnOperatorRecovery(n, form.ticked(tick), texts[field].orEmpty()) { run.answered(sent) }
        }
        val wayOut = if (screen.whoCanRecover == WhoCanRecover.NOT_CONFIRMED) CopyKey.CANCEL else warning.keepPrivate
        rows += form.press("$WARNING_KEEP_PRIVATE.$n", IphoneSentences.key(wayOut), null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
            actions.closeOperatorRecoveryWarning(n)
            run.done()
        }
        return rows
    }

    /** Who can recover the account, in the engine's words; the card's own entry where the engine gives none. */
    private fun whoCanRecover(screen: RecoveryScreen): IphoneText = when (screen.whoCanRecover) {
        WhoCanRecover.ONLY_ME -> IphoneSentences.key(CopyKey.RECOVERY_ONLY_ME)
        WhoCanRecover.ME_OR_OPERATOR -> screen.question?.let { IphoneSentences.line(it.meOrOperator) } ?: IphoneSentences.placeholder(IphonePlaceholder.RECOVERY_ME_OR_OPERATOR)
        WhoCanRecover.NOT_CONFIRMED -> IphoneSentences.key(CopyKey.RECOVERY_NOT_CONFIRMED)
    }

    /**
     * One live request, as Android draws it: its line (the stage's name, the day it was asked, the day its wait ends and
     * the platform the asking device reported), its flag lines in the error look, and a quiet Cancel. Every id carries
     * the request's own number ([IphoneActions.recoveryRequestNumber]), so a press drawn for one request is never
     * reached by another's; Cancel sends only that number, and the model looks the standing request up by it.
     */
    private fun requestRows(form: IphoneForm, r: RecoveryRequestRow, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val n = actions.recoveryRequestNumber(r)
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line("$REQUEST.$n", requestLine(r), IphoneLineLook.QUIET)
        flagKeys(r).forEachIndexed { i, key -> rows += IphoneRow.Line("$FLAG.$n.$i", IphoneSentences.key(key), IphoneLineLook.ERROR) }
        rows += form.press("$CANCEL.$n", IphoneSentences.key(CopyKey.CANCEL), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, emptyList()) { _, run ->
            actions.cancelRecoveryRequest(n) { run.done() }
        }
        return rows
    }

    /** A request's line: each time as the iPhone writes a date and time of day in a sentence ([dayTimeSlot]), the platform as reported. */
    internal fun requestLine(r: RecoveryRequestRow): IphoneText {
        val stage = if (r.stage == OperatorHelpStage.HOLDING) IphonePlaceholder.RECOVERY_ROW_STAGE_HOLDING else IphonePlaceholder.RECOVERY_ROW_STAGE_AWAITING_OPERATOR
        return IphoneText.ph(IphonePlaceholder.RECOVERY_REQUEST_ROW, IphoneText.ph(stage).shown(), dayTimeSlot(r.askedAtMs), dayTimeSlot(r.holdEndsAtMs), r.reportedPlatform.wireName)
    }

    /** What a request's flags say, in Android's order: answered, a wait cut short, a cancel not taken. */
    internal fun flagKeys(r: RecoveryRequestRow): List<CopyKey> = listOfNotNull(
        if (r.answered) CopyKey.RECOVERY_REQUEST_ANSWERED else null,
        if (r.holdCutShort) CopyKey.RECOVERY_REQUEST_HOLD_CUT_SHORT else null,
        if (r.cancelNotTaken) CopyKey.RECOVERY_REQUEST_CANCEL_NOT_TAKEN else null,
    )
}
