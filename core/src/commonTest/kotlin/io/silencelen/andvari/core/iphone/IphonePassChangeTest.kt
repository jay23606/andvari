package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeletionScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.PasswordChangeResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.TwoStepResult
import io.silencelen.andvari.core.app.TwoStepScreen
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Settings' card Change master password: where it stands, what its press asks, what it says, draws and lets go. */
class IphonePassChangeTest {
    /** The engine's account settings, counting the change and every other call a card could make, able to hold or fail it. */
    private class Counted(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var changes = 0
        var others = 0
        var current: String? = null
        var replacement: String? = null
        var answer: PasswordChangeResult = PasswordChangeResult.WRONG_PASSWORD
        var gate: CompletableDeferred<PasswordChangeResult>? = null
        var fault = false

        override suspend fun changeMasterPassword(current: String, replacement: String): PasswordChangeResult {
            changes++
            this.current = current
            this.replacement = replacement
            if (fault) throw IllegalStateException("fault-p")
            gate?.let { return it.await() }
            return answer
        }

        override suspend fun openTwoStep(): PlainResult {
            others++
            return inner.openTwoStep()
        }

        override fun closeTwoStep() {
            others++
            inner.closeTwoStep()
        }

        override suspend fun startTwoStep(screen: TwoStepScreen, password: String): TwoStepResult {
            others++
            return inner.startTwoStep(screen, password)
        }

        override suspend fun openDeletion(): PlainResult {
            others++
            return inner.openDeletion()
        }

        /** Where set, the account's deletion waits on it, so that a case can hold the deletion under way. */
        var deletionGate: CompletableDeferred<DeletionResult>? = null

        override suspend fun deleteAccount(screen: DeletionScreen, typedEmail: String, password: String, code: String?): DeletionResult {
            others++
            deletionGate?.let { return it.await() }
            return inner.deleteAccount(screen, typedEmail, password, code)
        }
    }

