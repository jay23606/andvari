package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.MembersScreen
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.SharedVaultRow
import io.silencelen.andvari.core.app.SharedVaultsApi
import io.silencelen.andvari.core.app.UncomparedShareWarning
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.WaitingChanges
import io.silencelen.andvari.core.app.WaitingKind
import io.silencelen.andvari.core.app.WaitingNotice
import io.silencelen.andvari.core.app.WaitingUndo
import io.silencelen.andvari.core.app.await
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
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

/** The undo that shares a vault again with a member whose removal was found made after all, above the iPhone's vault list. */
class IphoneAboveWaitingShareAgainTest {
    /** The fake's shared vaults, counting what the undo asks; an addition may wait on a gate or be given an answer. */
    private class Vaults(val inner: SharedVaultsApi, val look: () -> Unit) : SharedVaultsApi by inner, WaitingChanges by (inner as WaitingChanges) {
        var opens = 0
        var closes = 0
        val adds = ArrayList<Triple<String, String, MemberRole>>()
        var confirms = 0
        var cancels = 0
        var restores = 0
        var offerCancels = 0
        var addGate: CompletableDeferred<Unit>? = null
        var addAnswer: VaultActionResult? = null

        override suspend fun openMembers(vault: SharedVaultRow): VaultActionResult {
            opens++
            return inner.openMembers(vault).also { look() }
        }

        override fun closeMembers() {
            look()
            closes++
            inner.closeMembers()
            look()
        }

        override suspend fun addMember(screen: MembersScreen, contact: ContactRow, role: MemberRole): VaultActionResult {
            adds += Triple(screen.vault.vaultId, contact.userId, role)
            look()
            addGate?.await()
            addAnswer?.let { return it }
            return inner.addMember(screen, contact, role).also { look() }
        }

        override suspend fun confirmUncomparedShare(warning: UncomparedShareWarning): VaultActionResult {
            confirms++
            return inner.confirmUncomparedShare(warning)
        }

        override fun cancelUncomparedShare(warning: UncomparedShareWarning) {
            cancels++
            inner.cancelUncomparedShare(warning)
        }

        override suspend fun restoreVault(vault: SharedVaultRow): VaultActionResult {
            restores++
            return inner.restoreVault(vault)
        }

        override suspend fun cancelOffer(vault: SharedVaultRow): VaultActionResult {
            offerCancels++
            return inner.cancelOffer(vault)
        }
    }

    /** The fake's contacts, counting opens and closes. */
    private class Contacts(val inner: ContactsApi, val look: () -> Unit) : ContactsApi by inner {
        var opens = 0
        var closes = 0

        /** Run once, just before the next close of the contacts. */
        var beforeClose: (() -> Unit)? = null

        override suspend fun openContacts(): PlainResult {
            opens++
            return inner.openContacts().also { look() }
        }

        override fun closeContacts() {
            beforeClose?.let { hook ->
                beforeClose = null
                hook()
            }
            look()
            closes++
            inner.closeContacts()
            look()
        }
    }

    private class Counts(val fake: io.silencelen.andvari.core.app.fake.FakeAppApi) : AppApi by fake {
        /** While set, each snapshot read notes whether the account's screens hide the vault's list pages. */
        var watching = false
        val hidden = ArrayList<Boolean>()

        fun note(s: AppSnapshot) {
            if (watching) s.account?.let { hidden += IphoneVaultRows.accountScreenStands(it) }
        }

        val counted = Vaults(fake.vaults) { note(fake.snapshot) }
        val people = Contacts(fake.contacts) { note(fake.snapshot) }
        override val vaults: SharedVaultsApi = counted
        override val contacts: ContactsApi = people
        override val snapshot: AppSnapshot get() = fake.snapshot.also { note(it) }
    }

    private class Bed {
        val crashes = Crashes()
        val fake = fake(FakeScene.VAULTS)
        val api = Counts(fake)
        var now = 1_000L
        val m = model(api, crashes, { now })
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions = screens.actions
        val calls get() = api.counted
        val people get() = api.people

