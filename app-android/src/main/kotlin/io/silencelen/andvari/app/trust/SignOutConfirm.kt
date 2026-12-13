package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SendFirstResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck

// A sign-out deletes this phone's copy of the account, and with it every change made here that the server does not
// have (design §4.4). The rule: no copy on a device is deleted over changes that were not sent without the
// person being told how many. Every place the phone signs out (Settings, the lock screen, the account its server signed
// out and the phone kept, and the switch to another server's invitation) asks through one [SignOutAsk]:
//
// - When the confirmation opens it reads the shared code's check ([AppApi.signOutCheck]).
// - Nothing waits: the confirmation signs out as it always did ([AppApi.signOut], or the plain switch).
// - Changes wait: it shows the line that says how many are lost ([SignOutCheck.line]) and, where the shared code
//   offers it, "try sending them first" ([AppApi.sendBeforeSignOut], then the check is read again). Its sign-out
//   button opens a second confirmation, and only that one signs out ([AppApi.signOutConfirmed] with the check it
//   showed, or [io.silencelen.andvari.core.app.LinksApi.switchInstanceConfirmed]).
// - Locked: the line says this phone cannot tell, and the second confirmation is still asked.
// - Vaults kept under Recently removed: the line that counts them ([SignOutCheck.heldLine]) follows the count's line
//   in both confirmations. Where no change waits it stands alone in the first confirmation, and its sign-out button
//   signs out with the check it showed (the second confirmation is drawn only over a count's line).
// - A copy stopped at a jump of the server's counter: the confirmation asks about the backup file first,
//   unlocked and locked ([SignOutCheck.restoredLine]), and offers the backup screen while the vault
//   is open. Where that is all it asks about, its sign-out button signs out with the check it showed.
// - A check that no longer holds when the person confirms (another change, a lock): the shared code answers
//   UNSENT_NOT_CONFIRMED, nothing is deleted, and the first confirmation opens again with the new check.

