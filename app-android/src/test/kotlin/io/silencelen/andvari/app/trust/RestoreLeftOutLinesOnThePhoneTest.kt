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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import com.silencelen.andvari.R
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.RestoreKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore from the trash, or of an earlier version, that left out files the server no longer holds for this account
 * says so in the bar above the phone's vault screens, in the shared code's words: one line for the one file an item
 * named, another with the count. The trash page says that restoring an item brings its attached files back too, and
 * the bar's Close takes the line away. The fake vault keeps no files for a deleted item, so these restores run over the
 * shared code's engine and its pretend server, where a file can be taken from the server between the delete and the
 * restore.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w360dp-h3000dp")
class RestoreLeftOutLinesOnThePhoneTest {
    /** Every activity a case drew. */
    private val opened = mutableListOf<ActivityController<*>>()

    /**
     * Closes every activity the case drew and runs the main thread dry, so nothing the drawing started outlives the
     * case and posts to Compose's shared main-thread dispatcher during the next one.
     */
    @After
    fun closeTheWindows() {
        opened.forEach { it.pause().stop().destroy() }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun trashOne(name: String) = "Restored “$name” without its attached file: it was removed when the item was deleted."
    private fun trashMany(name: String, n: Int) = "Restored “$name” without $n of its attached files: they were removed when the item was deleted."
    private fun versionOne(name: String) = "Restored that version of “$name” without its attached file: the server no longer holds it for you."
    private fun versionMany(name: String, n: Int) = "Restored that version of “$name” without $n of its attached files: the server no longer holds them for you."
    private val trashExplanation =
        "Deleted items are kept for 30 days, then removed automatically. Restoring an item brings its attached files back too. \"Delete forever\" removes one now."

    /** What the engine's content needs from a session, for the pretend server's account. */
    private class RigHost(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    /** The shared code's content over its engine and pretend server. */
    private class Bed {
        val r = ItemRig().also { it.server.echo = true }
        val c: VaultContent = EngineVaultContent(r.engine, r.crypto, RigHost(r))

        private fun login(name: String, pw: String) = LoginInput(name, "me", pw, listOf("https://example.com"), "", "", false)

        /** A new login named [name] with one file per name in [files]: its id, and each file's id by name. */
        private suspend fun itemWithFiles(name: String, files: List<String>): Pair<String, Map<String, String>> {
            c.openAttachmentDraft(null)
            for (f in files) assertEquals(ActionResult.Ok, c.addAttachment(f, f.encodeToByteArray()), "bed: $f added")
            assertEquals(ActionResult.Ok, c.saveLogin(null, login(name, "pw"), null), "bed: $name saved")
            val id = c.state.items.single { it.name == name }.itemId
            return id to assertNotNull(c.itemDetail(id)).attachments.associate { it.name to it.id }
        }

        /** [name] with [files] is deleted, the server no longer holds the files in [lose], and it is restored from the trash. */
        suspend fun restoreFromTrashLosing(name: String, files: List<String>, lose: List<String>) {
            val (id, ids) = itemWithFiles(name, files)
            assertEquals(ActionResult.Ok, c.deleteItem(id), "bed: $name deleted")
            lose.forEach { r.server.attachments.remove(ids.getValue(it)) }
            assertEquals(ActionResult.Ok, c.openTrash(), "bed: the trash opened")
            assertEquals(ActionResult.Ok, c.restoreFromTrash(id), "the restore of $name went through")
        }

        /**
         * [name] with [files] has its files taken off in a later edit, the server no longer holds the files in [lose],
         * and the earlier version, which named every file, is restored.
         */
        suspend fun restoreVersionLosing(name: String, files: List<String>, lose: List<String>) {
            val (id, ids) = itemWithFiles(name, files)
            c.openAttachmentDraft(id)
            ids.values.forEach { c.removeAttachment(it) }
            assertEquals(ActionResult.Ok, c.saveLogin(id, login(name, "pw2"), null), "bed: $name edited without its files")
            lose.forEach { r.server.attachments.remove(ids.getValue(it)) }
            assertEquals(ActionResult.Ok, c.openItemHistory(id), "bed: the history opened")
            val rev = assertNotNull(c.state.history).versions.single().rev
            assertEquals(ActionResult.Ok, c.restoreItemVersion(id, rev), "the restore of $name's earlier version went through")
        }
    }

    /** The bar's lines are the notice, once, as information (not the error bar), and the state counts the files left out. */
    private fun barSays(c: VaultContent, line: String, count: Int, kind: RestoreKind) {
        assertEquals(line, c.state.notice, "the notice, byte for byte")
        assertEquals(listOf(line), noticeLines(c.state).map { it.shown() }, "what the bar draws")
        assertFalse(noticeWarns(c.state.noticeKind), "drawn as information, not as a warning")
        assertEquals(count, c.state.restoreFilesLeftOut)
        assertEquals(kind, c.state.restoreFilesLeftOutKind)
    }

    @Test
    fun aTrashRestoreLeavingOutTheOneFileTheItemNamed_saysTheOneFileLine() = runBlocking<Unit> {
        val b = Bed()
        b.restoreFromTrashLosing("Locker", listOf("scan.pdf"), lose = listOf("scan.pdf"))
        barSays(b.c, trashOne("Locker"), 1, RestoreKind.TRASH)
    }

    @Test
    fun aTrashRestoreLeavingOutSeveralFiles_saysTheLineWithTheCount() = runBlocking<Unit> {
        val b = Bed()
        b.restoreFromTrashLosing("Cabinet", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "c.txt"))
        barSays(b.c, trashMany("Cabinet", 2), 2, RestoreKind.TRASH)
    }

    @Test
    fun aVersionRestoreLeavingOutTheOneFileTheVersionNamed_saysTheOneFileLine() = runBlocking<Unit> {
        val b = Bed()
        b.restoreVersionLosing("Deed", listOf("gone.txt"), lose = listOf("gone.txt"))
        barSays(b.c, versionOne("Deed"), 1, RestoreKind.VERSION)
    }

    @Test
    fun aVersionRestoreLeavingOutSeveralFiles_saysTheLineWithTheCount() = runBlocking<Unit> {
        val b = Bed()
        b.restoreVersionLosing("Lease", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "b.txt"))
        barSays(b.c, versionMany("Lease", 2), 2, RestoreKind.VERSION)
    }

