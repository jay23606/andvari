package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The one-time code, an earlier version's password and a captured login's password on the iPhone: each is read through
 * the ask alone ([AskAgainApi.requestOneTimeCode], [AskAgainApi.requestHistoryPassword],
 * [AskAgainApi.requestPendingSavePassword]), never straight from the content; nothing is shown or copied where the app
 * has no ask; an answer lands only while its page or row still stands; and a copy is handed over as one clip Swift
 * takes once.
 */
class IphoneAskedRoadsTest {
    /** The fake with its ask, its content giving the history and captured logins chosen here and counting every direct read. */
    private class Roads(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var history: ItemHistoryView? = null
        var onOpen: List<ItemVersionView> = emptyList()
        var pending: List<PendingSaveView> = emptyList()
        val uses = ArrayList<String>()
        var direct = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = shaped(inner.state)

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(shaped(it)) }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                history = ItemHistoryView(itemId, onOpen, true)
                return ActionResult.Ok
            }

            override fun closeItemHistory() {
                history = null
            }

            override fun revealSecret(itemId: String, field: SecretField): String? {
                direct++
                return inner.revealSecret(itemId, field)
            }

            override fun oneTimeCode(itemId: String): OneTimeCode? {
                direct++
                return inner.oneTimeCode(itemId)
            }

            override fun historyPassword(itemId: String, rev: Long): String? {
                direct++
                return VERSION_WORDS[rev]
            }

            override fun pendingSavePassword(id: String): String? {
                direct++
                return PENDING_WORDS[id]
            }
        }

        fun shaped(s: ContentState): ContentState = ContentState(
            revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
            sync = s.sync, queued = s.queued,
            serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
            error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
            upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
            health = s.health, pendingSaves = pending, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
            space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
            removingLine = s.removingLine,
        )

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            uses += "code $use"
            fake.requestOneTimeCode(itemId, use, onResult)
        }

        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
            uses += "history $use"
            fake.useSecret(itemId, use) { onResult(VERSION_WORDS[rev]) }
        }

        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) {
            uses += "pending $use"
            fake.useSecret(null, use) { onResult(PENDING_WORDS[saveId]) }
        }
    }

    /** The same fake as an app with NO ask: every road fails closed. */
    private class NoAsk(val roads: Roads) : AppApi by roads

    private class Bed(withAsk: Boolean = true) {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val raw = fake(FakeScene.VAULTS)
        val roads = Roads(raw)
        val api: AppApi = if (withAsk) roads else NoAsk(roads)
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        var coded = ""
        var other = ""

        init {
            val f = assertNotNull(raw.fakeContent, "the bed: the vault is open")
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            coded = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "r162-held", listOf("https://bank.example"), KEY)))
            other = f.seedLogin(v, "Mail", "rowan-m", "r162-other", "https://mail.example")
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs(rows().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The engine's code of now, read from the fake itself, past the counting content. */
        fun engine(): OneTimeCode = assertNotNull(raw.fakeContent?.oneTimeCode(coded), "the bed: a code")

        fun open(id: String) {
            if (m.itemOnShow.value != null) back()
            assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == id }.tap.press(emptyMap())
            seen()
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
        }

        fun back() {
            assertIs<IphoneRow.Back>(rows().single { it.id == IphoneItemRows.BACK }).tap.press(emptyMap())
            seen()
            assertNull(m.itemOnShow.value, "the bed: back on the list")
        }

        /** Every clock moved on: the content's (the code's), the engine's (the grace's) and the model's own. */
        fun move(ms: Long) {
            assertNotNull(raw.fakeContent, "the bed: the vault is open").nowMs += ms
            raw.nowMs += ms
            clock.now += ms
        }

        fun asking() = assertIs<AskState.Asking>(raw.snapshot.ask, "the ask is on show")
        fun yes() {
            m.answerAsk(FakeScenes.PASSWORD)
            seen()
        }

        fun codeShown(): List<String>? = (rows().singleOrNull { it.id == CODE_VALUE } as? IphoneRow.Code)?.groups

        /** The login's page with its history open on two versions, each holding a password. */
        fun history() {
            roads.onOpen = listOf(NEWER, OLDER)
            open(coded)
            tap("$HISTORY.open.$coded")
            assertEquals(coded, roads.history?.itemId, "the bed: the history is open")
        }

        fun versionShown(): Map<Long, String> = m.itemOnShow.value?.versionShown.orEmpty()

        /** The vault's list with one captured login waiting. */
        fun captured() {
            roads.pending = listOf(PendingSaveView(SAVE, "r162-host.example", "r162-user", replaces = null, plainHttp = false, reason = "r162-why", detail = "r162-detail"))
            raw.publish()
            seen()
        }

        fun pendingShow(): String = ids().single { it.startsWith("$PENDING.") && it.endsWith(".0.show") }
    }

    private companion object {
        const val KEY = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        const val CODE = "vault.item.code"
        const val CODE_VALUE = "vault.item.code.value"
        const val HISTORY = "vault.item.history"
        const val PENDING = "vault.saves.pending"
        const val SAVE = "r162-save-one"
        val NEWER = ItemVersionView(rev = 7, archivedAtMs = 1_700_000_000_000L, name = "Bank v7", detail = null, hasPassword = true)
        val OLDER = ItemVersionView(rev = 5, archivedAtMs = 1_650_000_000_000L, name = "Bank v5", detail = null, hasPassword = true)
        val VERSION_WORDS = mapOf(7L to "r162-v7-word", 5L to "r162-v5-word")
        val PENDING_WORDS = mapOf(SAVE to "r162-caught-word")
        fun pw(rev: Long) = "$HISTORY.$rev.password"
    }

    // ---- the one-time code ----

    /** Attack: the code drawn at the build, read straight from the content, or shown before the yes. */
    @Test
    fun theCodeIsShownOnlyAfterTheAskAndNeverReadStraight() {
        val b = Bed()
        b.open(b.coded)
        assertNull(b.codeShown(), "no code drawn before a press")
        assertTrue("$CODE.show.${b.coded}" in b.ids(), "the code's Show press stands")
        b.tap("$CODE.show.${b.coded}")
        b.asking()
        assertEquals(listOf("code SHOW"), b.roads.uses, "asked once, to show")
        assertNull(b.codeShown(), "nothing shown before the yes")
        b.yes()
        assertEquals(b.engine().code.chunked(3), b.codeShown(), "shown after the yes, in threes")
        assertTrue("$CODE.hide.${b.coded}" in b.ids(), "then its Hide press")
        b.tap("$CODE.hide.${b.coded}")
        assertNull(b.codeShown(), "hidden again")
        assertEquals(0, b.roads.direct, "never read straight from the content")
        b.crashes.none()
    }

    /** Attack: a copy that reads the code straight, gives it at the tap, or hands it over twice. */
    @Test
    fun theCodesCopyGoesThroughTheAskAndIsTakenOnce() {
        val b = Bed()
        b.open(b.coded)
        val copy = b.press("$CODE.copy.${b.coded}")
        assertFalse(copy.givesClip, "the press hands the code over later, not at the tap")
        copy.tap.press(emptyMap())
        b.seen()
        b.asking()
        assertNull(b.screens.rows.takeClip(), "no answer yet: nothing waits")
        b.yes()
        assertEquals(listOf("code CLIPBOARD_COPY"), b.roads.uses, "asked once, for a clipboard copy")
        val clip = assertNotNull(b.screens.rows.takeClip(), "the clip")
        assertEquals(b.engine().code, clip.text, "the code of the answer")
        assertNull(b.screens.rows.takeClip(), "taken once")
        assertNull(b.m.itemOnShow.value?.copied, "no sign before the write")
        clip.written()
        assertEquals("$CODE.copy", b.m.itemOnShow.value?.copied, "the sign after the write")
        assertEquals(0, b.roads.direct, "never read straight from the content")
        b.crashes.none()
    }

    /** Attack: with no ask in the app, the code is still shown or copied. */
    @Test
    fun withNoAskTheCodeIsNeitherShownNorCopied() {
        val b = Bed(withAsk = false)
        b.open(b.coded)
        b.tap("$CODE.show.${b.coded}")
        assertNull(b.codeShown(), "nothing shown")
        b.tap("$CODE.copy.${b.coded}")
        assertNull(b.screens.rows.takeClip(), "nothing copied")
        assertEquals(0, b.roads.direct, "nothing read straight either")
        b.crashes.none()
    }

    /** Attack: an answer given after the page was left lands on the page opened later. */
    @Test
    fun aCodeAnsweredAfterThePageWentLandsNowhere() {
        val b = Bed()
        b.open(b.coded)
        b.tap("$CODE.show.${b.coded}")
        b.asking()
        b.back()
        b.yes()
        b.open(b.coded)
        assertNull(b.codeShown(), "a show answered off its page: nothing shown")

        // A new bed: after a yes the grace is open and a copy would answer at once.
        val c = Bed()
        c.open(c.coded)
        c.tap("$CODE.copy.${c.coded}")
        c.asking()
        c.open(c.other)
        c.yes()
        assertNull(c.screens.rows.takeClip(), "a copy answered off its page: no clip")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: once a shown code's period is over and the grace has passed, an ask comes up that nobody pressed for. */
    @Test
    fun aShownCodeHidesWhenItsTimeIsUpAndNothingAsksByItself() {
        val b = Bed()
        b.open(b.coded)
        b.tap("$CODE.show.${b.coded}")
        b.yes()
        assertNotNull(b.m.itemOnShow.value?.code, "the bed: the code is shown after the yes")
        b.move(31_000L)
        b.m.tick()
        b.seen()
        assertNull(b.raw.snapshot.ask, "no ask on show")
        assertEquals(listOf("code SHOW"), b.roads.uses, "nothing asked after the press")
        assertNull(b.m.itemOnShow.value?.code, "the code is hidden")
        assertTrue("$CODE.show.${b.coded}" in b.ids(), "its Show press stands again")
        assertFalse("$CODE.hide.${b.coded}" in b.ids(), "no Hide press")
        assertFalse(CODE_VALUE in b.ids(), "no code row")
        assertEquals(0, b.roads.direct, "never read straight from the content")
        b.crashes.none()
    }

    /** Attack: inside the grace, a code whose period is over comes back by itself, or the next press asks again. */
    @Test
    fun insideTheGraceTheCodeStillHidesAndAPressShowsTheNewOneWithNoAsk() {
        val b = Bed()
        b.open(b.coded)
        b.move(20_000L)
        b.tap("$CODE.show.${b.coded}")
        b.yes()
        val first = assertNotNull(b.m.itemOnShow.value?.code, "the bed: the code is shown after the yes")
        val left = first.until - b.clock.now
        assertTrue(left > 0L && left < 30_000L, "the bed: the period ends inside the grace ($left ms)")
        b.move(left)
        assertTrue(first.text != b.engine().code, "the bed: the next period's code differs")
        b.m.tick()
        b.seen()
        assertNull(b.raw.snapshot.ask, "no ask on show")
        assertEquals(listOf("code SHOW"), b.roads.uses, "nothing asked after the press")
        assertNull(b.m.itemOnShow.value?.code, "the code is hidden")
        assertTrue("$CODE.show.${b.coded}" in b.ids(), "its Show press stands again")
        b.tap("$CODE.show.${b.coded}")
        assertNull(b.raw.snapshot.ask, "inside the grace the press asks nothing")
        assertEquals(listOf("code SHOW", "code SHOW"), b.roads.uses, "the press went through the ask")
        assertEquals(b.engine().code, b.m.itemOnShow.value?.code?.text, "the new code is shown")
        assertEquals(0, b.roads.direct, "never read straight from the content")
        b.crashes.none()
    }

    // ---- an earlier version's password ----

    /** Attack: the password of an earlier version read straight, shown before the yes, or kept after its page went. */
    @Test
    fun anEarlierPasswordIsShownOnlyAfterTheAskWhileItsPageStands() {
        val b = Bed()
        b.history()
        b.tap("${pw(7)}.show.${b.coded}")
        b.asking()
        assertEquals(listOf("history SHOW"), b.roads.uses, "asked once, to show")
        assertEquals(emptyMap(), b.versionShown(), "nothing shown before the yes")
        b.yes()
        assertEquals(mapOf(7L to "r162-v7-word"), b.versionShown(), "shown after the yes")

        assertEquals(0, b.roads.direct, "never read straight from the content")

        // A new bed: after a yes the grace is open and a second show would answer at once.
        val g = Bed()
        g.history()
        g.tap("${pw(5)}.show.${g.coded}")
        g.asking()
        g.back()
        g.yes()
        g.history()
        assertEquals(emptyMap(), g.versionShown(), "answered off its page: nothing shown")
        assertEquals(0, g.roads.direct, "never read straight from the content")
        g.crashes.none()

        val n = Bed(withAsk = false)
        n.history()
        n.tap("${pw(7)}.show.${n.coded}")
        assertEquals(emptyMap(), n.versionShown(), "no ask: nothing shown")
        assertEquals(0, n.roads.direct, "nothing read straight either")
        b.crashes.none()
        n.crashes.none()
    }

    /** Attack: an earlier password copied at the tap, read straight, or with no ask at all. */
    @Test
    fun anEarlierPasswordsCopyGoesThroughTheAskAndIsTakenOnce() {
        val b = Bed()
        b.history()
        val copy = b.press("${pw(7)}.copy.${b.coded}")
        assertFalse(copy.givesClip, "the press hands the text over later, not at the tap")
        copy.tap.press(emptyMap())
        b.seen()
        b.asking()
        assertNull(b.screens.rows.takeClip(), "no answer yet: nothing waits")
        b.yes()
        assertEquals(listOf("history CLIPBOARD_COPY"), b.roads.uses, "asked once, for a clipboard copy")
        val clip = assertNotNull(b.screens.rows.takeClip(), "the clip")
        assertEquals("r162-v7-word", clip.text)
        assertNull(b.screens.rows.takeClip(), "taken once")
        clip.written()
        assertEquals("${pw(7)}.copy", b.m.itemOnShow.value?.copied, "the sign after the write")
        assertEquals(0, b.roads.direct, "never read straight from the content")

        val n = Bed(withAsk = false)
        n.history()
        n.tap("${pw(7)}.copy.${n.coded}")
        assertNull(n.screens.rows.takeClip(), "no ask: nothing copied")
        b.crashes.none()
        n.crashes.none()
    }

    // ---- a captured login's password ----

    /** Attack: the captured password read straight, shown before the yes, kept after the login left the list, or shown with no ask. */
    @Test
    fun aCapturedPasswordIsShownOnlyAfterTheAskWhileItsRowStands() {
        val b = Bed()
        b.captured()
        b.tap(b.pendingShow())
        b.asking()
        assertEquals(listOf("pending SHOW"), b.roads.uses, "asked once, to show")
        assertEquals(0, b.m.pendingShownCount, "nothing shown before the yes")
        b.yes()
        assertEquals(1, b.m.pendingShownCount, "shown after the yes")
        assertEquals(0, b.roads.direct, "never read straight from the content")

        val g = Bed()
        g.captured()
        g.tap(g.pendingShow())
        g.asking()
        g.roads.pending = emptyList()
        g.raw.publish()
        g.seen()
        g.yes()
        assertEquals(0, g.m.pendingShownCount, "the login left the list: nothing shown")

        val n = Bed(withAsk = false)
        n.captured()
        n.tap(n.pendingShow())
        assertEquals(0, n.m.pendingShownCount, "no ask: nothing shown")
        assertEquals(0, n.roads.direct, "nothing read straight either")
        b.crashes.none()
        g.crashes.none()
        n.crashes.none()
    }
}
