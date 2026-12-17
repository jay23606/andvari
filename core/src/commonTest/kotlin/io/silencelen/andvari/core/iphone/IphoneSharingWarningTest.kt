package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class IphoneSharingWarningTest {
    /**
     * The fake, whose snapshot can say busy and carries the case's own shared vaults, members screen and warning before a
     * share, and whose shared vaults record every release and every drop of a warning (dropping the standing one as the
     * engine does), every removal of a member (held by a gate) and every other ask a press of the page could reach.
     */
    private class Api(val fake: FakeAppApi) : AppApi by fake {
        var busy = false
        var rows: List<SharedVaultRow>? = null
        var members: MembersScreen? = null
        var warning: UncomparedShareWarning? = null
        val confirmed = ArrayList<UncomparedShareWarning>()
        val cancelled = ArrayList<UncomparedShareWarning>()
        val removed = ArrayList<MemberRow>()
        val other = ArrayList<String>()
        var gate: CompletableDeferred<VaultActionResult>? = null
        var answer: VaultActionResult = VaultActionResult.DONE

        inner class Vaults(inner: SharedVaultsApi) : SharedVaultsApi by inner {
            override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning): VaultActionResult {
                confirmed += warning
                if (this@Api.warning === warning) this@Api.warning = null
                return gate?.await() ?: answer
            }

            override fun cancelUncomparedShare(warning: UncomparedShareWarning) {
                cancelled += warning
                if (this@Api.warning === warning) this@Api.warning = null
            }

            override suspend fun removeMember(member: MemberRow): VaultActionResult {
                removed += member
                return gate?.await() ?: VaultActionResult.DONE
            }

            override suspend fun offerOwnership(member: MemberRow): VaultActionResult {
                other += "offer"
                return VaultActionResult.DONE
            }

            override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
                other += "role"
                return VaultActionResult.DONE
            }

            override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
                other += "add"
                return VaultActionResult.DONE
            }

            override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
                other += "open"
                return VaultActionResult.DONE
            }

            override fun closeMembers() {
                other += "close"
                members = null
            }
        }

        inner class Contacts(val inner: ContactsApi) : ContactsApi by inner {
            override suspend fun openContacts(): PlainResult {
                other += "contacts"
                return inner.openContacts()
            }
        }

        override val vaults: SharedVaultsApi
            get() = Vaults(fake.vaults)

        override val contacts: ContactsApi
            get() = Contacts(fake.contacts)

        override val snapshot: AppSnapshot
            get() {
                val s = fake.snapshot
                val a = s.account
                val account = if (a != null) withAccount(a, rows ?: a.vaults, members, warning) else null
                return AppSnapshot(s.phase, s.entry, s.locked, account, s.instance, s.oldData, busy || s.busy)
            }

        fun hold(): CompletableDeferred<VaultActionResult> = CompletableDeferred<VaultActionResult>().also { gate = it }

        /** What reached the engine other than the warning's own asks, leaving out the list's own open and close. */
        fun asked(): List<String> = other.filter { it != "open" && it != "close" }
    }

    private class Bed {
        var now = 0L
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(list: IphoneRowList = drawn()): List<IphoneRow> = rowsWithMenus(list)
        fun ids(list: IphoneRowList = drawn()): List<String> = all(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = drawn()): IphoneRow = all(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = drawn()): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id, list), id)
        fun line(id: String, list: IphoneRowList = drawn()): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id, list), id)
        fun mine(list: IphoneRowList = drawn()): List<String> = ids(list).filter { it.startsWith(W) }

        fun drawn(): IphoneRowList {
            val s = api.snapshot
            return IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }
        }

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun tap(p: IphoneRow.Press) {
            p.tap.press(emptyMap())
            seen()
        }

        fun open() {
            tap(SHARING)
            assertTrue(m.sharingOnShow(), "the bed: the page")
        }

        fun put(v: SharedVaultRow, vararg who: MemberRow) {
            api.members = MembersScreen(v, who.toList(), false, true)
            seen()
        }

        fun lock() {
            actions.lock()
            api.members = null
            seen()
        }

        /** The page with vault A listed and, where [who] names any, its members listed. */
        fun ready(vararg who: MemberRow): SharedVaultRow {
            open()
            val a = vault(VAULT_A)
            api.rows = listOf(a, vault(VAULT_B))
            seen()
            if (who.isNotEmpty()) put(a, *who)
            return a
        }

        /** The engine raises a warning: a new object, standing from the next snapshot on. */
        fun raise(vaultName: String = "Team", label: String = "Ann", role: MemberRole = MemberRole.WRITER, vaultId: String = VAULT_A): UncomparedShareWarning {
            val w = UncomparedShareWarning(vaultId, vaultName, "uid-" + label.length, label, role)
            api.warning = w
            seen()
            return w
        }

        fun number(w: UncomparedShareWarning): Long = actions.warningNumber(w)
        fun share(w: UncomparedShareWarning): String = W + "share." + number(w)
        fun cancel(w: UncomparedShareWarning): String = W + "cancel." + number(w)

        /** The page drawn from the snapshot [s], whichever stands now. */
        fun drawnFrom(s: AppSnapshot): IphoneRowList = IphoneVaultRows.open(IphoneForm(m, null, {}, {}), m, "case", { s }, actions) { it }

        /** The one Share now of [list]. */
        fun shareIn(list: IphoneRowList): IphoneRow.Press = assertIs<IphoneRow.Press>(all(list).single { it.id.startsWith(W + "share.") })

        /** The answer that was said on the screen on show, by what the model says for [r]. */
        fun saidAs(r: VaultActionResult) {
            val said = assertNotNull(m.saidOn(api.snapshot), "said on the screen on show: $r")
            assertEquals(r, said.result, "$r")
            val expected = assertNotNull(m.wordsFor(r), "$r has words")
            assertEquals(expected.own, said.words.own, "$r")
            assertEquals(expected.key, said.words.key, "$r")
            assertEquals(expected.line, said.words.line, "$r")
        }

        /** The four rows of [w] stand directly under the page's title, before every other row of the page. */
        fun standsUnderTheTitle(w: UncomparedShareWarning, why: String) {
            val ids = ids()
            val at = ids.indexOf(TITLE)
            assertEquals(1, at, "$why: the way back, then the title")
            assertEquals(listOf(LINE, WHO, cancel(w), share(w)), ids.subList(at + 1, at + 5), why)
            assertEquals(4, ids.count { it.startsWith(W) }, why)
        }
    }

    private companion object {
        const val SHARING = "vault.sharing"
        const val TITLE = "vault.sharing.title"
        const val W = "vault.sharing.warning."
        const val LINE = "vault.sharing.warning.line"
        const val WHO = "vault.sharing.warning.who"
        const val M = "vault.sharing.members."
        const val VAULT_A = "vault-a"
        const val VAULT_B = "vault-b"
        const val SEP = "  ·  "
        const val HOLD = IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS

        fun person(user: String, name: String, role: RoleInVault = RoleInVault.READER, gone: Boolean = false) =
            MemberRow(VAULT_A, "uid-$user", PersonName.Contact(name), role, gone)

        fun vault(vaultId: String, name: String = "Team") = SharedVaultRow(
            vaultId = vaultId,
            name = name,
            role = RoleInVault.OWNER,
            log = VaultLogState.VERIFIED,
            owner = null,
            sharedBy = null,
            senderToConfirm = null,
            historyHint = false,
            ownerOutOfSpace = false,
            purgeAtMs = 0L,
            heldUntilMs = 0L,
            removedByOwner = false,
            offer = null,
            changeWaiting = false,
            writable = true,
            canSaveElsewhere = true,
            canRemoveFromDevice = true,
            deleted = false,
        )

        fun whoLine(vaultName: String, label: String, role: RoleInVault): String =
            ItemText.label(vaultName) + SEP + ItemText.label(label) + SEP + IphoneSharingRows.roleWord(role)

        fun withAccount(a: AccountSnapshot, v: List<SharedVaultRow>, m: MembersScreen?, w: UncomparedShareWarning?) = AccountSnapshot(
            email = a.email,
            accountId = a.accountId,
            operatorAccount = a.operatorAccount,
            serverStopped = a.serverStopped,
            prompts = a.prompts,
            vaults = v,
            contacts = a.contacts,
            comparing = a.comparing,
            links = a.links,
            opened = a.opened,
            members = m,
            shareWarning = w,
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

    /** Attack: rows with no warning, rows out of place or in another look, rows lost with the members list or a question open. */
    @Test
    fun theWarningStandsUnderTheTitleInEveryViewAndOnlyWhileItStands() {
        val b = Bed()
        val ann = person("ann", "Ann")
        val a = b.ready()
        assertEquals(emptyList(), b.mine(), "no warning")

        val w = b.raise("Team", "Ann", MemberRole.WRITER)
        b.standsUnderTheTitle(w, "the list")
        val line = b.line(LINE)
        assertEquals(IphoneLineLook.ERROR, line.look)
        assertEquals(IphoneText.of(CopyKey.UNCOMPARED_WARNING).shown(), line.text.shown())
        val who = b.line(WHO)
        assertEquals(IphoneLineLook.PLAIN, who.look)
        assertEquals(whoLine("Team", "Ann", RoleInVault.WRITER), who.text.shown())
        val cancel = b.press(b.cancel(w))
        assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), cancel.label.shown())
        assertEquals(IphonePressStyle.QUIET, cancel.style)
        assertTrue(cancel.enabled)
        val share = b.press(b.share(w))
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.LINK_RELEASE_SHARE).shown(), share.label.shown())
        assertEquals(IphonePressStyle.SECOND, share.style)
        assertTrue(share.enabled)

        b.put(a, ann)
        b.standsUnderTheTitle(w, "a members list open")
        b.tap(M + "offer." + b.actions.memberNumber(ann))
        assertEquals(b.actions.memberNumber(ann), b.actions.ownershipOfferAsked, "the bed: a question open")
        b.standsUnderTheTitle(w, "a question open")
        assertEquals(b.actions.memberNumber(ann), b.actions.ownershipOfferAsked, "the warning closes no question")

        val reader = b.raise("Home", "Bo", MemberRole.READER)
        assertEquals(whoLine("Home", "Bo", RoleInVault.READER), b.line(WHO).text.shown())
        b.standsUnderTheTitle(reader, "a reader")

        b.api.warning = null
        b.seen()
        assertEquals(emptyList(), b.mine(), "the warning went")
        assertEquals(emptyList(), b.api.confirmed)
        assertEquals(emptyList(), b.api.cancelled)
        b.crashes.none()
    }

    /** Attack: a hostile vault name or label that breaks the line, turns it, carries the separator or the warning's own line, or reaches an id. */
    @Test
    fun hostileNamesStayInTheOnePlainLineAndReachNoId() {
        val breakLine = Char(10).toString()
        val turn = Char(0x202E).toString()
        val likeLine = IphoneText.of(CopyKey.UNCOMPARED_WARNING).shown()
        val pairs = listOf(
            ("V" + breakLine + "x" + turn + "y") to ("Ann" + breakLine + turn + "z"),
            ("Team" + SEP + "Bo" + SEP + "reader") to ("Ann" + SEP + "writer"),
            likeLine to (likeLine + breakLine + likeLine),
        )
        var bounded = 0
        for ((vaultName, label) in pairs) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            val b = Bed()
            b.ready(person("ann", "Ann"))
            val w = b.raise(vaultName, label, MemberRole.READER)
            b.standsUnderTheTitle(w, label)
            val shown = b.line(WHO).text.shown()
            assertEquals(whoLine(vaultName, label, RoleInVault.READER), shown, label)
            assertFalse(shown.contains(breakLine), label)
            assertFalse(shown.contains(turn), label)
            assertEquals(1, b.all().count { it is IphoneRow.Line && it.id.startsWith(W) && it.text.shown() == likeLine }, "one warning line: $label")
            for (id in b.ids()) {
                assertFalse(id.contains("uid-") || id.contains("Ann") || id.contains("Team") || id.contains(breakLine) || id.contains(turn), id)
                assertFalse(id.contains(SEP.trim()) || id.contains(" "), id)
            }
            assertEquals(emptyList(), b.api.confirmed)
            b.crashes.none()
        }
    }

    /** Attack: a double tap through the hold, a tap that shortens or restarts it, a second ask while one is awaited, another object. */
    @Test
    fun shareNowWaitsForTheHoldFromTheFirstDrawingAndAsksOnceWithTheStandingObject() {
        val b = Bed()
        b.ready()
        val w = b.raise()
        val share = b.press(b.share(w))
        b.tap(share)
        assertEquals(emptyList(), b.api.confirmed, "inside the hold")
        b.now += HOLD / 2
        b.tap(share)
        b.now += HOLD - HOLD / 2 - 1
        b.tap(b.share(w))
        assertEquals(emptyList(), b.api.confirmed, "a tap neither shortens the hold")
        b.now += 1
        val gate = b.api.hold()
        b.tap(share)
        assertEquals(1, b.api.confirmed.size, "a tap does not restart the hold")
        assertSame(w, b.api.confirmed[0])

        // While it is awaited: a second tap, a kept tap and a direct call ask nothing, even with the same object standing again.
        b.api.warning = w
        b.seen()
        b.tap(share)
        b.actions.confirmUncomparedShare(b.number(w)) {}
        b.actions.cancelUncomparedShare(b.number(w))
        b.seen()
        assertEquals(1, b.api.confirmed.size)
        assertEquals(emptyList(), b.api.cancelled)
        b.api.warning = null
        gate.complete(VaultActionResult.NOT_ALLOWED)
        b.seen()
        b.saidAs(VaultActionResult.NOT_ALLOWED)
        assertEquals(emptyList(), b.mine(), "the warning went with its release")

        // Another answer is said too; a kept tap after it asks nothing.
        b.api.gate = null
        b.api.answer = VaultActionResult.CHANGED_MEANWHILE
        val next = b.raise("Home", "Bo")
        val nextShare = b.press(b.share(next))
        b.now += HOLD
        b.tap(nextShare)
        assertEquals(2, b.api.confirmed.size)
        assertSame(next, b.api.confirmed[1])
        b.saidAs(VaultActionResult.CHANGED_MEANWHILE)
        b.now += HOLD
        b.tap(nextShare)
        b.tap(share)
        assertEquals(2, b.api.confirmed.size, "once")
        assertEquals(emptyList(), b.api.asked())
        assertEquals(emptyList(), b.api.removed)
        b.crashes.none()
    }

    /** Attack: a Share now or a Cancel kept from an earlier warning, tapped while a newer one stands; the earlier hold lent to the newer. */
    @Test
    fun keptPressesOfAnEarlierWarningAskNothingAndTheNewerHasItsOwnHold() {
        val b = Bed()
        b.ready()
        val first = b.raise("Team", "Ann", MemberRole.WRITER, VAULT_A)
        val keptShare = b.press(b.share(first))
        val keptCancel = b.press(b.cancel(first))
        val firstNumber = b.number(first)
        b.now += HOLD * 2

        val newer = b.raise("Home", "Bo", MemberRole.READER, VAULT_B)
        assertNotEquals(firstNumber, b.number(newer), "a number of its own")
        val newerShare = b.press(b.share(newer))
        b.tap(newerShare)
        assertEquals(emptyList(), b.api.confirmed, "its own hold, from its own first drawing")
        b.tap(keptShare)
        assertEquals(emptyList(), b.api.confirmed, "a kept Share now inside the newer hold")

        b.now += HOLD
        b.tap(keptShare)
        b.tap(keptCancel)
        b.actions.confirmUncomparedShare(firstNumber) {}
        b.actions.cancelUncomparedShare(firstNumber)
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "a kept Share now")
        assertEquals(emptyList(), b.api.cancelled, "a kept Cancel")
        assertSame(newer, b.api.warning, "the newer still stands")

        b.tap(newerShare)
        assertEquals(1, b.api.confirmed.size)
        assertSame(newer, b.api.confirmed[0])
        assertEquals(emptyList(), b.api.cancelled)
        b.crashes.none()
    }

    /** Attack: a Cancel that waits, asks twice, or drops another object; a kept Share now that asks after the warning went. */
    @Test
    fun cancelAsksOnceWithTheStandingObjectAndAKeptShareNowThenAsksNothing() {
        val b = Bed()
        b.ready()
        val w = b.raise()
        val share = b.press(b.share(w))
        val cancel = b.press(b.cancel(w))
        b.tap(cancel)
        assertEquals(1, b.api.cancelled.size, "no hold for Cancel")
        assertSame(w, b.api.cancelled[0])
        assertNull(b.api.warning)
        assertEquals(emptyList(), b.mine(), "its rows went")
        assertNull(b.m.saidOn(b.api.snapshot), "Cancel has no answer")

        b.now += HOLD * 3
        b.tap(share)
        b.tap(cancel)
        assertEquals(emptyList(), b.api.confirmed, "a kept Share now")
        assertEquals(1, b.api.cancelled.size, "a kept Cancel")

        // Each tap asks once, while the object still stands.
        val again = b.raise()
        val againCancel = b.press(b.cancel(again))
        b.api.warning = again
        againCancel.tap.press(emptyMap())
        assertEquals(2, b.api.cancelled.size)
        assertSame(again, b.api.cancelled[1])
        assertEquals(emptyList(), b.api.confirmed)
        b.crashes.none()
    }

    /** Attack: a tap, a kept tap or a direct call while an ask of the page is awaited or the engine is busy. */
    @Test
    fun nothingIsAskedWhileAnAskIsAwaitedOrBusy() {
        val b = Bed()
        val gone = person("gone", "Gone", gone = true)
        b.ready(gone)
        val w = b.raise()
        val share = b.press(b.share(w))
        val cancel = b.press(b.cancel(w))
        b.now += HOLD
        val gate = b.api.hold()
        b.tap(M + "unlist." + b.actions.memberNumber(gone))
        assertEquals(1, b.api.removed.size, "the bed: another ask awaited")
        assertFalse(b.press(b.share(w)).enabled, "awaited")
        assertFalse(b.press(b.cancel(w)).enabled, "awaited")
        b.tap(share)
        b.tap(cancel)
        b.actions.confirmUncomparedShare(b.number(w)) {}
        b.actions.cancelUncomparedShare(b.number(w))
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "awaited")
        assertEquals(emptyList(), b.api.cancelled, "awaited")
        gate.complete(VaultActionResult.DONE)
        b.seen()
        b.api.gate = null

        b.api.busy = true
        b.seen()
        assertFalse(b.press(b.share(w)).enabled, "busy")
        b.tap(share)
        b.tap(cancel)
        b.actions.confirmUncomparedShare(b.number(w)) {}
        b.actions.cancelUncomparedShare(b.number(w))
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "busy")
        assertEquals(emptyList(), b.api.cancelled, "busy")
        b.api.busy = false
        b.seen()
        b.tap(share)
        assertEquals(1, b.api.confirmed.size, "the bed: free again")
        b.crashes.none()
    }

    /** Attack: an item, the Trash or Settings over the page with no snapshot seen between; a hold run out unseen under it. */
    @Test
    fun aCoverAsksNothingAndBackOnThePageTheHoldStartsAnew() {
        val covers = listOf<Triple<String, (IphoneActions, String) -> Unit, (IphoneActions) -> Unit>>(
            Triple("item", { x, id -> x.openItem(id) }, { it.closeItem() }),
            Triple("trash", { x, _ -> x.openTrash {} }, { it.closeTrash() }),
            Triple("settings", { x, _ -> x.openSettings() }, { it.closeSettings() }),
        )
        val opened = ArrayList<String>()
        var bounded = 0
        for ((name, open, close) in covers) {
            bounded += 1
            assertTrue(bounded <= 3, "the loop's bound")
            val b = Bed()
            val content = assertNotNull(b.api.fake.fakeContent, "the bed: the vault is open")
            content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "k9-body")
            b.seen()
            val id = content.state.items.single().itemId
            b.ready()
            val w = b.raise()
            val share = b.press(b.share(w))
            val cancel = b.press(b.cancel(w))
            val number = b.number(w)
            b.now += HOLD
            open(b.actions, id)
            if (!b.actions.sharingCreateFree) opened += name
            share.tap.press(emptyMap())
            cancel.tap.press(emptyMap())
            b.actions.confirmUncomparedShare(number) {}
            b.actions.cancelUncomparedShare(number)
            assertEquals(emptyList(), b.api.confirmed, "under $name")
            assertEquals(emptyList(), b.api.cancelled, "under $name")
            close(b.actions)
            b.now += HOLD * 3
            share.tap.press(emptyMap())
            assertEquals(emptyList(), b.api.confirmed, "a kept tap after $name")
            b.tap(b.share(w))
            assertEquals(emptyList(), b.api.confirmed, "the hold anew after $name")
            b.now += HOLD
            b.tap(b.share(w))
            assertEquals(1, b.api.confirmed.size, "after the new hold: $name")
            assertSame(w, b.api.confirmed[0])
            b.crashes.none()
        }
        assertEquals(listOf("item", "trash", "settings"), opened, "covers that really opened")
    }

    /** Attack: a direct call with no warning, a number never given, zero, negative, or after a lock; another road reached. */
    @Test
    fun aDirectCallAsksNothingAndNoOtherRoadIsReached() {
        val b = Bed()
        val ann = person("ann", "Ann")
        b.ready(ann)
        b.now += HOLD * 2
        var bounded = 0
        for (n in listOf(0L, -1L, Long.MIN_VALUE, 1L, 2L, 1000L)) {
            bounded += 1
            assertTrue(bounded <= 6, "the loop's bound")
            b.actions.confirmUncomparedShare(n) {}
            b.actions.cancelUncomparedShare(n)
        }
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "no warning")
        assertEquals(emptyList(), b.api.cancelled, "no warning")

        val w = b.raise()
        b.drawn()
        val number = b.number(w)
        b.now += HOLD * 2
        bounded = 0
        for (n in listOf(0L, -1L, -number, Long.MIN_VALUE, number + 1, number + 1000)) {
            bounded += 1
            assertTrue(bounded <= 6, "the loop's bound")
            b.actions.confirmUncomparedShare(n) {}
            b.actions.cancelUncomparedShare(n)
        }
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "a number never given")
        assertEquals(emptyList(), b.api.cancelled, "a number never given")
        assertSame(w, b.api.warning)

        b.lock()
        b.now += HOLD * 2
        b.actions.confirmUncomparedShare(number) {}
        b.actions.cancelUncomparedShare(number)
        b.seen()
        assertEquals(emptyList(), b.api.confirmed, "after a lock")
        assertEquals(emptyList(), b.api.cancelled, "after a lock")
        assertEquals(emptyList(), b.api.asked(), "no other road")
        assertEquals(emptyList(), b.api.removed, "no other road")
        b.crashes.none()
    }

    /** Attack: a new id outside the warning's, an id twice, a call with no fault row. */
    @Test
    fun everyNewIdIsTheWarningsAndStandsOnceAndEveryCallHasItsFaultRow() {
        for (call in listOf("actions.warningNumber", "actions.warningDrawn", "actions.confirmUncomparedShare", "actions.cancelUncomparedShare")) {
            assertEquals(1, faultRows.count { it.name == call }, call)
        }
        val b = Bed()
        val people = (0 until 12).map { person("p$it", "Same", gone = it % 5 == 2) }
        b.ready(*people.toTypedArray())
        val before = b.ids()
        val w = b.raise()
        b.tap(M + "offer." + b.actions.memberNumber(people[0]))
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "none twice")
        val added = ids.filter { it !in before && !it.startsWith(M) }
        assertEquals(listOf(LINE, WHO, b.cancel(w), b.share(w)), added)
        assertTrue(added.all { it.startsWith(W) }, "$added")
        b.crashes.none()
    }

    /** Attack: a drawing noted while the page was not on show lending its hold to the page opened later. */
    @Test
    fun aDrawingNotedOffThePageStartsNoHold() {
        val b = Bed()
        val w = b.raise("Team", "Ann")
        b.drawn()
        b.drawn()
        b.now += HOLD * 20
        b.actions.warningDrawn(b.number(w))
        b.actions.openSharing()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.tap(b.shareIn(b.drawn()))
        assertEquals(emptyList(), b.api.confirmed, "first tap on a page just opened")
        b.now += HOLD
        b.tap(b.shareIn(b.drawn()))
        assertEquals(listOf(w), b.api.confirmed)
        b.crashes.none()
    }

    /** Attack: a build from an older snapshot, while the same share was raised again as a new object, releasing anything. */
    @Test
    fun aBuildFromAnOlderSnapshotCarriesAnotherNumberAndAsksNothing() {
        val b = Bed()
        b.actions.openSharing()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        val first = b.raise("Team", "Ann")
        val old = b.api.snapshot
        b.drawn()
        b.now += HOLD * 3
        val again = b.raise("Team", "Ann")
        val staleRows = b.drawnFrom(old)
        val freshRows = b.drawn()
        assertEquals(b.line(WHO, staleRows).text.shown(), b.line(WHO, freshRows).text.shown(), "the bed: the same words")
        val stale = b.shareIn(staleRows)
        val fresh = b.shareIn(freshRows)
        assertNotEquals(stale.id, fresh.id, "the old words carry another number")
        b.tap(stale)
        b.drawnFrom(old)
        b.tap(stale)
        assertEquals(emptyList(), b.api.confirmed, "a stale build's Share now")
        b.tap(fresh)
        assertEquals(emptyList(), b.api.confirmed, "the newer's own hold, not lent by the older")
        b.now += HOLD
        b.drawnFrom(old)
        b.tap(stale)
        assertEquals(emptyList(), b.api.confirmed, "a stale build's Share now after the hold")
        b.tap(fresh)
        assertEquals(1, b.api.confirmed.size)
        assertSame(again, b.api.confirmed[0])
        assertTrue(b.api.confirmed.none { it === first })
        b.crashes.none()
    }
}
