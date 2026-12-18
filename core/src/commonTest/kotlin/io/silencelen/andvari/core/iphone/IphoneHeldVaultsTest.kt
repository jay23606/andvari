package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyProgressView
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.HeldVaultRow
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeKitState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** The copies of vaults no longer shared with this account, drawn under the iPhone's vault list over the engine's fake. */
class IphoneHeldVaultsTest {
    /** The fake, handing its open content shaped as this bed chooses, and recording every copy and removal asked of it. */
    private class Holding(val fake: FakeAppApi) : AppApi by fake {
        val saves = ArrayList<String>()
        val removes = ArrayList<String>()
        var answer: ActionResult = ActionResult.Ok
        var removeAnswer: ActionResult? = null
        var gate: CompletableDeferred<ActionResult>? = null
        var reversed = false
        var stopped = false
        var stateBusy = false
        var copying: CopyProgressView? = null
        var extra: List<HeldVaultRow> = emptyList()

        /** Per copy, how many changes its row says are lost with it; none where it is not named. */
        var lost: Map<String, Int> = emptyMap()

        /** While set, the Trash is refused; the opens asked are counted. */
        var trashRefused = false
        var trashOpens = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.shaped()

            override fun observe(listener: (ContentState) -> Unit) = inner.observe { listener(it.shaped()) }

            override suspend fun saveVaultItemsToPersonal(vaultId: String): ActionResult {
                saves += vaultId
                val g = gate
                return if (g != null) g.await() else answer
            }

            override fun removeFromDevice(vaultId: String): ActionResult {
                removes += vaultId
                removeAnswer?.let { return it }
                if (extra.any { it.vaultId == vaultId }) {
                    extra = extra.filter { it.vaultId != vaultId }
                    return ActionResult.Ok
                }
                return inner.removeFromDevice(vaultId)
            }

            override suspend fun openTrash(): ActionResult {
                trashOpens++
                return if (trashRefused) ActionResult.NotDone(null) else inner.openTrash()
            }
        }

