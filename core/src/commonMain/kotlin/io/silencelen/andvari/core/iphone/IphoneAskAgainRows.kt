package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SecretUse

/**
 * The ask before a secret is shown or copied, drawn as rows: the sheet over the open vault while the engine asks, and the
 * Settings switch. Both are drawn only where the app's engine is one that asks ([IphoneTrustModel.askAgain]); where it is
 * not, nothing of the ask is drawn anywhere, so that no row promises an ask that nothing makes. Built from the snapshot
 * when the list is built ([IphoneForm] builds the list again at a tap), so a tap acts only on the ask as it stands then.
 */
internal object IphoneAskAgainRows {
    const val PANEL = "ask.panel"
    const val LINE = "ask.line"
    const val FIELD = "ask.password"
    const val SAID = "ask.said"
    const val CONFIRM = "ask.confirm"
    const val CANCEL = "ask.cancel"
    const val SWITCH = "vault.settings.ask.switch"
    const val SWITCH_LINE = "vault.settings.ask.line"

    /** The announce key of the lock screen's line after five wrong answers: it has one appearance. */
    const val LOCKED_ANNOUNCED = "askLocked"

    /**
     * The ask on show in [s], as one question over the page, drawn as a sheet that cannot be swiped away; null unless the
     * engine asks, the vault is open and [s] holds an asking. A fill is asked for by the AutoFill window in its own words
     * and has no sheet here, as on the Android app.
     *
     * Its title is the export's own for the ask before an export ([AskState.Asking.forExport]), else its use's.
     * Its body, in order: for a show and a copy whose yes opens the grace ([AskState.Asking.opensGrace]; an export's
     * does not) the quiet line that one yes covers the next 30 seconds; the master
     * password field, with the lock screen's settings (its eye, never echoed, no strength); then one line in the error
     * look where there is something to say: during a wait the wait's line with its whole seconds left, counted on
     * [IphoneTrustModel.askWallClock] (the wrong-answer line where the app has not handed that clock in), else after a
     * wrong answer the wrong-answer line. That line is a status line ([IphoneRow.Line.announceKey]) keyed by the count of
     * wrong answers: a screen reader says it once when a wrong answer brings it, not at each second of a wait. The yes hands the typed text to [IphoneTrustModel.answerAsk] and lets the field go at
     * the tap, whatever follows; an empty field asks nothing. Like the lock screen's unlock press it is enabled whatever
     * the field holds, but never during a wait nor while the engine is busy. The no calls [IphoneTrustModel.cancelAsk].
     */
    fun panel(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot): IphoneRow.Ask? {
        if (model.askAgain == null || s.phase != AppPhase.UNLOCKED) return null
        val ask = s.ask as? AskState.Asking ?: return null
        val title = title(ask.use, ask.forExport) ?: return null
        // Without the app's wall clock a wait cannot be counted: it stands, and only its seconds go unsaid.
        val clock = model.askWallClock
        val waiting = ask.waitUntilMs != null && (clock == null || waitSeconds(ask.waitUntilMs, clock()) != null)
        val wait = clock?.let { waitSeconds(ask.waitUntilMs, it()) }
        val body = ArrayList<IphoneRow>()
        if (ask.opensGrace && (ask.use == SecretUse.SHOW || ask.use == SecretUse.CLIPBOARD_COPY)) {
            body += IphoneRow.Line(LINE, IphoneSentences.placeholder(IphonePlaceholder.ASK_LINE), IphoneLineLook.QUIET)
        }
        body += form.input(FIELD, IphoneSentences.placeholder(IphonePlaceholder.ASK_PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, CONFIRM)
        val said = when {
            wait != null -> waitLine(wait)
            waiting || model.askWrongShown(s) -> IphoneSentences.placeholder(IphonePlaceholder.ASK_WRONG_ANSWER)
            else -> null
        }
        // A status line: said once per wrong answer, in the words it has when it appears. Its key is the count of wrong
        // answers, so the seconds of a wait and the wait's end, which change its words, are not said again.
        said?.let { body += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR, announceKey = wrongAnnounced(ask.wrongTries)) }
        val yes = form.press(CONFIRM, IphoneSentences.placeholder(IphonePlaceholder.ASK_CONFIRM), null, IphonePressStyle.MAIN, !s.busy && !waiting, s.busy, listOf(FIELD)) { texts, run ->
            val typed = texts[FIELD].orEmpty()
            run.answered(listOf(FIELD))
            if (typed.isNotEmpty()) model.answerAsk(typed)
        }
        val no = form.press(CANCEL, IphoneText.of(CopyKey.CANCEL), null, IphonePressStyle.SECOND, true, false, emptyList()) { _, run ->
            model.cancelAsk()
            run.done()
        }
        return IphoneRow.Ask(PANEL, title, body, yes, no, over = true, sheet = true)
    }