/** One sign-out confirmation and its steps. Made by [TrustModel.signOutAsk] and [TrustModel.switchAsk]. */
class SignOutAsk internal constructor(
    private val model: TrustModel,
    /** The act when nothing waits: [AppApi.signOut], or the switch. */
    private val plain: suspend AppApi.() -> IntentResult,
    /** The act after the person's second confirmation of the check on show. */
    private val confirmed: suspend AppApi.(SignOutCheck) -> IntentResult,
    /** The switch to another server's invitation (its second confirmation names that act), not a plain sign-out. */
    internal val switching: Boolean = false,
    private val after: (IntentResult) -> Unit,
) {
    enum class Step {
        /** Not asking (a dialog place before its button is tapped, or after it signed out). */
        CLOSED,

        /** The confirmation: the line, "try sending them first", and the sign-out button. */
        FIRST,

        /** The second confirmation, over changes that would be lost or that this phone cannot count. */
        SECOND,
    }

    var step: Step by mutableStateOf(Step.CLOSED)
        private set

    /** The shared code's check as the confirmation shows it; null where a sign-out would answer STALE. */
    var check: SignOutCheck? by mutableStateOf(null)
        private set

    /** What the last "try sending them first" answered; null before it, and once nothing is left to say. */
    var sendAnswer: SendFirstResult? by mutableStateOf(null)
        private set

    /** "Try sending them first" is running. */
    var sending: Boolean by mutableStateOf(false)
        private set

    /** The first answer of a copy that cannot be opened ([tryAgain]) is on its way. */
    var trying: Boolean by mutableStateOf(false)
        private set

    /**
     * The first answer, only at the first step over a check that says [SignOutCheck.unopenableCopy], and never while it
     * is on its way. Where the shared code says the unlock is the try ([SignOutCheck.unlockTriesAgain]) the question
     * closes and nothing is called. Otherwise [AppApi.tryOpeningAgain]: DONE closes, FAILED leaves the same question
     * standing, STALE opens it again with a fresh check; an answer after the person closed the question opens nothing.
     */
    fun tryAgain() {
        val c = check ?: return
        if (step != Step.FIRST || !c.unopenableCopy || trying) return
        if (c.unlockTriesAgain) {
            close()
            return
        }
        trying = true
        val job = model.runSaying({ tryOpeningAgain(c) }, { null }) { r ->
            if (step == Step.FIRST) {
                when (r) {
                    PlainResult.DONE -> close()
                    PlainResult.STALE -> open()
                    else -> Unit
                }
            }
        }
        // However the call ends (an answer, a fault, a lock that overtakes it, a cancellation) it is no longer on its way.
        job.invokeOnCompletion { trying = false }
    }

    /**
     * The second answer: deletes the copy with the sign-out of the check on show, exactly as the second confirmation of
     * any sign-out does. Only at the first step over a check that says [SignOutCheck.unopenableCopy], never while the
     * first answer is on its way.
     */
    fun deleteCopy() {
        val c = check ?: return
        if (step != Step.FIRST || !c.unopenableCopy || trying) return
        go { confirmed(this, c) }
    }

    /** The confirmation opens: the check is read now. */
    fun open() {
        check = model.api.signOutCheck()
        sendAnswer = null
        step = Step.FIRST
    }

    /**
     * Read the check again (the snapshot changed): the first confirmation, and the switch's screen, show what holds
     * now. The second confirmation keeps the check it shows; the shared code refuses it if it no longer holds.
     */
    fun refresh() {
        if (step != Step.SECOND && !sending && !trying) check = model.api.signOutCheck()
    }

    /** The person backs out: nothing is deleted. */
    fun close() {
        step = Step.CLOSED
        sendAnswer = null
    }

    /** Back from the second confirmation to the first (the switch's screen stays). */
    fun back() {
        step = Step.FIRST
        refresh()
    }

    /** The second confirmation is needed for the check on show. */
    val asksTwice: Boolean get() = check?.needsConfirmation == true

    /**
     * The open vault's content, the backup screen's own; null while the vault is locked or the account is signed out
     * (the kept account's copy is not open).
     */
    internal val backupContent: io.silencelen.andvari.core.app.content.VaultContent? get() = model.content.value

    /**
     * The first confirmation offers the backup screen: the check asks about the backup file of a copy stopped at a jump
     * of the server's counter ([SignOutCheck.restoredLine]) and the vault is open. Not on the switch's screen: while an
     * invitation is open it is the whole signed-in screen, so a backup opened from it would not be seen.
     */
    internal val offersBackup: Boolean get() = !switching && check?.restoredLine != null && backupContent != null

    /** The backup button: the confirmation closes, nothing is deleted, and [open] opens the backup screen. */
    internal fun backupFirst(open: () -> Unit) {
        if (!offersBackup) return
        close()
        open()
    }

    /**
     * The sign-out button. On the first confirmation: signs out when nothing waits; where the check has no count's line
     * and asks only about the backup file of a stopped copy or the vaults kept under Recently removed (their lines
     * stood in this confirmation), signs out with that check; otherwise opens the second one. On the second: signs out
     * with the check it showed.
     */
    fun confirm() {
        val c = check
        // Over a copy that cannot be opened the two answers are the only ways on; this button is not one of them.
        if (step == Step.FIRST && c?.unopenableCopy == true) return
        when (step) {
            Step.SECOND -> if (c != null) go { confirmed(this, c) } else go(plain)
            else -> if (c == null || !c.needsConfirmation) {
                go(plain)
            } else if (c.line == null && (c.restoredLine != null || c.heldLine != null)) {
                go { confirmed(this, c) }
            } else {
                step = Step.SECOND
            }
        }
    }

    private fun go(act: suspend AppApi.() -> IntentResult) {
        step = Step.CLOSED
        sendAnswer = null
        // The person's own end of the session: work it overtakes is said as not done by it, never as the server's.
        model.personEnds()
        model.runSaying(act, { r -> if (notConfirmed(r)) null else model.wordsFor(r) }) { r ->
            model.personEndAnswered(r.done)
            // The check no longer held: nothing was deleted; the first confirmation opens again with the new check.
            if (notConfirmed(r)) open()
            after(r)
        }
    }

    /** "Try sending them first": a sync of what waits, then the check is read again. Nothing is deleted. */
    fun sendFirst() {
        val c = check ?: return
        if (c.sendFirstLabel == null || sending) return
        sending = true
        sendAnswer = null
        model.runSaying({ sendBeforeSignOut(c) }, { null }) { r ->
            sending = false
            check = model.api.signOutCheck()
            sendAnswer = r.takeUnless { it == SendFirstResult.DONE }
            step = Step.FIRST
        }
    }

    internal companion object {
        fun notConfirmed(r: IntentResult): Boolean = r == PlainResult.UNSENT_NOT_CONFIRMED || r == ServerResult.UNSENT_NOT_CONFIRMED
    }
}

/**
 * A sign-out or switch confirmation already open at a given step, for the screen images (ScreenImagesTest) only: the
 * drawing makes it with [TrustModel.signOutAsk] or [TrustModel.switchAsk] and walks it to the step it draws. Nothing
 * in the app provides it, so on a phone it is null and each place makes its own.
 */
internal val LocalDrawnAsk = androidx.compose.runtime.staticCompositionLocalOf<SignOutAsk?> { null }

/**
 * What a first confirmation says before anything else: the shared code's question about the backup file of a copy
 * stopped at a jump of the server's counter ([SignOutCheck.restoredLine]), as handed; nothing for any other copy.
 */
