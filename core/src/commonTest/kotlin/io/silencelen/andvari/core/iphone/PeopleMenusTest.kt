package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.ContactRow
import io.silencelen.andvari.core.app.ContactsApi
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeContact
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The account's people, each an entry with a menu: Confirm on this device and Compare codes where today's rows offer
 * them, and Remove this person. Removing a person asks no new question: its dialog, titled with the person, is its
 * step, and the press removes at once the person the menu was opened for, or nobody.
 */
class PeopleMenusTest {
    /** The engine's contacts, noting every confirmation and removal asked, by the person's id. */
    private class Counted(val inner: ContactsApi) : ContactsApi by inner {
        val asked = ArrayList<String>()

        override suspend fun confirmOnThisDevice(contact: ContactRow): PlainResult {
            asked += "confirm/" + contact.userId
            return inner.confirmOnThisDevice(contact)
        }

        override suspend fun removeContact(contact: ContactRow): PlainResult {
            asked += "remove/" + contact.userId
            return inner.removeContact(contact)
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake {
        val counted = Counted(fake.contacts)
        override val contacts: ContactsApi get() = counted
    }

    /**
     * The open vault with three people: Ann compared and used here, Bo whose codes can be compared and used here, Cy not
     * used on this device; the page of the people open.
     */
    private class Bed {
        val crashes = Crashes()
        val api = Api(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions
        val session = assertNotNull(api.fake.session, "the bed: signed in")
        val ann: FakeContact = session.account.addContact("Ann-k9", compared = true)
        val bo: FakeContact = session.account.addContact("Bo-k9", compared = false)
        val cy: FakeContact = session.account.addContact("Cy-k9", compared = false)

        init {
            bo.codesReady = true
            session.currentContacts += ann.userId
            session.currentContacts += bo.userId
            api.fake.script.changed()
            seen()
            EntryMenusSeam.openPeople(actions) { seen() }
            assertNotNull(api.snapshot.account?.contacts, "the bed: the people are open")
            list()
            api.counted.asked.clear()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun list(): IphoneRowList = screens.rows
        fun entry(label: String): IphoneEntry = MenuRig.entry(list(), label)
        fun item(label: String, words: String): EntryMenusSeam.MenuPress = MenuRig.item(entry(label), words)
        fun alert(): IphoneRow.Ask = MenuRig.alert(list())
        fun noAlert(why: String) = assertEquals(emptyList(), MenuRig.alerts(list()).map { it.id }, why)
        fun removed(): List<String> = api.counted.asked.filter { it.startsWith("remove/") }

        fun push(p: EntryMenusSeam.MenuPress) {
            MenuRig.push(p)
            seen()
        }

        fun pushRow(p: IphoneRow.Press) {
            MenuRig.pushRow(p)
            seen()
        }

        fun changed() {
            api.fake.script.changed()
            seen()
        }
    }

    private companion object {
        val CONFIRM: String = IphoneText.of(CopyKey.CONFIRM_ON_THIS_DEVICE).shown()
        val COMPARE: String = IphoneText.of(CopyKey.COMPARE_CODES).shown()
        val REMOVE: String = IphoneSentences.placeholder(IphonePlaceholder.CONTACT_REMOVE).shown()
    }

    /** Attack: a menu that offers a press today's rows would not for that person; a dialog not titled with its person. */
    @Test
    fun eachPersonsMenuOffersTodaysPressesAndNoMore() {
        val b = Bed()
        for ((label, today) in listOf("Ann-k9" to setOf(REMOVE), "Bo-k9" to setOf(COMPARE, REMOVE), "Cy-k9" to setOf(CONFIRM, REMOVE))) {
            val e = b.entry(label)
            assertEquals(today, MenuRig.enabledWords(e), "$label: the presses that act")
            assertTrue(today.containsAll(MenuRig.drawnWords(e)), "$label: nothing more: ${MenuRig.drawnWords(e)}")
            MenuRig.dialogNames(e, label)
        }
        assertFalse(b.item("Cy-k9", CONFIRM).destructive, "a confirmation loses nothing")
        assertFalse(b.item("Bo-k9", COMPARE).destructive, "a comparison loses nothing")
        assertEquals(emptyList(), b.api.counted.asked.toList(), "drawing asks nothing")
        b.crashes.none()
    }

    /**
     * Attack: Remove this person, which asks nothing today, made to ask a new question, or acting on anyone but its
     * person: from the menu it is one destructive press in a dialog titled with the person, and the dialog is its step.
     */
    @Test
    fun removingAPersonActsFromItsDialogOnThatPersonWithNoNewQuestion() {
        val b = Bed()
        val e = b.entry("Cy-k9")
        MenuRig.dialogNames(e, "Cy-k9")
        val p = MenuRig.item(e, REMOVE)
        assertTrue(p.destructive, "removing a person is destructive")
        b.push(p)
        b.noAlert("no new question")
        assertEquals(listOf("remove/" + b.cy.userId), b.removed(), "one press removes Cy, and only Cy")
        assertEquals(emptyList(), b.api.counted.asked.filter { it.startsWith("confirm/") }, "nothing else asked")
        b.crashes.none()
    }

    /** Attack: a kept removal acting on the person who now stands where its person stood. */
    @Test
    fun aKeptRemovalActsOnItsOwnPersonOrOnNobody() {
        val b = Bed()
        val first = b.list()
        val keptBo = MenuRig.item(MenuRig.entry(first, "Bo-k9"), REMOVE)
        val keptAnn = MenuRig.item(MenuRig.entry(first, "Ann-k9"), REMOVE)

        // A person added above everyone: the kept removal of Bo removes Bo.
        b.session.account.addContact("Aa-k9", compared = false)
        b.changed()
        b.list()
        b.push(keptBo)
        assertEquals(listOf("remove/" + b.bo.userId), b.removed())

        // Ann went and Cy moved up into her place: the kept removal of Ann removes nobody.
        b.session.account.contacts.remove(b.ann)
        b.changed()
        b.list()
        b.push(keptAnn)
        assertEquals(1, b.removed().size, "Ann went")

        // The person of a kept press went: nothing.
        val keptCy = b.item("Cy-k9", REMOVE)
        b.session.account.contacts.remove(b.cy)
        b.changed()
        b.list()
        b.push(keptCy)
        assertEquals(1, b.removed().size, "Cy went")
        b.noAlert("nothing asked")
        b.crashes.none()
    }
}
