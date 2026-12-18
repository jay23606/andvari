package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentRules
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.ContentHost
import io.silencelen.andvari.core.app.content.EngineVaultContent
import io.silencelen.andvari.core.app.content.RestoreKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.HouseholdCopy
import io.silencelen.andvari.core.client.items.ItemRig
import io.silencelen.andvari.core.crypto.KdfParams
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A restore on the iPhone over the real item engine, from the Trash or of an earlier version on an item's page: the
 * page the person stands on afterwards draws the engine's own notice, once, in the plain notice look. Where files of
 * the item were left out, that notice says how many in the engine's words; where none were, it is the plain restored
 * line. The Trash page's explanation says that a restore brings an item's attached files back.
 */
class IphoneRestoreLeftOutLineTest {
    /** The fake's open vault, with the real item engine's content handed in place of the fake's. */
    private class Real(val fake: FakeAppApi, val engine: VaultContent) : AppApi by fake {
        override val content: VaultContent? get() = if (fake.content != null) engine else null
    }

    private class Host(val r: ItemRig) : ContentHost {
        override fun wallMs(): Long = r.now
        override fun attachmentLimits() = AttachmentRules.limits(null, null)
        override fun origin(): String = "https://vault.example.com"
        override fun userId(): String = r.userId
        override fun accountId(): String = "0123456789abcdef0123456789abcdef"
        override fun backupKdfParams(): KdfParams? = null
    }

    private class Bed {
        val r = ItemRig().also { it.server.echo = true }
        val c = EngineVaultContent(r.engine, r.crypto, Host(r))
        val crashes = Crashes()
        val api = Real(fake(FakeScene.VAULTS), c)
        val m: IphoneTrustModel = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = rowsWithMenus(screens.rows)
        fun ids(): List<String> = all().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** Every line on show, as shown. */
        fun shown(): List<String> = all().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }

