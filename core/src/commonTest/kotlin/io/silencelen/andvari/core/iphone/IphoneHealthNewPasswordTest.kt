package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The third press of the offer for a login that refuses its password: a generated password, saved to the login first;
 * the login's editor holds it only where that save failed.
 */
class IphoneHealthNewPasswordTest {
    /** The fake with its ask, handing its open content with a health view this bed sets; it notes each call the page and the editor ask. */
    private class Healthy(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view()
        var stateBusy = false
        var snapshotBusy = false
        var stopped = false
        val asked = ArrayList<String>()
        val made = ArrayList<GeneratorSettings>()
        /** Where set, the generator answers an empty text. */
        var emptyMade = false
        /** Where set, the save answers it, and the engine saves nothing. */
        var refused: ActionResult? = null
        val waiting = ArrayList<CompletableDeferred<ActionResult>>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null, stateBusy, stopped)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null, stateBusy, stopped)) }
                return object : Subscription {
                    override fun close() {
                        listeners.remove(key)
                        under.close()
                    }
                }
            }

            fun hand() {
                for (l in listeners.values.toList()) l(state)
            }

            override fun openHealth() {
                open = true
                hand()
            }

            override fun closeHealth() {
                if (open) asked += "close"
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            private suspend fun act(what: String): ActionResult {
                asked += what
                val d = CompletableDeferred<ActionResult>()
                waiting += d
                return d.await()
            }

            override suspend fun checkBreaches(): ActionResult = act("breaches")
            override suspend fun trashGoneLogin(): ActionResult = act("offer:trash")

            override fun keepGoneLogin() {
                asked += "offer:keep"
            }

            override fun answerBadOffer(opening: Boolean) {
                asked += "offer:bad:$opening"
            }

            override fun generatePassword(settings: GeneratorSettings): String {
                asked += "generate"
                made += settings
                return if (emptyMade) "" else MADE
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked += "save"
                return refused ?: inner.saveLogin(itemId, input, vaultId)
            }
        }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (!snapshotBusy) s else AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
            }

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        fun renew() {
            handed = null
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Healthy(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val login: String

        init {
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "h7-bank", "h7-user", STORED, "https://h7.example")
            // These cases are of the offer's made password, not of the ask (IphoneOneRoadTest has those): it is off.
            api.fake.askOff()
            seen()
        }

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        /** The press [id]; for a press of the offers, the one drawn now, whose id holds its login's. */
        fun press(id: String): IphoneRow.Press =
            assertIs<IphoneRow.Press>(all().single { if (id in PRESSES) it.id.startsWith("$id.") else it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            actions.openHealth()
            seen()
            assertTrue(BACK in ids(), "the bed: the page: ${ids()}")
        }

        /** The page's tab [part] (passwords, duplicates or checked) chosen as a press of its segment chooses it: only that part is drawn. */
        fun tab(part: String) {
            assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).tap.press(emptyMap())
            seen()
            assertTrue(assertIs<IphoneRow.Pick>(all().single { it.id == "vault.health.tabs.$part" }, part).chosen, "the bed: the $part tab is chosen after its press")
        }

        /** The offer for the login [bad] refusing its password, and where [gone] is given the one for [gone] marked as gone. */
        fun offers(gone: String?, bad: String?) {
            api.view = api.view.copy(
                offerDelete = gone?.let { HealthOfferView(it, "h7-gone-$it") },
                offerBad = bad?.let { HealthOfferView(it, "h7-bad-$it") },
            )
            seen()
        }

        fun answer(r: ActionResult) {
            val d = api.waiting.last()
            assertFalse(d.isCompleted, "the bed: an action waits")
            d.complete(r)
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** The editor standing now, by its number. */
        fun editor(): IphoneTrustModel.ItemEditor = assertNotNull(m.itemOnShow.value?.editor, "an editor stands: ${ids()}")
        fun editRoot(): String = EDIT + editor().number
        fun field(): IphoneRow.Input = assertIs(row(editRoot() + ".password"))

        /** The Show press under the kept password of the editor standing now, tapped: the stored password comes through the ask. */
        fun showPassword() {
            assertIs<IphoneRow.Press>(row(editRoot() + ".password.show")).tap.press(emptyMap())
            seen()
        }
        fun stored(): String = assertNotNull(api.fake.fakeContent).revealSecret(login, SecretField.PASSWORD).orEmpty()

        /** Every row's id and every plain line's text drawn now. */
        fun drawn(): List<String> = all().flatMap { r ->
            listOf(r.id) + ((r as? IphoneRow.Line)?.text as? IphoneText.Plain)?.text.let { if (it == null) emptyList() else listOf(it) }
        }
    }

    private companion object {
        const val BACK = "vault.health.back"
        const val SAID = "vault.health.said"
        const val CHECK_BREACHES = "vault.health.checkBreaches"
        const val KEEP = "vault.health.offer.gone.keep"
        const val TRASH = "vault.health.offer.gone.trash"
        const val LATER = "vault.health.offer.bad.later"
        const val OPEN = "vault.health.offer.bad.open"
        const val NEW = "vault.health.offer.bad.new"
        const val EDIT = "vault.item.edit."
        const val STORED = "h7-stored-Word"
        const val MADE = "h7-Made-2-q"
        const val REFUSED = "h7-refused"

        val PRESSES = listOf(KEEP, TRASH, LATER, OPEN, NEW)

        fun view() = HealthView(HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null)

        fun ContentState.with(h: HealthView?, isBusy: Boolean, isStopped: Boolean): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped || isStopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /** Every press of the offer for [bad], tapped as kept, and the new call asked directly for [bad]. */
    private fun pressAll(b: Bed, kept: List<IphoneRow.Press>, bad: String) {
        assertTrue(kept.size < 50, "the bed: a bounded walk")
        for (p in kept) p.tap.press(emptyMap())
        b.actions.makeBadOfferPassword(bad)
        b.seen()
    }

    /** Attack: the press missing, before the press that opens the login, under the offer for a login marked as gone, enabled while nothing can be saved. */
    @Test
    fun thePressStandsAfterOpenTheItemAndOnlyWhileTheVaultCanBeWritten() {
        val b = Bed()
        b.open()
        b.offers("x", null)
        assertTrue(b.ids().none { it.startsWith("$NEW.") }, "not under the offer for a login marked as gone: ${b.ids()}")
        b.offers("x", b.login)
        val ids = b.ids()
        assertEquals(ids.indexOf("$OPEN.${b.login}") + 1, ids.indexOf("$NEW.${b.login}"), "after the press that opens the login: $ids")
        assertEquals(1, ids.count { it.startsWith("$NEW.") }, "$ids")
        assertEquals(IphonePlaceholder.HEALTH_NEW_PASSWORD, assertIs<IphoneText.Ph>(b.press(NEW).label).placeholder)
        assertTrue(b.press(NEW).enabled, "enabled while the vault can be written")

        val shapes: List<Pair<String, (Bed, Boolean) -> Unit>> = listOf(
            "stopped" to { x, on -> x.api.stopped = on },
            "content busy" to { x, on -> x.api.stateBusy = on },
            "engine busy" to { x, on -> x.api.snapshotBusy = on },
        )
        assertTrue(shapes.size < 50, "the bed: a bounded walk")
        for ((name, set) in shapes) {
            set(b, true)
            b.seen()
            assertFalse(b.press(NEW).enabled, "$name: the press")
            assertEquals(b.press(TRASH).enabled, b.press(NEW).enabled, "$name: as the trash press")
            pressAll(b, listOf(b.press(NEW)), b.login)
            assertEquals(emptyList(), b.api.asked, "$name: nothing asked")
            assertNull(b.m.itemOnShow.value, "$name: nothing opened")
            set(b, false)
            b.seen()
        }
        assertTrue(b.press(NEW).enabled, "enabled again")
        b.crashes.none()
    }

    /** Attack: the answer twice or missing, health left standing, another login's page, the made text left unsaved in an editor, no save asked. */
    @Test
    fun thePressAnswersOnceAndSavesAGeneratedPasswordToThatLoginFirst() {
        val b = Bed()
        b.open()
        b.offers(null, b.login)
        b.tap(NEW)
        assertEquals(listOf("offer:bad:true", "close", "generate", "save"), b.api.asked, "answered once, health let go, the password made, then saved")
        assertFalse(b.m.healthOnShow(), "health left")
        assertFalse(BACK in b.ids(), "${b.ids()}")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "that login's page")
        assertNull(b.m.itemOnShow.value?.editor, "no editor")
        assertEquals(MADE, b.stored(), "the made password is saved")
        b.crashes.none()
    }

    /**
     * Attack: the generator asked twice or with other settings, the made text in an id or a line, the made text handed to
     * an editor opened after the save, a second save asked when that editor is left.
     */
    @Test
    fun theGeneratorIsAskedOnceAsTheEditorsOwnAndLeavingSavesNothing() {
        val b = Bed()
        b.open()
        b.offers(null, b.login)
        b.tap(NEW)
        assertEquals(listOf(GeneratorSettings.standard), b.api.made, "the editor's own settings, once")
        val drawn = b.drawn()
        assertTrue(drawn.none { MADE in it }, "the made text drawn: $drawn")
        // An editor opened after the save starts empty and kept: the saved password is never read.
        b.m.openItemEditor(b.login)
        b.seen()
        assertEquals("", assertNotNull(b.field().start).start(), "empty and kept, never the made text")
        assertNotNull(b.field().kept, "kept")
        assertEquals(1, b.api.made.size, "asked once")

        val root = b.editRoot()
        assertIs<IphoneRow.Back>(b.row("$root.back")).tap.press(emptyMap())
        assertIs<IphoneRow.Ask>(b.row("$root.leave.ask")).yes.tap.press(emptyMap())
        b.seen()
        assertNull(b.m.itemOnShow.value?.editor, "the editor left")
        assertEquals(1, b.api.asked.count { it == "save" }, "the offer's one save, and no other")
        assertEquals(MADE, b.stored(), "nothing changed after the offer's save")
        b.crashes.none()
    }

    /** Attack: a press kept from an offer for another login, or from an offer that went, answering, opening or generating. */
    @Test
    fun aPressKeptFromAnotherOfferOrOneThatWentDoesNothing() {
        val b = Bed()
        b.open()
        b.offers(null, b.login)
        val kept = listOf(b.press(NEW))
        b.offers(null, "h7-other")
        pressAll(b, kept, b.login)
        assertEquals(emptyList(), b.api.asked, "an offer for another login: nothing asked")
        assertNull(b.m.itemOnShow.value, "nothing opened")
        assertTrue(BACK in b.ids(), "health stands")

        b.offers(null, null)
        pressAll(b, kept, b.login)
        assertEquals(emptyList(), b.api.asked, "no offer: nothing asked")
        assertNull(b.m.itemOnShow.value, "nothing opened")
        assertTrue(b.api.made.isEmpty(), "nothing generated")
        b.crashes.none()
    }

    /** Attack: a password made for a login that is not there, an empty editor or an empty page standing, a line said. */
    @Test
    fun aLoginThatLeftTheVaultGetsNoPasswordAndNoEmptyPage() {
        val b = Bed()
        b.open()
        b.offers(null, "h7-left")
        b.tap(NEW)
        assertEquals(listOf("offer:bad:true", "close"), b.api.asked, "the answer, as the press that opens the login gives it, and nothing made")
        assertTrue(b.api.made.isEmpty(), "nothing generated")
        assertNull(b.m.itemOnShow.value, "no page, no editor")
        assertFalse(b.m.healthOnShow(), "health left")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the vault's list stands: ${b.ids()}")
        assertFalse(SAID in b.ids(), "${b.ids()}")
        b.crashes.none()
    }

    /** Attack: the made text a failed save left in the login's editor kept past a lock, a new content or the model's close, or drawn after them. */
    @Test
    fun theMadeTextIsLetGoAsTheEditorsOwnIs() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a lock" to { x ->
                x.actions.lock()
                x.seen()
            },
            "a new content" to { x ->
                x.api.renew()
                x.seen()
            },
            "the model's close" to { x -> x.m.close() },
        )
        assertTrue(roads.size < 50, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val x = Bed()
            x.api.refused = ActionResult.Failed(REFUSED)
            x.open()
            x.offers(null, x.login)
            x.tap(NEW)
            val hold = x.editor().generated
            assertEquals(MADE, hold.text, "$name: the bed: held until the field asks")
            val start = assertNotNull(x.field().start)
            road(x)
            assertNull(hold.text, "$name: let go")
            assertTrue(start.start() != MADE, "$name: a kept start hands nothing of it")
            if (name == "the model's close") continue
            if (name == "a lock") x.unlock()
            assertTrue(x.drawn().none { MADE in it }, "$name: nothing of it drawn")
            assertNull(x.m.itemOnShow.value?.editor, "$name: no editor")
            x.crashes.none()
        }
    }

    /** Attack: a new call with no fault row, an id twice or outside the vault's, the editor's own Generate press changed. */
    @Test
    fun everyNewCallHasItsFaultRowAndTheIdsAreSafe() {
        val names = faultRows.map { it.name }
        val calls = listOf("makeBadOfferPassword")
        for (call in calls) assertEquals(1, names.count { it == "actions.$call" }, call)

        val b = Bed()
        b.open()
        b.offers(b.login, b.login)
        // The page draws one part at a time under its tabs: the sweep of the page runs under each of the three.
        for (part in listOf("passwords", "duplicates", "checked")) {
            b.tab(part)
            val ids = b.ids()
            assertEquals(ids.distinct(), ids, "$part: $ids")
            for (id in ids) assertTrue(id.startsWith("vault."), "$part: $id")
        }
        b.tap(NEW)
        val page = b.ids()
        assertEquals(page.distinct(), page, "$page")
        for (id in page) assertTrue(id.startsWith("vault."), id)
        // The login's editor, opened after the save, keeps its own Generate press.
        b.m.openItemEditor(b.login)
        b.seen()
        val edit = b.ids()
        assertEquals(edit.distinct(), edit, "$edit")
        for (id in edit) assertTrue(id.startsWith("vault."), id)
        val root = b.editRoot()
        assertTrue("$root.generate" in edit, "the editor's own Generate stands: $edit")
        assertTrue(b.press("$root.generate").enabled, "and is enabled")
        b.crashes.none()
    }

    /** Attack: any of the four quiet presses of the offers drawn enabled, or asking, while a breach check waits for its answer. */
    @Test
    fun whileAPageActionWaitsTheOfferPressesAreDisabledAndAskNothing() {
        val b = Bed()
        b.open()
        b.offers(b.login, b.login)
        b.tap(CHECK_BREACHES)
        assertEquals(listOf("breaches"), b.api.asked, "the bed: a check waits")
        assertTrue(b.actions.healthBreachesRuns, "the bed: it waits")
        val four = listOf(KEEP, LATER, OPEN, NEW)
        for (p in four) assertFalse(b.press(p).enabled, "while it waits: $p")
        val kept = four.map { b.press(it) }
        pressAll(b, kept, b.login)
        b.actions.keepGoneLogin(b.login) {}
        b.actions.declineBadOffer(b.login) {}
        b.actions.openBadOffer(b.login)
        b.seen()
        assertEquals(listOf("breaches"), b.api.asked, "while it waits: nothing asked")
        assertNull(b.m.itemOnShow.value, "nothing opened")

        b.answer(ActionResult.Ok)
        assertFalse(b.actions.healthBreachesRuns, "the answer came")
        for (p in four) assertTrue(b.press(p).enabled, "after the answer: $p")
        b.tap(KEEP)
        b.tap(LATER)
        assertEquals(listOf("breaches", "offer:keep", "offer:bad:false"), b.api.asked, "they ask again")
        b.tap(OPEN)
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the login's page opens")
        b.actions.closeItem()
        b.seen()
        b.open()
        b.tap(NEW)
        assertEquals(listOf("breaches", "offer:keep", "offer:bad:false", "offer:bad:true", "close", "offer:bad:true", "close", "generate", "save"), b.api.asked)
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the login's page, its new password saved")
        b.crashes.none()
    }

    /**
     * A generator that answers an empty text saves nothing, never a made empty text over the login's stored password:
     * the login's page stands with no editor, and the model's line is said.
     */
    @Test
    fun anEmptyGeneratedTextSavesNothingAndSaysTheModelsLine() {
        val b = Bed()
        b.api.emptyMade = true
        b.open()
        b.offers(null, b.login)
        b.tap(NEW)
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the login's page stands")
        assertNull(b.m.itemOnShow.value?.editor, "no editor")
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "the model's line")
        assertFalse("save" in b.api.asked, "no save asked")
        assertEquals(STORED, b.stored(), "nothing saved")
        b.crashes.none()
    }

    /**
     * The made text, once saved, is held by no editor, and the next editors of another login and of the same login start
     * their passwords kept, never the made text, their Show bringing their stored passwords (the saved one for the same
     * login).
     */
    @Test
    fun theMadeTextIsGoneForTheNextEditorsOfAnotherLoginAndOfTheSameLogin() {
        val b = Bed()
        val otherStored = "h7-other-Word"
        val other = assertNotNull(b.api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "h7-shop", "h7-user2", otherStored, "https://h7b.example")
        b.seen()
        b.open()
        b.offers(null, b.login)
        b.tap(NEW)
        assertNull(b.m.itemOnShow.value?.editor, "no editor holds the made text")
        b.actions.closeItem()
        b.seen()
        b.m.openItem(other)
        b.m.openItemEditor(other)
        b.seen()
        assertEquals("", assertNotNull(b.field().start).start(), "another login's editor: kept, nothing made")
        b.showPassword()
        assertEquals(otherStored, assertNotNull(b.field().start).start(), "another login's editor, through its Show")
        b.actions.closeItem()
        b.seen()
        b.m.openItem(b.login)
        b.m.openItemEditor(b.login)
        b.seen()
        assertEquals("", assertNotNull(b.field().start).start(), "the same login's editor again: kept, nothing made")
        b.showPassword()
        assertEquals(MADE, assertNotNull(b.field().start).start(), "the same login's editor again, through its Show: the saved password")
        assertEquals(1, b.api.asked.count { it == "save" }, "the offer's one save, and no other")
        b.crashes.none()
    }

    /** A call for a login whose editor already stands while health is on show asks nothing and keeps that editor with nothing made. */
    @Test
    fun anEditorAlreadyStandingIsKeptAndTheCallAsksNothing() {
        val b = Bed()
        b.open()
        b.offers(null, b.login)
        b.m.openItem(b.login)
        b.m.openItemEditor(b.login)
        b.seen()
        val number = b.editor().number
        b.actions.makeBadOfferPassword(b.login)
        b.seen()
        assertEquals(emptyList(), b.api.asked, "nothing asked")
        assertEquals(number, b.m.itemOnShow.value?.editor?.number, "the same editor")
        assertNull(b.editor().generated.text, "nothing made")
        b.crashes.none()
    }

    /** The editor of a failed save: its Back before the made text is handed lets it go and leaves the stored password unchanged. */
    @Test
    fun backBeforeTheMadeTextIsHandedLetsItGoAndChangesNothing() {
        val b = Bed()
        b.api.refused = ActionResult.Failed(REFUSED)
        b.open()
        b.offers(null, b.login)
        b.tap(NEW)
        val e = b.editor()
        assertIs<IphoneRow.Back>(b.row("${b.editRoot()}.back")).tap.press(emptyMap())
        b.seen()
        assertNull(e.generated.text, "Back lets the made text go")
        assertEquals(STORED, b.stored(), "the stored password is unchanged")
        b.crashes.none()
    }
}
