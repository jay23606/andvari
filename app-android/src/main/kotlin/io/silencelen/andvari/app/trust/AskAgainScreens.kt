package io.silencelen.andvari.app.trust

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.silencelen.andvari.app.SecretField
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.delay

// ---- the ask before a secret is shown or copied ----

/** The ask's title by its use: showing, copying, filling (asked outside the 30 seconds too) and turning the ask off. */
internal fun askTitle(use: SecretUse): UiText? = when (use) {
    SecretUse.SHOW -> UiText.ph(Placeholder.ASK_TITLE_SHOW)
    SecretUse.CLIPBOARD_COPY -> UiText.ph(Placeholder.ASK_TITLE_COPY)
    SecretUse.FILL -> UiText.ph(Placeholder.ASK_TITLE_FILL)
    SecretUse.SETTING_OFF -> UiText.ph(Placeholder.ASK_TITLE_SETTING_OFF)
}

/**
 * The ask's title: its own when it is the ask to turn the fingerprint ask on ([turnsOnFingerprint], whatever its use),
 * the export's own when it is the ask before an export ([forExport], the engine's mark), else the title of its use.
 */
internal fun askTitleFor(use: SecretUse, turnsOnFingerprint: Boolean, forExport: Boolean = false): UiText? = when {
    turnsOnFingerprint -> UiText.ph(Placeholder.ASK_TITLE_SETTING_ON)
    forExport -> UiText.ph(Placeholder.ASK_TITLE_EXPORT)
    else -> askTitle(use)
}

/**
 * The line under the title: none for the ask to turn the fingerprint ask on, and none for an ask whose yes opens no 30
 * seconds ([opensGrace], the engine's mark: false for an export's ask); else the line of its use.
 */
internal fun askLineFor(use: SecretUse, turnsOnFingerprint: Boolean, opensGrace: Boolean = true): UiText? =
    if (turnsOnFingerprint || !opensGrace) null else askLine(use)

/** Whether the dialog over the open vault draws the ask for [use]: every use but a fill, which the autofill window asks for. */
internal fun askDrawnHere(use: SecretUse): Boolean = use != SecretUse.FILL

/** The quiet line under the title, for showing, copying and filling: one yes covers the next 30 seconds. Nothing for turning the ask off. */
internal fun askLine(use: SecretUse): UiText? = when (use) {
    SecretUse.SHOW, SecretUse.CLIPBOARD_COPY, SecretUse.FILL -> UiText.ph(Placeholder.ASK_LINE)
    else -> null
}

/** The whole seconds left before an answer is taken again, rounded up; null when there is no wait or it has passed. */
internal fun askWaitSeconds(waitUntilMs: Long?, nowMs: Long): Long? {
    val until = waitUntilMs ?: return null
    if (until <= nowMs) return null
    return (until - nowMs + 999L) / 1000L
}

/** The wait's line, which stands in place of the wrong-password line while it lasts. */
internal fun askWaitLine(seconds: Long): UiText = counted(seconds, Placeholder.ASK_WAIT, Placeholder.ASK_WAIT_ONE)

/**
 * How the line under the field is announced to a screen reader: the wrong-password line at once, as the app's other
 * wrong-password lines are; the wait's line once, in the second the wait starts ([waitFirst], its seconds when it
 * began), and not again at each tick of its count; null for no announcement.
 */
internal fun askLineLive(wrong: Boolean, waitLeft: Long?, waitFirst: Long?): LiveRegionMode? = when {
    waitLeft != null -> if (waitLeft == waitFirst) LiveRegionMode.Assertive else null
    wrong -> LiveRegionMode.Assertive
    else -> null
}

/** Marks a line as a live region of [mode]; no mark for null. */
internal fun Modifier.askLive(mode: LiveRegionMode?): Modifier = if (mode == null) this else semantics { liveRegion = mode }

/** The lock screen's line for why the ask locked the vault; null when it did not. */
internal fun askNoticeLine(notice: AskNotice?): UiText? = when (notice) {
    AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS -> UiText.ph(Placeholder.ASK_LOCKED_WRONG)
    null -> null
}

/** The explanation under the Settings row: the ask on this phone takes the master password. */
internal fun askSettingExplanation(): UiText = UiText.ph(Placeholder.ASK_SETTING_LINE_MASTER)

/** Settings has the row only where the app interface carries the ask. */
internal fun askAgainRowShown(model: TrustModel): Boolean = model.askAgain != null

/**
 * The ask on show in [s], over the open vault; nothing where the app interface has no ask or none is on show, and
 * nothing for a fill, which the autofill window asks for.
 */
