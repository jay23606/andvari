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
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The offer of a new password whose save answered done after the login's page that asked for it was gone (a lock took
 * the page while the save ran): the next step is said once, in the form that names the login by its stored name,
 * wherever the person is once the vault is open again, without the login being opened again, and never a second time.
 * The page that still stands says its own step only; a save that failed, or that still waits on this device, says no
 * named form; a login whose name shows nothing takes the form for a login with no name.
 */
class IphoneHealthOfferNamedStepTest {
    /** The fake with its ask, handing its open content with a health view this bed sets; its save can be held or answered. */
    private class Offering(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var view: HealthView = view()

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
                open = false
                hand()
            }

            override fun refreshHealth() = Unit

            override fun answerBadOffer(opening: Boolean) = Unit

            override fun generatePassword(settings: GeneratorSettings): String = MADE

            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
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

    /** The iPhone's model and screens over the fake with the vault open and one login, named [name]. */
    private class Bed(val name: String = NAME) {
        val crashes = Crashes()
        val api = Offering(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val login: String

        init {
            login = content().seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = name, login = LoginData(USER, STORED, listOf(SITE))))
            // These cases are of the offer's step, not of the ask: it is off.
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
            api.view = api.view.copy(offerBad = HealthOfferView(login, name))
            seen()
            tap("$NEW.$login")
        }

        fun lock() {
            actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        fun stored(): String = content().revealSecret(login, SecretField.PASSWORD).orEmpty()

        /** The named step's lines drawn now. */
        fun named(): List<IphoneRow> = all().filter { it.id == NAMED }

        /** The page's own step drawn now, as its line's entry; null where none is drawn. */
        fun step(): String? {
            val line = all().filter { it.id == STEP }.singleOrNull() ?: return null
            return assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(line).text, "the step is an entry's line").placeholder.name
        }

