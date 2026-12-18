package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.TwoStepEnrolment
import io.silencelen.andvari.core.app.TwoStepKey
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen

/**
 * Settings' card Two-step sign-in, in Android's order. Closed, it is the title and one quiet press that asks the engine
 * to open the two-step screen ([IphoneActions.openTwoStep]), with the answer said under it. Open, it is the title; the
 * line that two-step sign-in is on or off; while a setup is under way, its key as text, the code and Verify
 * ([IphoneActions.confirmTwoStep]), or the line that the key has expired once the engine dropped it; while it is on with
 * no setup under way, the master password, the code, Turn off ([IphoneActions.turnOffTwoStepWithPassword]) and Get a
 * new key ([IphoneActions.replaceTwoStepKey]), which starts a setup while it stays on; while it is off with no setup under way, the master password
 * and Turn on ([IphoneActions.startTwoStep]), which starts a setup; the answer said at the card; and Close last
 * ([IphoneActions.closeTwoStep]).
 */
internal object IphoneTwoStepRows {
    const val ROOT = "vault.settings.twoStep"
    const val TITLE = "$ROOT.title"
    const val OPEN = "$ROOT.open"

    /** The system symbol that leads the words of [OPEN] ([IphoneRow.Press.symbol]). */
    const val SYMBOL_OPEN = "lock.shield"
    const val SAID = "$ROOT.said"
    const val STATE = "$ROOT.state"
    const val CLOSE = "$ROOT.close"
    const val MASTER_FIELD = "$ROOT.password"
    const val CODE_FIELD = "$ROOT.code"
    const val TURN_OFF = "$ROOT.turnOff"
    const val NEW_KEY = "$ROOT.newKey"
    const val SCAN = "$ROOT.scan"
    const val QR = "$ROOT.qr"
    const val TYPE_KEY = "$ROOT.typeKey"
    const val KEY = "$ROOT.key"
    const val VERIFY_FIELD = "$ROOT.verifyCode"
    const val VERIFY = "$ROOT.verify"
    const val KEY_GONE = "$ROOT.keyGone"
    const val TURN_ON_FIELD = "$ROOT.turnOnPassword"
    const val TURN_ON = "$ROOT.turnOn"

