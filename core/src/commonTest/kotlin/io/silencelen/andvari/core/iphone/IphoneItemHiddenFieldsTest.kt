package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ClientPolicyClamps
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** An item's secrets on its own page on the iPhone: shown, hidden and copied, each read from the engine at a press only. */
class IphoneItemHiddenFieldsTest {
    /**
     * The engine's fake with its ask, counting every read of a secret (through the ask, as the page's Show and Copy read,
     * and through its content, which no press may read), and able to answer null or throw instead.
     */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var reveals = 0
        var answersNull = false
        var throws = false
        private var handed: Content? = null

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            reveals++
            if (throws) throw IllegalStateException("the bed: the engine throws")
            if (answersNull) return onResult(null)
            fake.requestSecret(itemId, field, use, onResult)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                reveals++
                if (throws) throw IllegalStateException("the bed: the engine throws")
                return if (answersNull) null else inner.revealSecret(itemId, field)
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
        val api = Counting(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val word = "q7-shown-word"
        val num = "4111111111114242"
        val cvc = "q7-cvc-text"
        val body = "q7-note-body"
        val cardBody = "q7-card-body"
        val all get() = listOf(word, num, cvc, body, cardBody)
        var login = ""
        var other = ""
        var card = ""
        var note = ""
        var bareLogin = ""
        var bareCard = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = f.seedLogin(v, "Bank", "rowan-k", word, "https://bank.example")
            other = f.seedLogin(v, "Mail", "rowan-m", "q7-other-word", "https://mail.example")
            card = f.seed(v, ItemDoc(type = "card", name = "Cd", notes = cardBody, card = CardData("R K", num, "07", "2031", cvc, null, "K9")))
            note = f.seedNote(v, "Plans", body)
            bareLogin = f.seed(v, ItemDoc(type = "login", name = "Bare", login = LoginData("rowan-k", null, listOf("https://bank.example"))))
            bareCard = f.seed(v, ItemDoc(type = "card", name = "Cd2", card = CardData("R K", null, "07", "2031", null, null, "K9")))
            // These cases are of what the page shows and holds, not of the ask (IphoneOneRoadTest has those): it is off.
            api.fake.askOff()
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun line(id: String, list: IphoneRowList = screens.rows): IphoneRow.Line = assertIs(row(id, list), id)
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)
        fun field(id: String, list: IphoneRowList = screens.rows): IphoneRow.Field = assertIs(row(id, list), id)

