package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.OpenedInvite
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignOutCheck
import kotlinx.coroutines.Job

// No copy on this computer is deleted over changes that were not sent without the person being told how many (design
// §4.4: a sign-out deletes this computer's copy). Every place that signs an account out here
// (Settings, the lock screen, an account its server signed out and this computer kept, the invitation for another
// server, whose switch signs out) asks through one [SignOutAsk]: it reads the shared code's check when its confirmation
// opens; with changes waiting it shows how many are lost, offers to send them first, and only a second confirmation
// signs out; while locked it says that this computer cannot tell, and still asks twice; with nothing waiting the
// confirmation signs out as before.

/** What a confirmation ends with: a sign-out, or the switch to the server of an invitation, which signs out here. */
internal sealed class SignOutAct {
    object SignOut : SignOutAct()

    class Switch(val opened: OpenedInvite.OtherInstance) : SignOutAct()
}

/**
 * The state of one sign-out confirmation, from its opening to its end: the shared code's check ([check]), whether the
 * second confirmation is on show ([second]), and what the last try said inside the confirmation ([said]). [closed]
 * runs once the act is done, or for a sign-out that failed otherwise (its sentence is then said on the page).
 */
internal class SignOutAsk(private val model: TrustModel, val act: SignOutAct, private val closed: () -> Unit) {
    /** The shared code's check, read when the confirmation opens and again after every try. */
    var check: SignOutCheck? by mutableStateOf(model.api.signOutCheck())
        private set

    /** The second confirmation is on show: it alone signs out over what waits (or what this computer cannot count). */
    var second: Boolean by mutableStateOf(false)
        private set

    /** What the last try said in this confirmation ("not all could be sent", "not signed out: confirm"). */
    var said: UiText? by mutableStateOf(null)
        private set

    /** The check's line: how many changes are lost, or that this computer cannot tell. Null when nothing waits. */
    val line: UiText? get() = check?.line?.let { UiText.of(it) }

    /** The check's line of the vaults kept under Recently removed that the sign-out also removes; null when there are none. */
    val heldLine: UiText? get() = check?.heldLine?.let { UiText.of(it) }

    /**
     * The question about a backup file, where the copy is stopped at a jump of the server's change counter (the shared
     * code's [SignOutCheck.restoredLine]): first in the question's text. Null otherwise.
     */
    val restoredLine: UiText? get() = check?.restoredLine?.let { UiText.of(it) }

    /** "Try sending them first", where the shared code offers it. */
    val sendFirstLabel: UiText? get() = check?.sendFirstLabel?.let { UiText.of(it) }

    /** The copy cannot be opened (the shared code's [SignOutCheck.unopenableCopy]): the question offers trying again, and the deletion. */
    val unopenable: Boolean get() = check?.unopenableCopy == true

    /** The shared code's three lines of that question. */
    val unopenableLine: UiText? get() = check?.unopenableLine?.let { UiText.of(it) }
    val tryAgainLabel: UiText? get() = check?.tryAgainLabel?.let { UiText.of(it) }
    val deleteCopyLabel: UiText? get() = check?.deleteCopyLabel?.let { UiText.of(it) }

    /** The answer of this question that is on its way; the answers wait for it, whichever way it ends. */
    private var answer: Job? by mutableStateOf(null)

    /** An answer is on its way: another press does nothing. */
    val answering: Boolean get() = answer?.isActive == true

    /** Read the check again (the page changed under the confirmation: a lock, a sync). */
    fun reread() {
        check = model.api.signOutCheck()
        if (check?.needsConfirmation != true || check?.unopenableCopy == true) second = false
    }

    /**
     * The first answer over a copy that cannot be opened. Where the shared code says that the unlock is the try
     * ([SignOutCheck.unlockTriesAgain]), the question closes and nothing else happens; otherwise the opening is tried
     * again: done closes the question, a failure leaves it as it stands, a stale check shows the new one.
     */
    fun tryAgain() {
        if (answering) return
        val c = check ?: return
        if (c.unlockTriesAgain) return closed()
        said = null
        track(model.runSaying({ tryOpeningAgain(c) }, { null }) { r ->
            if (leftOut) return@runSaying
            if (r === PlainResult.DONE) closed() else reread()
        })
    }

    /** The second answer over a copy that cannot be opened: the confirmed sign-out of the check on show, which deletes the copy. */
    fun deleteCopy() {
        if (answering) return
        val c = check ?: return
        said = null
        track(go(c))
    }

