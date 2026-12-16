package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.content.CardExpiryView
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ClientPolicyClamps
import io.silencelen.andvari.core.client.ItemDoc
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** An item's plain fields copied from its own page on the iPhone, each read from the content at the tap only. */
class IphoneItemPlainCopyTest {
    /** What the content answers after the turn: each plain field with a mark added, none of them, or a throw. */
    private enum class Turn { LATER, EMPTY, THROW }

    /** The engine's fake, handing a content that counts its reads of a detail and an expiry, and answers otherwise after a turn. */
    private class Turning(val fake: FakeAppApi) : AppApi by fake {
        var reads = 0
        /** Reads up to this count answer as the engine does; every later one answers as [turn] says. */
        var turnAfter = Int.MAX_VALUE
        var turn = Turn.LATER
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            private fun turned(): Boolean {
                reads++
                if (reads <= turnAfter) return false
                if (turn == Turn.THROW) throw IllegalStateException("the bed: the content throws")
                return true
            }

            override fun itemDetail(itemId: String): ItemDetail? {
                val now = turned()
                val d = inner.itemDetail(itemId) ?: return null
                if (!now) return d
                return if (turn == Turn.EMPTY) {
                    d.copy(username = null, card = d.card?.copy(cardholder = null, expiry = null, postalCode = null))
                } else {
                    d.copy(username = d.username?.plus(LATER), card = d.card?.let { c -> c.copy(cardholder = c.cardholder?.plus(LATER), postalCode = c.postalCode?.plus(LATER)) })
                }
            }