    /**
     * The Settings switch and its explanation, in the quiet look, where the engine asks; nothing where it does not. The
     * switch is on while [AppSnapshot.askAgainOn]; its tap asks for the other value ([IphoneTrustModel.setAskAgain]):
     * turning it off goes through the ask, turning it on takes effect at once. Enabled while the engine is not busy.
     */
    fun setting(form: IphoneForm, model: IphoneTrustModel, s: AppSnapshot): List<IphoneRow> {
        if (model.askAgain == null) return emptyList()
        val on = s.askAgainOn
        return listOf(
            form.onOff(SWITCH, IphoneSentences.placeholder(IphonePlaceholder.ASK_SETTING_ROW), on, !s.busy) { model.setAskAgain(!on) },
            IphoneRow.Line(SWITCH_LINE, IphoneSentences.placeholder(IphonePlaceholder.ASK_SETTING_LINE_MASTER), IphoneLineLook.QUIET),
        )
    }

    /** The sheet's title: an export's own ([forExport]), else by the ask's use; none for a fill, which this sheet does not draw. */
    private fun title(use: SecretUse, forExport: Boolean): IphoneText? =
        if (forExport) IphoneSentences.placeholder(IphonePlaceholder.ASK_TITLE_EXPORT) else title(use)

    /** The sheet's title by the ask's use; none for a fill, which this sheet does not draw. */
    private fun title(use: SecretUse): IphoneText? = when (use) {
        SecretUse.SHOW -> IphoneSentences.placeholder(IphonePlaceholder.ASK_TITLE_SHOW)
        SecretUse.CLIPBOARD_COPY -> IphoneSentences.placeholder(IphonePlaceholder.ASK_TITLE_COPY)
        SecretUse.SETTING_OFF -> IphoneSentences.placeholder(IphonePlaceholder.ASK_TITLE_SETTING_OFF)
        SecretUse.FILL -> null
    }

    /** The whole seconds left before an answer is taken again, rounded up; null when there is no wait or it has passed. */
    internal fun waitSeconds(waitUntilMs: Long?, nowMs: Long): Long? {
        val until = waitUntilMs ?: return null
        if (until <= nowMs) return null
        return (until - nowMs + 999L) / 1000L
    }

    /** The announce key of the line after a wrong answer: one appearance per count of wrong answers. */
    internal fun wrongAnnounced(wrongTries: Int): String = "wrong." + wrongTries

    /** The wait's line, which stands in place of the wrong-answer line while it lasts. */
    private fun waitLine(seconds: Long): IphoneText =
        if (seconds == 1L) IphoneSentences.placeholder(IphonePlaceholder.ASK_WAIT_ONE) else IphoneText.ph(IphonePlaceholder.ASK_WAIT, seconds.toString())

    /** The lock screen's line for why the ask locked the vault; null when it did not. */
    fun lockedLine(s: AppSnapshot): IphoneText? = when (s.askNotice) {
        AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS ->IphoneSentences.placeholder(IphonePlaceholder.ASK_LOCKED_WRONG)
        null -> null
    }
}
