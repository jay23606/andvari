package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.content.VaultSyncState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Deleting an item from its own page on the iPhone: offered where Android offers it, asked first in place, made only by
 * the yes of the question that stands on that item's page in the same opening of the vault, once, and a delete that was
 * not done leaves the item where it was with the engine's reason.
 */
class IphoneItemDeleteTest {
    /** The fake with its ask, counting the deletes asked of its content, holding them unanswered while [holding], or throwing. */
    private class Holding(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val deletes = ArrayList<String>()
        var holding = false
        var throwing = false
        val viewOnly = HashSet<String>()
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        /** The delete held now answers. */
        fun release() {
            val g = assertNotNull(gate, "the bed: a delete is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun itemDetail(itemId: String): ItemDetail? {
                val d = inner.itemDetail(itemId) ?: return null
                return if (itemId in viewOnly) d.copy(editable = false) else d
            }

            override suspend fun deleteItem(itemId: String): ActionResult {
                deletes += itemId
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                if (throwing) throw IllegalStateException("the bed: the engine throws")
                return inner.deleteItem(itemId)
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
        val clock = HandClock(1_000L)
        val api = Holding(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = IphoneActions(m)
        var first = ""
        var second = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            first = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "k7-held-word", listOf("https://bank.example"))))
            second = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "k7-other-word", listOf("https://mail.example"))))
            // These cases are of the delete, not of the ask (IphoneOneRoadTest has those): it is off, so a Show (which
            // comes through the ask) shows at once.
            api.fake.askOff()
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun back() {
            assertIs<IphoneRow.Back>(row(IphoneItemRows.BACK)).tap.press(emptyMap())
            assertNull(m.itemOnShow.value, "the bed: back on the items")
        }

        fun lock() {
            press(IphoneVaultRows.LOCK).tap.press(emptyMap())
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        /** The Delete press of [item]'s page. */
        fun deletePress(item: String, list: IphoneRowList = screens.rows): IphoneRow.Press = press("$DELETE$item", list)

        /** A tap of the Delete press of [item]'s page: the question opens. */
        fun ask(item: String) {
            deletePress(item).tap.press(emptyMap())
            assertNotNull(question(), "the bed: the question stands")
        }

        /** The question on show; null for none. */
        fun question(list: IphoneRowList = screens.rows): IphoneRow.Ask? = rows(list).filter { it.id == ASK }.let {
            assertTrue(it.size <= 1, "one question at most")
            it.singleOrNull()?.let { r -> assertIs<IphoneRow.Ask>(r) }
        }

        /** The ids of the item rows that are no part of the delete, nor the move or copy press its question hides. */
        fun otherIds(list: IphoneRowList = screens.rows): List<String> = ids(list).filter { !it.startsWith(DELETE_ROOT) && !it.startsWith(IphoneItemRows.MOVE) }

        /** The names the items show. */
        fun entries(): List<String> = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.map { it.id }

        /** The yes of the page on show now, made as a call with its answer kept. */
        fun yesNow(answers: MutableList<ActionResult?>) {
            val page = assertNotNull(m.itemOnShow.value, "the bed: a page on show")
            actions.deleteItem(page.itemId, page.opening) { answers += it }
        }

        fun stillThere(item: String, what: String) = assertNotNull(fake().itemDetail(item), "$what: the item stands")
    }

    private companion object {
        const val DELETE_ROOT = "vault.item.delete"
        const val DELETE = "vault.item.delete."
        const val ASK = "vault.item.delete.ask"
        const val ASK_LINE = "vault.item.delete.ask.line"
        const val YES = "vault.item.delete.yes."
        const val KEEP = "vault.item.delete.keep."
        const val SAID = "vault.item.delete.said"
        const val COPIED_MS = 3_500L
    }

    private fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder

    /** The Delete press stands on [item]'s page as the page's last own row, after the earlier versions' press and the Edit press where one stands, with no question. */
    private fun assertOffered(b: Bed, item: String, what: String) {
        val ids = b.ids()
        val press = "$DELETE$item"
        val at = ids.indexOf(press)
        assertTrue(at > 0, "$what: the Delete press")
        val edit = "vault.item.edit.$item"
        val before = if (ids[at - 1] == edit) at - 2 else at - 1
        assertEquals(IphoneItemRows.HISTORY_OPEN + "." + item, ids[before], "$what: after the earlier versions' press, directly or past the Edit press")
        // Only the move or copy press, where it stands, follows Delete.
        val next = if (ids.getOrNull(at + 1) == "${IphoneItemRows.MOVE}.$item") at + 2 else at + 1
        assertEquals(IphoneVaultRows.LOCK, ids.getOrNull(next), "$what: the page's last own row but the move or copy press")
        val p = b.deletePress(item)
        assertEquals(IphonePressStyle.DANGER, p.style, "$what: the danger style")
        assertEquals(IphonePlaceholder.ITEM_DELETE, label(p), "$what: the Delete word")
        assertTrue(p.enabled, "$what: enabled")
        assertNull(b.question(), "$what: no question")
    }

    /** Nothing of the delete stands on the page on show. */
    private fun assertNotOffered(b: Bed, what: String) {
        assertTrue(b.ids().none { it.startsWith(DELETE_ROOT) }, "$what: no Delete press and no question")
    }

    // ---- 1. offered where Android offers it ----

    /** Attack: Delete offered on a view-only item, under a stopped server or a stopped sync, or a kept yes deletes there. */
    @Test
    fun deleteIsOfferedOnlyWhereAndroidOffersIt() {
        val b = Bed()
        b.open(b.first)
        assertOffered(b, b.first, "editable, running")
        b.back()

        val viewOnly = Bed()
        viewOnly.api.viewOnly += viewOnly.second
        viewOnly.open(viewOnly.second)
        assertNotOffered(viewOnly, "view only")
        viewOnly.actions.askDeleteItem(viewOnly.second)
        assertNotOffered(viewOnly, "view only, asked all the same")
        val viewAnswers = ArrayList<ActionResult?>()
        viewOnly.yesNow(viewAnswers)
        assertEquals(listOf<ActionResult?>(null), viewAnswers, "view only: nothing launched")
        assertTrue(viewOnly.api.deletes.isEmpty(), "view only: the engine is not asked")
        viewOnly.stillThere(viewOnly.second, "view only")

        val stopped = Bed()
        stopped.open(stopped.first)
        stopped.ask(stopped.first)
        val keptYes = assertNotNull(stopped.question()).yes
        stopped.fake().stopServer()
        stopped.seen()
        assertTrue(assertNotNull(stopped.m.content.value).state.serverStopped, "the bed: the server stopped")
        stopped.screens.rows
        if (stopped.m.itemOnShow.value != null) assertNotOffered(stopped, "stopped server")
        keptYes.tap.press(emptyMap())
        val stoppedAnswers = ArrayList<ActionResult?>()
        if (stopped.m.itemOnShow.value != null) stopped.yesNow(stoppedAnswers)
        assertTrue(stoppedAnswers.all { it == null }, "stopped server: nothing launched")
        assertTrue(stopped.api.deletes.isEmpty(), "stopped server: the engine is not asked")
        stopped.stillThere(stopped.first, "stopped server")

        val halted = Bed()
        halted.open(halted.first)
        halted.ask(halted.first)
        val haltedYes = assertNotNull(halted.question()).yes
        halted.fake().failNextWith(ItemFailure.Halted)
        halted.crashes.scope.launch { halted.fake().refresh() }
        halted.seen()
        assertEquals(VaultSyncState.STOPPED, assertNotNull(halted.m.content.value).state.sync, "the bed: sync stopped")
        if (halted.m.itemOnShow.value != null) assertNotOffered(halted, "stopped sync")
        haltedYes.tap.press(emptyMap())
        val haltedAnswers = ArrayList<ActionResult?>()
        if (halted.m.itemOnShow.value != null) halted.yesNow(haltedAnswers)
        assertTrue(haltedAnswers.all { it == null }, "stopped sync: nothing launched")
        assertTrue(halted.api.deletes.isEmpty(), "stopped sync: the engine is not asked")
        halted.stillThere(halted.first, "stopped sync")

        for (bed in listOf(b, viewOnly, stopped, halted)) bed.crashes.none()
    }

    // ---- 2. the question ----

    /** Attack: a tap on Delete deletes, the question stands elsewhere or misses a part, Keep deletes, or two questions stand. */
    @Test
    fun aTapAsksInPlaceAndKeepClosesTheQuestion() {
        val b = Bed()
        b.open(b.first)
        val before = b.ids()
        val pressAt = before.indexOf("$DELETE${b.first}")
        b.ask(b.first)
        assertTrue(b.api.deletes.isEmpty(), "a tap deletes nothing")
        b.stillThere(b.first, "a tap")
        val after = b.ids()
        assertEquals(pressAt, after.indexOf(ASK), "the question at the press's place")
        assertEquals(before.filter { !it.startsWith(DELETE_ROOT) && !it.startsWith(IphoneItemRows.MOVE) }, b.otherIds(), "no other row moves")
        val q = assertNotNull(b.question())
        assertFalse(q.over, "in place")
        assertEquals(assertNotNull(b.fake().itemDetail(b.first)).name, q.question.shown(), "the question is the item's name")
        val line = assertIs<IphoneRow.Line>(q.body.single())
        assertEquals(ASK_LINE, line.id)
        assertEquals(IphonePlaceholder.ITEM_DELETE_CONFIRM, assertIs<IphoneText.Ph>(line.text).placeholder, "the body's line")
        assertEquals(IphoneLineLook.PLAIN, line.look)
        assertEquals("$YES${b.first}", q.yes.id)
        assertEquals(IphonePressStyle.DANGER, q.yes.style)
        assertEquals(IphonePlaceholder.ITEM_DELETE, label(q.yes))
        assertTrue(q.yes.enabled)
        assertEquals("$KEEP${b.first}", q.no.id)
        assertEquals(IphonePressStyle.SECOND, q.no.style)
        assertEquals(IphonePlaceholder.ITEM_KEEP, label(q.no))
        assertTrue(q.no.enabled)
        assertTrue(after.none { it == "$DELETE${b.first}" }, "the press gives way to the question")

        q.no.tap.press(emptyMap())
        assertNull(b.question(), "Keep closes the question")
        assertEquals(before, b.ids(), "the page as it was")
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the item stays on show")
        b.stillThere(b.first, "Keep")
        assertTrue(b.api.deletes.isEmpty(), "Keep deletes nothing")

        b.actions.openSignOutAsk()
        assertNotNull(b.m.signOutAskOpenNow, "the bed: the sign-out question is open")
        b.ask(b.first)
        assertNull(b.m.signOutAskOpenNow, "opening the delete question closes the sign-out question")
        b.actions.openSignOutAsk()
        assertNotNull(b.m.signOutAskOpenNow, "the bed: the sign-out question is open again")
        assertNull(b.question(), "opening the sign-out question closes the delete question")
        assertTrue(b.api.deletes.isEmpty(), "nothing deleted")
        b.crashes.none()
    }

    // ---- 3. yes deletes that item only, once ----

    /** Attack: the yes deletes another item, asks the engine twice, or a second yes while the first runs asks again. */
    @Test
    fun yesDeletesThatItemOnlyAndOnce() {
        val b = Bed()
        val all = b.entries()
        b.open(b.first)
        b.ask(b.first)
        b.api.holding = true
        val kept = assertNotNull(b.question()).yes
        kept.tap.press(emptyMap())
        assertEquals(listOf(b.first), b.api.deletes, "the engine is asked once, for that item")
        val running = assertNotNull(b.question(), "the question stays while the delete runs")
        assertFalse(running.yes.enabled, "the yes not enabled while it runs")
        assertFalse(running.no.enabled, "the no not enabled while it runs")
        running.yes.tap.press(emptyMap())
        kept.tap.press(emptyMap())
        val second = ArrayList<ActionResult?>()
        b.yesNow(second)
        assertEquals(listOf<ActionResult?>(null), second, "a second yes launches nothing")
        assertEquals(listOf(b.first), b.api.deletes, "a second yes while the first runs asks the engine nothing")

        b.api.holding = false
        b.api.release()
        assertNull(b.m.itemOnShow.value, "done: the page goes")
        assertEquals(all.filter { it != b.first }, b.entries(), "the items without that one, every other one stands")
        assertNull(b.fake().itemDetail(b.first), "the item is deleted")
        b.stillThere(b.second, "the other item")
        assertEquals(listOf(b.first), b.api.deletes, "asked once in all")
        b.crashes.none()
    }

    // ---- 4. kept presses delete nothing ----

    /** Attack: a yes kept from another page, a page left, an earlier opening, or after Keep, a lock or the app away deletes. */
    @Test
    fun keptYesPressesDeleteNothing() {
        fun bed(what: String, between: (Bed, String) -> Unit) {
            val b = Bed()
            b.open(b.first)
            b.ask(b.first)
            val kept = assertNotNull(b.question()).yes
            val page = assertNotNull(b.m.itemOnShow.value)
            val opening = page.opening
            between(b, b.first)
            kept.tap.press(emptyMap())
            val answers = ArrayList<ActionResult?>()
            b.actions.deleteItem(b.first, opening) { answers += it }
            assertEquals(listOf<ActionResult?>(null), answers, "$what: nothing launched")
            assertTrue(b.api.deletes.isEmpty(), "$what: the engine is not asked")
            if (b.api.snapshot.phase == AppPhase.LOCKED) {
                // Back in front first: a vault opened in the background is locked at once.
                b.m.returnedToForeground()
                b.unlock()
            }
            b.stillThere(b.first, what)
            b.stillThere(b.second, what)
            b.crashes.none()
        }
        bed("another item's page") { b, _ ->
            b.back()
            b.open(b.second)
            b.ask(b.second)
        }
        bed("a page left by back") { b, _ -> b.back() }
        bed("an earlier opening") { b, item ->
            b.lock()
            b.unlock()
            b.open(item)
            b.ask(item)
        }
        bed("after Keep") { b, _ -> assertNotNull(b.question()).no.tap.press(emptyMap()) }
        bed("after a lock") { b, _ -> b.lock() }
        bed("after the app left the front") { b, _ ->
            b.m.backgrounded()
            b.seen()
        }
        bed("after the app went away") { b, _ ->
            b.m.wentAway()
            b.seen()
        }
    }

    // ---- 5. let go ----

    /** Attack: a question outlives its page, its opening, the app's place in front or the session, or a show or a copy drops it. */
    @Test
    fun theQuestionIsLetGoWithWhatHeldIt() {
        fun reopened(b: Bed, item: String, what: String) {
            if (b.api.snapshot.phase == AppPhase.LOCKED) b.unlock()
            if (b.m.itemOnShow.value?.itemId != item) {
                if (b.m.itemOnShow.value != null) b.back()
                b.open(item)
            }
            assertOffered(b, item, "$what, opened again")
        }

        fun bed(what: String, reopen: Boolean = true, away: (Bed) -> Unit) {
            val b = Bed()
            b.open(b.first)
            b.ask(b.first)
            away(b)
            assertTrue(b.m.itemOnShow.value?.let { it.deleteAsked } != true, "$what: the question is let go")
            assertTrue(b.api.deletes.isEmpty(), "$what: unanswered")
            if (reopen) {
                reopened(b, b.first, what)
                b.stillThere(b.first, what)
            }
            b.crashes.none()
        }
        bed("back") { it.back() }
        bed("another item") { b ->
            b.back()
            b.open(b.second)
            assertOffered(b, b.second, "another item")
        }
        bed("a lock by the press") { it.lock() }
        bed("a lock by idle time") { b ->
            b.clock.now += b.m.autoLockMs() + 1_000L
            b.m.tick()
            b.seen()
            assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked by idle time")
        }
        bed("the app in the background") { b ->
            b.m.backgrounded()
            b.seen()
            b.m.returnedToForeground()
            b.seen()
        }
        bed("the app away") { b ->
            b.m.wentAway()
            b.seen()
            b.m.returnedToForeground()
            b.seen()
        }
        bed("a sign-out", reopen = false) { b ->
            b.m.run({ signOut() })
            b.seen()
            assertNull(b.m.itemOnShow.value, "a sign-out: the page goes")
        }
        bed("a session the server ended", reopen = false) { b ->
            b.api.fake.script.sessionEndedByServer()
            b.seen()
            assertNull(b.m.itemOnShow.value, "a session ended: the page goes")
        }
        bed("the model's close", reopen = false) { b ->
            b.m.close()
            assertNull(b.m.itemOnShow.value, "the close: the page goes")
        }

        // Show, hide and a copy keep a standing question.
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.actions.showSecret(b.first, SecretField.PASSWORD)
        assertNotNull(b.m.itemOnShow.value?.shown?.get(SecretField.PASSWORD), "the bed: shown")
        assertNotNull(b.question(), "a show keeps the question")
        b.actions.hideSecret(b.first, SecretField.PASSWORD)
        assertNull(b.m.itemOnShow.value?.shown?.get(SecretField.PASSWORD), "the bed: hidden")
        assertNotNull(b.question(), "a hide keeps the question")
        assertNotNull(b.press("${IphoneItemRows.USERNAME}.copy.${b.first}").tap.clip(), "the bed: a copy")
        assertNotNull(b.m.itemOnShow.value?.copied, "the bed: the copy's sign")
        assertNotNull(b.question(), "a copy keeps the question")
        b.clock.now += COPIED_MS
        b.m.tick()
        assertNull(b.m.itemOnShow.value?.copied, "the bed: the copy's sign ended")
        assertNotNull(b.question(), "the copy's end keeps the question")
        assertTrue(b.api.deletes.isEmpty(), "nothing deleted")
        b.crashes.none()
    }

    // ---- 6. not done, nothing lost ----

    /** Attack: a failed delete drops the page, swallows the engine's reason, keeps it past a new question or the page, or speaks for a page that is gone. */
    @Test
    fun aDeleteNotDoneLeavesTheItemWithTheEnginesReason() {
        val b = Bed()
        b.open(b.first)
        b.ask(b.first)
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val answers = ArrayList<ActionResult?>()
        b.yesNow(answers)
        val r = assertNotNull(answers.single(), "the engine answered")
        val message = assertNotNull(
            when (r) {
                is ActionResult.Failed -> r.message
                is ActionResult.NotDone -> r.message
                else -> null
            },
            "the bed: a failure with its message",
        )
        assertEquals(b.first, b.m.itemOnShow.value?.itemId, "the item stays on its page")
        b.stillThere(b.first, "a failure")
        assertNull(b.question(), "the question is closed")
        val ids = b.ids()
        val at = ids.indexOf("$DELETE${b.first}")
        assertTrue(at > 0, "the Delete press stands")
        assertEquals(SAID, ids[at + 1], "the said line directly after the press")
        val said = assertIs<IphoneRow.Line>(b.row(SAID))
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertIs<IphoneText.Plain>(said.text, "the engine's words as plain text")
        assertEquals(message, said.text.shown(), "the engine's words")

        b.ask(b.first)
        assertTrue(b.ids().none { it == SAID }, "a new question takes the message away")
        assertNull(b.m.itemOnShow.value?.deleteSaid, "the model holds no message")
        assertNotNull(b.question()).no.tap.press(emptyMap())
        assertTrue(b.ids().none { it == SAID }, "nor does Keep bring it back")

        b.ask(b.first)
        b.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        b.yesNow(ArrayList())
        assertIs<IphoneRow.Line>(b.row(SAID), "the bed: the message again")
        b.back()
        b.open(b.first)
        assertTrue(b.ids().none { it == SAID }, "the message goes with the page")
        assertEquals(1 + 1, b.api.deletes.size, "the bed: two deletes asked")
        b.crashes.none()

        // The engine throws: the model's line is said, and the item stays.
        val t = Bed()
        t.open(t.first)
        t.ask(t.first)
        t.api.throwing = true
        val thrown = ArrayList<ActionResult?>()
        t.yesNow(thrown)
        assertSame(Contained.FAILED, thrown.single(), "the contained failure")
        assertEquals(ModelLine.VAULT_WENT_WRONG, ownSaid(t.api, t.m), "the model's line is said")
        assertEquals(t.first, t.m.itemOnShow.value?.itemId, "the item stays on its page")
        t.stillThere(t.first, "a throw")
        assertNull(t.question(), "the question is closed")
        assertTrue(t.ids().none { it == SAID }, "no engine's line")
        t.crashes.none()

        // An answer after back says nothing anywhere.
        val g = Bed()
        g.open(g.first)
        g.ask(g.first)
        g.api.holding = true
        g.fake().failNextWith(ItemFailure.Refused("forbidden", 403))
        val late = ArrayList<ActionResult?>()
        g.yesNow(late)
        g.back()
        g.api.holding = false
        g.api.release()
        assertNull(g.m.saidOn(g.api.snapshot), "nothing said")
        assertNull(g.m.itemOnShow.value, "no page comes back")
        g.open(g.first)
        assertNull(g.m.itemOnShow.value?.deleteSaid, "the model holds no message")
        assertTrue(g.ids().none { it == SAID }, "no line on the page opened again")
        assertOffered(g, g.first, "the page opened again")
        g.stillThere(g.first, "an answer after back")
        g.crashes.none()
    }

    // ---- 7. offline, ids, scenes, the fault table ----

    /** Attack: an offline delete keeps the page, an id stands twice, a scene stops building, or a new call misses the fault table. */
    @Test
    fun offlineDeleteIdsScenesAndTheFaultTable() {
        val b = Bed()
        val all = b.entries()
        b.fake().setOffline(true)
        b.seen()
        b.open(b.first)
        b.ask(b.first)
        val answers = ArrayList<ActionResult?>()
        b.yesNow(answers)
        assertIs<ActionResult.Ok>(answers.single(), "the bed: queued offline")
        assertNull(b.m.itemOnShow.value, "offline: the page goes")
        assertEquals(all.filter { it != b.first }, b.entries(), "offline: the items without it")
        b.crashes.none()

        val d = Bed()
        val items = d.entries()
        assertTrue(items.size in 2..500, "the bed: items to open")
        for (id in items) {
            if (d.m.itemOnShow.value != null) d.back()
            d.open(id)
            assertEquals(d.ids().toSet().size, d.ids().size, "$id: no id twice")
            if (d.ids().contains("$DELETE$id")) {
                d.ask(id)
                assertEquals(d.ids().toSet().size, d.ids().size, "$id with the question: no id twice")
                assertNotNull(d.question()).no.tap.press(emptyMap())
            }
            assertTrue(d.ids().filter { it.startsWith(DELETE_ROOT) }.all { it.startsWith("vault.") }, "$id: open-vault ids")
        }
        d.crashes.none()

        for (scene in FakeScene.entries) {
            val c = Crashes()
            val m = model(fake(scene), c)
            val rows = IphoneScreens(m, c.scope, {}).rows.rows
            assertTrue(rows.isNotEmpty(), "$scene builds")
            c.none()
        }

        for (name in listOf("actions.askDeleteItem", "actions.keepItem", "actions.deleteItem")) {
            assertEquals(1, faultRows.count { it.name == name }, "$name stands in the fault table")
        }
    }
}
