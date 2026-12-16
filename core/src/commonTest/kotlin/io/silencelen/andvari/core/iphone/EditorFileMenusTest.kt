package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AttachmentDraftView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The files of an item in its editor, each an entry with a menu: Remove, and nothing else (no Open: see
 * [EntryMenusSeam.EDITOR_FILE_OPEN]). Remove asks no new question: its dialog, titled with the file, is its step, and
 * the press removes at once the file the menu was opened for, or none.
 */
class EditorFileMenusTest {
    /** The fake, its content drawing the draft chosen here and recording every file removed from a draft. */
    private class Drafts(val fake: FakeAppApi) : AppApi by fake {
        val removed = ArrayList<String>()
        var engineBusy = false
        var draft: AttachmentDraftView? = null
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s -> EntryMenusSeam.stateWith(s, s.trash, draft ?: s.attachmentDraft, engineBusy, false) }

            override fun removeAttachment(attachmentId: String) {
                removed += attachmentId
                inner.removeAttachment(attachmentId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Drafts(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        val itemId: String
        val a: String
        val b: String

        init {
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            itemId = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("k9-user", "k9-held-word", listOf("https://k9.example"))))
            a = f.seedAttachment(itemId, "k9-first.txt", "k9 first file".encodeToByteArray())
            b = f.seedAttachment(itemId, "k9-second.pdf", "k9 the second file".encodeToByteArray())
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun list(): IphoneRowList = screens.rows
        fun entry(label: String): IphoneEntry = MenuRig.entry(list(), label)
        fun item(label: String, words: String): EntryMenusSeam.MenuPress = MenuRig.item(entry(label), words)
        fun alert(): IphoneRow.Ask = MenuRig.alert(list())
        fun noAlert(why: String) = assertEquals(emptyList(), MenuRig.alerts(list()).map { it.id }, why)

        fun push(p: EntryMenusSeam.MenuPress) {
            MenuRig.push(p)
            seen()
        }

        fun pushRow(p: IphoneRow.Press) {
            MenuRig.pushRow(p)
            seen()
        }

        /** The item's editor, its two files drawn. */
        fun edit() {
            EntryMenusSeam.openEditor(actions, itemId) { seen() }
            assertNotNull(m.itemOnShow.value?.editor, "the bed: the editor stands")
            list()
        }

        /** The draft's files as a change hands them: each its id and its name. */
        fun stand(vararg files: Pair<String, String>) {
            api.draft = EntryMenusSeam.draft(files.toList())
            seen()
            list()
        }
    }

    private companion object {
        val REMOVE: String = IphoneSentences.placeholder(IphonePlaceholder.ATTACHMENT_REMOVE).shown()

        /** Today's presses of a file in an editor: Remove, and Open only where a written review added it. */
        val TODAY: Set<String> = setOf(REMOVE) + (if (EntryMenusSeam.EDITOR_FILE_OPEN) listOfNotNull(EntryMenusSeam.EDITOR_FILE_OPEN_WORDS) else emptyList())
    }

    /** Attack: a file's menu that offers a press the editor does not offer today (an Open), or anything while busy; a dialog not titled with its file. */
    @Test
    fun eachFilesMenuOffersTodaysPressesAndNoMore() {
        val x = Bed()
        x.edit()
        for (label in listOf("k9-first.txt", "k9-second.pdf")) {
            val e = x.entry(label)
            assertEquals(TODAY, MenuRig.enabledWords(e), "$label: the presses that act")
            assertTrue(TODAY.containsAll(MenuRig.drawnWords(e)), "$label: nothing more: ${MenuRig.drawnWords(e)}")
            MenuRig.dialogNames(e, label)
            e.tap.press(emptyMap())
            x.seen()
            x.noAlert("the entry's own tap: $label")
        }
        x.api.engineBusy = true
        x.seen()
        for (label in listOf("k9-first.txt", "k9-second.pdf")) assertEquals(emptySet(), MenuRig.enabledWords(x.entry(label)), "busy: $label")
        x.api.engineBusy = false
        x.seen()
        assertEquals(emptyList(), x.api.removed, "drawing and tapping entries remove nothing")
        x.crashes.none()
    }

    /**
     * Attack: Remove, which asks nothing today, made to ask a new question, or acting on another file: from the menu it is
     * one destructive press in a dialog titled with the file, the dialog is its step, and it removes at once the file the
     * menu was opened for, or none.
     */
    @Test
    fun removingAFileActsFromItsDialogOnItsOwnFileOrNone() {
        val x = Bed()
        x.edit()
        val first = x.list()
        val kept = MenuRig.item(MenuRig.entry(first, "k9-first.txt"), REMOVE)
        val keptSecond = MenuRig.item(MenuRig.entry(first, "k9-second.pdf"), REMOVE)
        assertTrue(kept.destructive, "removing a file is destructive")

        // Another order, with a file added first: the kept press removes the first file, at once.
        x.stand("k9-new" to "k9-new.txt", x.b to "k9-second.pdf", x.a to "k9-first.txt")
        x.push(kept)
        x.noAlert("no new question")
        assertEquals(listOf(x.a), x.api.removed, "the file the menu was opened for")

        // The file of a kept press went and another stands in its place: nothing.
        x.stand("k9-new" to "k9-new.txt", "k9-late" to "k9-late.txt")
        x.push(keptSecond)
        assertEquals(listOf(x.a), x.api.removed, "the second file went")

        // A kept press of a file that went since: nothing.
        val keptNew = x.item("k9-new.txt", REMOVE)
        x.stand("k9-late" to "k9-late.txt")
        x.push(keptNew)
        assertEquals(listOf(x.a), x.api.removed, "nothing else removed")
        x.noAlert("nothing asked")
        x.crashes.none()
    }
}