    /** The card is offered as Android offers it: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = account.restoredStop.isEmpty()

    /** The closed card's press is enabled: neither the engine nor the content is busy and no open is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the two-step screen [screen] of the snapshot [s], with what [model] says in the two-step section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: TwoStepScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.TWO_STEP)?.let { saidText(it) }
        // The key is read here only, for this build; the rows built are handed out and nothing here keeps them.
        val key = screen?.enrolment?.let { model.twoStepKeyForBuild(it) }
        return card(form, screen, s.busy, contentBusy, model.twoStepOpenAwaited, said, actions, key) { model.twoStepKeyUriToShow(it) }
    }

    /**
     * The card for [screen]; [uriNow] answers, at each drawing of the picture to scan, the bytes of the URI of the key of
     * the set-up it is given while that set-up still stands, null otherwise.
     */
    fun card(
        form: IphoneForm,
        screen: TwoStepScreen?,
        appBusy: Boolean,
        contentBusy: Boolean,
        awaited: Boolean,
        said: IphoneText?,
        actions: IphoneActions,
        key: TwoStepKey? = null,
        uriNow: (TwoStepEnrolment) -> ByteArray? = { null },
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_TITLE), true, false)
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_OPEN), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList(), emptyList(), symbol = SYMBOL_OPEN) { _, run ->
                actions.openTwoStep { run.done() }
            }
            said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
            return rows
        }
        val state = if (screen.enabled) IphonePlaceholder.TWO_STEP_ON else IphonePlaceholder.TWO_STEP_OFF
        rows += IphoneRow.Line(STATE, IphoneSentences.placeholder(state), IphoneLineLook.PLAIN)
        val enrolment = screen.enrolment
        if (enrolment != null) {
            rows += setUpRows(form, enrolment, key, appBusy, awaited, actions, uriNow)
        } else if (screen.enabled) {
            rows += onRows(form, appBusy, awaited, actions)
        } else {
            rows += offRows(form, appBusy, awaited, actions)
        }
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy, false, emptyList()) { _, run ->
            actions.closeTwoStep()
            run.done()
        }
        return rows
    }

    /**
     * While two-step sign-in is on and no setup is under way, in Android's order: the master password and the code, both
     * hidden from the list; Turn off, which sends both, is drawn off by the form while either is empty, and is enabled
     * while the engine is not busy and no ask of the card is awaited; then, quieter, Get a new key, which sends the same
     * two fields to start a set-up of a new key while two-step sign-in stays on, drawn off and enabled as Turn off is.
     * Both fields forget their text when the work of either press ends, whatever its end.
     */
    private fun onRows(form: IphoneForm, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.input(MASTER_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, CODE_FIELD)
        rows += form.input(CODE_FIELD, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, TURN_OFF)
        val sent = listOf(MASTER_FIELD, CODE_FIELD)
        rows += form.press(TURN_OFF, IphoneSentences.placeholder(IphonePlaceholder.TURN_OFF), null, IphonePressStyle.SECOND, !appBusy && !awaited, false, sent) { texts, run ->
            actions.turnOffTwoStepWithPassword(texts[CODE_FIELD].orEmpty(), texts[MASTER_FIELD].orEmpty()) { run.answered(sent) }
        }
        rows += form.press(NEW_KEY, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_NEW_KEY), null, IphonePressStyle.QUIET, !appBusy && !awaited, false, sent) { texts, run ->
            actions.replaceTwoStepKey(texts[CODE_FIELD].orEmpty(), texts[MASTER_FIELD].orEmpty()) { run.answered(sent) }
        }
        return rows
    }

    /**
     * While two-step sign-in is off and no setup is under way, in Android's order: the master password, hidden from the
     * list; Turn on, which sends it to start a setup, is drawn off by the form while it is empty, and is enabled while the
     * engine is not busy and no ask of the card is awaited. The field forgets its text when the work of Turn on ends,
     * whatever its end.
     */
    private fun offRows(form: IphoneForm, appBusy: Boolean, awaited: Boolean, actions: IphoneActions): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += form.input(TURN_ON_FIELD, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD,false, true, false, false, TURN_ON)
        val sent = listOf(TURN_ON_FIELD)
        rows += form.press(TURN_ON, IphoneSentences.placeholder(IphonePlaceholder.TURN_ON), null, IphonePressStyle.SECOND, !appBusy && !awaited, false, sent) { texts, run ->
            actions.startTwoStep(texts[TURN_ON_FIELD].orEmpty()) { run.answered(sent) }
        }
        return rows
    }

    /**
     * While a set-up is under way, in Android's order. With the engine's [key] for it: the line to scan the picture
     * with the authenticator app; the picture to scan, which keeps
     * only this very [enrolment] and asks [uriNow] for it at each drawing, so that it draws nothing once another key,
     * another set-up or none stands; the line to type the key; the key itself in groups of four, as Android writes it; the code
     * from the authenticator app; Verify, which sends that code with this very [enrolment], is drawn off by the form while
     * the code is empty, and is enabled while the engine is not busy and no ask of the card is awaited; its id carries the
     * enrolment object's own number ([IphoneActions.twoStepEnrolmentNumber]), so that a press drawn for one set-up is
     * never reached by a newer one's id, and the code field's return key names that very id. The code field forgets its
     * text when the work of Verify ends, whatever its end. With no key (its time ran out): only the line that it has
     * expired, and neither field nor press.
     */
    private fun setUpRows(form: IphoneForm, enrolment: TwoStepEnrolment, key: TwoStepKey?, appBusy: Boolean, awaited: Boolean, actions: IphoneActions, uriNow: (TwoStepEnrolment) -> ByteArray?): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (key == null) {
            rows += IphoneRow.Line(KEY_GONE, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_KEY_GONE), IphoneLineLook.PLAIN)
            return rows
        }
        rows += IphoneRow.Line(SCAN, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_SCAN), IphoneLineLook.PLAIN)
        // Android does not announce this picture.
        rows += IphoneRow.Picture(QR, null) { uriNow(enrolment) }
        rows += IphoneRow.Line(TYPE_KEY, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_TYPE_KEY), IphoneLineLook.PLAIN)
        rows += IphoneRow.Line(KEY, IphoneText.Plain(key.secret.chunked(4).joinToString(" ")), IphoneLineLook.MONO)
        val verify = "$VERIFY.${actions.twoStepEnrolmentNumber(enrolment)}"
        rows += form.input(VERIFY_FIELD, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, verify)
        val sent = listOf(VERIFY_FIELD)
        rows += form.press(verify, IphoneSentences.placeholder(IphonePlaceholder.VERIFY_CODE), null, IphonePressStyle.MAIN, !appBusy && !awaited, false, sent) { texts, run ->
            actions.confirmTwoStep(enrolment, texts[VERIFY_FIELD].orEmpty()) { run.answered(sent) }
        }
        return rows
    }

    /**
     * What the card says for [said], as Android's words for the card choose: too many tries with a known wait names the
     * wait in seconds (its own entry for one second); every other answer as the iPhone says the result.
     */
    fun saidText(said: Said): IphoneText? {
        val wait = said.retryAfterSeconds
        if (said.result == TwoStepResult.TOO_MANY_TRIES && wait > 0) {
            return counted(wait.toLong(), IphonePlaceholder.TWO_STEP_WAIT, IphonePlaceholder.TWO_STEP_WAIT_ONE)
        }
        return IphoneSentences.said(said)
    }
}
