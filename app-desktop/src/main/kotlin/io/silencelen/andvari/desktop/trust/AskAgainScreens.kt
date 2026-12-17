package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.delay

// ---- the ask before a secret is shown or copied ----

/** The ask's title by its use. A fill has none, as the desktop never asks for one. */
internal fun askTitle(use: SecretUse): UiText? = when (use) {
    SecretUse.SHOW -> UiText.ph(Placeholder.ASK_TITLE_SHOW)
    SecretUse.CLIPBOARD_COPY -> UiText.ph(Placeholder.ASK_TITLE_COPY)
    SecretUse.SETTING_OFF -> UiText.ph(Placeholder.ASK_TITLE_SETTING_OFF)
    SecretUse.FILL -> null
}

/** The ask's title: the export's own for the ask before an export ([forExport], the engine's mark), else its use's. */
internal fun askTitleFor(use: SecretUse, forExport: Boolean): UiText? =
    if (forExport) UiText.ph(Placeholder.ASK_TITLE_EXPORT) else askTitle(use)

/** The line under the title: none where the ask's yes opens no 30 seconds ([opensGrace], the engine's mark), else its use's. */
internal fun askLineFor(use: SecretUse, opensGrace: Boolean): UiText? = if (opensGrace) askLine(use) else null

/** Whether this dialog draws the ask for [use]: every use but a fill, which the desktop never asks for. */
internal fun askDrawnHere(use: SecretUse): Boolean = use != SecretUse.FILL

/** The quiet line under the title, for showing and copying: one yes covers the next 30 seconds. Nothing for turning the ask off. */
internal fun askLine(use: SecretUse): UiText? = when (use) {
    SecretUse.SHOW, SecretUse.CLIPBOARD_COPY -> UiText.ph(Placeholder.ASK_LINE)
    else -> null
}

/** The whole seconds left before an answer is taken again, rounded up; null when there is no wait or it has passed. */
internal fun askWaitSeconds(waitUntilMs: Long?, nowMs: Long): Long? {
    val until = waitUntilMs ?: return null
    if (until <= nowMs) return null
    return (until - nowMs + 999L) / 1000L
}

/** The wait's line, which stands in place of the wrong-password line while it lasts. */
internal fun askWaitLine(seconds: Long): UiText =
    if (seconds == 1L) UiText.ph(Placeholder.ASK_WAIT_ONE) else UiText.ph(Placeholder.ASK_WAIT, seconds.toString())

/**
 * How the line under the field is announced to a screen reader: the wrong-password line at once; the wait's line once,
 * in the second the wait starts ([waitFirst], its seconds when it began), and not again at each tick of its count; null
 * for no announcement. The mark is the same semantics the Android app gives; how far the desktop toolkit hands a live
 * region on to the platform's screen reader is the toolkit's.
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

/** The explanation under the Settings row: the ask on the desktop takes the master password. */
internal fun askSettingExplanation(): UiText = UiText.ph(Placeholder.ASK_SETTING_LINE_MASTER)

/** Settings has the row only where the app interface carries the ask. */
internal fun askAgainRowShown(model: TrustModel): Boolean = model.askAgain != null

/** The ask on show in [s], over the open vault; nothing where the app interface has no ask or none is on show. */
@Composable
internal fun AskAgainDialog(model: TrustModel, s: AppSnapshot) {
    if (model.askAgain == null) return
    val ask = s.ask as? AskState.Asking ?: return
    AskPasswordDialog(
        ask.use, model.askWrongShown(s), ask.waitUntilMs, forExport = ask.forExport, opensGrace = ask.opensGrace,
        onCancel = { model.cancelAsk() },
    ) { model.answerAsk(it) }
}

/**
 * The ask by master password, in the leave question's dialog form: the title, the quiet line under it, the field with
 * its eye, the wrong-password line (or, during a wait, the wait's line) in the error colour, then Cancel and Confirm.
 * Enter confirms and Escape cancels. The typed text lives only while the dialog is on show and is emptied when it is
 * handed over. The field has the keyboard's focus when the dialog opens. [forExport] and [opensGrace]: the engine's
 * marks of the ask, the export's own title and no line where its yes opens no 30 seconds.
 */
@Composable
internal fun AskPasswordDialog(
    use: SecretUse,
    wrong: Boolean,
    waitUntilMs: Long?,
    forExport: Boolean = false,
    opensGrace: Boolean = true,
    onCancel: () -> Unit,
    onConfirm: (CharArray) -> Unit,
) {
    if (!askDrawnHere(use)) return
    val title = askTitleFor(use, forExport)
    var typed by remember(use) { mutableStateOf("") }
    val field = remember { FocusRequester() }
    LaunchedEffect(use) { field.requestFocus() }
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
                askLineFor(use, opensGrace)?.let {
                    Say(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Gap(16)
                }
                Box(Modifier.focusRequester(field)) { SecretField(UiText.ph(Placeholder.ASK_PASSWORD_FIELD), typed, onEnter = { confirm() }) { typed = it } }
                when {
                    waitLeft != null -> Say(askWaitLine(waitLeft), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)
                    wrong -> Say(UiText.ph(Placeholder.ASK_WRONG_ANSWER), Modifier.askLive(live), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        // The way out comes first and is the dialog's dismiss.
        dismissButton = { DialogButton(UiText.of(CopyKey.CANCEL), onClick = onCancel) },
        confirmButton = { DialogButton(UiText.ph(Placeholder.ASK_CONFIRM), enabled = typed.isNotEmpty() && waitLeft == null, onClick = confirm) },
    )
}

/** The Settings switch row and its explanation, on by default; turning it off goes through the ask. */
@Composable
internal fun AskAgainSetting(model: TrustModel, s: AppSnapshot) {
    if (!askAgainRowShown(model)) return
    Tick(UiText.ph(Placeholder.ASK_SETTING_ROW), s.askAgainOn, enabled = !s.busy) { model.setAskAgain(it) }
    Quiet(askSettingExplanation())
}
