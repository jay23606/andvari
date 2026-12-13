package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The new recovery key's step in its own shape, walked with the keyboard from nothing focused: the line, the
 * fingerprint field, the statement field of two lines, the slot for what the step says, the stop press just above the
 * buttons, then Cancel and Next. Tab walks them in that order and Shift+Tab walks back, because the statement field
 * passes Tab and Shift+Tab on instead of typing a tab.
 */
class RecoveryKeyStepWalkTest {
    @Test
    fun tabWalksTheFieldsThenThePressThenCancelAndNext() {
        assertEquals(listOf("fingerprint", "statement", "stop", "cancel", "next", "fingerprint"), walk(List(6) { false }) { Step(nextOn = true) })
    }

    @Test
    fun withNextDimmedTabStillComesToThePressAfterTheFields() {
        assertEquals(listOf("fingerprint", "statement", "stop", "cancel", "fingerprint"), walk(List(5) { false }) { Step(nextOn = false) })
    }

    @Test
    fun shiftTabFromCancelComesBackToThePressThenTheFields() {
        assertEquals(
            listOf("fingerprint", "statement", "stop", "cancel", "stop", "statement", "fingerprint"),
            walk(List(4) { false } + List(3) { true }) { Step(nextOn = false) },
        )
    }

    /** The step's frame and body as drawn while the card names a key; the words of the press and buttons are short names. */
    @Composable
    private fun Step(nextOn: Boolean) {
        AlertDialog(
            onDismissRequest = {},
            title = { Say(UiText.Plain("title"), style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(Modifier.widthIn(min = 320.dp, max = 560.dp).verticalScroll(rememberScrollState())) {
                    Say(UiText.Plain("line"))
                    Box(seen("fingerprint")) { Field(UiText.ph(Placeholder.OP_RECOVERY_FP), "", mono = true) {} }
                    Box(seen("statement")) { StatementField("") {} }
                    Box(Modifier.fillMaxWidth().height(72.dp).verticalScroll(rememberScrollState())) {}
                    Quieter(UiText.Plain("stop")) {}
                }
            },
            dismissButton = { DialogButton(UiText.Plain("cancel")) {} },
            confirmButton = { DialogButton(UiText.Plain("next"), enabled = nextOn) {} },
        )
    }

    /** A field has no focus mark; this writes its name to the walk each time the focus comes into it. */
    @Composable
    private fun seen(name: String): Modifier {
        val log = LocalFocusLog.current
        var inside = false
        return Modifier.onFocusChanged { f ->
            if (f.hasFocus && !inside) log?.add(name)
            inside = f.hasFocus
        }
    }

    /** The name of each control the focus reaches, pressing Tab (false) or Shift+Tab (true) for each of [keys] from nothing focused. */
    @OptIn(InternalComposeUiApi::class)
    private fun walk(keys: List<Boolean>, content: @Composable () -> Unit): List<String> {
        val log = ArrayList<String>()
        val scene = ImageComposeScene(900, 1400, Density(1f)) {
            CompositionLocalProvider(LocalFocusLog provides log) { MaterialTheme { Surface { content() } } }
        }
        try {
            var t = 0L
            scene.render(t)
            for (shift in keys) {
                scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyDown, isShiftPressed = shift))
                scene.sendKeyEvent(KeyEvent(Key.Tab, KeyEventType.KeyUp, isShiftPressed = shift))
                t += 50_000_000L
                scene.render(t)
            }
        } finally {
            scene.close()
        }
        return log
    }
}