    /** The fake, whose snapshot can say busy and whose content can be handed as a new instance. */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        val counted = Counted(fake.settings)
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = inner.state
        }

        override val settings: AccountSettingsApi get() = counted

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return if (busy) AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true) else s
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val asks: Counted get() = api.counted

        /** Every drawing of the page this bed read, so that a case can look for a typed text in each. */
        val drawings = ArrayList<List<IphoneRow>>()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> =
            ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }.also { drawings += it }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun card(): List<String> = ids().filter { it.startsWith(ROOT) }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(id: String): IphoneRow.Input = assertIs<IphoneRow.Input>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun open() {
            press(SETTINGS).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: the page")
        }

        fun openCard() {
            if (!m.settingsOnShow()) open()
            if (OPEN in card()) tap(OPEN)
            assertTrue(GO in card(), "the bed: the card is open: ${card()}")
        }

        fun typed(current: String = FakeScenes.PASSWORD, first: String = NEW_WORD, again: String = first): Map<String, String> =
            mapOf(CURRENT to current, NEW to first, AGAIN to again)

        fun go(typed: Map<String, String> = typed()) {
            press(GO).tap.press(typed)
            seen()
        }

        fun direct(current: String = FakeScenes.PASSWORD, first: String = NEW_WORD) {
            screens.actions.changeMasterPassword(current, first) {}
            seen()
        }

        fun backRow(): IphoneRow.Back = assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK)

        fun back() {
            backRow().tap.press(emptyMap())
            seen()
        }

        /** The account's deletion asked from Settings' card Delete account, held under way by [gate]. */
        fun deletionUnderWay(gate: CompletableDeferred<DeletionResult>) {
            if (!m.settingsOnShow()) open()
            val session = assertNotNull(api.fake.session, "the bed: a session")
            // The scene's shared vaults stand in the way; marked as going, they no longer do.
            for (v in session.account.vaults) v.purgeAtMs = 1L
            session.account.isOperator = false
            api.fake.publish()
            seen()
            tap(DELETION_OPEN)
            val screen = assertNotNull(api.snapshot.account?.deletion, "the bed: the deletion screen")
            assertTrue(assertNotNull(screen.plan, "the bed: the plan").canProceed, "the bed: no blocker")
            asks.deletionGate = gate
            screens.actions.deleteAccount(screen.email, DELETION_WORD, null) {}
            seen()
            assertTrue(m.deletionUnderWay, "the bed: the deletion under way")
        }

        /** The server stopped ([stopped]) or back, with Settings drawn after it. */
        fun server(stopped: Boolean) {
            api.fake.signedOutByServer = stopped
            api.fake.publish()
            seen()
            if (!m.settingsOnShow()) open()
            assertTrue(BACK in ids(), "the bed: Settings drawn")
            assertEquals(stopped, assertNotNull(api.snapshot.account).serverStopped, "the bed: the server")
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
        }

        /** The engine's contacts screen brought up over Settings, which stays the model's own page. */
        fun over() {
            m.run({ contacts.openContacts() })
            seen()
            assertNotNull(api.snapshot.account?.contacts, "the bed: contacts over Settings")
            assertTrue(m.settingsOnShow(), "the bed: the model's own page is still Settings")
        }

        fun gone() {
            api.contacts.closeContacts()
            seen()
            assertNull(api.snapshot.account?.contacts, "the bed: contacts gone")
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        fun resets(): List<Int> = listOf(input(CURRENT).reset, input(NEW).reset, input(AGAIN).reset)

        /** No drawing this bed read, and nothing the model says now, holds [typed] in an id or a text. */
        fun nothingHolds(vararg typed: String) {
            assertTrue(drawings.size < 100_000, "bounded")
            for (rows in drawings) for (r in rows) {
                val shown = textOf(r)?.shown()
                for (t in typed) {
                    assertFalse(t in r.id, "${r.id} holds a typed text")
                    if (shown != null) assertFalse(t in shown, "${r.id} draws a typed text")
                }
            }
            val said = m.saidOn(api.snapshot)?.let { IphoneSentences.said(it)?.shown() }
            for (t in typed) assertFalse(said != null && t in said, "the said line holds a typed text")
        }

        fun noOtherAsked() {
            assertEquals(0, asks.others, "nothing of another card")
        }
    }

    private companion object {
        const val ROOT = "vault.settings.passChange."
        const val SETTINGS = "vault.settings"
        const val BACK = "vault.settings.back"
        const val DELETION_OPEN = "vault.settings.deletion.open"
        const val OPEN = "vault.settings.passChange.open"
        const val TITLE = "vault.settings.passChange.title"
        const val EFFECT = "vault.settings.passChange.effect"
        const val CURRENT = "vault.settings.passChange.current"
        const val NEW = "vault.settings.passChange.new"
        const val AGAIN = "vault.settings.passChange.again"
        const val SAID = "vault.settings.passChange.said"
        const val GO = "vault.settings.passChange.change"
        const val CLOSE = "vault.settings.passChange.close"
        const val CHANGED = "vault.settings.passChange.changed"
        const val THIS_PHONE = "vault.settings.passChange.thisPhone"
        const val NO_KIT = "vault.settings.passChange.noKit"
        const val NEW_WORD = "amber-orbit-quill-58"
        const val WRONG_WORD = "quartz-lantern-73"
        const val DELETION_WORD = "word-sample-c"
        val OPEN_FORM = listOf(TITLE, EFFECT, CURRENT, NEW, AGAIN, GO, CLOSE)
        val DONE_FORM = listOf(TITLE, CHANGED, THIS_PHONE, NO_KIT, CLOSE)

        fun textOf(r: IphoneRow): IphoneText? = when (r) {
            is IphoneRow.Line -> r.text
            is IphoneRow.Title -> r.text
            is IphoneRow.Press -> r.label
            is IphoneRow.Input -> r.label
            else -> null
        }
    }

    private fun ph(text: IphoneText, what: String): IphoneText.Ph = assertIs<IphoneText.Ph>(text, what)

    private fun entry(b: Bed, id: String): IphonePlaceholder = ph(assertNotNull(textOf(b.all().single { it.id == id }), id), id).placeholder

    /** Attack: the card in another place, offered on a stopped copy or server, more than a press while closed, or an ask at open or close. */
    @Test
    fun theCardStandsAfterTheDevicesCardOpensInOrderAndAsksNothing() {
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(listOf(OPEN), b.card(), "closed: the press alone")
        assertEquals(ids.indexOf(IphoneDevicesRows.OPEN) + 1, ids.indexOf(OPEN), "directly after the card Your devices: $ids")
        assertEquals(ids.indexOf(OPEN) + 1, ids.indexOf("vault.settings.recovery.open"), "directly before the recovery card: $ids")
        assertTrue(ids.indexOf(OPEN) < ids.indexOf(DELETION_OPEN), "before the deletion card: $ids")
        val closed = b.press(OPEN)
        assertEquals(IphonePressStyle.QUIET, closed.style)
        assertEquals(IphonePlaceholder.CHANGE_PASSWORD, ph(closed.label, "label").placeholder)
        assertTrue(closed.enabled)

        b.tap(OPEN)
        assertEquals(OPEN_FORM, b.card(), "open")
        assertEquals(IphonePlaceholder.CHANGE_PASSWORD, entry(b, TITLE))
        assertEquals(IphonePlaceholder.CHANGE_PASSWORD_EFFECT, entry(b, EFFECT))
        for (id in listOf(CURRENT, NEW, AGAIN)) {
            val field = b.input(id)
            assertFalse(field.echo, "$id hidden")
            assertNull(field.start, "$id starts empty")
        }
        assertEquals(IphoneInputKind.MASTER_PASSWORD, b.input(CURRENT).kind)
        assertEquals(IphoneInputKind.NEW_MASTER_PASSWORD, b.input(NEW).kind)
        assertEquals(IphoneInputKind.NEW_MASTER_PASSWORD, b.input(AGAIN).kind)
        assertTrue(b.input(NEW).strength, "the strength lines")
        assertFalse(b.input(CURRENT).strength)
        assertFalse(b.input(AGAIN).strength)
        val go = b.press(GO)
        assertEquals(IphonePressStyle.MAIN, go.style)
        assertEquals(listOf(CURRENT, NEW, AGAIN), go.sends)
        assertEquals(IphonePressStyle.QUIET, b.press(CLOSE).style)
        b.tap(CLOSE)
        assertEquals(listOf(OPEN), b.card(), "closed again")
        assertEquals(0, b.asks.changes, "open and close ask nothing")
        b.noOtherAsked()

        // A copy stopped at a jump of the server's counter.
        val c = Bed()
        c.fakeContent().stopAtJump()
        c.seen()
        assertTrue(assertNotNull(c.api.snapshot.account).restoredStop.isNotEmpty(), "the bed: stopped")
        c.open()
        assertEquals(emptyList(), c.card(), "not offered on a stopped copy")
        c.screens.actions.openPasswordChange()
        c.seen()
        assertEquals(emptyList(), c.card(), "a direct open draws nothing on a stopped copy")

        // The server stopped.
        val s = Bed()
        s.open()
        s.api.fake.signedOutByServer = true
        s.api.fake.publish()
        s.seen()
        assertTrue(assertNotNull(s.api.snapshot.account).serverStopped, "the bed: the server stopped")
        if (!s.m.settingsOnShow()) s.open()
        assertTrue(BACK in s.ids(), "the bed: Settings drawn")
        assertEquals(emptyList(), s.card(), "not offered while the server is stopped")
        for (x in listOf(b, c, s)) {
            assertEquals(0, x.asks.changes)
            x.crashes.none()
        }
    }

    /** Attack: an ask for an empty field or a repeat that differs, a trimmed text, or fields that forget a differing pair. */
    @Test
    fun theTapAsksNothingForEmptyOrDifferingFieldsAndOnceWithTheTextsAsTyped() {
        val b = Bed()
        b.openCard()
        val before = b.resets()
        b.go(b.typed(current = ""))
        b.go(b.typed(first = "", again = ""))
        b.go(b.typed(again = NEW_WORD.dropLast(1)))
        assertEquals(0, b.asks.changes, "nothing asked")
        assertEquals(ModelLine.PASSWORDS_DIFFER, b.m.saidOn(b.api.snapshot)?.words?.own, "one character: the model says so")
        b.m.clearSaid()
        b.go(b.typed(again = "$NEW_WORD "))
        assertEquals(0, b.asks.changes, "a space at the end differs")
        assertEquals(ModelLine.PASSWORDS_DIFFER, b.m.saidOn(b.api.snapshot)?.words?.own, "a space: the model says so")
        assertEquals(before, b.resets(), "every field keeps its text")

        val spaced = " $NEW_WORD "
        b.go(b.typed(current = " ${FakeScenes.PASSWORD}", first = spaced))
        assertEquals(1, b.asks.changes, "once")
        assertEquals(" ${FakeScenes.PASSWORD}", b.asks.current, "the current one as typed")
        assertEquals(spaced, b.asks.replacement, "the new one as typed, never trimmed")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, a mark kept after an end, or an ask where the card does not offer the press. */
    @Test
    fun theAskGoesOnceWhileAwaitedAndNeverWhereTheCardDoesNotOfferIt() {
        val b = Bed()
        b.openCard()
        val gate = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = gate
        val held = b.press(GO)
        held.tap.press(b.typed())
        b.seen()
        assertEquals(1, b.asks.changes)
        assertTrue(b.m.passwordChangeUnderWay, "awaited")
        b.press(GO).tap.press(b.typed())
        held.tap.press(b.typed())
        b.direct()
        b.press(CLOSE).tap.press(emptyMap())
        b.seen()
        b.screens.actions.closePasswordChange()
        b.seen()
        assertEquals(1, b.asks.changes, "nothing more while awaited")
        assertTrue(GO in b.card(), "Close does nothing while awaited")

        gate.complete(PasswordChangeResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.passwordChangeUnderWay, "an answer")
        b.asks.gate = null
        b.go()
        assertEquals(2, b.asks.changes, "again after an answer")

        b.asks.fault = true
        b.go()
        b.asks.fault = false
        assertEquals(3, b.asks.changes)
        assertFalse(b.m.passwordChangeUnderWay, "a fault")
        b.go()
        assertEquals(4, b.asks.changes, "again after a fault")

        val second = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = second
        b.go()
        assertEquals(5, b.asks.changes)
        b.lock()
        assertFalse(b.m.passwordChangeUnderWay, "a lock")
        b.unlock()
        b.openCard()
        b.asks.gate = null
        b.go()
        assertEquals(6, b.asks.changes, "again after a lock")
        second.complete(PasswordChangeResult.WRONG_PASSWORD)
        b.seen()

        // Where the card does not offer the press.
        val c = Bed()
        c.open()
        c.direct()
        assertEquals(0, c.asks.changes, "closed")
        c.openCard()
        c.api.busy = true
        c.seen()
        c.direct()
        c.api.busy = false
        c.seen()
        assertEquals(0, c.asks.changes, "busy")
        c.direct(current = "")
        c.direct(first = "")
        assertEquals(0, c.asks.changes, "an empty password")
        c.over()
        c.direct()
        assertEquals(0, c.asks.changes, "an engine screen over Settings")
        c.gone()
        c.screens.actions.openExport(ExportKind.CSV) {}
        c.seen()
        assertNotNull(c.fakeContent().state.exporting, "the bed: an export over the page")
        c.direct()
        assertEquals(0, c.asks.changes, "a page over Settings")
        c.screens.actions.closeExport()
        c.seen()
        c.openCard()
        c.back()
        assertFalse(c.m.settingsOnShow())
        c.direct()
        assertEquals(0, c.asks.changes, "Settings not drawn")
        c.openCard()
        c.asks.answer = PasswordChangeResult.DONE
        c.direct()
        assertEquals(1, c.asks.changes, "the bed: it asks where all holds")
        assertEquals(DONE_FORM, c.card(), "the bed: done")
        c.direct()
        assertEquals(1, c.asks.changes, "the done form")
        for (x in listOf(b, c)) {
            x.noOtherAsked()
            x.crashes.none()
        }
    }

    /** Attack: an answer said by the wrong entry, outside the card, or a done change that leaves a field or a press to change it again. */
    @Test
    fun eachAnswerIsSaidInTheCardAndADoneChangeDrawsTheDoneForm() {
        val b = Bed()
        b.openCard()
        val own = listOf(
            PasswordChangeResult.WRONG_PASSWORD to IphonePlaceholder.PASSWORD_CHANGE_WRONG,
            PasswordChangeResult.WEAK_PASSWORD to IphonePlaceholder.PASSWORD_CHANGE_WEAK,
            PasswordChangeResult.CHANGED_ELSEWHERE to IphonePlaceholder.PASSWORD_CHANGE_CHANGED_ELSEWHERE,
            PasswordChangeResult.UNREACHABLE to IphonePlaceholder.PASSWORD_CHANGE_NO_ANSWER,
            PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE to IphonePlaceholder.PASSWORD_CHANGED_PREVIOUS_OPENS_HERE,
        )
        for ((result, words) in own) {
            b.asks.answer = result
            b.go()
            assertEquals(result, b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE)?.result, "$result")
            val card = b.card()
            assertEquals(card.indexOf(GO), card.indexOf(SAID) + 1, "$result: said above the press: $card")
            assertEquals(card.indexOf(AGAIN) + 1, card.indexOf(SAID), "$result: said under the fields: $card")
            assertEquals(words, entry(b, SAID), "$result")
        }
        val ownWords = own.map { it.second }.toSet()
        for (result in listOf(PasswordChangeResult.STALE, PasswordChangeResult.RATE_LIMITED, PasswordChangeResult.FAILED, PasswordChangeResult.PROOF_REFUSED)) {
            b.asks.answer = result
            b.go()
            val said = assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE), "$result")
            assertEquals(result, said.result)
            val text = b.line(SAID).text
            assertEquals(assertNotNull(IphoneSentences.said(said)).shown(), text.shown(), "$result: the usual line")
            assertFalse(text is IphoneText.Ph && text.placeholder in ownWords, "$result: not a card's own line")
        }
        assertEquals(9, b.asks.changes)

        b.asks.answer = PasswordChangeResult.DONE
        b.go()
        assertEquals(10, b.asks.changes)
        assertEquals(DONE_FORM, b.card(), "the done form")
        assertEquals(IphonePlaceholder.CHANGE_PASSWORD, entry(b, TITLE))
        assertEquals(IphonePlaceholder.PASSWORD_CHANGED, entry(b, CHANGED))
        assertEquals(IphonePlaceholder.PASSWORD_CHANGED_THIS_PHONE, entry(b, THIS_PHONE))
        assertEquals(IphonePlaceholder.PASSWORD_CHANGED_NO_KIT, entry(b, NO_KIT))
        assertTrue(b.press(CLOSE).enabled)
        b.tap(CLOSE)
        assertEquals(listOf(OPEN), b.card(), "Close after done")
        b.tap(OPEN)
        assertEquals(OPEN_FORM, b.card(), "opened again: the open form")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a field that keeps its text after an end that lets it go, forgets one that keeps it, or a typed text in a drawing. */
    @Test
    fun theFieldsAreLetGoAsEachEndAsksAndNothingHoldsATypedText() {
        val b = Bed()
        b.openCard()
        val keeps = listOf(PasswordChangeResult.WRONG_PASSWORD, PasswordChangeResult.UNREACHABLE)
        val goes = listOf(PasswordChangeResult.WEAK_PASSWORD, PasswordChangeResult.CHANGED_PREVIOUS_OPENS_HERE)
        for (result in keeps) {
            val before = b.resets()
            b.asks.answer = result
            b.go(b.typed(current = WRONG_WORD))
            val after = b.resets()
            assertTrue(after[0] > before[0], "$result: the current one goes: $before $after")
            assertEquals(before.drop(1), after.drop(1), "$result: the new one and its repeat stay")
        }
        for (result in goes) {
            val before = b.resets()
            b.asks.answer = result
            b.go(b.typed(current = WRONG_WORD))
            val after = b.resets()
            assertTrue(after.indices.all { after[it] > before[it] }, "$result: all three go: $before $after")
        }
        var before = b.resets()
        b.asks.fault = true
        b.go(b.typed(current = WRONG_WORD))
        b.asks.fault = false
        var after = b.resets()
        assertTrue(after.indices.all { after[it] > before[it] }, "a fault: all three go: $before $after")

        val gate = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = gate
        b.go(b.typed(current = WRONG_WORD))
        before = b.resets()
        b.lock()
        gate.complete(PasswordChangeResult.WRONG_PASSWORD)
        b.seen()
        b.unlock()
        b.openCard()
        b.asks.gate = null
        after = b.resets()
        assertTrue(after.indices.all { after[it] != before[it] }, "a lock: all three new: $before $after")
        for (id in listOf(CURRENT, NEW, AGAIN)) assertNull(b.input(id).start, "a lock: $id starts empty")

        b.asks.answer = PasswordChangeResult.DONE
        b.go(b.typed(current = WRONG_WORD))
        assertEquals(DONE_FORM, b.card())
        b.tap(CLOSE)
        b.tap(OPEN)
        for (id in listOf(CURRENT, NEW, AGAIN)) assertNull(b.input(id).start, "done: $id starts empty")
        assertEquals(7, b.asks.changes)
        b.nothingHolds(WRONG_WORD, NEW_WORD, FakeScenes.PASSWORD)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a done form or an open card that outlives Close, the way back, a lock or a new content, or a press kept across a lock. */
    @Test
    fun leavingClosesTheCardAndForgetsTheDoneForm() {
        val roads = listOf<Pair<String, (Bed) -> Unit>>(
            "close" to { x -> x.tap(CLOSE) },
            "back" to { x -> x.back() },
            "lock" to { x ->
                x.lock()
                x.unlock()
            },
            "new content" to { x ->
                x.api.other = true
                x.seen()
            },
        )
        for ((road, leave) in roads) {
            for (done in listOf(false, true)) {
                val b = Bed()
                b.openCard()
                if (done) {
                    b.asks.answer = PasswordChangeResult.DONE
                    b.go()
                    assertEquals(DONE_FORM, b.card(), "$road: the bed: done")
                }
                leave(b)
                assertFalse(b.m.passwordChangeUnderWay, road)
                if (!b.m.settingsOnShow()) b.open()
                assertEquals(listOf(OPEN), b.card(), "$road, done $done: closed")
                b.tap(OPEN)
                assertEquals(OPEN_FORM, b.card(), "$road, done $done: the open form")
                for (id in listOf(CURRENT, NEW, AGAIN)) assertNull(b.input(id).start, "$road: $id empty")
                b.noOtherAsked()
                b.crashes.none()
            }
        }

        val k = Bed()
        k.openCard()
        val held = k.press(GO)
        k.lock()
        k.unlock()
        k.openCard()
        held.tap.press(k.typed())
        k.seen()
        assertEquals(0, k.asks.changes, "a press kept from before a lock")
        k.go()
        assertEquals(1, k.asks.changes, "the bed: the press drawn now asks")
        k.crashes.none()
    }

    /** Attack: an id outside the card, one that stands twice, a call with no row in the fault table, or Settings' other rows moved. */
    @Test
    fun everyIdIsTheCardsOnceAndEveryCallHasAFaultRow() {
        val b = Bed()
        b.open()
        val closedPage = b.ids()
        b.openCard()
        b.asks.answer = PasswordChangeResult.WRONG_PASSWORD
        b.go()
        val openIds = b.card()
        assertTrue(SAID in openIds, "$openIds")
        val page = b.ids()
        assertEquals(page.size, page.toSet().size, "distinct on the page: $page")
        assertEquals(closedPage.filter { !it.startsWith(ROOT) }, page.filter { !it.startsWith(ROOT) }, "the other rows unchanged")
        b.asks.answer = PasswordChangeResult.DONE
        b.go()
        val donePage = b.ids()
        assertEquals(donePage.size, donePage.toSet().size, "distinct in the done form: $donePage")
        val cards = openIds + b.card()
        for (id in cards) assertTrue(id.startsWith(ROOT), id)

        val table = faultRows.map { it.name }.toSet()
        for (call in listOf("actions.openPasswordChange", "actions.closePasswordChange", "actions.changeMasterPassword")) assertTrue(call in table, call)
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a way out of Settings while a change is awaited, so that its answer lands out of sight, or a hold kept after it. */
    @Test
    fun whileAChangeIsAwaitedTheWayBackIsHeldAndItsAnswerIsSaidInTheCard() {
        val ends = listOf<PasswordChangeResult?>(
            PasswordChangeResult.DONE,
            PasswordChangeResult.WRONG_PASSWORD,
            PasswordChangeResult.UNREACHABLE,
            null,
        )
        for (end in ends) {
            val road = end?.toString() ?: "a fault"
            val b = Bed()
            b.openCard()
            val kept = b.backRow()
            assertTrue(kept.enabled, "$road: the bed: the way back before the ask")
            val gate = CompletableDeferred<PasswordChangeResult>()
            b.asks.gate = gate
            b.go()
            assertEquals(1, b.asks.changes, road)
            assertTrue(b.m.passwordChangeUnderWay, "$road: awaited")
            assertFalse(b.backRow().enabled, "$road: the way back drawn off")
            kept.tap.press(emptyMap())
            b.seen()
            assertTrue(b.m.settingsOnShow(), "$road: a kept tap leaves nothing")
            b.backRow().tap.press(emptyMap())
            b.seen()
            assertTrue(b.m.settingsOnShow(), "$road: a tap on the held way back leaves nothing")
            b.m.closeSettings()
            b.seen()
            assertTrue(b.m.settingsOnShow(), "$road: the model's close of Settings does nothing")
            assertEquals(OPEN_FORM, b.card(), "$road: the card stays open")
            assertTrue(b.m.passwordChangeUnderWay, "$road: still awaited")

            if (end == null) gate.completeExceptionally(IllegalStateException("fault-q")) else gate.complete(end)
            b.seen()
            assertFalse(b.m.passwordChangeUnderWay, "$road: answered")
            assertTrue(b.backRow().enabled, "$road: the way back again")
            if (end == PasswordChangeResult.DONE) {
                assertEquals(DONE_FORM, b.card(), "$road: the done form")
            } else {
                assertNotNull(b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE), "$road: said in the card")
                assertTrue(SAID in b.card(), "$road: drawn in the card: ${b.card()}")
            }
            b.back()
            assertFalse(b.m.settingsOnShow(), "$road: the way back leaves")
            b.noOtherAsked()
            b.crashes.none()
        }
    }

    /** Attack: the way back held with no change awaited, or a deletion under way that no longer holds it. */
    @Test
    fun withNoChangeAwaitedTheWayBackLeavesAsBeforeAndADeletionStillHoldsIt() {
        val forms = listOf<Pair<String, (Bed) -> Unit>>(
            "closed" to { x -> x.open() },
            "open" to { x -> x.openCard() },
            "done" to { x ->
                x.openCard()
                x.asks.answer = PasswordChangeResult.DONE
                x.go()
                assertEquals(DONE_FORM, x.card(), "the bed: done")
            },
            "answered" to { x ->
                x.openCard()
                x.asks.answer = PasswordChangeResult.WRONG_PASSWORD
                x.go()
                assertTrue(SAID in x.card(), "the bed: answered")
            },
        )
        for ((form, reach) in forms) {
            val b = Bed()
            reach(b)
            assertFalse(b.m.passwordChangeUnderWay, form)
            assertTrue(b.backRow().enabled, "$form: the way back")
            b.back()
            assertFalse(b.m.settingsOnShow(), "$form: left")
            b.open()
            b.m.closeSettings()
            b.seen()
            assertFalse(b.m.settingsOnShow(), "$form: the model's close of Settings leaves")
            b.noOtherAsked()
            b.crashes.none()
        }

        val d = Bed()
        d.openCard()
        val gate = CompletableDeferred<DeletionResult>()
        d.deletionUnderWay(gate)
        assertFalse(d.m.passwordChangeUnderWay, "the bed: no change awaited")
        assertFalse(d.backRow().enabled, "a deletion under way holds the way back")
        d.back()
        d.m.closeSettings()
        d.seen()
        assertTrue(d.m.settingsOnShow(), "a deletion under way holds the page")
        gate.complete(DeletionResult.WRONG_PASSWORD)
        d.seen()
        assertFalse(d.m.deletionUnderWay, "the bed: answered")
        assertTrue(d.backRow().enabled, "the way back after the deletion's answer")
        d.back()
        assertFalse(d.m.settingsOnShow(), "left after the deletion's answer")
        assertEquals(0, d.asks.changes)
        d.crashes.none()
    }

    /** Attack: an open card or its done form kept across a time it is not offered, so that it comes back in that form. */
    @Test
    fun theCardIsLetGoWhereItIsNoLongerOffered() {
        for (done in listOf(false, true)) {
            val b = Bed()
            b.openCard()
            if (done) {
                b.asks.answer = PasswordChangeResult.DONE
                b.go()
                assertEquals(DONE_FORM, b.card(), "the bed: done")
            }
            b.server(true)
            assertEquals(emptyList(), b.card(), "done $done: not offered while the server is stopped")
            assertFalse(b.m.passwordChangeOpen, "done $done: let go")
            assertFalse(b.m.passwordChangeDone, "done $done: the done form let go")
            b.server(false)
            assertEquals(listOf(OPEN), b.card(), "done $done: closed when offered again")
            b.tap(OPEN)
            assertEquals(OPEN_FORM, b.card(), "done $done: the open form")
            b.noOtherAsked()
            b.crashes.none()
        }
    }

    /** Attack: a done answer that lands after a lock drawing the done form or saying anything in the card. */
    @Test
    fun aLateDoneAfterALockDrawsNoDoneFormAndSaysNothing() {
        val b = Bed()
        b.openCard()
        val gate = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = gate
        b.go()
        assertTrue(b.m.passwordChangeUnderWay, "the bed: awaited")
        b.lock()
        assertFalse(b.m.passwordChangeUnderWay, "a lock lets go")
        gate.complete(PasswordChangeResult.DONE)
        b.seen()
        assertNull(b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE), "nothing said while locked")
        b.unlock()
        b.open()
        assertEquals(listOf(OPEN), b.card(), "closed after the lock")
        assertNull(b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE), "nothing said after the lock")
        b.tap(OPEN)
        assertEquals(OPEN_FORM, b.card(), "the open form, not the done form")
        assertTrue(b.backRow().enabled, "the way back")
        b.noOtherAsked()
        b.crashes.none()
    }

    /** Attack: a done answer to an earlier ask taken as the answer to a newer one started after a lock. */
    @Test
    fun aLateDoneOfAnEarlierAskDrawsNoDoneFormForTheNewerAsk() {
        val b = Bed()
        b.openCard()
        val first = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = first
        b.go()
        b.lock()
        b.unlock()
        b.openCard()
        val second = CompletableDeferred<PasswordChangeResult>()
        b.asks.gate = second
        b.go()
        assertEquals(2, b.asks.changes, "the bed: two asks")
        first.complete(PasswordChangeResult.DONE)
        b.seen()
        assertEquals(OPEN_FORM, b.card(), "no done form from the earlier ask")
        assertNull(b.m.saidIn(b.api.snapshot, SaidSection.PASSWORD_CHANGE), "nothing said for the earlier ask")
        assertTrue(b.m.passwordChangeUnderWay, "the newer ask still awaited")
        assertFalse(b.backRow().enabled, "the page still held")
        second.complete(PasswordChangeResult.WRONG_PASSWORD)
        b.seen()
        assertFalse(b.m.passwordChangeUnderWay, "answered")
        assertEquals(IphonePlaceholder.PASSWORD_CHANGE_WRONG, entry(b, SAID), "the newer ask's answer")
        assertTrue(b.backRow().enabled, "the way back again")
        b.noOtherAsked()
        b.crashes.none()
    }
}
