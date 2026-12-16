package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.TrashItemView
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Trash, each deleted item an entry with a menu: Restore and Delete forever where the item allows them. Delete
 * forever asks first, in an alert naming the item with today's words, and its yes deletes the item the menu was opened
 * for, or nothing.
 */
class TrashMenusTest {
    /** The fake, handing its open content with a Trash this bed chooses, and recording every restore and delete forever. */
    private class Trashing(val fake: FakeAppApi) : AppApi by fake {
        var trash: List<TrashItemView>? = null
        var listed: List<TrashItemView> = emptyList()
        var stopped = false
        var stateBusy = false
        val restores = ArrayList<String>()
        val purges = ArrayList<String>()
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override val state: ContentState
                get() = inner.state.let { s -> EntryMenusSeam.stateWith(s, trash, s.attachmentDraft, stateBusy, stopped) }

            override suspend fun openTrash(): ActionResult {
                trash = listed
                return ActionResult.Ok
            }

            override fun closeTrash() {
                trash = null
            }

            override suspend fun restoreFromTrash(itemId: String): ActionResult {
                restores += itemId
                return ActionResult.Ok
            }

            override suspend fun purgeFromTrash(itemId: String): ActionResult {
                purges += itemId
                return ActionResult.Ok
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
        val api = Trashing(fake(FakeScene.VAULTS))
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val actions: IphoneActions get() = screens.actions

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun list(): IphoneRowList = screens.rows
        fun entry(label: String): IphoneEntry = MenuRig.entry(list(), label)
        fun item(label: String, words: String): EntryMenusSeam.MenuPress = MenuRig.item(entry(label), words)
        fun alert(): IphoneRow.Ask = MenuRig.alert(list())
        fun noAlert(why: String) = assertEquals(emptyList(), MenuRig.alerts(list()).map { it.id }, why)

        fun push(p: EntryMenusSeam.MenuPress) {
            MenuRig.push(p)
            seen()
        }

        fun pushRow(p: IphoneRow.Press) {
            MenuRig.pushRow(p)
            seen()
        }

        /** [p] pressed, and the yes of the alert that then stands, where one does. */
        fun act(p: EntryMenusSeam.MenuPress) {
            push(p)
            MenuRig.alerts(list()).singleOrNull()?.let { pushRow(it.yes) }
        }

        fun openWith(items: List<TrashItemView>) {
            api.listed = items
            EntryMenusSeam.openTrash(actions) { seen() }
            assertNotNull(api.trash, "the bed: the Trash is open")
            list()
        }

        /** The Trash's entries in a new order or a new set, as a sync hands them. */
        fun stand(vararg items: TrashItemView) {
            api.trash = items.toList()
            seen()
            list()
        }

        /** A lock: the engine closes the Trash with the content. */
        fun lock() {
            actions.lock()
            api.trash = null
            seen()
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened")
        }
    }

    private companion object {
        val RESTORE: String = IphoneSentences.placeholder(IphonePlaceholder.TRASH_RESTORE).shown()
        val PURGE: String = IphoneSentences.placeholder(IphonePlaceholder.TRASH_PURGE).shown()
        val PURGE_YES: String = IphoneSentences.placeholder(IphonePlaceholder.TRASH_PURGE_CONFIRM).shown()
        val BACK: String = IphoneSentences.placeholder(IphonePlaceholder.ITEM_BACK).shown()
        val CANCEL: String = IphoneText.of(CopyKey.CANCEL).shown()

        val ONE = EntryMenusSeam.trashItem("x1", "k9-one", canRestore = true, canPurge = true)
        val TWO = EntryMenusSeam.trashItem("x2", "k9-two", canRestore = false, canPurge = false)
        val THREE = EntryMenusSeam.trashItem("x3", "k9-three", canRestore = false, canPurge = true)
        val FOUR = EntryMenusSeam.trashItem("x4", "k9-four", canRestore = true, canPurge = true)
        val FIVE = EntryMenusSeam.trashItem("x5", "k9-five", canRestore = true, canPurge = true)
        val SIX = EntryMenusSeam.trashItem("x6", "k9-six", canRestore = true, canPurge = false)
        val ALL = listOf(ONE, TWO, THREE, FOUR, SIX)
    }

    /** Attack: a menu that offers what the item does not allow today, or anything while nothing may change. */
    @Test
    fun eachItemsMenuOffersTodaysPressesUnderTodaysConditionsAndNoMore() {
        val b = Bed()
        b.openWith(ALL)
        val today = listOf(
            "k9-one" to setOf(RESTORE, PURGE),
            "k9-two" to emptySet<String>(),
            "k9-three" to setOf(PURGE),
            "k9-four" to setOf(RESTORE, PURGE),
            "k9-six" to setOf(RESTORE),
        )
        for ((label, offered) in today) {
            val e = b.entry(label)
            assertEquals(offered, MenuRig.enabledWords(e), "$label: the presses that act")
            assertTrue(offered.containsAll(MenuRig.drawnWords(e)), "$label: nothing more: ${MenuRig.drawnWords(e)}")
            e.tap.press(emptyMap())
            b.seen()
            b.noAlert("the entry's own tap: $label")
        }
        for (stopped in listOf(true, false)) {
            b.api.stopped = stopped
            b.api.stateBusy = !stopped
            b.seen()
            for ((label, _) in today) assertEquals(emptySet(), MenuRig.enabledWords(b.entry(label)), "stopped=$stopped: $label")
        }
        b.api.stopped = false
        b.api.stateBusy = false
        b.seen()
        assertEquals(emptyList(), b.api.purges, "drawing and tapping entries delete nothing")
        assertEquals(emptyList(), b.api.restores, "and restore nothing")
        b.crashes.none()
    }

