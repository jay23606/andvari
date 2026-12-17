package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ItemHistoryView
import io.silencelen.andvari.core.app.ItemVersionView
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** What the presses of an item's secret rows reach: none of them holds the text of a secret that is shown. */
class IphoneItemPressesKeepNoTextTest {
    private class Bed {
        val crashes = Crashes()
        val clock = HandClock()
        val api = fake(FakeScene.VAULTS)
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { })
        val word = "held-text-7"
        val login: String

        init {
            val f = assertNotNull(api.fakeContent)
            login = f.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", word, "https://bank.example")
            // These cases are of what the presses hold, not of the ask (IphoneOneRoadTest has those): it is off, so a
            // Show (which comes through the ask) shows at once.
            api.askOff()
            m.onSnapshot(api.snapshot)
        }

        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(rows(list).single { it.id == id }, id)

        fun open(): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS })
            many.entries.single { it.id == login }.tap.press(emptyMap())
            return screens.rows
        }
    }

    /**
     * What a closure reaches, walked by reflection with bounds: the form and the model are not walked (the model holds
     * the item on show by design), and an item on show is a hit when it holds a shown text; one that holds none is walked
     * as any other object, so the mark of a copy it holds is looked at too.
     */
    private fun keeps(root: Any?, word: String): String? {
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String): String? {
            if (o == null || depth > 8 || seen.size > 5_000) return null
            if (o is String) return if (o == word) "$path (the text)" else null
            if (o is IphoneTrustModel.ItemOnShow && o.shown.isNotEmpty()) return "$path (an item on show holding ${o.shown.keys})"
            if (o is IphoneTrustModel.ItemOnShow && o.versionShown.isNotEmpty()) return "$path (an item on show holding versions ${o.versionShown.keys})"
            if (o is IphoneForm || o is IphoneTrustModel || o is Number || o is Boolean || o is Enum<*>) return null
            if (seen.put(o, true) != null) return null
            if (o is Map<*, *>) { for ((k, v) in o) { walk(k, depth + 1, "$path[k]")?.let { return it }; walk(v, depth + 1, "$path[v]")?.let { return it } }; return null }
            if (o is Collection<*>) { for (e in o) walk(e, depth + 1, "$path[e]")?.let { return it }; return null }
            if (o.javaClass.name.startsWith("java.")) return null
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")?.let { return it }
                }
                c = c.superclass
            }
            return null
        }
        return walk(root, 0, "root")
    }

    @Test
    fun withAValueShownTheHidePressAndTheCopyPressKeepNoText() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        b.press("$f.show.${b.login}", b.open()).tap.press(emptyMap())
        val shown = b.screens.rows
        val hide = b.press("$f.hide.${b.login}", shown).tap
        val copy = b.press("$f.copy.${b.login}", shown).tap
        assertEquals(null, keeps(hide.action, b.word), "the hide press keeps no text")
        assertEquals(null, keeps(copy.makeClip, b.word), "the copy press keeps no text")
        assertEquals(null, keeps(copy.action, b.word), "the copy press's run keeps no text")
    }

    @Test
    fun withAValueHiddenTheShowPressAndTheCopyPressKeepNoText() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val hidden = b.open()
        val show = b.press("$f.show.${b.login}", hidden).tap
        val copy = b.press("$f.copy.${b.login}", hidden).tap
        assertEquals(null, keeps(show.action, b.word), "the show press keeps no text")
        assertEquals(null, keeps(copy.makeClip, b.word), "the copy press keeps no text")
        assertEquals(null, keeps(copy.action, b.word), "the copy press's run keeps no text")
        // A copy changes nothing but its own sign: the item on show then holds the press's mark and no copied text.
        assertEquals(b.word, assertNotNull(b.screens.copyStored(copy), "the bed: a clip").text)
        val held = assertNotNull(b.m.itemOnShow.value, "the item on show")
        assertEquals("$f.copy", held.copied, "the press's mark")
        assertEquals(null, keeps(held, b.word), "the item on show keeps no copied text")
        assertEquals(null, keeps(copy.makeClip, b.word), "after the copy the press keeps no text")
        assertEquals(null, keeps(copy.action, b.word), "after the copy the press's run keeps no text")
        assertEquals(null, keeps(b.screens.rows, b.word), "after the copy the list read keeps no text")
        for ((part, flow) in watchedOf(b.m)) assertFalse(flow.value.toString().contains(b.word), "$part holds no copied text")
    }

    @Test
    fun afterACopyOfAPlainFieldAndOfTheCodeTheItemOnShowKeepsNoCopiedText() {
        val b = Bed()
        val coded = assertNotNull(b.api.fakeContent).seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-c", "held-text-8", listOf("https://mail.example"), "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP")),
        )
        b.m.onSnapshot(b.api.snapshot)
        val many = assertIs<IphoneRow.Many>(b.rows().single { it.id == IphoneVaultRows.ITEMS })
        many.entries.single { it.id == coded }.tap.press(emptyMap())
        assertEquals(coded, b.m.itemOnShow.value?.itemId, "the bed: the page with a code")
        val copied = ArrayList<String>()
        for (mark in listOf("vault.item.username.copy", "vault.item.code.copy")) {
            val press = b.press("$mark.$coded")
            val clip = assertNotNull(if (press.givesClip) press.tap.clip() else b.screens.copyStored(press.tap), "$mark: the bed: a clip")
            assertTrue(clip.text.isNotEmpty(), "$mark: the bed: a copied text")
            copied += clip.text
            val held = assertNotNull(b.m.itemOnShow.value, "$mark: the item on show")
            assertEquals(mark, held.copied, "$mark: the press's mark")
            for (text in copied) assertEquals(null, keeps(held, text), "$mark: the item on show keeps no copied text")
        }
        b.crashes.none()
    }

    /** The fake with the history of the item asked open on one earlier version that held a password, giving [word] for it. */
    private class History(val fake: FakeAppApi, val word: String) : AppApi by fake, AskAgainApi by fake {
        var history: ItemHistoryView? = null
        private var handed: Content? = null

        /** The ask inside its grace: it answers at once with what the content gives. */
        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) =
            onResult(content?.historyPassword(itemId, rev))

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s ->
                    ContentState(
                        revision = s.revision, items = s.items, query = s.query, vaults = s.vaults, vaultNotices = s.vaultNotices,
                        sync = s.sync, queued = s.queued, serverStopped = s.serverStopped, syncing = s.syncing, busy = s.busy,
                        error = s.error, notice = s.notice, trash = s.trash, history = history, attachmentDraft = s.attachmentDraft,
                        upload = s.upload, held = s.held, copying = s.copying, csvImport = s.csvImport, exporting = s.exporting,
                        health = s.health, pendingSaves = s.pendingSaves, appliedSaves = s.appliedSaves, deletedVaults = s.deletedVaults,
                        space = s.space, storage = s.storage, noticeKind = s.noticeKind, lockCut = s.lockCut, noticeToken = s.noticeToken,
                        removingLine = s.removingLine,
                    )
                }

            override suspend fun openItemHistory(itemId: String): ActionResult {
                history = ItemHistoryView(itemId, listOf(ItemVersionView(4L, 1_600_000_000_000L, "Bank", null, true)), true)
                return ActionResult.Ok
            }

            override fun closeItemHistory() {
                history = null
            }

            override fun historyPassword(itemId: String, rev: Long): String? = word
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    @Test
    fun theShowHideAndCopyPressesOfAnEarlierVersionKeepNoText() {
        val crashes = Crashes()
        val api = History(fake(FakeScene.VAULTS), "held-text-9")
        val m = model(api, crashes, HandClock().read)
        val screens = IphoneScreens(m, crashes.scope, { })
        val login = assertNotNull(api.fake.fakeContent).seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank", "rowan-k", "held-text-7", "https://bank.example")
        m.onSnapshot(api.snapshot)
        screens.actions.openItem(login)
        fun press(id: String): IphoneRow.Press =
            assertIs(ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }.single { it.id == id }, id)
        press("${IphoneItemRows.HISTORY}.open.$login").tap.press(emptyMap())
        val root = "${IphoneItemRows.HISTORY}.4.password"
        val show = press("$root.show.$login").tap
        val copy = press("$root.copy.$login").tap
        assertEquals(null, keeps(show.action, api.word), "the show press keeps no text")
        assertEquals(null, keeps(copy.makeClip, api.word), "the copy press keeps no text")
        show.press(emptyMap())
        assertEquals(api.word, assertNotNull(m.itemOnShow.value).versionShown[4L], "the bed: the version is shown")
        val hide = press("$root.hide.$login").tap
        val shownCopy = press("$root.copy.$login").tap
        assertEquals(null, keeps(hide.action, api.word), "the hide press keeps no text")
        assertEquals(null, keeps(shownCopy.makeClip, api.word), "the copy press keeps no text while shown")
        hide.press(emptyMap())
        assertEquals(api.word, assertNotNull(screens.copyStored(shownCopy), "the bed: a clip").text)
        val held = assertNotNull(m.itemOnShow.value, "the item on show")
        assertEquals("$root.copy", held.copied, "the press's mark")
        assertEquals(null, keeps(held, api.word), "the item on show keeps no copied text")
        crashes.none()
    }

    /** The walker's own bed: it finds a text that a closure does hold. */
    @Test
    fun theWalkerFindsAHeldText() {
        val held = listOf("held-text-7")
        val closure = { held.size }
        assertFalse(keeps(closure, "held-text-7") == null)
        assertTrue(keeps({ 1 }, "held-text-7") == null)
    }
}
