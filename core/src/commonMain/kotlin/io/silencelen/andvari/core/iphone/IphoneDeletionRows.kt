package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionBlockerKind
import io.silencelen.andvari.core.app.DeletionBlockerRow
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.content.ItemText

/**
 * Settings' card Delete account, in Android's order. Closed, it is one quiet press that asks the engine to open the
 * deletion ([IphoneActions.openDeletion]) with the answer said under it. Open, it is the title; then either the line
 * that the outcome cannot be told yet with Android's check and its offer to forget ([unknownRows]), the line that the
 * plan is being read, or the plan: what goes, each vault that goes and each shared vault left,
 * that it cannot be undone, each blocker with what to do first, and then, while the plan can proceed, the confirmation
 * ([confirmRows]), or the answer while a blocker stands; and Close last ([IphoneActions.closeDeletion]), held while the
 * engine is busy or the deletion is under way. A vault's name is drawn as [ItemText.label] makes it, and an id carries
 * a row's index, never a name.
 */
internal object IphoneDeletionRows {
    const val ROOT = "vault.settings.deletion"
    const val OPEN = "$ROOT.open"
    const val SAID = "$ROOT.said"
    const val TITLE = "$ROOT.title"
    const val UNKNOWN = "$ROOT.unknown"
    const val CHECK = "$ROOT.check"
    const val FORGET = "$ROOT.forget"
    const val WORKING = "$ROOT.working"
    const val WHAT_GOES = "$ROOT.whatGoes"
    const val GOES = "$ROOT.goes"
    const val LEFT = "$ROOT.left"
    const val CANNOT_UNDO = "$ROOT.cannotUndo"
    const val BLOCKER = "$ROOT.blocker"
    const val TYPE_EMAIL = "$ROOT.typeEmail"
    const val ADDRESS = "$ROOT.email"
    const val MASTER = "$ROOT.password"
    const val CODE = "$ROOT.code"
    const val RUNNING = "$ROOT.running"
    const val DELETE = "$ROOT.delete"
    const val CLOSE = "$ROOT.close"

    /** The card is offered as Android offers it: not on a copy stopped at a jump of the server's counter. */
    fun offered(account: AccountSnapshot): Boolean = account.restoredStop.isEmpty()

    /** The typed confirmation, as Android compares it: the account's address, trimmed and case-folded. */
    fun typedEmailMatches(email: String, typed: String): Boolean = typed.trim().lowercase() == email.trim().lowercase()

    /** The closed card's press is enabled: neither the engine nor the content is busy and no open is awaited. */
    fun openEnabled(appBusy: Boolean, contentBusy: Boolean, awaited: Boolean): Boolean = !appBusy && !contentBusy && !awaited

    /** The card for the deletion screen [screen] of the snapshot [s], with what [model] says in the deletion's section. */
    fun rows(form: IphoneForm, model: IphoneTrustModel, screen: DeletionScreen?, s: AppSnapshot, contentBusy: Boolean, actions: IphoneActions): List<IphoneRow> {
        val said = model.saidIn(s, SaidSection.DELETION)?.let { IphoneSentences.said(it) }
        return card(form, screen, s.busy, contentBusy, model.deletionOpenAwaited, said, actions, model.deletionUnderWay, model.deletionCodeAsked)
    }

