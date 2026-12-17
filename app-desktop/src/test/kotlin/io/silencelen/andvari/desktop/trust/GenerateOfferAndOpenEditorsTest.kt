package io.silencelen.andvari.desktop.trust

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.currentComposer
import androidx.compose.runtime.tooling.CompositionData
import androidx.compose.runtime.tooling.CompositionGroup
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentCopy
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.LockCutKind
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.desktop.trust.EditorGenerateRig.showing
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Vault health's offer of a new password beside the editors the person opens, on the computer's drawn vault page. The
 * offer makes no report of unsaved work of its own, so an editor left open with typing in it keeps its mark and a lock
 * says it was cut. While the offer's save runs, Add and an item's Edit are drawn disabled, so no editor opens meanwhile;
 * and every other press that writes the login (Delete, Restore of an earlier version, Copy and Move to a vault) is drawn
 * disabled and writes nothing, even run past its disabled mark, while Show and Copy of its password stay.
 * A failed offer never replaces an editor the person has open, and then holds no password at all: it was never saved,
 * so nothing is lost, and no later editor opens with it or its failure. With no editor open, the failed save's new
 * password is held by the login's editor alone, and goes with it, saved or discarded. The files added to an open editor
 * or removed from it survive vault health drawn over it, held by one draft of its files from the editor's opening to its
 * closing. Every editor the offer opens or
 * leaves open opens through the kept form: it reads no stored secret, and its draft holds none; a Save in one opened
 * before the offer's save is refused as changed elsewhere, so the new password stays; and a field the offer could not
 * read is kept as stored by the Save of the editor its failure opens.
 */
class GenerateOfferAndOpenEditorsTest {
    private val newPassword = UiText.ph(Placeholder.HEALTH_NEW_PASSWORD).shown()
    private val edit = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()
    private val add = UiText.ph(Placeholder.ITEM_ADD).shown()
    private val save = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val username = UiText.ph(Placeholder.ITEM_USERNAME).shown()
    private val cancel = UiText.ph(Placeholder.EDITOR_CANCEL).shown()
    private val discard = UiText.ph(Placeholder.EDITOR_DISCARD).shown()
    private val back = UiText.ph(Placeholder.BACK).shown()
    private val delete = UiText.ph(Placeholder.ITEM_DELETE).shown()
    private val restore = UiText.ph(Placeholder.TRASH_RESTORE).shown()
    private val history = UiText.ph(Placeholder.HISTORY).shown()
    private val moveOrCopy = UiText.ph(Placeholder.MOVE_OR_COPY).shown()
    private val copyTo = UiText.ph(Placeholder.COPY_TO_VAULT).shown()
    private val moveTo = UiText.ph(Placeholder.MOVE_TO_VAULT).shown()
    private val copy = UiText.ph(Placeholder.ITEM_COPY).shown()
    private val removeFile = UiText.ph(Placeholder.ATTACHMENT_REMOVE).shown()

    /**
     * [inner] as the screen sees it: each password it makes is kept in [made], each report of unsaved work in [reports],
     * each login save's answer in [answers]; a login save waits at [gate] while one is set.
     */
    private class Watch(private val inner: VaultContent) : VaultContent by inner {
        val made = ArrayList<String>()
        val reports = ArrayList<Boolean>()
        val answers = ArrayList<ActionResult>()
        var gate: CompletableDeferred<Unit>? = null

        override fun generatePassword(settings: GeneratorSettings): String = inner.generatePassword(settings).also { made += it }

        override fun editorUnsaved(unsaved: Boolean) {
            reports += unsaved
            inner.editorUnsaved(unsaved)
        }

        override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
            gate?.await()
            return inner.saveLogin(itemId, input, vaultId).also { answers += it }
        }

        /** Each write of an item other than a login's save that reached the content, in order: what it was and on which item. */
        val writes = ArrayList<String>()

        /** Each hidden value read straight from the content, in order. */
        val reads = ArrayList<SecretField>()

        /** A field read as nothing, as a value the shared code cannot read; null: every field reads. */
        var unread: SecretField? = null

        override suspend fun deleteItem(itemId: String): ActionResult {
            writes += "delete $itemId"
            return inner.deleteItem(itemId)
        }

        override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult {
            writes += "restore $itemId"
            return inner.restoreItemVersion(itemId, rev)
        }

        override suspend fun moveOrCopyItem(itemId: String, targetVaultId: String, move: Boolean): ActionResult {
            writes += "${if (move) "move" else "copy"} $itemId"
            return inner.moveOrCopyItem(itemId, targetVaultId, move)
        }

        // Vault health's writes are only counted here, never made: each case's duplicates and gone offer stay as they are.
        override suspend fun mergeDuplicates(signature: String): ActionResult {
            writes += "merge"
            return ActionResult.NotDone(null)
        }

