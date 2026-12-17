package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The password an earlier version of an item held, on the item's page on the iPhone: masked, with a quiet Show (then
 * Hide) and a Copy, only on a version that held one; each read from the engine at the press, held only while shown, and
 * let go with the earlier versions, a restore done and the editor.
 */
class IphoneItemVersionShownTest {
    /** The fake, its content holding the history chosen here; the engine's open, close, restore and reads counted. */
    private class Versions(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        /** The ask inside its grace: it answers at once with what the content gives, a failing read answering nothing. */
        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) {
            val text = try {
                content?.historyPassword(itemId, rev)
            } catch (e: IllegalStateException) {
                null
            }
            onResult(text)
        }

        var history: ItemHistoryView? = null
        var onOpen: List<ItemVersionView>? = null
        var canRestore = true
        var engineBusy = false
        var throwOnRead = false
        /** Every read of the state throws while set, as a fault of the engine would. */
        var stateThrows = false
        /** What the engine gives for each version's password; a version absent here gives nothing. */
        val answers = HashMap<Long, String?>()
        val reads = ArrayList<Pair<String, Long>>()
        var closes = 0
        var deletes = 0
        val restores = ArrayList<Pair<String, Long>>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = if (stateThrows) throw IllegalStateException("v9-state") else inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued,
                        serverStopped = s.serverStopped, syncing = s.syncing, busy = engineBusy || s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                history = onOpen?.let { ItemHistoryView(itemId, it, canRestore) }
                return ActionResult.Ok
            }

            override fun closeItemHistory() {
                closes++
                history = null
            }

            override fun historyPassword(itemId: String, rev: Long): String? {
                reads += itemId to rev
                check(!throwOnRead) { "the bed: a read that fails" }
                return answers[rev]
            }

            override suspend fun restoreItemVersion(itemId: String, rev: Long): ActionResult {
                restores += itemId to rev
                return ActionResult.Ok
            }

            override suspend fun deleteItem(itemId: String): ActionResult {
                deletes++
                return ActionResult.Ok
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
        val api = Versions(fake(scene))
        val m: IphoneTrustModel = model(api, crashes, HandClock(1_000L).read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val v = FakeVaultContent.PERSONAL_VAULT_ID
        var login = ""
        var other = ""

        init {
            m.onSnapshot(api.snapshot)
        }

        fun seed() {
            val f = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
            login = f.seedLogin(v, "Bank", "v9-user", "v9-held-word", "https://v9.example")
            other = f.seedLogin(v, "Mail", "v9-other", "v9-other-word", "https://mail.v9.example")
            m.onSnapshot(api.snapshot)
        }

        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = rows().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs(row(id), id)
        fun tap(id: String) = press(id).tap.press(emptyMap())
        fun value(rev: Long): String = assertIs<IphoneText.Plain>(fieldOf(rows(), "${pw(rev)}.value").value).text
        fun held(): Map<Long, String> = assertNotNull(m.itemOnShow.value, "the item on show").versionShown

        fun open(item: String) {
            screens.actions.openItem(item)
            assertEquals(item, m.itemOnShow.value?.itemId, "the bed: the page of $item")
        }

        /** The page of the login with its history open on [versions], each version with a password answering its own text. */
        fun opened(versions: List<ItemVersionView>, restore: Boolean = true) {
            seed()
            open(login)
            api.canRestore = restore
            api.onOpen = versions
            for (x in versions) api.answers[x.rev] = "v9-held-${x.rev}"
            tap("$ROOT.open.$login")
            assertEquals(login, api.history?.itemId, "the bed: the history is open")
        }

        /** The model's copy of version [rev] in [opening], as a press asks it: the clip it hands over, or null. */
        fun modelCopy(opening: Any, rev: Long = 7L): IphoneClip? {
            var given: IphoneClip? = null
            m.versionPasswordToCopy(login, opening, rev, "${pw(rev)}.copy") { given = it }
            return given
        }

        fun show(rev: Long) = tap("${pw(rev)}.show.$login")
        fun hide(rev: Long) = tap("${pw(rev)}.hide.$login")
    }

    private fun ph(t: IphoneText): IphoneText.Ph = assertIs(t)

    private companion object {
        const val ROOT = "vault.item.history"
        fun pw(rev: Long) = "$ROOT.$rev.password"
        val NEWER = ItemVersionView(rev = 7, archivedAtMs = 1_700_000_000_000L, name = "Bank v7", detail = "v9-user-7", hasPassword = true)
        val MIDDLE = ItemVersionView(rev = 5, archivedAtMs = 1_650_000_000_000L, name = "Bank v5", detail = null, hasPassword = true)
        val OLDER = ItemVersionView(rev = 3, archivedAtMs = 1_600_000_000_000L, name = "Bank v3", detail = null, hasPassword = false)
    }

    /** Attack: the rows on a version with no password, out of place, not masked, without the item's id, gone in a read-only vault. */
    @Test
    fun aVersionWithAPasswordStandsMaskedWithShowAndCopyBeforeItsRestore() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        val ids = b.ids()
        val at = ids.indexOf("$ROOT.7.at")
        assertTrue(at > 0, "the newer version")
        val want = listOf(
            "$ROOT.7.at", "$ROOT.7.name", "$ROOT.7.detail",
            pw(7), "${pw(7)}.show.${b.login}", "${pw(7)}.copy.${b.login}",
            "$ROOT.7.restore",
            "$ROOT.3.at", "$ROOT.3.name", "$ROOT.3.restore",
        )
        assertEquals(want, ids.subList(at, at + want.size))
        assertTrue(ids.none { it.startsWith(pw(3)) }, "no password rows on a version without one")
        assertEquals(IphoneItemRows.MASK, b.value(7))
        val line = assertIs<IphoneRow.Field>(b.row(pw(7)))
        assertEquals("${pw(7)}.value", line.valueId)
        assertTrue(line.masked, "masked")
        assertEquals("${pw(7)}.show.${b.login}", line.eyePress?.id)
        assertEquals("${pw(7)}.copy.${b.login}", line.clipPress?.id)
        val show = b.press("${pw(7)}.show.${b.login}")
        assertEquals(IphonePressStyle.QUIET, show.style)
        assertEquals(IphonePlaceholder.ITEM_REVEAL, ph(show.label).placeholder)
        assertTrue(show.enabled)
        val copy = b.press("${pw(7)}.copy.${b.login}")
        assertEquals(IphonePressStyle.QUIET, copy.style)
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(copy.label).placeholder)
        assertTrue(copy.enabled)
        assertTrue(b.api.reads.isEmpty(), "drawing reads nothing")

        // A vault this account only reads: the three stand, no Restore.
        val r = Bed()
        r.opened(listOf(MIDDLE, OLDER), restore = false)
        val rIds = r.ids()
        val rAt = rIds.indexOf("$ROOT.5.at")
        val rWant = listOf(
            "$ROOT.5.at", "$ROOT.5.name", pw(5), "${pw(5)}.show.${r.login}", "${pw(5)}.copy.${r.login}",
            "$ROOT.3.at", "$ROOT.3.name", "$ROOT.hide",
        )
        assertEquals(rWant, rIds.subList(rAt, rAt + rWant.size))
        assertEquals("${pw(5)}.value", assertIs<IphoneRow.Field>(r.row(pw(5))).valueId)
        assertTrue(rIds.none { it.endsWith(".restore") }, "no Restore in a read-only vault")
        b.crashes.none()
        r.crashes.none()
    }

    /** Attack: a Show reading twice, of another version, unmasking another version; two shown overwriting each other; a Hide reading; a Show or Hide closing the restore question. */
    @Test
    fun showReadsOnceForThatVersionAndHideMasksWithNoRead() {
        val b = Bed()
        b.opened(listOf(NEWER, MIDDLE, OLDER))
        b.show(7)
        assertEquals(listOf(b.login to 7L), b.api.reads, "one read, of that version")
        assertEquals("v9-held-7", b.value(7))
        assertEquals(IphoneItemRows.MASK, b.value(5), "the other version stays masked")
        val hide = b.press("${pw(7)}.hide.${b.login}")
        assertEquals(IphonePlaceholder.ITEM_HIDE, ph(hide.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, hide.style)
        assertTrue(hide.enabled)
        assertTrue(b.ids().none { it == "${pw(7)}.show.${b.login}" }, "shown: no Show")
        b.show(5)
        assertEquals("v9-held-7", b.value(7))
        assertEquals("v9-held-5", b.value(5))
        assertEquals(mapOf(7L to "v9-held-7", 5L to "v9-held-5"), b.held())
        assertEquals(2, b.api.reads.size)

        // A restore question stands; a Show and a Hide leave it as it is.
        b.tap("$ROOT.7.restore")
        assertEquals(7L, b.m.itemOnShow.value?.versionAsk?.rev)
        b.hide(7)
        assertEquals(IphoneItemRows.MASK, b.value(7))
        assertEquals("v9-held-5", b.value(5))
        assertEquals(mapOf(5L to "v9-held-5"), b.held())
        assertEquals(2, b.api.reads.size, "a Hide reads nothing")
        assertEquals(7L, b.m.itemOnShow.value?.versionAsk?.rev, "the question stands after a Hide")
        b.screens.actions.showVersionPassword(b.login, 7L)
        assertEquals(7L, b.m.itemOnShow.value?.versionAsk?.rev, "the question stands after a Show")
        assertEquals(3, b.api.reads.size)
        b.crashes.none()
    }

    /** Attack: a Show acting on a version not listed, with no password, of another item, under an editor, with the history closed; an empty answer unmasking. */
    @Test
    fun aShowThatMayNotBeReadsNothingAndHoldsNothing() {
        val b = Bed()
        b.opened(listOf(NEWER, OLDER))
        val a = b.screens.actions
        a.showVersionPassword(b.login, 9L)
        a.showVersionPassword(b.login, 3L)
        a.showVersionPassword(b.other, 7L)
        assertTrue(b.api.reads.isEmpty(), "no read for a version not listed, one with no password, another item")
        assertTrue(b.held().isEmpty())

        val other = Bed()
        other.opened(listOf(NEWER))
        other.api.history = ItemHistoryView(other.other, listOf(NEWER), true)
        other.screens.actions.showVersionPassword(other.login, 7L)
        other.screens.actions.showVersionPassword(other.other, 7L)
        assertTrue(other.api.reads.isEmpty(), "a history of another item: no read")
        assertTrue(other.held().isEmpty())

        val edit = Bed()
        edit.opened(listOf(NEWER))
        edit.screens.actions.openItemEditor(edit.login)
        assertNotNull(edit.m.itemOnShow.value?.editor, "the bed: an editor stands")
        edit.screens.actions.showVersionPassword(edit.login, 7L)
        assertTrue(edit.api.reads.isEmpty(), "an editor standing: no read")
        assertTrue(edit.held().isEmpty())

        val closed = Bed()
        closed.opened(listOf(NEWER))
        closed.tap("$ROOT.hide")
        closed.screens.actions.showVersionPassword(closed.login, 7L)
        assertTrue(closed.api.reads.isEmpty(), "the history closed: no read")
        assertTrue(closed.held().isEmpty())

        val nothing = Bed()
        nothing.opened(listOf(NEWER, MIDDLE))
        nothing.api.answers[7L] = null
        nothing.api.answers[5L] = ""
        nothing.show(7)
        nothing.show(5)
        assertEquals(2, nothing.api.reads.size, "each read once")
        assertEquals(IphoneItemRows.MASK, nothing.value(7))
        assertEquals(IphoneItemRows.MASK, nothing.value(5))
        assertTrue(nothing.held().isEmpty())
        for (x in listOf(b, other, edit, closed, nothing)) x.crashes.none()
    }

    /** Attack: a shown text kept after the earlier versions are hidden, the way back, a lock, another item, a restore done, the editor; a version gone from the list still drawn or kept. */
    @Test
    fun theShownTextsGoWithTheHistoryARestoreDoneAndTheEditor() {
        fun shown(): Bed = Bed().also { it.opened(listOf(NEWER, MIDDLE)); it.show(7); it.show(5); assertEquals(2, it.held().size, "the bed: two shown") }

        val hide = shown()
        hide.tap("$ROOT.hide")
        assertTrue(hide.held().isEmpty(), "after the earlier versions are hidden")
        hide.tap("$ROOT.open.${hide.login}")
        assertEquals(IphoneItemRows.MASK, hide.value(7))
        assertEquals(IphoneItemRows.MASK, hide.value(5))

        val back = shown()
        assertIs<IphoneRow.Back>(back.row(IphoneItemRows.BACK)).tap.press(emptyMap())
        assertNull(back.m.itemOnShow.value)
        back.open(back.login)
        assertTrue(back.held().isEmpty(), "after the way back")
        back.tap("$ROOT.open.${back.login}")
        assertEquals(IphoneItemRows.MASK, back.value(7))

        val lock = shown()
        lock.screens.actions.lock()
        assertTrue(lock.m.itemOnShow.value?.versionShown.isNullOrEmpty(), "after a lock")

        val another = shown()
        another.open(another.other)
        assertTrue(another.held().isEmpty(), "another item opened")

        val restored = shown()
        restored.tap("$ROOT.7.restore")
        restored.tap("$ROOT.restore.yes.7")
        assertEquals(listOf(restored.login to 7L), restored.api.restores, "the bed: the restore was asked")
        assertTrue(restored.held().isEmpty(), "after a restore answered done")
        assertEquals(IphoneItemRows.MASK, restored.value(7))
        assertEquals(IphoneItemRows.MASK, restored.value(5))

        val edit = shown()
        edit.screens.actions.openItemEditor(edit.login)
        assertNotNull(edit.m.itemOnShow.value?.editor, "the bed: an editor stands")
        assertTrue(edit.held().isEmpty(), "after Edit opened")

        // A version that left the list: not drawn, and not kept past the next Show.
        val left = Bed()
        left.opened(listOf(NEWER, MIDDLE, OLDER))
        left.show(7)
        left.api.history = ItemHistoryView(left.login, listOf(MIDDLE, OLDER), true)
        assertTrue(left.ids().none { it.startsWith("$ROOT.7.") }, "a version gone from the list is not drawn")
        left.show(5)
        assertEquals(mapOf(5L to "v9-held-5"), left.held(), "a version gone from the list is not kept")
        for (x in listOf(hide, back, lock, another, restored, edit, left)) x.crashes.none()
    }

    /** Attack: a copy read ahead of the press or not at all, the sign on the page's own password or another version, a kept give acting elsewhere. */
    @Test
    fun copyReadsAtThePressAndSignsThatVersionOnly() {
        val b = Bed()
        b.opened(listOf(NEWER, MIDDLE))
        val id = "${pw(7)}.copy.${b.login}"
        val tap = b.press(id).tap
        assertTrue(b.api.reads.isEmpty(), "nothing read before the press")
        val clip = assertNotNull(b.screens.copyStored(tap), "a clip")
        assertEquals("v9-held-7", clip.text)
        assertEquals(listOf(b.login to 7L), b.api.reads, "one read at the press")
        assertEquals(IphonePlaceholder.ITEM_COPIED, ph(b.press(id).label).placeholder)
        val note = assertIs<IphoneRow.Line>(b.row("${pw(7)}.copy.said"))
        assertEquals(IphoneLineLook.QUIET, note.look)
        val ids = b.ids()
        assertFalse("${pw(5)}.copy.said" in ids, "no note on another version")
        assertFalse("${IphoneItemRows.PASSWORD_ROW}.copy.said" in ids, "no note on the page's own password")
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(b.press("${pw(5)}.copy.${b.login}").label).placeholder)
        assertEquals(IphonePlaceholder.ITEM_COPY, ph(b.press("${IphoneItemRows.PASSWORD_ROW}.copy.${b.login}").label).placeholder)
        assertTrue(b.held().isEmpty(), "a copy shows nothing")
        assertEquals(IphoneItemRows.MASK, b.value(7))
        b.screens.copyStored(tap)
        assertEquals(2, b.api.reads.size, "each press reads afresh")

        // Another opening; another item on show: nothing given, nothing read.
        val before = b.api.reads.size
        assertNull(b.modelCopy(Any()))
        b.open(b.other)
        assertNull(b.screens.copyStored(tap), "a kept press on another item's page")
        assertEquals(before, b.api.reads.size)
        b.crashes.none()
    }

    /** Attack: the presses enabled while the engine is busy; a failing read escaping or holding something. */
    @Test
    fun busyDisablesThePressesAndAFailingReadChangesNothing() {
        val b = Bed()
        b.opened(listOf(NEWER))
        b.api.engineBusy = true
        assertFalse(b.press("${pw(7)}.show.${b.login}").enabled)
        assertFalse(b.press("${pw(7)}.copy.${b.login}").enabled)
        b.api.engineBusy = false
        b.show(7)
        b.api.engineBusy = true
        assertFalse(b.press("${pw(7)}.hide.${b.login}").enabled)

        val f = Bed()
        f.opened(listOf(NEWER))
        f.api.throwOnRead = true
        f.screens.actions.showVersionPassword(f.login, 7L)
        assertTrue(f.held().isEmpty())
        assertEquals(IphoneItemRows.MASK, f.value(7))
        assertNull(f.screens.copyStored(f.press("${pw(7)}.copy.${f.login}").tap))
        assertEquals(2, f.api.reads.size, "the bed: both reads reached the engine")
        assertNull(f.m.itemOnShow.value?.copied, "no sign of a copy")
        b.crashes.none()
        f.crashes.none()
    }

    /** Attack: an id twice with two shown versions and a copy; a scene whose list no longer builds. */
    @Test
    fun noIdTwiceAndEverySceneBuilds() {
        val b = Bed()
        b.opened(listOf(NEWER, MIDDLE, OLDER))
        b.show(7)
        b.show(5)
        b.screens.copyStored(b.press("${pw(5)}.copy.${b.login}").tap)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: ${ids.groupBy { it }.filter { it.value.size > 1 }.keys}")
        b.crashes.none()
        for (scene in FakeScene.entries) {
            val s = Bed(scene)
            assertTrue(s.rows().isNotEmpty(), "$scene builds a list")
            s.crashes.none()
        }
    }

    /** Attack: a delete done while a version is shown lets the page go but leaves the engine's earlier versions open. */
    @Test
    fun aDeleteDoneClosesTheEnginesEarlierVersions() {
        val b = Bed()
        b.opened(listOf(NEWER))
        b.show(7)
        b.screens.actions.askDeleteItem(b.login)
        assertTrue(assertNotNull(b.m.itemOnShow.value).deleteAsked, "the bed: the question stands")
        b.screens.actions.deleteItem(b.login, assertNotNull(b.m.itemOnShow.value).opening) {}
        assertEquals(1, b.api.deletes, "the bed: deleted")
        assertNull(b.m.itemOnShow.value, "the page goes")
        assertEquals(1, b.api.closes, "the engine's earlier versions closed after the delete")
        assertNull(b.api.history, "the state holds no history")
        b.crashes.none()
    }

    /** Attack: a version that leaves the list keeping its shown text, drawn again unmasked when it is listed again. */
    @Test
    fun aVersionListedAgainIsDrawnMasked() {
        val b = Bed()
        b.opened(listOf(NEWER, MIDDLE))
        b.show(7)
        b.show(5)
        b.api.history = ItemHistoryView(b.login, listOf(MIDDLE), true)
        b.ids()
        assertEquals(setOf(5L), b.held().keys, "only the listed version keeps its text")
        b.api.history = ItemHistoryView(b.login, listOf(NEWER, MIDDLE), true)
        assertEquals(IphoneItemRows.MASK, b.value(7), "listed again with no press: masked")
        assertEquals("v9-held-5", b.value(5), "the listed one stays shown")

        // The state's history of another item: nothing shown is kept.
        b.api.history = ItemHistoryView(b.other, listOf(NEWER, MIDDLE), true)
        b.ids()
        assertTrue(b.held().isEmpty(), "another item's history: nothing kept")
        b.crashes.none()
    }

    /** Attack: a copy after the history is hidden, or a kept give, reading or giving the version's password. */
    @Test
    fun aCopyWithTheHistoryHiddenReadsAndGivesNothing() {
        val b = Bed()
        b.opened(listOf(NEWER))
        val tap = b.press("${pw(7)}.copy.${b.login}").tap
        val o = assertNotNull(b.m.itemOnShow.value).opening
        b.tap("$ROOT.hide")
        assertNull(b.screens.copyStored(tap), "a kept copy press after the hide")
        assertNull(b.modelCopy(o), "the model's copy after the hide")
        assertEquals(0, b.api.reads.size, "nothing read")
        b.crashes.none()
    }

    /** Attack: a state read that throws escaping the show or the copy of a version, or reading the engine. */
    @Test
    fun aStateReadThatThrowsShowsAndCopiesNothingAndIsSaid() {
        val b = Bed()
        b.opened(listOf(NEWER))
        val o = assertNotNull(b.m.itemOnShow.value).opening
        b.api.stateThrows = true
        b.m.showVersionPassword(b.login, 7L)
        assertNotNull(b.m.wentWrong.value, "the show's fault is said")
        assertNull(b.modelCopy(o), "the copy gives nothing")
        b.api.stateThrows = false
        assertTrue(b.held().isEmpty(), "nothing shown")
        assertNull(b.m.itemOnShow.value?.copied, "no sign of a copy")
        assertEquals(0, b.api.reads.size, "nothing read")
        b.crashes.none()
    }
}