    fun card(
        form: IphoneForm,
        screen: DeletionScreen?,
        appBusy: Boolean,
        contentBusy: Boolean,
        awaited: Boolean,
        said: IphoneText?,
        actions: IphoneActions,
        underWay: Boolean = false,
        codeAsked: Boolean = false,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        if (screen == null) {
            rows += form.press(OPEN, IphoneSentences.placeholder(IphonePlaceholder.DELETE_ACCOUNT), null, IphonePressStyle.QUIET, openEnabled(appBusy, contentBusy, awaited), false, emptyList()) { _, run ->
                actions.openDeletion { run.done() }
            }
            said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
            return rows
        }
        rows += IphoneRow.Title(TITLE, IphoneSentences.placeholder(IphonePlaceholder.DELETE_ACCOUNT), true, false)
        val plan = screen.plan
        when {
            screen.outcomeUnknown -> rows += unknownRows(form, appBusy, contentBusy, underWay, said, actions)
            plan == null -> rows += IphoneRow.Line(WORKING, IphoneSentences.placeholder(IphonePlaceholder.WORKING), IphoneLineLook.QUIET)
            else -> {
                rows += IphoneRow.Line(WHAT_GOES, IphoneSentences.placeholder(IphonePlaceholder.DELETION_WHAT_GOES), IphoneLineLook.PLAIN)
                plan.deletedVaults.forEachIndexed { n, name -> rows += IphoneRow.Line("$GOES.$n", goesLine(name), IphoneLineLook.PLAIN) }
                plan.leftVaults.forEachIndexed { n, name -> rows += IphoneRow.Line("$LEFT.$n", leftLine(name), IphoneLineLook.PLAIN) }
                rows += IphoneRow.Line(CANNOT_UNDO, IphoneSentences.placeholder(IphonePlaceholder.DELETION_CANNOT_UNDO), IphoneLineLook.ERROR)
                plan.blockers.forEachIndexed { n, b ->
                    rows += IphoneRow.Line("$BLOCKER.$n.line", blockerLine(b), IphoneLineLook.ERROR)
                    rows += IphoneRow.Line("$BLOCKER.$n.do", blockerDo(b), IphoneLineLook.QUIET)
                }
                if (plan.canProceed) {
                    rows += confirmRows(form, screen, plan.codeNeeded || codeAsked, appBusy, contentBusy, underWay, said, actions)
                } else {
                    said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
                }
            }
        }
        rows += form.press(CLOSE, IphoneSentences.placeholder(IphonePlaceholder.CLOSE), null, IphonePressStyle.QUIET, !appBusy && !underWay, false, emptyList()) { _, run ->
            actions.closeDeletion()
            run.done()
        }
        return rows
    }

    /**
     * After a deletion whose answer never came, in Android's order: the line that the outcome cannot be told yet; the
     * answer said in the deletion's section; the press that checks whether the account still exists
     * ([IphoneActions.checkDeletion]), which deletes nothing; and the engine's offer to forget the account on this phone
     * behind its question ([IphoneAskRows.forgetUnknown]). The presses are enabled only while the engine is not busy and
     * no ask of the card is awaited ([underWay]); the check also waits for the content.
     */
    private fun unknownRows(
        form: IphoneForm,
        appBusy: Boolean,
        contentBusy: Boolean,
        underWay: Boolean,
        said: IphoneText?,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(UNKNOWN, IphoneSentences.placeholder(IphonePlaceholder.DELETION_OUTCOME_UNKNOWN), IphoneLineLook.ERROR)
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        rows += form.press(CHECK, IphoneSentences.placeholder(IphonePlaceholder.DELETION_CHECK), null, IphonePressStyle.SECOND, !appBusy && !contentBusy && !underWay, underWay, emptyList()) { _, run ->
            actions.checkDeletion { run.done() }
        }
        rows += IphoneAskRows.forgetUnknown(FORGET, !appBusy && !underWay, form, actions)
        return rows
    }