        fun seen() = m.onSnapshot(api.snapshot)
        fun account() = assertNotNull(fake.snapshot.account, "the bed: signed in")
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == id }, id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == id }, id)
        fun row(name: String): SharedVaultRow = account().vaults.first { it.name == name }
        fun at(n: WaitingNotice): String = "vault.above.waiting.${actions.waitingNoticeNumber(n)}"
        fun standing(noticeId: String): WaitingNotice = account().waitingNotices.single { it.noticeId == noticeId }
        fun number(n: WaitingNotice): Long = actions.waitingNoticeNumber(n)

        fun holdOver() {
            now += IphoneTrustModel.SIGN_OUT_SECOND_YES_HOLD_MS + 1
        }

        /** The press pressed with no snapshot handed afterwards by the case. */
        fun pressOnly(id: String) {
            press(id).tap.press(emptyMap())
        }

        /**
         * A contact member of Family removed through the fake alone, with the codes compared or not, and the notice that
         * offers to share Family with them again. Nothing of the engine is left open.
         */
        fun removedContact(compared: Boolean): Pair<String, WaitingNotice> {
            assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row("Family")) }, "the bed: members open")
            val member = assertNotNull(account().members).members.first { it.who is io.silencelen.andvari.core.app.PersonName.Contact && it.role != RoleInVault.OWNER }
            val s = assertNotNull(fake.session, "the bed: a session")
            val c = s.account.contacts.first { it.userId == member.userId }
            c.compared = compared
            s.currentContacts.add(member.userId)
            assertEquals(VaultActionResult.DONE, await { fake.vaults.removeMember(member) }, "the bed: removed")
            fake.vaults.closeMembers()
            seen()
            assertTrue(fake.script.changeWaits("Family", WaitingKind.REMOVE, memberId = member.userId, role = null), "the bed: a change waits")
            assertTrue(fake.script.waitingFound("Family", CopyKey.WAITING_FOUND_MADE_AFTER_ALL, WaitingUndo.ADD_MEMBER), "the bed: found")
            seen()
            val n = account().waitingNotices.single { it.undo == WaitingUndo.ADD_MEMBER }
            assertEquals(member.userId, n.memberId, "the bed: the notice names the member")
            assertNull(account().members, "the bed: no members list")
            assertNull(account().contacts, "the bed: no contacts")
            assertNull(account().shareWarning, "the bed: no warning")
            return member.userId to n
        }

        /** The role [userId] holds in Family, read through the fake alone; null where they are no member. */
        fun roleInFamily(userId: String): RoleInVault? {
            assertNull(account().members, "the bed: no members list before the look")
            assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row("Family")) }, "the bed: members open")
            val role = assertNotNull(account().members).members.firstOrNull { it.userId == userId }?.role
            fake.vaults.closeMembers()
            seen()
            return role
        }

        fun tap(id: String) {
            pressOnly(id)
            seen()
        }

        fun membersPress(vaultId: String): String = ids().single { it.endsWith(".${IphoneSharingRows.MEMBERS}") && it.contains(vaultId) }

        /** The run ends with the Sharing page in front over contacts that stood; its warning is cancelled on the page. */
        fun runEndsOnThePage() {
            val (_, n) = removedContact(compared = false)
            assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row("Work")) }, "the bed: Work's members")
            await { fake.contacts.openContacts() }
            seen()
            pressOnly("${at(n)}.undo")
            val w = assertNotNull(account().shareWarning, "the bed: the warning")
            assertTrue(m.sharingOnShow(), "the bed: the page in front")
            assertEquals("Family", account().members?.vault?.name, "the bed: Family's members")
            assertNotNull(account().contacts, "the bed: the contacts that stood")
            tap("${IphoneSharingRows.WARNING_CANCEL}.${actions.warningNumber(w)}")
            assertNull(account().shareWarning, "the bed: cancelled")
        }

        /** On the page: a members list opened by its press, then the press that opens the contacts. */
        fun openMembersAndAdd() {
            val vault = row("Family").vaultId
            tap(membersPress(vault))
            assertEquals(vault, account().members?.vault?.vaultId, "the bed: the members opened by the page")
            assertTrue(IphoneSharingRows.MEMBERS_ADD in ids(), "the bed: the add press is drawn")
            tap(IphoneSharingRows.MEMBERS_ADD)
            assertNotNull(account().contacts, "the bed: the contacts opened by the page")
        }

        fun nothingOpenedStands(what: String) {
            assertNull(account().members, "$what: no members list")
            assertNull(account().contacts, "$what: no contacts")
        }

        /** The finding of [n] handed anew with the same id; the member replaced where given. */
        fun renew(n: WaitingNotice, memberId: String? = null) {
            val found = fake.shared.foundOf(assertNotNull(fake.session, "the bed: a session"))
            val i = found.indexOfFirst { it.id == n.noticeId }
            assertTrue(i >= 0, "the bed: the finding")
            val f = found[i]
            found[i] = FakeWaitingFinding(f.id, f.vaultId, f.kind, memberId ?: f.memberId, f.key, f.undo, f.roleBack)
            fake.publish()
            assertEquals(n.undo, standing(n.noticeId).undo, "the bed: the same id and undo")
        }
    }

    @Test
    fun aComparedContactIsSharedWithAsAReaderAndNothingStaysOpen() {
        val b = Bed()
        val (userId, n) = b.removedContact(compared = true)
        val press = b.press("${b.at(n)}.undo")
        assertTrue(press.enabled, "drawn on")
        val names = assertNotNull(n.names, "the bed: the notice names the person")
        assertEquals(IphoneText.ph(IphonePlaceholder.VAULT_ADD_THIS_PERSON, IphoneSharingRows.personLine(names)).shown(), press.label.shown(), "Android's label")
        b.pressOnly(press.id)
        b.seen()
        assertEquals(listOf(Triple(b.row("Family").vaultId, userId, MemberRole.READER)), b.calls.adds, "one addition as a reader")
        b.nothingOpenedStands("after the run")
        assertEquals(1, b.calls.closes, "the members list it opened is closed")
        assertEquals(1, b.people.closes, "the contacts it opened are closed")
        assertFalse(b.m.sharingOnShow(), "the list stays")
        assertTrue(IphoneVaultRows.SEARCH in b.ids(), "the list is drawn")
        assertTrue(b.ids().none { it == "${b.at(n)}.said" }, "nothing said")
        assertEquals(RoleInVault.READER, b.roleInFamily(userId), "shared as a reader")
        b.crashes.none()
    }

    @Test
    fun anUncomparedContactBringsTheWarningOnTheSharingPage() {
        for (share in listOf(false, true)) {
            val b = Bed()
            val (userId, n) = b.removedContact(compared = false)
            b.pressOnly("${b.at(n)}.undo")
            val family = b.row("Family")
            val w = assertNotNull(b.account().shareWarning, "$share: the warning stands")
            assertEquals(family.vaultId, w.vaultId, "$share: the vault")
            assertEquals(userId, w.userId, "$share: the person")
            assertEquals(MemberRole.READER, w.role, "$share: the role")
            assertTrue(b.m.sharingOnShow(), "$share: the Sharing page in front")
            assertEquals(family.vaultId, b.account().members?.vault?.vaultId, "$share: the members list stays open")
            assertNull(b.account().contacts, "$share: the contacts closed")
            assertEquals(0, b.calls.closes, "$share: nothing closed of the members")
            val ids = b.ids()
            assertTrue(IphoneSharingRows.WARNING_LINE in ids && IphoneSharingRows.WARNING_WHO in ids, "$share: the warning drawn: $ids")
            val who = b.line(IphoneSharingRows.WARNING_WHO).text.shown()
            assertTrue(family.name?.let { who.contains(it) } != false && who.contains(w.label), "$share: the vault and the person named")
            val number = b.actions.warningNumber(w)
            if (!share) {
                b.press("${IphoneSharingRows.WARNING_CANCEL}.$number").tap.press(emptyMap())
                b.seen()
                assertNull(b.account().shareWarning, "cancel drops it")
                assertEquals(0, b.calls.confirms, "nothing shared")
                b.actions.closeSharing()
                b.seen()
                assertNull(b.roleInFamily(userId), "not a member")
            } else {
                b.holdOver()
                b.press("${IphoneSharingRows.WARNING_SHARE}.$number").tap.press(emptyMap())
                b.seen()
                assertEquals(1, b.calls.confirms, "share now asked")
                assertNull(b.account().shareWarning, "the warning went")
                assertEquals(RoleInVault.READER, b.account().members?.members?.firstOrNull { it.userId == userId }?.role, "shared as a reader")
            }
            b.crashes.none()
        }
    }

    @Test
    fun aWarningThatCannotBeShownIsCancelled() {
        val ways = listOf<Pair<String, (Bed) -> Unit>>(
            "settings" to { b -> b.actions.openSettings() },
            "away" to { b -> b.m.wentAway() },
            "background" to { b -> b.m.backgrounded() },
        )
        assertTrue(ways.size < 10, "the bed: a bounded walk")
        for ((what, way) in ways) {
            val b = Bed()
            val (userId, n) = b.removedContact(compared = false)
            val gate = CompletableDeferred<Unit>()
            b.calls.addGate = gate
            b.pressOnly("${b.at(n)}.undo")
            assertEquals(1, b.calls.adds.size, "$what: the bed: the addition asked")
            way(b)
            gate.complete(Unit)
            // A lock leaves no account on show: nothing of it can stand then.
            val a = b.fake.snapshot.account
            assertNull(a?.shareWarning, "$what: no warning stands")
            assertNull(a?.members, "$what: no members list")
            assertNull(a?.contacts, "$what: no contacts")
            assertFalse(b.m.sharingOnShow(), "$what: no Sharing page")
            assertEquals(0, b.calls.confirms, "$what: nothing confirmed")
            when (what) {
                "settings" -> {
                    assertNotNull(b.m.waitingNoticeSaid(b.standing(n.noticeId)), "$what: said under the notice")
                    b.actions.closeSettings()
                }
                "away" -> {
                    assertNotNull(b.m.waitingNoticeSaid(b.standing(n.noticeId)), "$what: said under the notice")
                    b.m.returnedToForeground()
                }
                else -> {
                    b.m.returnedToForeground()
                    if (b.fake.snapshot.phase != AppPhase.UNLOCKED) {
                        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
                    }
                    b.seen()
                    assertNull(b.m.waitingNoticeSaid(b.standing(n.noticeId)), "$what: a lock says nothing under the notice")
                }
            }
            b.seen()
            b.nothingOpenedStands("$what, back")
            assertNull(b.roleInFamily(userId), "$what: not shared")
            b.crashes.none()
        }
    }

    private class Page(val what: String, val open: (Bed) -> Unit)

    @Test
    fun offOnEveryPageButTheBareList() {
        val pages = listOf(
            Page("item") { b ->
                val c = assertNotNull(b.m.content.value, "the bed: a content")
                val id = c.state.items.firstOrNull()?.itemId ?: run {
                    val own = c.state.vaults.first { it.personal }.vaultId
                    assertNotNull(b.fake.fakeContent, "the bed: a content").seedNote(own, "k9-own", "k9-own-body")
                    b.seen()
                    assertNotNull(b.m.content.value?.state?.items?.firstOrNull(), "the bed: an item").itemId
                }
                b.actions.openItem(id)
            },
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
            Page("sharing on another vault") { b ->
                b.actions.openSharing()
                b.seen()
                assertEquals(VaultActionResult.DONE, await { b.fake.vaults.openMembers(b.row("Work")) }, "the bed: Work's members")
                b.seen()
                assertTrue(b.m.sharingOnShow(), "the bed: the Sharing page")
            },
        )
        assertTrue(pages.size < 12, "the bed: a bounded walk")
        for (p in pages) {
            val b = Bed()
            val (_, n) = b.removedContact(compared = true)
            assertTrue(b.press("${b.at(n)}.undo").enabled, "${p.what}: the bed: on on the bare list")
            p.open(b)
            b.seen()
            val drawn = b.all().firstOrNull { it.id == "${b.at(n)}.undo" } as? IphoneRow.Press
            assertTrue(drawn == null || !drawn.enabled, "${p.what}: drawn off")
            val opensBefore = b.calls.opens
            var answer: VaultActionResult? = VaultActionResult.DONE
            b.actions.undoWaitingNotice(b.number(n)) { answer = it }
            b.seen()
            assertNull(answer, "${p.what}: nothing asked")
            assertEquals(opensBefore, b.calls.opens, "${p.what}: no members opened")
            assertEquals(0, b.people.opens, "${p.what}: no contacts opened")
            assertEquals(emptyList(), b.calls.adds, "${p.what}: nothing sent")
            b.crashes.none()
        }
    }

    @Test
    fun aPersonNotAmongTheContactsIsSaidAndWhatStoodBeforeStays() {
        for (before in listOf("nothing", "members", "members and contacts")) {
            val b = Bed()
            val (userId, n0) = b.removedContact(compared = true)
            b.renew(n0, memberId = "k9-nobody")
            b.seen()
            val n = b.standing(n0.noticeId)
            if (before != "nothing") {
                assertEquals(VaultActionResult.DONE, await { b.fake.vaults.openMembers(b.row("Family")) }, "$before: the bed")
                if (before == "members and contacts") await { b.fake.contacts.openContacts() }
                b.seen()
            }
            assertTrue(b.press("${b.at(n)}.undo").enabled, "$before: drawn on")
            b.pressOnly("${b.at(n)}.undo")
            b.seen()
            assertEquals(emptyList(), b.calls.adds, "$before: nothing sent")
            val said = b.line("${b.at(n)}.said")
            assertEquals(IphoneSentences.placeholder(IphonePlaceholder.WAITING_UNDO_CONTACT_NOT_HERE).shown(), said.text.shown(), "$before: Android's line")
            when (before) {
                "nothing" -> b.nothingOpenedStands(before)
                "members" -> {
                    assertEquals(b.row("Family").vaultId, b.account().members?.vault?.vaultId, "$before: the members list stays")
                    assertNull(b.account().contacts, "$before: the contacts it opened are closed")
                }
                else -> {
                    assertNotNull(b.account().members, "$before: the members list stays")
                    assertNotNull(b.account().contacts, "$before: the contacts stay")
                    assertEquals(0, b.people.opens, "$before: no contacts opened")
                }
            }
            if (before != "nothing") assertEquals(0, b.calls.opens, "$before: no members opened")
            assertEquals(if (before == "nothing") 1 else 0, b.calls.closes, "$before: only the members list it opened is closed")
            assertTrue(b.calls.adds.none { it.second == userId }, "$before: the removed member not touched")
            b.crashes.none()
        }
    }

    @Test
    fun theListPagesAreNeverHiddenDuringTheRun() {
        for (compared in listOf(true, false)) {
            val b = Bed()
            val (_, n) = b.removedContact(compared)
            b.api.watching = true
            b.pressOnly("${b.at(n)}.undo")
            b.api.watching = false
            assertTrue(b.api.hidden.isNotEmpty(), "$compared: snapshots seen")
            assertEquals(listOf(false), b.api.hidden.distinct(), "$compared: the list never hidden")
            assertEquals(1, b.people.opens, "$compared: the contacts were opened")
            b.crashes.none()
        }
    }

    @Test
    fun oneRunAtATimeAndTheLineFollowsTheNoticeItWasAskedFor() {
        for (renewTo in listOf<String?>(null, "same", "k9-other")) {
            val b = Bed()
            val (_, n) = b.removedContact(compared = true)
            assertTrue(b.fake.script.waitingFound("Work", CopyKey.WAITING_FOUND_MADE_AFTER_ALL, WaitingUndo.CANCEL_OFFER), "the bed: found")
            b.seen()
            val other = b.account().waitingNotices.single { it.undo == WaitingUndo.CANCEL_OFFER }
            val gate = CompletableDeferred<Unit>()
            b.calls.addGate = gate
            b.calls.addAnswer = VaultActionResult.NOT_ALLOWED
            b.pressOnly("${b.at(n)}.undo")
            assertEquals(1, b.calls.adds.size, "$renewTo: the bed: asked once")
            var second: VaultActionResult? = VaultActionResult.DONE
            b.actions.undoWaitingNotice(b.number(n)) { second = it }
            assertNull(second, "$renewTo: a second tap asks nothing")
            var third: VaultActionResult? = VaultActionResult.DONE
            b.actions.undoWaitingNotice(b.number(other)) { third = it }
            assertNull(third, "$renewTo: another notice's undo asks nothing")
            assertEquals(1, b.calls.adds.size, "$renewTo: one addition")
            assertEquals(1, b.calls.opens, "$renewTo: one open")
            assertEquals(0, b.calls.offerCancels, "$renewTo: no cancel of an offer")
            when (renewTo) {
                null -> Unit
                "same" -> b.renew(n)
                else -> b.renew(n, memberId = renewTo)
            }
            gate.complete(Unit)
            b.seen()
            val said = b.m.waitingNoticeSaid(b.standing(n.noticeId))
            if (renewTo == "k9-other") assertNull(said, "another member: no line") else assertNotNull(said, "$renewTo: the line")
            b.nothingOpenedStands("$renewTo")
            b.crashes.none()
        }
    }

    /** Attack: a warning the person raised for the same vault and person while the run was out is not the run's to cancel. */
    @Test
    fun aWarningOfTheSameVaultAndPersonThatTheRunDidNotRaiseIsNotCancelled() {
        val b = Bed()
        val (userId, n) = b.removedContact(compared = false)
        val gate = CompletableDeferred<Unit>()
        b.calls.addGate = gate
        b.pressOnly("${b.at(n)}.undo")
        assertEquals(1, b.calls.adds.size, "the bed: the addition asked")
        var swapped = false
        b.people.beforeClose = {
            val a = assertNotNull(b.fake.snapshot.account, "the bed: signed in")
            val first = assertNotNull(a.shareWarning, "the bed: the run's warning stands")
            val screen = assertNotNull(a.members, "the bed: the members list")
            val contact = assertNotNull(a.contacts?.contacts?.firstOrNull { it.userId == userId }, "the bed: the contact")
            b.fake.vaults.cancelUncomparedShare(first)
            assertEquals(VaultActionResult.NEEDS_UNCOMPARED_WARNING, await { b.fake.vaults.addMember(screen, contact, MemberRole.WRITER) }, "the bed: a second warning")
            val second = assertNotNull(b.fake.snapshot.account?.shareWarning, "the bed: the second stands")
            assertTrue(second !== first, "the bed: another object")
            swapped = true
        }
        b.m.wentAway()
        gate.complete(Unit)
        assertTrue(swapped, "the bed: the swap happened")
        val standing = assertNotNull(b.fake.snapshot.account?.shareWarning, "the other warning still stands")
        assertEquals(MemberRole.WRITER, standing.role, "it is the one the run did not raise")
        assertEquals(0, b.calls.cancels, "the run cancelled nothing")
        assertEquals(0, b.calls.confirms, "nothing confirmed")
        b.crashes.none()
    }

    /** What stood before the tap (the members of another vault and the contacts) leaves no hidden list page behind. */
    @Test
    fun aMembersListOfAnotherVaultAndTheContactsStandingBeforeLeaveTheListPagesReachable() {
        val ways = listOf("shared at once", "warning cancelled on the page", "warning let go")
        assertTrue(ways.size < 6, "the bed: a bounded walk")
        for (way in ways) {
            val b = Bed()
            val (_, n) = b.removedContact(compared = way == "shared at once")
            val family = b.row("Family").vaultId
            assertEquals(VaultActionResult.DONE, await { b.fake.vaults.openMembers(b.row("Work")) }, "$way: the bed: Work's members")
            await { b.fake.contacts.openContacts() }
            b.seen()
            assertNotNull(b.account().contacts, "$way: the bed: contacts stand")
            assertTrue(!IphoneVaultRows.accountScreenStands(b.account()), "$way: the bed: the list is drawn")
            val gate = CompletableDeferred<Unit>()
            if (way == "warning let go") b.calls.addGate = gate
            b.pressOnly("${b.at(n)}.undo")
            if (way == "warning let go") {
                b.m.wentAway()
                gate.complete(Unit)
                b.m.returnedToForeground()
            } else if (way == "warning cancelled on the page") {
                val w = assertNotNull(b.account().shareWarning, "$way: the warning stands")
                assertTrue(b.m.sharingOnShow(), "$way: the Sharing page in front")
                b.press("${IphoneSharingRows.WARNING_CANCEL}.${b.actions.warningNumber(w)}").tap.press(emptyMap())
                b.seen()
                b.actions.closeSharing()
            }
            b.seen()
            val a = b.account()
            assertNull(a.shareWarning, "$way: no warning stands")
            assertTrue(!IphoneVaultRows.accountScreenStands(a), "$way: no page of the list is hidden")
            val listed = a.members?.vault?.vaultId
            assertTrue(listed == null || listed == family, "$way: no other vault's members under this vault's name")
            assertTrue(IphoneVaultRows.SEARCH in b.ids(), "$way: the list is drawn")
            b.crashes.none()
        }
    }

    /** A members list the page itself opened later is closed by the way back, whatever the run left before. */
    @Test
    fun aMembersListOpenedOnThePageAfterTheRunIsClosedByTheWayBack() {
        val b = Bed()
        b.runEndsOnThePage()
        b.tap(IphoneSharingRows.MEMBERS_CLOSE)
        b.nothingOpenedStands("the page's Close")
        b.openMembersAndAdd()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back")
        b.crashes.none()
    }

    @Test
    fun theKeptListDoesNotOutliveALockForALaterVisit() {
        val b = Bed()
        b.runEndsOnThePage()
        b.actions.lock()
        b.seen()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        b.seen()
        assertEquals(AppPhase.UNLOCKED, b.fake.snapshot.phase, "the bed: opened")
        if (b.account().members != null) b.fake.vaults.closeMembers()
        if (b.account().contacts != null) b.fake.contacts.closeContacts()
        b.seen()
        b.actions.openSharing()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.openMembersAndAdd()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back after a lock")
        b.crashes.none()
    }

    /** Guard: with no run before, the way back closes the members list and the contacts the page opened. */
    @Test
    fun withNoRunBeforeTheWayBackClosesWhatThePageOpened() {
        val b = Bed()
        b.seen()
        b.actions.openSharing()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.openMembersAndAdd()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back with no run")
        b.crashes.none()
    }

    /** The engine opens Family's members itself, with no press of the page. */
    private fun Bed.engineOpensMembers() {
        assertEquals(VaultActionResult.DONE, await { fake.vaults.openMembers(row("Family")) }, "the bed: members opened by the engine")
        assertNotNull(account().members, "the bed: the members list stands")
    }

    /** The page's add press over the members list that stands: it opens the contacts. */
    private fun Bed.pressAddOnTheOpenList() {
        assertTrue(IphoneSharingRows.MEMBERS_ADD in ids(), "the bed: the add press is drawn")
        tap(IphoneSharingRows.MEMBERS_ADD)
        assertNotNull(account().contacts, "the bed: the contacts opened by the page")
    }

    /** A lock and an unlock with no picture handed between: a members list that comes up later is not the one the run left. */
    @Test
    fun aLockAndUnlockEndTheClaimOnTheListTheRunLeft() {
        val b = Bed()
        b.runEndsOnThePage()
        b.m.lock()
        b.m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        assertEquals(AppPhase.UNLOCKED, b.fake.snapshot.phase, "the bed: opened")
        b.engineOpensMembers()
        b.seen()
        b.m.openSharing()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.seen()
        b.pressAddOnTheOpenList()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back after a lock")
        b.crashes.none()
    }

    /** A sign-out and a new sign-in with no picture handed between: the same as after a lock. */
    @Test
    fun aSignOutAndSignInEndTheClaimOnTheListTheRunLeft() {
        val b = Bed()
        b.runEndsOnThePage()
        b.m.run({ signOut() })
        assertTrue(b.fake.snapshot.phase != AppPhase.UNLOCKED, "the bed: signed out")
        var steps = 0
        while (b.fake.snapshot.phase != AppPhase.UNLOCKED && steps++ < 8) {
            when (val e = b.fake.snapshot.entry) {
                is EntryScreen.FirstRun -> b.m.act { entry.openSignIn(e) }
                is EntryScreen.SignInChoice -> b.m.act { entry.openPasswordSignIn(e) }
                is EntryScreen.SignInServer -> b.m.run({ entry.choosePublicInstance(e) })
                is EntryScreen.SignIn -> b.m.run({ entry.submitSignIn(e, FakeScenes.EMAIL, FakeScenes.PASSWORD) })
                else -> error("the bed: the sign-in went to ${e?.let { it::class.simpleName }}")
            }
        }
        assertEquals(AppPhase.UNLOCKED, b.fake.snapshot.phase, "the bed: signed in again")
        b.engineOpensMembers()
        b.seen()
        b.m.openSharing()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.seen()
        b.pressAddOnTheOpenList()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back after a sign-out")
        b.crashes.none()
    }

    /**
     * Guard: after a run that left its list, a later run whose person's codes were compared leaves nothing open; a way
     * back from the page, over a list the engine opens itself, closes what stands.
     */
    @Test
    fun aLaterRunThatLeavesNoListCarriesNothingOverFromTheFirst() {
        val b = Bed()
        b.runEndsOnThePage()
        b.actions.closeSharing()
        b.seen()
        assertFalse(b.m.sharingOnShow(), "the bed: the page is gone")
        if (b.account().contacts != null) b.fake.contacts.closeContacts()
        if (b.account().members != null) b.fake.vaults.closeMembers()
        b.seen()
        b.nothingOpenedStands("before the second run")
        val n = b.account().waitingNotices.single { it.undo == WaitingUndo.ADD_MEMBER }
        val session = assertNotNull(b.fake.session, "the bed: a session")
        session.account.contacts.first { it.userId == n.memberId }.compared = true
        b.pressOnly("${b.at(n)}.undo")
        b.seen()
        b.nothingOpenedStands("the second run")
        b.actions.openSharing()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page")
        b.engineOpensMembers()
        b.seen()
        b.pressAddOnTheOpenList()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back after the second run")
        b.crashes.none()
    }

    /** The engine closes the members screen while the page stays: a list that comes up later is not the one the run left. */
    @Test
    fun aMembersScreenClosedByTheEngineEndsTheClaimOnTheListTheRunLeft() {
        val b = Bed()
        b.runEndsOnThePage()
        b.fake.contacts.closeContacts()
        b.fake.vaults.closeMembers()
        b.seen()
        assertTrue(b.m.sharingOnShow(), "the bed: the page stays")
        b.nothingOpenedStands("the engine closed both")
        b.engineOpensMembers()
        b.seen()
        b.pressAddOnTheOpenList()
        b.actions.closeSharing()
        b.seen()
        b.nothingOpenedStands("the way back after the engine closed the list")
        b.crashes.none()
    }
}