        /** The offer taken with its save held, the login's page taken by a lock, the save's answer, then the vault open again. */
        fun answeredAfterALock() {
            val hold = CompletableDeferred<Unit>()
            api.hold = hold
            offer()
            assertEquals(login, m.itemOnShow.value?.itemId, "the bed: the login's page while its save runs")
            lock()
            assertNull(m.itemOnShow.value, "the bed: the lock took the page")
            hold.complete(Unit)
            seen()
            assertEquals(emptyList(), named(), "nothing of it while locked")
            unlock()
        }
    }

    private companion object {
        const val NEW = "vault.health.offer.bad.new"
        const val STEP = "vault.item.offerStep"
        const val NAMED = "vault.offerSaved"
        const val NAMED_CLOSE = "vault.offerSaved.close"
        const val NAMED_FORM = "GENERATE_SAVED_ELSEWHERE"
        const val UNNAMED_FORM = "GENERATE_SAVED_ELSEWHERE_UNNAMED"
        const val SAVED_LINE = "HEALTH_NEW_PASSWORD_SAVED"
        const val SITE_LINE = "HEALTH_NEW_PASSWORD_SITE_STEP"
        const val NAME = "named-bank"
        const val USER = "named-user"
        const val STORED = "named-old1"
        const val MADE = "named-New2"
        const val SITE = "https://named.example"
        const val REFUSED = "named-refused"

        /** What both forms say after the login, as the web's entries say it. */
        const val AFTER = " is saved. Now change it on the site. If the site doesn't take it, the old one is in that item's earlier versions."

        /** The form for a login with no name, as the web's entry says it. */
        const val UNNAMED_WORDS = "The new password for a login with no name" + AFTER

        /** The form that names the login, as the web's entry says it: the name inside its curly quotes. */
        fun namedWords(name: String): String = "The new password for " + Char(0x201C) + name + Char(0x201D) + AFTER

        fun view() = HealthView(HealthTilesView(1, 0, 0, null, null, 0, 0, 0), emptyList(), emptyList(), emptyList(), emptyList(), false, false, null, false, null, null, null, null)

        fun ContentState.with(h: HealthView?): ContentState = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
            queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
            trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = h, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        /** The one named step drawn now, a status line with its Close: its words. */
        fun namedOnce(b: Bed, what: String): IphoneText.Ph {
            val lines = b.named()
            assertEquals(1, lines.size, "$what: the named step, once: ${b.ids()}")
            val line = assertIs<IphoneRow.Line>(lines.single(), "$what: a line")
            assertNotNull(line.announceKey, "$what: a status line, said once as it appears")
            assertTrue(assertIs<IphoneRow.Press>(b.row("$NAMED_CLOSE.${b.login}"), "$what: its Close").enabled, "$what: its Close, enabled")
            return assertIs<IphoneText.Ph>(line.text, "$what: an entry's line")
        }
    }

    /**
     * Attack: a save done after a lock took its page said nowhere, on the lock screen, only on the login's page opened
     * again, in other words or by another name, without its Close, or a second time after the next lock.
     */
    @Test
    fun aDoneAnswerAfterALockTookThePageSaysTheNamedStepOnceWhereverThePersonIs() {
        val b = Bed()
        b.answeredAfterALock()
        assertEquals(MADE, b.stored(), "the bed: the made password is saved")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in ids, "the list stands, the login not opened again: $ids")
        assertNull(b.m.itemOnShow.value, "no page")
        val text = namedOnce(b, "on the list")
        assertEquals(NAMED_FORM, text.placeholder.name, "the form that names the login")
        assertEquals(listOf(NAME), text.args, "named by its stored name")
        assertEquals(namedWords(NAME), text.shown(), "the web's words, the name inside its quotes")
        assertNull(b.step(), "not the page's own step")
        b.seen()
        assertEquals(1, b.named().size, "drawn again: still once")
        b.lock()
        b.unlock()
        assertEquals(emptyList(), b.named(), "never a second time: not after the next lock")
        b.crashes.none()
    }

    /** Attack: the named step missing on the login opened again, said there beside the page's own step, or standing after its Close. */
    @Test
    fun withTheLoginOpenedAgainTheNamedStepIsSaidOnceOnItsPageUntilItsClose() {
        val b = Bed()
        b.answeredAfterALock()
        b.m.openItem(b.login)
        b.seen()
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "the bed: the login opened again")
        assertEquals(NAMED_FORM, namedOnce(b, "on the login's page").placeholder.name, "the form that names the login")
        assertNull(b.step(), "not the page's own step: that page did not ask")
        b.tap("$NAMED_CLOSE.${b.login}")
        assertEquals(emptyList(), b.named(), "its Close takes it away")
        assertEquals(b.login, b.m.itemOnShow.value?.itemId, "and the page stays")
        b.actions.closeItem()
        b.seen()
        assertEquals(emptyList(), b.named(), "not on the list after it")
        b.lock()
        b.unlock()
        assertEquals(emptyList(), b.named(), "nor after the next unlock")
        b.crashes.none()
    }

    /** Attack: the page that asked, still standing, saying the named form, or the named form said once that page is left. */
    @Test
    fun thePageThatAskedStillStandingSaysItsOwnStepOnly() {
        for (waits in listOf(false, true)) {
            val what = if (waits) "a save that waits" else "a save"
            val b = Bed()
            if (waits) b.content().setOffline(true)
            b.offer()
            assertEquals(if (waits) SITE_LINE else SAVED_LINE, b.step(), "$what: the page's own step")
            assertEquals(emptyList(), b.named(), "$what: never the named form while the page stands")
            b.actions.closeItem()
            b.seen()
            assertEquals(emptyList(), b.named(), "$what: nor once the page is left")
            b.lock()
            b.unlock()
            assertEquals(emptyList(), b.named(), "$what: nor after a lock")
            b.crashes.none()
        }
    }

    /** Attack: a failed save said in the named form, where its page stood or where a lock took it. */
    @Test
    fun aFailedSaveSaysNoNamedForm() {
        for (left in listOf(false, true)) {
            val what = if (left) "the page taken by a lock" else "the page standing"
            val b = Bed()
            b.api.answer = ActionResult.Failed(REFUSED)
            val hold = CompletableDeferred<Unit>()
            b.api.hold = hold
            b.offer()
            if (left) b.lock()
            hold.complete(Unit)
            b.seen()
            if (left) b.unlock()
            assertEquals(STORED, b.stored(), "$what: nothing saved")
            assertEquals(emptyList(), b.named(), "$what: no named form")
            b.crashes.none()
        }
    }

    /** Attack: a save that still waits on this device said as saved, in the named form, after a lock took its page. */
    @Test
    fun aSaveThatStillWaitsSaysNoNamedForm() {
        val b = Bed()
        b.content().setOffline(true)
        b.answeredAfterALock()
        assertEquals(MADE, b.stored(), "the bed: the made password is kept on this device")
        assertEquals(emptyList(), b.named(), "said by the content's own notice and nothing more")
        b.crashes.none()
    }

    /** Attack: a login whose name shows nothing named by an empty pair of quotes, or said in no form at all. */
    @Test
    fun aLoginWhoseNameShowsNothingTakesTheFormForALoginWithNoName() {
        val b = Bed(Char(0x200B).toString())
        b.answeredAfterALock()
        assertEquals(MADE, b.stored(), "the bed: the made password is saved")
        val text = namedOnce(b, "a name that shows nothing")
        assertEquals(UNNAMED_FORM, text.placeholder.name, "the form for a login with no name")
        assertEquals(UNNAMED_WORDS, text.shown(), "the web's words")
        b.crashes.none()
    }
}