        /** The lines of the content's own notice on show, each with its look. */
        fun notice(): List<IphoneRow.Line> = all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith(IphoneVaultRows.CONTENT_NOTICE + ".") }

        /** A new item named [name] with one file per name in [files], made in the engine; its id and each file's id by name. */
        fun itemWithFiles(name: String, files: List<String>): Pair<String, Map<String, String>> {
            val made = runBlocking {
                c.openAttachmentDraft(null)
                for (f in files) assertEquals(ActionResult.Ok, c.addAttachment(f, f.encodeToByteArray()))
                assertEquals(ActionResult.Ok, c.saveLogin(null, login(name), null))
                val id = c.state.items.single { it.name == name }.itemId
                id to assertNotNull(c.itemDetail(id), "the bed: the item is saved").attachments.associate { it.name to it.id }
            }
            seen()
            return made
        }

        /**
         * [id] deleted in the engine and the server's files of [gone] removed (an item deleted on an older server); then
         * the Trash opened by the same call its press in Settings makes.
         */
        fun deletedLosing(id: String, gone: List<String>) {
            runBlocking { assertEquals(ActionResult.Ok, c.deleteItem(id)) }
            gone.forEach { r.server.attachments.remove(it) }
            seen()
            screens.actions.openTrash {}
            seen()
            assertTrue(assertNotNull(c.state.trash, "the bed: the Trash is open").any { it.itemId == id }, "the bed: the item is in the Trash")
        }

        /** Restore on the Trash's entry of [id], pressed on its page. */
        fun restoreFromTrash(id: String) {
            tap("$TRASH.$id.restore")
            crashes.none()
        }

        /**
         * The live item [id] drops every file and its password changes in the engine, the server's files of [gone] are
         * removed; then its page opens and its earlier versions through the page's press. The one earlier version's rev.
         */
        fun versionLosing(id: String, name: String, files: Map<String, String>, gone: List<String>): Long {
            runBlocking {
                c.openAttachmentDraft(id)
                files.values.forEach { c.removeAttachment(it) }
                assertEquals(ActionResult.Ok, c.saveLogin(id, login(name, "pw2"), null))
            }
            gone.forEach { r.server.attachments.remove(it) }
            seen()
            screens.actions.openItem(id)
            seen()
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of the item")
            tap("$HISTORY.open.$id")
            return assertNotNull(c.state.history, "the bed: the versions are open").versions.single().rev
        }

        /** The earlier version [rev] restored on the item's page: its press, then the question's yes. */
        fun restoreVersion(rev: Long) {
            tap("$HISTORY.$rev.restore")
            val ask = assertIs<IphoneRow.Ask>(all().single { it.id == "$HISTORY.restore.ask" }, "the question stands")
            ask.yes.tap.press(emptyMap())
            seen()
            crashes.none()
        }

        /** The Trash's page is the page on show: its title stands, and the list's search does not. */
        fun onTrashPage() {
            val ids = ids()
            assertTrue("$TRASH.title" in ids, "the Trash's page is on show: $ids")
            assertFalse(IphoneVaultRows.SEARCH in ids, "the list is not on show")
        }

        /** The page of [id] is on show, its earlier versions with it. */
        fun onItemPage(id: String) {
            assertEquals(id, m.itemOnShow.value?.itemId, "the page of the item is on show")
            assertFalse("$TRASH.title" in ids(), "the Trash's page is not on show")
        }

        /** The content's notice on show is [words] alone, one line in the plain notice look, and no other line holds it. */
        fun drawsOnce(words: String) {
            val lines = notice()
            assertEquals(listOf(words), lines.map { it.text.shown() }, "the notice on show")
            assertEquals(IphoneLineLook.PLAIN, lines.single().look, "a restore done is drawn as information")
            assertEquals(1, shown().count { it == words }, "one line holds the notice")
        }
    }

    private companion object {
        const val TRASH = "vault.trash"
        const val HISTORY = "vault.item.history"

        /** A part of the Trash explanation's earlier words, which said a restore leaves the attachments out. */
        const val EARLIER_WORDS = "not its attachments"

        fun login(name: String, pw: String = "pw") = LoginInput(name, "me", pw, listOf("https://example.com"), "", "", false)
    }

    @Test
    fun aTrashRestore_leavingOutTheOneFileTheItemNamed_drawsTheEnginesLineOnTheTrashPage() {
        val b = Bed()
        val (id, files) = b.itemWithFiles("Locker", listOf("scan.pdf"))
        b.deletedLosing(id, listOf(files.getValue("scan.pdf")))
        b.restoreFromTrash(id)
        b.onTrashPage()
        b.drawsOnce(assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.TRASH, "Locker", 1, 1)))
    }

    @Test
    fun aTrashRestore_leavingOutTwoOfThreeFiles_drawsTheCountedLineOnTheTrashPage() {
        val b = Bed()
        val (id, files) = b.itemWithFiles("Locker", listOf("a.txt", "b.txt", "c.txt"))
        b.deletedLosing(id, listOf(files.getValue("a.txt"), files.getValue("c.txt")))
        b.restoreFromTrash(id)
        b.onTrashPage()
        b.drawsOnce(assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.TRASH, "Locker", 3, 2)))
    }

    @Test
    fun aTrashRestore_leavingNothingOut_drawsThePlainRestoredLine() {
        val b = Bed()
        val (id, _) = b.itemWithFiles("Locker", listOf("a.txt", "b.txt"))
        b.deletedLosing(id, emptyList())
        b.restoreFromTrash(id)
        b.onTrashPage()
        b.drawsOnce(ContentCopy.TRASH_RESTORED)
    }

    @Test
    fun aVersionRestore_leavingOutTheOneFileTheVersionNamed_drawsTheEnginesLineOnTheItemsPage() {
        val b = Bed()
        val (id, files) = b.itemWithFiles("Doc", listOf("gone.txt"))
        val rev = b.versionLosing(id, "Doc", files, listOf(files.getValue("gone.txt")))
        b.restoreVersion(rev)
        b.onItemPage(id)
        b.drawsOnce(assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.VERSION, "Doc", 1, 1)))
    }

    @Test
    fun aVersionRestore_leavingOutTwoOfThreeFiles_drawsTheCountedLineOnTheItemsPage() {
        val b = Bed()
        val (id, files) = b.itemWithFiles("Doc", listOf("a.txt", "b.txt", "c.txt"))
        val rev = b.versionLosing(id, "Doc", files, listOf(files.getValue("a.txt"), files.getValue("b.txt")))
        b.restoreVersion(rev)
        b.onItemPage(id)
        b.drawsOnce(assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.VERSION, "Doc", 3, 2)))
    }

    @Test
    fun aVersionRestore_leavingNothingOut_drawsThePlainRestoredLine() {
        val b = Bed()
        val (id, files) = b.itemWithFiles("Doc", listOf("a.txt"))
        val rev = b.versionLosing(id, "Doc", files, emptyList())
        b.restoreVersion(rev)
        b.onItemPage(id)
        b.drawsOnce(ContentCopy.VERSION_RESTORED)
    }

    @Test
    fun theTrashPage_explainsThatARestoreBringsTheFilesBack_andNoLineHoldsTheEarlierWords() {
        val b = Bed()
        val (id, _) = b.itemWithFiles("Locker", listOf("a.txt"))
        assertTrue(b.shown().none { it.contains(EARLIER_WORDS) }, "the list")
        b.deletedLosing(id, emptyList())
        b.onTrashPage()
        val explanation = assertIs<IphoneRow.Line>(b.all().single { it.id == "$TRASH.explanation" })
        assertEquals(TRASH_EXPLANATION, explanation.text.shown())
        assertTrue(explanation.text.shown().contains(HouseholdCopy.TRASH_RESTORE_BRINGS_FILES), explanation.text.shown())
        assertTrue(b.shown().none { it.contains(EARLIER_WORDS) }, "the Trash's page")
        b.restoreFromTrash(id)
        assertTrue(b.shown().none { it.contains(EARLIER_WORDS) }, "the Trash's page after a restore")
        // No line of the iPhone's own words holds them either.
        assertTrue(IphonePlaceholder.entries.none { it.words.orEmpty().contains(EARLIER_WORDS) || it.gloss.contains(EARLIER_WORDS) })
    }

    @Test
    fun aRestoreThatLeftFilesOut_countsInTheStateTheNumberAndKindTheDrawnLineNames() {
        val t = Bed()
        val (trashed, trashFiles) = t.itemWithFiles("Locker", listOf("a.txt", "b.txt", "c.txt"))
        t.deletedLosing(trashed, listOf(trashFiles.getValue("a.txt"), trashFiles.getValue("c.txt")))
        t.restoreFromTrash(trashed)
        t.drawsOnce(ContentCopy.trashRestoredWithoutFiles("Locker", 2, 3))
        assertEquals(2, t.c.state.restoreFilesLeftOut, "the trash: the number the line names")
        assertEquals(RestoreKind.TRASH, t.c.state.restoreFilesLeftOutKind)

        val v = Bed()
        val (id, files) = v.itemWithFiles("Doc", listOf("a.txt", "b.txt", "c.txt"))
        val rev = v.versionLosing(id, "Doc", files, listOf(files.getValue("a.txt"), files.getValue("b.txt")))
        v.restoreVersion(rev)
        v.drawsOnce(assertNotNull(ContentCopy.restoreLeftOut(RestoreKind.VERSION, "Doc", 3, 2)))
        assertEquals(2, v.c.state.restoreFilesLeftOut, "the version: the number the line names")
        assertEquals(RestoreKind.VERSION, v.c.state.restoreFilesLeftOutKind)
    }
}
