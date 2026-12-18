package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.TRASH_EXPLANATION
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The open vault's Trash: its press in Settings' first section, the page of what was deleted, its way back and what a lock lets go. */
class IphoneTrashPageTest {
    /** The fake, handing its open content with a Trash this bed chooses, and counting the Trash's opens and closes. */
    private class Trashing(val fake: FakeAppApi) : AppApi by fake {
        /** The Trash the content's state holds now; null while it is closed. */
        var trash: List<TrashItemView>? = null

        /** What an open that answers [ActionResult.Ok] lists. */
        var listed: List<TrashItemView> = emptyList()
        var answer: ActionResult = ActionResult.Ok

        /** While true, an open throws inside the engine. */
        var throwing = false

        /** While set, an open waits for it and answers what it is completed with. */
        var gate: CompletableDeferred<ActionResult>? = null
        var opens = 0
        var closes = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.withTrash(trash)

            override suspend fun openTrash(): ActionResult {
                opens++
                if (throwing) throw IllegalStateException("k9-boom")
                val g = gate
                val r = if (g != null) g.await() else answer
                if (r == ActionResult.Ok) trash = listed
                return r
            }

            override fun closeTrash() {
                closes++
                trash = null
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Trashing(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun snapshot(): AppSnapshot = api.snapshot
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = rowsWithMenus(list)
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)

        /** The one entry of the row [id]: a deleted item's name, its detail and vault, and its kind. */
        fun entry(id: String): IphoneEntry = assertIs<IphoneRow.Many>(all().single { it.id == id }, id).entries.single()
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the bed: opened")
        }

        /** The Trash's open asked by the model's own call, as its press asks it, with the list or Settings standing. */
        fun open() {
            screens.actions.openTrash {}
            seen()
        }

        /** The Trash opened with [items] by the model's own call. */
        fun openWith(items: List<TrashItemView>) {
            api.listed = items
            api.answer = ActionResult.Ok
            open()
            assertNotNull(api.trash, "the bed: the Trash is open")
        }

        /** Settings, by its press on the list. */
        fun settings() {
            tap(IphoneVaultRows.SETTINGS)
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }
    }