    /** The way out of the question over a copy that cannot be opened: it closes, and an answer still on its way opens nothing. */
    fun leave() {
        leftOut = true
        closed()
    }

    private var leftOut = false

    private fun track(job: Job) {
        answer = job
        job.invokeOnCompletion { if (answer === job) answer = null }
    }

    /**
     * The first confirmation's main button: over what waits, it opens the second confirmation; otherwise it signs out.
     * Where the check asks only about a stopped copy (its backup line, no count's line), this question was that
     * confirmation: it signs out (or switches) over the check on show.
     */
    fun proceed() {
        said = null
        val c = check
        if (c?.needsConfirmation == true) {
            if (c.restoredLine != null && c.line == null && c.heldLine == null) {
                go(c)
                return
            }
            second = true
            return
        }
        go(null)
    }

    /** Back from the second confirmation to the first (the switch's way out there: its window stays). */
    fun back() {
        second = false
    }

    /** The second confirmation's button: signs out (or switches) over the check on show. */
    fun confirmLoss() {
        val c = check
        go(c)
    }

    /** "Try sending them first": a sync of what waits, then the check is read again and shown. Nothing is deleted. */
    fun sendFirst() {
        val c = check ?: return
        said = null
        model.runSaying({ sendBeforeSignOut(c) }, { null }) { r ->
            reread()
            second = false
            said = UiText.forResult(r, model.api.retryAfterSeconds())
        }
    }

    private fun go(confirmed: SignOutCheck?): Job =
        when (act) {
            SignOutAct.SignOut -> model.signOut(confirmed) { answered(it, it === PlainResult.UNSENT_NOT_CONFIRMED) }
            is SignOutAct.Switch -> model.switchInstance(act.opened, confirmed) { answered(it, it === ServerResult.UNSENT_NOT_CONFIRMED) }
        }

    /**
     * The shared code refused because the check no longer holds (more changes, a lock): the new check is shown in the
     * first confirmation with the refusal's sentence, and the person decides again. Done, or a sign-out that failed
     * otherwise, puts the confirmation away; a switch the other server did not answer stays in its window, where it is said.
     */
    private fun answered(r: IntentResult, unconfirmed: Boolean) {
        if (unconfirmed) {
            reread()
            second = false
            said = unconfirmedLine(act)
            return
        }
        second = false
        if (r.done || act == SignOutAct.SignOut) closed()
    }
}

/**
 * The shared code refused because the check no longer holds: for a sign-out its own sentence; for a switch to another
 * server a line of its own (the shared sentence says "signed in" and "signing out", and the person asked to switch).
 */
internal fun unconfirmedLine(act: SignOutAct): UiText = when (act) {
    SignOutAct.SignOut -> UiText.of(CopyKey.UNSENT_NOT_CONFIRMED)
    is SignOutAct.Switch -> UiText.ph(Placeholder.SWITCH_UNSENT_NOT_CONFIRMED)
}

/**
 * What a first sign-out question says of its check, in the order it is drawn: the backup line of a stopped copy first
 * ([RestoredStopAsk]), then the count's line, the line of the vaults kept under Recently removed, and what the last try
 * said ([UnsentLines]).
 */
internal fun firstQuestionLines(ask: SignOutAsk): List<UiText> = listOfNotNull(ask.restoredLine, ask.line, ask.heldLine, ask.said)

/**
 * The way to the backup screen is offered in a first sign-out question: where the copy is stopped (its backup line is
 * set) and the vault is open, so that the backup can be made from it. While locked the way out returns to the lock
 * screen, whose unlock leads to Settings and its "Vault backup".
 */
internal fun backupOffered(model: TrustModel, ask: SignOutAsk): Boolean = ask.restoredLine != null && model.content.value != null

/**
 * A stopped copy's backup line, first in a first sign-out question's text, and right under it, where [backupOffered],
 * the way to the backup screen: it puts the question away ([leave]), deletes nothing, and opens the backup's panel as
 * Settings' "Vault backup" does ([TrustModel.openBackup]). Nothing where the copy is not stopped.
 */
@Composable
internal fun RestoredStopAsk(model: TrustModel, ask: SignOutAsk, s: AppSnapshot, leave: () -> Unit) {
    val line = ask.restoredLine ?: return
    // Read so that a lock (the content gone) or an unlock draws the question again.
    model.content.collectAsState().value
    Say(line, color = MaterialTheme.colorScheme.error)
    if (backupOffered(model, ask)) {
        Second(UiText.ph(Placeholder.EXPORT_BACKUP), enabled = !s.busy) {
            leave()
            model.openBackup()
        }
    }
}

