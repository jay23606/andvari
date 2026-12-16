package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.CardData
import io.silencelen.andvari.core.client.ItemDoc
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A copy of a stored secret as Swift makes it ([IphoneRowList.clipMark]): the press of [tap], then the clip taken once
 * from the list read after it and, where [write], told written ([IphoneClip.written]); null where no clip was handed over.
 */
internal fun IphoneScreens.copyStored(tap: IphoneTap, write: Boolean = true): IphoneClip? {
    tap.press(emptyMap())
    val clip = rows.takeClip() ?: return null
    if (write) clip.written()
    return clip
}

/**
 * The hand-off of a copied STORED secret on the iPhone, as the copy rules require: the copy reads
 * the secret through the ask only ([AskAgainApi.requestSecret] for [SecretUse.CLIPBOARD_COPY]), never through
 * [VaultContent.revealSecret]; the text waits in the form as ONE clip that no published state, row or snapshot shows,
 * only a number ([IphoneRowList.clipMark]) goes up; Swift takes it once ([IphoneRowList.takeClip]) with the account's
 * clipboard time; "Copied" stands only after Swift says the write happened ([IphoneClip.written]); and a clip is dropped
 * on a lock, a page change, a new opening, a newer copy, a cancel and one second untaken.
 */
class IphoneClipHandOffTest {
    /** The engine's fake with its ask, counting each secret asked for (with its use) and each read past the ask. */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val uses = ArrayList<SecretUse>()
        var reveals = 0
        var throws = false
        private var handed: Content? = null

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) {
            uses += use
            if (throws) throw IllegalStateException("the bed: the engine throws")
            fake.requestSecret(itemId, field, use, onResult)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                reveals++
                return inner.revealSecret(itemId, field)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /** The fake with no ask at all: the app's engine offers none. */
    private class NoAsk(val fake: FakeAppApi) : AppApi by fake {
        var reveals = 0
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun revealSecret(itemId: String, field: SecretField): String? {
                reveals++
                return inner.revealSecret(itemId, field)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    private class Bed(askOn: Boolean = false, noAsk: Boolean = false) {
        val crashes = Crashes()
        val clock = HandClock(5_000L)
        val raw = fake(FakeScene.VAULTS)
        val counting = Counting(raw)
        val bare = NoAsk(raw)
        val api: AppApi = if (noAsk) bare else counting
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        val word = "c162-held-word"
        val num = "4111111111114242"
        val cvc = "c162-cvc-text"
        val other = "c162-other-word"
        var login = ""
        var mail = ""
        var card = ""

        init {
            val f = assertNotNull(raw.fakeContent, "the bed: the vault is open")
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            login = f.seedLogin(v, "Bank", "rowan-k", word, "https://bank.example")
            mail = f.seedLogin(v, "Mail", "rowan-m", other, "https://mail.example")
            card = f.seed(v, ItemDoc(type = "card", name = "Cd", card = CardData("R K", num, "07", "2031", cvc, null, "K9")))
            if (!askOn) raw.askOff()
            seen()
        }

        val secrets get() = listOf(word, num, cvc, other)
        val reveals get() = counting.reveals + bare.reveals

        fun seen() = m.onSnapshot(raw.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(rows(list).single { it.id == id }, id)

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS })
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun back() {
            assertIs<IphoneRow.Back>(rows().single { it.id == IphoneItemRows.BACK }).tap.press(emptyMap())
            assertNull(m.itemOnShow.value, "the bed: back on the list")
        }

        fun lock() {
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, raw.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, raw.snapshot.phase, "the bed: opened again")
        }

        /** The copy press of the secret row [row] on the page of [item]. */
        fun copy(row: String = IphoneItemRows.PASSWORD_ROW, item: String = login, list: IphoneRowList = screens.rows): IphoneRow.Press = press("$row.copy.$item", list)

        fun mark(): String? = m.itemOnShow.value?.copied

        fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder

        /** Every text the screens publish: the list's texts, ids, key and printed form, each row printed, every watched flow, the item on show and its editor. */
        fun published(list: IphoneRowList): List<String> {
            val rows = rows(list)
            return rows.flatMap { rowTexts(it) } + rows.map { it.id } + rows.map { it.toString() } + list.screenKey + list.pageMark + list.toString() +
                watchedTexts(m) + m.itemOnShow.value.toString() + m.itemOnShow.value?.editor.toString() + screens.actions.itemOnShow.toString() +
                (rows.filterIsInstance<IphoneRow.Field>().flatMap { listOf(it.value.shown(), it.label.shown()) })
        }

        fun noSecretPublished(list: IphoneRowList, what: String) {
            val all = published(list)
            for (s in secrets) assertTrue(all.none { it.contains(s) }, "$what: nothing published holds $s")
        }

        fun clipTime(): Long = IphoneForm.clipTime(m.clipboardClearMs())
    }

    /** Attack: the copy reads the secret past the ask (revealSecret), or asks it for another use than a clipboard copy. */
    @Test
    fun theCopyAsksThroughTheAskForAClipboardCopyAndNeverReadsPastIt() {
        val b = Bed()
        b.open(b.login)
        val copy = b.copy()
        assertFalse(copy.givesClip, "the press hands its text over later, not at the tap")
        assertTrue(copy.enabled, "enabled")
        assertEquals(emptyList(), b.counting.uses, "nothing asked before a press")
        copy.tap.press(emptyMap())
        assertEquals(listOf(SecretUse.CLIPBOARD_COPY), b.counting.uses, "asked once, for a clipboard copy")
        assertEquals(0, b.reveals, "never read past the ask")
        val clip = assertNotNull(b.screens.rows.takeClip(), "a clip waits")
        assertEquals(b.word, clip.text)
        assertEquals(0, b.reveals, "never read past the ask")
        b.crashes.none()
    }

    /** Attack: the text reaches a row, an id, the key, a watched flow, the item on show or a printed object, before or after. */
    @Test
    fun theMarkerGoesUpAfterTheAnswerAndNothingPublishedHoldsTheSecret() {
        val b = Bed(askOn = true)
        val before = b.open(b.login)
        val mark0 = before.clipMark
        b.noSecretPublished(before, "before the press")
        b.copy(list = before).tap.press(emptyMap())
        b.seen()
        val asking = b.screens.rows
        assertEquals(mark0, asking.clipMark, "no answer yet: the marker stands")
        assertNull(asking.takeClip(), "no answer yet: nothing waits")
        assertTrue(b.copy(list = asking).busy, "the press is busy while the ask waits")
        b.noSecretPublished(asking, "while the ask waits")
        b.raw.useMasterPasswordForAsk()
        b.raw.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
        b.seen()
        val answered = b.screens.rows
        assertEquals(mark0 + 1, answered.clipMark, "the answer: the marker went up once")
        assertFalse(b.copy(list = answered).busy, "the press is free again")
        b.noSecretPublished(answered, "after the answer, the clip waiting")
        val clip = assertNotNull(answered.takeClip(), "the clip")
        assertEquals(b.word, clip.text)
        assertFalse(clip.toString().contains(b.word), "the clip's printed form holds no text")
        val after = b.screens.rows
        b.noSecretPublished(after, "after the take")
        clip.written()
        b.noSecretPublished(b.screens.rows, "after the write")
        assertEquals(0, b.reveals, "never read past the ask")
        b.crashes.none()
    }

    /** Attack: a clip given twice, with another time than the account's, or by a list read before it began to wait. */
    @Test
    fun takeClipGivesTheTextWithTheAccountsTimeExactlyOnce() {
        val b = Bed()
        val early = b.open(b.login)
        b.copy(list = early).tap.press(emptyMap())
        assertNull(early.takeClip(), "a list read before the clip began to wait takes nothing")
        val l = b.screens.rows
        val clip = assertNotNull(l.takeClip(), "the clip")
        assertEquals(b.word, clip.text)
        assertEquals(b.clipTime(), clip.goneAfterMs, "the account's clipboard time")
        assertNull(l.takeClip(), "a second take: nothing")
        assertNull(b.screens.rows.takeClip(), "a later list: nothing")
        assertNull(early.takeClip(), "the early list: nothing")
        b.crashes.none()
    }

    /** Attack: "Copied" before the write, never after it, again at a second write, or after the page went. */
    @Test
    fun copiedStandsOnlyAfterTheWriteAndOnlyOnce() {
        val b = Bed()
        b.open(b.login)
        val mark = "${IphoneItemRows.PASSWORD_ROW}.copy"
        b.copy().tap.press(emptyMap())
        assertNull(b.mark(), "no sign before the take")
        val clip = assertNotNull(b.screens.rows.takeClip(), "the clip")
        assertNull(b.mark(), "no sign before the write")
        assertEquals(IphonePlaceholder.ITEM_COPY, b.label(b.copy()), "the copy word before the write")
        assertTrue(b.ids().none { it == "$mark.said" }, "no said line before the write")
        clip.written()
        assertEquals(mark, b.mark(), "the sign after the write")
        assertEquals(IphonePlaceholder.ITEM_COPIED, b.label(b.copy()), "the copied word after the write")
        assertTrue(b.ids().contains("$mark.said"), "its line after the write")
        val until = assertNotNull(b.m.itemOnShow.value).copiedUntil
        b.clock.now += 1_000L
        clip.written()
        assertEquals(until, assertNotNull(b.m.itemOnShow.value).copiedUntil, "a second write changes nothing")

        // A clip taken, then the page goes before the write: the write signs nothing.
        val c = Bed()
        c.open(c.login)
        c.copy().tap.press(emptyMap())
        val late = assertNotNull(c.screens.rows.takeClip(), "the clip")
        c.back()
        late.written()
        c.open(c.login)
        assertNull(c.mark(), "the page went before the write: no sign")
        b.crashes.none()
        c.crashes.none()
    }

    /** Attack: a clip outlives a lock, a page change, a new opening, a newer copy, a cancel, or one second untaken. */
    @Test
    fun aWaitingClipIsDroppedByEveryRoadAway() {
        val roads: List<Pair<String, (Bed) -> Unit>> = listOf(
            "a lock" to { x -> x.lock() },
            "the way back" to { x -> x.back() },
            "the same item opened again" to { x ->
                x.back()
                x.open(x.login)
            },
            "another item" to { x -> x.screens.actions.openItem(x.mail) },
            "a new opening" to { x ->
                x.lock()
                x.unlock()
                x.open(x.login)
            },
            "one second untaken" to { x -> x.clock.now += 1_000L },
        )
        for ((name, road) in roads) {
            val b = Bed()
            b.open(b.login)
            b.copy().tap.press(emptyMap())
            road(b)
            assertNull(b.screens.rows.takeClip(), "$name: nothing is taken")
            assertNull(b.mark(), "$name: no sign")
            b.crashes.none()
        }

        val k = Bed()
        k.open(k.login)
        k.copy().tap.press(emptyMap())
        k.clock.now += 999L
        assertEquals(k.word, k.screens.rows.takeClip()?.text, "999 ms untaken: still given")

        // A newer copy replaces the clip that waits untaken: only the newer one is given, once.
        val n = Bed()
        n.open(n.card)
        n.copy(IphoneItemRows.CARD_NUMBER, n.card).tap.press(emptyMap())
        n.copy(IphoneItemRows.CARD_CODE, n.card).tap.press(emptyMap())
        val l = n.screens.rows
        assertEquals(n.cvc, l.takeClip()?.text, "the newer clip")
        assertNull(l.takeClip(), "and nothing more")
        n.crashes.none()

        // A cancel of the ask: the copy ends with nothing.
        val c = Bed(askOn = true)
        val mark0 = c.open(c.login).clipMark
        c.copy().tap.press(emptyMap())
        c.seen()
        c.raw.cancelAsk()
        c.seen()
        val after = c.screens.rows
        assertEquals(mark0, after.clipMark, "a cancel: the marker stands")
        assertNull(after.takeClip(), "a cancel: nothing")
        assertFalse(c.copy(list = after).busy, "a cancel: the press is free again")
        assertNull(c.mark(), "a cancel: no sign")
        c.crashes.none()
    }

    /** Attack: an app with no ask copies anyway, through the content. */
    @Test
    fun withNoAskInTheAppNothingIsCopied() {
        val b = Bed(noAsk = true)
        val l = b.open(b.login)
        val mark0 = l.clipMark
        b.copy(list = l).tap.press(emptyMap())
        val after = b.screens.rows
        assertEquals(mark0, after.clipMark, "no marker")
        assertNull(after.takeClip(), "no clip")
        assertNull(b.mark(), "no sign")
        assertFalse(b.copy(list = after).busy, "the press is free")
        assertEquals(0, b.reveals, "nothing read")
        b.crashes.none()
    }

    /** Attack: a throw of the ask escapes, leaves the press busy, or leaves a clip. */
    @Test
    fun aFaultOfTheAskGivesNothing() {
        val b = Bed()
        b.open(b.login)
        b.counting.throws = true
        b.copy().tap.press(emptyMap())
        b.counting.throws = false
        val l = b.screens.rows
        assertNull(l.takeClip(), "no clip")
        assertNotNull(b.m.wentWrong.value, "the fault is said")
        assertFalse(b.copy(list = l).busy, "the press is free")
        assertNull(b.mark(), "no sign")
        b.crashes.none()
    }

    // ---- the Password health page's copy ----

    private class Health(askOn: Boolean = false) {
        val b = Bed(askOn)

        init {
            b.screens.actions.openHealth()
            b.seen()
            b.screens.actions.checkLogin(b.login)
            b.seen()
        }

        fun copyId(): String = b.ids().single { it.startsWith(IphoneHealthRows.RUN + ".") && it.endsWith(".${b.login}.copy") }
        fun copy(list: IphoneRowList = b.screens.rows): IphoneRow.Press = b.press(copyId(), list)
        fun sign(): String? = (b.screens.actions.healthCopied as? IphoneTrustModel.HealthCopySign)?.mark
    }

    /** Attack: the health run's copy reads past the ask, publishes the text, says copied before the write, or gives twice. */
    @Test
    fun thePasswordHealthCopyTakesTheSameRoad() {
        val h = Health()
        val b = h.b
        val id = h.copyId()
        val p = h.copy()
        assertFalse(p.givesClip, "the press hands its text over later")
        val mark0 = b.screens.rows.clipMark
        p.tap.press(emptyMap())
        assertEquals(listOf(SecretUse.CLIPBOARD_COPY), b.counting.uses, "asked once, for a clipboard copy")
        assertEquals(0, b.reveals, "never read past the ask")
        val l = b.screens.rows
        assertEquals(mark0 + 1, l.clipMark, "the marker went up")
        b.noSecretPublished(l, "the health clip waiting")
        assertNull(h.sign(), "no sign before the write")
        val clip = assertNotNull(l.takeClip(), "the clip")
        assertEquals(b.word, clip.text)
        assertEquals(b.clipTime(), clip.goneAfterMs, "the account's clipboard time")
        assertNull(l.takeClip(), "once")
        assertNull(h.sign(), "no sign before the write")
        assertEquals(IphonePlaceholder.ITEM_COPY, b.label(h.copy()), "the copy word before the write")
        clip.written()
        assertEquals(id, h.sign(), "the sign after the write")
        assertEquals(IphonePlaceholder.ITEM_COPIED, b.label(h.copy()), "the copied word after the write")
        b.noSecretPublished(b.screens.rows, "after the health write")
        b.crashes.none()
    }

    /** Attack: the health run's clip outlives a lock, the run moving on, the page's way back, or one second untaken. */
    @Test
    fun thePasswordHealthClipIsDroppedByEveryRoadAway() {
        val roads: List<Pair<String, (Health) -> Unit>> = listOf(
            "a lock" to { x -> x.b.lock() },
            "the run moved on" to { x ->
                x.b.screens.actions.skipCheck()
                x.b.seen()
            },
            "the way back" to { x ->
                assertIs<IphoneRow.Back>(x.b.rows().single { it.id == IphoneHealthRows.BACK }).tap.press(emptyMap())
                x.b.seen()
            },
            "one second untaken" to { x -> x.b.clock.now += 1_000L },
        )
        for ((name, road) in roads) {
            val h = Health()
            h.copy().tap.press(emptyMap())
            road(h)
            assertNull(h.b.screens.rows.takeClip(), "$name: nothing is taken")
            assertNull(h.sign(), "$name: no sign")
            h.b.crashes.none()
        }

        // Taken, then the run moves on before the write: no sign.
        val t = Health()
        t.copy().tap.press(emptyMap())
        val clip = assertNotNull(t.b.screens.rows.takeClip(), "the clip")
        t.b.screens.actions.skipCheck()
        t.b.seen()
        clip.written()
        assertNull(t.sign(), "the run moved on before the write: no sign")
        t.b.crashes.none()
    }
}