@Composable
internal fun AskAgainDialog(model: TrustModel, s: AppSnapshot) {
    if (model.askAgain == null) return
    val ask = s.ask as? AskState.Asking ?: return
    if (!askDrawnHere(ask.use)) return
    val fingerprint by model.fingerprint.state.collectAsState()
    // While the fingerprint prompt is up, the master password dialog waits behind it.
    if (fingerprint.promptUp) return
    AskPasswordDialog(
        ask.use, model.askWrongShown(s), ask.waitUntilMs, turnsOnFingerprint = ask.turnsOnFingerprint, keyGone = fingerprint.keyGone,
        forExport = ask.forExport, opensGrace = ask.opensGrace,
        onCancel = { model.cancelAsk() },
    ) { model.answerAsk(it) }
}

/**
 * The ask by master password, in the leave question's dialog form: the title, the quiet line under it, the field with
 * its eye, the wrong-password line (or, during a wait, the wait's line) in the error colour, then Cancel and Confirm.
 * The typed text lives only while the dialog is on show, never in saved state, and is emptied when it is handed over.
 * The field has the focus when the dialog opens, and the keyboard opens with it. [turnsOnFingerprint]: the ask to turn
 * the fingerprint ask on, under its own title and with no line. [keyGone]: the fingerprint key of this ask is gone, which
 * its first line says. [forExport] and [opensGrace]: the engine's marks of the ask, the export's own title and no line
 * where its yes opens no 30 seconds.
 */
@Composable
internal fun AskPasswordDialog(
    use: SecretUse,
    wrong: Boolean,
    waitUntilMs: Long?,
    turnsOnFingerprint: Boolean = false,
    keyGone: Boolean = false,
    forExport: Boolean = false,
    opensGrace: Boolean = true,
    onCancel: () -> Unit,
    onConfirm: (CharArray) -> Unit,
) {
    val title = askTitleFor(use, turnsOnFingerprint, forExport)
    var typed by remember(use) { mutableStateOf("") }
    val field = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(use) {
        field.requestFocus()
        keyboard?.show()
    }
    var now by remember(waitUntilMs) { mutableStateOf(System.currentTimeMillis()) }
    val waitFirst = remember(waitUntilMs) { askWaitSeconds(waitUntilMs, now) }
    LaunchedEffect(waitUntilMs) {
        now = System.currentTimeMillis()
        while (waitUntilMs != null && now < waitUntilMs) {
            delay(250L)
            now = System.currentTimeMillis()
        }
    }
    val waitLeft = askWaitSeconds(waitUntilMs, now)
    val live = askLineLive(wrong, waitLeft, waitFirst)
    val confirm: () -> Unit = {
        if (typed.isNotEmpty() && waitLeft == null) {
            val chars = typed.toCharArray()
            typed = ""
            onConfirm(chars)
        }
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = if (title != null) { { Say(title) } } else null,
        text = {
            Column {
                if (keyGone) {
                    Say(UiText.ph(Placeholder.ASK_KEY_GONE), style = MaterialTheme.typography.bodyMedium)
                    Gap(12)
                }
                askLineFor(use, turnsOnFingerprint, opensGrace)?.let {
                    Say(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap(16)
                }
                Box(Modifier.focusRequester(field)) { SecretField(UiText.ph(Placeholder.ASK_PASSWORD_FIELD).shown(), typed, onDone = { confirm() }) { typed = it } }
                when {
                    waitLeft != null -> Say(askWaitLine(waitLeft), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)
                    wrong -> Say(UiText.ph(Placeholder.ASK_WRONG_ANSWER), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = { TextButton(onClick = confirm, enabled = typed.isNotEmpty() && waitLeft == null) { Say(Placeholder.ASK_CONFIRM) } },
        dismissButton = { TextButton(onClick = onCancel) { Say(CopyKey.CANCEL) } },
    )
}

/** The Settings switch row and its explanation, on by default; turning it off goes through the ask. */
@Composable
internal fun AskAgainSetting(model: TrustModel, s: AppSnapshot) {
    if (!askAgainRowShown(model)) return
    Gap()
    Row(
        Modifier.fillMaxWidth().toggleable(value = s.askAgainOn, enabled = !s.busy, role = Role.Switch, onValueChange = { model.setAskAgain(it) }),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Say(UiText.ph(Placeholder.ASK_SETTING_ROW), Modifier.weight(1f))
        Switch(checked = s.askAgainOn, onCheckedChange = null, enabled = !s.busy)
    }
    Quiet(askSettingExplanation())
}