        /** Every state hands new row objects, in the order this bed chooses. */
        fun ContentState.shaped(): ContentState {
            val rows = (held + extra).map { HeldVaultRow(it.vaultId, it.name, it.line, it.itemCount, it.readable, it.expungeAtMs, lost[it.vaultId] ?: 0) }
            return ContentState(
                revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices, sync = sync,
                queued = queued, serverStopped = serverStopped || stopped, syncing = syncing, busy = busy || stateBusy, error = error,
                notice = notice, trash = trash, history = history, attachmentDraft = attachmentDraft, upload = upload,
                held = if (reversed) rows.reversed() else rows, copying = this@Holding.copying ?: copying,
                csvImport = csvImport, exporting = exporting, health = health, pendingSaves = pendingSaves, appliedSaves = appliedSaves,
                deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
                noticeToken = noticeToken, removingLine = removingLine,
            )
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(hold: Boolean = true) {
        val crashes = Crashes()
        val api = Holding(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions

        init {
            val c = assertNotNull(api.fake.fakeContent, "the bed: a content")
            c.addSharedVault(A, "k9-Alpha", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            c.addSharedVault(B, "k9-Beta", VaultAccess.ROLE_WRITER, VaultStanding.VERIFIED)
            c.seedNote(A, "k9-note", "k9-body")
            if (hold) {
                c.holdVault(A, ItemNotice.DELETED, readable = true)
                c.holdVault(B, ItemNotice.DELETED, readable = false)
            }
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun heldIds(): List<String> = ids().filter { it.startsWith(HELD) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun state(): ContentState = assertNotNull(m.content.value, "the bed: a content").state

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun kitInFront() {
            val s = assertNotNull(api.fake.session, "the bed: a session")
            s.kit = FakeKitState(s.account, KitReason.FIRST_KIT, KitStep.REVEAL, inEntry = false) {}
            api.fake.publish()
            seen()
            assertNotNull(api.snapshot.account?.kit, "the bed: the kit's page")
        }

        fun kitAway() {
            assertNotNull(api.fake.session, "the bed: a session").kit = null
            api.fake.publish()
            seen()
        }

        fun deviceLinkInFront() {
            val s = assertNotNull(api.fake.session, "the bed: a session")
            s.hostLink = FakeHostLink("k9-link", Long.MAX_VALUE / 4, "k9-code")
            api.fake.publish()
            seen()
            assertNotNull(api.snapshot.account?.deviceLink, "the bed: the link's page")
        }

        fun deviceLinkAway() {
            assertNotNull(api.fake.session, "the bed: a session").hostLink = null
            api.fake.publish()
            seen()
        }

        fun moveInFront() {
            val row = assertNotNull(api.snapshot.account).vaults.first { it.name == "Family" }
            assertEquals(VaultActionResult.DONE, await { api.fake.vaults.openMoveEverything(row) }, "the bed: the move opens")
            seen()
            assertNotNull(api.snapshot.account?.moving, "the bed: the move's page")
        }

        fun moveAway() {
            api.fake.vaults.closeMoveEverything()
            seen()
        }

        fun nothingCalled(what: String) {
            assertEquals(emptyList(), api.saves, "$what: no copy")
            assertEquals(emptyList(), api.removes, "$what: no removal")
        }

        fun noQuestion(what: String) = assertTrue(heldIds().none { ".ask." in it }, "$what: no question: ${heldIds()}")

        fun heldPresses(): List<IphoneRow.Press> = all().filter { it.id.startsWith(HELD) }.filterIsInstance<IphoneRow.Press>()

        /** The yes of the removal's question drawn for [vaultId], whatever count it was drawn for. */
        fun removeYes(vaultId: String): IphoneRow.Press {
            val yes = at(vaultId, "ask.yes")
            return heldPresses().single { it.id == yes || it.id.startsWith("$yes.") }
        }

        /** A press of the rows, with no snapshot handed after it. */
        fun pressUnseen(id: String) = press(id).tap.press(emptyMap())

        /** An item of the personal vault, the one item an item's page opens in these cases; its id. */
        fun ownItem(): String {
            state().items.firstOrNull()?.let { return it.itemId }
            val own = state().vaults.first { it.personal }.vaultId
            assertNotNull(api.fake.fakeContent, "the bed: a content").seedNote(own, "k9-own", "k9-own-body")
            seen()
            return assertNotNull(state().items.firstOrNull(), "the bed: an item").itemId
        }
    }

    private companion object {
        const val HELD = "vault.held."
        const val A = "00000000-0000-4000-8000-0000000000a1"
        const val B = "00000000-0000-4000-8000-0000000000b2"

        fun at(vaultId: String, part: String) = HELD + IphoneImportRows.idPart(vaultId) + "." + part
    }

    /** Attack: rows drawn with no copy held, copies out of order or not between the items and Sync now, or a Copy press where Android draws none. */
    @Test
    fun theRowsStandInOrderAfterTheItemsAndOnlyWithACopy() {
        val none = Bed(hold = false)
        assertTrue(none.state().held.isEmpty(), "the bed: nothing held")
        assertEquals(emptyList(), none.heldIds(), "nothing drawn")
        none.crashes.none()

        val b = Bed()
        val order = b.state().held.map { it.vaultId }
        assertEquals(setOf(A, B), order.toSet(), "the bed: two held")
        val want = ArrayList<String>()
        want += "${HELD}title"
        for (id in order) {
            want += listOf(at(id, "name"), at(id, "line"), at(id, "count"))
            if (id == A) want += at(id, "copy")
            want += at(id, "remove")
        }
        val ids = b.ids()
        assertEquals(want, b.heldIds(), "Android's order")
        val first = ids.indexOf(want.first())
        val last = ids.indexOf(want.last())
        assertEquals(want, ids.subList(first, last + 1), "the rows together")
        assertEquals(IphoneVaultRows.SYNC_NOW, ids[last + 1], "directly before Sync now: the list draws no import")
        val itemsOrEmpty = ids.indexOfLast { it == IphoneVaultRows.EMPTY || it.startsWith(IphoneVaultRows.ITEMS) }
        assertTrue(itemsOrEmpty in 0 until first, "after the items: $ids")
        assertIs<IphoneRow.Title>(b.all().single { it.id == "${HELD}title" })
        val name = b.line(at(A, "name"))
        assertEquals(ItemText.label("k9-Alpha"), name.text.shown())
        assertEquals(IphonePressStyle.QUIET, b.press(at(A, "copy")).style)
        assertEquals(IphonePressStyle.QUIET, b.press(at(A, "remove")).style)
        assertTrue(b.heldPresses().all { it.enabled }, "all on")

        b.api.stopped = true
        b.seen()
        assertTrue(b.heldIds().none { it.endsWith(".copy") }, "no Copy where nothing can be added")
        b.actions.askHeldVaultSave(A)
        b.seen()
        b.noQuestion("no copy asked where nothing can be added")
        assertTrue(at(A, "remove") in b.heldIds(), "the removal stays")
        b.api.stopped = false

        b.api.stateBusy = true
        b.seen()
        assertTrue(b.heldPresses().none { it.enabled }, "all off while the content is busy")
        b.crashes.none()
    }

    /** Attack: the removal that can lose data runs at the first tap, at Back, twice, on another copy, or once the copy left. */
    @Test
    fun theRemovalAsksFirstAndActsOnceOnThatCopy() {
        val b = Bed()
        b.tap(at(A, "remove"))
        assertEquals(emptyList(), b.api.removes, "the first tap calls nothing")
        val ask = b.line(at(A, "ask.line"))
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.HELD_REMOVE_CONFIRM).shown(), ask.text.shown())
        assertTrue(at(A, "remove") !in b.heldIds() && at(A, "copy") !in b.heldIds(), "the question in the presses' place")
        assertTrue(at(B, "remove") in b.heldIds(), "the other copy's press stays")
        assertEquals(IphonePressStyle.DANGER, b.press(at(A, "ask.yes")).style)
        assertEquals(IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE).shown(), b.press(at(A, "ask.yes")).label.shown())
        b.tap(at(A, "ask.back"))
        assertEquals(emptyList(), b.api.removes, "Back calls nothing")
        b.noQuestion("after Back")

        b.tap(at(A, "remove"))
        val yes = b.press(at(A, "ask.yes"))
        b.api.reversed = true
        b.seen()
        assertEquals(listOf(B, A), b.state().held.map { it.vaultId }, "the bed: read anew in another order")
        yes.tap.press(emptyMap())
        b.seen()
        yes.tap.press(emptyMap())
        b.seen()
        b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
        b.seen()
        assertEquals(listOf(A), b.api.removes, "that copy, once")
        assertTrue(b.state().held.none { it.vaultId == A }, "the copy went")

        b.actions.removeHeldVaultCopy(B, Int.MAX_VALUE)
        b.seen()
        assertEquals(listOf(A), b.api.removes, "a direct call with no question calls nothing")

        b.tap(at(B, "remove"))
        val kept = b.press(at(B, "ask.yes"))
        assertNotNull(b.api.fake.fakeContent).removeFromDevice(B)
        b.seen()
        assertTrue(b.state().held.isEmpty(), "the bed: the copy left behind the list")
        assertEquals(emptyList(), b.heldIds(), "the question went with it")
        kept.tap.press(emptyMap())
        b.actions.removeHeldVaultCopy(B, Int.MAX_VALUE)
        b.seen()
        assertEquals(listOf(A), b.api.removes, "a kept yes calls nothing")
        b.crashes.none()
    }

    /** Attack: a press of the list acts under another page, a cover or a lock, or a question outlives the page stepping aside. */
    @Test
    fun nothingActsWhereTheListIsNotDrawn() {
        val covers = listOf<Triple<String, (Bed) -> Unit, (Bed) -> Unit>>(
            Triple("sharing", { it.actions.openSharing(); it.seen() }, { it.actions.closeSharing(); it.seen() }),
            Triple("settings", { it.actions.openSettings(); it.seen() }, { it.actions.closeSettings(); it.seen() }),
            Triple("kit", { it.kitInFront() }, { it.kitAway() }),
            Triple("device link", { it.deviceLinkInFront() }, { it.deviceLinkAway() }),
            Triple("move", { it.moveInFront() }, { it.moveAway() }),
            Triple("locked", { it.actions.lock(); it.seen() }, { it.unlock() }),
        )
        assertTrue(covers.size < 10, "the bed: a bounded walk")
        for ((what, cover, uncover) in covers) {
            val b = Bed()
            b.tap(at(A, "remove"))
            val kept = listOf(at(A, "ask.yes"), at(A, "ask.back"), at(B, "remove")).map { b.press(it) }
            cover(b)
            assertEquals(emptyList(), b.heldIds(), "$what: nothing of the list drawn")
            for (k in kept) k.tap.press(emptyMap())
            b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
            b.actions.askHeldVaultRemove(B)
            b.actions.askHeldVaultSave(A)
            b.actions.saveHeldVaultItems(A) {}
            b.seen()
            b.nothingCalled(what)
            uncover(b)
            assertTrue(b.heldIds().isNotEmpty(), "$what: the list again")
            b.noQuestion("$what: back")
            b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
            b.seen()
            b.nothingCalled("$what: back")
            b.crashes.none()
        }
    }

    /** Attack: a second copy or a removal while a copy runs, or the running copy forgotten when the page steps aside. */
    @Test
    fun aRunningCopyHoldsEveryPressOfTheList() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.tap(at(A, "copy"))
        assertEquals(emptyList(), b.api.saves, "the first tap asks first")
        assertEquals(IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY).shown(), b.line(at(A, "ask.line")).text.shown())
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.HELD_COPY_TO_PERSONAL).shown(), b.press(at(A, "ask.yes")).label.shown())
        val yes = b.press(at(A, "ask.yes"))
        b.tap(yes.id)
        assertEquals(listOf(A), b.api.saves, "the bed: one copy runs")
        val presses = b.heldPresses()
        assertTrue(presses.isNotEmpty() && presses.none { it.enabled }, "every press off")
        for (p in presses) p.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.actions.askHeldVaultSave(A)
        b.actions.askHeldVaultRemove(B)
        b.actions.saveHeldVaultItems(A) {}
        b.seen()
        b.noQuestion("while it runs")
        assertEquals(listOf(A), b.api.saves, "one call while it runs")
        assertEquals(emptyList(), b.api.removes, "no removal while it runs")

        b.actions.openSharing()
        b.seen()
        b.actions.closeSharing()
        b.seen()
        assertTrue(b.heldPresses().isNotEmpty() && b.heldPresses().none { it.enabled }, "still off after the page stepped aside")

        g.complete(ActionResult.Ok)
        b.seen()
        assertTrue(b.heldPresses().all { it.enabled }, "on again once the answer came")
        assertEquals(listOf(A), b.api.saves, "one call reached the fake")
        b.crashes.none()
    }

    /** Attack: a refusal said nowhere, kept past the next question, or said by a late answer after a lock or a sign-out. */
    @Test
    fun aRefusalIsSaidOnTheListUntilTheNextQuestion() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(at(A, "copy"))
        b.tap(at(A, "ask.yes"))
        val said = b.line("${HELD}said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals("k9-refused", said.text.shown())
        assertEquals(b.ids().indexOf("${HELD}title") + 1, b.ids().indexOf("${HELD}said"), "under the title")
        b.seen()
        assertTrue("${HELD}said" in b.heldIds(), "it stands")
        b.tap(at(B, "remove"))
        assertTrue("${HELD}said" !in b.heldIds(), "gone at the next question")

        b.api.removeAnswer = ActionResult.NotDone("k9-not-removed")
        b.tap(at(B, "ask.yes"))
        assertEquals(listOf(B), b.api.removes)
        assertEquals("k9-not-removed", b.line("${HELD}said").text.shown())
        b.api.removeAnswer = null

        // An answer that comes while a cover stands is said when the list stands again.
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        b.tap(at(A, "copy"))
        assertTrue("${HELD}said" !in b.heldIds(), "the question let the line go")
        b.tap(at(A, "ask.yes"))
        b.kitInFront()
        g.complete(ActionResult.Failed("k9-under-cover"))
        b.seen()
        b.kitAway()
        assertEquals("k9-under-cover", b.line("${HELD}said").text.shown(), "said once the list stands again")
        b.crashes.none()
    }

    /** Attack: a late answer speaks after a lock or into the account after a sign-out. */
    @Test
    fun aLateAnswerSaysNothing() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "lock" to { it.actions.lock(); it.seen() },
            "sign-out" to { it.m.run({ signOut() }); it.seen() },
        )
        assertTrue(roads.size < 5, "the bed: a bounded walk")
        for ((what, road) in roads) {
            val b = Bed()
            val g = CompletableDeferred<ActionResult>()
            b.api.gate = g
            b.tap(at(A, "copy"))
            b.tap(at(A, "ask.yes"))
            assertEquals(listOf(A), b.api.saves, "$what: the bed: asked")
            road(b)
            g.complete(ActionResult.Failed("k9-late"))
            b.seen()
            assertFalse(b.m.heldAnswerKept, "$what: the model keeps no answer")
            if (what == "lock") {
                b.unlock()
                assertTrue(b.heldIds().isNotEmpty(), "$what: the list again")
                assertTrue("${HELD}said" !in b.heldIds(), "$what: says nothing")
                assertTrue(b.heldPresses().all { it.enabled }, "$what: nothing runs")
            }
            assertTrue(b.all().none { r -> r is IphoneRow.Line && "k9-late" in r.text.shown() }, "$what: nowhere")
            b.crashes.none()
        }
    }

    /** Attack: the copying line or the count drawn without its numbers. */
    @Test
    fun theCopyingAndTheCountLinesCarryTheirNumbers() {
        val b = Bed()
        assertTrue("${HELD}copying" !in b.heldIds(), "no copying line while none runs")
        b.api.copying = CopyProgressView(A, 3, 7)
        b.seen()
        val copying = assertIs<IphoneText.Ph>(b.line("${HELD}copying").text)
        assertEquals(IphonePlaceholder.COPYING, copying.placeholder)
        assertEquals(listOf("3", "7"), copying.args)
        val ids = b.heldIds()
        assertTrue(ids.indexOf("${HELD}copying") < ids.indexOf(at(A, "name")), "before the copies")
        val count = assertIs<IphoneText.Ph>(b.line(at(A, "count")).text)
        assertEquals(IphonePlaceholder.HELD_ITEM_COUNT, count.placeholder)
        val n = b.state().held.single { it.vaultId == A }.itemCount
        assertEquals(1, n, "the bed: one item")
        assertEquals(listOf(n.toString()), count.args)
        b.crashes.none()
    }

    /** Attack: ids that leave the list's prefix, carry a place in the list, or break on an id with other characters. */
    @Test
    fun everyIdCarriesTheCopysOwnId() {
        val b = Bed()
        val odd = "k9 a.b/c"
        b.api.extra = listOf(HeldVaultRow(odd, "", "k9-line", 0, true, 0L))
        b.seen()
        val ids = b.heldIds()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        val part = IphoneImportRows.idPart(odd)
        assertTrue(part.all { it.isLetterOrDigit() || it == '-' || it == '_' }, "a usable part: $part")
        for (id in b.state().held.map { it.vaultId }) {
            val p = IphoneImportRows.idPart(id)
            assertTrue(ids.count { it.startsWith("$HELD$p.") } >= 4, "$id: its own rows")
        }
        assertEquals(IphoneVaultRows.HELD_NO_NAME, b.line(at(odd, "name")).text.shown(), "a dash for no name")
        b.tap(at(odd, "remove"))
        b.tap(at(odd, "ask.yes"))
        assertEquals(listOf(odd), b.api.removes, "that copy")
        assertTrue(b.heldIds().none { it.startsWith("$HELD$part.") }, "its rows went")
        b.crashes.none()
    }

    /** A way away from the list and back, built from the model's and the actions' own calls: no snapshot is handed between. */
    private class Route(val what: String, val away: (Bed) -> Unit, val back: (Bed) -> Unit)

    /**
     * Each question of the copy [A], opened on the list; then [route] leaves the list and comes back with no snapshot
     * between, as the phone hands one only when the engine gives one: no question stands on return, the copy's two presses
     * are drawn again, and a yes kept from before calls nothing.
     */
    private fun leaveAndComeBack(route: Route) {
        for (kind in listOf("remove", "copy")) {
            val b = Bed()
            b.ownItem()
            b.pressUnseen(at(A, kind))
            assertTrue(at(A, "ask.yes") in b.heldIds(), "${route.what} $kind: the bed: the question stands")
            val kept = b.press(at(A, "ask.yes"))
            route.away(b)
            assertEquals(emptyList(), b.heldIds(), "${route.what} $kind: the list is hidden")
            route.back(b)
            assertTrue(b.heldIds().isNotEmpty(), "${route.what} $kind: the list again")
            b.noQuestion("${route.what} $kind: on return")
            assertTrue(at(A, "remove") in b.heldIds() && at(A, "copy") in b.heldIds(), "${route.what} $kind: the presses again: ${b.heldIds()}")
            kept.tap.press(emptyMap())
            b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
            b.actions.saveHeldVaultItems(A) {}
            b.nothingCalled("${route.what} $kind: a kept yes")
            assertEquals(setOf(A, B), b.state().held.map { it.vaultId }.toSet(), "${route.what} $kind: both copies stay")
            b.crashes.none()
        }
    }

    /** Attack: a question outlives Settings, Sharing or an item's page, and its yes removes the copy at once on return. */
    @Test
    fun aQuestionGoesWhenSettingsSharingOrAnItemHidesTheList() {
        val routes = listOf(
            Route("settings", { it.actions.openSettings() }, { it.actions.closeSettings() }),
            Route("sharing", { it.actions.openSharing() }, { it.actions.closeSharing() }),
            Route("item", { b -> b.actions.openItem(b.ownItem()) }, { it.actions.closeItem() }),
        )
        assertTrue(routes.size < 10, "a bounded walk")
        for (r in routes) leaveAndComeBack(r)
    }

    /** Attack: a question outlives a new item's editor, the import, Password health or the Trash standing over the list. */
    @Test
    fun aQuestionGoesWhenAnotherPageOfTheVaultHidesTheList() {
        val routes = listOf(
            Route("adding", { b ->
                b.actions.openAddingItem("note")
                assertNotNull(b.m.addingOnShow(), "the bed: a new item's editor")
            }, { b ->
                val n = assertNotNull(b.m.addingOnShow(), "the bed: a new item's editor").number
                b.m.askLeaveAddingItem(n)
                b.actions.leaveAddingItem(n)
            }),
            Route("import", { it.actions.openImportSource() }, { it.actions.closeImportSource() }),
            Route("health", { it.actions.openHealth() }, { it.actions.closeHealth() }),
            Route("trash", { it.actions.openTrash {} }, { it.actions.closeTrash() }),
        )
        assertTrue(routes.size < 10, "a bounded walk")
        for (r in routes) leaveAndComeBack(r)
    }

    /** Guard: while the list stays in view, a snapshot with the list read anew keeps the question of that copy. */
    @Test
    fun aQuestionStaysWhileTheListStaysInView() {
        for (kind in listOf("remove", "copy")) {
            val b = Bed()
            b.tap(at(A, kind))
            b.api.reversed = true
            b.seen()
            b.seen()
            assertEquals(listOf(B, A), b.state().held.map { it.vaultId }, "$kind: the bed: read anew in another order")
            assertTrue(at(A, "ask.yes") in b.heldIds(), "$kind: the question stands")
            assertTrue(at(A, kind) !in b.heldIds(), "$kind: in the presses' place")
            b.tap(at(A, "ask.yes"))
            if (kind == "remove") assertEquals(listOf(A), b.api.removes, "the yes removes that copy") else assertEquals(listOf(A), b.api.saves, "the yes copies that copy")
            b.crashes.none()
        }
    }

    /** Attack: the Trash refused by the engine leaves the question standing, or keeps the next question from opening at once. */
    @Test
    fun aRefusedTrashLeavesTheListWithNoQuestionAndAsksAgain() {
        val b = Bed()
        b.api.trashRefused = true
        b.pressUnseen(at(A, "remove"))
        assertTrue(at(A, "ask.yes") in b.heldIds(), "the bed: the question stands")
        val kept = b.press(at(A, "ask.yes"))
        b.actions.openTrash {}
        assertEquals(1, b.api.trashOpens, "the bed: the Trash was asked")
        assertTrue(b.m.content.value?.state?.trash == null, "the bed: the Trash did not open")
        assertTrue(b.heldIds().isNotEmpty(), "the list stays in view")
        b.noQuestion("after the refused Trash")
        kept.tap.press(emptyMap())
        b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
        assertEquals(emptyList(), b.api.removes, "a kept yes removes nothing")
        assertTrue(b.press(at(A, "remove")).enabled, "Remove is on again at once")
        b.pressUnseen(at(A, "remove"))
        assertTrue(at(A, "ask.yes") in b.heldIds(), "asked again at once")
        b.pressUnseen(at(A, "ask.yes"))
        b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
        assertEquals(listOf(A), b.api.removes, "the new yes removes that copy, once")
        b.crashes.none()
    }

    /** Attack: a question outlives the app going away and coming back with no snapshot handed, its yes ready to act. */
    @Test
    fun aQuestionGoesWhenTheAppGoesAway() {
        for (kind in listOf("remove", "copy")) {
            val b = Bed()
            b.pressUnseen(at(A, kind))
            assertTrue(at(A, "ask.yes") in b.heldIds(), "$kind: the bed: the question stands")
            val kept = b.press(at(A, "ask.yes"))
            b.m.wentAway()
            b.m.returnedToForeground()
            b.noQuestion("$kind: on return")
            kept.tap.press(emptyMap())
            b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
            b.actions.saveHeldVaultItems(A) {}
            b.nothingCalled("$kind: a kept yes")
            b.crashes.none()
        }
    }

    /** Guard: a question left open over a lock and an unlock is not drawn again, and a yes kept from before calls nothing. */
    @Test
    fun aQuestionGoesWithTheLock() {
        for (kind in listOf("remove", "copy")) {
            val b = Bed()
            b.tap(at(A, kind))
            val kept = b.press(at(A, "ask.yes"))
            b.actions.lock()
            b.seen()
            b.unlock()
            assertTrue(b.heldIds().isNotEmpty(), "$kind: the list again")
            b.noQuestion("$kind: after the unlock")
            kept.tap.press(emptyMap())
            b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
            b.actions.saveHeldVaultItems(A) {}
            b.seen()
            b.nothingCalled("$kind: a kept yes")
            b.crashes.none()
        }
    }

    /** Attack: the plain question where changes would be lost, the counted one where none would, or a count off by one. */
    @Test
    fun theRemovalsQuestionNamesTheChangesLostWithTheCopy() {
        for (lost in listOf(-1, 0, 1, 3)) {
            val b = Bed()
            b.api.lost = mapOf(A to lost)
            b.seen()
            b.tap(at(A, "remove"))
            assertRemoveQuestion(b.line(at(A, "ask.line")).text, lost, "lost $lost")
            b.nothingCalled("lost $lost")
            b.crashes.none()
        }
    }

    /** Attack: the count of another copy, a question drawn for a copy whose question is not open, a kept yes acting. */
    @Test
    fun eachRemovalsQuestionNamesItsOwnCopysCount() {
        val b = Bed()
        b.api.lost = mapOf(A to 1, B to 3)
        b.seen()
        b.tap(at(A, "remove"))
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 1, "the first copy")
        assertTrue(at(B, "ask.line") !in b.heldIds(), "no question for the other copy")
        assertEquals(1, countedTexts(b.all()).size, "one count on the page")
        val kept = b.removeYes(A)
        b.tap(at(A, "ask.back"))
        b.tap(at(B, "remove"))
        assertRemoveQuestion(b.line(at(B, "ask.line")).text, 3, "the second copy")
        assertTrue(at(A, "ask.line") !in b.heldIds(), "the first question closed")
        assertEquals(listOf(listOf("3")), countedTexts(b.all()).map { it.args }, "only the open question's count")
        kept.tap.press(emptyMap())
        b.seen()
        b.nothingCalled("a kept yes of the closed question")
        b.crashes.none()
    }

    /** Attack: a count kept from the picture the question opened on, a yes that acts twice or on another copy. */
    @Test
    fun theRemovalsQuestionFollowsTheRowThatStandsAndItsYesActsOnceOnThatCopy() {
        val b = Bed()
        b.api.lost = mapOf(A to 2, B to 5)
        b.seen()
        b.actions.askHeldVaultRemove(A)
        b.seen()
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 2, "as opened")
        b.api.lost = mapOf(A to 0, B to 5)
        b.seen()
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 0, "the changes were sent")
        b.api.lost = mapOf(A to 2, B to 5)
        b.seen()
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 2, "new changes wait")
        b.nothingCalled("no picture acts")

        val yes = b.removeYes(A)
        yes.tap.press(emptyMap())
        yes.tap.press(emptyMap())
        b.seen()
        b.actions.removeHeldVaultCopy(A, Int.MAX_VALUE)
        b.seen()
        assertEquals(listOf(A), b.api.removes, "that copy, once")
        assertTrue(at(B, "remove") in b.heldIds(), "the other copy keeps its press")
        b.crashes.none()
    }

    /** Attack: a count on the question before a copy of the items. */
    @Test
    fun theQuestionBeforeACopyNamesNoCount() {
        val b = Bed()
        b.api.lost = mapOf(A to 3)
        b.seen()
        b.tap(at(A, "copy"))
        assertEquals(IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY).shown(), b.line(at(A, "ask.line")).text.shown(), "its own words")
        assertEquals(emptyList(), countedTexts(b.all()), "no count on the copy's question")
        b.tap(at(A, "ask.back"))
        b.tap(at(A, "remove"))
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 3, "the removal names it")
        b.nothingCalled("asks only")
        b.crashes.none()
    }

    /** Attack: a yes drawn while nothing would be lost that removes the copy with changes its question never named, or closes it. */
    @Test
    fun theListsYesDrawnWhileNothingWouldBeLostRemovesNothingOnceMoreWould() {
        val b = Bed()
        b.actions.askHeldVaultRemove(A)
        b.seen()
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 0, "opened")
        val plain = b.press(at(A, "ask.yes")).tap
        b.api.lost = mapOf(A to 3)
        b.seen()
        plain.press(emptyMap())
        plain.press(emptyMap())
        b.seen()
        b.actions.removeHeldVaultCopy(A, 0)
        b.actions.removeHeldVaultCopy(A, 2)
        b.seen()
        b.nothingCalled("the yes of the earlier question")
        assertEquals(1, b.heldPresses().count { it.id.startsWith(at(A, "ask.yes")) }, "the question stays open")
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 3, "drawn with the count")

        val counted = b.removeYes(A).tap
        b.api.lost = mapOf(A to 4)
        b.seen()
        counted.press(emptyMap())
        b.actions.removeHeldVaultCopy(A, 3)
        b.seen()
        b.nothingCalled("one more after the draw")
        assertRemoveQuestion(b.line(at(A, "ask.line")).text, 4, "drawn with the new count")
        b.removeYes(A).tap.press(emptyMap())
        counted.press(emptyMap())
        plain.press(emptyMap())
        b.actions.removeHeldVaultCopy(A, 4)
        b.seen()
        assertEquals(listOf(A), b.api.removes, "once")
        b.crashes.none()
    }

    /** Attack: a person kept from the list's removal although less would be lost than the question said. */
    @Test
    fun theListsYesActsOnceWhereLessWouldBeLost() {
        for (after in listOf(1, 0, -2)) {
            val b = Bed()
            b.api.lost = mapOf(A to 3)
            b.seen()
            b.actions.askHeldVaultRemove(A)
            b.seen()
            val yes = b.removeYes(A).tap
            b.api.lost = mapOf(A to after)
            b.seen()
            b.actions.removeHeldVaultCopy(A, 3)
            b.actions.removeHeldVaultCopy(A, 3)
            yes.press(emptyMap())
            b.seen()
            assertEquals(listOf(A), b.api.removes, "$after: once")
            b.noQuestion("$after: closed")
            b.crashes.none()
        }
    }

    /** Attack: a yes for one copy, with any count, that removes the copy whose question stands now. */
    @Test
    fun theListsYesForOneCopyNeverRemovesTheOther() {
        val b = Bed()
        b.api.lost = mapOf(A to 0, B to 5)
        b.seen()
        b.actions.askHeldVaultRemove(A)
        b.seen()
        val first = b.press(at(A, "ask.yes")).tap
        b.actions.askHeldVaultRemove(B)
        b.seen()
        first.press(emptyMap())
        for (lost in listOf(-1, 0, 5, Int.MAX_VALUE)) b.actions.removeHeldVaultCopy(A, lost)
        b.actions.removeHeldVaultCopy(B, 4)
        b.seen()
        b.nothingCalled("another copy's yes, or less than would be lost")
        assertEquals(1, b.heldPresses().count { it.id.startsWith(at(B, "ask.yes")) }, "its question stays")
        b.removeYes(B).tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(B), b.api.removes, "its own copy, once")
        b.crashes.none()
    }

    /** Attack: a count below zero taken as more than none, or none as more than one below zero. */
    @Test
    fun noneAndLessThanNoneAreOneForTheListsYes() {
        for ((drawn, standing) in listOf(0 to -1, -1 to 0, -3 to -1)) {
            val b = Bed()
            b.api.lost = mapOf(A to drawn)
            b.seen()
            b.actions.askHeldVaultRemove(A)
            b.seen()
            val yes = b.removeYes(A).tap
            b.api.lost = mapOf(A to standing)
            b.seen()
            yes.press(emptyMap())
            b.seen()
            assertEquals(listOf(A), b.api.removes, "$drawn then $standing")
            b.crashes.none()
        }
    }
}