            override fun cardExpiry(itemId: String): CardExpiryView? {
                val now = turned()
                val e = inner.cardExpiry(itemId) ?: return null
                if (!now) return e
                return if (turn == Turn.EMPTY) null else CardExpiryView(e.label, e.expired, e.shortExpiry?.plus(LATER))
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
        val clock = HandClock()
        val api = Turning(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        var login = ""
        var other = ""
        var card = ""
        var halfCard = ""
        var note = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = f.seedLogin(v, "Bank", "rowan-k", "q8-word", "https://bank.example")
            other = f.seedLogin(v, "Mail", "rowan-m", "q8-other-word", "https://mail.example")
            card = f.seed(v, ItemDoc(type = "card", name = "Cd", card = CardData("R K", "4111111111114242", "07", "2031", "q8-cvc", null, "K9")))
            halfCard = f.seed(v, ItemDoc(type = "card", name = "Cd2", card = CardData("R M", "4111111111111111", "07", null, null, null, " ")))
            note = f.seedNote(v, "Plans", "q8-note-body")
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        /** The page of [id] put on show from wherever the list stands. */
        fun show(id: String): IphoneRowList {
            screens.actions.openItem(id)
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        /** The reads of a detail and an expiry that one tap makes to build the list it acts in, counted on [secretCopy]. */
        fun readsOfABuild(secretCopy: IphoneRow.Press): Int {
            val before = api.reads
            secretCopy.tap.clip()
            return api.reads - before
        }

        /** A tap of [copy] whose list is built from what the engine answers, and whose every later read is turned to [turn]. */
        fun tapTurned(copy: IphoneRow.Press, secretCopy: IphoneRow.Press, turn: Turn): IphoneClip? {
            val build = readsOfABuild(secretCopy)
            api.turn = turn
            api.turnAfter = api.reads + build
            val clip = copy.tap.clip()
            api.turnAfter = Int.MAX_VALUE
            return clip
        }
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    private fun copyOf(field: String, item: String) = "$field.copy.$item"

    private fun time(b: Bed): Long = b.m.clipboardClearMs().coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L)

    private val secretRows = listOf(IphoneItemRows.PASSWORD_ROW, IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)

    /** The copy presses of a page but the secrets'. */
    private fun plainCopies(b: Bed, l: IphoneRowList): List<String> =
        b.ids(l).filter { id -> id.contains(".copy.") && secretRows.none { id.startsWith("$it.") } }

    /** Every row of a list as shown: its id, its text and whether it is enabled. */
    private fun look(b: Bed, l: IphoneRowList): List<String> = b.rows(l).map { r ->
        val shown = when (r) {
            is IphoneRow.Title -> r.text.shown()
            is IphoneRow.Line -> r.text.shown() + "|" + r.look
            is IphoneRow.Press -> r.label.shown() + "|" + r.enabled + "|" + r.style
            is IphoneRow.Back -> r.label.shown() + "|" + r.enabled
            is IphoneRow.Field -> r.label.shown() + "|" + r.value.shown() + "|" + r.valueId + "|" + r.mono + "|" + r.masked
            is IphoneRow.Many -> r.entries.joinToString { it.id + ":" + it.title.shown() + ":" + it.detail?.shown() + ":" + it.mark?.shown() }
            is IphoneRow.Header -> r.line.shown() + "|" + r.kind
            else -> ""
        }
        r.id + "|" + shown
    }

    private fun assertCopyPress(b: Bed, p: IphoneRow.Press) {
        assertEquals(words(IphonePlaceholder.ITEM_COPY), p.label.shown(), p.id)
        assertEquals(IphonePressStyle.QUIET, p.style, p.id)
        assertTrue(p.enabled && p.givesClip, p.id)
    }

    /** Attack: the press stands elsewhere, copies another text or time, or copies what the list was built with. */
    @Test
    fun aLoginsUsernameIsCopiedAsReadAtTheTap() {
        val b = Bed()
        val l = b.open(b.login)
        val id = copyOf(IphoneItemRows.USERNAME, b.login)
        val ids = b.ids(l)
        val usernameField = fieldOf(b.rows(l), IphoneItemRows.USERNAME + ".value")
        assertEquals(id, usernameField.clipPress?.id, "held by the value's field")
        assertEquals(ids.indexOf(usernameField.id) + 1, ids.indexOf(id), "directly after the value")
        val copy = b.press(id, l)
        assertCopyPress(b, copy)
        val clip = assertNotNull(copy.tap.clip(), "a clip")
        assertEquals("rowan-k", clip.text)
        assertEquals(time(b), clip.goneAfterMs)

        val secretCopy = b.press(copyOf(IphoneItemRows.PASSWORD_ROW, b.login), l)
        val later = assertNotNull(b.tapTurned(copy, secretCopy, Turn.LATER), "a clip read at the tap")
        assertEquals("rowan-k$LATER", later.text, "the text the content answers at the tap")
        b.crashes.none()
    }

    /** Attack: a card's field has no press or one at another place, a press stands where Android has none, or the expiry copies its long form. */
    @Test
    fun aCardsFieldsHaveTheirPressesAndNothingElseHasOne() {
        val b = Bed()
        val c = b.open(b.card)
        val ids = b.ids(c)
        val expected = listOf(IphoneItemRows.CARDHOLDER, IphoneItemRows.EXPIRY, IphoneItemRows.POSTAL).map { copyOf(it, b.card) }
        assertEquals(expected, plainCopies(b, c))
        for (field in listOf(IphoneItemRows.CARDHOLDER, IphoneItemRows.EXPIRY, IphoneItemRows.POSTAL)) {
            val held = fieldOf(b.rows(c), "$field.value")
            assertEquals(copyOf(field, b.card), held.clipPress?.id, "$field: held by the value's field")
            assertEquals(ids.indexOf(held.id) + 1, ids.indexOf(copyOf(field, b.card)), "$field: directly after the value")
            assertCopyPress(b, b.press(copyOf(field, b.card), c))
        }
        val expiry = assertNotNull(b.m.content.value?.cardExpiry(b.card), "the bed: an expiry")
        val short = assertNotNull(expiry.shortExpiry, "the bed: a short form")
        assertTrue(short != expiry.label, "the bed: the short form is not the label")
        assertEquals("R K", b.press(copyOf(IphoneItemRows.CARDHOLDER, b.card), c).tap.clip()?.text)
        assertEquals(short, b.press(copyOf(IphoneItemRows.EXPIRY, b.card), c).tap.clip()?.text)
        assertEquals("K9", b.press(copyOf(IphoneItemRows.POSTAL, b.card), c).tap.clip()?.text)
        assertEquals(time(b), b.press(copyOf(IphoneItemRows.EXPIRY, b.card), c).tap.clip()?.goneAfterMs)

        val secretCopy = b.press(copyOf(IphoneItemRows.CARD_NUMBER, b.card), c)
        val turned = listOf(IphoneItemRows.CARDHOLDER to "R K$LATER", IphoneItemRows.EXPIRY to "$short$LATER", IphoneItemRows.POSTAL to "K9$LATER")
        for ((field, text) in turned) {
            val clip = b.tapTurned(b.press(copyOf(field, b.card), b.screens.rows), secretCopy, Turn.LATER)
            assertEquals(text, clip?.text, "$field: the text the content answers at the tap")
        }
        val h = b.show(b.halfCard)
        assertNull(b.m.content.value?.cardExpiry(b.halfCard)?.shortExpiry, "the bed: no short form")
        assertTrue(b.m.content.value?.itemDetail(b.halfCard)?.card?.postalCode.isNullOrBlank(), "the bed: a blank postal code")
        assertEquals(listOf(copyOf(IphoneItemRows.CARDHOLDER, b.halfCard)), plainCopies(b, h), "no expiry's and no blank postal code's press")

        val l = b.show(b.login)
        assertEquals(listOf(copyOf(IphoneItemRows.USERNAME, b.login), copyOf(IphoneItemRows.ADDRESS + ".0", b.login)), plainCopies(b, l), "the name has none; the website has its own")

        val n = b.show(b.note)
        assertEquals(emptyList(), plainCopies(b, n), "a note has none")
        b.crashes.none()
    }

    /** Attack: a press kept from one item's page copies on another's, after back, or in the next opening. */
    @Test
    fun aKeptPressCopiesNothingAnywhereElse() {
        val b = Bed()
        val l = b.open(b.login)
        val kept = b.press(copyOf(IphoneItemRows.USERNAME, b.login), l)
        val keptCard = b.press(copyOf(IphoneItemRows.CARDHOLDER, b.card), b.show(b.card))

        val o = b.show(b.other)
        assertNull(kept.tap.clip(), "on another item's page")
        assertNull(keptCard.tap.clip(), "a card's on another item's page")
        assertEquals("rowan-m", b.press(copyOf(IphoneItemRows.USERNAME, b.other), o).tap.clip()?.text, "the bed: the other page copies its own")

        assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK, o)).tap.press(emptyMap())
        b.screens.rows
        assertNull(b.m.itemOnShow.value, "the bed: back")
        assertNull(kept.tap.clip(), "after back")

        b.open(b.login)
        val again = b.screens.rows
        b.press(IphoneVaultRows.LOCK, again).tap.press(emptyMap())
        b.seen()
        b.unlock()
        b.open(b.login)
        b.screens.rows
        assertNull(kept.tap.clip(), "in the next opening")
        assertEquals("rowan-k", b.press(copyOf(IphoneItemRows.USERNAME, b.login)).tap.clip()?.text, "the bed: the new page copies")
        b.crashes.none()
    }

