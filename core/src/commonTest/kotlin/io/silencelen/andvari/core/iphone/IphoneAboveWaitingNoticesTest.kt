package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.KitReason
import io.silencelen.andvari.core.app.KitStep
import io.silencelen.andvari.core.app.MemberRow
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.MoveStoredNotice
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.WaitingChanges
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeHostLink
import io.silencelen.andvari.core.app.fake.FakeKitState
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.app.fake.FakeScript
import io.silencelen.andvari.core.app.fake.FakeWaitingFinding
import io.silencelen.andvari.core.trust.MemberRole
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The notices of changes that waited, drawn above the iPhone's vault list over the engine's fake. */
class IphoneAboveWaitingNoticesTest {
    /** The fake's shared vaults, counting the calls the notices' presses can make; a restore or a cancel may be given its answer or held. */
    private class Vaults(val inner: SharedVaultsApi, val listed: () -> MembersScreen?) : SharedVaultsApi by inner, WaitingChanges by (inner as WaitingChanges) {
        val restored = ArrayList<String>()
        val cancelled = ArrayList<String>()
        var dismissals = 0
        var memberCalls = 0
        var answer: VaultActionResult? = null
        var gate: CompletableDeferred<Unit>? = null

        /** The rows handed to a removal, and to a role change with its role. */
        val removed = ArrayList<MemberRow>()
        val roleChanges = ArrayList<Pair<MemberRow, MemberRole>>()

        /** For each act on a member: the vault of the members list the engine held then, and whether the row handed was that list's very object. */
        val rowsListed = ArrayList<Pair<String?, Boolean>>()
        var opens = 0
        var closes = 0

        /** A refusal answered for an open of the members list, or for an act on a member, without the fake. */
        var openAnswer: VaultActionResult? = null
        var memberAnswer: VaultActionResult? = null

        /** While set, an act on a member waits on it. */
        var memberGate: CompletableDeferred<Unit>? = null

        private fun noteRow(member: MemberRow) {
            val l = listed()
            rowsListed += l?.vault?.vaultId to (l?.members.orEmpty().any { it === member })
        }

        override fun closeMembers() {
            closes++
            inner.closeMembers()
        }

        /** The fake restores as it does, then this refusal is answered: an undo refused after it changed the vault. */
        var partialThen: VaultActionResult? = null

        override suspend fun restoreVault(vault: SharedVaultRow): VaultActionResult {
            restored += vault.vaultId
            gate?.await()
            answer?.let { return it }
            val r = inner.restoreVault(vault)
            return partialThen ?: r
        }

        override suspend fun cancelOffer(vault: SharedVaultRow): VaultActionResult {
            cancelled += vault.vaultId
            gate?.await()
            return answer ?: inner.cancelOffer(vault)
        }

        override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
            memberCalls++
            opens++
            openAnswer?.let { return it }
            return inner.openMembers(vault)
        }

        override suspend fun removeMember(member: MemberRow): VaultActionResult {
            memberCalls++
            removed += member
            noteRow(member)
            memberGate?.await()
            return memberAnswer ?: inner.removeMember(member)
        }

