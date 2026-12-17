package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.PayloadSource
import io.silencelen.andvari.core.app.VaultNoticeView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.SpaceCheck
import io.silencelen.andvari.core.app.content.SpaceFor
import io.silencelen.andvari.core.app.content.SpaceVerdict
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The lines the open vault's list draws directly before its search from the content's state: how the last sync went, the
 * content's error with its close, the line on space, and the notices about vaults, each with its close.
 */
class IphoneVaultStateLinesTest {
    /** The content as handed, its state changed by [change] where one is set, counting the calls that put lines away. */
    private class Counting(val inner: VaultContent) : VaultContent by inner {
        var change: ((ContentState) -> ContentState)? = null
        var errorsPutAway = 0
        val noticesPutAway = ArrayList<String>()

        override val state: ContentState get() = inner.state.let { s -> change?.invoke(s) ?: s }

        override fun dismissError() {
            errorsPutAway++
            inner.dismissError()
        }

        override fun dismissVaultNotice(id: String) {
            noticesPutAway += id
            inner.dismissVaultNotice(id)
        }
    }

    /** The fake, handing its open content through [Counting], the same object for the same content. */
    private class Hands(val fake: FakeAppApi) : AppApi by fake {
        var handed: Counting? = null

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Counting(c).also { handed = it }
            }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val fake = fake(scene)
        val api = Hands(fake)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun snapshot(): AppSnapshot = api.snapshot
        fun content(): Counting = assertNotNull(api.handed, "the bed: a content is handed")
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }

        fun set(change: (ContentState) -> ContentState) {
            content().change = change
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, snapshot().phase, "the bed: opened")
        }
    }

    private fun ContentState.with(
        sync: VaultSyncState = this.sync,
        queued: Int = this.queued,
        serverStopped: Boolean = this.serverStopped,
        error: String? = this.error,
        space: SpaceCheck? = this.space,
        vaultNotices: List<VaultNoticeView> = this.vaultNotices,
        removingLine: String? = this.removingLine,
    ): ContentState = ContentState(
        revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
        queued = queued, serverStopped = serverStopped, syncing = syncing, busy = busy, error = error, notice = notice,
        trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
        csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
        deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
        noticeToken = noticeToken, removingLine = removingLine,
    )

    /** Nothing to say of the state: synced, nothing waiting, no error, no space line, no notice. */
    private fun quiet(s: ContentState) = s.with(VaultSyncState.SYNCED, 0, false, null, null, emptyList(), null)

    private val declaredLine = CopyLine.of(CopyKey.SPACE_SHORT_DECLARED, "k9-limit", "k9-by")
    private val declared = SpaceCheck(SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES, SpaceFor.CSV_IMPORT, null, emptyList(), declaredLine)
    private val warned = VaultNoticeView("k9-n-two", "k9-notice-two", true)
    private val plainNotice = VaultNoticeView("k9-n-one", "k9-notice-one", false)

    /** Every line at once: offline with changes waiting, an error, the space line and two notices. */
    private fun everything(s: ContentState) =
        s.with(VaultSyncState.OFFLINE, 2, false, "k9-error-one", declared, listOf(plainNotice, warned), null)

    private fun line(rows: List<IphoneRow>, id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(rows.single { it.id == id }, id)
    private fun press(rows: List<IphoneRow>, id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(rows.single { it.id == id }, id)

    private fun assertPh(text: IphoneText, p: IphonePlaceholder, vararg slots: String, what: String = "") {
        val ph = assertIs<IphoneText.Ph>(text, what)
        assertEquals(p, ph.placeholder, what)
        assertEquals(slots.toList(), ph.args, what)
    }

    private fun isStateLine(id: String): Boolean =
        id == SYNC || id == SPACE || id == ERROR || id.startsWith("$ERROR.") || id.startsWith("vault.notice.")

    /** Attack: a state of the sync is said with another entry or slot, in another precedence, or all-well draws a line. */
    @Test
    fun eachStateOfTheSyncIsSaidInItsPrecedence() {
        val b = Bed()
        val cases: List<Pair<(ContentState) -> ContentState, IphonePlaceholder?>> = listOf(
            { s: ContentState -> s.with(VaultSyncState.OFFLINE, 3, true, removingLine = "k9-removing") } to null,
            { s: ContentState -> s.with(VaultSyncState.OFFLINE, 3, true) } to IphonePlaceholder.SYNC_STOPPED,
            { s: ContentState -> s.with(VaultSyncState.STOPPED, 3, false) } to IphonePlaceholder.SYNC_STOPPED,
            { s: ContentState -> s.with(VaultSyncState.ROLLBACK, 3, false) } to IphonePlaceholder.SYNC_ROLLBACK,
            { s: ContentState -> s.with(VaultSyncState.REFUSED, 3, false) } to IphonePlaceholder.SYNC_REFUSED,
            { s: ContentState -> s.with(VaultSyncState.OFFLINE, 3, false) } to IphonePlaceholder.SYNC_OFFLINE,
            { s: ContentState -> s.with(VaultSyncState.SYNCED, 4, false) } to IphonePlaceholder.SYNC_QUEUED,
            { s: ContentState -> s.with(VaultSyncState.NOT_YET, 2, false) } to IphonePlaceholder.SYNC_QUEUED,
            { s: ContentState -> s.with(VaultSyncState.NOT_YET, 0, false) } to IphonePlaceholder.SYNC_NOT_YET,
        )
        for ((i, case) in cases.withIndex()) {
            val (change, want) = case
            b.set { change(quiet(it)) }
            val st = b.content().state
            val sync = line(b.all(), SYNC)
            assertEquals(IphoneLineLook.QUIET, sync.look, "case $i")
            when (want) {
                null -> assertEquals(st.removingLine, assertIs<IphoneText.Plain>(sync.text, "case $i").text, "case $i")
                IphonePlaceholder.SYNC_OFFLINE, IphonePlaceholder.SYNC_QUEUED -> assertPh(sync.text, want, st.queued.toString(), what = "case $i")
                else -> assertPh(sync.text, want, what = "case $i")
            }
        }
        b.set { quiet(it).with(VaultSyncState.OFFLINE, 0) }
        assertPh(line(b.all(), SYNC).text, IphonePlaceholder.SYNC_OFFLINE, "0", what = "offline, nothing waiting")
        b.set { quiet(it) }
        assertTrue(b.ids().none { isStateLine(it) }, "all well: nothing said ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a stop is said twice where the stopped line stands, or not at all where it does not. */
    @Test
    fun aStopIsSaidOnceWhereTheStoppedLineStands() {
        val b = Bed()
        b.fake.script.sessionEndedByServer()
        b.seen()
        b.unlock()
        for (stopped in listOf(true, false)) {
            b.set { quiet(it).with(if (stopped) VaultSyncState.SYNCED else VaultSyncState.STOPPED, serverStopped = stopped) }
            val ids = b.ids()
            assertTrue(IphoneVaultRows.STOPPED in ids, "the bed: the stopped line $ids")
            assertTrue(SYNC !in ids, "stopped $stopped: no sync line beside the stopped line $ids")
        }
        b.set { quiet(it).with(serverStopped = true, removingLine = "k9-removing") }
        assertEquals("k9-removing", assertIs<IphoneText.Plain>(line(b.all(), SYNC).text).text, "a removing line still said")

        for (stopped in listOf(true, false)) {
            val c = Bed()
            c.set { quiet(it).with(if (stopped) VaultSyncState.SYNCED else VaultSyncState.STOPPED, serverStopped = stopped) }
            val rows = c.all()
            assertTrue(rows.none { it.id == IphoneVaultRows.STOPPED }, "the bed: no stopped line")
            assertPh(line(rows, SYNC).text, IphonePlaceholder.SYNC_STOPPED, what = "stopped $stopped")
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: the error has no close, its close puts away nothing or twice, or a close kept from one error acts on the next. */
    @Test
    fun theErrorIsSaidWithItsClose() {
        val b = Bed()
        b.set { quiet(it).with(error = "k9-error-one") }
        val rows = b.all()
        val err = line(rows, ERROR)
        assertEquals(IphoneLineLook.ERROR, err.look)
        assertEquals("k9-error-one", assertIs<IphoneText.Plain>(err.text).text)
        val at = rows.indexOf(err)
        val close = assertIs<IphoneRow.Press>(rows[at + 1], "the close directly after the error")
        assertTrue(close.id.startsWith("$ERROR.close."), close.id)
        assertEquals(IphonePressStyle.QUIET, close.style)
        assertPh(close.label, IphonePlaceholder.CLOSE)
        assertTrue(close.enabled)
        close.tap.press(emptyMap())
        assertEquals(1, b.content().errorsPutAway, "put away once")

        b.set { quiet(it).with(error = "k9-error-two") }
        val next = b.all()
        assertTrue(next.none { it.id == close.id }, "the first error's close is on no list")
        assertTrue(next.single { it.id.startsWith("$ERROR.close.") }.id != close.id)
        close.tap.press(emptyMap())
        assertEquals(1, b.content().errorsPutAway, "a kept close of another error puts nothing away")
        b.crashes.none()
    }

    /** Attack: a notice has the wrong look or place, or its close puts away another notice. */
    @Test
    fun eachNoticeIsSaidWithItsOwnClose() {
        val b = Bed()
        b.set { quiet(it).with(vaultNotices = listOf(plainNotice, warned)) }
        val rows = b.all()
        val ids = rows.map { it.id }.filter { isStateLine(it) }
        val one = "vault.notice.${plainNotice.id}"
        val two = "vault.notice.${warned.id}"
        assertEquals(listOf(one, "$one.close", two, "$two.close"), ids)
        assertEquals(IphoneLineLook.PLAIN, line(rows, one).look)
        assertEquals(IphoneLineLook.ERROR, line(rows, two).look)
        assertEquals(plainNotice.text, assertIs<IphoneText.Plain>(line(rows, one).text).text)
        assertEquals(warned.text, assertIs<IphoneText.Plain>(line(rows, two).text).text)
        for (id in listOf(one, two)) {
            val p = press(rows, "$id.close")
            assertEquals(IphonePressStyle.QUIET, p.style)
            assertPh(p.label, IphonePlaceholder.CLOSE)
        }
        press(rows, "$two.close").tap.press(emptyMap())
        assertEquals(listOf(warned.id), b.content().noticesPutAway)
        press(b.all(), "$one.close").tap.press(emptyMap())
        assertEquals(listOf(warned.id, plainNotice.id), b.content().noticesPutAway)
        assertEquals(0, b.content().errorsPutAway)
        b.crashes.none()
    }

    /** Attack: the space line stands for another verdict, or for that verdict without a line. */
    @Test
    fun theSpaceLineStandsOnlyForItsVerdictWithALine() {
        val b = Bed()
        b.set { quiet(it).with(space = declared) }
        val said = line(b.all(), SPACE)
        assertEquals(IphoneLineLook.QUIET, said.look)
        assertEquals(IphoneSentences.line(declaredLine).shown(), said.text.shown())
        val short = CopyLine.of(CopyKey.SPACE_SHORT_BYTES, "k9-a", "k9-b")
        val none = listOf(
            SpaceCheck(SpaceVerdict.NOT_ENOUGH, SpaceFor.CSV_IMPORT, null, emptyList(), short),
            SpaceCheck(SpaceVerdict.NOT_ENOUGH_ON_DECLARED_SIZES, SpaceFor.MOVE_OR_COPY, null, emptyList(), null),
            SpaceCheck(SpaceVerdict.ROOM, SpaceFor.INTO_PERSONAL, null, emptyList(), null),
            SpaceCheck(SpaceVerdict.UNKNOWN, SpaceFor.MOVE_EVERYTHING, null, emptyList(), null),
        )
        for (check in none) {
            b.set { quiet(it).with(space = check) }
            assertTrue(SPACE !in b.ids(), "${check.verdict}: no space line")
        }
        b.crashes.none()
    }

    /** Attack: the lines stand in another order or place, or follow the list onto an item's page or an editor. */
    @Test
    fun theLinesStandInOrderDirectlyBeforeTheSearchAndNowhereElse() {
        val b = Bed()
        val link = b.fake.script.enrolLink(b.fake.script.publicInstance, null)
        b.crashes.scope.launch { b.fake.links.openInvite(link, PayloadSource.PASTED) }
        b.seen()
        assertNotNull(b.snapshot().account?.inviteNotUsed, "the bed: a line above")
        b.set { everything(it) }
        val ids = b.ids()
        val search = ids.indexOf(IphoneVaultRows.SEARCH)
        val errorClose = ids.single { it.startsWith("$ERROR.close.") }
        val one = "vault.notice.${plainNotice.id}"
        val two = "vault.notice.${warned.id}"
        val want = listOf(SYNC, ERROR, errorClose, SPACE, one, "$one.close", two, "$two.close")
        assertEquals(want, ids.subList(search - want.size, search), "$ids")
        val firstAbove = ids.indexOf(IphoneVaultRows.LINK_NOT_USED)
        assertTrue(firstAbove in 0 until search - want.size, "the rows above come first: $ids")
        assertTrue(ids.drop(search).none { isStateLine(it) }, "nothing after the search: $ids")
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")

        assertNotNull(b.fake.fakeContent).seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        b.screens.actions.openItem(assertNotNull(b.m.contentState.value).items.single().itemId)
        assertNotNull(b.m.itemOnShow.value, "the bed: the page")
        assertTrue(b.ids().none { isStateLine(it) }, "the page: ${b.ids()}")
        b.screens.actions.closeItem()
        b.screens.actions.openAddingItem(IphoneItemNewRows.KINDS.first())
        assertNotNull(b.m.addingOnShow(), "the bed: the editor")
        assertTrue(b.ids().none { isStateLine(it) }, "the editor: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: with no content held a close throws or reaches a content; a scene builds no list, or one id twice. */
    @Test
    fun withNoContentTheClosesDoNothingAndEverySceneBuilds() {
        val b = Bed()
        b.set { everything(it) }
        val held = b.content()
        b.m.lock()
        b.seen()
        assertNull(b.m.content.value, "the bed: no content")
        b.screens.actions.dismissContentError()
        b.screens.actions.dismissVaultNotice(warned.id)
        assertEquals(0, held.errorsPutAway)
        assertEquals(emptyList(), held.noticesPutAway)
        b.crashes.none()

        for (scene in FakeScene.entries) {
            val c = Bed(scene)
            c.api.handed?.change = { everything(it) }
            val l = c.screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val ids = c.ids(l)
            assertTrue(ids.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(ids.size, ids.toSet().size, "$scene: no id twice $ids")
            c.crashes.none()
        }
    }

    private companion object {
        const val SYNC = "vault.sync"
        const val ERROR = "vault.error"
        const val SPACE = "vault.space"
    }
}