internal fun restoredLines(check: SignOutCheck?): List<UiText> = listOfNotNull(check?.restoredLine?.let { UiText.of(it) })

/** The line a copy that cannot be opened is asked with, as handed; nothing for any other check. */
internal fun unopenableLines(check: SignOutCheck?): List<CopyLine> = listOfNotNull(check?.unopenableLine)

/** The two answers over a copy that cannot be opened, in this order, as handed; nothing for any other check. */
internal fun unopenableAnswers(check: SignOutCheck?): List<CopyLine> = listOfNotNull(check?.tryAgainLabel, check?.deleteCopyLabel)

/** Whether this phone holds a login caught by autofill, readable locked and open; false when it cannot be read. */
internal fun phoneHoldsCaughtLogins(context: android.content.Context): Boolean =
    runCatching { TrustSeam.saveQueue(context).entries().isNotEmpty() }.getOrDefault(false)

/**
 * How many logins autofill caught for the account of [check] wait in [queue] ([SignOutCheck.caughtLoginsWaiting]): null
 * when the queue cannot be read now; 0 without a check.
 */
internal fun caughtLoginsWaiting(queue: io.silencelen.andvari.core.app.SaveQueueStore, check: SignOutCheck?): Int? =
    if (check == null) 0 else check.caughtLoginsWaiting(queue)

/** [caughtLoginsWaiting] in this phone's queue; null when it cannot be opened or read. */
internal fun phoneCaughtLoginsWaiting(context: android.content.Context, check: SignOutCheck?): Int? =
    runCatching { caughtLoginsWaiting(TrustSeam.saveQueue(context), check) }.getOrNull()

/**
 * The line that says where caught logins stand. Over a stopped copy (its sign-out keeps every caught login): only where
 * the backup line is there and the phone holds one ([queueHoldsEntry]), that they stay. Over any other copy the sign-out
 * deletes this account's own ([own] of them, null where that can't be told): how many are lost, or that it can't be told;
 * nothing where none of its own waits.
 */
internal fun caughtLoginsLines(check: SignOutCheck?, queueHoldsEntry: Boolean, own: Int?): List<UiText> = when {
    check == null -> emptyList()
    check.restoredStop -> if (queueHoldsEntry && restoredLines(check).isNotEmpty()) listOf(UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_KEPT)) else emptyList()
    own == null -> listOf(UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_UNKNOWN))
    own == 0 -> emptyList()
    own == 1 -> listOf(UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_ONE))
    else -> listOf(UiText.ph(Placeholder.SIGN_OUT_CAUGHT_LOGINS_LOST_MANY, own.toString()))
}

/** What "try sending them first" answered, said inside the confirmation; null when it sent everything. */
internal fun sendAnswerWords(r: SendFirstResult?): UiText? = r?.let { UiText.forResult(it, 0) }

/**
 * The shared code's lines of what the sign-out loses, in order: the count of changes not sent ([SignOutCheck.line]),
 * then the vaults kept under Recently removed that it also removes ([SignOutCheck.heldLine]). Empty when nothing is lost.
 */
internal fun lossLines(check: SignOutCheck?): List<CopyLine> = listOfNotNull(check?.line, check?.heldLine)

/**
 * The part of a first confirmation about changes not sent: the shared code's lines ([lossLines]), what sending first
 * answered, and the "try sending them first" button where it is offered. Nothing when nothing waits.
 */
@Composable
internal fun UnsentLines(ask: SignOutAsk, s: AppSnapshot) {
    val check = ask.check ?: return
    for (line in lossLines(check)) Say(UiText.of(line), color = MaterialTheme.colorScheme.error)
    sendAnswerWords(ask.sendAnswer)?.let { Say(it) }
    check.sendFirstLabel?.let { label ->
        Second(UiText.of(label), enabled = !s.busy && !ask.sending) { ask.sendFirst() }
    }
    if (ask.sending) Quiet(UiText.ph(Placeholder.WORKING))
}

/**
 * The first confirmation of a sign-out, as the current app's "Sign out of this device?" dialog: [title], then
 * [warning] where the place has one (the kept account's), then the lines about changes not sent; the sign-out button
 * and the way out. The second confirmation follows it ([SecondSignOutConfirm]).
 */