    @Test
    fun theTrashExplanation_saysThatRestoringBringsTheFilesBack() {
        assertEquals(trashExplanation, TRASH_EXPLANATION)
    }

    @Test
    fun theBarsClose_clearsTheLineAndItsCount() = runBlocking<Unit> {
        val b = Bed()
        b.restoreFromTrashLosing("Locker", listOf("scan.pdf"), lose = listOf("scan.pdf"))
        barSays(b.c, trashOne("Locker"), 1, RestoreKind.TRASH)
        b.c.dismissNotice()
        assertNull(b.c.state.notice)
        assertEquals(emptyList(), noticeLines(b.c.state), "the bar draws nothing")
        assertEquals(0, b.c.state.restoreFilesLeftOut)
        assertNull(b.c.state.restoreFilesLeftOutKind)
    }

    /**
     * Drawn: the trash page says its explanation; each restore's line is drawn in the bar above the screen on show, and
     * the bar's Close takes it away and clears the count.
     */
    @Test
    fun drawn_theBarShowsEachLineAndItsCloseTakesItAway() = runBlocking<Unit> {
        val b = Bed()
        val d = Drawn(b.c)
        fun shownThenClosed(line: String) {
            assertEquals(1, d.lines().count { it == line }, "the bar draws \"$line\" once: ${d.lines()}")
            assertTrue(d.closeTheBarOf(line), "the bar's Close was pressed")
            assertFalse(d.lines().contains(line), "the line is gone after Close")
            assertNull(b.c.state.notice)
            assertEquals(0, b.c.state.restoreFilesLeftOut)
            assertNull(b.c.state.restoreFilesLeftOutKind)
        }
        b.restoreFromTrashLosing("Locker", listOf("scan.pdf"), lose = listOf("scan.pdf"))
        assertTrue(d.lines().contains(trashExplanation), "the trash page says its explanation: ${d.lines()}")
        shownThenClosed(trashOne("Locker"))
        b.restoreFromTrashLosing("Cabinet", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "c.txt"))
        shownThenClosed(trashMany("Cabinet", 2))
        b.c.closeTrash()
        b.restoreVersionLosing("Deed", listOf("gone.txt"), lose = listOf("gone.txt"))
        shownThenClosed(versionOne("Deed"))
        b.restoreVersionLosing("Lease", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "b.txt"))
        shownThenClosed(versionMany("Lease", 2))
    }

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

    /** The phone's vault screens drawn over [c], in an activity the case's [closeTheWindows] closes. */
    private inner class Drawn(c: VaultContent) {
        private val api = WithContent(FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.VAULTS), c)
        private val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }
        private val activity: ComponentActivity = Robolectric.buildActivity(ComponentActivity::class.java).setup().also { opened += it }.get()
        private var root: RootForTest? = null
        private val closeWord = UiText.ph(Placeholder.CLOSE).shown()
        private val zwsp = Char(0x200B).toString()

        init {
            activity.setContent {
                root = LocalView.current as? RootForTest
                CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) {
                    AndvariTheme { Surface(Modifier.fillMaxSize()) { VaultItemsSection(m, header = {}) {} } }
                }
            }
            settle()
        }

        /** Runs the main thread's frames for about two seconds. */
        private fun settle() = repeat(120) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        private fun nodes(): List<SemanticsNode> = walk(assertNotNull(root, "the window composed").semanticsOwner.unmergedRootSemanticsNode)

        private fun textOf(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "")

        /** The texts drawn now. */
        fun lines(): List<String> {
            settle()
            return nodes().map(::textOf).filter { it.isNotEmpty() }
        }

        /** Presses the Close beside [line]: the nearest Close in the bar that holds the line. */
        fun closeTheBarOf(line: String): Boolean {
            settle()
            val said = nodes().singleOrNull { textOf(it) == line } ?: return false
            var bar: SemanticsNode? = said.parent
            while (bar != null) {
                val close = walk(bar).firstOrNull { textOf(it) == closeWord }
                if (close != null) {
                    var n: SemanticsNode? = close
                    while (n != null) {
                        val click = n.config.getOrNull(SemanticsActions.OnClick)
                        if (click != null) return (click.action?.invoke() ?: false).also { settle() }
                        n = n.parent
                    }
                    return false
                }
                bar = bar.parent
            }
            return false
        }
    }
}
