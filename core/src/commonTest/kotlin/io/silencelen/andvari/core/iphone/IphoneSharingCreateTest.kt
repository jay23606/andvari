package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingCreateTest {
    /**
     * The fake, whose snapshot and content can say busy, whose content can be handed as a new instance over the same
     * vault, which counts every reach for its shared vaults and its contacts, and whose create of a shared vault records
     * each name asked and answers at once or when a case lets it.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var stateBusy = false
        var vaultsReached = 0
        var contactsReached = 0
        val asked = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState get() = if (stateBusy) busyContentState(inner.state) else inner.state
        }

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun createVault(name: String): VaultActionResult {
                asked += name
                return gate?.await() ?: answer
            }
        }

        override val vaults: SharedVaultsApi
            get() {
                vaultsReached++
                return Vaults(fake.vaults)
            }

        override val contacts: ContactsApi
            get() {
                contactsReached++
                return fake.contacts
            }

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                return AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other && !stateBusy) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next create waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)
        fun input(list: IphoneRowList = screens.rows): IphoneRow.Input = assertIs<IphoneRow.Input>(all(list).single { it.id == NAME }, NAME)

        /** The list drawn from this bed's own snapshot, which says busy as set. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The create pressed on the page on show with [typed] in the name field. */
        fun create(typed: String) {
            press(CREATE).tap.press(mapOf(NAME to typed))
            seen()
        }

        fun back() {
            assertIs<IphoneRow.Back>(all().single { it.id == BACK }, BACK).tap.press(emptyMap())
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        fun lock() {
            screens.actions.lock()
            seen()
        }

        fun open() {
            screens.actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun fakeContent(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")

        /** The answer that was said on the screen on show, by what the model says for [r]. */
        fun saidAs(r: VaultActionResult) {
            val said = assertNotNull(m.saidOn(api.snapshot), "said on the screen on show: $r")
            assertEquals(r, said.result, "$r")
            val expected = assertNotNull(m.wordsFor(r), "$r has words")
            assertEquals(expected.own, said.words.own, "$r")
            assertEquals(expected.key, said.words.key, "$r")
            assertEquals(expected.line, said.words.line, "$r")
        }
    }

    private companion object {
        const val BACK = "vault.sharing.back"
        const val NAME = "vault.sharing.create.name"
        const val CREATE = "vault.sharing.create"
    }

    /** Attack: the field or the press out of place, in another look or with other words, or enabled while busy. */
    @Test
    fun theFieldAndThePressStandAfterTheVaultsAndBeforeTheLastLine() {
        val b = Bed()
        // The content is handed through the case's own instance from the start, so a busy content keeps the page.
        b.api.other = true
        b.seen()
        b.open()
        val ids = b.ids()
        assertEquals(1, ids.count { it == NAME }, "$ids")
        assertEquals(1, ids.count { it == CREATE }, "$ids")
        assertEquals(ids.indexOf(NAME) + 1, ids.indexOf(CREATE), "the press after the field: $ids")
        assertTrue(ids.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $ids")
        assertEquals(IphoneSharingRows.PEOPLE_OPEN, ids[ids.indexOf(CREATE) + 2], "$ids")
        assertEquals(IphoneSharingRows.LINKS, ids[ids.indexOf(CREATE) + 3], "$ids")
        assertEquals(IphoneSharingRows.DELETED_OPEN, ids[ids.indexOf(CREATE) + 1], "$ids")
        assertTrue(ids.indexOf(IphoneSharingRows.VAULTS_TITLE) < ids.indexOf(NAME), "$ids")
        val field = b.input()
        assertEquals(IphonePlaceholder.VAULT_NAME_FIELD, assertIs<IphoneText.Ph>(field.label).placeholder)
        assertEquals(IphoneInputKind.NAME, field.kind)
        val p = b.press(CREATE)
        assertEquals(IphonePlaceholder.VAULT_CREATE, assertIs<IphoneText.Ph>(p.label).placeholder)
        assertEquals(IphonePressStyle.SECOND, p.style)
        assertEquals(listOf(NAME), p.sends)
        assertTrue(p.enabled && !p.busy, "free")

        b.api.busy = true
        b.seen()
        assertFalse(b.press(CREATE, b.drawn()).enabled, "busy")
        b.api.busy = false
        b.api.stateBusy = true
        b.seen()
        assertFalse(b.press(CREATE, b.drawn()).enabled, "the content busy")
        b.api.stateBusy = false
        b.seen()
        assertTrue(b.press(CREATE, b.drawn()).enabled, "free again")

        val gate = b.api.hold()
        b.create("Team")
        val held = b.press(CREATE, b.drawn())
        assertFalse(held.enabled, "while it is asked")
        assertTrue(held.busy, "drawn busy")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertTrue(b.press(CREATE, b.drawn()).enabled, "after the answer")
        b.crashes.none()
    }

    /** Attack: a name sent as typed and not trimmed, sent twice, or a blank name asking the engine. */
    @Test
    fun aNameIsAskedOnceTrimmedAndABlankNameAsksNothing() {
        val b = Bed()
        b.open()
        b.api.vaultsReached = 0
        b.create("  Team \t")
        assertEquals(listOf("Team"), b.api.asked)
        b.create("")
        b.create("   ")
        b.screens.actions.createSharedVault("") {}
        b.screens.actions.createSharedVault(" \t ") {}
        assertEquals(listOf("Team"), b.api.asked, "blank asks nothing")
        assertEquals(1, b.api.vaultsReached)
        assertNull(b.m.said.value, "a blank name says nothing")
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited, by the press, a kept tap or a direct call; a mark that is never let go. */
    @Test
    fun oneAskAtATimeAndTheNextAsksAgainOnEveryRoad() {
        val b = Bed()
        b.open()
        val kept = b.press(CREATE).tap
        var gate = b.api.hold()
        b.create("One")
        b.create("Two")
        kept.press(mapOf(NAME to "Three"))
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.createSharedVault("Four") { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(listOf("One"), b.api.asked, "one at a time")

        // An answer.
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        gate = b.api.hold()
        b.create("Five")
        assertEquals(listOf("One", "Five"), b.api.asked, "after an answer")

        // A fault.
        gate.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        assertTrue(b.press(CREATE, b.drawn()).enabled, "after a fault")
        gate = b.api.hold()
        b.create("Six")
        assertEquals(listOf("One", "Five", "Six"), b.api.asked, "after a fault")

        // A lock, while the ask is still awaited.
        b.lock()
        b.unlock()
        b.open()
        b.screens.actions.createSharedVault("Seven") {}
        assertEquals(listOf("One", "Five", "Six", "Seven"), b.api.asked, "after a lock")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A new content, while the ask is still awaited.
        val c = Bed()
        c.open()
        val gateC = c.api.hold()
        c.create("One")
        c.api.other = true
        c.seen()
        c.open()
        c.screens.actions.createSharedVault("Two") {}
        assertEquals(listOf("One", "Two"), c.api.asked, "after a new content")
        gateC.complete(VaultActionResult.DONE)

        // The model's close lets it go, and nothing is asked after it.
        val d = Bed()
        d.open()
        d.api.hold()
        d.create("One")
        assertTrue(d.m.sharingCreating(), "the bed: held")
        d.m.close()
        assertFalse(d.m.sharingCreating(), "the close lets it go")
        d.screens.actions.createSharedVault("Two") {}
        assertEquals(listOf("One"), d.api.asked)
        for (bed in listOf(b, c, d)) bed.crashes.none()
    }

    /** Attack: a done answer that keeps the name, another answer that empties it, or an answer said in other words. */
    @Test
    fun doneEmptiesTheFieldAndEveryOtherAnswerKeepsItAndIsSaidAsTheIphoneSaysIt() {
        val b = Bed()
        b.open()
        val start = b.input().reset
        val others = listOf(
            VaultActionResult.NOT_ALLOWED,
            VaultActionResult.CHANGED_MEANWHILE,
            VaultActionResult.CLOCK_AHEAD,
            VaultActionResult.SENT_PENDING,
            VaultActionResult.READ_ONLY,
        )
        for (r in others) {
            b.api.answer = r
            b.create("Team")
            assertEquals(start, b.input().reset, "kept after $r")
            b.saidAs(r)
        }
        val gate = b.api.hold()
        b.create("Team")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        assertEquals(start + 1, b.input().reset, "emptied after done")
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        b.api.gate = null
        b.api.answer = VaultActionResult.DONE
        val gateFault = b.api.hold()
        b.create("Team")
        gateFault.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        assertEquals(start + 1, b.input().reset, "a fault keeps the name")
        assertEquals(others.size + 2, b.api.asked.size)
        b.crashes.none()
    }

    /** Attack: a late answer that is said, or that empties the field of the next opening. */
    @Test
    fun aLateAnswerSaysNothingAndEmptiesNothing() {
        // The way back.
        for (r in listOf(VaultActionResult.DONE, VaultActionResult.NOT_ALLOWED)) {
            val b = Bed()
            b.open()
            val start = b.input().reset
            val gate = b.api.hold()
            b.create("Team")
            b.back()
            b.open()
            gate.complete(r)
            b.seen()
            assertNull(b.m.said.value, "after the way back: $r")
            assertEquals(start, b.input().reset, "after the way back: $r")
            assertTrue(b.press(CREATE, b.drawn()).enabled, "free after the answer: $r")
            b.crashes.none()
        }
        // A lock.
        for (r in listOf(VaultActionResult.DONE, VaultActionResult.NOT_ALLOWED)) {
            val b = Bed()
            b.open()
            val gate = b.api.hold()
            b.create("Team")
            b.lock()
            b.unlock()
            b.open()
            val start = b.input().reset
            gate.complete(r)
            b.seen()
            // A done answer says nothing; any other is said as the lock that overtook it, never as the answer itself.
            val said = b.m.said.value
            if (r.done) {
                assertNull(said, "after a lock: $r")
            } else {
                assertEquals(ModelLine.LOCK_OVERTOOK, said?.words?.own, "after a lock: $r")
                assertNull(said?.result, "after a lock: $r")
            }
            assertEquals(start, b.input().reset, "after a lock: $r")
            b.api.gate = null
            b.create("Two")
            assertEquals(listOf("Team", "Two"), b.api.asked, "the next press asks after a lock: $r")
            b.crashes.none()
        }
        // A new content.
        for (r in listOf(VaultActionResult.DONE, VaultActionResult.NOT_ALLOWED)) {
            val b = Bed()
            b.open()
            val gate = b.api.hold()
            b.create("Team")
            b.api.other = true
            b.seen()
            b.open()
            val start = b.input().reset
            val before = b.m.said.value
            gate.complete(r)
            b.seen()
            assertSame(before, b.m.said.value, "after a new content: $r")
            assertEquals(start, b.input().reset, "after a new content: $r")
            b.crashes.none()
        }
    }

    /** Attack: a direct call made from the list, or while the item's page stands over the Sharing page. */
    @Test
    fun aDirectCallAsksNothingWhereThePageDoesNotStandAlone() {
        val b = Bed()
        b.screens.actions.createSharedVault("Team") {}
        b.open()
        b.back()
        b.screens.actions.createSharedVault("Team") {}
        assertEquals(emptyList(), b.api.asked, "the list")

        val c = Bed()
        c.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        c.seen()
        val id = c.fakeContent().state.items.single().itemId
        c.open()
        c.screens.actions.openItem(id)
        c.seen()
        assertTrue(c.m.sharingOnShow(), "the bed: held under the item's page")
        assertFalse(CREATE in c.ids(), "the bed: the item's page on show: ${c.ids()}")
        c.screens.actions.createSharedVault("Team") {}
        assertEquals(emptyList(), c.api.asked, "the item's page")
        assertEquals(0, c.api.vaultsReached)
        for (bed in listOf(b, c)) bed.crashes.none()
    }

    /** Attack: a call with no fault row, a doubled or foreign id, another reach of the vaults or the contacts, a name altered. */
    @Test
    fun theCallHasItsRowTheIdsAreTheVaultsAndTheNameReachesTheEngineAsTyped() {
        assertEquals(1, faultRows.count { it.name == "actions.createSharedVault" })
        val b = Bed()
        b.open()
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        assertTrue(NAME.startsWith("vault.") && CREATE.startsWith("vault."))
        assertEquals(NAME, IphoneSharingRows.CREATE_NAME)
        assertEquals(CREATE, IphoneSharingRows.CREATE)
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        val typed = "  Team" + Char(0x202E) + "x "
        b.create(typed)
        assertEquals(listOf(typed.trim()), b.api.asked, "as typed and trimmed")
        assertEquals(1, b.api.vaultsReached, "only the create")
        assertEquals(0, b.api.contactsReached, "never the contacts")
        b.crashes.none()
    }
}