    /**
     * Attack: Delete forever acting from the menu (or the long press, the same list) without its question; a second press,
     * or any other press of the item's menu, that passes the question; an alert that names nothing or uses other words.
     */
    @Test
    fun deleteForeverAsksFirstInAnAlertNamingTheItemWithTodaysWords() {
        val b = Bed()
        b.openWith(ALL)
        assertFalse(b.item("k9-four", RESTORE).destructive, "a restore loses nothing")
        val purge = b.item("k9-one", PURGE)
        assertTrue(purge.destructive, "Delete forever is destructive")
        b.push(purge)
        b.push(purge)
        assertEquals(emptyList(), b.api.purges, "the press only asks")
        var q = b.alert()
        assertTrue(MenuRig.names(q, "k9-one"), "the alert names the item: ${q.question.shown()}")
        assertFalse(MenuRig.names(q, "k9-four"), "and no other")
        assertEquals(PURGE_YES, q.yes.label.shown(), "today's words of the second step")
        assertTrue(q.no.label.shown() in setOf(BACK, CANCEL), "today's words of the way out: ${q.no.label.shown()}")

        // While the alert stands, no press of the item's menu deletes it: only the alert's yes does.
        for (p in MenuRig.menu(b.entry("k9-one")).filter { it.label.shown() != RESTORE }) b.push(p)
        assertEquals(emptyList(), b.api.purges, "no way past the alert")

        if (MenuRig.alerts(b.list()).isEmpty()) b.push(b.item("k9-one", PURGE))
        q = b.alert()
        b.pushRow(q.yes)
        assertEquals(listOf("x1"), b.api.purges, "the yes deletes it forever, once")

        // Restore acts on its own item, as today.
        b.act(b.item("k9-four", RESTORE))
        assertEquals(listOf("x4"), b.api.restores)
        assertEquals(listOf("x1"), b.api.purges)
        b.crashes.none()
    }

    /** Attack: a kept Delete forever or a kept yes acting on the item that now stands where its item stood. */
    @Test
    fun aKeptDeleteForeverOrItsYesActsOnItsOwnItemOrOnNone() {
        val b = Bed()
        b.openWith(listOf(ONE, THREE, FOUR))
        val first = b.list()
        val keptOne = MenuRig.item(MenuRig.entry(first, "k9-one"), PURGE)
        val keptFour = MenuRig.item(MenuRig.entry(first, "k9-four"), PURGE)

        // A new order: the kept press of k9-one asks for k9-one.
        b.stand(FOUR, THREE, ONE)
        b.push(keptOne)
        val q = b.alert()
        assertTrue(MenuRig.names(q, "k9-one"), "k9-one's alert: ${q.question.shown()}")
        assertFalse(MenuRig.names(q, "k9-four") || MenuRig.names(q, "k9-three"), "no other item's")

        // k9-three went and k9-five came first: the kept yes deletes k9-one.
        b.stand(FIVE, ONE, FOUR)
        b.pushRow(q.yes)
        assertEquals(listOf("x1"), b.api.purges)

        // The item of a kept press went and another stands in its place: nothing.
        b.stand(FIVE, ONE)
        b.push(keptFour)
        b.noAlert("k9-four went")

        // The item of an open alert went: its kept yes deletes nothing.
        b.push(b.item("k9-five", PURGE))
        val fiveYes = b.alert().yes
        b.stand(ONE)
        b.pushRow(fiveYes)
        assertEquals(listOf("x1"), b.api.purges, "nothing else deleted")

        // The newest list no longer offers Delete forever for that item: the kept press opens nothing.
        val keptOneAgain = b.item("k9-one", PURGE)
        b.stand(EntryMenusSeam.trashItem("x1", "k9-one", canRestore = true, canPurge = false))
        b.push(keptOneAgain)
        b.noAlert("k9-one may no longer be deleted forever")
        assertEquals(listOf("x1"), b.api.purges)
        b.crashes.none()
    }

    /** Attack: a menu or an alert that outlives a lock, or a kept press or yes that deletes after it. */
    @Test
    fun aLockEndsTheMenuAndTheAlertAndNothingKeptActsAfterIt() {
        val b = Bed()
        b.openWith(ALL)
        val keptMenu = b.item("k9-four", PURGE)
        b.push(b.item("k9-one", PURGE))
        val keptYes = b.alert().yes
        b.lock()
        assertEquals(emptyList(), MenuRig.alerts(b.list()).map { it.id }, "the locked screen holds no alert")
        b.unlock()
        b.openWith(ALL)
        b.noAlert("no alert stands after the lock")
        b.pushRow(keptYes)
        b.push(keptMenu)
        b.noAlert("a press kept from before the lock opens nothing")
        assertEquals(emptyList(), b.api.purges, "nothing kept from before the lock reaches the engine")
        b.crashes.none()
    }

    /** Control (passes today): the acts behind today's Trash presses mean their item wherever it stands. */
    @Test
    fun controlTodaysTrashActsMeanTheirItemWhereverItStands() {
        val b = Bed()
        b.openWith(listOf(ONE, THREE, FOUR))
        val opening = assertNotNull(b.m.trashOpeningOnShow(), "the bed: the Trash's opening")
        b.actions.askPurgeFromTrash("x1", opening)
        b.stand(FOUR, THREE, ONE)
        assertEquals("x1", b.m.trashPurgeAsked, "the second step stands for x1")
        b.actions.purgeFromTrash("x1", opening) {}
        b.seen()
        assertEquals(listOf("x1"), b.api.purges)
        b.actions.restoreFromTrash("x4", opening) {}
        b.seen()
        assertEquals(listOf("x4"), b.api.restores)
        b.crashes.none()
    }
}
