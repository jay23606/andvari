package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.ContactsScreen
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.content.ItemText
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeContact
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The page of the account's people opened from the Sharing page: each person's line and presses, the notice, Close. */
class IphonePeopleListTest {
    /** The engine's contacts, noting every ask a page could make. */
    private class Counted(val inner: ContactsApi) : ContactsApi by inner {
        val asked = ArrayList<String>()

        /** While set, an opening, a confirmation or a removal waits for it before it answers. */
        var gate: CompletableDeferred<Unit>? = null

        /** While set, a confirmation or a removal answers it without asking the engine. */
        var refuse: PlainResult? = null

        override suspend fun openContacts(): PlainResult {
            asked += "open"
            gate?.await()
            return inner.openContacts()
        }

        override fun closeContacts() {
            asked += "close"
            inner.closeContacts()
        }

        override suspend fun confirmOnThisDevice(contact: ContactRow): PlainResult {
            asked += "confirm/" + contact.userId
            gate?.await()
            return refuse ?: inner.confirmOnThisDevice(contact)
        }

        override suspend fun removeContact(contact: ContactRow): PlainResult {
            asked += "remove/" + contact.userId
            gate?.await()
            return refuse ?: inner.removeContact(contact)
        }

        override fun reviewPeople(screen: ContactsScreen) {
            asked += "review"
            inner.reviewPeople(screen)
        }

        override suspend fun openCompare(contact: ContactRow): PlainResult {
            asked += "compare/" + contact.userId
            return inner.openCompare(contact)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.contacts)
        override val contacts: ContactsApi get() = counted
    }

    /**
     * The open vault with three people added to the scene's: one compared and used here, one whose codes can be compared
     * and used here, one not used on this device; the Sharing page open and, where [people], the page of the people
     * opened by the Sharing page's own press.
     */
    private class Bed(people: Boolean = true) {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val parts = ArrayList<IphoneScreenPart>()
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        val asks: Counted get() = api.counted
        val actions: IphoneActions get() = screens.actions
        val session = assertNotNull(api.fake.session, "the bed: signed in")
        val ann: FakeContact = session.account.addContact("Ann", compared = true)
        val bo: FakeContact = session.account.addContact("Bo", compared = false)
        val cy: FakeContact = session.account.addContact("Cy", compared = false)

        init {
            bo.codesReady = true
            session.currentContacts += ann.userId
            session.currentContacts += bo.userId
            api.fake.script.changed()
            seen()
            actions.openSharing()
            seen()
            assertTrue(m.sharingOnShow(), "the bed: the Sharing page")
            if (people) {
                tap(IphoneSharingRows.PEOPLE_OPEN)
                assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open")
                assertTrue(IphonePeopleRows.TITLE in ids(), "the bed: the page of the people: ${ids()}")
            }
            asks.asked.clear()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = rowsWithMenus(screens.rows)
        fun ids(): List<String> = all().map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String): IphoneRow = all().single { it.id == id }
        fun press(id: String): IphoneRow.Press = assertIs<IphoneRow.Press>(row(id), id)
        fun line(id: String): IphoneRow.Line = assertIs<IphoneRow.Line>(row(id), id)

        /** The one entry of the row [id]: a person drawn as one entry. */
        fun entry(id: String): IphoneEntry = assertIs<IphoneRow.Many>(row(id), id).entries.single()

        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        fun at(c: FakeContact, part: String): String = IphonePeopleRows.personRowId(c.userId, part)
        fun contacts(): List<ContactRow> = assertNotNull(api.snapshot.account?.contacts, "the bed: the contacts open").contacts
        fun rowOf(c: FakeContact): ContactRow = contacts().single { it.userId == c.userId }
        fun compareId(c: FakeContact): String = IphoneSharingRows.compareRowId(actions.compareNumber(rowOf(c)))

        /** The presses of the page of the people, in the order drawn. */
        fun pagePresses(): List<IphoneRow.Press> = all().filterIsInstance<IphoneRow.Press>()
            .filter { it.id.startsWith(IphonePeopleRows.ROOT + ".") || it.id.startsWith(IphoneSharingRows.compareRowId(0).removeSuffix("0")) }

        fun changed() {
            api.fake.script.changed()
            seen()
        }
    }