    /** Attack: a copy gives a text of an item deleted since, or a field emptied since, the list was built. */
    @Test
    fun aFieldThatHasGoneGivesNoClip() {
        val b = Bed()
        val c = b.open(b.card)
        val fields = listOf(IphoneItemRows.CARDHOLDER, IphoneItemRows.EXPIRY, IphoneItemRows.POSTAL)
        val kept = fields.map { b.press(copyOf(it, b.card), c) }
        b.api.turn = Turn.EMPTY
        b.api.turnAfter = b.api.reads
        kept.forEachIndexed { i, p -> assertNull(p.tap.clip(), "${fields[i]}: emptied") }
        b.api.turnAfter = Int.MAX_VALUE

        val l = b.show(b.login)
        val user = b.press(copyOf(IphoneItemRows.USERNAME, b.login), l)
        b.api.turn = Turn.EMPTY
        b.api.turnAfter = b.api.reads
        assertNull(user.tap.clip(), "the username emptied")
        b.api.turnAfter = Int.MAX_VALUE

        val again = b.press(copyOf(IphoneItemRows.USERNAME, b.login))
        b.crashes.scope.launch { b.fake().deleteItem(b.login) }
        assertNull(b.fake().itemDetail(b.login), "the bed: deleted")
        assertNull(again.tap.clip(), "an item that has gone gives no clip")
        b.crashes.none()
    }

