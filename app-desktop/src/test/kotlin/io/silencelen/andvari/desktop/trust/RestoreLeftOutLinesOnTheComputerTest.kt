package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.RestoreKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Surface as SkiaSurface
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A restore from the trash, or of an earlier version, that left out files the server no longer holds for this account
 * says so in the computer's notice bar, in the shared code's words: one line for the one file an item named, another
 * with the count. The trash page says that restoring an item brings its attached files back too, and the bar's Dismiss
 * takes the line away. The fake vault keeps no files for a deleted item, so these restores run over the shared code's
 * engine and its pretend server, where a file can be taken from the server between the delete and the restore.
 */
class RestoreLeftOutLinesOnTheComputerTest {
    /** Every window a case drew. */
    private val opened = mutableListOf<Window>()

    /** Closes every window the case drew, so nothing the drawing started outlives the case. */
    @AfterTest
    fun closeTheWindows() {
        opened.forEach { it.close() }
        opened.clear()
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

    /** The notice is the line, as information (the notice bar, not the error bar), and the state counts the files left out. */
    private fun barSays(c: VaultContent, line: String, count: Int, kind: RestoreKind) {
        assertEquals(line, c.state.notice, "the notice, byte for byte")
        assertFalse(noticeIsWarning(c.state.noticeKind), "drawn in the notice bar, not the error bar")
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
    fun theBarsDismiss_clearsTheLineAndItsCount() = runBlocking<Unit> {
        val b = Bed()
        b.restoreFromTrashLosing("Locker", listOf("scan.pdf"), lose = listOf("scan.pdf"))
        barSays(b.c, trashOne("Locker"), 1, RestoreKind.TRASH)
        b.c.dismissNotice()
        assertNull(b.c.state.notice)
        assertEquals(0, b.c.state.restoreFilesLeftOut)
        assertNull(b.c.state.restoreFilesLeftOutKind)
    }

    /**
     * Drawn: the trash page says its explanation; each restore's line is drawn in the notice bar (on the trash page while
     * it is open, else where the vault's list draws it), and the bar's Dismiss takes it away and clears the count.
     */
    @Test
    fun drawn_theBarShowsEachLineAndItsDismissTakesItAway() = runBlocking<Unit> {
        val b = Bed()
        val w = Window(900, 3000, b.c).also { opened += it }
        fun shownThenDismissed(line: String) {
            assertEquals(1, w.lines().count { it == line }, "the bar draws \"$line\" once: ${w.lines()}")
            assertTrue(w.dismissTheBarOf(line), "the bar's Dismiss was pressed")
            assertFalse(w.lines().contains(line), "the line is gone after Dismiss")
            assertNull(b.c.state.notice)
            assertEquals(0, b.c.state.restoreFilesLeftOut)
            assertNull(b.c.state.restoreFilesLeftOutKind)
        }
        b.restoreFromTrashLosing("Locker", listOf("scan.pdf"), lose = listOf("scan.pdf"))
        assertTrue(w.lines().contains(trashExplanation), "the trash page says its explanation: ${w.lines()}")
        shownThenDismissed(trashOne("Locker"))
        b.restoreFromTrashLosing("Cabinet", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "c.txt"))
        shownThenDismissed(trashMany("Cabinet", 2))
        b.c.closeTrash()
        b.restoreVersionLosing("Deed", listOf("gone.txt"), lose = listOf("gone.txt"))
        shownThenDismissed(versionOne("Deed"))
        b.restoreVersionLosing("Lease", listOf("a.txt", "b.txt", "c.txt"), lose = listOf("a.txt", "b.txt"))
        shownThenDismissed(versionMany("Lease", 2))
    }

    /**
     * A window of [width] x [height] pixels at density 1 that draws [c]'s trash page while the trash is open, else the
     * notice bar the vault's list draws ([ContentSaid]), and reads what it shows.
     */
    @OptIn(InternalComposeUiApi::class)
    private class Window(width: Int, height: Int, c: VaultContent) {
        private val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        private val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        private val dismissWord = UiText.ph(Placeholder.DISMISS).shown()
        private val zwsp = Char(0x200B).toString()
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                    owners += semanticsOwner
                }

                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                    owners -= semanticsOwner
                }

                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
            }
        }
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        private val surface = SkiaSurface.makeRasterN32Premul(width, height)
        private var t = 0L

        init {
            scene.setContent {
                MaterialTheme {
                    Column {
                        val s by c.states.collectAsState()
                        val trash = s.trash
                        if (trash != null) TrashView(m, c, s, trash) else ContentSaid(m, c, s, told = false)
                    }
                }
            }
            frames()
        }

        private fun frames() = repeat(4) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }

        private fun walk(n: SemanticsNode): List<SemanticsNode> = listOf(n) + n.children.flatMap { walk(it) }

        private fun nodes(): List<SemanticsNode> = owners.toList().flatMap { walk(it.unmergedRootSemanticsNode) }

        private fun textOf(n: SemanticsNode): String = n.config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString(" ") { it.text }.replace(zwsp, "")

        /** The texts drawn now. */
        fun lines(): List<String> {
            frames()
            return nodes().map(::textOf).filter { it.isNotEmpty() }
        }

        /** Presses the Dismiss beside [line]: the nearest Dismiss in the bar that holds the line. */
        fun dismissTheBarOf(line: String): Boolean {
            frames()
            val said = nodes().singleOrNull { textOf(it) == line } ?: return false
            var bar: SemanticsNode? = said.parent
            while (bar != null) {
                val dismiss = walk(bar).firstOrNull { textOf(it) == dismissWord }
                if (dismiss != null) {
                    var n: SemanticsNode? = dismiss
                    while (n != null) {
                        val click = n.config.getOrNull(SemanticsActions.OnClick)
                        if (click != null) return (click.action?.invoke() ?: false).also { frames() }
                        n = n.parent
                    }
                    return false
                }
                bar = bar.parent
            }
            return false
        }

        fun close() = scene.close()
    }
}