        override suspend fun keepDuplicate(signature: String, keepId: String): ActionResult {
            writes += "keep one"
            return ActionResult.NotDone(null)
        }

        override suspend fun trashGoneLogin(): ActionResult {
            writes += "to trash"
            return ActionResult.NotDone(null)
        }

        override fun revealSecret(itemId: String, field: SecretField): String? {
            reads += field
            return if (field == unread) null else inner.revealSecret(itemId, field)
        }

        /** Each opening ("open") and closing ("close") of an editor's files that reached the content, in order. */
        val fileDrafts = ArrayList<String>()

        override fun openAttachmentDraft(itemId: String?) {
            fileDrafts += "open"
            inner.openAttachmentDraft(itemId)
        }

        override fun closeAttachmentDraft() {
            fileDrafts += "close"
            inner.closeAttachmentDraft()
        }
    }

    /** The fake desktop interface with [own] as its open vault's content; each hidden value asked for is kept in [asked]. */
    private class Asks(private val inner: FakeDesktopAppApi, private val own: VaultContent) : DesktopAppApi by inner, AskAgainApi by inner {
        override val content: VaultContent? get() = inner.content?.let { own }
        val asked = ArrayList<Pair<SecretField, SecretUse>>()

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            asked += field to use
            inner.requestSecret(itemId, field, use, onResult)
        }
    }

    /**
     * The open vault of the fake app with two logins, X ("Bank X1", offered; with [xNotes] where given) and Y ("Shed Y2"),
     * drawn; its composition kept, and with [watchDrafts] the draft of the editor drawn last (held by the test, so
     * [keeps] would find it: only the draft's own test watches).
     */
    private class Open(xNotes: String? = null, watchDrafts: Boolean = false, xCopy: Boolean = false, yFile: Boolean = false) {
        val api: FakeDesktopAppApi = FakeScenes.desktopAt(FakeScene.VAULTS)
        val fake: FakeVaultContent = assertNotNull(api.fakeContent, "bed: the vault is open")
        val x: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X, notes = xNotes, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example"))))
        val y: String = fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = Y, login = LoginData(username = "bo", password = Y_PW)))

        /** With [yFile], Y holds one file, [Y_FILE]. */
        init {
            if (yFile) fake.seedAttachment(y, Y_FILE, byteArrayOf(4, 5, 6))
        }

        /** With [xCopy], a second copy of X (its site, user name and password): vault health lists the two as duplicates. */
        val xc: String? = if (xCopy) fake.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = X_COPY, login = LoginData(username = "ana", password = X_PW, uris = listOf("https://bank.example")))) else null
        val watch = Watch(fake)
        val asks = Asks(api, watch)
        val m = TrustModel(asks, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        var slots: CompositionData? = null
        var lastDraft: EditorDraft? = null
        val d = RestoreTestKit.Drawn {
            slots = currentComposer.compositionData
            if (watchDrafts) CompositionLocalProvider(LocalEditorShown provides { lastDraft = it }) { VaultItemsSection(m) } else VaultItemsSection(m)
        }

        /** The ask on show answered with a yes, as the master password typed. */
        fun yes() {
            assertNotNull(api.snapshot.ask, "control: the ask is on show")
            api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
            d.lines()
        }

        /** Vault health open, its verdict that the site refused X's password recorded: the offer of a new password for X stands. */
        fun offerForX() {
            fake.openHealth()
            fake.checkLogin(x)
            assertFalse(runBlocking { fake.recordCheck(x, "bad") } is ActionResult.Failed, "bed: the verdict is recorded")
            assertEquals(x, fake.state.health?.offerBad?.itemId, "bed: the offer stands for X")
        }

        /** Whether anything the drawn screen keeps holds [secret]: a value, a state's value, or a field of the app's own objects. */
        fun keeps(secret: String): Boolean {
            d.lines()
            fun inValue(v: Any?, depth: Int): Boolean = when {
                v == null -> false
                v == secret -> true
                v is NewPasswordShown -> v.password == secret
                v is State<*> -> depth < 3 && inValue(v.value, depth + 1)
                depth < 3 && v.javaClass.name.startsWith("io.silencelen.andvari.desktop.trust.") && v !is TrustModel ->
                    v.javaClass.declaredFields.any { f -> runCatching { f.isAccessible = true; inValue(f.get(v), depth + 1) }.getOrDefault(false) }
                else -> false
            }
            fun walk(g: CompositionGroup): Boolean = g.data.any { inValue(it, 0) } || g.compositionGroups.any { walk(it) }
            return assertNotNull(slots, "the composition is kept").compositionGroups.any { walk(it) }
        }

        /** A second vault of the account's to move or copy X into, and one earlier version of X (X saved again as it is). */
        fun anotherVaultAndAnEarlierVersion() {
            fake.addSharedVault("v-trips-58", "Trips 58", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            val again = LoginInput(X, "ana", X_PW, listOf("https://bank.example"), "", "", false)
            assertEquals(ActionResult.Ok, runBlocking { fake.saveLogin(x, again, FakeVaultContent.PERSONAL_VAULT_ID) }, "bed: X saved again")
            d.lines()
        }

        /**
         * Presses the control a screen reader names [description] (an icon, which draws no text), as a click does; false
         * when nothing is so named.
         */
        fun pressDescribed(description: String): Boolean {
            d.lines()
            @Suppress("UNCHECKED_CAST")
            val owners = RestoreTestKit.Drawn::class.java.getDeclaredField("owners").apply { isAccessible = true }.get(d) as Set<SemanticsOwner>
            var n: SemanticsNode? = owners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .firstOrNull { description in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } ?: return false
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return click.action?.invoke() ?: false
                n = n.parent
            }
            return false
        }

        /** Types [value] into the kept field labelled [label]: it is read out as unchanged, and typing replaces it. */
        fun typeKept(label: String, value: String): Boolean {
            d.lines()
            val heard = "{0}, unchanged. Type a new one to replace it.".replace("{0}", label)
            @Suppress("UNCHECKED_CAST")
            val owners = RestoreTestKit.Drawn::class.java.getDeclaredField("owners").apply { isAccessible = true }.get(d) as Set<SemanticsOwner>
            var n: SemanticsNode? = owners.flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .firstOrNull { heard in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() } ?: return false
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return set.action?.invoke(androidx.compose.ui.text.AnnotatedString(value)) ?: false
                n = n.parent
            }
            return false
        }

        fun close() = d.close()
    }

    private fun <T> open(xNotes: String? = null, watchDrafts: Boolean = false, xCopy: Boolean = false, yFile: Boolean = false, block: (Open) -> T): T {
        val o = Open(xNotes, watchDrafts, xCopy, yFile)
        try {
            return block(o)
        } finally {
            o.close()
        }
    }

    /** The login [name]'s row pressed, then its Edit: its editor open. */
    private fun Open.editorOf(name: String) {
        assertTrue(d.press(name), "its row opens it: ${d.lines()}")
        assertTrue(edit in showing(d, edit), "control: Edit is drawn: ${d.lines()}")
        assertTrue(d.press(edit), "Edit takes the press")
        assertTrue(save in showing(d, save), "control: the editor is open: ${d.lines()}")
    }

    /** The open editor's Cancel, then its Discard: the editor closed. */
    private fun Open.discardEditor() {
        assertTrue(d.press(cancel), "Cancel takes the press")
        d.lines()
        assertTrue(d.pressLast(discard), "Discard takes the press: ${d.lines()}")
        assertFalse(save in d.lines(), "the editor is closed: ${d.lines()}")
    }

    /** Y's editor open, [change] made to its files, then vault health drawn over the editor and closed again. */
    private fun Open.filesThroughHealth(change: Open.() -> Unit) {
        editorOf(Y)
        change()
        d.lines()
        assertEquals(true, watch.reports.lastOrNull(), "control: Y's editor reports the change of its files: ${watch.reports}")
        fake.openHealth()
        assertFalse(save in d.lines(), "control: vault health is on show, not the editor: ${d.lines()}")
        fake.closeHealth()
        assertTrue(save in d.lines(), "control: the editor is on show again: ${d.lines()}")
    }

    /** A file added to the open editor's files, as its Add hands a picked file to the content. */
    private fun Open.addFile() {
        assertEquals(ActionResult.Ok, runBlocking { watch.addAttachment(ADDED_FILE, byteArrayOf(7, 8, 9)) }, "control: the file is added")
        assertTrue(d.lines().any { ADDED_FILE in it }, "control: the editor lists the added file: ${d.lines()}")
    }

    @Test
    fun aFileAddedInAnOpenEditorSurvivesATripToVaultHealthAndItsSaveKeepsIt() = open { o ->
        o.filesThroughHealth { addFile() }
        assertTrue(o.d.lines().any { ADDED_FILE in it }, "the added file is still listed: ${o.d.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "the editor still reports unsaved work: ${o.watch.reports}")
        assertEquals(listOf("open"), o.watch.fileDrafts, "one draft of the files stayed open through the trip, none given up")
        assertTrue(o.d.press(save), "Save takes the press")
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(listOf(ADDED_FILE), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "the saved login holds the added file")
    }

    @Test
    fun aFileRemovedInAnOpenEditorStaysRemovedThroughATripToVaultHealthAndItsSaveDropsIt() = open(yFile = true) { o ->
        o.filesThroughHealth {
            assertTrue(d.lines().any { Y_FILE in it }, "control: the editor lists Y's file: ${d.lines()}")
            assertTrue(d.press(removeFile), "Remove takes the press: ${d.lines()}")
            assertFalse(d.lines().any { Y_FILE in it }, "control: the file is no longer listed: ${d.lines()}")
        }
        assertFalse(o.d.lines().any { Y_FILE in it }, "the removed file stays removed: ${o.d.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "the editor still reports unsaved work: ${o.watch.reports}")
        assertEquals(listOf("open"), o.watch.fileDrafts, "one draft of the files stayed open through the trip, none given up")
        assertTrue(o.d.press(save), "Save takes the press")
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(emptyList(), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "the saved login no longer holds the file")
    }

    @Test
    fun closingTheEditorForGoodAfterATripToVaultHealthGivesItsFilesUp() = open { o ->
        o.filesThroughHealth { addFile() }
        o.discardEditor()
        assertEquals(listOf("open", "close"), o.watch.fileDrafts, "the draft of the files opened once and was given up as the editor closed")
        assertEquals(null, o.fake.state.attachmentDraft, "no draft of files is open once the editor closed")
        assertEquals(emptyList(), o.fake.itemDetail(o.y)?.attachments?.map { it.name }, "nothing was saved")
    }

    @Test
    fun anEditorLeftOpenWithTypingKeepsItsMarkThroughTheOfferAndALockSaysItsCut() = open { o ->
        o.editorOf(Y)
        assertTrue(o.d.type(username, "bo-typed"), "Y's user name takes the typing")
        o.d.lines()
        assertEquals(true, o.watch.reports.lastOrNull(), "control: Y reports unsaved work: ${o.watch.reports}")
        o.offerForX()
        assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
        o.watch.gate = CompletableDeferred()
        assertTrue(o.d.press(newPassword), "the offer takes the press")
        // Vault health closes as the offer is taken: Y's editor comes back while the save runs, and reports again.
        assertTrue("bo-typed" in showing(o.d, "bo-typed"), "Y's editor is back with its typing: ${o.d.lines()}")
        assertEquals(true, o.watch.reports.lastOrNull(), "control: Y reports its unsaved work again: ${o.watch.reports}")
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertEquals(true, o.watch.reports.lastOrNull(), "Y's mark stays: the offer reports nothing of its own: ${o.watch.reports}")
        o.api.lock()
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
        val cut = assertNotNull(o.api.fakeContent, "control: unlocked again").state.lockCut
        assertEquals(listOf(LockCutKind.EDIT to Y), cut.map { it.kind to it.name }, "the lock says Y's edit was cut")
    }

    @Test
    fun whileTheOffersSaveRunsAddAndEditAreDisabled() = open { o ->
        o.offerForX()
        assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
        o.watch.gate = CompletableDeferred()
        assertTrue(o.d.press(newPassword), "the offer takes the press")
        assertTrue(add in showing(o.d, add), "control: the list with Add is on show while the save runs: ${o.d.lines()}")
        assertEquals(true, o.d.disabled(add), "Add is disabled while the offer's save runs")
        assertTrue(o.d.press(X), "X's row opens it")
        assertTrue(edit in showing(o.d, edit), "control: X's Edit is drawn: ${o.d.lines()}")
        assertEquals(true, o.d.disabled(edit), "X's Edit is disabled while the offer's save runs")
        o.d.press(edit)
        assertFalse(save in o.d.lines(), "a press on X's Edit opens no editor while the save runs: ${o.d.lines()}")
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertEquals(false, o.d.disabled(edit), "X's Edit is offered again once the save answered")
    }

    /**
     * The press that shows [text], then, where it opened a question, the question's own press of the same words (its
     * last control so named): whether the first was drawn disabled. Each press is the control's own action, run past
     * its disabled mark.
     */
    private fun Open.pressedTwice(text: String): Boolean? {
        val disabled = d.disabled(text)
        d.press(text)
        d.lines()
        d.pressLast(text)
        d.lines()
        return disabled
    }

    /** The offer for X pressed with its save held at the gate, and X's detail opened while the save runs. */
    private fun Open.xOpenWhileTheOffersSaveRuns() {
        anotherVaultAndAnEarlierVersion()
        offerForX()
        assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
        watch.gate = CompletableDeferred()
        assertTrue(d.press(newPassword), "the offer takes the press")
        assertTrue(d.press(X), "X's row opens it: ${d.lines()}")
        assertTrue(delete in showing(d, delete), "control: X's detail is on show while the save runs: ${d.lines()}")
    }

    @Test
    fun whileTheOffersSaveRunsEveryPressThatWritesTheLoginIsDisabledAndWritesNothing() = open { o ->
        o.xOpenWhileTheOffersSaveRuns()
        val disabled = LinkedHashMap<String, Boolean?>()
        // Move and Copy are chosen after a press that only opens the choice of vault.
        assertTrue(o.d.press(moveOrCopy), "the choice of vault opens: ${o.d.lines()}")
        disabled["copy"] = o.pressedTwice(copyTo)
        disabled["move"] = o.pressedTwice(moveTo)
        // Version history only reads; its Restore writes.
        o.d.press(history)
        disabled["restore"] = o.pressedTwice(restore)
        o.fake.closeItemHistory()
        disabled["delete"] = o.pressedTwice(delete)
        val during = o.watch.writes.toList()
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals<Any>(mapOf("copy" to true, "move" to true, "restore" to true, "delete" to true) to emptyList<String>(), disabled to during, "each press that writes X is disabled and writes nothing while the save runs")
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
    }

    @Test
    fun whileTheOffersSaveRunsShowAndCopyOfThePasswordStay() = open { o ->
        o.xOpenWhileTheOffersSaveRuns()
        val eye = eyeButtonName(shown = false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()
        assertTrue(o.pressDescribed(eye), "the password's Show takes the press: ${o.d.lines()}")
        o.yes()
        assertTrue(X_PW in showing(o.d, X_PW), "the password is shown while the save runs: ${o.d.lines()}")
        assertEquals(false, o.d.disabled(copy), "Copy is offered while the save runs")
        val before = o.asks.asked.size
        assertTrue(o.d.pressLast(copy), "the password's Copy takes the press")
        assertEquals(listOf(SecretField.PASSWORD to SecretUse.CLIPBOARD_COPY), o.asks.asked.drop(before), "the password's Copy asks for it while the save runs")
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
    }

    @Test
    fun onceTheOffersSaveAnsweredEachPressThatWritesTheLoginWritesAgain() = open { o ->
        o.xOpenWhileTheOffersSaveRuns()
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertTrue(o.d.press(moveOrCopy), "the choice of vault opens: ${o.d.lines()}")
        assertEquals(false, o.d.disabled(moveTo), "Move is offered again")
        assertEquals(false, o.d.disabled(copyTo), "Copy is offered again")
        assertTrue(o.d.press(copyTo), "Copy takes the press")
        assertTrue(o.d.press(history), "the item's history opens: ${o.d.lines()}")
        assertEquals(false, o.d.disabled(restore), "Restore is offered again")
        assertTrue(o.d.press(restore), "Restore takes the press")
        o.fake.closeItemHistory()
        assertEquals(false, o.d.disabled(delete), "Delete is offered again: ${o.d.lines()}")
        assertTrue(o.d.press(delete), "Delete takes the press")
        assertTrue(o.d.pressLast(delete), "the question's Delete takes the press: ${o.d.lines()}")
        o.d.lines()
        assertEquals(listOf("copy ${o.x}", "restore ${o.x}", "delete ${o.x}"), o.watch.writes, "each write reaches the content once the save answered")
    }

    private val toTrash = UiText.ph(Placeholder.HEALTH_TO_TRASH).shown()
    private val merge = UiText.ph(Placeholder.HEALTH_MERGE).shown()
    private val keepThis = UiText.ph(Placeholder.HEALTH_KEEP_THIS).shown()

    /**
     * The offer for X pressed with its save held at the gate; then vault health opened again while the save runs, X
     * marked as gone there, so its offer to the trash stands beside the duplicates of X and its copy.
     */
    private fun Open.healthOpenWhileTheOffersSaveRuns() {
        offerForX()
        assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
        watch.gate = CompletableDeferred()
        assertTrue(d.press(newPassword), "the offer takes the press")
        fake.openHealth()
        fake.checkLogin(x)
        assertFalse(runBlocking { fake.recordCheck(x, "gone") } is ActionResult.Failed, "bed: the verdict is recorded")
        assertEquals(x, fake.state.health?.offerDelete?.itemId, "bed: the offer to the trash stands for X")
        assertEquals<Set<String?>?>(setOf(x, xc), fake.state.health?.duplicates?.singleOrNull()?.members?.map { it.itemId }?.toSet(), "bed: X and its copy are duplicates")
        assertTrue(toTrash in showing(d, toTrash), "control: vault health is on show while the save runs: ${d.lines()}")
    }

    /**
     * Vault health's three writes of X pressed, each run past its disabled mark: To trash once (it asks nothing), Merge and
     * the first copy's Keep this twice, the second press being the question's own. Whether each was disabled.
     */
    private fun Open.healthsWritesOfX(): Map<String, Boolean?> {
        val seen = LinkedHashMap<String, Boolean?>()
        for ((key, text) in listOf("to trash" to toTrash, "merge" to merge, "keep one" to keepThis)) {
            seen[key] = d.disabled(text)
            d.press(text)
            d.lines()
            if (text != toTrash) {
                d.press(text)
                d.lines()
            }
        }
        return seen
    }

    @Test
    fun whileTheOffersSaveRunsHealthsMergeKeepOneAndToTrashOfTheLoginAreDisabledAndWriteNothing() = open(xCopy = true) { o ->
        o.healthOpenWhileTheOffersSaveRuns()
        val disabled = o.healthsWritesOfX()
        val during = o.watch.writes.toList()
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertEquals<Any>(
            mapOf("to trash" to true, "merge" to true, "keep one" to true) to emptyList<String>(), disabled to during,
            "vault health's writes of X are disabled and write nothing while the save runs",
        )
    }

    @Test
    fun onceTheOffersSaveAnsweredHealthsMergeKeepOneAndToTrashOfTheLoginWriteAgain() = open(xCopy = true) { o ->
        o.healthOpenWhileTheOffersSaveRuns()
        assertNotNull(o.watch.gate).complete(Unit)
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.singleOrNull(), "control: the offer's save was made")
        assertTrue(toTrash in showing(o.d, toTrash), "control: vault health is still on show: ${o.d.lines()}")
        val disabled = o.healthsWritesOfX()
        assertEquals<Any>(
            mapOf("to trash" to false, "merge" to false, "keep one" to false) to listOf("to trash", "merge", "keep one"), disabled to o.watch.writes,
            "each of vault health's writes of X is offered and reaches the content once the save answered",
        )
    }

    /** The offer for X pressed on vault health's page and its save failed: the failure's sentence. */
    private fun Open.offerForXFails(): String {
        offerForX()
        assertTrue(newPassword in showing(d, newPassword), "control: the offer is on show: ${d.lines()}")
        fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(d.press(newPassword), "the offer takes the press")
        return assertNotNull(sentence(assertNotNull(watch.answers.lastOrNull(), "control: the offer's save answered")), "control: the save failed")
    }

    @Test
    fun aFailedOfferNeverReplacesAnEditorThePersonHasOpenAndHoldsNoPassword() = open { o ->
        o.editorOf(Y)
        assertTrue(o.d.type(username, "bo-typed"), "Y's user name takes the typing")
        val failure = o.offerForXFails()
        val made = o.watch.made.last()
        val lines = showing(o.d, "bo-typed")
        assertTrue("bo-typed" in lines, "Y's editor stays, with its typing: $lines")
        assertFalse(failure in lines, "the failure is not said over Y's editor: $lines")
        assertFalse(o.keeps(made), "nothing on the screen holds the failed save's new password while Y's editor is open")
        o.discardEditor()
        assertTrue(o.d.press(back), "Y's detail goes back to the list: ${o.d.lines()}")
        o.editorOf(X)
        assertFalse(failure in o.d.lines(), "X's editor says no failure of an offer it never held: ${o.d.lines()}")
        assertFalse(o.keeps(made), "X's editor holds no new password that was never saved")
    }

    @Test
    fun aFailedOfferWhileTheLoginsOwnEditorIsOpenLeavesNothingForItsNextEdit() = open { o ->
        o.editorOf(X)
        val failure = o.offerForXFails()
        val made = o.watch.made.last()
        assertTrue(save in showing(o.d, save), "control: X's editor stays on show: ${o.d.lines()}")
        assertFalse(o.keeps(made), "nothing on the screen holds the failed save's new password while X's editor is open")
        assertTrue(o.d.press(save), "X's Save takes the press")
        assertFalse(save in o.d.lines(), "control: X's editor closed: ${o.d.lines()}")
        assertTrue(o.d.press(edit), "X's Edit takes the press: ${o.d.lines()}")
        assertTrue(save in showing(o.d, save), "control: X's editor is open again: ${o.d.lines()}")
        assertFalse(failure in o.d.lines(), "X's next editor says no failure: ${o.d.lines()}")
        assertFalse(o.keeps(made), "X's next editor holds no new password that was never saved")
    }

    @Test
    fun theFailedOffersNewPasswordGoesWithItsEditorWhenItIsDiscarded() = open { o ->
        o.offerForX()
        assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
        o.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.d.press(newPassword), "the offer takes the press")
        assertTrue(save in showing(o.d, save), "control: X's editor is open: ${o.d.lines()}")
        val made = o.watch.made.last()
        assertTrue(o.keeps(made), "control: the editor holds the new password while it is open")
        o.discardEditor()
        assertFalse(o.keeps(made), "nothing on the screen holds the failed save's new password once its editor is discarded")
    }

    @Test
    fun theFailedOffersNewPasswordGoesWithItsEditorWhenItIsSaved() = open { o ->
        o.offerForX()
        assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
        o.fake.failNextWith(ItemFailure.Refused("forbidden", 403))
        assertTrue(o.d.press(newPassword), "the offer takes the press")
        assertTrue(save in showing(o.d, save), "control: X's editor is open: ${o.d.lines()}")
        val made = o.watch.made.last()
        assertTrue(o.keeps(made), "control: the editor holds the new password while it is open")
        assertTrue(o.d.press(save), "Save takes the press")
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertFalse(save in o.d.lines(), "control: the editor closed")
        assertFalse(o.keeps(made), "nothing on the screen holds the new password once its editor is saved")
    }

    /** The values the drawn editor's draft holds now: its fields, and the fields it took as it opened. */
    private fun Open.drafted(): List<String> {
        d.lines()
        val draft = assertNotNull(lastDraft, "control: an editor was drawn")
        return (draft.fields() + draft.start).filter { it.isNotEmpty() }
    }

    @Test
    fun theFailedOffersEditorOpensThroughTheKeptFormAndSoDoesTheNextEdit() = open { o ->
        val failure = o.offerForXFails()
        assertTrue(save in showing(o.d, save), "control: X's editor is open: ${o.d.lines()}")
        assertTrue(failure in o.d.lines(), "control: the editor says the offer's failure: ${o.d.lines()}")
        assertEquals(emptyList(), o.watch.reads, "the failed offer's editor reads no stored secret")
        assertTrue(o.d.press(save), "Save takes the press")
        assertFalse(save in o.d.lines(), "control: the editor closed: ${o.d.lines()}")
        assertEquals(o.watch.made.last(), o.fake.revealSecret(o.x, SecretField.PASSWORD), "control: the new password is saved")
        assertTrue(o.d.press(X), "X's row opens it: ${o.d.lines()}")
        assertTrue(o.d.press(edit), "X's Edit takes the press: ${o.d.lines()}")
        assertTrue(save in showing(o.d, save), "control: X's editor is open again: ${o.d.lines()}")
        assertEquals(emptyList(), o.watch.reads, "X's next editor reads no stored secret either")
    }

    @Test
    fun anEditorOpenAtAFailedOfferAndTheLoginsNextEditOpenThroughTheKeptForm() = open { o ->
        o.editorOf(X)
        o.offerForXFails()
        assertTrue(save in showing(o.d, save), "control: X's editor stays on show: ${o.d.lines()}")
        assertTrue(o.d.press(save), "X's Save takes the press")
        assertFalse(save in o.d.lines(), "control: X's editor closed: ${o.d.lines()}")
        assertTrue(o.d.press(edit), "X's Edit takes the press: ${o.d.lines()}")
        assertTrue(save in showing(o.d, save), "control: X's editor is open again: ${o.d.lines()}")
        assertEquals(emptyList(), o.watch.reads, "neither editor reads a stored secret")
        assertEquals(X_PW, o.fake.revealSecret(o.x, SecretField.PASSWORD), "the stored password stays")
    }

    /**
     * X's editor opened and [before] done in it, then the offer for X taken and its save made: the editor's Save is refused
     * with the changed-elsewhere line before it saves anything, the editor stays open, and the new password stays.
     */
    private fun staleEditorIsRefused(what: String, before: Open.() -> Unit) = open { o ->
        o.editorOf(X)
        o.before()
        o.offerForX()
        assertTrue(newPassword in showing(o.d, newPassword), "control: the offer is on show: ${o.d.lines()}")
        assertTrue(o.d.press(newPassword), "the offer takes the press")
        o.d.lines()
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "control: the offer's save was made")
        val saved = o.watch.made.last()
        assertEquals(saved, o.fake.revealSecret(o.x, SecretField.PASSWORD), "control: the new password is stored")
        assertTrue(save in showing(o.d, save), "control: X's editor, open before the offer, is back: ${o.d.lines()}")
        assertTrue(o.d.press(save), "X's Save takes the press")
        val line = ContentCopy.forRefusal("item_changed", 409, ContentCopy.During.SAVE)
        assertTrue(line in showing(o.d, line), "$what: the editor says it changed elsewhere: ${o.d.lines()}")
        assertEquals(listOf<ActionResult>(ActionResult.Ok), o.watch.answers, "$what: the old editor's Save saves nothing")
        assertTrue(save in o.d.lines(), "$what: the editor stays open: ${o.d.lines()}")
        assertEquals(saved, o.fake.revealSecret(o.x, SecretField.PASSWORD), "$what: the new password stays")
    }

    @Test
    fun anEditorOpenBeforeTheOfferSavesIsRefusedWithTheChangedElsewhereLineAndTheNewPasswordStays() =
        staleEditorIsRefused("the password kept") {}

    @Test
    fun anEditorWhosePasswordWasShownBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("the password shown") {
        assertTrue(pressDescribed(eyeButtonName(shown = false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()), "the kept password's Show takes the press")
        yes()
        assertTrue(X_PW in d.lines(), "control: the password fills its field after the yes: ${d.lines()}")
    }

    @Test
    fun anEditorWithAPasswordTypedBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("a password typed") {
        assertTrue(typeKept(UiText.ph(Placeholder.ITEM_PASSWORD).shown(), "typed-pw-fake"), "the kept password takes typing: ${d.lines()}")
        d.lines()
        assertEquals(true, watch.reports.lastOrNull(), "control: the typing is work not saved: ${watch.reports}")
    }

    @Test
    fun anEditorWithAPasswordGeneratedBeforeTheOfferSavesIsRefusedAndTheNewPasswordStays() = staleEditorIsRefused("a password generated") {
        assertTrue(d.press(UiText.ph(Placeholder.ITEM_GENERATE).shown()), "Generate takes the press: ${d.lines()}")
        d.lines()
        assertEquals(1, watch.made.size, "control: the editor generated a password: ${d.lines()}")
    }

    @Test
    fun theFailedOffersEditorKeepsNotesItCannotReadAndItsSaveWritesThemAsStored() = open(xNotes = X_NOTES) { o ->
        // The notes read as nothing wherever they are read straight from the content.
        o.watch.unread = SecretField.NOTES
        o.offerForXFails()
        val made = o.watch.made.last()
        assertTrue(save in showing(o.d, save), "X's editor opens: ${o.d.lines()}")
        assertTrue(o.d.press(save), "Save takes the press")
        o.d.lines()
        assertEquals(ActionResult.Ok, o.watch.answers.lastOrNull(), "control: the editor's save was made")
        assertEquals(emptyList(), o.watch.reads, "neither the offer nor its editor reads a stored secret")
        assertEquals(X_NOTES, o.fake.revealSecret(o.x, SecretField.NOTES), "the notes are kept as stored, never saved empty")
        assertEquals(made, o.fake.revealSecret(o.x, SecretField.PASSWORD), "the editor saves the offer's new password")
    }

    @Test
    fun theDraftHoldsOnlyWhatTheKeptFormEditorHolds() = open(xNotes = X_NOTES, watchDrafts = true) { o ->
        o.editorOf(X)
        val opened = o.drafted()
        assertTrue("ana" in opened, "control: the draft holds the user name: $opened")
        assertTrue(opened.none { it == X_PW || it == X_NOTES }, "an edit's draft holds no stored secret: $opened")
        o.discardEditor()
        o.offerForXFails()
        assertTrue(save in showing(o.d, save), "control: X's editor is open: ${o.d.lines()}")
        val failed = o.drafted()
        assertTrue(o.watch.made.last() in failed, "control: the failed offer's draft holds its new password: $failed")
        assertTrue(failed.none { it == X_PW || it == X_NOTES }, "the failed offer's draft holds no stored secret: $failed")
    }

    @Test
    fun showingAKeptPasswordAfterAYesIsNoWorkNotSaved() = open { o ->
        o.editorOf(X)
        assertEquals(false, o.watch.reports.lastOrNull(), "control: the editor holds no work not saved: ${o.watch.reports}")
        assertTrue(o.pressDescribed(eyeButtonName(shown = false, UiText.ph(Placeholder.ITEM_PASSWORD)).shown()), "the kept password's Show takes the press")
        o.yes()
        assertTrue(X_PW in o.d.lines(), "control: the password fills its field after the yes: ${o.d.lines()}")
        assertEquals(false, o.watch.reports.lastOrNull(), "the stored password shown is no work not saved: ${o.watch.reports}")
        assertTrue(o.d.type(username, "ana-typed"), "the user name takes the typing")
        o.d.lines()
        assertEquals(true, o.watch.reports.lastOrNull(), "control: typing is work not saved: ${o.watch.reports}")
        assertTrue(o.d.type(username, "ana"), "the user name typed back as it opened")
        o.d.lines()
        assertEquals(false, o.watch.reports.lastOrNull(), "control: back as it opened, the editor holds no work not saved: ${o.watch.reports}")
        // A lock now, with the stored password shown in the editor: it says no edit was cut.
        o.api.lock()
        runBlocking { o.api.unlock(assertNotNull(o.api.snapshot.locked, "control: locked"), FakeScenes.PASSWORD) }
        val cut = assertNotNull(o.api.fakeContent, "control: unlocked again").state.lockCut
        assertEquals(emptyList(), cut.map { it.kind to it.name }, "a lock after the Show says no edit was cut")
    }

    private companion object {
        const val X = "Bank X1"
        const val Y = "Shed Y2"
        const val X_COPY = "Bank X1 copy"

        /** The logins' made-up stored passwords, and X's notes where it has them. */
        const val X_PW = "old-pw-fake"
        const val Y_PW = "shed-pw-fake"
        const val X_NOTES = "gate code 88"

        /** Y's own file where it has one, and a file added in an editor. */
        const val Y_FILE = "shed-plan.txt"
        const val ADDED_FILE = "trip-list.txt"
    }
}
