package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.InstanceCardState
import io.silencelen.andvari.core.app.LockedScreen

/**
 * The rows of the lock screen ([AppSnapshot.locked]): first its notices, where any stands, in their order (the line of the
 * session's end; the deletion's line, with the offer to forget an account whose deletion's outcome is unknown under it),
 * since a notice is read first; then the app's mark at its full size, at the top where no notice stands; the title; the
 * server's card where it is stopped or its record damaged, with "Forget this server" under a damaged record, and in its
 * place, while a followed move has not finished, the move's line with the old and the new address and the press that
 * tries again; the line of keys kept at the server, the line that the ask before a secret locked the vault after wrong
 * answers (a status line, [IphoneRow.Line.announceKey]), the line of a previous password that still opens the copy; the
 * password field and its unlock; the second ways on; the sign-out. The master password typed here is read only at the unlock press and handed to the engine once per
 * press; the field is emptied after every answer of the engine, and kept after a throw. Every press acts only for the lock
 * screen object the newest list read showed: a tap made after another lock screen, another phase or another screen is on
 * show asks nothing, and the list is read again.
 */
internal object IphoneLockRows {
    /** The system symbol that leads the words of quick unlock where the phone said it has Face ID ([IphoneRow.Press.symbol]). */
    const val SYMBOL_FACE_ID = "faceid"

    /** The system symbol that leads the words of quick unlock where the phone said it has Touch ID. */
    const val SYMBOL_TOUCH_ID = "touchid"

    fun locked(form: IphoneForm, model: IphoneTrustModel, key: String, now: () -> AppSnapshot, actions: IphoneActions, frame: (List<IphoneRow>) -> List<IphoneRow> = { it }): IphoneRowList {
        val read = now().locked
        return form.list(key, false, false, false) { frame(lockRows(form, model, now, actions, read)) }
    }

    private fun lockRows(form: IphoneForm, model: IphoneTrustModel, now: () -> AppSnapshot, actions: IphoneActions, read: LockedScreen?): List<IphoneRow> {
        val s = now()
        val locked = s.locked ?: return emptyList()
        val enabled = !s.busy && locked === read
        val rows = ArrayList<IphoneRow>()
        // The screen's notices first, in their order, as a notice is read first: the line of the session's end, then the
        // deletion's line with the offer to forget an account whose deletion's outcome is unknown under it.
        endLine(locked, IphoneEntryRows.signOutWayOutStands(s))?.let { rows += IphoneRow.Line("lock.end", it, IphoneLineLook.ERROR) }
        IphoneSentences.deletionCannotTell(s, model.deletionCannotTell(s), model.deletionCopyKept(s))?.let {
            rows += IphoneRow.Line("lock.deletion", it, IphoneLineLook.ERROR)
        }
        if (locked.deletionOutcomeUnknown) rows += IphoneAskRows.forgetUnknown("lock.deletionForget", enabled, form, actions)
        // Then the app's mark at its full size (at the top where no notice stands), and the title: the account the prompt
        // names, or the server's name and address where the prompt carries no title of its own.
        rows += IphoneRow.Mark("lock.mark", size = IphoneMarkSize.FULL)
        rows += IphoneRow.Title("lock.title", title(locked), false, false)
        val instance = s.instance
        val move = instance?.unfinishedMove
        // A followed move whose data has not reached the new address stands in place of the card; the unlock still
        // answers that the server blocks it.
        if (instance != null && move != null) {
            rows += IphoneRow.Line("lock.move.line", IphoneText.ph(IphonePlaceholder.MOVE_UNFINISHED, move.fromOrigin, instance.label.origin), IphoneLineLook.ERROR)
            rows += form.press("lock.move.finish", IphoneSentences.placeholder(IphonePlaceholder.TRY_AGAIN), null, IphonePressStyle.MAIN, enabled, s.busy, emptyList()) { _, run ->
                actions.finishMove(move) { run.done() }
            }
        } else when (instance?.card) {
            is InstanceCardState.Stopped -> rows += IphoneRow.Line("lock.card.line", IphoneText.of(CopyKey.CARD_FORK), IphoneLineLook.ERROR)
            is InstanceCardState.Damaged -> {
                rows += IphoneRow.Title("lock.card.title", IphoneText.Plain(IphoneApproved.CARD_RECORD_DAMAGED_TITLE), false, false)
                rows += IphoneRow.Line("lock.card.body", IphoneText.approved(IphoneApproved.CARD_RECORD_DAMAGED_BODY, instance.label.origin), IphoneLineLook.PLAIN)
                // The way out of a damaged record while locked: the same question as on the screen of a changed server.
                rows += IphoneAskRows.forgetServer(instance, s, "lock.forget", form, actions)
            }
            else -> Unit
        }
        locked.keysAtServerLine?.let { rows += IphoneRow.Line("lock.keysAtServer", IphoneText.of(it), IphoneLineLook.PLAIN) }
        // The ask before a secret locked the vault after its fifth wrong answer: why, until the next full unlock. It
        // follows the person's own answer, so it is a status line that a screen reader says once.
        IphoneAskAgainRows.lockedLine(s)?.let { rows += IphoneRow.Line("lock.askLocked", it, IphoneLineLook.PLAIN, announceKey = IphoneAskAgainRows.LOCKED_ANNOUNCED) }
        if (locked.previousPasswordOpensCopy) {
            rows += IphoneRow.Line("lock.previous", IphoneSentences.placeholder(IphonePlaceholder.LOCK_PREVIOUS_PASSWORD_OPENS), IphoneLineLook.ERROR)
        }
        rows += IphoneRow.Gap("lock.gap")
        val field = "lock.password"
        val unlock = "lock.unlock"
        rows += form.input(field, IphoneSentences.placeholder(IphonePlaceholder.PASSWORD_FIELD), IphoneInputKind.MASTER_PASSWORD, false, true, false, false, unlock)
        rows += form.press(unlock, IphoneSentences.placeholder(IphonePlaceholder.UNLOCK_BUTTON), null, IphonePressStyle.MAIN, enabled, s.busy, listOf(field)) { texts, run ->
            val typed = texts[field]
            if (typed == null) {
                run.done()
            } else {
                // An answer of the engine empties the field; null means no answer came (a throw), and the text stays.
                actions.unlock(locked, typed) { r -> if (r != null) run.answered(listOf(field)) else run.done() }
            }
        }
        if (s.busy) rows += IphoneRow.Waiting("lock.unlocking", IphoneSentences.placeholder(IphonePlaceholder.UNLOCKING), false, false, 0)
        // Quick unlock, only while the engine offers it: off while one is awaited; the password field is not read by it.
        // Its words and its symbol name the biometric the phone said, read at each build; where it said none, no symbol.
        if (locked.quickUnlock) {
            val kind = model.quickUnlockKind
            rows += form.press("lock.quick", IphoneSentences.placeholder(quickWords(kind)), null, IphonePressStyle.SECOND, enabled && !model.lockQuickAwaited, false, emptyList(), emptyList(), symbol = quickSymbol(kind)) { _, run ->
                actions.quickUnlock(locked) { run.done() }
            }
        }
        if (locked.signedOutByServer) {
            rows += form.press("lock.signInAgain", IphoneSentences.placeholder(IphonePlaceholder.SIGN_IN_AGAIN), null, IphonePressStyle.SECOND, enabled, false, emptyList()) { _, run ->
                actions.signInAgain(locked)
                run.done()
            }
        }
        rows += IphoneRow.Gap("lock.signOutGap")
        rows += signOut(form, "lock.signOut", "lock.signOutAsk", enabled, actions)
        return rows
    }