    @Test
    fun eachPersonDrawsTheirLineAndTheirPressesInAndroidsOrder() {
        val b = Bed()
        val ids = b.ids()
        assertFalse(IphoneSharingRows.TITLE in ids, "the Sharing page is hidden under it: $ids")
        assertEquals(IphonePeopleRows.TITLE, ids.first { it.startsWith(IphonePeopleRows.ROOT) })
        assertEquals(IphonePlaceholder.PEOPLE, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Title>(b.row(IphonePeopleRows.TITLE)).text).placeholder)
        val groups = listOf(
            b.ann to listOf(b.at(b.ann, IphonePeopleRows.LINE), b.at(b.ann, IphonePeopleRows.REMOVE)),
            b.bo to listOf(b.at(b.bo, IphonePeopleRows.LINE), b.compareId(b.bo), b.at(b.bo, IphonePeopleRows.REMOVE)),
            b.cy to listOf(b.at(b.cy, IphonePeopleRows.LINE), b.at(b.cy, IphonePeopleRows.CONFIRM), b.at(b.cy, IphonePeopleRows.REMOVE)),
        )
        val lines = b.contacts().map { IphonePeopleRows.personRowId(it.userId, IphonePeopleRows.LINE) }
        for ((c, group) in groups) {
            val start = ids.indexOf(group.first())
            assertTrue(start >= 0, "${c.userId}: drawn in $ids")
            assertEquals(group, ids.subList(start, start + group.size), c.userId)
            val next = ids.getOrNull(start + group.size)
            assertTrue(next in lines || next == IphonePeopleRows.CLOSE, "${c.userId}: nothing more in the group, then $next")
            for (id in group.filter { it != b.compareId(c) }) assertTrue(id.contains(IphoneSharingRows.idPart(c.userId)), id)
            val entry = b.entry(group.first())
            val shown = assertIs<IphoneText.Ph>(entry.title)
            assertTrue(entry.detail == null && entry.mark == null && entry.acts, "${c.userId}: its line alone, an entry with a menu")
            assertEquals(group.drop(1), entry.menu.map { it.id }, "${c.userId}: its presses are its menu, in Android's order")
            assertEquals(entry.title.shown(), entry.menuTitle?.shown(), "${c.userId}: the dialog is titled with the person")
            assertEquals(if (c.compared) IphonePlaceholder.CONTACT_COMPARED else IphonePlaceholder.CONTACT_NOT_COMPARED, shown.placeholder, c.userId)
            assertEquals(listOf(ItemText.label(c.label)), shown.args, c.userId)
            val remove = b.press(group.last())
            assertEquals(IphonePlaceholder.CONTACT_REMOVE, assertIs<IphoneText.Ph>(remove.label).placeholder)
            assertEquals(IphonePressStyle.DANGER, remove.style, "a menu's losing press")
            assertTrue(remove.enabled, "${c.userId}: Remove on")
        }
        val confirm = b.press(b.at(b.cy, IphonePeopleRows.CONFIRM))
        assertEquals(IphoneText.of(CopyKey.CONFIRM_ON_THIS_DEVICE).shown(), confirm.label.shown())
        assertEquals(IphoneText.of(CopyKey.COMPARE_CODES).shown(), b.press(b.compareId(b.bo)).label.shown())
        // Every person of the screen has a line, and the page ends with Close; no notice while the screen says nothing of it.
        assertTrue(lines.all { it in ids }, "every person: $ids")
        assertEquals(IphonePeopleRows.CLOSE, ids.last())
        assertFalse(IphonePeopleRows.NOT_REVIEWED in ids || IphonePeopleRows.REVIEW in ids, "no notice: $ids")
        assertTrue(b.asks.asked.isEmpty(), "drawing asks nothing")
        b.crashes.none()
    }

    @Test
    fun confirmAsksOnceIsOffWhileItRunsAndARefusalIsSaidWithNoNewSnapshot() {
        val b = Bed()
        b.asks.gate = CompletableDeferred()
        val id = b.at(b.cy, IphonePeopleRows.CONFIRM)
        val kept = b.press(id)
        kept.tap.press(emptyMap())
        b.seen()
        assertFalse(b.press(id).enabled, "off while it runs")
        kept.tap.press(emptyMap())
        b.actions.confirmOnThisDevice(b.cy.userId) {}
        b.seen()
        assertEquals(listOf("confirm/" + b.cy.userId), b.asks.asked, "one ask, for that person")
        // The engine refuses: the wrapper answers without asking it, so it publishes nothing, and the bed hands no snapshot.
        b.asks.refuse = PlainResult.UNREACHABLE
        val before = b.api.snapshot
        b.parts.clear()
        assertNotNull(b.asks.gate).complete(Unit)
        assertSame(before, b.api.snapshot, "the engine published nothing")
        assertFalse(IphoneScreenPart.SNAPSHOT in b.parts, "no new snapshot: ${b.parts}")
        assertTrue(IphoneScreenPart.SAID in b.parts, "the refusal reaches the page: ${b.parts}")
        assertEquals(PlainResult.UNREACHABLE, b.m.saidOn(b.api.snapshot)?.result, "said on the page on show")
        assertTrue(b.press(id).enabled, "on again once answered")
        assertEquals(listOf("confirm/" + b.cy.userId), b.asks.asked)
        b.crashes.none()
    }

    @Test
    fun removeAsksForThatPersonOnlyAndAKeptPressOfAPersonGoneAsksNothing() {
        val b = Bed()
        val keptAnn = b.press(b.at(b.ann, IphonePeopleRows.REMOVE))
        b.tap(b.at(b.bo, IphonePeopleRows.REMOVE))
        assertEquals(listOf("remove/" + b.bo.userId), b.asks.asked, "one ask, for that person, none for another")
        assertTrue(b.contacts().none { it.userId == b.bo.userId }, "the bed: removed")
        assertFalse(b.ids().any { it.contains(IphoneSharingRows.idPart(b.bo.userId)) }, "the removed person's rows go: ${b.ids()}")
        b.asks.asked.clear()
        b.session.account.contacts -= b.ann
        b.changed()
        assertTrue(b.contacts().none { it.userId == b.ann.userId }, "the bed: gone elsewhere")
        keptAnn.tap.press(emptyMap())
        b.seen()
        b.actions.removeContact(b.ann.userId) {}
        b.seen()
        assertEquals(emptyList(), b.asks.asked, "kept tap and direct call")
        b.crashes.none()
    }

    @Test
    fun aReplacedSnapshotLeavesEveryPressWithItsOwnPersonOrNone() {
        val b = Bed()
        val keptAnn = b.press(b.at(b.ann, IphonePeopleRows.REMOVE))
        val keptCy = b.press(b.at(b.cy, IphonePeopleRows.CONFIRM))
        val keptBo = b.press(b.at(b.bo, IphonePeopleRows.REMOVE))
        val boCompare = b.compareId(b.bo)
        val keptCompare = b.press(boCompare)
        val boNumber = boCompare.substringAfterLast('.').toLong()
        // The same people in another order, and one of them gone.
        b.ann.label = "Zz"
        b.cy.label = "Aa"
        b.session.account.contacts -= b.bo
        b.changed()
        val order = b.contacts().map { it.userId }
        assertTrue(order.indexOf(b.cy.userId) < order.indexOf(b.ann.userId), "the bed: another order")
        keptBo.tap.press(emptyMap())
        keptCompare.tap.press(emptyMap())
        b.seen()
        b.actions.removeContact(b.bo.userId) {}
        b.actions.openCompare(boNumber) {}
        b.seen()
        assertEquals(emptyList(), b.asks.asked, "nothing for the person gone")
        keptCy.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.asked.all { it == "confirm/" + b.cy.userId }, "${b.asks.asked}")
        if (b.asks.asked.isEmpty()) b.tap(b.at(b.cy, IphonePeopleRows.CONFIRM))
        assertEquals(listOf("confirm/" + b.cy.userId), b.asks.asked, "its own person")
        b.asks.asked.clear()
        keptAnn.tap.press(emptyMap())
        b.seen()
        assertTrue(b.asks.asked.all { it == "remove/" + b.ann.userId }, "${b.asks.asked}")
        if (b.asks.asked.isEmpty()) b.tap(b.at(b.ann, IphonePeopleRows.REMOVE))
        assertEquals(listOf("remove/" + b.ann.userId), b.asks.asked, "its own person")
        b.crashes.none()
    }

    @Test
    fun theNotReviewedNoticeStandsOnlyWhenTheScreenSaysSoAndAsksOnce() {
        val b = Bed()
        assertFalse(IphonePeopleRows.NOT_REVIEWED in b.ids())
        b.session.peopleListDue = true
        b.api.fake.peoplePutOff += b.session.account.userId
        b.changed()
        assertTrue(assertNotNull(b.api.snapshot.account?.contacts).peopleNotReviewed, "the bed: not reviewed")
        val ids = b.ids()
        assertEquals(listOf(IphonePeopleRows.NOT_REVIEWED, IphonePeopleRows.REVIEW, IphonePeopleRows.CLOSE), ids.takeLast(3), "under every person: $ids")
        assertEquals(IphoneText.Plain(IphoneApproved.PEOPLE_NOT_REVIEWED).shown(), b.line(IphonePeopleRows.NOT_REVIEWED).text.shown())
        val review = b.press(IphonePeopleRows.REVIEW)
        assertEquals(IphoneText.Plain(IphoneApproved.PEOPLE_REVIEW_THE_LIST).shown(), review.label.shown())
        assertEquals(IphonePressStyle.QUIET, review.style)
        review.tap.press(emptyMap())
        b.seen()
        assertEquals(listOf("review"), b.asks.asked, "asked once")
        assertFalse(assertNotNull(b.api.snapshot.account?.contacts).peopleNotReviewed, "the bed: reviewed")
        assertFalse(IphonePeopleRows.NOT_REVIEWED in b.ids(), "the notice goes")
        review.tap.press(emptyMap())
        b.actions.reviewPeople()
        b.seen()
        assertEquals(listOf("review"), b.asks.asked, "still once")
        b.crashes.none()
    }

    /** Every person gone from the engine's contacts, the scene's own among them. */
    private fun Bed.nobody() {
        session.account.contacts.clear()
        changed()
        assertTrue(contacts().isEmpty(), "the bed: nobody")
    }

    @Test
    fun withNobodyTheQuietLineStandsBetweenTheTitleAndClose() {
        val b = Bed()
        b.nobody()
        assertEquals(listOf(IphonePeopleRows.TITLE, "${IphonePeopleRows.EMPTY}.mark", IphonePeopleRows.EMPTY, IphonePeopleRows.CLOSE), b.ids().filter { it.startsWith(IphonePeopleRows.ROOT) })
        val line = b.line(IphonePeopleRows.EMPTY)
        assertEquals(IphoneLineLook.QUIET, line.look)
        assertEquals(IphoneSentences.placeholder(IphonePlaceholder.PEOPLE_EMPTY).shown(), line.text.shown())
        b.crashes.none()
    }

    @Test
    fun withAPersonTheQuietLineIsNotDrawn() {
        val b = Bed()
        assertFalse(IphonePeopleRows.EMPTY in b.ids(), "three people: ${b.ids()}")
        b.nobody()
        b.session.account.contacts += b.ann
        b.changed()
        assertTrue(b.at(b.ann, IphonePeopleRows.LINE) in b.ids(), "the bed: one person: ${b.ids()}")
        assertFalse(IphonePeopleRows.EMPTY in b.ids(), "one person: ${b.ids()}")
        b.crashes.none()
    }

    @Test
    fun aPersonListedTwiceIsDrawnOnceAndTheQuietLineStaysAway() {
        val b = Bed()
        b.nobody()
        b.session.account.contacts += b.ann
        b.session.account.contacts += b.ann
        b.changed()
        assertEquals(2, b.contacts().count { it.userId == b.ann.userId }, "the bed: listed twice")
        val ids = b.ids()
        assertEquals(1, ids.count { it == b.at(b.ann, IphonePeopleRows.LINE) }, "drawn once: $ids")
        assertFalse(IphonePeopleRows.EMPTY in ids, "no quiet line: $ids")
        b.crashes.none()
    }

    @Test
    fun whileAnAskRunsEveryPressIsOffAndATapAsksNothing() {
        val b = Bed()
        b.asks.gate = CompletableDeferred()
        b.tap(b.at(b.bo, IphonePeopleRows.REMOVE))
        assertEquals(listOf("remove/" + b.bo.userId), b.asks.asked)
        val presses = b.pagePresses()
        assertTrue(presses.size >= 7, "the bed: the page's presses: ${presses.map { it.id }}")
        for (p in presses) assertFalse(p.enabled, "${p.id} off")
        for (p in presses) p.tap.press(emptyMap())
        b.seen()
        b.actions.confirmOnThisDevice(b.cy.userId) {}
        b.actions.removeContact(b.ann.userId) {}
        b.actions.reviewPeople()
        b.actions.closePeople()
        b.actions.openCompare(b.actions.compareNumber(b.rowOf(b.bo))) {}
        b.seen()
        assertEquals(listOf("remove/" + b.bo.userId), b.asks.asked, "nothing more while it runs")
        assertNotNull(b.asks.gate).complete(Unit)
        b.seen()
        assertTrue(b.pagePresses().all { it.enabled }, "on again")
        b.crashes.none()
    }

    @Test
    fun theSharingPressOpensThePageOnceAndCloseOrLeavingClosesItOnce() {
        // The vault's list and the Sharing page with the contacts closed: one quiet press at the page's end, nothing else.
        val b = Bed(people = false)
        val sharing = b.ids()
        assertFalse(sharing.any { it.startsWith(IphonePeopleRows.ROOT) }, "no row of the page: $sharing")
        assertEquals(sharing.indexOf(IphoneSharingRows.LINKS) - 1, sharing.indexOf(IphoneSharingRows.PEOPLE_OPEN), "just before the links' press")
        assertTrue(sharing.none { it.startsWith("vault.sharing.") && it.endsWith(".notDrawn") }, "no quiet line of the page: $sharing")
        val open = b.press(IphoneSharingRows.PEOPLE_OPEN)
        assertEquals(IphonePlaceholder.PEOPLE, assertIs<IphoneText.Ph>(open.label).placeholder)
        assertEquals(IphonePressStyle.QUIET, open.style)
        b.asks.gate = CompletableDeferred()
        open.tap.press(emptyMap())
        b.seen()
        assertFalse(b.press(IphoneSharingRows.PEOPLE_OPEN).enabled, "off while it runs")
        open.tap.press(emptyMap())
        b.actions.openPeople {}
        b.seen()
        assertEquals(listOf("open"), b.asks.asked, "asked once")
        assertNotNull(b.asks.gate).complete(Unit)
        b.asks.gate = null
        b.seen()
        assertTrue(IphonePeopleRows.TITLE in b.ids(), "the page of the people")
        // Compare codes opens the comparison's page; its Close brings this page back.
        b.asks.asked.clear()
        b.tap(b.compareId(b.bo))
        assertEquals(listOf("compare/" + b.bo.userId), b.asks.asked)
        assertNotNull(b.api.snapshot.account?.comparing, "the comparison's page")
        b.tap(IphoneCompareRows.CLOSE)
        assertTrue(IphonePeopleRows.TITLE in b.ids(), "the page of the people again")
        // Close asks once and the Sharing page stands again as it was.
        b.asks.asked.clear()
        val close = b.press(IphonePeopleRows.CLOSE)
        close.tap.press(emptyMap())
        b.seen()
        close.tap.press(emptyMap())
        b.actions.closePeople()
        b.seen()
        assertEquals(listOf("close"), b.asks.asked, "closed once")
        assertNull(b.api.snapshot.account?.contacts)
        assertEquals(sharing, b.ids(), "the Sharing page as before")
        // Leaving the Sharing page while the page of the people stands closes the contacts by the model's own act.
        b.asks.asked.clear()
        b.tap(IphoneSharingRows.PEOPLE_OPEN)
        assertNotNull(b.api.snapshot.account?.contacts, "the bed: open again")
        b.asks.asked.clear()
        b.actions.closeSharing()
        b.seen()
        assertEquals(listOf("close"), b.asks.asked, "closed once on leaving")
        assertNull(b.api.snapshot.account?.contacts)
        assertFalse(b.ids().any { it.startsWith(IphonePeopleRows.ROOT) || it == IphoneSharingRows.PEOPLE_OPEN }, "no row of it on the list: ${b.ids()}")
        // The contacts opened under a vault's members: drawn there as before, never as this page, and no press to open it.
        b.actions.openSharing()
        b.seen()
        val family = assertNotNull(b.api.snapshot.account?.vaults?.firstOrNull { it.name == "Family" }, "the bed: Family")
        b.actions.openMembers(family.vaultId) {}
        b.seen()
        assertFalse(b.press(IphoneSharingRows.PEOPLE_OPEN).enabled, "off while the members stand")
        b.asks.asked.clear()
        b.actions.openPeople {}
        b.seen()
        assertEquals(emptyList(), b.asks.asked, "nothing opened under the members")
        b.actions.addSomeone {}
        b.seen()
        assertNotNull(b.api.snapshot.account?.contacts, "the bed: the contacts under the members")
        val under = b.ids()
        assertTrue(IphoneSharingRows.TITLE in under, "the Sharing page stands: $under")
        assertFalse(under.any { it.startsWith(IphonePeopleRows.ROOT) || it == IphoneSharingRows.PEOPLE_OPEN }, "no row of the page: $under")
        b.crashes.none()
    }
}