        /** What the field whose value carries [valueId] shows as its value. */
        fun value(valueId: String, list: IphoneRowList = screens.rows): String = fieldValue(rows(list), valueId)

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        /** Every text a list shows, its ids and its key, and every flow of the model as printed. */
        fun everything(list: IphoneRowList?): List<String> =
            (list?.let { textsOf(rows(it)) + ids(it) + it.screenKey }.orEmpty()) + watchedTexts(m)
    }

    private fun words(p: IphonePlaceholder): String = IphoneSentences.placeholder(p).shown()

    private fun texts(rows: List<IphoneRow>): List<String> = textsOf(rows)

    private fun secretIds(field: String, item: String) = listOf(field, "$field.value", "$field.show.$item", "$field.copy.$item")

    private fun shownOf(b: Bed): Map<SecretField, String> = b.m.itemOnShow.value?.shown.orEmpty()

    private fun noneHolds(b: Bed, text: String, list: IphoneRowList?, what: String) {
        assertTrue(b.everything(list).none { it.contains(text) }, "$what: nothing holds the text")
        assertTrue(shownOf(b).values.none { it.contains(text) }, "$what: the item on show holds no text")
    }

    /** Attack: a page asks the engine before a press, a show asks twice or lands in another row, or a hide asks again. */
    @Test
    fun aShowReadsTheSecretOnceAndAHideTakesItAway() {
        val b = Bed()
        val l = b.open(b.login)
        val f = IphoneItemRows.PASSWORD_ROW
        assertEquals(words(IphonePlaceholder.ITEM_PASSWORD), b.field(f, l).label.shown())
        assertEquals("$f.value", b.field(f, l).valueId)
        assertTrue(b.field(f, l).masked, "the field is masked")
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", l))
        val show = b.press("$f.show.${b.login}", l)
        assertEquals(words(IphonePlaceholder.ITEM_REVEAL), show.label.shown())
        assertEquals(IphonePressStyle.QUIET, show.style)
        assertTrue(show.enabled)
        val copy = b.press("$f.copy.${b.login}", l)
        assertEquals(words(IphonePlaceholder.ITEM_COPY), copy.label.shown())
        assertTrue(!copy.givesClip && copy.handsClip && copy.enabled, "a copy that hands its text over through its run")
        assertEquals(0, b.api.reveals, "nothing asked before a press")
        noneHolds(b, b.word, l, "before a press")

        show.tap.press(emptyMap())
        assertEquals(1, b.api.reveals, "asked once")
        val shown = b.screens.rows
        assertEquals(b.word, b.value("$f.value", shown))
        val others = b.rows(shown).filter { it.id != f }
        assertTrue(texts(others).none { it.contains(b.word) }, "in no other row")
        assertFalse(b.field(f, shown).label.shown().contains(b.word), "not in the field's label")
        assertTrue(b.ids(shown).none { it.contains(b.word) } && !shown.screenKey.contains(b.word), "in no id")
        assertEquals(mapOf(SecretField.PASSWORD to b.word), shownOf(b))
        assertTrue(b.ids(shown).none { it == "$f.show.${b.login}" }, "no show press while shown")
        val hide = b.press("$f.hide.${b.login}", shown)
        assertEquals(words(IphonePlaceholder.ITEM_HIDE), hide.label.shown())
        assertEquals(1, b.api.reveals, "building again asks nothing")

        hide.tap.press(emptyMap())
        val hidden = b.screens.rows
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", hidden))
        assertEquals(words(IphonePlaceholder.ITEM_REVEAL), b.press("$f.show.${b.login}", hidden).label.shown())
        noneHolds(b, b.word, hidden, "after the hide")
        assertEquals(1, b.api.reveals, "the hide asked nothing")
        assertTrue(b.ids(hidden).none { it == "$f.hide.${b.login}" }, "no hide press while hidden")
        b.crashes.none()
    }

    /** Attack: a press drawn to hide, tapped again once the text is hidden, reads the engine and shows the text. */
    @Test
    fun aPressDrawnToHideNeverShows() {
        for (rebuild in listOf(true, false)) {
            val b = Bed()
            val f = IphoneItemRows.PASSWORD_ROW
            val l = b.open(b.login)
            b.press("$f.show.${b.login}", l).tap.press(emptyMap())
            assertEquals(1, b.api.reveals, "$rebuild: asked once")
            val hide = b.press("$f.hide.${b.login}", b.screens.rows)
            hide.tap.press(emptyMap())
            if (rebuild) b.screens.rows
            hide.tap.press(emptyMap())
            assertEquals(1, b.api.reveals, "$rebuild: asked once in all")
            val after = b.screens.rows
            assertEquals(IphoneItemRows.MASK, b.value("$f.value", after), "$rebuild: the mask")
            assertTrue(shownOf(b).isEmpty(), "$rebuild: the item on show holds no text")
            noneHolds(b, b.word, after, "$rebuild: after two taps")
            b.crashes.none()
        }
    }

    /** Attack: a press drawn to show, tapped again once the text is shown, hides it or asks the engine again. */
    @Test
    fun aPressDrawnToShowNeverHides() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val show = b.press("$f.show.${b.login}", b.open(b.login))
        show.tap.press(emptyMap())
        val shown = b.screens.rows
        show.tap.press(emptyMap())
        assertEquals(1, b.api.reveals, "asked once")
        val after = b.screens.rows
        assertEquals(b.word, b.value("$f.value", after), "the value stays shown")
        assertEquals(mapOf(SecretField.PASSWORD to b.word), shownOf(b))
        assertTrue(b.ids(after).contains("$f.hide.${b.login}"), "the hide press")
        assertFalse(b.ids(after).contains("$f.show.${b.login}"), "no show press")
        assertTrue(b.ids(shown).contains("$f.hide.${b.login}"))
        b.crashes.none()
    }

    /** Attack: a hide press kept from one page of an item is tapped on a later page of it, where the text is hidden. */
    @Test
    fun aKeptHidePressOfAnEarlierPageReadsNothing() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val l = b.open(b.login)
        b.press("$f.show.${b.login}", l).tap.press(emptyMap())
        val keptHide = b.press("$f.hide.${b.login}", b.screens.rows)
        assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK)).tap.press(emptyMap())
        val again = b.open(b.login)
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", again))
        val asked = b.api.reveals
        keptHide.tap.press(emptyMap())
        assertEquals(asked, b.api.reveals, "nothing read")
        assertTrue(shownOf(b).isEmpty(), "nothing shown")
        assertEquals(IphoneItemRows.MASK, b.value("$f.value"))
        b.crashes.none()
    }

    /** Attack: a field's show and hide presses share an id, or both stand, or an id stands twice. */
    @Test
    fun aFieldHasTheShowIdWhileHiddenAndTheHideIdWhileShown() {
        val b = Bed()
        val l = b.open(b.card)
        val fields = listOf(IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)
        for (f in fields) {
            assertTrue(b.ids(l).contains("$f.show.${b.card}") && !b.ids(l).contains("$f.hide.${b.card}"), "$f hidden")
        }
        for (f in fields) b.press("$f.show.${b.card}").tap.press(emptyMap())
        val shown = b.screens.rows
        for (f in fields) {
            assertTrue(b.ids(shown).contains("$f.hide.${b.card}") && !b.ids(shown).contains("$f.show.${b.card}"), "$f shown")
        }
        assertEquals(b.ids(shown).toSet().size, b.ids(shown).size, "no id twice")
        b.crashes.none()
    }

    /** Attack: a secret's row stands where the detail has none, at another place than Android's, or a bare item draws one. */
    @Test
    fun theSecretsRowsStandOnlyWhereTheItemHasThemAtAndroidsPlaces() {
        val b = Bed()
        val back = listOf(IphoneItemRows.BACK, IphoneItemRows.NAME, IphoneItemRows.KIND)
        fun tail(id: String) = listOf(IphoneItemRows.HISTORY_OPEN + "." + id, IphoneItemEditRows.ROOT + "." + id, IphoneItemRows.DELETE + "." + id, IphoneItemRows.MOVE + "." + id, IphoneVaultRows.LOCK)
        fun page(id: String): List<String> {
            val l = b.open(id)
            // A field's id, then its value's id, then the presses it holds.
            val ids = b.rows(l).flatMap { r -> if (r is IphoneRow.Field) listOf(r.id, r.valueId) else listOf(r.id) }.filter { it.startsWith("vault.") }
            assertEquals(ids.toSet().size, ids.size, "no id twice")
            assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK, l)).tap.press(emptyMap())
            return ids
        }
        assertEquals(
            back + listOf(IphoneItemRows.USERNAME, IphoneItemRows.USERNAME + ".value", "${IphoneItemRows.USERNAME}.copy.${b.login}") + secretIds(IphoneItemRows.PASSWORD_ROW, b.login) +
                listOf(IphoneItemRows.ADDRESS + ".0", IphoneItemRows.ADDRESS + ".0.value", "${IphoneItemRows.ADDRESS}.0.open.${b.login}", "${IphoneItemRows.ADDRESS}.0.copy.${b.login}") +
                listOf(IphoneItemRows.STATUS_GAP, IphoneItemRows.HEALTH_STRENGTH, IphoneItemRows.HEALTH_USED, IphoneItemRows.STATUS_END) + tail(b.login),
            page(b.login),
        )
        assertEquals(
            back + listOf(IphoneItemRows.CARDHOLDER, IphoneItemRows.CARDHOLDER + ".value", "${IphoneItemRows.CARDHOLDER}.copy.${b.card}") + secretIds(IphoneItemRows.CARD_NUMBER, b.card) +
                listOf(IphoneItemRows.EXPIRY, IphoneItemRows.EXPIRY + ".value", "${IphoneItemRows.EXPIRY}.copy.${b.card}") + secretIds(IphoneItemRows.CARD_CODE, b.card) +
                listOf(IphoneItemRows.POSTAL, IphoneItemRows.POSTAL + ".value", "${IphoneItemRows.POSTAL}.copy.${b.card}") + secretIds(IphoneItemRows.NOTES, b.card) + tail(b.card),
            page(b.card),
        )
        assertEquals(back + secretIds(IphoneItemRows.NOTES, b.note) + tail(b.note), page(b.note))
        val secrets = listOf(IphoneItemRows.PASSWORD_ROW, IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)
        for (bare in listOf(b.bareLogin, b.bareCard)) {
            assertTrue(page(bare).none { id -> secrets.any { id == it || id.startsWith("$it.") } }, "a bare item has no secret's row")
        }
        val l = b.open(b.card)
        assertEquals(words(IphonePlaceholder.ITEM_CARD_NUMBER), b.field(IphoneItemRows.CARD_NUMBER, l).label.shown())
        assertEquals(words(IphonePlaceholder.ITEM_CARD_CODE), b.field(IphoneItemRows.CARD_CODE, l).label.shown())
        assertEquals(words(IphonePlaceholder.ITEM_NOTES), b.field(IphoneItemRows.NOTES, l).label.shown())
        // A hidden card number shows two bullets and the last four its summary gives; every other secret the mask.
        assertEquals("••4242", b.value("${IphoneItemRows.CARD_NUMBER}.value", l))
        for (f in listOf(IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)) {
            assertEquals(IphoneItemRows.MASK, b.value("$f.value", l), f)
        }
        b.press("${IphoneItemRows.CARD_CODE}.show.${b.card}", l).tap.press(emptyMap())
        val shown = b.screens.rows
        assertEquals(b.cvc, b.value("${IphoneItemRows.CARD_CODE}.value", shown))
        assertEquals("••4242", b.value("${IphoneItemRows.CARD_NUMBER}.value", shown), "the other secrets stay hidden")
        assertEquals(IphoneItemRows.MASK, b.value("${IphoneItemRows.NOTES}.value", shown))
        assertEquals(1, b.api.reveals)
        b.crashes.none()
    }

    /** Attack: a copy reads nothing at its tap, keeps what it read, shows it, or copies an item that has gone. */
    @Test
    fun aCopyReadsAtItsTapAndKeepsNothing() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val l = b.open(b.login)
        val copy = b.press("$f.copy.${b.login}", l)
        assertEquals(0, b.api.reveals)
        val clip = assertNotNull(b.screens.copyStored(copy.tap), "a clip")
        assertEquals(b.word, clip.text)
        assertEquals(b.m.clipboardClearMs().coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L), clip.goneAfterMs)
        assertEquals(1, b.api.reveals, "asked at the tap")
        val after = b.screens.rows
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", after))
        assertEquals(words(IphonePlaceholder.ITEM_REVEAL), b.press("$f.show.${b.login}", after).label.shown())
        noneHolds(b, b.word, after, "after a copy")
        assertTrue(shownOf(b).isEmpty())
        // What the copy changes: only its own sign, the press's mark in the model and its line after the press.
        assertEquals("$f.copy", b.m.itemOnShow.value?.copied, "the model holds the press's mark")
        assertEquals(words(IphonePlaceholder.ITEM_COPIED), b.press("$f.copy.${b.login}", after).label.shown(), "the press's sign")
        assertEquals(b.ids(after).indexOf("$f.copy.${b.login}") + 1, b.ids(after).indexOf("$f.copy.said"), "its line directly after it")

        val kept = b.press("$f.copy.${b.login}", after)
        b.crashes.scope.launch { b.fake().deleteItem(b.login) }
        assertNull(b.fake().itemDetail(b.login), "the bed: deleted")
        val asked = b.api.reveals
        assertNull(b.screens.copyStored(kept.tap), "an item that has gone gives no clip")
        assertEquals(asked, b.api.reveals, "and asks nothing")
        b.crashes.none()
    }

    /** Attack: the clip's time is a fixed number and not the account's policy. */
    @Test
    fun aCopysTimeFollowsTheAccountsPolicy() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        b.press(IphoneVaultRows.LOCK, b.screens.rows).tap.press(emptyMap())
        b.seen()
        val server = assertNotNull(b.api.fake.script.server(assertNotNull(b.api.snapshot.locked).prompt.instance.origin))
        server.clipboardClearSeconds = 12
        b.unlock()
        assertEquals(12_000L, b.m.clipboardClearMs(), "the bed: the policy is read")
        val l = b.open(b.login)
        val clip = assertNotNull(b.screens.copyStored(b.press("$f.copy.${b.login}", l).tap), "a clip")
        assertEquals(12_000L, clip.goneAfterMs)
        b.crashes.none()
    }

    /** Attack: a shown text outlives the page: back, another item, a lock, a sign-out, the server's end or the close keeps it. */
    @Test
    fun everyRoadAwayLetsGoOfTheShownText() {
        for (how in listOf("back", "other", "press", "idle", "signOut", "serverEnd", "close")) {
            val b = Bed()
            val f = IphoneItemRows.PASSWORD_ROW
            val l = b.open(b.login)
            b.press("$f.show.${b.login}", l).tap.press(emptyMap())
            assertEquals(b.word, b.value("$f.value"), "$how: the bed: shown")
            val page = b.screens.rows
            when (how) {
                "back" -> assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK, page)).tap.press(emptyMap())
                "other" -> b.screens.actions.openItem(b.other)
                "press" -> b.press(IphoneVaultRows.LOCK, page).tap.press(emptyMap())
                "idle" -> {
                    b.clock.now += IphoneTrustModel.DEFAULT_AUTO_LOCK_MS + 1
                    b.m.tick()
                }
                "signOut" -> b.m.run({ signOut() })
                "serverEnd" -> b.api.fake.script.sessionEndedByServer()
                else -> b.m.close()
            }
            b.seen()
            if (how == "other") {
                assertEquals(b.other, b.m.itemOnShow.value?.itemId, "$how: the other item")
            } else {
                assertNull(b.m.itemOnShow.value, "$how: no item")
            }
            noneHolds(b, b.word, if (how == "close") null else b.screens.rows, how)
            b.crashes.none()
            if (how !in listOf("back", "other", "press", "idle")) continue
            if (how == "press" || how == "idle") b.unlock()
            b.m.closeItem()
            val again = b.open(b.login)
            assertEquals(IphoneItemRows.MASK, b.value("$f.value", again), "$how: opened again, the mask")
            noneHolds(b, b.word, again, "$how, opened again")
            assertEquals(1, b.api.reveals, "$how: asked once in all")
            b.crashes.none()
        }
    }

    /** Attack: a press kept from one item's page, or from before a lock, shows or copies another item's or reads the engine. */
    @Test
    fun keptPressesActOnlyOnTheirOwnItem() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val a = b.open(b.login)
        // Each press found by what it is, not by the id it carries.
        fun pressOf(start: String, list: IphoneRowList): IphoneRow.Press =
            b.rows(list).filterIsInstance<IphoneRow.Press>().single { it.id.startsWith(start) }
        val keptShow = pressOf("$f.show", a)
        val keptCopy = pressOf("$f.copy", a)
        assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK, a)).tap.press(emptyMap())
        val o = b.open(b.other)
        keptShow.tap.press(emptyMap())
        assertNull(b.screens.copyStored(keptCopy.tap), "no clip from another page")
        val after = b.screens.rows
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", after), "the other item stays hidden")
        assertTrue(shownOf(b).isEmpty())
        assertEquals(0, b.api.reveals, "nothing asked")
        assertTrue(pressOf("$f.show", o).enabled, "the bed: the other page has its own press")

        assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK)).tap.press(emptyMap())
        val l = b.open(b.login)
        val beforeShow = pressOf("$f.show", l)
        val beforeCopy = pressOf("$f.copy", l)
        b.press(IphoneVaultRows.LOCK, l).tap.press(emptyMap())
        b.seen()
        b.unlock()
        beforeShow.tap.press(emptyMap())
        assertNull(b.screens.copyStored(beforeCopy.tap), "the list of the next opening: no clip")
        assertEquals(0, b.api.reveals, "the list of the next opening: nothing asked")
        val next = b.open(b.login)
        beforeShow.tap.press(emptyMap())
        assertNull(b.screens.copyStored(beforeCopy.tap), "the page of the next opening: no clip")
        assertEquals(IphoneItemRows.MASK, b.value("$f.value", next))
        assertTrue(shownOf(b).isEmpty())
        assertEquals(0, b.api.reveals, "the page of the next opening: nothing asked")
        b.crashes.none()
    }

    /** Attack: a press of a secret is enabled while busy, a null reveal holds something, or a throw escapes or leaves a text. */
    @Test
    fun busyANullRevealAndAThrowHoldNothing() {
        val b = Bed()
        b.screens.actions.openItem(b.login)
        val s = b.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val page = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        val f = IphoneItemRows.PASSWORD_ROW
        assertFalse(b.press("$f.show.${b.login}", page).enabled, "busy: no show")
        assertFalse(b.press("$f.copy.${b.login}", page).enabled, "busy: no copy")
        val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.press("$f.show.${b.login}", free).enabled && b.press("$f.copy.${b.login}", free).enabled, "free: enabled")

        b.api.answersNull = true
        b.screens.actions.showSecret(b.login, SecretField.PASSWORD)
        assertEquals(1, b.api.reveals)
        assertTrue(shownOf(b).isEmpty(), "a null answer holds nothing")
        assertEquals(IphoneItemRows.MASK, b.value("$f.value"))
        assertNull(b.screens.copyStored(b.press("$f.copy.${b.login}").tap), "a null answer gives no clip")
        b.api.answersNull = false

        b.api.throws = true
        b.press("$f.show.${b.login}").tap.press(emptyMap())
        assertNotNull(b.m.wentWrong.value, "the fault is said")
        assertTrue(shownOf(b).isEmpty(), "a throw holds nothing")
        b.m.dismissWentWrong()
        assertNull(b.screens.copyStored(b.press("$f.copy.${b.login}").tap), "a throw gives no clip")
        assertNotNull(b.m.wentWrong.value, "the fault is said")
        b.api.throws = false
        noneHolds(b, b.word, b.screens.rows, "after the faults")
        b.crashes.none()
    }

    /** Attack: a scene builds no list with a page open, an id stands twice, or the list's key carries a shown text. */
    @Test
    fun everySceneBuildsAndTheKeyNeverCarriesAShownText() {
        for (scene in FakeScene.entries) {
            val c = KitBed(scene)
            val screens = IphoneScreens(c.m, c.crashes.scope, {})
            val content = c.fake.fakeContent
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seedNote(FakeVaultContent.PERSONAL_VAULT_ID, "Plans", "q7-scene-body")
                screens.actions.openItem(id)
                screens.actions.showSecret(id, SecretField.NOTES)
            }
            val l = screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val ids = ArrayList<String>().also { out -> IphoneForm.walk(l.rows) { out += it.id } }.filter { !it.startsWith("frame.") }
            assertTrue(ids.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(ids.toSet().size, ids.size, "$scene: no id twice")
            assertFalse(l.screenKey.contains("q7-scene-body"), "$scene: not in the key")
            assertTrue(ids.none { it.contains("q7-scene-body") }, "$scene: not in an id")
        }
        val b = Bed()
        b.open(b.card)
        for (f in listOf(IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES)) {
            b.press("$f.show.${b.card}").tap.press(emptyMap())
        }
        val l = b.screens.rows
        assertEquals(listOf(b.num, b.cvc, b.cardBody), listOf(IphoneItemRows.CARD_NUMBER, IphoneItemRows.CARD_CODE, IphoneItemRows.NOTES).map { b.value("$it.value", l) })
        assertTrue(b.all.none { l.screenKey.contains(it) }, "no shown text in the key")
        assertEquals(b.ids(l).toSet().size, b.ids(l).size, "no id twice")
        b.crashes.none()
    }

    /** The sentence a field's [IphoneRow.Field.spoken] gives, by its key; null where it has none. */
    private fun spokenKey(f: IphoneRow.Field): IphonePlaceholder? = f.spoken?.let { assertIs<IphoneText.Ph>(it).placeholder }

    /** Attack: the mask is longer or shorter than eight, or holds a character that is not a bullet. */
    @Test
    fun theMaskIsExactlyEightBullets() {
        assertEquals(8, IphoneItemRows.MASK.length)
        assertTrue(IphoneItemRows.MASK.all { it == '•' }, "every character a bullet")
    }

    /** Attack: a hidden password is spoken as its dots, or a shown one is still spoken as hidden. */
    @Test
    fun aHiddenPasswordShowsTheMaskAndIsSpokenAsHidden() {
        val b = Bed()
        val f = IphoneItemRows.PASSWORD_ROW
        val l = b.open(b.login)
        val hidden = b.field(f, l)
        assertEquals(IphoneItemRows.MASK, hidden.value.shown())
        assertTrue(hidden.masked, "masked")
        assertEquals(IphonePlaceholder.ITEM_HIDDEN_VALUE_SPOKEN, spokenKey(hidden))
        assertEquals("Hidden", hidden.spoken?.shown())
        b.press("$f.show.${b.login}", l).tap.press(emptyMap())
        val shown = b.field(f)
        assertNull(shown.spoken, "a shown value is read as it stands")
        assertEquals(b.word, shown.value.shown())
        assertFalse(shown.masked)
        b.crashes.none()
    }

    /** Attack: a hidden card number shows more than its last four, is spoken as dots, or was read to find them. */
    @Test
    fun aHiddenCardNumberShowsTwoBulletsAndItsLastFour() {
        val b = Bed()
        val l = b.open(b.card)
        val n = b.field(IphoneItemRows.CARD_NUMBER, l)
        assertEquals("••4242", n.value.shown())
        assertTrue(n.masked, "masked")
        assertEquals(IphonePlaceholder.ITEM_CARD_NUMBER_HIDDEN_VALUE_SPOKEN, spokenKey(n))
        assertEquals("ending in 4242", n.spoken?.shown())
        val rows = b.rows(l)
        val seen = texts(rows) + rows.filterIsInstance<IphoneRow.Field>().mapNotNull { it.spoken?.shown() }
        // No run of five digits of the number (so no digit beside the last four), and no run of four before them.
        for (i in 0..b.num.length - 5) {
            val run = b.num.substring(i, i + 5)
            assertTrue(seen.none { it.contains(run) }, "no text holds $run")
        }
        val before = b.num.dropLast(4)
        for (i in 0..before.length - 4) {
            val run = before.substring(i, i + 4)
            assertTrue(seen.none { it.contains(run) }, "no text holds $run")
        }
        assertEquals(0, b.api.reveals, "the last four came without a read of the number")
        b.crashes.none()
    }

    /** Attack: the hidden form follows the number's length, or a short or long number shows more than its last four. */
    @Test
    fun aShortAndALongCardNumberBothShowTwoBulletsAndTheirLastFour() {
        val b = Bed()
        for (number in listOf("4222222222225", "6011000990139424123")) {
            val id = b.fake().seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "card", name = "L${number.length}", card = CardData("R K", number, "07", "2031", null, null, "K9")))
            b.seen()
            val l = b.open(id)
            val n = b.field(IphoneItemRows.CARD_NUMBER, l)
            val last = number.takeLast(4)
            assertEquals("••$last", n.value.shown(), "${number.length} digits")
            assertTrue(n.masked, "${number.length} digits: masked")
            assertEquals("ending in $last", n.spoken?.shown(), "${number.length} digits")
            assertIs<IphoneRow.Back>(b.row(IphoneItemRows.BACK, l)).tap.press(emptyMap())
        }
        assertEquals(0, b.api.reveals, "nothing read")
        b.crashes.none()
    }

    /** Attack: a shown card number keeps a hidden word, or hiding it again loses the two-bullet form. */
    @Test
    fun aShownCardNumberIsReadAsItStandsAndHidingItGivesTheTwoBulletFormAgain() {
        val b = Bed()
        val f = IphoneItemRows.CARD_NUMBER
        val l = b.open(b.card)
        b.press("$f.show.${b.card}", l).tap.press(emptyMap())
        val shown = b.field(f)
        assertEquals(b.num, shown.value.shown())
        assertFalse(shown.masked)
        assertNull(shown.spoken, "a shown number is read as it stands")
        b.press("$f.hide.${b.card}").tap.press(emptyMap())
        val again = b.field(f)
        assertEquals("••4242", again.value.shown())
        assertTrue(again.masked, "masked again")
        assertEquals("ending in 4242", again.spoken?.shown())
        b.crashes.none()
    }
}

/** Every text [rows] show, as shown. */
private fun textsOf(rows: List<IphoneRow>): List<String> = rows.flatMap { r ->
    when (r) {
        is IphoneRow.Title -> listOf(r.text.shown())
        is IphoneRow.Line -> listOf(r.text.shown())
        is IphoneRow.Notice -> listOf(r.text.shown())
        is IphoneRow.Press -> listOfNotNull(r.label.shown(), r.under?.shown())
        is IphoneRow.Back -> listOf(r.label.shown())
        is IphoneRow.Input -> listOf(r.label.shown())
        is IphoneRow.Waiting -> listOf(r.text.shown())
        is IphoneRow.Many -> r.entries.flatMap { listOfNotNull(it.title.shown(), it.detail?.shown(), it.mark?.shown()) }
        is IphoneRow.Header -> listOf(r.line.shown())
        is IphoneRow.Field -> listOf(r.label.shown(), r.value.shown())
        else -> emptyList()
    }
}
