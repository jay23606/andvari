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
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * An app's package in the list of logins from autofill to check breaks only right before one of its dots, never inside
 * one of its dotted parts, at the largest text on a 360 dp phone: on the row's first line (the package and the user
 * name) and on the package beneath the app's name. Read from each line's own layout, with real text measuring, over a
 * vault whose queue holds an update step from an app with a long package. What is read aloud is the line as it is,
 * with no break mark in it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h8000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PendingSavePackageBreaksTest {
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

    /** Runs the main thread's frames for about two seconds. */
    private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

    private fun ok(r: ActionResult) = assertEquals(ActionResult.Ok, r, "bed: the queue is read")

    /** A vault holding a login of an app with a long package and a long label, its queue holding a new password typed in that app. */
    private fun bed(): Pair<VaultContent, PendingSaveView> {
        val crypto = createCryptoProvider()
        val queue = InMemorySaveQueue()
        val c = FakeVaultContent(crypto, queue)
        ok(runBlocking { c.readSaveQueue() })
        c.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, LONG_LOGIN, LONG_USER, "pw-a1", "androidapp://$LONG_APP")
        c.nowMs += 60_000
        ContentCapture.queue(queue, crypto, "androidapp://$LONG_APP", LONG_USER, "pw-a2", c.nowMs, ContentCapture.AppAtSave(AppFillGate.Verdict.CONFIRM, LONG_LABEL))
        ok(runBlocking { c.readSaveQueue() })
        val p = assertNotNull(c.state.pendingSaves.singleOrNull(), "bed: one capture waits: ${c.state.pendingSaves}")
        assertNotNull(p.app, "bed: the capture is the update step")
        assertEquals(LONG_APP, p.host, "bed: the row's first line starts with the package")
        return c to p
    }

    /** Every text node of the vault's list, drawn at twice the text size. */
    private fun draw(c: VaultContent): List<SemanticsNode> {
        val api = WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        var root: RootForTest? = null
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        val density = activity.resources.displayMetrics.density
        activity.setContent {
            root = LocalView.current as? RootForTest
            CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity), LocalDensity provides Density(density, 2f)) {
                AndvariTheme {
                    Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} }
                }
            }
        }
        settle()
        return assertNotNull(root, "the window composed").semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
    }

    private fun spoken(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }

    /** The node whose words, without break marks, are [words]: found once. */
    private fun List<SemanticsNode>.one(words: String): SemanticsNode {
        val found = filter { spoken(it).replace(ZWSP, "") == words }
        assertEquals(1, found.size, "\"$words\" drawn once: ${map(::spoken).filter { it.isNotEmpty() }}")
        return found.single()
    }

    private fun layoutOf(n: SemanticsNode, what: String): TextLayoutResult {
        val layouts = ArrayList<TextLayoutResult>()
        val read = assertNotNull(n.config.getOrNull(SemanticsActions.GetTextLayoutResult), "$what: a laid-out text").action
        assertEquals(true, read?.invoke(layouts), "$what: its layout was read")
        return layouts.single()
    }

    /** [n] is read aloud as [words] exactly: no break mark, and no description in place of its text. */
    private fun readAloudAsItIs(n: SemanticsNode, words: String, what: String) {
        val said = spoken(n)
        assertFalse(said.contains(ZWSP), "$what: what is read aloud has no zero-width space: \"$said\"")
        assertEquals(words, said, "$what: what is read aloud is the line as it is")
        assertNull(n.config.getOrNull(SemanticsProperties.ContentDescription), "$what: no description stands in for the text")
    }

    /**
     * Every line of [n]'s layout that ends inside the package (its first [packageEnd] characters, not counting break
     * marks) ends right before a dot. At least one does: the package is too long for one line here.
     */
    private fun breaksOnlyBeforeDots(n: SemanticsNode, packageEnd: Int, what: String) {
        val layout = layoutOf(n, what)
        val drawn = layout.layoutInput.text.text
        var seen = 0
        var end = 0
        while (seen < packageEnd && end < drawn.length) {
            if (drawn[end] != ZWSP[0]) seen++
            end++
        }
        val lines = (0 until layout.lineCount).map { drawn.substring(layout.getLineStart(it), layout.getLineEnd(it)).replace(ZWSP, "") }
        var inside = 0
        for (i in 0 until layout.lineCount - 1) {
            val at = layout.getLineEnd(i)
            if (at <= 0 || at >= end) continue
            inside++
            assertEquals('.', drawn[at], "$what: line ${i + 1} ends inside a dotted part of the package; lines: $lines")
        }
        assertTrue(inside > 0, "$what: the package wraps here, so its breaks are tested; lines: $lines")
    }

    @Test
    fun atTheLargestTextOnANarrowPhoneThePackageBreaksOnlyBeforeItsDotsAndIsReadAloudWithoutBreakMarks() {
        val (c, p) = bed()
        val nodes = draw(c)
        val firstLine = p.host + "  " + Char(0xB7) + "  " + p.username
        val first = nodes.one(firstLine)
        val beneath = nodes.one(LONG_APP)

        readAloudAsItIs(first, firstLine, "the row's first line")
        readAloudAsItIs(beneath, LONG_APP, "the package beneath")

        breaksOnlyBeforeDots(first, LONG_APP.length, "the row's first line")
        breaksOnlyBeforeDots(beneath, LONG_APP.length, "the package beneath")
    }

    private companion object {
        val ZWSP: String = Char(0x200B).toString()
        const val LONG_APP = "com.example.municipal.water.electricity.customerportal.northern"
        const val LONG_LABEL = "Municipal Water and Electricity Customer Portal of the Greater Northern District Council"
        const val LONG_LOGIN = "The very long name of a login for a municipal water and electricity customer portal"
        const val LONG_USER = "a.very.long.username.for.this.site@subdomain.example.com"
    }
}