    private companion object {
        const val TRASH = "vault.trash"
        const val PRESS = "vault.settings.pages.trash"
        const val SAID = "vault.settings.pages.trash.said"
        const val BACK = "vault.trash.back"
        const val TITLE = "vault.trash.title"
        const val EXPLANATION = "vault.trash.explanation"
        const val EMPTY = "vault.trash.empty"
        const val LOCK = "vault.lock"

        /** The rows of the list that never stand on the Trash's page. */
        val LIST_ONLY = listOf(
            IphoneVaultRows.SEARCH, IphoneVaultRows.ITEMS, IphoneVaultRows.EMPTY, IphoneVaultRows.ADD, IphoneVaultRows.SORT,
            IphoneVaultRows.KIND, IphoneVaultRows.VAULT_IN, IphoneVaultRows.MORE, TRASH,
        )

        fun ContentState.withTrash(t: List<TrashItemView>?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = t, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        fun gone(
            id: String,
            name: String?,
            at: Long,
            detail: String? = null,
            vault: String? = null,
            canPurge: Boolean = true,
            notReadYet: Boolean = false,
        ) = TrashItemView(
            itemId = id, name = name, type = if (name == null) null else "login", detail = detail, vault = vault, deletedAtMs = at,
            canRestore = name != null && canPurge, canPurge = canPurge, notReadYet = notReadYet,
        )

        /** Two deleted items, the second one in a vault this account only reads. */
        val TWO = listOf(
            gone("x1", "k9-name-one", 1_000L, detail = "k9-detail-one", vault = "k9-vault-one"),
            gone("x2", "k9-name-two", 2_000L, detail = "k9-detail-two", canPurge = false),
        )

        /** An item's ids as drawn: its entry's row, the presses of its menu, when it was deleted, its view-only line. */
        fun rowsOf(id: String, viewOnly: Boolean): List<String> =
            listOf("$TRASH.$id.name") +
                (if (viewOnly) listOf("$TRASH.$id.deleted", "$TRASH.$id.viewOnly") else listOf("$TRASH.$id.restore", "$TRASH.$id.purge", "$TRASH.$id.deleted"))
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun assertNoTwice(ids: List<String>, what: String) = assertEquals(ids.distinct(), ids, "$what: $ids")

    /** Attack: the press out of place, loud, calling the engine twice or not at all, or standing on another page. */
    @Test
    fun thePressStandsQuietInSettingsAfterHealthAndOpensOnce() {
        val b = Bed()
        assertFalse(TRASH in b.ids() || PRESS in b.ids(), "the list draws no Trash press: ${b.ids()}")
        b.settings()
        val ids = b.ids()
        assertEquals(ids.indexOf(IphoneVaultRows.SETTINGS_PAGES_HEALTH) + 1, ids.indexOf(PRESS), "$ids")
        val p = b.press(PRESS)
        assertEquals(IphonePressStyle.QUIET, p.style, "quiet")
        assertEquals(IphonePlaceholder.TRASH, ph(p.label, "label").placeholder, "label")
        assertTrue(p.enabled, "free: enabled")
        assertEquals(0, b.api.opens, "nothing opened at a build")
        b.tap(PRESS)
        assertEquals(1, b.api.opens, "one open")
        assertFalse(PRESS in b.ids(), "the page itself: ${b.ids()}")

        // On an item's page and in a new item's editor: no press.
        val c = Bed()
        c.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        c.seen()
        c.screens.actions.openItem(c.fakeContent().state.items.single().itemId)
        assertNotNull(c.m.itemOnShow.value, "the bed: the page")
        assertFalse(TRASH in c.ids(), "the item's page: ${c.ids()}")
        c.screens.actions.closeItem()
        c.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(c.m.addingOnShow(), "the bed: the editor")
        assertFalse(TRASH in c.ids(), "the editor: ${c.ids()}")

        // Busy: not enabled.
        val d = Bed()
        d.settings()
        val s = d.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val l = IphoneVaultRows.open(IphoneForm(d.m, null, {}, {}), d.m, "case", { busy }, d.screens.actions) { it }
        assertFalse(d.press(PRESS, l).enabled, "busy")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: the page missing a part, out of order, with the list's rows, the vault's items or a press for an item. */
    @Test
    fun thePageListsEachDeletedItemInTheStatesOrder() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val itemId = b.fakeContent().state.items.single().itemId
        val listIds = b.ids()
        b.openWith(TWO)
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertTrue(at >= 0, "the way back: $ids")
        // The rows above are the list's own.
        assertEquals(listIds.subList(0, at), ids.subList(0, at), "the rows above")
        assertEquals(
            listOf(BACK, TITLE, EXPLANATION) + rowsOf("x1", false) + rowsOf("x2", true) + LOCK,
            ids.subList(at, ids.size),
            "$ids",
        )
        for (id in LIST_ONLY) assertFalse(id in ids, "not on the page: $id")
        assertTrue(ids.none { it.contains(itemId) }, "no item of the vault: $ids")
        assertEquals(listOf("$TRASH.x1.name", "$TRASH.x2.name"), b.all().filterIsInstance<IphoneRow.Many>().map { it.id }, "no entries but the deleted items' own")
        assertEquals(
            listOf("$TRASH.x1.restore", "$TRASH.x1.purge", LOCK),
            b.all().filterIsInstance<IphoneRow.Press>().map { it.id },
            "the presses: the actions of the entry its view allows, and the lock",
        )
        val walkedHere = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(b.screens.rows.rows) { out += it } }
        val inMenus = walkedHere.filterIsInstance<IphoneRow.Many>().flatMap { m -> m.entries.flatMap { it.menu } }
        assertEquals(listOf(LOCK), walkedHere.filterIsInstance<IphoneRow.Press>().filter { p -> inMenus.none { it === p } }.map { it.id }, "no press of an item stands as a row of its own")
        assertEquals(listOf("$TRASH.x1.restore", "$TRASH.x1.purge"), b.entry("$TRASH.x1.name").menu.map { it.id }, "the item's presses are its menu")
        assertEquals(emptyList(), b.entry("$TRASH.x2.name").menu, "a view-only item: no menu")

        val back = assertIs<IphoneRow.Back>(b.all().single { it.id == BACK })
        assertEquals(IphonePlaceholder.ITEM_BACK, ph(back.label, "back").placeholder)
        assertTrue(back.enabled, "free: enabled")
        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == TITLE })
        assertEquals(IphonePlaceholder.TRASH, ph(title.text, "title").placeholder)
        val explanation = b.line(EXPLANATION)
        assertEquals(TRASH_EXPLANATION, assertIs<IphoneText.Plain>(explanation.text).text)
        assertEquals(IphoneLineLook.QUIET, explanation.look)