        override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
            memberCalls++
            return inner.addMember(screen, contact, role)
        }

        override suspend fun changeRole(member: MemberRow, role: MemberRole): VaultActionResult {
            memberCalls++
            roleChanges += member to role
            noteRow(member)
            memberGate?.await()
            return memberAnswer ?: inner.changeRole(member, role)
        }

        override fun dismissWaitingNotice(notice: WaitingNotice) {
            dismissals++
            (inner as WaitingChanges).dismissWaitingNotice(notice)
        }

        /** Copies of a stored move's late items asked. */
        var copies = 0

        override suspend fun bringLateIntoMove(notice: MoveStoredNotice): VaultActionResult {
            copies++
            return inner.bringLateIntoMove(notice)
        }
    }

    private class Counts(val fake: FakeAppApi) : AppApi by fake {
        val counted = Vaults(fake.vaults) { fake.snapshot.account?.members }
        override val vaults: SharedVaultsApi = counted

        /** While set, the vault is open but no content is handed. */
        var noContent = false
        override val content: VaultContent? get() = if (noContent) null else fake.content
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Counts(fake)

        /** The model's clock, moved by a case past the hold of a question's yes. */
        var now = 1_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val calls get() = api.counted

        fun seen() = m.onSnapshot(api.snapshot)
        fun account() = assertNotNull(api.snapshot.account, "the bed: signed in")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun row(name: String): SharedVaultRow = account().vaults.first { it.name == name }
        fun notice(vaultId: String): WaitingNotice = account().waitingNotices.single { it.vaultId == vaultId }
        fun at(n: WaitingNotice): String = "vault.above.waiting.${actions.waitingNoticeNumber(n)}"

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }

        /** A notice of [name] with [undo], found after no change waited: it names no member. */
        fun found(name: String, undo: WaitingUndo?) {
            assertTrue(fake.script.waitingFound(name, CopyKey.WAITING_FOUND_MADE_AFTER_ALL, undo), "the bed: found")
            seen()
        }

        /** A notice of [name] with [undo], found after a change of [kind] naming the member [memberId] waited. */
        fun foundFor(name: String, kind: WaitingKind, memberId: String, role: RoleInVault?, undo: WaitingUndo) {
            assertTrue(fake.script.changeWaits(name, kind, memberId = memberId, role = role), "the bed: a change waits")
            found(name, undo)
        }

        /** A member of [name] the account knows as a contact, read from its members' page through the fake alone. */
        fun contactMember(name: String): MemberRow {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row(name)) }, "the bed: members open")
            val member = assertNotNull(account().members).members.first { it.who is PersonName.Contact }
            fake.vaults.closeMembers()
            seen()
            return member
        }

        /** A deleted vault with a restore to offer, and a vault the account does not own with an offer's cancel. */
        fun twoUndos(): Pair<WaitingNotice, WaitingNotice> {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.deleteVault(row("Family")) }, "the bed: deleted")
            seen()
            found("Family", WaitingUndo.RESTORE_VAULT)
            found("Work", WaitingUndo.CANCEL_OFFER)
            val restore = notice(row("Family").vaultId)
            val cancel = notice(row("Work").vaultId)
            assertEquals(WaitingUndo.RESTORE_VAULT, restore.undo, "the bed: a restore offered")
            assertEquals(WaitingUndo.CANCEL_OFFER, cancel.undo, "the bed: a cancel offered")
            return restore to cancel
        }

        /** The notice that stands now with the id [noticeId]. */
        fun standing(noticeId: String): WaitingNotice = account().waitingNotices.single { it.noticeId == noticeId }

        fun noticeRows(): List<String> = ids().filter { it.startsWith("vault.above.waiting") }

        /** One recovery kit's page stands in front of the vault. */
        fun kitInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.kit = FakeKitState(s.account, KitReason.FIRST_KIT, KitStep.REVEAL, inEntry = false) {}
            fake.publish()
            seen()
            assertNotNull(account().kit, "the bed: the kit's page")
        }

        /** One device link's page stands in front of the vault. */
        fun deviceLinkInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.hostLink = FakeHostLink("k9-link", Long.MAX_VALUE / 4, "k9-code")
            fake.publish()
            seen()
            assertNotNull(account().deviceLink, "the bed: the link's page")
        }

        /** A comparison of codes with a contact stands in front of the vault. */
        fun comparingInFront() {
            val s = assertNotNull(fake.session, "the bed: a session")
            s.comparing = assertNotNull(s.account.contacts.firstOrNull(), "the bed: a contact").userId
            fake.publish()
            seen()
            assertNotNull(account().comparing, "the bed: the comparison")
        }

        fun nothingCalled(what: String) {
            assertEquals(emptyList(), calls.restored, "$what: no restore")
            assertEquals(emptyList(), calls.cancelled, "$what: no cancel")
            assertEquals(0, calls.dismissals, "$what: no close")
            assertEquals(0, calls.memberCalls, "$what: nothing on a member")
        }

        /** The contact member of Family, a notice that offers their removal and one that offers their role back. */
        fun memberUndos(): Triple<MemberRow, WaitingNotice, WaitingNotice> {
            val member = contactMember("Family")
            val other = if (member.role == RoleInVault.READER) RoleInVault.WRITER else RoleInVault.READER
            foundFor("Family", WaitingKind.ADD, member.userId, null, WaitingUndo.REMOVE_MEMBER)
            foundFor("Family", WaitingKind.ROLE, member.userId, other, WaitingUndo.CHANGE_ROLE_BACK)
            val remove = account().waitingNotices.single { it.undo == WaitingUndo.REMOVE_MEMBER }
            val role = account().waitingNotices.single { it.undo == WaitingUndo.CHANGE_ROLE_BACK }
            assertEquals(member.userId, remove.memberId, "the bed: the removal names the member")
            assertEquals(member.userId, role.memberId, "the bed: the role names the member")
            roleBack(role)
            assertNull(account().members, "the bed: no members list held")
            return Triple(member, remove, role)
        }

        /** The role [n] offers to change back to, as the engine's role. */
        fun roleBack(n: WaitingNotice): MemberRole = when (n.roleBack) {
            RoleInVault.WRITER -> MemberRole.WRITER
            RoleInVault.READER -> MemberRole.READER
            else -> throw AssertionError("the bed: a role to go back to")
        }

        /** The question of [n]'s undo, drawn. */
        fun asked(n: WaitingNotice): Boolean = "${at(n)}.undo.ask" in ids()

        /** The clock moved past the hold of a question's yes. */
        fun holdOver() {
            now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS + 1
        }

        /** The undo of [n] pressed, the hold let pass, and the question's yes pressed. */
        fun yes(n: WaitingNotice) {
            tap("${at(n)}.undo")
            holdOver()
            tap("${at(n)}.undo.ask.yes")
        }

        /** The notice of the id of [n] handed anew by the engine, with the same id and the addition back as its undo. */
        fun otherUndo(n: WaitingNotice) {
            val found = fake.shared.foundOf(assertNotNull(fake.session, "the bed: a session"))
            val i = found.indexOfFirst { it.id == n.noticeId }
            assertTrue(i >= 0, "the bed: the finding")
            val f = found[i]
            found[i] = FakeWaitingFinding(f.id, f.vaultId, f.kind, f.memberId, f.key, WaitingUndo.ADD_MEMBER, f.roleBack)
            fake.publish()
            seen()
            assertEquals(WaitingUndo.ADD_MEMBER, standing(n.noticeId).undo, "the bed: the same id, another undo")
        }

        /** An item of the vault, for an item's page; its id. */
        fun anItem(): String {
            val c = assertNotNull(m.content.value, "the bed: a content")
            c.state.items.firstOrNull()?.let { return it.itemId }
            val own = c.state.vaults.first { it.personal }.vaultId
            assertNotNull(fake.fakeContent, "the bed: a content").seedNote(own, "k9-own", "k9-own-body")
            seen()
            return assertNotNull(m.content.value?.state?.items?.firstOrNull(), "the bed: an item").itemId
        }

        /** Nothing asked of the engine on a member, and nothing closed. */
        fun nothingOnAMember(what: String) {
            assertEquals(emptyList(), calls.removed, "$what: no removal")
            assertEquals(emptyList(), calls.roleChanges, "$what: no role change")
            assertEquals(0, calls.dismissals, "$what: no close")
        }
    }

    /** Attack: a press kept from one notice reaches another notice once the first went. */
    @Test
    fun aPressKeptFromOneNoticeActsOnNoOther() {
        val b = Bed()
        val (first, second) = b.twoUndos()
        val firstAt = b.at(first)
        val secondAt = b.at(second)
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        assertTrue(firstAt != secondAt, "each notice its own ids")
        val keptClose = b.press("$firstAt.close")
        val keptUndo = b.press("$firstAt.undo")
        val number = b.actions.waitingNoticeNumber(first)
        b.tap("$firstAt.close")
        assertEquals(1, b.calls.dismissals, "the first closed once")
        assertTrue(b.account().waitingNotices.none { it === first }, "the first went")
        assertTrue(b.ids().none { it.startsWith("$firstAt.") }, "none of the first's rows")
        keptClose.tap.press(emptyMap())
        b.seen()
        keptUndo.tap.press(emptyMap())
        b.seen()
        b.actions.dismissWaitingNotice(number)
        b.actions.undoWaitingNotice(number) {}
        b.seen()
        assertEquals(1, b.calls.dismissals, "the kept Close closed nothing")
        assertEquals(emptyList(), b.calls.restored, "the kept undo restored nothing")
        assertEquals(emptyList(), b.calls.cancelled, "the kept undo cancelled nothing")
        assertTrue(b.account().waitingNotices.single() === second, "the second stands as it was")
        b.tap("$secondAt.close")
        assertEquals(2, b.calls.dismissals, "its own Close, once")
        b.crashes.none()
    }

    /** Attack: the undo acts on the vault at the notice's place in the list, or acts where the notice's vault is gone. */
    @Test
    fun theUndoActsOnTheVaultTheNoticeNames() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        val press = b.press("${b.at(restore)}.undo")
        val before = b.account().vaults.indexOfFirst { it.vaultId == restore.vaultId }
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Aa") }, "the bed: a vault listed first")
        b.seen()
        assertTrue(b.account().vaults.indexOfFirst { it.vaultId == restore.vaultId } != before, "the bed: the list reordered")
        assertTrue(b.account().waitingNotices.any { it === restore }, "the bed: the notice as drawn")
        press.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the restore, on the notice's vault")
        assertTrue(b.account().waitingNotices.none { it === restore }, "the bed: the notice changed after the restore")
        press.tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(restore)) {}
        b.seen()
        assertEquals(1, b.calls.restored.size, "the kept press of the changed notice restores nothing")

        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.leaveVault(b.row("Work")) }, "the bed: left")
        b.seen()
        b.fake.vaults.removeFromThisDevice(b.account().vaults.first { it.vaultId == cancel.vaultId })
        b.seen()
        assertTrue(b.account().vaults.none { it.vaultId == cancel.vaultId }, "the bed: the vault is gone")
        val gone = b.notice(cancel.vaultId)
        assertEquals(WaitingUndo.CANCEL_OFFER, gone.undo, "the bed: the notice still offers it")
        val at = b.at(gone)
        var goneAnswered = 0
        var goneAnswer: VaultActionResult? = VaultActionResult.DONE
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(gone)) { goneAnswered++; goneAnswer = it }
        b.seen()
        assertEquals(emptyList(), b.calls.cancelled, "nothing called")
        assertEquals(0, b.calls.memberCalls)
        assertEquals(1, goneAnswered)
        assertNull(goneAnswer, "nothing was asked")
        val said = b.line("$at.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(IphoneText.ph(IphonePlaceholder.WAITING_UNDO_VAULT_GONE).shown(), said.text.shown())
        b.tap("$at.undo")
        assertEquals(emptyList(), b.calls.cancelled, "nor by the press")
        b.crashes.none()
    }

    /** Attack: a second undo, of the same notice or of another, while one runs. */
    @Test
    fun oneUndoAtATimeForAllNotices() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(restore)) {}
        b.press("${b.at(cancel)}.undo").tap.press(emptyMap())
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(cancel)) {}
        assertEquals(1, b.calls.restored.size + b.calls.cancelled.size, "one call while one runs")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        b.tap("${b.at(b.notice(cancel.vaultId))}.undo")
        assertEquals(listOf(cancel.vaultId), b.calls.cancelled, "the next undo once the first ended")
        b.crashes.none()
    }

    /**
     * Attack: an undo that needs the members' page acts at once from a notice, the addition back draws a press, or a
     * notice draws an undo where it offers none. The removal and the role back draw their press, which only asks.
     */
    @Test
    fun onlyARestoreAndACancelAct() {
        val b = Bed()
        val member = b.contactMember("Family")
        val other = if (member.role == RoleInVault.READER) RoleInVault.WRITER else RoleInVault.READER
        b.foundFor("Family", WaitingKind.ADD, member.userId, null, WaitingUndo.REMOVE_MEMBER)
        b.foundFor("Family", WaitingKind.REMOVE, member.userId, null, WaitingUndo.ADD_MEMBER)
        b.foundFor("Family", WaitingKind.ROLE, member.userId, other, WaitingUndo.CHANGE_ROLE_BACK)
        b.found("Work", null)
        b.found("Work", WaitingUndo.REMOVE_MEMBER)
        val notices = b.account().waitingNotices
        assertEquals(5, notices.size, "the bed: five notices")
        val needPage = notices.filter { it.memberId != null }
        assertEquals(setOf(WaitingUndo.REMOVE_MEMBER, WaitingUndo.ADD_MEMBER, WaitingUndo.CHANGE_ROLE_BACK), needPage.map { it.undo }.toSet(), "the bed: three that need the page")
        assertNotNull(needPage.single { it.undo == WaitingUndo.CHANGE_ROLE_BACK }.roleBack, "the bed: a role to go back to")
        for (n in needPage) {
            val at = b.at(n)
            if (n.undo == WaitingUndo.ADD_MEMBER) {
                assertTrue(b.ids().none { it == "$at.undo.notDrawn" }, "${n.undo}: no quiet line")
                val who = IphoneSharingRows.personLine(assertNotNull(n.names, "the bed: the person named"))
                assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, who).shown(), b.press("$at.undo").label.shown(), "${n.undo}: the label")
            } else {
                assertTrue(b.ids().none { it == "$at.undo.notDrawn" }, "${n.undo}: no quiet line")
                val label = if (n.undo == WaitingUndo.REMOVE_MEMBER) IphonePlaceholder.VAULT_REMOVE_MEMBER else IphonePlaceholder.ROLE_CHANGE_CONFIRM
                assertEquals(IphoneSentences.placeholder(label).shown(), b.press("$at.undo").label.shown(), "${n.undo}: the label")
            }
            b.press("$at.close")
            val membersCallsBefore = b.calls.memberCalls
            var answered = 0
            var answer: VaultActionResult? = VaultActionResult.DONE
            b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(n)) { answered++; answer = it }
            b.seen()
            // The two undos that ask first make no members call before their yes; only the addition back opens the members.
            if (n.undo != WaitingUndo.ADD_MEMBER) assertEquals(membersCallsBefore, b.calls.memberCalls, "${n.undo}: no members call before a yes")
            assertEquals(1, answered, "${n.undo}")
            // The addition back acts at the tap: its member still holds the vault, so nothing is done.
            if (n.undo == WaitingUndo.ADD_MEMBER) assertTrue(answer?.done != true, "${n.undo}: not done") else assertNull(answer, "${n.undo}: nothing asked")
        }
        for (n in notices.filter { it.memberId == null }) {
            val at = b.at(n)
            assertTrue(b.ids().none { it == "$at.undo" || it == "$at.undo.notDrawn" }, "${n.undo}: neither")
            b.press("$at.close")
            b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(n)) {}
            b.seen()
        }
        val ids = b.ids()
        assertEquals(ids.size, ids.toSet().size, "no id twice: $ids")
        // Only the addition back acts at the tap: no restore, no cancel, no removal, no role change.
        assertEquals(emptyList(), b.calls.restored, "no restore")
        assertEquals(emptyList(), b.calls.cancelled, "no cancel")
        b.nothingOnAMember("the undos that need the members' page")
        b.crashes.none()
    }

    /** Attack: a press of a notice acts under a page of the account that hides the vault, while locked, or by a number never handed out. */
    @Test
    fun nothingActsUnderACoverWhileLockedOrForANumberNeverHandedOut() {
        val covers = listOf<Pair<String, (Bed) -> Unit>>(
            "kit" to { it.kitInFront() },
            "device link" to { it.deviceLinkInFront() },
            "comparing" to { it.comparingInFront() },
            "locked" to { it.actions.lock(); it.seen() },
        )
        assertTrue(covers.size < 10, "the bed: a bounded walk")
        for ((what, cover) in covers) {
            val b = Bed()
            val (restore, cancel) = b.twoUndos()
            val numbers = listOf(restore, cancel).map { b.actions.waitingNoticeNumber(it) }
            val kept = listOf(restore, cancel).flatMap { listOf("${b.at(it)}.undo", "${b.at(it)}.close") }.map { b.press(it) }

            b.actions.undoWaitingNotice(999_999L) {}
            b.actions.dismissWaitingNotice(999_999L)
            b.nothingCalled("$what: a number never handed out")

            cover(b)
            assertEquals(emptyList(), b.noticeRows(), "$what: no row of the notices drawn")
            for (k in kept) k.tap.press(emptyMap())
            for (n in numbers) {
                b.actions.undoWaitingNotice(n) {}
                b.actions.dismissWaitingNotice(n)
            }
            b.seen()
            b.nothingCalled(what)
            b.crashes.none()
        }
    }

    /** Attack: the undo and Close drawn above the Sharing and the Settings page stand enabled and act on nothing. */
    @Test
    fun aDrawnPressActsOnTheSharingAndTheSettingsPage() {
        val pages = listOf<Pair<String, (Bed) -> Unit>>("sharing" to { it.actions.openSharing() }, "settings" to { it.actions.openSettings() })
        assertTrue(pages.size < 5, "the bed: a bounded walk")
        for ((page, open) in pages) {
            val b = Bed()
            val (restore, cancel) = b.twoUndos()
            open(b)
            b.seen()
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: the bed: the bare list is not on show")
            val undo = b.press("${b.at(restore)}.undo")
            assertTrue(undo.enabled, "$page: the undo enabled")
            b.tap(undo.id)
            assertEquals(listOf(restore.vaultId), b.calls.restored, "$page: restored once")
            b.tap("${b.at(cancel)}.close")
            assertEquals(1, b.calls.dismissals, "$page: closed once")
            assertTrue(b.account().waitingNotices.none { it.noticeId == cancel.noticeId }, "$page: the notice went")
            assertTrue(IphoneVaultRows.SEARCH !in b.ids(), "$page: still on that page")
            b.crashes.none()
        }
    }

    /** Attack: an undo refused after it changed the vault renews its notice, and the refusal is said nowhere. */
    @Test
    fun aRefusedUndoThatRenewedItsNoticeIsSaidUnderTheNoticeThatStands() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.calls.partialThen = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(restore)}.undo")
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the bed: asked")
        val now = b.standing(restore.noticeId)
        assertTrue(now !== restore, "the bed: the undo renewed the notice")
        val said = b.line("${b.at(now)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val r = VaultActionResult.OUT_OF_SPACE
        val want = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), r, assertNotNull(b.m.wordsFor(r))))).shown()
        assertEquals(want, said.text.shown())
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under that notice only")
        assertTrue("${b.at(b.standing(cancel.noticeId))}.said" !in b.ids())
        b.seen()
        assertTrue("${b.at(now)}.said" in b.ids(), "stands while that notice stands")
        b.tap("${b.at(now)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone at Close")
        b.crashes.none()
    }

    /** Attack: a refusal said under another notice, kept once its notice went, or said by a late answer after a lock. */
    @Test
    fun aRefusalIsSaidUnderItsNoticeOnly() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.calls.answer = VaultActionResult.OUT_OF_SPACE
        b.tap("${b.at(cancel)}.undo")
        assertEquals(listOf(cancel.vaultId), b.calls.cancelled)
        val said = b.line("${b.at(cancel)}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        val r = VaultActionResult.OUT_OF_SPACE
        val want = assertNotNull(IphoneSentences.said(Said(b.m.placeOf(b.api.snapshot), r, assertNotNull(b.m.wordsFor(r))))).shown()
        assertEquals(want, said.text.shown())
        assertEquals(1, b.ids().count { it.endsWith(".said") }, "under its notice only")
        assertTrue(b.ids().none { it == "${b.at(restore)}.said" })
        b.seen()
        assertTrue("${b.at(cancel)}.said" in b.ids(), "stands while its notice stands")

        b.tap("${b.at(cancel)}.close")
        assertTrue(b.ids().none { it.endsWith(".said") }, "gone with its notice")

        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.tap("${b.at(restore)}.undo")
        assertEquals(1, b.calls.restored.size, "the bed: asked")
        b.actions.lock()
        b.seen()
        g.complete(Unit)
        b.unlock()
        assertTrue(b.account().waitingNotices.any { it.vaultId == restore.vaultId }, "the bed: the notice still stands")
        assertTrue(b.ids().none { it.endsWith(".said") }, "a late answer says nothing")
        b.crashes.none()
    }

    /** Attack: the quiet line stands for notices that are drawn, is dropped beside a prompt, or the notices leave Android's order. */
    @Test
    fun theQuietLineStandsOnlyForTheKindsNotDrawn() {
        val b = Bed()
        b.fake.script.nextMoveKeptBeside = FakeScript.KeptBeside(1, 0, 0)
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Solo") })
        b.seen()
        moveEverything(b, "Solo", "Solo 2", false)
        moveEverything(b, "Family", "Family 2", true)
        b.found("Work", null)
        val a = b.account()
        assertTrue(a.movesStoredOutside.isNotEmpty() && a.moveNotes.isNotEmpty() && a.waitingNotices.isNotEmpty(), "the bed: three kinds")
        assertTrue(a.kitAfterMove == null && a.unfinishedMoves.isEmpty() && a.prompts.isEmpty(), "the bed: no other kind")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.ABOVE_MORE !in ids, "no quiet line for these kinds: $ids")
        val stored = ids.indexOfFirst { it.startsWith("vault.above.moveStored.") }
        val noted = ids.indexOfFirst { it.startsWith("vault.above.moveNote.") }
        val waiting = ids.indexOfFirst { it.startsWith("vault.above.waiting.") }
        assertTrue(stored in 0 until noted && noted < waiting && waiting < ids.indexOf(IphoneVaultRows.SEARCH), "stored, notes, then waiting, above the search: $ids")

        // A prompt the section draws: the recovery key changed with no statement the old key signed.
        val server = assertNotNull(b.fake.sessionServer)
        server.kind = io.silencelen.andvari.core.app.ServerKind.PRIVATE_SERVER
        server.recoveryKey = true
        assertNotNull(b.fake.session).account.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
        b.fake.script.recoveryKeyChangesUnsigned()
        b.seen()
        assertTrue(b.account().prompts.any { it is io.silencelen.andvari.core.app.AccountPrompt.RecoveryKeyChanged }, "the bed: a prompt")
        val withPrompt = b.ids()
        assertEquals(0, withPrompt.count { it == IphoneVaultRows.ABOVE_MORE }, "$withPrompt")
        val section = withPrompt.indexOfFirst { it.startsWith(IphoneVaultRows.RECOVERY_KEY_PROMPT) }
        assertTrue(withPrompt.indexOfLast { it.startsWith("vault.above.waiting.") }.let { it >= 0 && it < section }, "the notices before the section: $withPrompt")
        b.crashes.none()
    }

    /** Attack: while one undo runs, another notice's Undo or a stored move's Copy is drawn on, and its tap does nothing and says nothing. */
    @Test
    fun whileOneUndoRunsTheOtherUndoAndTheCopyAreDrawnOff() {
        val b = Bed()
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.createVault("Solo") }, "the bed: a vault to move")
        b.seen()
        moveEverything(b, "Solo", "Solo 2", storedLater = true)
        val (restore, cancel) = b.twoUndos()
        val copyAt = { "vault.above.moveStored.${b.actions.moveStoredNumber(b.account().movesStoredOutside.single())}.copy" }
        val otherUndoAt = { "${b.at(b.notice(cancel.vaultId))}.undo" }
        assertTrue(b.press(copyAt()).enabled && b.press(otherUndoAt()).enabled, "the bed: both on before")
        val g = CompletableDeferred<Unit>()
        b.calls.gate = g
        b.press("${b.at(restore)}.undo").tap.press(emptyMap())
        b.seen()
        assertEquals(listOf(restore.vaultId), b.calls.restored, "the bed: one undo runs")
        for (id in listOf(otherUndoAt(), copyAt())) {
            assertFalse(b.press(id).enabled, "$id: drawn off while one runs")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        assertEquals(emptyList(), b.calls.cancelled, "no other undo")
        assertEquals(0, b.calls.copies, "no copy")
        b.calls.gate = null
        g.complete(Unit)
        b.seen()
        assertTrue(b.press(copyAt()).enabled, "the copy on again once the run ended")
        assertTrue(b.press(otherUndoAt()).enabled, "the other undo on again once the run ended")
        b.crashes.none()
    }

    /** Attack: on the bare list drawn while no content is handed, a notice's Undo or Close is drawn on and acts on nothing. */
    @Test
    fun withNoContentHandedTheNoticesPressesAreDrawnOff() {
        val b = Bed()
        val (restore, cancel) = b.twoUndos()
        b.api.noContent = true
        b.seen()
        assertNull(b.m.content.value, "the bed: no content handed")
        val ids = listOf(restore, cancel).flatMap { n -> listOf("${b.at(b.notice(n.vaultId))}.undo", "${b.at(b.notice(n.vaultId))}.close") }
        for (id in ids) {
            assertFalse(b.press(id).enabled, "$id: drawn off")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        b.nothingCalled("no content handed")
        b.api.noContent = false
        b.seen()
        for (id in listOf(restore, cancel).map { n -> "${b.at(b.notice(n.vaultId))}.undo" }) assertTrue(b.press(id).enabled, "$id: on again")
        b.crashes.none()
    }

    /** The two undos on a member that ask first. */
    private val asking = listOf(WaitingUndo.REMOVE_MEMBER, WaitingUndo.CHANGE_ROLE_BACK)

    /** The notice of [kind] of the two the bed made. */
    private fun pick(kind: WaitingUndo, remove: WaitingNotice, role: WaitingNotice): WaitingNotice =
        if (kind == WaitingUndo.REMOVE_MEMBER) remove else role

    /** Guard: while the engine holds a vault's members list and the Sharing page is not open, the bare list stands with its notices. */
    @Test
    fun aMembersListTheEngineHoldsLeavesTheBareListAndItsNotices() {
        val b = Bed()
        val (_, remove, role) = b.memberUndos()
        assertEquals(VaultActionResult.DONE, await { b.fake.vaults.openMembers(b.row("Family")) }, "the bed: the list opens")
        b.seen()
        assertNotNull(b.account().members, "the bed: the engine holds the list")
        assertFalse(b.m.sharingOnShow(), "the bed: no Sharing page")
        assertTrue(b.m.aboveNoticesAct, "the notices act")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SEARCH in ids, "the bare list: $ids")
        for (n in listOf(remove, role)) assertTrue("${b.at(n)}.line" in ids && "${b.at(n)}.close" in ids, "${n.undo}: the notice: $ids")
        b.crashes.none()
    }

    /** Attack: a removal or a role back acts at the press, before the hold, or on another row than the members list's own. */
    @Test
    fun aMemberUndoAsksFirstAndActsAfterTheHoldOnTheListedRow() {
        for (kind in asking) {
            val b = Bed()
            val (member, remove, role) = b.memberUndos()
            val n = pick(kind, remove, role)
            val other = if (n === remove) role else remove
            val at = b.at(n)
            b.tap("$at.undo")
            b.nothingOnAMember("$kind: the press")
            assertEquals(0, b.calls.memberCalls, "$kind: the engine asked nothing at the press")
            assertTrue(b.asked(n), "$kind: the question: ${b.noticeRows()}")
            assertFalse(b.asked(other), "$kind: under its own notice only")
            val rows = b.noticeRows()
            val mine = rows.indices.filter { rows[it].startsWith("$at.") }
            assertEquals((mine.first()..mine.last()).toList(), mine, "$kind: the question among its notice's rows: $rows")
            val ask = assertIs<IphoneRow.Ask>(b.all().single { it.id == "$at.undo.ask" })
            val label = if (kind == WaitingUndo.REMOVE_MEMBER) IphonePlaceholder.VAULT_REMOVE_MEMBER else IphonePlaceholder.ROLE_CHANGE_CONFIRM
            assertEquals("$at.undo.ask.yes", ask.yes.id)
            assertEquals(if (kind == WaitingUndo.REMOVE_MEMBER) IphonePressStyle.DANGER else IphonePressStyle.SECOND, ask.yes.style, "$kind: the look of the yes")
            assertEquals(IphoneSentences.placeholder(label).shown(), ask.yes.label.shown(), "$kind: the yes as the undo")
            assertEquals("$at.undo.ask.cancel", ask.no.id)
            assertEquals(IphoneText.of(CopyKey.CANCEL).shown(), ask.no.label.shown(), "$kind: Cancel")
            if (kind == WaitingUndo.REMOVE_MEMBER) {
                val who = IphoneSharingRows.personLine(assertNotNull(n.names, "the bed: the member named"))
                assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_REMOVE_MEMBER_ASK, who).shown(), ask.question.shown(), "the question names the person")
                assertEquals(IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING).shown(), b.line("$at.undo.ask.warning").text.shown(), "the engine's warning under it")
                assertEquals(listOf("$at.undo.ask.warning"), ask.body.map { it.id }, "the warning is its only body row")
            } else {
                val back = assertNotNull(n.roleBack)
                val who = IphoneSharingRows.personLine(assertNotNull(n.names, "the bed: the member named"))
                assertEquals(IphoneText.ph(IphonePlaceholder.ROLE_CHANGE_ASK, who, IphoneSharingRows.roleWord(back)).shown(), ask.question.shown(), "the role question")
                val allows = if (back == RoleInVault.WRITER) IphonePlaceholder.ROLE_WRITER_ALLOWS else IphonePlaceholder.ROLE_READER_ALLOWS
                assertEquals(IphoneSentences.placeholder(allows).shown(), b.line("$at.undo.ask.allows").text.shown(), "what the role allows")
            }

            b.tap("$at.undo.ask.yes")
            b.nothingOnAMember("$kind: a yes inside the hold")
            assertEquals(0, b.calls.memberCalls, "$kind: nothing inside the hold")
            assertTrue(b.asked(n), "$kind: the question stays inside the hold")

            b.holdOver()
            b.tap("$at.undo.ask.yes")
            if (kind == WaitingUndo.REMOVE_MEMBER) {
                assertEquals(member.userId, b.calls.removed.single().userId, "the member removed")
                assertEquals(emptyList(), b.calls.roleChanges)
            } else {
                val (row, to) = b.calls.roleChanges.single()
                assertEquals(member.userId, row.userId, "the member's role")
                assertEquals(b.roleBack(n), to, "the role the notice names")
                assertEquals(emptyList(), b.calls.removed)
            }
            assertEquals(listOf<Pair<String?, Boolean>>(n.vaultId to true), b.calls.rowsListed, "$kind: that very row of that vault's members list")
            assertEquals(1, b.calls.opens, "$kind: the list opened for the run")
            assertEquals(1, b.calls.closes, "$kind: and closed after it")
            assertNull(b.account().members, "$kind: no list held after")
            assertTrue(b.ids().none { ".undo.ask" in it }, "$kind: the question went")
            b.crashes.none()
        }
    }

    /** Attack: the removal's question for a notice whose member this device does not know names nobody, or a name of the wrong words. */
    @Test
    fun aRemovalQuestionForAMemberNotCheckedNamesThemAsAPersonNotChecked() {
        val b = Bed()
        b.foundFor("Family", WaitingKind.ADD, "uid-nobody", null, WaitingUndo.REMOVE_MEMBER)
        val n = b.account().waitingNotices.single()
        val at = b.at(n)
        val who = IphoneSharingRows.personLine(assertNotNull(n.names, "the bed: a name for the member"))
        assertEquals(CopyKey.MEMBER_UNVERIFIED.english, who, "the bed: a person who is not checked")
        b.tap("$at.undo")
        val ask = assertIs<IphoneRow.Ask>(b.all().single { it.id == "$at.undo.ask" })
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_REMOVE_MEMBER_ASK, CopyKey.MEMBER_UNVERIFIED.english).shown(), ask.question.shown())
        val warning = assertIs<IphoneRow.Line>(ask.body.single())
        assertEquals("$at.undo.ask.warning", warning.id)
        assertEquals(IphoneLineLook.PLAIN, warning.look)
        assertEquals(IphoneText.of(CopyKey.REMOVE_MEMBER_WARNING).shown(), warning.text.shown())
        assertTrue(ask.question.shown() != warning.text.shown(), "the question is not the warning")
        b.crashes.none()
    }

    /** A way the model itself hides the list and comes back. */
    private class Away(val what: String, val away: (Bed) -> Unit, val back: (Bed) -> Unit)

    /** Attack: the question outlives the model's own act that hides the list, and its kept yes acts on return; no snapshot is handed between. */
    @Test
    fun aMemberUndoQuestionGoesWhenTheModelHidesTheList() {
        val routes = listOf(
            Away("item", { b -> b.actions.openItem(b.anItem()) }, { it.actions.closeItem() }),
            Away("settings", { it.actions.openSettings() }, { it.actions.closeSettings() }),
            Away("lock", { it.actions.lock() }, { it.unlock() }),
            Away("went away", { it.m.wentAway() }, { it.m.returnedToForeground() }),
        )
        assertTrue(routes.size < 10, "the bed: a bounded walk")
        for (r in routes) {
            for (kind in asking) {
                val b = Bed()
                val (_, remove, role) = b.memberUndos()
                if (r.what == "item") b.anItem()
                val n = pick(kind, remove, role)
                b.tap("${b.at(n)}.undo")
                assertTrue(b.asked(n), "${r.what} $kind: the bed: the question stands")
                val kept = b.press("${b.at(n)}.undo.ask.yes")
                r.away(b)
                r.back(b)
                b.holdOver()
                val now = b.standing(n.noticeId)
                assertTrue("${b.at(now)}.undo" in b.ids(), "${r.what} $kind: the undo again: ${b.noticeRows()}")
                assertFalse(b.asked(now), "${r.what} $kind: no question on return")
                kept.tap.press(emptyMap())
                b.seen()
                b.nothingOnAMember("${r.what} $kind: a kept yes")
                assertEquals(0, b.calls.memberCalls, "${r.what} $kind: the engine asked nothing")
                b.crashes.none()
            }
        }
    }

    /** Attack: the question outlives its notice, closed, gone from a snapshot, or handed anew with another undo. */
    @Test
    fun aMemberUndoQuestionGoesWithItsNotice() {
        val ways = listOf<Pair<String, (Bed, WaitingNotice) -> Unit>>(
            "its close" to { b, n -> b.tap("${b.at(n)}.close") },
            "a snapshot without it" to { b, n ->
                (b.fake.vaults as WaitingChanges).dismissWaitingNotice(n)
                b.seen()
            },
            "another undo" to { b, n -> b.otherUndo(n) },
        )
        assertTrue(ways.size < 10, "the bed: a bounded walk")
        for ((what, go) in ways) {
            for (kind in asking) {
                val b = Bed()
                val (_, remove, role) = b.memberUndos()
                val n = pick(kind, remove, role)
                b.tap("${b.at(n)}.undo")
                assertTrue(b.asked(n), "$what $kind: the bed: the question stands")
                val kept = b.press("${b.at(n)}.undo.ask.yes")
                val number = b.actions.waitingNoticeNumber(n)
                go(b, n)
                b.holdOver()
                assertTrue(b.ids().none { ".undo.ask" in it }, "$what $kind: no question: ${b.noticeRows()}")
                kept.tap.press(emptyMap())
                b.actions.undoWaitingNotice(number) {}
                b.seen()
                assertEquals(emptyList(), b.calls.removed, "$what $kind: no removal")
                assertEquals(emptyList(), b.calls.roleChanges, "$what $kind: no role change")
                assertEquals(0, b.calls.opens, "$what $kind: no list opened")
                b.crashes.none()
            }
        }
    }

    /** Attack: the run leaves open a list it opened, closes a list that stood before or that the Sharing page shows, or acts after a refused open. */
    @Test
    fun theRunClosesOnlyTheMembersListItOpened() {
        for (kind in asking) {
            // Not open before, the act refused: opened, closed after, the refusal said.
            val refused = Bed()
            val (_, r1, o1) = refused.memberUndos()
            val n1 = pick(kind, r1, o1)
            refused.calls.memberAnswer = VaultActionResult.OUT_OF_SPACE
            refused.yes(n1)
            assertEquals(1, refused.calls.removed.size + refused.calls.roleChanges.size, "$kind: the bed: asked")
            assertEquals(1, refused.calls.opens, "$kind refused: opened")
            assertEquals(1, refused.calls.closes, "$kind refused: closed after")
            assertNull(refused.account().members, "$kind refused: no list held")
            assertEquals(IphoneLineLook.ERROR, refused.line("${refused.at(refused.standing(n1.noticeId))}.said").look, "$kind refused: said")
            refused.crashes.none()

            // Open before for this vault: used, not closed.
            val before = Bed()
            val (_, r2, o2) = before.memberUndos()
            val n2 = pick(kind, r2, o2)
            assertEquals(VaultActionResult.DONE, await { before.fake.vaults.openMembers(before.row("Family")) }, "the bed: the list opens")
            before.seen()
            before.yes(n2)
            assertEquals(1, before.calls.removed.size + before.calls.roleChanges.size, "$kind before: asked once")
            assertEquals(listOf<Pair<String?, Boolean>>(n2.vaultId to true), before.calls.rowsListed, "$kind before: the list's own row")
            assertEquals(0, before.calls.opens, "$kind before: not opened again")
            assertEquals(0, before.calls.closes, "$kind before: not closed")
            assertNotNull(before.account().members, "$kind before: the list stays")
            before.crashes.none()

            // The open refused: said, nothing sent, nothing closed.
            val shut = Bed()
            val (_, r3, o3) = shut.memberUndos()
            val n3 = pick(kind, r3, o3)
            shut.calls.openAnswer = VaultActionResult.OUT_OF_SPACE
            shut.yes(n3)
            assertEquals(1, shut.calls.opens, "$kind shut: the open asked")
            assertEquals(emptyList(), shut.calls.removed, "$kind shut: no removal")
            assertEquals(emptyList(), shut.calls.roleChanges, "$kind shut: no role change")
            assertEquals(0, shut.calls.closes, "$kind shut: nothing closed")
            assertEquals(IphoneLineLook.ERROR, shut.line("${shut.at(shut.standing(n3.noticeId))}.said").look, "$kind shut: said")
            shut.crashes.none()

            // The Sharing page opened while the run is out: the list it shows is not closed.
            val sharing = Bed()
            val (_, r4, o4) = sharing.memberUndos()
            val n4 = pick(kind, r4, o4)
            val g = CompletableDeferred<Unit>()
            sharing.calls.memberGate = g
            sharing.yes(n4)
            assertEquals(1, sharing.calls.removed.size + sharing.calls.roleChanges.size, "$kind sharing: the bed: the run is out")
            sharing.actions.openSharing()
            sharing.seen()
            assertTrue(sharing.m.sharingOnShow(), "$kind sharing: the bed: the Sharing page")
            sharing.calls.memberGate = null
            g.complete(Unit)
            sharing.seen()
            assertEquals(0, sharing.calls.closes, "$kind sharing: not closed")
            assertNotNull(sharing.account().members, "$kind sharing: the list stays")
            sharing.crashes.none()
        }
    }

    /** Attack: an undo on a member the vault's list does not hold sends something, or says nothing. */
    @Test
    fun aMemberNotListedIsSaidAndNothingIsSent() {
        val b = Bed()
        b.foundFor("Family", WaitingKind.ADD, "k9-not-listed", null, WaitingUndo.REMOVE_MEMBER)
        val n = b.account().waitingNotices.single { it.undo == WaitingUndo.REMOVE_MEMBER }
        b.yes(n)
        assertEquals(emptyList(), b.calls.removed, "no removal")
        assertEquals(1, b.calls.opens, "the list opened")
        assertEquals(1, b.calls.closes, "and closed")
        val said = b.line("${b.at(b.standing(n.noticeId))}.said")
        assertEquals(IphoneLineLook.ERROR, said.look)
        assertEquals(IphoneText.ph(IphonePlaceholder.WAITING_UNDO_MEMBER_NOT_LISTED).shown(), said.text.shown())
        b.crashes.none()

        val c = Bed()
        val (member, _, role) = c.memberUndos()
        assertEquals(VaultActionResult.DONE, await { c.fake.vaults.openMembers(c.row("Family")) }, "the bed: the list opens")
        val row = assertNotNull(c.account().members).members.first { it.userId == member.userId }
        assertEquals(VaultActionResult.DONE, await { c.fake.vaults.removeMember(row) }, "the bed: the member removed since")
        c.fake.vaults.closeMembers()
        c.seen()
        val r = c.standing(role.noticeId)
        assertEquals(WaitingUndo.CHANGE_ROLE_BACK, r.undo, "the bed: the role back still offered")
        c.yes(r)
        assertEquals(emptyList(), c.calls.roleChanges, "no role change")
        val roleSaid = c.line("${c.at(c.standing(r.noticeId))}.said")
        assertEquals(IphoneText.ph(IphonePlaceholder.WAITING_UNDO_MEMBER_NOT_LISTED).shown(), roleSaid.text.shown())
        c.crashes.none()
    }

    /** Attack: while a member's undo runs, another undo, a close or another notice's question acts. */
    @Test
    fun oneMemberUndoRunsAtATime() {
        val b = Bed()
        val (_, remove, role) = b.memberUndos()
        val g = CompletableDeferred<Unit>()
        b.calls.memberGate = g
        b.yes(remove)
        assertEquals(1, b.calls.removed.size, "the bed: one runs")
        val ids = listOf("${b.at(remove)}.undo", "${b.at(remove)}.close", "${b.at(role)}.undo", "${b.at(role)}.close")
        for (id in ids) {
            assertFalse(b.press(id).enabled, "$id: drawn off while one runs")
            b.press(id).tap.press(emptyMap())
        }
        b.seen()
        assertTrue(b.ids().none { ".undo.ask" in it }, "no question while one runs")
        b.holdOver()
        b.actions.undoWaitingNotice(b.actions.waitingNoticeNumber(role)) {}
        b.seen()
        assertEquals(0, b.calls.dismissals, "no close")
        assertEquals(emptyList(), b.calls.roleChanges, "no other undo")
        b.calls.memberGate = null
        g.complete(Unit)
        b.seen()
        assertEquals(1, b.calls.removed.size, "the one run, once")
        b.crashes.none()
    }

    /** Attack: a second notice's question leaves the first one's yes able to act. */
    @Test
    fun anotherNoticesQuestionReplacesTheFirst() {
        val b = Bed()
        val (_, remove, role) = b.memberUndos()
        b.tap("${b.at(remove)}.undo")
        val keptFirst = b.press("${b.at(remove)}.undo.ask.yes")
        b.tap("${b.at(role)}.undo")
        assertTrue(b.asked(role), "the second question")
        assertFalse(b.asked(remove), "the first went")
        b.holdOver()
        keptFirst.tap.press(emptyMap())
        b.seen()
        assertEquals(emptyList(), b.calls.removed, "the first's kept yes removes nothing")
        b.tap("${b.at(role)}.undo.ask.yes")
        assertEquals(1, b.calls.roleChanges.size, "the second's yes")
        assertEquals(emptyList(), b.calls.removed)
        b.crashes.none()
    }

    /** Attack: the member undos' press and question act while the Sharing page shows another vault's members. */
    @Test
    fun aMemberUndoDoesNothingOnTheSharingPageShowingAnotherVault() {
        for (kind in asking) {
            val b = Bed()
            val (_, remove, role) = b.memberUndos()
            val n = pick(kind, remove, role)
            val number = b.actions.waitingNoticeNumber(n)
            b.tap("${b.at(n)}.undo")
            assertTrue(b.asked(n), "$kind: the bed: the question stands")
            b.actions.openSharing()
            b.seen()
            val work = b.row("Work").vaultId
            assertEquals(VaultActionResult.DONE, await { b.fake.vaults.openMembers(b.row("Work")) }, "$kind: the bed: the other list")
            b.seen()
            assertTrue(b.m.sharingOnShow(), "$kind: the bed: the Sharing page")
            assertEquals(work, b.account().members?.vault?.vaultId, "$kind: the bed: the page shows that list")
            assertFalse(b.press("${b.at(n)}.undo").enabled, "$kind: the press drawn off")
            b.actions.askWaitingUndo(number)
            b.seen()
            assertTrue(b.ids().none { ".undo.ask" in it }, "$kind: a direct ask opens nothing")
            b.holdOver()
            b.actions.confirmWaitingUndo(number) {}
            b.seen()
            b.nothingOnAMember("$kind: a direct yes")
            assertEquals(0, b.calls.memberCalls, "$kind: the engine asked nothing")
            assertEquals(0, b.calls.opens, "$kind: no list opened")
            assertEquals(0, b.calls.closes, "$kind: no list closed")
            assertEquals(work, b.account().members?.vault?.vaultId, "$kind: the page's list as it was")
            b.crashes.none()
        }
    }

    /** A page that is not the bare vault list, opened by the model. */
    private class Page(val what: String, val open: (Bed) -> Unit)

    /** Attack: the member undos' press is drawn on and asks on any page but the bare list. */
    @Test
    fun aMemberUndoIsDrawnOnAndAsksOnTheBareListOnly() {
        val pages = listOf(
            Page("item") { b -> b.actions.openItem(b.anItem()) },
            Page("new item") { b ->
                b.actions.openAddingItem("note")
                assertNotNull(b.m.addingItem, "the bed: the editor opened")
            },
            Page("trash") { b -> b.actions.openTrash {} },
            Page("settings") { b -> b.actions.openSettings() },
            Page("health") { b -> b.actions.openHealth() },
            Page("import") { b -> b.actions.openImportSource() },
            Page("export") { b ->
                b.actions.openSettings()
                b.seen()
                b.actions.openExport(ExportKind.CSV) {}
                b.seen()
                assertNotNull(b.m.contentState.value?.exporting, "the bed: the export opened")
            },
        )
        assertTrue(pages.size < 10, "the bed: a bounded walk")
        for (p in pages) {
            for (kind in asking) {
                val b = Bed()
                val (_, remove, role) = b.memberUndos()
                val n = pick(kind, remove, role)
                val number = b.actions.waitingNoticeNumber(n)
                val bare = b.press("${b.at(n)}.undo")
                assertTrue(bare.enabled, "${p.what} $kind: drawn on the bare list")
                b.tap(bare.id)
                assertTrue(b.asked(n), "${p.what} $kind: asks on the bare list")
                b.tap("${b.at(n)}.undo.ask.cancel")
                assertFalse(b.asked(n), "${p.what} $kind: the bed: the question went")

                p.open(b)
                b.seen()
                val drawn = b.all().firstOrNull { it.id == "${b.at(n)}.undo" } as? IphoneRow.Press
                assertTrue(drawn == null || !drawn.enabled, "${p.what} $kind: drawn off")
                b.actions.askWaitingUndo(number)
                b.seen()
                assertFalse(b.m.waitingUndoAsked(b.standing(n.noticeId)), "${p.what} $kind: a direct ask opens nothing")
                assertEquals(0, b.calls.memberCalls, "${p.what} $kind: the engine asked nothing")
                b.crashes.none()
            }
        }
    }

    /** Attack: the question outlives a page the model opened over the list, and its kept yes acts on return; no snapshot is handed between. */
    @Test
    fun aMemberUndoQuestionGoesWhenAnotherPageIsOpenedOverTheList() {
        val routes = listOf(
            Away("sharing", { it.actions.openSharing() }, { it.actions.closeSharing() }),
            Away("health", { it.actions.openHealth() }, { it.actions.closeHealth() }),
            Away("import", { it.actions.openImportSource() }, { it.actions.closeImportSource() }),
            Away("trash", { it.actions.openTrash {} }, { it.actions.closeTrash() }),
            Away("new item", { b ->
                b.actions.openAddingItem("note")
                assertNotNull(b.m.addingItem, "the bed: the editor opened")
            }, { b ->
                b.m.addingItem?.let { a ->
                    b.actions.askLeaveAddingItem(a.number)
                    b.actions.leaveAddingItem(a.number)
                }
            }),
        )
        assertTrue(routes.size < 10, "the bed: a bounded walk")
        for (r in routes) {
            for (kind in asking) {
                val b = Bed()
                val (_, remove, role) = b.memberUndos()
                val n = pick(kind, remove, role)
                b.tap("${b.at(n)}.undo")
                assertTrue(b.asked(n), "${r.what} $kind: the bed: the question stands")
                val kept = b.press("${b.at(n)}.undo.ask.yes")
                r.away(b)
                r.back(b)
                assertNull(b.m.addingItem, "${r.what} $kind: the bed: back on the list")
                b.holdOver()
                val now = b.standing(n.noticeId)
                assertTrue("${b.at(now)}.undo" in b.ids(), "${r.what} $kind: the undo again: ${b.noticeRows()}")
                assertFalse(b.asked(now), "${r.what} $kind: no question on return")
                kept.tap.press(emptyMap())
                b.seen()
                b.nothingOnAMember("${r.what} $kind: a kept yes")
                assertEquals(0, b.calls.memberCalls, "${r.what} $kind: the engine asked nothing")
                b.crashes.none()
            }
        }
    }

    /** Attack: the app goes to the background with no earlier step away, and the question and its kept yes survive the return. */
    @Test
    fun aMemberUndoQuestionGoesWhenTheAppIsBackgrounded() {
        for (kind in asking) {
            val b = Bed()
            val (_, remove, role) = b.memberUndos()
            val n = pick(kind, remove, role)
            b.tap("${b.at(n)}.undo")
            assertTrue(b.asked(n), "$kind: the bed: the question stands")
            val kept = b.press("${b.at(n)}.undo.ask.yes")
            b.m.backgrounded()
            b.m.returnedToForeground()
            b.holdOver()
            if (b.api.snapshot.phase != AppPhase.UNLOCKED) b.unlock()
            assertFalse(b.m.waitingUndoAsked(b.standing(n.noticeId)), "$kind: no question on return")
            assertFalse(b.asked(b.standing(n.noticeId)), "$kind: none drawn on return")
            kept.tap.press(emptyMap())
            b.seen()
            b.nothingOnAMember("$kind: a kept yes")
            assertEquals(0, b.calls.memberCalls, "$kind: the engine asked nothing")
            b.crashes.none()
        }
    }

    /** The finding of [n] handed anew with the same id and undo; each of member, vault and role is replaced where given. */
    private fun Bed.renew(n: WaitingNotice, memberId: String? = null, vaultId: String? = null, flipRole: Boolean = false) {
        val found = fake.shared.foundOf(assertNotNull(fake.session, "the bed: a session"))
        val i = found.indexOfFirst { it.id == n.noticeId }
        assertTrue(i >= 0, "the bed: the finding")
        val f = found[i]
        val role = if (flipRole) (if (f.roleBack == RoleInVault.READER) RoleInVault.WRITER else RoleInVault.READER) else f.roleBack
        found[i] = FakeWaitingFinding(f.id, vaultId ?: f.vaultId, f.kind, memberId ?: f.memberId, f.key, f.undo, role)
        fake.publish()
        seen()
        assertEquals(n.undo, standing(n.noticeId).undo, "the bed: the same id and undo")
    }

    /** Attack: a notice with the same id and undo but another member, vault or role keeps the question, and the kept yes follows it. */
    @Test
    fun aMemberUndoQuestionGoesWhenTheNoticeNamesSomethingElse() {
        class Change(val what: String, val onlyFor: WaitingUndo?, val make: (Bed, WaitingNotice) -> Unit)
        val changes = listOf(
            Change("another member", null) { b, n -> b.renew(n, memberId = "k9-someone-else") },
            Change("another vault", null) { b, n -> b.renew(n, vaultId = b.row("Work").vaultId) },
            Change("another role", WaitingUndo.CHANGE_ROLE_BACK) { b, n -> b.renew(n, flipRole = true) },
        )
        assertTrue(changes.size < 10, "the bed: a bounded walk")
        for (c in changes) {
            for (kind in asking) {
                if (c.onlyFor != null && c.onlyFor != kind) continue
                val b = Bed()
                val (_, remove, role) = b.memberUndos()
                val n = pick(kind, remove, role)
                b.tap("${b.at(n)}.undo")
                assertTrue(b.asked(n), "${c.what} $kind: the bed: the question stands")
                val kept = b.press("${b.at(n)}.undo.ask.yes")
                c.make(b, n)
                b.holdOver()
                val now = b.standing(n.noticeId)
                assertFalse(b.asked(now), "${c.what} $kind: the question closed")
                kept.tap.press(emptyMap())
                b.seen()
                b.nothingOnAMember("${c.what} $kind: a kept yes")
                assertEquals(0, b.calls.memberCalls, "${c.what} $kind: the engine asked nothing")
                assertEquals(0, b.calls.opens, "${c.what} $kind: no list opened")
                b.crashes.none()
            }
        }
    }

    /** Guard: a notice object renewed with the same id, member, vault and role keeps the question. */
    @Test
    fun aMemberUndoQuestionStaysForARenewedNoticeThatNamesTheSame() {
        for (kind in asking) {
            val b = Bed()
            val (member, remove, role) = b.memberUndos()
            val n = pick(kind, remove, role)
            b.tap("${b.at(n)}.undo")
            assertTrue(b.asked(n), "$kind: the bed: the question stands")
            b.renew(n)
            val now = b.standing(n.noticeId)
            assertTrue(b.asked(now), "$kind: the question stays")
            b.holdOver()
            b.tap("${b.at(now)}.undo.ask.yes")
            val sent = if (kind == WaitingUndo.REMOVE_MEMBER) b.calls.removed.map { it.userId } else b.calls.roleChanges.map { it.first.userId }
            assertEquals(listOf(member.userId), sent, "$kind: the yes acts on the member")
            b.crashes.none()
        }
    }

    /** A "Move everything" of the vault [name] into [into], as the bed of the move notices runs one. */
    private fun moveEverything(b: Bed, name: String, into: String, storedLater: Boolean) {
        val v = b.fake.vaults
        b.fake.script.moveDeleteUnanswered = storedLater
        assertEquals(VaultActionResult.DONE, await { v.openMoveEverything(b.row(name)) }, "the bed: the move opens")
        val cannot = assertNotNull(b.account().moving).members.firstOrNull { !it.canBeAdded }?.userId
        if (cannot != null) {
            v.closeMoveEverything()
            assertEquals(VaultActionResult.DONE, await { v.openMembers(b.row(name)) })
            assertEquals(VaultActionResult.DONE, await { v.openMoveEverythingRemoving(assertNotNull(b.account().members).members.first { it.userId == cannot }) })
            v.closeMembers()
        }
        val want = if (storedLater) VaultActionResult.SENT_PENDING else VaultActionResult.DONE
        assertEquals(want, await { v.moveEverything(assertNotNull(b.account().moving), into) }, "the bed: the move ran")
        v.closeMoveEverything()
        if (storedLater) assertTrue(b.fake.script.serverStoresMoveDeleteLater(added = 2, changed = 1), "the bed: stored outside")
        b.fake.script.moveDeleteUnanswered = false
        b.seen()
    }
}