@Composable
internal fun SignOutConfirm(ask: SignOutAsk, s: AppSnapshot, title: UiText, warning: UiText?, dismiss: UiText, body: UiText? = null) {
    // The backup screen of a stopped copy opens as Settings' own export does, from here and not from inside the
    // confirmation, which closes when it is asked; what the opening answered stands under the sign-out button.
    val backup = ask.backupContent?.let { rememberTransferActions(it) }
    backup?.answer?.let { Say(UiText.Plain(it), color = MaterialTheme.colorScheme.error) }
    // A copy that cannot be opened has a question of its own; the ordinary one below is not drawn over it.
    if (ask.step == SignOutAsk.Step.FIRST && ask.check?.unopenableCopy == true) {
        UnopenableSignOutConfirm(ask, title, dismiss)
        return
    }
    when (ask.step) {
        SignOutAsk.Step.CLOSED -> Unit
        SignOutAsk.Step.FIRST -> AlertDialog(
            onDismissRequest = { ask.close() },
            title = { Say(title) },
            text = {
                // It scrolls: at the largest font the lines and "try sending them first" do not fit a phone's height.
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    // A copy stopped at a jump of the server's counter: the question about the backup file comes first,
                    // and while the vault is open the way to the backup screen right under it.
                    for (line in restoredLines(ask.check)) Say(line, color = MaterialTheme.colorScheme.error)
                    if (backup != null && ask.offersBackup) {
                        Second(UiText.ph(Placeholder.EXPORT_BACKUP), enabled = !s.busy) { ask.backupFirst { backup.export(ExportKind.BACKUP) } }
                    }
                    val context = androidx.compose.ui.platform.LocalContext.current
                    for (line in caughtLoginsLines(ask.check, phoneHoldsCaughtLogins(context), phoneCaughtLoginsWaiting(context, ask.check))) Say(line)
                    body?.let { Say(it) }
                    warning?.let { Say(it, color = MaterialTheme.colorScheme.error) }
                    UnsentLines(ask, s)
                }
            },
            confirmButton = { TextButton(onClick = { ask.confirm() }, enabled = !ask.sending) { Say(Placeholder.SIGN_OUT) } },
            dismissButton = { TextButton(onClick = { ask.close() }) { Say(dismiss) } },
        )
        SignOutAsk.Step.SECOND -> SecondSignOutConfirm(ask, dismiss) { ask.close() }
    }
}

/**
 * The first confirmation over a copy that cannot be opened: [title], the shared code's line in the error colour, and its
 * two answers (try opening it again, delete the copy), both held while the first is on its way; the way out closes it.
 * Nothing of the ordinary question is drawn: no backup is possible and no count of changes is known.
 */
@Composable
internal fun UnopenableSignOutConfirm(ask: SignOutAsk, title: UiText, dismiss: UiText) {
    AlertDialog(
        onDismissRequest = { ask.close() },
        title = { Say(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                for (line in unopenableLines(ask.check)) Say(UiText.of(line), color = MaterialTheme.colorScheme.error)
                val answers = unopenableAnswers(ask.check)
                answers.getOrNull(0)?.let { Second(UiText.of(it), enabled = !ask.trying) { ask.tryAgain() } }
                answers.getOrNull(1)?.let { Second(UiText.of(it), enabled = !ask.trying) { ask.deleteCopy() } }
            }
        },
        confirmButton = { TextButton(onClick = { ask.close() }) { Say(dismiss) } },
    )
}

/**
 * The second confirmation: its own short title (the same entry in both apps), the shared code's line again (how many
 * changes are lost, or that this phone cannot tell) with the line of the vaults kept under Recently removed it also
 * removes after it, and the one button that signs out over them. [onBack] is the way out; nothing is deleted. The
 * lines are the dialog's text, which scrolls: as the title it filled the dialog at the largest font and pushed the
 * buttons out.
 */
@Composable
internal fun SecondSignOutConfirm(ask: SignOutAsk, dismiss: UiText, onBack: () -> Unit) {
    if (ask.step != SignOutAsk.Step.SECOND) return
    val line = ask.check?.line ?: return
    val held = ask.check?.heldLine
    val large = largeFont()
    AlertDialog(
        onDismissRequest = onBack,
        title = { Say(UiText.ph(if (ask.switching) Placeholder.SWITCH_SECOND_CONFIRM else Placeholder.SIGN_OUT_SECOND_CONFIRM)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) { Say(UiText.of(line), color = MaterialTheme.colorScheme.error); held?.let { Say(UiText.of(it), color = MaterialTheme.colorScheme.error) } } },
        confirmButton = {
            val confirm = @Composable {
                TextButton(onClick = { ask.confirm() }) { Say(UiText.ph(if (ask.switching) Placeholder.SWITCH_ALL_THE_SAME else Placeholder.SIGN_OUT_ALL_THE_SAME), color = MaterialTheme.colorScheme.error) }
            }
            // At the largest font a long label beside the way out ran over it: there the two stand one above the other.
            if (large) {
                Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                    confirm()
                    TextButton(onClick = onBack) { Say(dismiss) }
                }
            } else {
                confirm()
            }
        },
        dismissButton = if (large) null else ({ TextButton(onClick = onBack) { Say(dismiss) } }),
    )
}