    /** The words of quick unlock for the biometric [kind] the phone said; where it said none, the words that name no kind. */
    private fun quickWords(kind: IphoneBiometryKind): IphonePlaceholder = when (kind) {
        IphoneBiometryKind.FACE_ID -> IphonePlaceholder.QUICK_UNLOCK_BUTTON_FACE_ID
        IphoneBiometryKind.TOUCH_ID -> IphonePlaceholder.QUICK_UNLOCK_BUTTON_TOUCH_ID
        IphoneBiometryKind.UNKNOWN -> IphonePlaceholder.QUICK_UNLOCK_BUTTON
    }

    /**
     * The symbol of quick unlock for the biometric [kind] the phone said; where it said none, none. The lock screen's
     * press and Settings' Turn on and Turn off of quick unlock lead with it.
     */
    internal fun quickSymbol(kind: IphoneBiometryKind): String? = when (kind) {
        IphoneBiometryKind.FACE_ID -> SYMBOL_FACE_ID
        IphoneBiometryKind.TOUCH_ID -> SYMBOL_TOUCH_ID
        IphoneBiometryKind.UNKNOWN -> null
    }

    /** The title: the prompt's own, else [CopyKey.MASTER_PASSWORD_FOR] with the server's name and address. */
    private fun title(locked: LockedScreen): IphoneText =
        locked.prompt.title?.let { IphoneText.of(it) } ?: IphoneText.of(CopyKey.MASTER_PASSWORD_FOR, "", locked.prompt.instance.name, locked.prompt.instance.origin)

    /**
     * The line of the session's end: the engine's line beside a way out that signs the kept account out where one stands,
     * else the engine's line where it hands one, else the server's end where it signed this device out; null otherwise.
     */
    private fun endLine(locked: LockedScreen, besideSignOut: Boolean): IphoneText? {
        val beside = locked.endLineBesideSignOut
        val end = locked.endLine
        return when {
            besideSignOut && beside != null -> IphoneText.of(beside)
            end != null -> IphoneText.of(end)
            !locked.signedOutByServer -> null
            else -> IphoneSentences.placeholder(IphonePlaceholder.SIGNED_OUT_BY_SERVER)
        }
    }

    /**
     * The sign-out: while its question is closed, the quiet press that opens it; while it is open, the question in the
     * press's place ([IphoneAskRows.signOutAsk]); while a switch's question is open, nothing. The press is [pressId], the
     * question [askId] with its own rows under it; the lock screen and the open vault's Settings page draw it alike, save
     * that Settings hands the content's state as [settings] and the engine's busy as [appBusy], with which the question
     * draws its press to the backup file of a stopped copy.
     */
    internal fun signOut(
        form: IphoneForm, pressId: String, askId: String, enabled: Boolean, actions: IphoneActions,
        settings: io.silencelen.andvari.core.app.content.ContentState? = null, appBusy: Boolean = true,
    ): List<IphoneRow> {
        val label = IphoneSentences.placeholder(IphonePlaceholder.SIGN_OUT)
        val shown = actions.signOutAskShown
        if (shown.switching) return emptyList()
        if (shown.step != SignOutStep.CLOSED) {
            val title = IphoneSentences.placeholder(IphonePlaceholder.SIGN_OUT_CONFIRM)
            val body = IphoneSentences.placeholder(IphonePlaceholder.SIGN_OUT_BODY)
            val dismiss = IphoneSentences.placeholder(IphonePlaceholder.STAY_SIGNED_IN)
            return listOfNotNull(IphoneAskRows.signOutAsk(form, askId, title, null, enabled, actions, body, dismiss, settings, appBusy))
        }
        return listOf(
            form.press(pressId, label, null, IphonePressStyle.QUIET, enabled, false, emptyList()) { _, run ->
                actions.openSignOutAsk()
                run.done()
            },
        )
    }
}