    /** Attack: a copy press is enabled while busy, or a throw at the tap escapes or gives a clip. */
    @Test
    fun busyAndAThrowGiveNoClip() {
        val b = Bed()
        val s = b.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val pages = listOf(b.login to listOf(IphoneItemRows.USERNAME), b.card to listOf(IphoneItemRows.CARDHOLDER, IphoneItemRows.EXPIRY, IphoneItemRows.POSTAL))
        for ((item, fields) in pages) {
            b.screens.actions.openItem(item)
            val page = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
            for (f in fields) assertFalse(b.press(copyOf(f, item), page).enabled, "busy: no copy of $f")
            val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
            for (f in fields) assertTrue(b.press(copyOf(f, item), free).enabled, "free: $f")
        }

        val l = b.show(b.login)
        val copy = b.press(copyOf(IphoneItemRows.USERNAME, b.login), l)
        val secretCopy = b.press(copyOf(IphoneItemRows.PASSWORD_ROW, b.login), l)
        assertNull(b.tapTurned(copy, secretCopy, Turn.THROW), "a throw gives no clip")
        b.crashes.none()
    }

    /** Attack: a copy changes a row but its own sign, holds its text in the model, or moves a flow but the item on show. */
    @Test
    fun aCopyChangesNothingButItsOwnSign() {
        val b = Bed()
        for ((item, field) in listOf(b.login to IphoneItemRows.USERNAME, b.card to IphoneItemRows.EXPIRY, b.card to IphoneItemRows.POSTAL)) {
            b.screens.actions.openItem(item)
            val l = b.screens.rows
            val before = look(b, l)
            val flows = watchedOf(b.m).map { it.second.value }
            val press = copyOf(field, item)
            val text = assertNotNull(b.press(press, l).tap.clip(), "$field: the bed: a clip").text
            val after = b.screens.rows
            val said = "$field.copy.said"
            assertEquals(
                before.filter { !it.startsWith("$press|") },
                look(b, after).filter { !it.startsWith("$press|") && !it.startsWith("$said|") },
                "$field: the rows but the press and its sign are as they were",
            )
            assertEquals(words(IphonePlaceholder.ITEM_COPIED), b.press(press, after).label.shown(), "$field: the press's sign")
            assertEquals(b.ids(after).indexOf(press) + 1, b.ids(after).indexOf(said), "$field: its line directly after it")
            watchedOf(b.m).forEachIndexed { i, (part, flow) -> if (part != IphoneScreenPart.ITEM) assertSame(flows[i], flow.value, "$field: no other flow moved") }
            val held = assertNotNull(b.m.itemOnShow.value)
            assertEquals(item, held.itemId)
            assertEquals("$field.copy", held.copied, "$field: the model holds the press's mark")
            assertTrue(held.shown.isEmpty(), "$field: and no shown text")
            assertFalse(held.copied.orEmpty().contains(text) || held.toString().contains(text), "$field: the model holds no copied text")
        }
        b.crashes.none()
    }

    /** Attack: a scene builds no list with a page open, or an id stands twice on a page. */
    @Test
    fun everySceneBuildsAndNoIdStandsTwice() {
        for (scene in FakeScene.entries) {
            val c = KitBed(scene)
            val screens = IphoneScreens(c.m, c.crashes.scope, {})
            val content = c.fake.fakeContent
            val items = ArrayList<String>()
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val v = FakeVaultContent.PERSONAL_VAULT_ID
                items += content.seedLogin(v, "Bank", "rowan-k", "q8-scene-word", "https://bank.example")
                items += content.seed(v, ItemDoc(type = "card", name = "Cd", card = CardData("R K", "4111111111114242", "07", "2031", "q8-cvc", null, "K9")))
            }
            for (item in items.ifEmpty { listOf("") }) {
                if (item.isNotEmpty()) screens.actions.openItem(item)
                val l = screens.rows
                assertTrue(l.rows.isNotEmpty(), "$scene: a list")
                val ids = ArrayList<String>().also { out -> IphoneForm.walk(l.rows) { out += it.id } }.filter { !it.startsWith("frame.") }
                assertTrue(ids.none { it.startsWith("drawFailed") }, "$scene: built")
                assertEquals(ids.toSet().size, ids.size, "$scene: no id twice")
                if (item.isNotEmpty() && IphoneItemRows.NAME in ids) assertTrue(ids.any { it.endsWith(".copy.$item") }, "$scene: a copy press")
            }
        }
        val b = Bed()
        for (item in listOf(b.login, b.other, b.card, b.halfCard, b.note)) {
            b.screens.actions.openItem(item)
            val ids = b.ids()
            assertEquals(ids.toSet().size, ids.size, "no id twice")
        }
        b.crashes.none()
    }

    private companion object {
        const val LATER = "-q8-later"
    }
}
