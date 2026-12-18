package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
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

class IphoneSharingIncomingTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own prompts, whose content can be handed as a new
     * instance over the same vault, which counts every reach for its shared vaults and its contacts, and whose answers to
     * an offered vault and whose create record each ask and answer at once or when a case lets them.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var prompts: List<AccountPrompt>? = null
        var vaultsReached = 0
        var contactsReached = 0
        val asked = ArrayList<Pair<String, AccountPrompt.IncomingVault>>()
        val created = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                asked += ACCEPTED to prompt
                return gate?.await() ?: answer
            }

            override suspend fun declineIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                asked += DECLINED to prompt
                return gate?.await() ?: answer
            }

            override suspend fun createVault(name: String): VaultActionResult {
                created += name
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
                val p = prompts
                val a = s.account
                val account = if (a != null && p != null) withPrompts(a, p) else a
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next ask waits until the case answers it. */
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
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        /** The press drawn as [id], or, for an offer's row, as [id] with the prompt object's own number taken out ([plain]). */
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press =
            assertIs<IphoneRow.Press>(all(list).single { it.id == id || plain(it.id) == id }, id)

        /** The page drawn from this bed's own snapshot, which says busy as set. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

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

        /** [p] stand, and the page on show is drawn from them. */
        fun offer(vararg p: AccountPrompt) {
            api.prompts = p.toList()
            seen()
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
        const val SHARING = "vault.sharing"
        const val BACK = "vault.sharing.back"
        const val NAME = "vault.sharing.create.name"
        const val CREATE = "vault.sharing.create"
        const val INCOMING_TITLE = "vault.above.prompts.title"
        const val ACCEPTED = "accept"
        const val DECLINED = "decline"
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"

        fun row(vaultId: String, addSeq: Long, part: String) = "vault.sharing.incoming.$vaultId.$addSeq.$part"

        /** An offer row's id with the prompt object's own number, which stands after the asking, taken out. */
        fun plain(id: String): String {
            val parts = id.split('.')
            if (!id.startsWith("vault.sharing.incoming.") || parts.size != 7) return id
            return (parts.subList(0, 5) + parts[6]).joinToString(".")
        }
        fun line(vaultId: String, addSeq: Long) = row(vaultId, addSeq, "line")
        fun accept(vaultId: String, addSeq: Long) = row(vaultId, addSeq, "accept")
        fun decline(vaultId: String, addSeq: Long) = row(vaultId, addSeq, "decline")

        fun incoming(vaultId: String, addSeq: Long, from: String = "Ann", name: String = "Team") =
            AccountPrompt.IncomingVault(vaultId, from, name, addSeq)

        /** [a] as it is, with [p] as what waits for the person's answer. */
        fun withPrompts(a: AccountSnapshot, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = a.vaults,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = a.members,
            shareWarning = a.shareWarning,
            moving = a.moving,
            devices = a.devices,
            deviceLink = a.deviceLink,
            recovery = a.recovery,
            kit = a.kit,
            deletion = a.deletion,
            quickUnlock = a.quickUnlock,
            policy = a.policy,
            twoStep = a.twoStep,
            kitAfterMove = a.kitAfterMove,
            contentRevision = a.contentRevision,
            signedOutByServer = a.signedOutByServer,
            sessionNotConfirmed = a.sessionNotConfirmed,
            endLine = a.endLine,
            inviteNotUsed = a.inviteNotUsed,
            liveUpdates = a.liveUpdates,
            unfinishedMoves = a.unfinishedMoves,
            movesStoredOutside = a.movesStoredOutside,
            signInNotice = a.signInNotice,
            kitDueAtOpening = a.kitDueAtOpening,
            moveNotes = a.moveNotes,
            waitingNotices = a.waitingNotices,
            restoredStop = a.restoredStop,
        )
    }

    /** Attack: rows drawn with no offer or for another kind of prompt, a title twice, rows out of order or after the vaults. */
    @Test
    fun theOffersStandAtTheTopInTheSnapshotsOrderAndNothingElseIsDrawn() {
        val b = Bed()
        b.open()
        // The page's rows and the offers' rows, drawn in the section of prompts above the page; the section's title and its
        // other kinds are not the page's.
        fun page() = b.ids().filter { it.startsWith(SHARING) }.map { plain(it) }
        val before = page()
        assertTrue(before.none { it.startsWith("vault.sharing.incoming") }, "$before")
        b.offer(AccountPrompt.KeyChanged("user-k", "Kim"))
        assertEquals(before, page(), "another kind draws nothing")
        b.offer()
        assertEquals(before, page(), "none")
        assertTrue(before.any { it.startsWith("vault.sharing.vault.") }, "the bed: a vault is drawn: $before")

        val first = incoming(VAULT_B, 7)
        val second = incoming(VAULT_A, 3)
        b.offer(first, AccountPrompt.KeyChanged("user-k", "Kim"), second)
        val ids = page()
        val incomingIds = ids.filter { it.startsWith("vault.sharing.incoming") }
        assertEquals(
            listOf(
                line(VAULT_B, 7), accept(VAULT_B, 7), decline(VAULT_B, 7),
                line(VAULT_A, 3), accept(VAULT_A, 3), decline(VAULT_A, 3),
            ),
            incomingIds,
        )
        val start = ids.indexOf(incomingIds.first())
        assertEquals(incomingIds, ids.subList(start, start + incomingIds.size), "together: $ids")
        val all = b.ids()
        assertEquals(1, all.count { it == INCOMING_TITLE }, "one title: $all")
        assertTrue(all.indexOf(INCOMING_TITLE) < all.indexOfFirst { it.startsWith("vault.sharing.incoming") }, "the title first: $all")
        assertTrue(start + incomingIds.size <= ids.indexOf(IphoneSharingRows.VAULTS_TITLE), "before the vaults: $ids")
        val firstVault = ids.indexOfFirst { it.startsWith("vault.sharing.vault.") }
        assertTrue(start + incomingIds.size <= firstVault, "before the first vault: $ids")
        assertEquals(before, ids.filter { it !in incomingIds }, "the rest as it was")

        val title = assertIs<IphoneRow.Title>(b.all().single { it.id == INCOMING_TITLE })
        assertEquals(IphonePlaceholder.PROMPTS, assertIs<IphoneText.Ph>(title.text).placeholder)
        val a = b.press(accept(VAULT_A, 3))
        val d = b.press(decline(VAULT_A, 3))
        assertEquals(IphoneText.of(CopyKey.INCOMING_ACCEPT).shown(), a.label.shown())
        assertEquals(IphoneText.of(CopyKey.INCOMING_DECLINE).shown(), d.label.shown())
        assertEquals(IphonePressStyle.SECOND, a.style)
        assertEquals(IphonePressStyle.QUIET, d.style)
        assertTrue(a.enabled && d.enabled && !a.busy && !d.busy, "free")
        assertEquals(emptyList(), a.sends)
        b.crashes.none()
    }

    /** Attack: another prompt object, another function of the shared vaults or the contacts, or an answer asked twice. */
    @Test
    fun eachPressAsksItsOwnAnswerOnceWithThePromptThatStands() {
        val b = Bed()
        b.open()
        val first = incoming(VAULT_A, 3)
        val second = incoming(VAULT_B, 4)
        b.offer(first, second)
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.tap(accept(VAULT_B, 4))
        assertEquals(1, b.api.asked.size)
        assertEquals(ACCEPTED, b.api.asked[0].first)
        assertSame(second, b.api.asked[0].second)
        b.tap(decline(VAULT_A, 3))
        assertEquals(2, b.api.asked.size)
        assertEquals(DECLINED, b.api.asked[1].first)
        assertSame(first, b.api.asked[1].second)
        assertEquals(2, b.api.vaultsReached, "only the two answers")
        assertEquals(0, b.api.contactsReached, "never the contacts")
        assertEquals(emptyList(), b.api.created)
        b.crashes.none()
    }

    /** Attack: a kept press that answers a prompt that went, another vault's prompt, or the same vault's later asking. */
    @Test
    fun aKeptPressOfAPromptThatNoLongerStandsAsksNothing() {
        val b = Bed()
        b.open()
        b.offer(incoming(VAULT_A, 3))
        val keptAccept = b.press(accept(VAULT_A, 3)).tap
        val keptDecline = b.press(decline(VAULT_A, 3)).tap

        // Another vault's prompt stands in its place.
        b.offer(incoming(VAULT_B, 3))
        keptAccept.press(emptyMap())
        keptDecline.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "another vault")

        // The same vault asked anew.
        b.offer(incoming(VAULT_A, 4))
        keptAccept.press(emptyMap())
        keptDecline.press(emptyMap())
        b.seen()
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.acceptIncomingVault(incoming(VAULT_A, 3)) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(emptyList(), b.api.asked, "an earlier asking")

        // It went.
        val went = b.api.prompts.orEmpty().filterIsInstance<AccountPrompt.IncomingVault>().single()
        b.offer()
        keptAccept.press(emptyMap())
        keptDecline.press(emptyMap())
        b.seen()
        b.screens.actions.declineIncomingVault(went) {}
        assertEquals(emptyList(), b.api.asked, "gone")
        assertNull(b.m.said.value, "nothing said")

        // The prompt that stands is answered.
        val standing = incoming(VAULT_A, 4)
        b.offer(standing)
        keptAccept.press(emptyMap())
        b.seen()
        b.tap(accept(VAULT_A, 4))
        assertEquals(1, b.api.asked.size)
        assertSame(standing, b.api.asked.single().second)
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited by any road, a create beside an answer, a mark never let go. */
    @Test
    fun oneAskOfThePageAtATimeAndTheNextAsksAgainOnEveryRoad() {
        val b = Bed()
        b.open()
        val offerA = incoming(VAULT_A, 3)
        val offerB = incoming(VAULT_B, 4)
        b.offer(offerA, offerB)
        val kept = b.press(decline(VAULT_A, 3)).tap
        var gate = b.api.hold()
        b.tap(accept(VAULT_A, 3))
        b.tap(accept(VAULT_A, 3))
        b.tap(decline(VAULT_A, 3))
        b.tap(accept(VAULT_B, 4))
        b.tap(decline(VAULT_B, 4))
        kept.press(emptyMap())
        b.create("Team")
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.declineIncomingVault(offerB) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(1, b.api.asked.size, "one at a time")
        assertEquals(emptyList(), b.api.created, "no create meanwhile")
        val drawn = b.drawn()
        for (id in listOf(accept(VAULT_A, 3), decline(VAULT_A, 3), accept(VAULT_B, 4), decline(VAULT_B, 4), CREATE)) {
            assertFalse(b.press(id, drawn).enabled, "disabled while awaited: $id")
        }

        // An answer.
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        assertTrue(b.press(accept(VAULT_A, 3), b.drawn()).enabled, "after an answer")
        gate = b.api.hold()
        b.tap(decline(VAULT_B, 4))
        assertEquals(2, b.api.asked.size, "after an answer")

        // A fault.
        gate.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        assertTrue(b.press(accept(VAULT_A, 3), b.drawn()).enabled, "after a fault")
        gate = b.api.hold()
        b.tap(accept(VAULT_B, 4))
        assertEquals(3, b.api.asked.size, "after a fault")

        // A lock, while the ask is still awaited.
        b.lock()
        b.unlock()
        b.open()
        b.screens.actions.acceptIncomingVault(offerA) {}
        assertEquals(4, b.api.asked.size, "after a lock")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // The create awaited holds the answers back.
        val c = Bed()
        c.open()
        val offerC = incoming(VAULT_A, 3)
        c.offer(offerC)
        val gateC = c.api.hold()
        c.create("Team")
        assertEquals(listOf("Team"), c.api.created, "the bed: the create asked")
        assertFalse(c.press(accept(VAULT_A, 3), c.drawn()).enabled, "disabled while the create is awaited")
        c.tap(accept(VAULT_A, 3))
        c.tap(decline(VAULT_A, 3))
        c.screens.actions.acceptIncomingVault(offerC) {}
        assertEquals(emptyList(), c.api.asked, "nothing while the create is awaited")

        // A new content, while the create is still awaited.
        c.api.other = true
        c.seen()
        c.open()
        c.tap(accept(VAULT_A, 3))
        assertEquals(1, c.api.asked.size, "after a new content")
        gateC.complete(VaultActionResult.DONE)
        c.seen()

        // The model's close lets it go, and nothing is asked after it.
        val d = Bed()
        d.open()
        val offerD = incoming(VAULT_A, 3)
        d.offer(offerD)
        d.api.hold()
        d.tap(accept(VAULT_A, 3))
        assertTrue(d.m.sharingAsking(), "the bed: held")
        d.m.close()
        assertFalse(d.m.sharingAsking(), "the close lets it go")
        d.screens.actions.declineIncomingVault(offerD) {}
        assertEquals(1, d.api.asked.size)
        for (bed in listOf(b, c, d)) bed.crashes.none()
    }

    /** Attack: an answer said in other words or in another place, a done answer said, an offer refused on a page that draws it. */
    @Test
    fun eachAnswerIsSaidAsTheIphoneSaysItAndIsAnsweredOnEveryPageThatDrawsIt() {
        val b = Bed()
        b.open()
        val offer = incoming(VAULT_A, 3)
        b.offer(offer)
        val results = listOf(
            VaultActionResult.NOT_ALLOWED,
            VaultActionResult.CHANGED_MEANWHILE,
            VaultActionResult.CLOCK_AHEAD,
            VaultActionResult.READ_ONLY,
            VaultActionResult.ACCEPT_WAITS,
        )
        for (r in results) {
            for (id in listOf(accept(VAULT_A, 3), decline(VAULT_A, 3))) {
                b.api.answer = r
                b.tap(id)
                b.saidAs(r)
            }
        }
        assertEquals(results.size * 2, b.api.asked.size)
        val waits = assertIs<IphoneText.Ph>(IphoneText.forResult(VaultActionResult.ACCEPT_WAITS, 0))
        assertEquals(IphonePlaceholder.INCOMING_ACCEPT_WAITS, waits.placeholder)
        b.api.answer = VaultActionResult.DONE
        b.tap(accept(VAULT_A, 3))
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        var given: VaultActionResult? = null
        b.screens.actions.declineIncomingVault(offer) { given = it }
        b.seen()
        assertEquals(VaultActionResult.DONE, given, "the caller gets the answer")

        // The list, before the page and after its way back: the offers stand above it too, and are answered there.
        val c = Bed()
        val offerC = incoming(VAULT_A, 3)
        c.offer(offerC)
        c.screens.actions.acceptIncomingVault(offerC) {}
        assertEquals(1, c.api.asked.size, "the list")
        c.open()
        c.back()
        c.screens.actions.declineIncomingVault(offerC) {}
        assertEquals(2, c.api.asked.size, "the list after the way back")
        c.api.answer = VaultActionResult.NOT_ALLOWED
        c.tap(accept(VAULT_A, 3))
        c.saidAs(VaultActionResult.NOT_ALLOWED)

        // The item's page over the Sharing page draws them too, and they are answered there.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val id = e.fakeContent().state.items.single().itemId
        e.open()
        val offerE = incoming(VAULT_A, 3)
        e.offer(offerE)
        e.screens.actions.openItem(id)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        assertTrue(e.ids().none { it == SHARING || it == CREATE }, "the bed: the item's page on show: ${e.ids()}")
        assertEquals(1, e.ids().count { plain(it) == accept(VAULT_A, 3) }, "drawn once: ${e.ids()}")
        e.screens.actions.declineIncomingVault(offerE) {}
        assertEquals(1, e.api.asked.size, "the item's page")
        assertSame(offerE, e.api.asked.single().second)
        for (bed in listOf(b, c, e)) bed.crashes.none()
    }

    /** Attack: a person's label or a vault's name drawn raw, or carried into a row's id. */
    @Test
    fun theLineShowsTheLabelAndTheNameAsSafeLinesAndTheIdsCarryNeither() {
        val b = Bed()
        b.open()
        val turn = Char(0x202E).toString()
        val from = "Ann" + turn + "x\ny"
        val name = "Te" + turn + "am\r\nz"
        val oddId = "vault" + turn + "\nq"
        b.offer(incoming(oddId, 5, from, name))
        val lines = b.all().filterIsInstance<IphoneRow.Line>().filter { it.id.startsWith("vault.sharing.incoming") }
        val shown = lines.single().text.shown()
        val expected = IphoneText.of(CopyLine(CopyKey.INCOMING_VAULT, listOf(ItemText.label(from), ItemText.label(name)))).shown()
        assertEquals(expected, shown)
        assertFalse(turn in shown, "no turn of the reading direction")
        assertFalse('\n' in shown || '\r' in shown, "one line")
        val ids = b.ids().filter { it.startsWith("vault.sharing.incoming") }
        assertEquals(3, ids.size, "the line and the two presses; the title is the section's: $ids")
        for (i in ids) {
            assertFalse(turn in i || '\n' in i, i)
            assertFalse("Ann" in i || "Te" in i, i)
        }
        b.tap(ids.single { it.endsWith(".accept") })
        assertEquals(oddId, b.api.asked.single().second.vaultId)
        b.crashes.none()
    }

    /**
     * Attack: a press drawn under one line that answers the prompt the engine renewed for the same vault and asking with
     * another line (or with the same words, as a new object), or a new drawing that reuses an id of the earlier one.
     */
    @Test
    fun aRenewedPromptOfTheSameAskingIsAnsweredOnlyByItsOwnDrawing() {
        val b = Bed()
        b.open()
        fun offerIds() = b.ids().filter { it.startsWith("vault.sharing.incoming.") && it != INCOMING_TITLE }
        b.offer(incoming(VAULT_A, 3))
        val earlierIds = offerIds()
        assertEquals(3, earlierIds.size, "the bed: $earlierIds")
        val keptAccept = b.press(accept(VAULT_A, 3)).tap
        val keptDecline = b.press(decline(VAULT_A, 3)).tap

        val renewed = incoming(VAULT_A, 3, from = "Lee", name = "Plans")
        b.offer(renewed)
        keptAccept.press(emptyMap())
        keptDecline.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "the earlier line")
        val renewedIds = offerIds()
        assertEquals(3, renewedIds.size, "$renewedIds")
        assertTrue(renewedIds.none { it in earlierIds }, "new ids: $earlierIds $renewedIds")

        // The same words, as a new object: new ids again, and the earlier presses still ask nothing.
        val keptRenewed = b.press(accept(VAULT_A, 3)).tap
        val sameWords = incoming(VAULT_A, 3, from = "Lee", name = "Plans")
        b.offer(sameWords)
        keptRenewed.press(emptyMap())
        keptAccept.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "an object that no longer stands")
        val sameWordsIds = offerIds()
        assertTrue(sameWordsIds.none { it in earlierIds || it in renewedIds }, "no id twice: $sameWordsIds")

        // The new drawing's press asks once, with the object that stands.
        b.tap(accept(VAULT_A, 3))
        assertEquals(1, b.api.asked.size)
        assertSame(sameWords, b.api.asked.single().second)
        b.crashes.none()
    }

    /** Attack: a prompt that stays the same object whose ids move between drawings, or a number given twice. */
    @Test
    fun aPromptThatStaysTheSameObjectKeepsItsIdsAndANumberIsNeverGivenTwice() {
        val b = Bed()
        b.open()
        fun offerIds() = b.ids().filter { it.startsWith("vault.sharing.incoming.") && it != INCOMING_TITLE }
        val first = incoming(VAULT_A, 3)
        val second = incoming(VAULT_B, 4)
        b.offer(first, second)
        val ids = offerIds()
        val kept = b.press(decline(VAULT_A, 3)).tap
        for (round in 0 until 3) {
            b.seen()
            assertEquals(ids, offerIds(), "drawing $round")
        }
        b.offer(first, second)
        assertEquals(ids, offerIds(), "the same objects in a new list")
        b.offer(second, first)
        assertEquals(ids.toSet(), offerIds().toSet(), "another order")

        // The kept press answers the very object it was drawn from, which stands.
        kept.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.asked.size)
        assertSame(first, b.api.asked.single().second)

        // An object that went and came back is numbered anew.
        b.offer(second)
        assertEquals(ids.filter { plain(it).startsWith("vault.sharing.incoming.$VAULT_B.") }, offerIds(), "the one that stays")
        b.offer(second, first)
        val back = offerIds().filter { plain(it).startsWith("vault.sharing.incoming.$VAULT_A.") }
        assertEquals(3, back.size, "$back")
        assertTrue(back.none { it in ids }, "a number never given twice: $ids $back")
        b.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id. */
    @Test
    fun theCallsHaveTheirRowsAndEveryIdIsTheVaultsAndStandsOnce() {
        assertEquals(1, faultRows.count { it.name == "actions.acceptIncomingVault" })
        assertEquals(1, faultRows.count { it.name == "actions.declineIncomingVault" })
        assertEquals(1, faultRows.count { it.name == "actions.incomingNumber" })
        val b = Bed()
        b.open()
        b.offer(incoming(VAULT_A, 3), incoming(VAULT_B, 4), incoming(VAULT_A, 9))
        val ids = b.ids()
        assertTrue(ids.any { it.startsWith("vault.sharing.vault.") }, "the bed: the vaults are drawn: $ids")
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
        assertEquals(9, ids.count { it.startsWith("vault.sharing.incoming") }, "$ids")
        assertEquals(1, ids.count { it == INCOMING_TITLE }, "$ids")
        b.crashes.none()
    }

    /** The fake of [aRenewalWithTheSameWordsGetsNewIdsAndAnOldObjectThatComesBackIsAskedOnlyAsItself], recording each answer to a prompt. */
    private class RenewalApi(val fake: FakeAppApi) : AppApi by fake {
        var prompts: List<AccountPrompt>? = null
        val asked = ArrayList<Pair<String, Any>>()

        inner class Vaults(val inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun acceptIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                asked += "accept" to prompt
                return VaultActionResult.DONE
            }

            override suspend fun declineIncoming(prompt: AccountPrompt.IncomingVault): VaultActionResult {
                asked += "decline" to prompt
                return VaultActionResult.DONE
            }
        }

        override val vaults: SharedVaultsApi get() = Vaults(fake.vaults)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account ?: return s
                val p = prompts ?: return s
                return AppSnapshot(s.phase, s.entry, s.locked, withPrompts(a, p), s.instance, s.oldData, s.busy)
            }
    }

    private class RenewalBed {
        val crashes = Crashes()
        val api = RenewalApi(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(drawn().rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun offerIds() = ids().filter { it.startsWith("vault.sharing.incoming.") && it != "vault.sharing.incoming.title" }
        fun idEnding(prefix: String, end: String) = ids().single { it.startsWith(prefix) && it.endsWith(end) }
    }

    /** Attack: a renewal that keeps an earlier drawing's ids, an old object answered by a kept tap or a direct call. */
    @Test
    fun aRenewalWithTheSameWordsGetsNewIdsAndAnOldObjectThatComesBackIsAskedOnlyAsItself() {
        val b = RenewalBed()
        b.screens.actions.openSharing()
        b.seen()
        val p1 = incoming("v-a", 3)
        b.api.prompts = listOf(p1)
        b.seen()
        val ids1 = b.offerIds()
        val kept1 = b.press(b.idEnding("vault.sharing.incoming.v-a.3.", ".accept")).tap
        val p2 = incoming("v-a", 3)
        b.api.prompts = listOf(p2)
        b.seen()
        val ids2 = b.offerIds()
        assertTrue(ids2.none { it in ids1 }, "$ids1 $ids2")
        kept1.press(emptyMap())
        b.seen()
        var got: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.acceptIncomingVault(p1) { got = it }
        b.screens.actions.declineIncomingVault(p1) {}
        assertNull(got)
        assertEquals(emptyList(), b.api.asked, "old object")
        // The old object stands again: it gets a new number again, and only a press drawn for it now answers it.
        val kept2 = b.press(b.idEnding("vault.sharing.incoming.v-a.3.", ".decline")).tap
        b.api.prompts = listOf(p1)
        b.seen()
        val ids3 = b.offerIds()
        assertTrue(ids3.none { it in ids1 || it in ids2 }, "$ids1 $ids2 $ids3")
        kept1.press(emptyMap())
        kept2.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.api.asked, "kept taps of earlier drawings")
        b.tap(b.idEnding("vault.sharing.incoming.v-a.3.", ".accept"))
        assertEquals(1, b.api.asked.size)
        assertSame(p1, b.api.asked.single().second)
        b.crashes.none()
    }
}