/** The check's line, its line of the vaults kept under Recently removed, and what the last try said, in the error tone, inside a confirmation. */
@Composable
internal fun UnsentLines(ask: SignOutAsk) {
    ask.line?.let { Say(it, color = MaterialTheme.colorScheme.error) }
    ask.heldLine?.let { Say(it, color = MaterialTheme.colorScheme.error) }
    ask.said?.let { Say(it, color = MaterialTheme.colorScheme.error) }
}

/**
 * The sign-out question over a copy of the account that cannot be opened, and so cannot be backed up first: the shared
 * code's line says so, and its two answers stand beside the way out, which comes first and is never disabled. The first
 * answer tries the opening again, the second deletes the copy; neither is available while an answer is on its way.
 */
@Composable
internal fun UnopenableCopyQuestion(ask: SignOutAsk, model: TrustModel, kept: MasterPasswordPrompt?, s: AppSnapshot) {
    AlertDialog(
        onDismissRequest = ask::leave,
        title = { Say(Placeholder.SIGN_OUT_CONFIRM) },
        text = {
            Column {
                if (kept != null) {
                    kept.email?.let { Say(UiText.Plain(it)) }
                    InstanceName(kept.instance, MaterialTheme.typography.bodyMedium)
                }
                ask.unopenableLine?.let { Say(it, color = MaterialTheme.colorScheme.error) }
                ask.said?.let { Say(it, color = MaterialTheme.colorScheme.error) }
                UnfinishedRestoreLine(model)
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f, fill = false)) { DialogButton(UiText.ph(Placeholder.STAY_SIGNED_IN), onClick = ask::leave) }
                ask.tryAgainLabel?.let { Box(Modifier.weight(1f, fill = false)) { DialogButton(it, enabled = !s.busy && !ask.answering) { ask.tryAgain() } } }
                ask.deleteCopyLabel?.let { Box(Modifier.weight(1f, fill = false)) { DialogButton(it, enabled = !s.busy && !ask.answering) { ask.deleteCopy() } } }
            }
        },
    )
}

/**
 * A confirmation's buttons in one row, in this order: the way out, "try sending them first" where it is offered, then
 * the main action. They stand in one row of their own, not in the dialog's two button slots: the dialog stacks those
 * with the main action on top once a label is too long for one line (seen on the display), and the way out must come
 * first however long the words are. Each button shares the row's width and wraps its own words.
 */
@Composable
internal fun ConfirmationButtons(wayOut: UiText, onWayOut: () -> Unit, ask: SignOutAsk?, s: AppSnapshot, main: UiText, onMain: () -> Unit) {
    Row(horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f, fill = false)) { DialogButton(wayOut, onClick = onWayOut) }
        ask?.sendFirstLabel?.let { Box(Modifier.weight(1f, fill = false)) { DialogButton(it, enabled = !s.busy) { ask.sendFirst() } } }
        Box(Modifier.weight(1f, fill = false)) { DialogButton(main, enabled = !s.busy, onClick = onMain) }
    }
}

/**
 * The second confirmation, in the same window style: its title, the check's line again, then the way out first and
 * the one button that signs out (or switches) over what is lost.
 */
@Composable
internal fun SecondConfirmation(ask: SignOutAsk, s: AppSnapshot, close: () -> Unit) {
    val switch = ask.act is SignOutAct.Switch
    AlertDialog(
        onDismissRequest = close,
        title = { Say(UiText.ph(if (switch) Placeholder.SWITCH_SECOND_CONFIRM else Placeholder.SIGN_OUT_SECOND_CONFIRM), style = MaterialTheme.typography.titleMedium) },
        text = { Column { UnsentLines(ask) } },
        confirmButton = {
            ConfirmationButtons(
                // Sending first is offered in the first confirmation; this one only goes on or goes back.
                if (switch) UiText.of(CopyKey.CANCEL) else UiText.ph(Placeholder.STAY_SIGNED_IN), close, null, s,
                UiText.ph(if (switch) Placeholder.SWITCH_ALL_THE_SAME else Placeholder.SIGN_OUT_ALL_THE_SAME),
            ) { ask.confirmLoss() }
        },
    )
}
