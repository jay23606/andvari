package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures of the ask before a secret is shown or copied, light and dark, from the fake app interface: the dialog for
 * a show, a copy and turning the setting off, after a wrong answer, during a wait (drawn from a hand-made state: the
 * fake never sets one), the Settings row on and off, and the lock screen's notice after the fifth wrong answer.
 * Written to `app-desktop/build/desktop-screens/ask-again/<theme>-<name>.png`. Nothing here compares images.
 */
class AskAgainPicturesTest {
    private val outDir = File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens", "ask-again")

    private fun at(): Pair<FakeDesktopAppApi, TrustModel> {
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L })
        m.onSnapshot(api.snapshot)
        return api to m
    }

    /** Draws [content] at 1000 x 760. */
    private fun draw(name: String, content: @Composable () -> Unit) = drawAt(name, 1000, 760, content)

    /** As [draw], and also at the narrow window's 480 x 600 (`<theme>-<name>-480x600.png`). */
    private fun drawAlsoNarrow(name: String, content: @Composable () -> Unit) {
        draw(name, content)
        drawAt("$name-480x600", 480, 600, content)
    }

    private fun drawAt(name: String, width: Int, height: Int, content: @Composable () -> Unit) {
        outDir.mkdirs()
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val scene = ImageComposeScene(width, height, Density(1f)) {
                AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { content() } } }
            }
            try {
                var t = 0L
                repeat(4) {
                    t += 50_000_000L
                    scene.render(t)
                }
                val png = assertNotNull(scene.render(t + 50_000_000L).encodeToData(EncodedImageFormat.PNG)).bytes
                File(outDir, "${mode.storeValue}-$name.png").writeBytes(png)
            } finally {
                scene.close()
            }
        }
    }

    private fun app(m: TrustModel): @Composable () -> Unit = { TrustApp(m, null, "log") }

    @Test
    fun theAskIsDrawnInEachOfItsStates() {
        val (show, ms) = at()
        show.useSecret("item-1", SecretUse.SHOW) {}
        ms.onSnapshot(show.snapshot)
        drawAlsoNarrow("ask-show", app(ms))

        val (copy, mc) = at()
        copy.useSecret("item-1", SecretUse.CLIPBOARD_COPY) {}
        mc.onSnapshot(copy.snapshot)
        draw("ask-copy", app(mc))

        val (off, mo) = at()
        mo.setAskAgain(false)
        mo.onSnapshot(off.snapshot)
        draw("ask-setting-off", app(mo))

        val (wrong, mw) = at()
        wrong.useSecret("item-1", SecretUse.SHOW) {}
        mw.answerAsk("pw-bad".toCharArray())
        mw.onSnapshot(wrong.snapshot)
        assertTrue(mw.askWrongShown(wrong.snapshot))
        draw("ask-wrong", app(mw))

        draw("ask-wait") {
            AskPasswordDialog(SecretUse.SHOW, true, System.currentTimeMillis() + 12_000L, onCancel = {}) {}
        }

        val (on, mOn) = at()
        draw("setting-row-on") { Column(Modifier.padding(24.dp)) { SectionCard { AskAgainSetting(mOn, on.snapshot) } } }

        val (offRow, mOff) = at()
        mOff.setAskAgain(false)
        mOff.answerAsk(FakeScenes.PASSWORD.toCharArray())
        assertEquals(false, offRow.snapshot.askAgainOn)
        draw("setting-row-off") { Column(Modifier.padding(24.dp)) { SectionCard { AskAgainSetting(mOff, offRow.snapshot) } } }

        val (locked, ml) = at()
        locked.useSecret("item-1", SecretUse.SHOW) {}
        repeat(5) { ml.answerAsk("pw-bad".toCharArray()) }
        ml.onSnapshot(locked.snapshot)
        assertEquals(AppPhase.LOCKED, locked.snapshot.phase)
        drawAlsoNarrow("locked-notice", app(ml))
    }
}
