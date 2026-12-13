package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.content.ContentCapture
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.autofill.AppFillGate
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The tones of the lines in the list of logins from autofill to check, as the phone draws them. An app's update step
 * says in plain ink (the colour of the step's own title, at the body size) what it asks and that andvari cannot confirm
 * the app; its title stays large and its package stays small and quiet beneath the app's name. An ordinary capture's
 * line saying what it would replace stays small and quiet. Read from each line's own layout, in the light and the dark
 * theme, from the list drawn over a vault whose queue holds one capture of each kind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class PendingSaveToneTest {
    /** The fake app interface with [own] as its open vault's content. */
    private class WithContent(private val inner: FakeAppApi, private val own: VaultContent) : AppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
    }

    /**
     * The words the Material library looks up are not compiled into this module's unit tests: an empty text here. Nor is
     * the drawn name of the vault's top bar: a blank picture of one pixel stands in for it, so the open vault can be drawn.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()

            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                if (id != R.drawable.andvari_wordmark) return super.getValue(id, outValue, resolveRefs)
                outValue.type = TypedValue.TYPE_STRING
                outValue.string = "res/drawable/andvari_wordmark.png"
            }

            override fun getDrawable(id: Int, theme: Resources.Theme?): Drawable =
                if (id == R.drawable.andvari_wordmark) BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) else super.getDrawable(id, theme)
        }

        override fun getResources(): Resources = words
    }

    private class Drawn(val nodes: List<SemanticsNode>, val quiet: Color, val body: TextStyle, val small: TextStyle, val large: TextStyle)

    /** Runs the main thread's frames for about two seconds. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun ok(r: ActionResult) = assertEquals(ActionResult.Ok, r, "bed: the queue is read")

    /**
     * A vault holding a bank app's login and a web login, its queue holding a new password typed in the bank app (sealed
     * with the gate's verdict that asks) and a new password for the web login caught before it was last changed. Both
     * wait in the list.
     */
    private fun bed(): Pair<VaultContent, List<PendingSaveView>> {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val c = FakeVaultContent(crypto, queue)
        val vault = FakeVaultContent.PERSONAL_VAULT_ID
        c.seedLogin(vault, "Example Bank", "ada@example.com", "pw-a1", "androidapp://com.example.bank")
        ok(runBlocking { c.readSaveQueue() })
        val caughtEarlier = c.nowMs - 60_000
        c.seedLogin(vault, "Book club", "ada", "pw-b1", "https://club.example")
        c.nowMs += 60_000
        ContentCapture.queue(
            queue, crypto, "androidapp://com.example.bank", "ada@example.com", "pw-a2", c.nowMs,
            ContentCapture.AppAtSave(AppFillGate.Verdict.CONFIRM, "Example Bank"),
        )
        ContentCapture.queue(queue, crypto, "https://club.example", "ada", "pw-b2", caughtEarlier)
        ok(runBlocking { c.readSaveQueue() })
        val listed = c.state.pendingSaves
        assertEquals(2, listed.size, "bed: both captures wait in the list: $listed")
        assertNotNull(listed.singleOrNull { it.app != null }, "bed: the app's capture is the update step")
        assertNotNull(listed.singleOrNull { it.app == null && it.replaces != null }, "bed: the web capture would replace a saved password")
        return c to listed
    }

    private fun draw(dark: Boolean, c: VaultContent): Drawn {
        if (dark) RuntimeEnvironment.setQualifiers("+night")
        val api = WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        var quiet: Color? = null
        var body: TextStyle? = null
        var small: TextStyle? = null
        var large: TextStyle? = null
        var root: RootForTest? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            root = LocalView.current as? RootForTest
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                AndvariTheme {
                    quiet = MaterialTheme.colorScheme.onSurfaceVariant
                    body = MaterialTheme.typography.bodyMedium
                    small = MaterialTheme.typography.bodySmall
                    large = MaterialTheme.typography.bodyLarge
                    Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} }
                }
            }
        }
        settle()
        val nodes = assertNotNull(root, "the window composed").semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        return Drawn(nodes, assertNotNull(quiet), assertNotNull(body), assertNotNull(small), assertNotNull(large))
    }

    private fun says(n: SemanticsNode) = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(ZWSP, "")

    /** The style [line] is drawn in: found once among the drawn texts, read from its own layout. */
    private fun Drawn.style(line: UiText, theme: String): TextStyle {
        val words = line.shown().replace(ZWSP, "")
        val found = nodes.filter { says(it) == words }
        assertEquals(1, found.size, "$theme: \"$words\" drawn once: ${nodes.map(::says).filter { it.isNotEmpty() }}")
        val layouts = ArrayList<TextLayoutResult>()
        val read = assertNotNull(found.single().config.getOrNull(SemanticsActions.GetTextLayoutResult), "$theme: a laid-out line").action
        assertEquals(true, read?.invoke(layouts), "$theme: the line's layout was read")
        return layouts.single().layoutInput.style
    }

    private fun placeholderOf(line: UiText): Placeholder? = (line as? UiText.Ph)?.placeholder

    private fun checkTones(dark: Boolean) {
        val theme = if (dark) "dark" else "light"
        val (c, listed) = bed()
        val d = draw(dark, c)
        val step = pendingSaveLines(listed.single { it.app != null })
        val ordinary = pendingSaveLines(listed.single { it.app == null })
        fun stepLine(p: Placeholder) = assertNotNull(step.singleOrNull { placeholderOf(it) == p }, "$theme: the step draws ${p.name}: ${step.map { it.shown() }}")

        val title = d.style(stepLine(Placeholder.APP_UPDATE_TITLE), theme)
        val ink = title.color
        assertTrue(ink.isSpecified, "$theme: the title has a colour")
        assertNotEquals(d.quiet, ink, "$theme: the title is not in the quiet colour")
        assertEquals(d.large.fontSize, title.fontSize, "$theme: the title is at the large body size")

        for (p in listOf(Placeholder.APP_UPDATE_LINE, Placeholder.APP_UPDATE_NOT_VERIFIED)) {
            val style = d.style(stepLine(p), theme)
            assertEquals(ink, style.color, "$theme: ${p.name} is in plain ink, the title's colour, not the quiet one")
            assertEquals(d.body.fontSize, style.fontSize, "$theme: ${p.name} is at the body size")
        }

        val pkg = assertNotNull(step.singleOrNull { it is UiText.Plain && it.text == "com.example.bank" }, "$theme: the package beneath: ${step.map { it.shown() }}")
        val pkgStyle = d.style(pkg, theme)
        assertEquals(d.quiet, pkgStyle.color, "$theme: the package is quiet")
        assertEquals(d.small.fontSize, pkgStyle.fontSize, "$theme: the package is small")

        val replaces = assertNotNull(ordinary.singleOrNull { placeholderOf(it) == Placeholder.PENDING_SAVE_REPLACES }, "$theme: the ordinary capture says what it replaces")
        val replacesStyle = d.style(replaces, theme)
        assertEquals(d.quiet, replacesStyle.color, "$theme: an ordinary capture's replace line stays quiet")
        assertEquals(d.small.fontSize, replacesStyle.fontSize, "$theme: an ordinary capture's replace line stays small")
    }

    @Test
    fun inTheLightThemeTheUpdateStepSpeaksInPlainInkAndAnOrdinaryReplaceLineStaysQuiet() = checkTones(dark = false)

    @Test
    fun inTheDarkThemeTheUpdateStepSpeaksInPlainInkAndAnOrdinaryReplaceLineStaysQuiet() = checkTones(dark = true)

    private companion object {
        val ZWSP: String = Char(0x200B).toString()
    }
}
