package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountPrompt
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.OwnershipOfferRow
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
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

class IphoneSharingCopyTest {
    /**
     * The fake, whose snapshot can say busy and can carry the case's own shared vaults and prompts, whose content can be
     * handed as a new instance over the same vault, which counts every reach for its shared vaults and its contacts, and
     * whose copy of a vault's items and removal from this device record each ask, the copy answering at once or when a
     * case lets it, the removal throwing where a case says so.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var other = false
        var rows: List<SharedVaultRow>? = null
        var prompts: List<AccountPrompt>? = null
        var vaultsReached = 0
        var contactsReached = 0
        val asked = ArrayList<Pair<String, SharedVaultRow>>()
        val destinations = ArrayList<String?>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE
        var removeFault = false
        private var wrapped: Wrapped? = null

        inner class Wrapped(val inner: VaultContent) : VaultContent by inner

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun saveItemsElsewhere(vault: SharedVaultRow, toVaultId: String?): VaultActionResult {
                asked += SAVE to vault
                destinations += toVaultId
                return gate?.await() ?: answer
            }

            override fun removeFromThisDevice(vault: SharedVaultRow) {
                asked += REMOVE to vault
                if (removeFault) throw IllegalStateException("k9-fault")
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
                val a = s.account
                val account = if (a != null) withParts(a, rows ?: a.vaults, prompts ?: a.prompts) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                if (!other) return c
                val w = wrapped
                return if (w != null && w.inner === c) w else Wrapped(c).also { wrapped = it }
            }

        /** The next copy waits until the case answers it. */
        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }
    }

    private class Bed(scene: FakeScene = FakeScene.VAULTS) {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(scene))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id == id }, id)

        /** The question drawn for [vaultId]. */
        fun question(vaultId: String, list: IphoneRowList = drawn()): IphoneRow.Ask =
            assertIs<IphoneRow.Ask>(all(list).single { it.id == ask(vaultId) }, ask(vaultId))

        /** The page drawn from this bed's own snapshot. */
        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, screens.actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun yes(vaultId: String) {
            question(vaultId).yes.tap.press(emptyMap())
            seen()
        }

        fun no(vaultId: String) {
            question(vaultId).no.tap.press(emptyMap())
            seen()
        }

        /** The removal's question, open for [vaultId], answered yes once its hold is over. */
        fun removeYes(vaultId: String) {
            now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS
            screens.actions.confirmRemoveFromThisDevice(vaultId, Int.MAX_VALUE)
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

        /** [v] stand as the account's shared vaults, and the page on show is drawn from them. */
        fun stand(vararg v: SharedVaultRow) {
            api.rows = v.toList()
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

        /**
         * The presses drawn for [vaultId] (a question in a press's place among them): its rows stand together, the presses
         * last among them, and the next vault's name ([next]) directly after them.
         */
        fun presses(vaultId: String, next: String): List<String> {
            val ids = ids()
            val own = ids.filter { it.startsWith("vault.sharing.vault.$vaultId.") && !it.startsWith(ask(vaultId) + ".") }
            assertTrue(own.isNotEmpty(), "the bed: drawn: $ids")
            val presses = own.filter { isPress(it) }
            assertEquals(presses, own.takeLast(presses.size), "after the state lines: $own")
            val start = ids.indexOf(own.first())
            assertEquals(name(next), ids.drop(start).first { it.startsWith("vault.sharing.vault.") && !it.startsWith("vault.sharing.vault.$vaultId.") }, "before the next vault: $ids")
            return presses
        }
    }

    private companion object {
        const val BACK = "vault.sharing.back"
        const val SAVE = "copyItems"
        const val REMOVE = "removeFromDevice"
        const val ASK = "copyAsk"
        const val BECOME = "becomeOwner"
        const val CANCEL = "cancelOffer"
        val LAST_PARTS = setOf("restore", "delete", "leave", SAVE, REMOVE, ASK)
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val VAULT_C = "vault-c"
        const val DAY = 1_900_000_000_000L

        fun isPress(id: String) = id.contains(".$BECOME.") || id.contains(".$CANCEL.") || id.substringAfterLast('.') in LAST_PARTS
        fun name(vaultId: String) = "vault.sharing.vault.$vaultId.name"
        fun copy(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, SAVE)
        fun remove(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, REMOVE)
        fun ask(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, ASK)
        fun cancel(vaultId: String, ends: Long) = IphoneSharingRows.vaultRowId(vaultId, CANCEL) + "." + ends
        fun restore(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "restore")
        fun delete(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "delete")
        fun leave(vaultId: String) = IphoneSharingRows.vaultRowId(vaultId, "leave")

        fun offer(toMe: Boolean, ends: Long) = OwnershipOfferRow(PersonName.Contact("Bo"), toMe, ends)

        fun vault(
            vaultId: String,
            role: RoleInVault? = RoleInVault.WRITER,
            log: VaultLogState = VaultLogState.VERIFIED,
            heldUntilMs: Long = 0L,
            save: Boolean = true,
            remove: Boolean = false,
            offer: OwnershipOfferRow? = null,
            deleted: Boolean = false,
        ) = SharedVaultRow(
            vaultId = vaultId,
            name = "Team",
            role = role,
            log = log,
            owner = null,
            sharedBy = null,
            senderToConfirm = null,
            historyHint = false,
            ownerOutOfSpace = false,
            purgeAtMs = 0L,
            heldUntilMs = heldUntilMs,
            removedByOwner = false,
            offer = offer,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = save,
            canRemoveFromDevice = remove,
            deleted = deleted,
        )

        /** A vault whose copy Android asks about first: its history frozen. */
        fun warned(vaultId: String, remove: Boolean = false) = vault(vaultId, log = VaultLogState.FROZEN, remove = remove)

        fun incoming(vaultId: String, addSeq: Long) = AccountPrompt.IncomingVault(vaultId, "Ann", "Team", addSeq)

        /** [a] as it is, with [v] as its shared vaults and [p] as what waits for the person's answer. */
        fun withParts(a: AccountSnapshot, v: List<SharedVaultRow>, p: List<AccountPrompt>) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = p,
            vaults = v,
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

    /** Attack: a press drawn without the row's condition, a press missing, or drawn after the ends or away from its vault. */
    @Test
    fun eachPressIsDrawnOnlyUnderItsConditionBeforeTheEnds() {
        val b = Bed()
        b.open()
        val cases = listOf(
            vault(VAULT_A) to listOf(copy(VAULT_A), leave(VAULT_A)),
            vault(VAULT_A, save = false, remove = true) to listOf(remove(VAULT_A), leave(VAULT_A)),
            vault(VAULT_A, remove = true) to listOf(copy(VAULT_A), remove(VAULT_A), leave(VAULT_A)),
            vault(VAULT_A, save = false) to listOf(leave(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, remove = true) to listOf(copy(VAULT_A), remove(VAULT_A), delete(VAULT_A)),
            vault(VAULT_A, RoleInVault.OWNER, remove = true, offer = offer(false, DAY), deleted = true) to
                listOf(cancel(VAULT_A, DAY), restore(VAULT_A), copy(VAULT_A), remove(VAULT_A)),
            vault(VAULT_A, null, remove = true) to listOf(copy(VAULT_A), remove(VAULT_A)),
            vault(VAULT_A, RoleInVault.READER, VaultLogState.FROZEN, remove = true) to listOf(copy(VAULT_A), remove(VAULT_A), leave(VAULT_A)),
        )
        for ((row, expected) in cases) {
            b.stand(row, vault(VAULT_B, save = false))
            val label = "${row.role} log=${row.log} save=${row.canSaveElsewhere} remove=${row.canRemoveFromDevice} deleted=${row.deleted}"
            assertEquals(expected, b.presses(VAULT_A, VAULT_B), label)
            val nextPresses = b.ids().filter { it.startsWith("vault.sharing.vault.$VAULT_B.") && isPress(it) }
            assertEquals(listOf(leave(VAULT_B)), nextPresses, "the next vault keeps its own")
        }

        // The look, the label and the state of each press.
        b.stand(vault(VAULT_A, remove = true))
        val copyPress = b.press(copy(VAULT_A))
        assertEquals(IphonePlaceholder.VAULT_SAVE_ELSEWHERE, assertIs<IphoneText.Ph>(copyPress.label).placeholder)
        val removePress = b.press(remove(VAULT_A))
        assertEquals(IphoneText.of(CopyKey.REMOVE_FROM_THIS_DEVICE).shown(), removePress.label.shown())
        for (p in listOf(copyPress, removePress)) {
            assertEquals(IphonePressStyle.QUIET, p.style, p.id)
            assertTrue(p.enabled && !p.busy, "free: ${p.id}")
            assertEquals(emptyList(), p.sends, p.id)
        }
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }

    /** Attack: another row object, a destination, a copy asked where Android warns, a question for another vault. */
    @Test
    fun theCopyPressAsksOnceWithTheStandingRowOrOpensTheQuestionWhereAndroidWarns() {
        val b = Bed()
        b.open()
        val a = vault(VAULT_A)
        b.stand(a, vault(VAULT_B))
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.tap(copy(VAULT_A))
        assertEquals(listOf(SAVE), b.api.asked.map { it.first })
        assertSame(a, b.api.asked[0].second)
        assertEquals(listOf<String?>(null), b.api.destinations, "the personal vault")
        assertEquals(1, b.api.vaultsReached, "only the one ask")
        assertEquals(0, b.api.contactsReached, "never the contacts")

        // A new object for the same vault: the one that stands now is the one asked with.
        val kept = b.press(copy(VAULT_A)).tap
        val again = vault(VAULT_A)
        b.stand(again, vault(VAULT_B))
        kept.press(emptyMap())
        b.seen()
        assertEquals(2, b.api.asked.size)
        assertSame(again, b.api.asked[1].second)
        assertFalse(b.ids().any { it.startsWith(ask(VAULT_A)) || it.startsWith(ask(VAULT_B)) }, "no question where none is due")

        val dueCases = listOf(
            vault(VAULT_A, log = VaultLogState.FROZEN),
            vault(VAULT_A, log = VaultLogState.FAILED),
            vault(VAULT_A, log = VaultLogState.WITHHELD),
            vault(VAULT_A, heldUntilMs = DAY),
        )
        for (w in dueCases) {
            val c = Bed()
            c.open()
            c.stand(w, vault(VAULT_B))
            c.api.vaultsReached = 0
            c.tap(copy(VAULT_A))
            val label = "log=${w.log} held=${w.heldUntilMs}"
            assertEquals(emptyList(), c.api.asked, label)
            assertEquals(0, c.api.vaultsReached, label)
            val ids = c.ids()
            assertFalse(copy(VAULT_A) in ids, "the question in the press's place: $label")
            assertTrue(copy(VAULT_B) in ids && ask(VAULT_B) !in ids, "the other vault keeps its press: $label")
            assertEquals(listOf(ask(VAULT_A), leave(VAULT_A)), c.presses(VAULT_A, VAULT_B), label)
            val q = c.question(VAULT_A)
            assertEquals(IphoneText.of(CopyKey.CHECK_WHAT_YOU_COPY).shown(), q.question.shown(), label)
            assertEquals(IphonePlaceholder.VAULT_SAVE_ELSEWHERE, assertIs<IphoneText.Ph>(q.yes.label).placeholder, label)
            assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), q.no.label.shown(), label)
            assertTrue(q.yes.enabled && q.no.enabled, label)
            c.crashes.none()
        }
        b.crashes.none()
    }

    /** Attack: a yes asked twice or with an old row, a cancel that asks, a question that outlives its page or its row. */
    @Test
    fun theQuestionsYesAsksOnceItsCancelAsksNothingAndItClosesWhereThePageMoves() {
        val b = Bed()
        b.open()
        val w = warned(VAULT_A)
        b.stand(w, vault(VAULT_B))
        b.tap(copy(VAULT_A))
        b.no(VAULT_A)
        assertEquals(emptyList(), b.api.asked, "cancel asks nothing")
        assertTrue(copy(VAULT_A) in b.ids() && ask(VAULT_A) !in b.ids(), "the press is back")

        // The yes, tapped twice: one ask, with the row that stands, and the question closes.
        b.tap(copy(VAULT_A))
        val yes = b.question(VAULT_A).yes.tap
        yes.press(emptyMap())
        yes.press(emptyMap())
        b.seen()
        assertEquals(listOf(SAVE), b.api.asked.map { it.first })
        assertSame(w, b.api.asked[0].second)
        assertEquals(listOf<String?>(null), b.api.destinations)
        assertTrue(copy(VAULT_A) in b.ids() && ask(VAULT_A) !in b.ids(), "closed after the yes")
        yes.press(emptyMap())
        b.seen()
        var answered: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_A) { answered = it }
        assertNull(answered, "nothing asked: null")
        assertEquals(1, b.api.asked.size, "a kept yes of a closed question")

        // The way back, a lock and a new content close it.
        val closings = listOf<Pair<String, (Bed) -> Unit>>(
            "the way back" to { it.back(); it.open() },
            "a lock" to { it.lock(); it.unlock(); it.open() },
            "a new content" to { it.api.other = !it.api.other; it.seen(); it.open() },
        )
        for ((what, close) in closings) {
            b.tap(copy(VAULT_A))
            assertTrue(ask(VAULT_A) in b.ids(), "the bed: open before $what")
            val kept = b.question(VAULT_A).yes.tap
            close(b)
            b.stand(w, vault(VAULT_B))
            assertTrue(copy(VAULT_A) in b.ids() && ask(VAULT_A) !in b.ids(), "closed after $what")
            kept.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.asked.size, "a kept yes after $what")
        }

        // A page over it.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val item = e.fakeContent().state.items.single().itemId
        e.open()
        e.stand(w, vault(VAULT_B))
        e.tap(copy(VAULT_A))
        assertTrue(ask(VAULT_A) in e.ids(), "the bed: open")
        e.screens.actions.openItem(item)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        e.screens.actions.closeItem()
        e.seen()
        assertTrue(copy(VAULT_A) in e.ids() && ask(VAULT_A) !in e.ids(), "closed under another page")

        // The vault went, or its row no longer says the copy: a kept yes asks nothing, and the question stays closed.
        val gone = listOf(arrayOf(vault(VAULT_B)), arrayOf(vault(VAULT_A, log = VaultLogState.FROZEN, save = false), vault(VAULT_B)))
        for (now in gone) {
            b.stand(w, vault(VAULT_B))
            b.tap(copy(VAULT_A))
            val kept = b.question(VAULT_A).yes.tap
            b.stand(*now)
            kept.press(emptyMap())
            b.seen()
            b.screens.actions.confirmSaveItemsElsewhere(VAULT_A) {}
            b.stand(w, vault(VAULT_B))
            assertTrue(copy(VAULT_A) in b.ids() && ask(VAULT_A) !in b.ids(), "closed: ${now.size}")
            kept.press(emptyMap())
            b.seen()
            assertEquals(1, b.api.asked.size, "a kept yes: ${now.size}")
        }

        // A press kept from a drawing with no warning, pressed once the standing row needs it, opens the question.
        b.stand(vault(VAULT_A), vault(VAULT_B))
        val keptPress = b.press(copy(VAULT_A)).tap
        b.stand(w, vault(VAULT_B))
        keptPress.press(emptyMap())
        b.seen()
        assertEquals(1, b.api.asked.size, "asks nothing")
        assertTrue(ask(VAULT_A) in b.ids(), "the question stands")
        for (bed in listOf(b, e)) bed.crashes.none()
    }

    /** Attack: another row object, a removal from a row that no longer offers it or of another vault, a fault thrown out. */
    @Test
    fun removeFromThisDeviceCallsOnceWithTheStandingRowAndAFaultIsContained() {
        val b = Bed()
        b.open()
        val r = vault(VAULT_A, save = false, remove = true)
        b.stand(r, vault(VAULT_B, save = false, remove = true))
        b.api.vaultsReached = 0
        b.api.contactsReached = 0
        b.tap(remove(VAULT_A))
        b.removeYes(VAULT_A)
        assertEquals(listOf(REMOVE), b.api.asked.map { it.first })
        assertSame(r, b.api.asked[0].second)
        assertEquals(1, b.api.vaultsReached)
        assertEquals(0, b.api.contactsReached)
        assertFalse(b.ids().any { it.contains(".$ASK") }, "no question")

        val kept = b.press(remove(VAULT_A)).tap
        b.stand(vault(VAULT_A, save = false, remove = false), vault(VAULT_B, save = false, remove = true))
        kept.press(emptyMap())
        b.seen()
        b.stand(vault(VAULT_B, save = false, remove = true))
        kept.press(emptyMap())
        b.seen()
        b.screens.actions.removeFromThisDevice(VAULT_A)
        assertEquals(1, b.api.asked.size, "no longer offered, or gone")
        val again = vault(VAULT_A, save = false, remove = true)
        b.stand(again, vault(VAULT_B, save = false, remove = true))
        kept.press(emptyMap())
        b.seen()
        b.removeYes(VAULT_A)
        assertEquals(2, b.api.asked.size)
        assertSame(again, b.api.asked[1].second)

        // A fault the engine throws is contained, the page still draws, and the next press calls again.
        b.api.removeFault = true
        b.tap(remove(VAULT_B))
        b.removeYes(VAULT_B)
        assertEquals(3, b.api.asked.size)
        assertTrue(remove(VAULT_A) in b.ids() && remove(VAULT_B) in b.ids(), "still drawn")
        b.api.removeFault = false
        b.tap(remove(VAULT_B))
        b.removeYes(VAULT_B)
        assertEquals(4, b.api.asked.size, "after a fault")
        assertEquals(VAULT_B, b.api.asked[3].second.vaultId)
        b.crashes.none()
    }

    /** Attack: a second ask while one is awaited by any road, a mark never let go, a press or a question acting on another vault. */
    @Test
    fun oneAskOfThePageAtATimeAndEachPressActsOnlyOnItsOwnVault() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), warned(VAULT_B, remove = true), vault(VAULT_C, RoleInVault.READER))
        b.tap(copy(VAULT_B))
        var gate = b.api.hold()
        b.tap(copy(VAULT_A))
        assertEquals(1, b.api.asked.size, "the bed: awaited")
        b.yes(VAULT_B)
        b.tap(remove(VAULT_B))
        b.tap(copy(VAULT_A))
        b.screens.actions.saveItemsElsewhere(VAULT_A) {}
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_B) {}
        b.screens.actions.removeFromThisDevice(VAULT_B)
        b.tap(leave(VAULT_C))
        assertEquals(1, b.api.asked.size, "one at a time")
        val drawn = b.drawn()
        assertFalse(b.press(copy(VAULT_A), drawn).enabled, "copy disabled while awaited")
        assertFalse(b.press(remove(VAULT_B), drawn).enabled, "remove disabled while awaited")
        assertFalse(b.question(VAULT_B, drawn).yes.enabled, "yes disabled while awaited")

        // An answer.
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        val free = b.drawn()
        assertTrue(b.press(copy(VAULT_A), free).enabled && b.press(remove(VAULT_B), free).enabled && b.question(VAULT_B, free).yes.enabled, "after an answer")
        gate = b.api.hold()
        b.yes(VAULT_B)
        assertEquals(2, b.api.asked.size, "the yes after an answer")
        assertEquals(VAULT_B, b.api.asked[1].second.vaultId)

        // A fault.
        gate.completeExceptionally(IllegalStateException("k9-fault"))
        b.seen()
        b.tap(remove(VAULT_B))
        b.removeYes(VAULT_B)
        assertEquals(3, b.api.asked.size, "after a fault")
        gate = b.api.hold()
        b.tap(copy(VAULT_A))
        assertEquals(4, b.api.asked.size, "after a fault")

        // A lock, while the copy is still awaited.
        b.lock()
        b.unlock()
        b.open()
        b.tap(remove(VAULT_B))
        b.removeYes(VAULT_B)
        assertEquals(5, b.api.asked.size, "after a lock")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A new content, while a copy is still awaited.
        gate = b.api.hold()
        b.tap(copy(VAULT_A))
        assertEquals(6, b.api.asked.size, "the bed: awaited")
        b.api.other = true
        b.seen()
        b.open()
        b.tap(copy(VAULT_A))
        assertEquals(7, b.api.asked.size, "after a new content")
        gate.complete(VaultActionResult.DONE)
        b.seen()

        // A press drawn for one vault never acts on another; a question open for one vault never copies another.
        val keptCopy = b.press(copy(VAULT_A)).tap
        val keptRemove = b.press(remove(VAULT_B)).tap
        b.tap(copy(VAULT_B))
        val keptYes = b.question(VAULT_B).yes.tap
        b.stand(vault(VAULT_C), warned(VAULT_C + "x", remove = true))
        keptCopy.press(emptyMap())
        keptRemove.press(emptyMap())
        keptYes.press(emptyMap())
        b.seen()
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_C + "x") {}
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_C) {}
        assertEquals(7, b.api.asked.size, "another vault")

        // A busy snapshot.
        val f = Bed()
        f.open()
        f.stand(vault(VAULT_A), warned(VAULT_B, remove = true))
        f.tap(copy(VAULT_B))
        f.api.busy = true
        f.seen()
        val busy = f.drawn()
        assertFalse(f.press(copy(VAULT_A), busy).enabled || f.press(remove(VAULT_B), busy).enabled || f.question(VAULT_B, busy).yes.enabled, "disabled while busy")
        f.screens.actions.saveItemsElsewhere(VAULT_A) {}
        f.screens.actions.confirmSaveItemsElsewhere(VAULT_B) {}
        f.screens.actions.removeFromThisDevice(VAULT_B)
        assertEquals(emptyList(), f.api.asked, "busy")
        for (bed in listOf(b, f)) bed.crashes.none()
    }

    /** Attack: an answer said in other words, a done answer said, a direct call where the page is not alone. */
    @Test
    fun theCopysAnswerIsSaidAsTheIphoneSaysItAndADirectCallAsksNothingElsewhere() {
        val b = Bed()
        b.open()
        b.stand(vault(VAULT_A), warned(VAULT_B))
        val results = listOf(
            VaultActionResult.NOT_ALLOWED,
            VaultActionResult.CHANGED_MEANWHILE,
            VaultActionResult.CLOCK_AHEAD,
            VaultActionResult.READ_ONLY,
        )
        for (r in results) {
            b.api.answer = r
            b.tap(copy(VAULT_A))
            b.saidAs(r)
            b.tap(copy(VAULT_B))
            b.yes(VAULT_B)
            b.saidAs(r)
        }
        assertEquals(results.size * 2, b.api.asked.size)
        b.api.answer = VaultActionResult.DONE
        b.tap(copy(VAULT_A))
        assertNull(b.m.saidOn(b.api.snapshot), "done says nothing")
        var given: VaultActionResult? = null
        b.screens.actions.saveItemsElsewhere(VAULT_A) { given = it }
        b.seen()
        assertEquals(VaultActionResult.DONE, given, "the caller gets the answer")

        // The list, before the page and after its way back.
        val c = Bed()
        c.stand(vault(VAULT_A, remove = true), warned(VAULT_B))
        fun direct(bed: Bed) {
            bed.screens.actions.saveItemsElsewhere(VAULT_A) {}
            bed.screens.actions.saveItemsElsewhere(VAULT_B) {}
            bed.screens.actions.confirmSaveItemsElsewhere(VAULT_B) {}
            bed.screens.actions.removeFromThisDevice(VAULT_A)
            bed.seen()
        }
        direct(c)
        c.open()
        c.back()
        direct(c)
        assertEquals(emptyList(), c.api.asked, "the list")
        assertNull(c.screens.actions.saveElsewhereAsked, "no question opened from the list")

        // The item's page over the Sharing page.
        val e = Bed()
        e.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        e.seen()
        val id = e.fakeContent().state.items.single().itemId
        e.open()
        e.stand(vault(VAULT_A, remove = true), warned(VAULT_B))
        e.screens.actions.openItem(id)
        e.seen()
        assertTrue(e.m.sharingOnShow(), "the bed: held under the item's page")
        assertFalse(copy(VAULT_A) in e.ids(), "the bed: the item's page on show: ${e.ids()}")
        e.api.vaultsReached = 0
        direct(e)
        assertEquals(emptyList(), e.api.asked, "the item's page")
        assertEquals(0, e.api.vaultsReached)
        assertEquals(0, e.api.contactsReached)
        for (bed in listOf(b, c, e)) bed.crashes.none()
    }

    /** Attack: a call with no fault row, a foreign or doubled id. */
    @Test
    fun theCallsHaveTheirRowsAndEveryIdIsTheVaultsAndStandsOnce() {
        val calls = listOf(
            "actions.saveItemsElsewhere",
            "actions.confirmSaveItemsElsewhere",
            "actions.cancelSaveItemsElsewhere",
            "actions.removeFromThisDevice",
            "actions.saveElsewhereAsked",
        )
        for (call in calls) assertEquals(1, faultRows.count { it.name == call }, call)
        val b = Bed()
        b.open()
        b.api.prompts = listOf(incoming(VAULT_A, 3), incoming(VAULT_B, 4))
        b.stand(
            vault(VAULT_A, RoleInVault.OWNER, remove = true, offer = offer(false, DAY)),
            warned(VAULT_B, remove = true),
            vault(VAULT_C, RoleInVault.OWNER, remove = true, offer = offer(false, DAY), deleted = true),
            vault("vault-d", RoleInVault.READER, remove = true, offer = offer(true, DAY)),
            vault("v.a", RoleInVault.OWNER, VaultLogState.FAILED, remove = true),
            vault("v/a", RoleInVault.OWNER, remove = true),
        )
        b.tap(copy(VAULT_B))
        assertEquals(VAULT_B, b.screens.actions.saveElsewhereAsked)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice: $ids")
        assertTrue(ids.all { it.startsWith("vault.") }, "$ids")
        assertTrue(ask(VAULT_B) in ids, "$ids")
        assertEquals(5, ids.count { it.endsWith(".$SAVE") }, "$ids")
        assertEquals(6, ids.count { it.endsWith(".$REMOVE") }, "$ids")
        b.tap(copy("v.a"))
        assertEquals("v.a", b.screens.actions.saveElsewhereAsked, "one question at a time")
        assertFalse(ask(VAULT_B) in b.ids(), "the earlier question closed")
        b.tap(copy("v/a"))
        assertEquals(1, b.api.asked.size)
        assertEquals("v/a", b.api.asked[0].second.vaultId)
        b.crashes.none()
    }

    /** Attack: a yes taken while another page covers the question, a cover and uncover with no snapshot between. */
    @Test
    fun aQuestionCoveredAndUncoveredWithNoSnapshotBetween() {
        val b = Bed()
        b.fakeContent().seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
        b.seen()
        val item = b.fakeContent().state.items.single().itemId
        b.open()
        b.stand(warned(VAULT_A), vault(VAULT_B))
        b.tap(copy(VAULT_A))
        assertTrue(ask(VAULT_A) in b.ids(), "open")
        b.screens.actions.openItem(item)
        var got: VaultActionResult? = VaultActionResult.DONE
        b.screens.actions.confirmSaveItemsElsewhere(VAULT_A) { got = it }
        assertNull(got)
        assertEquals(emptyList(), b.api.asked, "a covered yes")
        b.screens.actions.closeItem()
        assertNull(b.screens.actions.saveElsewhereAsked, "closed by the covered yes")
        b.tap(copy(VAULT_A))
        b.screens.actions.openItem(item)
        b.screens.actions.closeItem()
        assertEquals(VAULT_A, b.screens.actions.saveElsewhereAsked, "uncovered before any snapshot")
        assertEquals(emptyList(), b.api.asked)
        b.crashes.none()
    }
}