    /**
     * Android's confirmation, in its order: the line that asks for the account's address, with that address as the page
     * draws it; the address field; the master password field, of the hidden kind; the code field while [codeDrawn]
     * (the plan needs the code, or an answer asked for it); while the deletion is under way the quiet line that it runs,
     * or that it is retrying by itself; the answer said in the deletion's section; and the delete press, in the danger
     * look. The press sends the fields it names and the form draws it off while one of them is empty. Its run ends when
     * the work of the press ends, whatever the end: the password field forgets its text every time, the code field after
     * an answer, the address stays. The model decides at the press whether anything is asked
     * ([IphoneTrustModel.deleteAccountAnswering]).
     */
    private fun confirmRows(
        form: IphoneForm,
        screen: DeletionScreen,
        codeDrawn: Boolean,
        appBusy: Boolean,
        contentBusy: Boolean,
        underWay: Boolean,
        said: IphoneText?,
        actions: IphoneActions,
    ): List<IphoneRow> {
        val rows = ArrayList<IphoneRow>()
        rows += IphoneRow.Line(TYPE_EMAIL, IphoneText.ph(IphonePlaceholder.DELETION_TYPE_EMAIL, screen.email), IphoneLineLook.PLAIN)
        rows += form.input(ADDRESS, IphoneSentences.placeholder(IphonePlaceholder.EMAIL_FIELD), IphoneInputKind.USERNAME, false, false, false, true, MASTER)
        rows += form.input(MASTER, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, if (codeDrawn) CODE else DELETE)
        if (codeDrawn) {
            rows += form.input(CODE, IphoneSentences.placeholder(IphonePlaceholder.TWO_STEP_CODE_FIELD), IphoneInputKind.ONE_TIME_CODE, true, false, false, false, DELETE)
        }
        if (underWay) {
            val running = if (screen.retrying) IphonePlaceholder.DELETION_RETRYING else IphonePlaceholder.DELETION_RUNNING
            rows += IphoneRow.Line(RUNNING, IphoneSentences.placeholder(running), IphoneLineLook.QUIET)
        }
        said?.let { rows += IphoneRow.Line(SAID, it, IphoneLineLook.ERROR) }
        val sent = if (codeDrawn) listOf(ADDRESS, MASTER, CODE) else listOf(ADDRESS, MASTER)
        val enabled = !appBusy && !contentBusy && !underWay && !screen.retrying
        rows += form.press(DELETE, IphoneSentences.placeholder(IphonePlaceholder.DELETE_ACCOUNT), null, IphonePressStyle.DANGER, enabled, underWay, sent) { texts, run ->
            val code = if (codeDrawn) texts[CODE].orEmpty() else null
            actions.deleteAccount(texts[ADDRESS].orEmpty(), texts[MASTER].orEmpty(), code) { answer ->
                run.end(if (answer != null) listOf(MASTER, CODE) else listOf(MASTER), false)
            }
        }
        return rows
    }

    /** A vault's name in the plan, as Android reads it: as it is, or unreadable where it is empty or blank. */
    private fun readable(name: String?): String? = name?.takeIf { it.isNotBlank() }

    /** A vault that goes with the account, as Android's line chooses its entry. */
    internal fun goesLine(name: String): IphoneText =
        readable(name)?.let { IphoneText.ph(IphonePlaceholder.DELETION_VAULT_GOES, ItemText.label(it)) }
            ?: IphoneSentences.placeholder(IphonePlaceholder.DELETION_VAULT_GOES_UNREADABLE)

    /** A shared vault the account leaves, as Android's line chooses its entry. */
    internal fun leftLine(name: String): IphoneText =
        readable(name)?.let { IphoneText.ph(IphonePlaceholder.DELETION_VAULT_LEFT, ItemText.label(it)) }
            ?: IphoneSentences.placeholder(IphonePlaceholder.DELETION_VAULT_LEFT_UNREADABLE)

    /** One line per blocker, as Android's chooses its entry and values; a kind this build does not know is said as such. */
    internal fun blockerLine(row: DeletionBlockerRow): IphoneText = when (row.kind) {
        DeletionBlockerKind.SHARED_VAULT_WITH_OTHERS -> readable(row.vaultName)
            ?.let { counted(row.others.toLong(), IphonePlaceholder.DELETION_BLOCKER_SHARED, IphonePlaceholder.DELETION_BLOCKER_SHARED_ONE, ItemText.label(it)) }
            ?: counted(row.others.toLong(), IphonePlaceholder.DELETION_BLOCKER_SHARED_UNREADABLE, IphonePlaceholder.DELETION_BLOCKER_SHARED_UNREADABLE_ONE)
        DeletionBlockerKind.OPERATOR_ACCOUNT -> IphoneSentences.placeholder(IphonePlaceholder.DELETION_BLOCKER_OPERATOR)
        DeletionBlockerKind.NOT_KNOWN -> IphoneSentences.placeholder(IphonePlaceholder.DELETION_BLOCKER_UNKNOWN)
    }

    /** What to do first, under each blocker, as Android's chooses its entry. */
    internal fun blockerDo(row: DeletionBlockerRow): IphoneText = when (row.kind) {
        DeletionBlockerKind.SHARED_VAULT_WITH_OTHERS -> IphoneSentences.placeholder(IphonePlaceholder.DELETION_BLOCKER_SHARED_DO)
        DeletionBlockerKind.OPERATOR_ACCOUNT -> IphoneSentences.placeholder(IphonePlaceholder.DELETION_BLOCKER_OPERATOR_DO)
        DeletionBlockerKind.NOT_KNOWN -> IphoneSentences.placeholder(IphonePlaceholder.DELETION_BLOCKER_UNKNOWN_DO)
    }
}
