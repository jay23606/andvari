package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.GeneratorSettings
import io.silencelen.andvari.core.app.HealthOfferView
import io.silencelen.andvari.core.app.HealthTilesView
import io.silencelen.andvari.core.app.HealthView
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.Subscription
import io.silencelen.andvari.core.app.content.ContentNoticeKind
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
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
 * The offer of a new password for a login that refused its password saves the made password to that login first, as
 * the other apps do: the login's own page then says the next step; a save that failed opens the login's editor holding
 * the made password as work not saved yet. Only the password leaves the login's kept fields.
 */
class IphoneHealthOfferSavesFirstTest {
    /** The fake with its ask, handing its open content with a health view this bed sets; it notes what the offer asks. */
    private class Offering(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view()
        val asked = ArrayList<String>()
        val saved = ArrayList<LoginInput>()
        val told = ArrayList<Boolean>()

        /** What the generator answers. */
        var made: String = MADE

        /** Where set, the kept form cannot be opened. */
        var noForm = false

        /** Where set, the save answers it, and the engine saves nothing. */
        var answer: ActionResult? = null

        /** Where set, the save's answer waits for it. */
        var hold: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            var open = false

            override val state: ContentState get() = inner.state.with(if (open) view else null)

            private val listeners = LinkedHashMap<Int, (ContentState) -> Unit>()
            private var nextListener = 0

            override fun observe(listener: (ContentState) -> Unit): Subscription {
                val key = nextListener++
                listeners[key] = listener
                val under = inner.observe { listener(it.with(if (open) view else null)) }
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

            override fun answerBadOffer(opening: Boolean) {
                asked += "offer:bad:$opening"
            }

            override fun generatePassword(settings: GeneratorSettings): String {
                asked += "generate"
                return made
            }

            override fun keptLoginForm(itemId: String): LoginInput? = if (noForm) null else inner.keptLoginForm(itemId)

            override fun editorUnsaved(unsaved: Boolean) {
                told += unsaved
                inner.editorUnsaved(unsaved)
            }

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                asked += "save"
                saved += input
                val r = answer ?: inner.saveLogin(itemId, input, vaultId)
                hold?.await()
                return r
            }
        }

        override val snapshot: AppSnapshot get() = fake.snapshot