        // Busy: the way back is not enabled.
        val s = b.snapshot()
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val l = IphoneVaultRows.open(IphoneForm(b.m, null, {}, {}), b.m, "case", { busy }, b.screens.actions) { it }
        val walked = rowsWithMenus(l)
        assertFalse(assertIs<IphoneRow.Back>(walked.single { it.id == BACK }).enabled, "busy")
        for (id in listOf("$TRASH.x1.restore", "$TRASH.x1.purge")) {
            assertFalse(assertIs<IphoneRow.Press>(walked.single { it.id == id }).enabled, "busy: $id")
        }
        b.crashes.none()
    }

    /** Attack: a missing name drawn blank or with the wrong words; a detail or a view-only line where none belongs. */
    @Test
    fun eachItemSaysItsNameDetailTimeAndViewOnlyAsTheViewHoldsThem() {
        val b = Bed()
        b.openWith(
            listOf(
                gone("n1", "k9-named", 11L, detail = "k9-detail", vault = "k9-vault"),
                gone("n2", null, 22L, notReadYet = true),
                gone("n3", null, 33L, vault = "k9-vault-only", canPurge = false),
                gone("n4", "k9-detail-only", 44L, detail = "k9-detail-four"),
            ),
        )
        assertEquals("k9-named", assertIs<IphoneText.Plain>(b.entry("$TRASH.n1.name").title).text)
        assertEquals(IphonePlaceholder.TRASH_NOT_READ_YET, ph(b.entry("$TRASH.n2.name").title, "n2").placeholder)
        assertEquals(IphonePlaceholder.TRASH_UNREADABLE, ph(b.entry("$TRASH.n3.name").title, "n3").placeholder)

        val d1 = b.entry("$TRASH.n1.name")
        assertEquals("k9-detail \u00B7 k9-vault", assertIs<IphoneText.Plain>(assertNotNull(d1.detail)).text)
        assertTrue(d1.acts, "its presses are its menu")
        assertEquals(d1.title.shown(), d1.menuTitle?.shown(), "the dialog is titled with the item")
        assertNull(b.entry("$TRASH.n2.name").detail, "no detail, no vault")
        assertEquals("k9-vault-only", assertIs<IphoneText.Plain>(assertNotNull(b.entry("$TRASH.n3.name").detail)).text)
        assertEquals("k9-detail-four", assertIs<IphoneText.Plain>(assertNotNull(b.entry("$TRASH.n4.name").detail)).text)
        assertTrue(b.ids().none { it.endsWith(".detail") }, "no second line as a row of its own")
        assertEquals(IphoneEntryKind.LOGIN, d1.kind, "a read item's tile says its kind")
        assertEquals(IphoneEntryKind.NONE, b.entry("$TRASH.n2.name").kind, "none read: no kind")

        for ((id, at) in listOf("n1" to 11L, "n2" to 22L, "n3" to 33L, "n4" to 44L)) {
            val moment = assertIs<IphoneRow.Moment>(b.all().single { it.id == "$TRASH.$id.deleted" }, id)
            assertEquals(at, moment.atMs, id)
            val label = ph(moment.label, id)
            assertEquals(IphonePlaceholder.TRASH_DELETED_ON, label.placeholder, id)
            assertEquals(listOf(""), label.args, id)
        }
        val viewOnly = b.line("$TRASH.n3.viewOnly")
        assertEquals(IphonePlaceholder.ITEM_VIEW_ONLY, ph(viewOnly.text, "view only").placeholder)
        assertEquals(IphoneLineLook.QUIET, viewOnly.look)
        assertEquals(listOf("$TRASH.n3.viewOnly"), b.ids().filter { it.endsWith(".viewOnly") }, "only where it cannot be deleted for good")
        b.crashes.none()
    }

    /** Attack: an empty Trash drawn as nothing, or with an item's row. */
    @Test
    fun anEmptyTrashSaysTheEmptyEntryAndNoItem() {
        val b = Bed()
        b.openWith(emptyList())
        val ids = b.ids()
        val at = ids.indexOf(BACK)
        assertEquals(listOf(BACK, TITLE, EXPLANATION, "$EMPTY.mark", EMPTY, LOCK), ids.subList(at, ids.size), "$ids")
        assertEquals(IphonePlaceholder.VAULT_EMPTY, ph(b.line(EMPTY).text, "empty").placeholder)
        b.crashes.none()
    }

    /** Attack: the way back not closing, closing twice; the page over an item's page or an editor; a lock leaving it open. */
    @Test
    fun theWayBackAndALockCloseTheTrashAndAPageOrAnEditorWins() {
        val b = Bed()
        b.openWith(TWO)
        b.back()
        assertEquals(1, b.api.closes, "one close")
        assertNull(b.api.trash, "closed")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list again: ${b.ids()}")

        // An item's page and an editor win over a held Trash.
        val c = Bed()
        c.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        c.seen()
        c.openWith(TWO)
        c.screens.actions.openItem(c.fakeContent().state.items.single().itemId)
        assertNotNull(c.m.itemOnShow.value, "the bed: the page")
        assertTrue(c.ids().none { it.startsWith("$TRASH.") }, "the item's page: ${c.ids()}")
        c.screens.actions.closeItem()
        c.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(c.m.addingOnShow(), "the bed: the editor")
        assertTrue(c.ids().none { it.startsWith("$TRASH.") }, "the editor: ${c.ids()}")
        assertEquals(0, c.api.closes, "nothing closed")

        // A lock with a Trash held closes it; one without does not.
        val d = Bed()
        d.openWith(TWO)
        d.screens.actions.lock()
        d.seen()
        assertEquals(1, d.api.closes, "the lock closes the Trash")
        d.unlock()
        assertNull(d.api.trash, "the bed: nothing held")
        d.screens.actions.lock()
        d.seen()
        assertEquals(1, d.api.closes, "no Trash, no close")

        // The model's end closes a held Trash too.
        val e = Bed()
        e.openWith(TWO)
        e.m.close()
        assertEquals(1, e.api.closes, "the end closes the Trash")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
        e.crashes.none()
    }

    /** Attack: a refusal unsaid, said elsewhere or kept after another press, a good open or a lock. */
    @Test
    fun aRefusedOpenIsSaidAfterThePressUntilTheNextPress() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.settings()
        b.tap(PRESS)
        assertNull(b.api.trash, "the bed: nothing open")
        var ids = b.ids()
        assertEquals(ids.indexOf(PRESS) + 1, ids.indexOf(SAID), "$ids")
        val said = b.line(SAID)
        assertEquals("k9-refused", assertIs<IphoneText.Plain>(said.text).text)
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in ids, "Settings stands")

        // Another press of the section takes it away: Sharing's, then that page's way back.
        b.tap(IphoneVaultRows.SETTINGS_PAGES_SHARING)
        assertTrue(b.m.sharingOnShow(), "the bed: Sharing")
        b.screens.actions.closeSharing()
        b.seen()
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "the bed: Settings again: ${b.ids()}")
        assertFalse(SAID in b.ids(), "after another press: ${b.ids()}")

        // Not done with a message: said; a good open then takes it away.
        b.api.answer = ActionResult.NotDone("k9-not-done")
        b.tap(PRESS)
        assertEquals("k9-not-done", assertIs<IphoneText.Plain>(b.line(SAID).text).text)
        b.openWith(emptyList())
        b.back()
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "the bed: Settings again: ${b.ids()}")
        assertFalse(SAID in b.ids(), "after a good open: ${b.ids()}")

        // Not done with no message, and done: nothing said.
        b.api.answer = ActionResult.NotDone(null)
        b.tap(PRESS)
        assertFalse(SAID in b.ids(), "no message: ${b.ids()}")

        // A lock lets it go.
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(PRESS)
        assertTrue(SAID in b.ids(), "the bed: said")
        b.screens.actions.lock()
        b.seen()
        b.unlock()
        ids = b.ids()
        assertNull(b.m.trashSaid, "after a lock: nothing held")
        assertFalse(SAID in ids, "after a lock: $ids")
        assertTrue(IphoneVaultRows.SEARCH in ids, "the bed: the list")
        b.crashes.none()
    }

    private fun saidText(b: Bed): String? =
        b.all().singleOrNull { it.id == SAID }?.let { (it as IphoneRow.Line).text.let { t -> (t as? IphoneText.Plain)?.text ?: t.toString() } }

    /** Attack: a fault inside the engine's open drawn as an empty error line, or said nowhere. */
    @Test
    fun aFaultInTheOpenDrawsNoLineOfTheTrashAndIsSaidByTheModel() {
        val b = Bed()
        b.api.throwing = true
        b.settings()
        b.tap(PRESS)
        b.crashes.none()
        assertEquals(1, b.api.opens, "one open")
        assertNull(saidText(b), "no line held for the Trash: ${b.ids()}")
        assertNull(b.m.trashSaid, "nothing held")
        assertTrue(b.m.wentWrong.value != null || b.m.said.value != null, "said by the model: ${b.m.said.value}")
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in b.ids(), "Settings stands: ${b.ids()}")
    }

    /** Attack: a refusal with an empty message drawn as an empty error line. */
    @Test
    fun anEmptyMessageOfARefusedOpenHoldsNoLine() {
        val b = Bed()
        b.settings()
        b.api.answer = ActionResult.NotDone("")
        b.tap(PRESS)
        assertNull(saidText(b), "not done: ${b.ids()}")
        b.api.answer = ActionResult.Failed("")
        b.tap(PRESS)
        assertNull(saidText(b), "failed: ${b.ids()}")
        assertNull(b.m.trashSaid, "nothing held")
        b.crashes.none()
    }

    /** Attack: a second open while the first runs reaching the engine, or its answer not drawing the page. */
    @Test
    fun aSecondOpenWhileOneRunsIsRefusedAndTheAnswerDrawsThePage() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.open()
        assertEquals(1, b.api.opens, "first")
        b.screens.actions.openTrash {}
        assertNull(b.m.openTrashAnswering {}, "the model refuses a second open")
        b.seen()
        assertEquals(1, b.api.opens, "still one")
        b.api.gate = null
        b.api.listed = emptyList()
        g.complete(ActionResult.Ok)
        b.seen()
        assertTrue(BACK in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: an answer that comes after a lock saying itself on the next opening, or the next open not running. */
    @Test
    fun aLateAnswerAfterALockSaysNothingAndTheNextOpenRuns() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.open()
        b.screens.actions.lock()
        b.seen()
        b.unlock()
        g.complete(ActionResult.Failed("k9-late"))
        b.seen()
        assertNull(b.m.trashSaid, "late message: nothing held")
        assertNull(saidText(b), "late message: ${b.ids()}")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list: ${b.ids()}")
        b.api.gate = null
        b.api.answer = ActionResult.Ok
        b.open()
        assertEquals(2, b.api.opens, "the next open runs")
        assertTrue(BACK in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: an open refused while an editor stands, still reaching the engine. */
    @Test
    fun anOpenIsRefusedWhileAnEditorStands() {
        val b = Bed()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        assertNull(b.m.openTrashAnswering {}, "refused")
        b.screens.actions.openTrash {}
        assertEquals(0, b.api.opens, "no call")
        b.crashes.none()
    }

    /** Attack: an open that never answers leaving the press dead after the next unlock. */
    @Test
    fun anOpenThatNeverAnswersDoesNotKillThePressAfterALock() {
        val b = Bed()
        b.api.gate = CompletableDeferred()
        b.settings()
        b.tap(PRESS)
        assertEquals(1, b.api.opens, "the bed: the open waits")
        b.screens.actions.lock()
        b.seen()
        b.unlock()
        b.api.gate = null
        b.api.answer = ActionResult.Ok
        b.settings()
        assertTrue(b.press(PRESS).enabled, "the press again: ${b.ids()}")
        b.tap(PRESS)
        assertEquals(2, b.api.opens, "the next open runs")
        assertTrue(BACK in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: an answer arriving over an item's page, or after the content changed, leaving a Trash held to appear later. */
    @Test
    fun anAnswerThatArrivesOverAPageOrAfterAChangeClosesTheTrashAgain() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.open()
        b.screens.actions.openItem(b.fakeContent().state.items.single().itemId)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        b.api.gate = null
        b.api.listed = TWO
        g.complete(ActionResult.Ok)
        b.seen()
        assertEquals(1, b.api.closes, "closed at once")
        assertNull(b.api.trash, "nothing held")
        b.screens.actions.closeItem()
        b.seen()
        assertTrue(b.ids().none { it.startsWith("$TRASH.") }, "no Trash page unasked: ${b.ids()}")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list: ${b.ids()}")

        val c = Bed()
        val h = CompletableDeferred<ActionResult>()
        c.api.gate = h
        c.open()
        c.screens.actions.lock()
        c.seen()
        c.unlock()
        c.api.gate = null
        c.api.listed = TWO
        h.complete(ActionResult.Ok)
        c.seen()
        assertEquals(1, c.api.closes, "closed at once")
        assertNull(c.api.trash, "nothing held")
        assertTrue(c.ids().none { it.startsWith("$TRASH.") }, "no Trash page unasked: ${c.ids()}")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a done open arriving over a new item's editor leaving the Trash held, to appear once the editor is left. */
    @Test
    fun aDoneOpenOverTheNewItemsEditorClosesTheTrashAndTheListFollowsTheEditor() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.open()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        val adding = assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        b.api.gate = null
        b.api.listed = TWO
        g.complete(ActionResult.Ok)
        b.seen()
        assertEquals(1, b.api.closes, "closed at once")
        assertNull(b.api.trash, "nothing held")
        b.screens.actions.askLeaveAddingItem(adding.number)
        b.screens.actions.leaveAddingItem(adding.number)
        b.seen()
        assertNull(b.m.addingOnShow(), "the bed: the editor left")
        assertTrue(BACK !in b.ids() && b.ids().none { it.startsWith("$TRASH.") }, "no Trash page: ${b.ids()}")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: two deleted items of one name drawn under one id; a scene of the fakes whose list no longer builds. */
    @Test
    fun noIdStandsTwiceAndEverySceneStillBuilds() {
        val b = Bed()
        b.openWith(listOf(gone("s1", "k9-same", 1L), gone("s2", "k9-same", 1L), gone("s3", null, 1L), gone("s4", null, 1L)))
        val ids = b.ids()
        assertNoTwice(ids, "the page")
        for (id in listOf("s1", "s2", "s3", "s4")) assertTrue("$TRASH.$id.name" in ids, "$id: $ids")
        b.crashes.none()

        val scenes = FakeScene.entries
        assertTrue(scenes.size < 200, "the bed: a bounded walk")
        for (scene in scenes) {
            val c = Bed(scene)
            assertNoTwice(c.ids(), scene.name)
            c.crashes.none()
        }
    }
}
