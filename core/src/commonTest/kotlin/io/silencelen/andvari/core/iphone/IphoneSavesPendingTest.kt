package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.PendingSaveView
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeKitState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IphoneSavesPendingTest {
    /** The fake, handing its open content with the captured logins this bed chooses, and recording every call on them. */
    private class Saving(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        /** The ask inside its grace: it answers at once with what the content gives. */
        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) =
            onResult(content?.pendingSavePassword(saveId))

        var pending: List<PendingSaveView> = emptyList()
        var trash: List<TrashItemView>? = null
        var stopped = false
        var syncStopped = false
        var stateBusy = false

        /** What a save or a discard answers; a done one takes the login off the list. */
        var answer: ActionResult = ActionResult.Ok
        var gate: CompletableDeferred<ActionResult>? = null
        val confirms = ArrayList<String>()
        val discards = ArrayList<String>()
        val reads = ArrayList<String>()
        val restores = ArrayList<String>()
        var listedTrash: List<TrashItemView> = emptyList()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state.with(pending, trash, stopped, syncStopped, stateBusy)

            override fun observe(listener: (ContentState) -> Unit) =
                inner.observe { listener(it.with(pending, trash, stopped, syncStopped, stateBusy)) }

            override fun pendingSavePassword(id: String): String? {
                reads += id
                return SHOWN_WORDS[id]
            }

            override suspend fun confirmPendingSave(id: String): ActionResult {
                confirms += id
                return acted(id)
            }

            override suspend fun discardPendingSave(id: String): ActionResult {
                discards += id
                return acted(id)
            }

            override suspend fun openTrash(): ActionResult {
                trash = listedTrash
                return ActionResult.Ok
            }

            override suspend fun restoreFromTrash(itemId: String): ActionResult {
                restores += itemId
                return ActionResult.Ok
            }

            override fun closeTrash() {
                trash = null
            }

            private suspend fun acted(id: String): ActionResult {
                val g = gate
                val r = if (g != null) g.await() else answer
                if (r == ActionResult.Ok) pending = pending.filter { it.id != id }
                return r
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
        val api = Saving(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val saidLines = ArrayList<Any>()

        init {
            crashes.scope.launch { m.said.collect { if (it != null) saidLines += it } }
            crashes.scope.launch { m.wentWrong.collect { if (it != null) saidLines += it } }
            api.fake.fakeContent!!.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            api.pending = TWO
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun group(): List<IphoneRow> = all().filter { it.id.startsWith(PENDING) }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun opening(): Any = assertNotNull(m.pendingSavesOpening(), "the bed: the list's opening")

        /** The mark the drawn list carries in its logins' ids, read from the first login's row. */
        fun mark(): String = ids().first { it.startsWith("$PENDING.") && it.endsWith(".0.name") }.removePrefix("$PENDING.").substringBefore('.')
        fun row(i: Int, part: String) = "$PENDING.${mark()}.$i.$part"
        fun save(i: Int) = row(i, "save")
        fun discard(i: Int) = row(i, "discard")
        fun show(i: Int) = row(i, "show")

        /** One recovery kit's page stands in front of the vault, as Settings opens it. */
        fun kitInFront() {
            val s = assertNotNull(api.fake.session, "the bed: a session")
            s.kit = FakeKitState(s.account, KitReason.FIRST_KIT, KitStep.REVEAL, inEntry = false) {}
            api.fake.publish()
            seen()
            assertNotNull(api.snapshot.account?.kit, "the bed: the kit's page")
        }

        /** One device link's page stands in front of the vault. */
        fun deviceLinkInFront() {
            val s = assertNotNull(api.fake.session, "the bed: a session")
            s.hostLink = FakeHostLink("k9-link", Long.MAX_VALUE / 4, "k9-code")
            api.fake.publish()
            seen()
            assertNotNull(api.snapshot.account?.deviceLink, "the bed: the link's page")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun relock() {
            actions.lock()
            seen()
            unlock()
        }

        fun nothingCalled(what: String) {
            assertEquals(emptyList(), api.confirms, "$what: no save")
            assertEquals(emptyList(), api.discards, "$what: no discard")
            assertEquals(emptyList(), api.reads, "$what: no read")
        }

        /** The screen drawn again, as it is at every new state: nothing shown stands in it, and the model holds none. */
        fun noneShown(what: String) {
            assertTrue(all().none { r -> r is IphoneRow.Line && SHOWN_WORDS.values.any { it in r.text.shown() } }, "$what: none drawn")
            assertEquals(0, m.pendingShownCount, "$what: the model holds none")
        }
    }

    private companion object {
        const val PENDING = "vault.saves.pending"
        const val ONE = "k9-id-one"
        const val TWO_ID = "k9-id-two"
        const val HOST = "k9-host-one.example"
        const val USER = "k9-user"

        /** The two captured logins' sample words, by their ids. */
        val SHOWN_WORDS = mapOf(ONE to "k9-sample-word-one", TWO_ID to "k9-sample-word-two")

        val LONG_USER = "u".repeat(400)
        val MARKED_HOST = "k9-" + Char(0x202E) + "evil.example"

        val TWO = listOf(
            PendingSaveView(ONE, HOST, USER, replaces = "k9-login", plainHttp = true, reason = "k9-why", detail = "k9-detail"),
            PendingSaveView(TWO_ID, MARKED_HOST, LONG_USER, replaces = null, plainHttp = false, reason = null, detail = "k9-detail-two"),
        )

        fun ContentState.with(p: List<PendingSaveView>, t: List<TrashItemView>?, stopped: Boolean, syncStopped: Boolean, isBusy: Boolean) = ContentState(
            revision = revision, items = items, query = query, vaults = vaults, vaultNotices = vaultNotices,
            sync = if (syncStopped) io.silencelen.andvari.core.app.content.VaultSyncState.STOPPED else sync,
            queued = queued, serverStopped = serverStopped || stopped, syncing = syncing, busy = busy || isBusy, error = error, notice = notice,
            trash = t, history = history, attachmentDraft = attachmentDraft, upload = upload, held = held, copying = copying,
            csvImport = csvImport, exporting = exporting, health = health, pendingSaves = p, appliedSaves = appliedSaves,
            deletedVaults = deletedVaults, space = space, storage = storage, noticeKind = noticeKind, lockCut = lockCut,
            noticeToken = noticeToken, removingLine = removingLine,
        )

        val IN_TRASH = TrashItemView(
            itemId = "k9-trash-one", name = "k9-gone", type = "login", detail = null, vault = null, deletedAtMs = 1_000L,
            canRestore = true, canPurge = true, notReadYet = false,
        )
    }

    /** Attack: rows out of order, a login's host, username or id in an id or a press, a direction mark or a long name drawn raw. */
    @Test
    fun theRowsStandInOrderAndCarryOnlyPositions() {
        val b = Bed()
        val ids = b.ids()
        val mine = ids.filter { it.startsWith(PENDING) }
        assertEquals(
            listOf(
                "$PENDING.title",
                b.row(0, "name"), b.row(0, "detail"), b.row(0, "replaces"), b.row(0, "http"), b.row(0, "reason"), b.show(0), b.save(0), b.discard(0),
                b.row(1, "name"), b.row(1, "detail"), b.show(1), b.save(1), b.discard(1),
            ),
            mine,
        )
        assertTrue(ids.indexOf("$PENDING.title") > ids.indexOf(IphoneVaultRows.ITEMS), "after the items: $ids")
        assertIs<IphoneRow.Title>(b.all().single { it.id == "$PENDING.title" })
        assertEquals(IphoneLineLook.ERROR, b.line(b.row(0, "http")).look)
        assertEquals(IphoneLineLook.QUIET, b.line(b.row(0, "detail")).look)
        assertEquals("$HOST  ·  $USER", b.line(b.row(0, "name")).text.shown())

        val marked = b.line(b.row(1, "name")).text.shown()
        assertFalse(Char(0x202E) in marked, "the mark is gone")
        assertTrue(marked.endsWith("…"), "cut: ${marked.length}")
        assertTrue(marked.length <= 2 * ItemText.LABEL_MAX_CHARS + 8, "cut: ${marked.length}")

        val replaces = assertIs<IphoneText.Ph>(b.line(b.row(0, "replaces")).text)
        assertEquals(IphonePlaceholder.PENDING_SAVE_REPLACES, replaces.placeholder)
        assertEquals(listOf("k9-login"), replaces.args)

        val forbidden = listOf(ONE, TWO_ID, HOST, USER, LONG_USER, MARKED_HOST, "k9-")
        for (r in b.group()) {
            assertTrue(forbidden.none { it in r.id }, "id ${r.id}")
            if (r is IphoneRow.Press) {
                assertTrue(forbidden.none { f -> f in r.label.shown() || r.sends.any { f in it } || r.mayBeEmpty.any { f in it } }, "press ${r.id}")
            }
        }
        b.nothingCalled("the rows")
        b.crashes.none()
    }

    /** Attack: a save asked twice or for another login, enabled where nothing can be saved, or its discard shut with it. */
    @Test
    fun saveAsksOnceAndIsOffWhereNothingCanBeSaved() {
        val b = Bed()
        val g = CompletableDeferred<ActionResult>()
        b.api.gate = g
        val o = b.opening()
        b.tap(b.save(1))
        assertEquals(listOf(TWO_ID), b.api.confirms)
        b.press(b.save(1)).tap.press(emptyMap())
        b.actions.confirmPendingSave(TWO_ID, o) {}
        b.actions.discardPendingSave(ONE, o) {}
        assertEquals(listOf(TWO_ID), b.api.confirms, "no second save in flight")
        assertEquals(emptyList(), b.api.discards, "one at a time")
        b.api.gate = null
        g.complete(ActionResult.Ok)
        b.seen()
        assertEquals(listOf(PENDING + ".title", b.row(0, "name")), b.ids().filter { it.startsWith(PENDING) }.take(2))

        for (stop in 0 until 2) {
            b.api.stopped = stop == 0
            b.api.syncStopped = stop == 1
            b.seen()
            assertFalse(b.press(b.save(0)).enabled, "save off at $stop")
            assertTrue(b.press(b.discard(0)).enabled, "discard on at $stop")
            b.actions.confirmPendingSave(ONE, b.opening()) {}
        }
        assertEquals(listOf(TWO_ID), b.api.confirms, "nothing saved where stopped")
        b.api.stopped = false
        b.api.syncStopped = false
        b.api.stateBusy = true
        b.seen()
        assertFalse(b.press(b.save(0)).enabled)
        assertFalse(b.press(b.discard(0)).enabled)
        b.actions.confirmPendingSave(ONE, b.opening()) {}
        b.actions.discardPendingSave(ONE, b.opening()) {}
        assertEquals(listOf(TWO_ID), b.api.confirms, "nothing while busy")
        assertEquals(emptyList(), b.api.discards, "nothing while busy")
        b.crashes.none()
    }

    /** Attack: a discard asking for another login, or anything else. */
    @Test
    fun discardAsksOnceForThatLoginAndNothingElse() {
        val b = Bed()
        b.tap(b.discard(0))
        assertEquals(listOf(ONE), b.api.discards)
        assertEquals(emptyList(), b.api.confirms)
        assertEquals(emptyList(), b.api.reads)
        assertEquals(1, b.ids().count { it.startsWith(PENDING) && it.endsWith(".discard") })
        assertEquals(emptyList(), b.saidLines)
        b.crashes.none()
    }

    /** Attack: the shown password in an id or in two rows, read twice, or outliving any road that should end it. */
    @Test
    fun theShownPasswordStandsOnceAndEveryRoadLetsItGo() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "save" to { b -> b.tap(b.save(0)) },
            "discard" to { b -> b.tap(b.discard(0)) },
            "left the list" to { b -> b.api.pending = TWO.drop(1); b.seen() },
            "an item opened and closed" to { b ->
                b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId)
                b.seen()
                b.actions.closeItem()
                b.seen()
            },
            "a lock" to { b ->
                b.actions.lock()
                b.seen()
                assertEquals(0, b.m.pendingShownCount, "a lock: held while locked")
                b.unlock()
            },
        )
        assertTrue(roads.size < 20, "the bed: a bounded walk")
        for ((name, road) in roads) {
            val b = Bed()
            b.tap(b.show(0))
            assertEquals(listOf(ONE), b.api.reads, "$name: one read")
            val word = SHOWN_WORDS.getValue(ONE)
            val holding = b.all().filter { r -> r is IphoneRow.Line && word in r.text.shown() }
            assertEquals(listOf(b.row(0, "shown")), holding.map { it.id }, "$name: one row")
            assertTrue(b.all().none { word in it.id }, "$name: no id")
            assertTrue(b.show(0) !in b.ids() && b.show(1) in b.ids(), "$name: the press of that login only")
            assertEquals(1, b.m.pendingShownCount)
            road(b)
            b.noneShown(name)
            assertTrue(b.ids().none { it.endsWith(".shown") }, "$name: ${b.ids()}")
            b.crashes.none()
        }
    }

    /** Attack: a kept press acting on a login gone, after a lock, on another page, or in a new opening. */
    @Test
    fun aKeptPressActsNowhereElse() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "left the list" to { b -> b.api.pending = emptyList(); b.seen() },
            "a lock" to { b -> b.relock() },
            "an item" to { b -> b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId); b.seen() },
            "settings" to { b -> b.actions.openSettings(); b.seen() },
            "the trash" to { b -> b.actions.openTrash {}; b.seen() },
        )
        assertTrue(roads.size < 20, "the bed: a bounded walk")
        for ((name, road) in roads) {
            for (which in 0 until 3) {
                val b = Bed()
                val o = b.opening()
                val kept = b.press(listOf(b.save(0), b.discard(0), b.show(0))[which])
                road(b)
                if (name != "left the list" && name != "a lock") assertTrue(b.ids().none { it.startsWith(PENDING) }, "$name: ${b.ids()}")
                kept.tap.press(emptyMap())
                when (which) {
                    0 -> b.actions.confirmPendingSave(ONE, o) {}
                    1 -> b.actions.discardPendingSave(ONE, o) {}
                    else -> b.actions.showPendingSavePassword(ONE, o)
                }
                b.seen()
                b.nothingCalled("$name, $which")
                b.noneShown("$name, $which")
                b.crashes.none()
            }
        }
    }

    /** Attack: the group drawn on a page that is not the list, or a title with nothing under it. */
    @Test
    fun theGroupStandsOnlyOnTheListAndOnlyWithLogins() {
        val pages: List<Pair<String, (Bed) -> Unit>> = listOf(
            "an item" to { b -> b.actions.openItem(assertNotNull(b.m.contentState.value).items.first().itemId); b.seen() },
            "the trash" to { b -> b.actions.openTrash {}; b.seen() },
            "settings" to { b -> b.actions.openSettings(); b.seen() },
            "the import" to { b -> b.actions.openImportSource(); b.seen() },
        )
        for ((name, open) in pages) {
            val b = Bed()
            assertTrue("$PENDING.title" in b.ids(), "$name: the bed")
            open(b)
            assertTrue(b.ids().none { it.startsWith(PENDING) }, "$name: ${b.ids()}")
            b.crashes.none()
        }
        val b = Bed()
        b.api.pending = emptyList()
        b.seen()
        assertTrue(b.ids().none { it.startsWith(PENDING) }, "empty: ${b.ids()}")
        b.crashes.none()
    }

    /** Attack: a failed save unsaid, said twice, taking the login off, or stopping a later try. */
    @Test
    fun aFailedSaveIsSaidOnceAndANewTapAsksAgain() {
        val b = Bed()
        b.api.answer = ActionResult.Failed("k9-refused")
        b.tap(b.save(0))
        assertEquals(listOf(ONE), b.api.confirms)
        assertEquals(1, b.all().count { r -> r is IphoneRow.Line && "k9-refused" in r.text.shown() }, "said once: ${b.ids()}")
        assertEquals(IphoneLineLook.ERROR, b.line("$PENDING.said").look)
        assertTrue(b.row(0, "name") in b.ids(), "the login stays")
        assertEquals(emptyList(), b.saidLines, "nothing said elsewhere")
        b.tap(b.save(0))
        assertEquals(listOf(ONE, ONE), b.api.confirms, "asked again")
        assertEquals(1, b.all().count { r -> r is IphoneRow.Line && "k9-refused" in r.text.shown() })
        b.api.answer = ActionResult.Ok
        b.tap(b.save(0))
        assertNull(b.all().firstOrNull { it.id == "$PENDING.said" }, "done says nothing")
        b.crashes.none()
    }

    /** Attack: a press kept for the first login acting on the second, which now stands at the first one's position. */
    @Test
    fun aKeptPressOfALoginThatLeftActsOnNoOtherLogin() {
        for (which in 0 until 3) {
            for (readBetween in listOf(false, true)) {
                val b = Bed()
                val kept = b.press(listOf(b.save(0), b.discard(0), b.show(0))[which])
                b.api.pending = TWO.drop(1)
                b.seen()
                if (readBetween) b.all()
                kept.tap.press(emptyMap())
                b.seen()
                b.nothingCalled("$which, read between $readBetween")
                b.noneShown("$which, read between $readBetween")
                assertTrue(b.press(b.show(0)).enabled, "the second login's own press stands")
                b.crashes.none()
            }
        }
        for (which in 0 until 3) {
            val b = Bed()
            b.api.pending = TWO.drop(1)
            b.seen()
            b.tap(listOf(b.save(0), b.discard(0), b.show(0))[which])
            assertEquals(if (which == 0) listOf(TWO_ID) else emptyList(), b.api.confirms, "fresh $which: save")
            assertEquals(if (which == 1) listOf(TWO_ID) else emptyList(), b.api.discards, "fresh $which: discard")
            assertEquals(if (which == 2) listOf(TWO_ID) else emptyList(), b.api.reads, "fresh $which: read")
            b.crashes.none()
        }
    }

    /** Attack: the list drawn again exactly as at first, after a login left it or after it stood empty, taking a kept press. */
    @Test
    fun aListLikeTheFirstAgainCarriesANewMark() {
        val roads: List<Pair<String, List<PendingSaveView>>> = listOf("the first left" to TWO.drop(1), "both left" to emptyList())
        assertTrue(roads.size < 20, "the bed: a bounded walk")
        for ((name, between) in roads) {
            for (which in 0 until 3) {
                val b = Bed()
                val first = b.mark()
                val ids = b.ids().filter { it.startsWith(PENDING) }
                val kept = listOf(b.save(0), b.discard(0), b.show(0), b.save(1), b.discard(1), b.show(1)).map { b.press(it) }
                b.api.pending = between
                b.seen()
                b.all()
                b.api.pending = TWO
                b.seen()
                assertTrue(b.mark() != first, "$name: a new mark")
                val again = b.ids().filter { it.startsWith(PENDING) }
                assertTrue(again.filter { it != "$PENDING.title" }.none { it in ids }, "$name: no login's id of the first list: $again")
                kept[which].tap.press(emptyMap())
                kept[which + 3].tap.press(emptyMap())
                b.seen()
                b.nothingCalled("$name, $which")
                b.noneShown("$name, $which")
                b.crashes.none()
            }
        }
    }

    /** Attack: a login's id, host or name in an id; a mark moved by drawing one state twice; a press kept across a lock. */
    @Test
    fun theMarkSaysNothingOfALoginAndStaysForOneState() {
        val b = Bed()
        val first = b.ids()
        assertEquals(first, b.ids(), "two builds, one state")
        assertEquals(first, b.ids(), "three builds, one state")
        val forbidden = listOf(ONE, TWO_ID, HOST, USER, LONG_USER, MARKED_HOST, "k9-", "example")
        for (id in first.filter { it.startsWith("vault.saves") }) assertTrue(forbidden.none { it in id }, "id $id")
        assertTrue(b.mark().all { it.isDigit() }, "a count: ${b.mark()}")
        val kept = listOf(b.save(0), b.discard(0), b.show(0)).map { b.press(it) }
        b.relock()
        for (k in kept) k.tap.press(emptyMap())
        b.seen()
        b.nothingCalled("after a lock")
        b.noneShown("after a lock")
        b.crashes.none()
    }

    /** Attack: a direct call acting while a recovery kit's page or a device link's page stands in front of the vault. */
    @Test
    fun nothingActsUnderAnAccountPage() {
        val pages: List<Pair<String, (Bed) -> Unit>> = listOf("a kit" to { b -> b.kitInFront() }, "a device link" to { b -> b.deviceLinkInFront() })
        assertTrue(pages.size < 20, "the bed: a bounded walk")
        for ((name, open) in pages) {
            for (which in 0 until 3) {
                val b = Bed()
                val o = b.opening()
                open(b)
                when (which) {
                    0 -> b.actions.confirmPendingSave(ONE, o) {}
                    1 -> b.actions.discardPendingSave(ONE, o) {}
                    else -> b.actions.showPendingSavePassword(ONE, o)
                }
                b.seen()
                b.nothingCalled("$name, $which")
                assertEquals(0, b.m.pendingShownCount, "$name, $which: none held")
                b.crashes.none()
            }
            val b = Bed()
            b.api.listedTrash = listOf(IN_TRASH)
            b.actions.openTrash {}
            b.seen()
            val o = assertNotNull(b.m.trashOpeningOnShow(), "$name: the bed: the Trash's opening")
            open(b)
            b.actions.restoreFromTrash(IN_TRASH.itemId, o) {}
            b.seen()
            assertEquals(emptyList(), b.api.restores, "$name: no restore")
            b.crashes.none()
        }
        val b = Bed()
        b.api.listedTrash = listOf(IN_TRASH)
        b.actions.openTrash {}
        b.seen()
        b.actions.restoreFromTrash(IN_TRASH.itemId, assertNotNull(b.m.trashOpeningOnShow())) {}
        b.seen()
        assertEquals(listOf(IN_TRASH.itemId), b.api.restores, "the bed: a restore with nothing in front")
    }

    /** Attack: Show its password refused while the content is busy, or Save it and Don't save it let through then. */
    @Test
    fun showActsWhileBusyAndSavingWaits() {
        val b = Bed()
        b.api.stateBusy = true
        b.seen()
        assertTrue(b.press(b.show(0)).enabled, "show on while busy")
        assertFalse(b.press(b.save(0)).enabled, "save off while busy")
        assertFalse(b.press(b.discard(0)).enabled, "discard off while busy")
        b.tap(b.show(0))
        assertEquals(listOf(ONE), b.api.reads)
        val word = SHOWN_WORDS.getValue(ONE)
        assertEquals(listOf(b.row(0, "shown")), b.all().filter { r -> r is IphoneRow.Line && word in r.text.shown() }.map { it.id })
        val o = b.opening()
        b.actions.confirmPendingSave(ONE, o) {}
        b.actions.discardPendingSave(TWO_ID, o) {}
        b.seen()
        assertEquals(emptyList(), b.api.confirms, "no save while busy")
        assertEquals(emptyList(), b.api.discards, "no discard while busy")
        b.crashes.none()
    }

    /** Attack: a shown password standing under another login after the list changed. */
    @Test
    fun aShownPasswordStaysWithItsOwnLogin() {
        val wordOne = SHOWN_WORDS.getValue(ONE)
        val wordTwo = SHOWN_WORDS.getValue(TWO_ID)
        val a = Bed()
        a.tap(a.show(0))
        a.api.pending = TWO.drop(1)
        a.seen()
        for (n in 0 until 3) {
            assertTrue(a.all().none { r -> r is IphoneRow.Line && wordOne in r.text.shown() }, "build $n: the first login's word")
            assertTrue(a.show(0) in a.ids(), "build $n: the second login not shown")
        }
        a.crashes.none()

        val b = Bed()
        b.tap(b.show(1))
        b.api.pending = TWO.drop(1)
        b.seen()
        for (n in 0 until 3) {
            assertEquals(listOf(b.row(0, "shown")), b.all().filter { r -> r is IphoneRow.Line && wordTwo in r.text.shown() }.map { it.id }, "build $n")
            assertTrue(b.all().none { r -> r is IphoneRow.Line && wordOne in r.text.shown() }, "build $n: the first login's word")
        }
        b.api.pending = TWO
        b.seen()
        assertEquals(listOf(b.row(1, "shown")), b.all().filter { r -> r is IphoneRow.Line && wordTwo in r.text.shown() }.map { it.id }, "back at its place")
        assertTrue(b.show(0) in b.ids(), "the first login not shown")
        b.crashes.none()
    }
}