        val flow = MutableStateFlow(fake.snapshot)
        override val snapshots: StateFlow<AppSnapshot> get() = flow

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Offering(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val login: String

        init {
            login = content().seed(
                FakeVaultContent.PERSONAL_VAULT_ID,
                ItemDoc(type = "login", name = NAME, notes = NOTE, login = LoginData(USER, STORED, listOf(SITE), CODE_KEY)),
            )
            // These cases are of the offer's save, not of the ask: it is off.
            api.fake.askOff()
            seen()
        }

        fun content(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun seen() {
            api.flow.value = api.snapshot
            m.onSnapshot(api.snapshot)
        }

        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }

        fun tap(id: String) {
            assertIs<IphoneRow.Press>(row(id), id).tap.press(emptyMap())
            seen()
        }

        /** Password health, its offer of a new password for the login, and that offer's press. */
        fun offer() {
            actions.openHealth()
            seen()
            api.view = api.view.copy(offerBad = HealthOfferView(login, NAME))
            seen()
            tap("$NEW.$login")
        }

        fun stored(field: SecretField = SecretField.PASSWORD): String = content().revealSecret(login, field).orEmpty()

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** The offer's next step drawn now, as its line's entry; null where none is drawn. */
        fun step(): String? {
            val line = all().filter { it.id == STEP }.singleOrNull() ?: return null
            return assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(line).text, "the step is an entry's line").placeholder.name
        }
    }

    private companion object {
        const val NEW = "vault.health.offer.bad.new"
        const val STEP = "vault.item.offerStep"
        const val STEP_CLOSE = "vault.item.offerStep.close"
        const val EDIT = "vault.item.edit."
        const val NAME = "o4-bank"
        const val USER = "o4-user"
        const val STORED = "o4-old1"
        const val MADE = "o4-New2"
        const val NOTE = "o4-note"
        const val CODE_KEY = "otpauth://totp/o4?secret=JBSWY3DPEHPK3PXP"
        const val SITE = "https://o4.example"
        const val REFUSED = "o4-refused"
        const val SAVED_LINE = "HEALTH_NEW_PASSWORD_SAVED"
        const val SITE_LINE = "HEALTH_NEW_PASSWORD_SITE_STEP"

        fun view() = HealthView(HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null)

        fun ContentState.with(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )
    }

    /**
     * Attack: the made password held only by an editor that a lock throws away, a Save still needed, the page without its
     * saved line, or the next unlock saying it as unsaved.
     */
    @Test
    fun theMadePasswordIsSavedFirstAndAfterALockAndAnUnlockItIsStillThere() {
        val b = Bed()
        b.offer()
        assertEquals(listOf("offer:bad:true", "close", "generate", "save"), b.api.asked, "answered once, health let go, made once, saved once")
        assertEquals(MADE, b.stored(), "the login holds the made password")
        val page = assertNotNull(b.m.itemOnShow.value, "a page stands")
        assertEquals(b.login, page.itemId, "the login's page")
        assertNull(page.editor, "no editor: nothing waits for a Save")
        assertEquals(SAVED_LINE, b.step(), "the page says it is saved, and to change it on the site: ${b.ids()}")
        assertEquals(IphoneVaultRows.OFFER_STEP_ANNOUNCED, assertIs<IphoneRow.Line>(b.row(STEP)).announceKey, "a status line, said once as it appears")
        assertTrue("$STEP_CLOSE.${b.login}" in b.ids(), "with its Close: ${b.ids()}")
        assertEquals(emptyList(), b.api.told, "nothing told as work not saved")
        b.lock()
        b.unlock()
        assertEquals(MADE, b.stored(), "still there after a lock and an unlock")
        assertEquals(emptyList(), assertNotNull(b.m.content.value, "opened again").state.lockCut, "nothing said as unsaved")
        b.crashes.none()
    }

    /**
     * Attack: a failed save that loses the made password, says the site step, opens no editor, says nothing of why, or
     * is not said after a lock.
     */
    @Test
    fun aFailedSaveOpensTheLoginsEditorHoldingTheMadePasswordAsWorkNotSaved() {
        val b = Bed()
        b.api.answer = ActionResult.Failed(REFUSED)
        b.offer()
        assertEquals(STORED, b.stored(), "nothing saved")
        val editor = assertNotNull(b.m.itemOnShow.value?.editor, "the login's editor stands: ${b.ids()}")
        val root = EDIT + editor.number
        assertEquals(REFUSED, assertIs<IphoneRow.Line>(b.row("$root.said"), "the save's own words").text.shown())
        assertNull(b.step(), "never the site step")
        assertEquals(listOf(true), b.api.told, "the editor holds work not saved yet, told once")
        val field = assertIs<IphoneRow.Input>(b.row("$root.password"))
        assertEquals(MADE, assertNotNull(field.start, "the field has a start").start(), "the editor holds the made password")
        b.lock()
        b.unlock()
        val state = assertNotNull(b.m.content.value, "opened again").state
        assertEquals(listOf("EDIT"), state.lockCut.map { it.kind.name }, "a lock closed the editor with work not saved: said once")
        assertEquals(NAME, state.lockCut.single().name, "of that login")
        val lines = b.all().filterIsInstance<IphoneRow.Line>().map { it.text.shown() }
        assertTrue(state.lockCut.single().line in lines, "that line is drawn: $lines")
        assertEquals(STORED, b.stored(), "nothing saved")
        b.crashes.none()
    }

    /**
     * Attack: the offer's save types over, reads out or clears a kept field other than the password (the notes, the
     * one-time key), on the road that saves or the one that fails.
     */
    @Test
    fun onlyThePasswordLeavesTheKeptFieldsOnBothRoads() {
        for (fails in listOf(false, true)) {
            val what = if (fails) "a failed save" else "a save"
            val b = Bed()
            val kept = assertNotNull(b.content().keptLoginForm(b.login), "the bed: the kept form").keptFields
            assertEquals(setOf(SecretField.PASSWORD, SecretField.NOTES, SecretField.TOTP_SECRET), kept, "the bed: three kept fields")
            if (fails) b.api.answer = ActionResult.Failed(REFUSED)
            b.offer()
            val input = b.api.saved.singleOrNull()
            assertNotNull(input, "$what: the offer's save was asked once")
            assertEquals(kept - SecretField.PASSWORD, input.keptFields, "$what: only the password left the kept fields")
            assertEquals("", input.notes, "$what: the notes are kept, never read")
            assertEquals("", input.totp, "$what: the one-time key is kept, never read")
            assertEquals(MADE, input.password, "$what: the made password")
            assertEquals(if (fails) STORED else MADE, b.stored(), "$what: the password")
            assertEquals(NOTE, b.stored(SecretField.NOTES), "$what: the notes as stored")
            assertEquals(CODE_KEY, b.stored(SecretField.TOTP_SECRET), "$what: the one-time key as stored")
            b.crashes.none()
        }
    }

    /** Attack: a save that waits said as saved, the site step before the content's waiting line, or no site step. */
    @Test
    fun aSaveThatWaitsSaysTheContentsWaitingLineThenTheSiteStep() {
        val b = Bed()
        b.content().setOffline(true)
        b.offer()
        assertEquals(listOf("offer:bad:true", "close", "generate", "save"), b.api.asked, "saved once")
        val state = assertNotNull(b.m.content.value).state
        assertEquals(ContentNoticeKind.QUEUED, state.noticeKind, "the bed: the content says the save waits")
        assertEquals(SITE_LINE, b.step(), "the site step alone: ${b.ids()}")
        val ids = b.ids()
        val notice = ids.indexOfFirst { it.startsWith("${IphoneVaultRows.CONTENT_NOTICE}.") }
        assertTrue(notice >= 0 && notice < ids.indexOf(STEP), "the content's waiting line first: $ids")
        assertNull(b.m.itemOnShow.value?.editor, "no editor")
        assertEquals(MADE, b.stored(), "the login holds the made password on this device")
        b.crashes.none()
    }

    /** Attack: the two lines missing, or saying other words or another gloss than the Android app's entries of the same name. */
    @Test
    fun theTwoLinesAreTheAndroidAppsEntriesCharacterForCharacter() {
        val android = listOf(
            Triple(
                SAVED_LINE,
                "the new password is saved; change it on the site",
                "The new password is saved. Now change it on the site. If the site doesn't take it, the old one is in this item's earlier versions.",
            ),
            Triple(SITE_LINE, "now change it on the site", "Now change it on the site."),
        )
        for ((name, gloss, words) in android) {
            val entry = assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == name }, "$name is missing")
            assertEquals(gloss, entry.gloss, name)
            assertEquals(words, entry.words, name)
            assertEquals(words, IphoneSentences.placeholder(entry).shown(), "$name is shown as its words")
        }
    }

    /** Attack: a password saved where none was made or the kept form could not be opened, an editor opened, or no line said. */
    @Test
    fun noPasswordMadeOrNoKeptFormSavesNothingAndSaysTheModelsLine() {
        for (road in listOf("nothing made", "no kept form")) {
            val b = Bed()
            if (road == "nothing made") b.api.made = "" else b.api.noForm = true
            b.offer()
            assertFalse("save" in b.api.asked, "$road: nothing saved")
            assertEquals(STORED, b.stored(), "$road: the stored password stands")
            assertEquals(b.login, b.m.itemOnShow.value?.itemId, "$road: the login's page stands")
            assertNull(b.m.itemOnShow.value?.editor, "$road: no editor")
            assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(b.api, b.m), "$road: the model's line")
            assertNull(b.step(), "$road: no step")
            b.crashes.none()
        }
    }

    /** Attack: while the save runs, a press of the login's page acts, an editor of it opens, or a step is said early. */
    @Test
    fun whileTheSaveRunsThePageWaitsAndNoEditorOpens() {
        val b = Bed()
        val hold = CompletableDeferred<Unit>()
        b.api.hold = hold
        b.offer()
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the login's page stands while its save runs")
        assertNull(b.step(), "nothing said yet")
        val back = assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK))
        assertFalse(back.enabled, "its way back waits")
        val presses = b.all().filterIsInstance<IphoneRow.Press>().filter { it.id.startsWith("vault.item.") }
        assertTrue(presses.isNotEmpty(), "the bed: the page's presses")
        assertEquals(emptyList(), presses.filter { it.enabled }.map { it.id }, "every press of the page waits")
        b.m.openItemEditor(b.login)
        b.actions.askDeleteItem(b.login)
        b.seen()
        assertNull(b.m.itemOnShow.value?.editor, "no editor opens while the save runs")
        assertFalse(assertNotNull(b.m.itemOnShow.value).deleteAsked, "no delete is asked while the save runs")
        hold.complete(Unit)
        b.seen()
        assertEquals(SAVED_LINE, b.step(), "the answer: the step")
        assertTrue(assertIs<IphoneRow.Press>(b.row("${EDIT}${b.login}")).enabled, "the page's Edit again")
        b.m.openItemEditor(b.login)
        b.seen()
        assertNotNull(b.m.itemOnShow.value?.editor, "an editor opens once the save answered")
        b.crashes.none()
    }

    /**
     * Attack: the page's own step drawn on another page, on the same login's page opened again, after its Close, or for a
     * page left before the answer, which says the step once in the form that names the login instead.
     */
    @Test
    fun theStepStandsOnThatPageAloneUntilItsClose() {
        val b = Bed()
        b.offer()
        assertEquals(SAVED_LINE, b.step(), "the bed: the step")
        b.tap("$STEP_CLOSE.${b.login}")
        assertNull(b.step(), "its Close takes it away")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "and the page stays")

        val left = Bed()
        left.offer()
        left.actions.closeItem()
        left.seen()
        assertTrue(IphoneVaultRows.SEARCH in left.ids(), "the bed: the list: ${left.ids()}")
        assertNull(left.step(), "not on the list")
        left.m.openItem(left.login)
        left.seen()
        assertNull(left.step(), "not on the same login's page opened again")

        val early = Bed()
        val hold = CompletableDeferred<Unit>()
        early.api.hold = hold
        early.offer()
        early.actions.closeItem()
        early.seen()
        hold.complete(Unit)
        early.seen()
        assertNull(early.step(), "the page's own step for a page left is drawn nowhere")
        assertEquals(1, early.ids().count { it == IphoneVaultRows.OFFER_SAVED }, "the step is said once, naming the login: ${early.ids()}")
        assertEquals(MADE, early.stored(), "and the password is saved all the same")
        early.m.openItem(early.login)
        early.seen()
        assertNull(early.step(), "nor the page's own step on the login's page opened after it")
        b.crashes.none()
        left.crashes.none()
        early.crashes.none()
    }
}
