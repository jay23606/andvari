package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.ItemDetail
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sign on an item's own page on the iPhone that a copy was made: set only by a copy that gives a clip, at that copy's
 * own press, held by the model as the press's mark and a time, never the copied text, and taken away at the model's first
 * tick at that time or with the page.
 */
class IphoneItemCopiedSignTest {
    /** How the engine answers a read once the reads of a tap's build are done. */
    private enum class Answer { ENGINE, NULL, EMPTY, THROW }

    /** The engine's fake with its ask, handing a content that counts its reads and answers every read after a turn as [answer] says. */
    private class Turning(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var reads = 0
        /** Reads up to this count answer as the engine does; every later one answers as [answer] says. */
        var turnAfter = Int.MAX_VALUE
        var answer = Answer.ENGINE
        private var handed: Content? = null

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            private fun turned(): Answer {
                reads++
                if (reads <= turnAfter) return Answer.ENGINE
                if (answer == Answer.THROW) throw IllegalStateException("the bed: the engine throws")
                return answer
            }

            override fun itemDetail(itemId: String): ItemDetail? {
                val a = turned()
                val d = inner.itemDetail(itemId) ?: return null
                return when (a) {
                    Answer.NULL -> d.copy(username = null)
                    Answer.EMPTY -> d.copy(username = d.username?.take(0))
                    else -> d
                }
            }

            override fun revealSecret(itemId: String, field: SecretField): String? {
                val a = turned()
                val given = inner.revealSecret(itemId, field)
                return when (a) {
                    Answer.NULL -> null
                    Answer.EMPTY -> given?.take(0)
                    else -> given
                }
            }

            override fun oneTimeCode(itemId: String): OneTimeCode? {
                val a = turned()
                val c = inner.oneTimeCode(itemId) ?: return null
                return when (a) {
                    Answer.NULL -> null
                    Answer.EMPTY -> c.copy(code = c.code.take(0))
                    else -> c
                }
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }

        /**
         * The ask is off in this bed: a stored secret's copy, which reads only through the ask, is answered at once with
         * the content's read, so that it is counted and turned as every other read of a tap.
         */
        override fun requestSecret(itemId: String, field: SecretField, use: io.silencelen.andvari.core.app.SecretUse, onResult: (String?) -> Unit) =
            onResult(content?.revealSecret(itemId, field))

        /** As [requestSecret]: the code's copy reads only through the ask, answered at once with the content's read. */
        override fun requestOneTimeCode(itemId: String, use: io.silencelen.andvari.core.app.SecretUse, onResult: (io.silencelen.andvari.core.app.OneTimeCodeAnswer?) -> Unit) =
            onResult(content?.oneTimeCode(itemId)?.let { io.silencelen.andvari.core.app.OneTimeCodeAnswer.Code(it) })
    }

    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = Turning(fake(FakeScene.VAULTS))
        val parts = ArrayList<IphoneScreenPart>()
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        val word = "q9-held-word"
        val name = "q9-plain-name"
        var coded = ""
        var other = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            coded = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData(name, word, listOf("https://bank.example"), KEY_ONE)))
            other = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "q9-other-word", listOf("https://mail.example"), KEY_TWO)))
            // These cases are of the copied sign, not of the ask (IphoneOneRoadTest has those): it is off, so a Show
            // (which comes through the ask) shows at once.
            api.fake.askOff()
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)

        /** The copy press of [mark] on the page of [item]. */
        fun copy(mark: String, item: String = coded, list: IphoneRowList = screens.rows): IphoneRow.Press = press("$mark.$item", list)

        /** The mark the model holds for the item on show; null for none. */
        fun mark(): String? = m.itemOnShow.value?.copied

        /** Both clocks moved on: the engine's wall clock, while a content is open, and the model's own. */
        fun move(ms: Long) {
            api.fake.fakeContent?.let { it.nowMs += ms }
            clock.now += ms
        }

        fun open(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun back() {
            assertIs<IphoneRow.Back>(row(IphoneItemRows.BACK)).tap.press(emptyMap())
            assertNull(m.itemOnShow.value, "the bed: back on the list")
        }

        fun lock() {
            press(IphoneVaultRows.LOCK).tap.press(emptyMap())
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        fun stillOpen() = assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault stays open")

        /** The tap of [copy] alone: the clip a plain field's or the code's press gives; a stored secret's press gives none at its tap. */
        fun tapOf(copy: IphoneRow.Press): IphoneClip? = if (copy.givesClip) copy.tap.clip() else null.also { copy.tap.press(emptyMap()) }

        /** The clip of a tap of [copy] as Swift gets it: [tapped] for a press that gives it at the tap, else taken from the list and written. */
        fun taken(copy: IphoneRow.Press, tapped: IphoneClip?): IphoneClip? =
            if (copy.givesClip) tapped else screens.rows.takeClip()?.also { it.written() }

        /** A copy of [copy] as Swift makes it: the clip at the tap, or the stored secret's clip taken and written. */
        fun give(copy: IphoneRow.Press): IphoneClip? = taken(copy, tapOf(copy))

        /**
         * A tap of [copy] whose list is built as the engine answers and whose own read answers [answer]. The reads of one
         * tap are counted first on a tap that answers as the engine does; the sign that tap set is let go at a tick.
         */
        fun tapAnswering(copy: IphoneRow.Press, answer: Answer): IphoneClip? {
            val before = api.reads
            val first = tapOf(copy)
            val ofATap = api.reads - before
            assertNotNull(taken(copy, first), "the bed: a tap as the engine answers")
            assertTrue(ofATap >= 1, "the bed: a tap reads")
            move(COPIED_MS)
            m.tick()
            assertNull(mark(), "the bed: no sign before the turned tap")
            parts.clear()
            api.answer = answer
            api.turnAfter = api.reads + ofATap - 1
            val turned = try {
                tapOf(copy)
            } finally {
                api.turnAfter = Int.MAX_VALUE
                api.answer = Answer.ENGINE
            }
            return taken(copy, turned)
        }
    }

    private companion object {
        const val KEY_ONE = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        const val KEY_TWO = "otpauth://totp/y?secret=GEZDGNBVGY3TQOJQ"
        const val HIDDEN_COPY = "vault.item.password.copy"
        const val PLAIN_COPY = "vault.item.username.copy"
        const val CODE_COPY = "vault.item.code.copy"
        const val SAID = ".said"
        const val COPIED_MS = 3_500L
        val MARKS = listOf(HIDDEN_COPY, PLAIN_COPY, CODE_COPY)
    }

    /** What a row shows, by its kind. */
    private fun look(r: IphoneRow): String = when (r) {
        is IphoneRow.Title -> r.text.shown()
        is IphoneRow.Line -> r.text.shown() + "|" + r.look
        is IphoneRow.Press -> r.label.shown() + "|" + r.enabled + "|" + r.style
        is IphoneRow.Back -> r.label.shown() + "|" + r.enabled
        is IphoneRow.Code -> r.groups.joinToString(" ")
        is IphoneRow.Field -> r.label.shown() + "|" + r.value.shown() + "|" + r.valueId + "|" + r.mono + "|" + r.masked
        is IphoneRow.Many -> r.entries.joinToString { it.id + ":" + it.title.shown() }
        is IphoneRow.Header -> r.line.shown()
        else -> r::class.simpleName.orEmpty()
    }

    /** The clip's own time in whole seconds, under the form's clamp. */
    private fun seconds(b: Bed): Long = IphoneForm.clipTime(b.m.clipboardClearMs()) / 1000

    private fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder

    /**
     * After a copy at [mark] on the page of [item]: that press reads the copied word, its said line stands directly after
     * it with the seconds of the clip's time, and no other row differs from [before].
     */
    private fun assertSigned(b: Bed, before: List<IphoneRow>, after: List<IphoneRow>, mark: String, item: String, what: String) {
        val press = "$mark.$item"
        val said = "$mark$SAID"
        val was = before.map { it.id }
        val at = was.indexOf(press)
        assertTrue(at >= 0, "$what: the bed: the press")
        assertTrue(was.none { it.endsWith(SAID) }, "$what: the bed: no sign before")
        assertEquals(was.subList(0, at + 1) + said + was.subList(at + 1, was.size), after.map { it.id }, "$what: the said line directly after the press, no other row")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(assertIs(before.single { it.id == press })), "$what: the bed: the copy word before")
        val p = assertIs<IphoneRow.Press>(after.single { it.id == press })
        assertEquals(IphonePlaceholder.ITEM_COPIED, label(p), "$what: the press reads the copied word")
        val line = assertIs<IphoneRow.Line>(after.single { it.id == said })
        assertEquals(IphoneLineLook.QUIET, line.look, "$what: a quiet line")
        val n = seconds(b)
        val key = if (n == 1L) IphonePlaceholder.ITEM_COPIED_NOTE_ONE else IphonePlaceholder.ITEM_COPIED_NOTE
        assertEquals(key, assertIs<IphoneText.Ph>(line.text).placeholder, "$what: the line's text")
        assertEquals(counted(n, IphonePlaceholder.ITEM_COPIED_NOTE, IphonePlaceholder.ITEM_COPIED_NOTE_ONE).shown(), line.text.shown(), "$what: the clip's seconds")
        // A copy records a use of the item, so the login's line of its last use may change with it; its place may not.
        fun others(rows: List<IphoneRow>) = rows.filter { it.id != press && it.id != said }.map { it.id to if (it.id == IphoneItemRows.HEALTH_USED) "" else look(it) }
        assertEquals(others(before), others(after), "$what: no other row differs")
        assertEquals(p.enabled, assertIs<IphoneRow.Press>(before.single { it.id == press }).enabled, "$what: the press as enabled as before")
    }

    /** No flow the screens watch holds a mark. */
    private fun noMarkHeld(b: Bed, what: String) {
        for ((part, flow) in watchedOf(b.m)) assertNull((flow.value as? IphoneTrustModel.ItemOnShow)?.copied, "$what: $part holds no mark")
    }

    /** Attack: a copy gives no sign, signs another press, changes another row, or tells no part. */
    @Test
    fun aCopyThatGivesAClipSignsItsOwnPressOnly() {
        for (mark in MARKS) {
            val b = Bed()
            val before = b.rows(b.open(b.coded))
            assertNull(b.mark(), "$mark: the bed: no mark when the page opens")
            b.parts.clear()
            assertNotNull(b.give(b.copy(mark)), "$mark: a clip")
            assertEquals(mark, b.mark(), "$mark: the model holds the press")
            assertTrue(IphoneScreenPart.ITEM in b.parts, "$mark: the part told: ${b.parts}")
            val after = b.rows()
            assertSigned(b, before, after, mark, b.coded, mark)
            assertTrue(seconds(b) > 1L, "$mark: the bed: a time of more than one second")
            assertEquals(IphonePlaceholder.ITEM_COPIED_NOTE, assertIs<IphoneText.Ph>(assertIs<IphoneRow.Line>(after.single { it.id == "$mark$SAID" }).text).placeholder, "$mark: many seconds")
            b.stillOpen()
            b.crashes.none()
        }
    }

    /** Attack: the mark is set before the text is known, so a tap that gives nothing still signs or tells a part. */
    @Test
    fun aTapThatGivesNoClipSetsNoSignAndTellsNoPart() {
        for (mark in MARKS) {
            for (answer in listOf(Answer.NULL, Answer.EMPTY, Answer.THROW)) {
                val what = "$mark, $answer"
                val b = Bed()
                b.open(b.coded)
                assertNull(b.tapAnswering(b.copy(mark), answer), "$what: no clip")
                assertNull(b.mark(), "$what: no mark")
                assertFalse(IphoneScreenPart.ITEM in b.parts, "$what: the part is not told: ${b.parts}")
                // A stored secret's copy (the code's too) is a press: its run in flight and its end are changes of the form, and nothing else is told.
                val told = if (mark == HIDDEN_COPY || mark == CODE_COPY) b.parts.filter { it != IphoneScreenPart.FORM } else b.parts
                if (answer != Answer.THROW) assertEquals(emptyList(), told, "$what: no part told")
                assertTrue(b.ids().none { it.endsWith(SAID) }, "$what: no said line")
                b.crashes.none()
            }
        }

        val b = Bed()
        b.open(b.coded)
        val kept = MARKS.map { b.copy(it) }
        b.back()
        b.open(b.other)
        b.parts.clear()
        for (k in kept) assertNull(b.give(k), "kept from another item's page: no clip")
        assertNull(b.mark(), "kept from another item's page: no mark")
        assertFalse(IphoneScreenPart.ITEM in b.parts, "kept from another item's page: the part is not told")
        b.back()

        b.open(b.coded)
        val earlier = MARKS.map { b.copy(it) }
        b.lock()
        b.unlock()
        b.open(b.coded)
        b.parts.clear()
        for (k in earlier) assertNull(b.give(k), "a press of an earlier opening: no clip")
        assertNull(b.mark(), "a press of an earlier opening: no mark")
        assertFalse(IphoneScreenPart.ITEM in b.parts, "a press of an earlier opening: the part is not told")
        assertTrue(b.ids().none { it.endsWith(SAID) }, "no said line")
        b.crashes.none()
    }

    /** Attack: the sign is never taken away, goes before its time, or goes without a tick. */
    @Test
    fun theSignGoesAtTheFirstTickAtItsTimeAndOnlyAtATick() {
        val b = Bed()
        b.open(b.coded)
        val said = "$HIDDEN_COPY$SAID"
        assertNotNull(b.give(b.copy(HIDDEN_COPY)), "the bed: a clip")
        b.move(3_400L)
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertEquals(HIDDEN_COPY, b.mark(), "3,400 ms on: the sign stands")
        assertFalse(IphoneScreenPart.ITEM in b.parts, "3,400 ms on: the part is not told")
        assertTrue(said in b.ids(), "3,400 ms on: the said line stands")
        b.move(100L)
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertNull(b.mark(), "3,500 ms on: the sign is gone")
        assertEquals(1, b.parts.count { it == IphoneScreenPart.ITEM }, "3,500 ms on: the part told once: ${b.parts}")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy(HIDDEN_COPY)), "the press reads the copy word again")
        assertFalse(said in b.ids(), "the said line is gone")

        assertNotNull(b.give(b.copy(HIDDEN_COPY)), "the bed: a clip again")
        b.move(60_000L)
        assertEquals(HIDDEN_COPY, b.mark(), "far on with no tick: the sign stands")
        assertTrue(said in b.ids(), "far on with no tick: the said line stands")
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertNull(b.mark(), "far on, at a tick: gone")
        assertEquals(1, b.parts.count { it == IphoneScreenPart.ITEM }, "far on, at a tick: the part told once")
        b.parts.clear()
        b.move(1_000L)
        b.m.tick()
        assertFalse(IphoneScreenPart.ITEM in b.parts, "a later tick tells nothing more")
        b.crashes.none()
    }

    /** Attack: a copy at another press leaves the sign where it was, or a second copy keeps the first copy's time. */
    @Test
    fun aCopyAtAnotherPressMovesTheSignAndACopyAgainStartsItsTimeAnew() {
        val b = Bed()
        b.open(b.coded)
        assertNotNull(b.give(b.copy(HIDDEN_COPY)), "the bed: a clip")
        b.move(3_000L)
        b.parts.clear()
        assertNotNull(b.give(b.copy(PLAIN_COPY)), "a clip at another press")
        assertEquals(PLAIN_COPY, b.mark(), "the sign moved")
        assertTrue(IphoneScreenPart.ITEM in b.parts, "the part told")
        val ids = b.ids()
        assertFalse("$HIDDEN_COPY$SAID" in ids, "the first press's line is gone")
        assertEquals(ids.indexOf("$PLAIN_COPY.${b.coded}") + 1, ids.indexOf("$PLAIN_COPY$SAID"), "the line after the new press")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy(HIDDEN_COPY)), "the first press reads the copy word")
        assertEquals(IphonePlaceholder.ITEM_COPIED, label(b.copy(PLAIN_COPY)), "the new press reads the copied word")
        assertEquals(1, ids.count { it.endsWith(SAID) }, "one said line")
        b.move(3_400L)
        b.m.tick()
        assertEquals(PLAIN_COPY, b.mark(), "its time starts at its own copy")
        b.move(100L)
        b.m.tick()
        assertNull(b.mark(), "and ends 3,500 ms after it")

        assertNotNull(b.give(b.copy(CODE_COPY)), "the bed: a clip of the code")
        b.move(3_000L)
        b.parts.clear()
        assertNotNull(b.give(b.copy(CODE_COPY)), "the same press again")
        assertEquals(CODE_COPY, b.mark())
        b.move(3_400L)
        b.m.tick()
        assertEquals(CODE_COPY, b.mark(), "the second copy starts the time anew")
        assertTrue("$CODE_COPY$SAID" in b.ids())
        b.move(100L)
        b.m.tick()
        assertNull(b.mark(), "and it ends 3,500 ms after the second")
        b.stillOpen()
        b.crashes.none()
    }

    /** Attack: a mark outlives its page, comes back with the page, or a show or a hide drops it or restarts its time. */
    @Test
    fun everyWayThePageGoesLetsTheSignGo() {
        val b = Bed()
        fun sign() {
            assertNotNull(b.give(b.copy(HIDDEN_COPY)), "the bed: a clip")
            assertEquals(HIDDEN_COPY, b.mark(), "the bed: a sign")
        }
        fun reopened(what: String) {
            val l = b.open(b.coded)
            assertNull(b.mark(), "$what: opened again, no mark")
            assertTrue(b.ids(l).none { it.endsWith(SAID) }, "$what: opened again, no said line")
            assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy(HIDDEN_COPY, list = l)), "$what: opened again, the copy word")
        }

        b.open(b.coded)
        sign()
        b.back()
        noMarkHeld(b, "back")
        reopened("back")

        sign()
        b.screens.actions.openItem(b.other)
        assertEquals(b.other, b.m.itemOnShow.value?.itemId, "the bed: another item")
        noMarkHeld(b, "another item")
        assertTrue(b.ids().none { it.endsWith(SAID) }, "another item: no said line")
        b.back()
        reopened("another item")

        sign()
        b.lock()
        noMarkHeld(b, "a lock by the press")
        b.unlock()
        reopened("a lock by the press")

        sign()
        b.m.touched()
        b.move(b.m.autoLockMs())
        b.m.tick()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked by idle time")
        noMarkHeld(b, "a lock by idle time")
        b.unlock()
        reopened("a lock by idle time")

        sign()
        b.m.run({ signOut() })
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: signed out")
        noMarkHeld(b, "a sign-out")

        val c = Bed()
        c.open(c.coded)
        assertNotNull(c.give(c.copy(HIDDEN_COPY)), "the bed: a clip")
        c.m.close()
        noMarkHeld(c, "the model's close")

        val d = Bed()
        d.open(d.coded)
        assertNotNull(d.give(d.copy(HIDDEN_COPY)), "the bed: a clip")
        val until = assertNotNull(d.m.itemOnShow.value).copiedUntil
        d.move(1_000L)
        d.press("${IphoneItemRows.PASSWORD_ROW}.show.${d.coded}").tap.press(emptyMap())
        assertTrue(assertNotNull(d.m.itemOnShow.value).shown.isNotEmpty(), "the bed: shown")
        assertEquals(HIDDEN_COPY, d.mark(), "a show keeps the sign")
        assertEquals(until, assertNotNull(d.m.itemOnShow.value).copiedUntil, "a show keeps its time")
        assertTrue("$HIDDEN_COPY$SAID" in d.ids(), "a show keeps the said line")
        d.press("${IphoneItemRows.PASSWORD_ROW}.hide.${d.coded}").tap.press(emptyMap())
        assertTrue(assertNotNull(d.m.itemOnShow.value).shown.isEmpty(), "the bed: hidden")
        assertEquals(HIDDEN_COPY, d.mark(), "a hide keeps the sign")
        assertEquals(until, assertNotNull(d.m.itemOnShow.value).copiedUntil, "a hide keeps its time")
        d.move(2_500L)
        d.m.tick()
        assertNull(d.mark(), "gone at its own time")
        b.crashes.none()
        c.crashes.none()
        d.crashes.none()
    }

    /** Attack: the model keeps the text a copy gave, in the item on show or in a flow the screens watch. */
    @Test
    fun theModelHoldsNoCopiedText() {
        val b = Bed()
        b.open(b.coded)
        val given = ArrayList<String>()
        for (mark in MARKS) {
            given += assertNotNull(b.give(b.copy(mark)), "$mark: a clip").text
            val held = assertNotNull(b.m.itemOnShow.value, "$mark: the item on show")
            assertTrue(held.shown.isEmpty(), "$mark: nothing shown")
            for (t in given) {
                assertFalse(held.copied.orEmpty().contains(t), "$mark: the mark holds no copied text")
                assertFalse(held.toString().contains(t), "$mark: the item's text holds none")
                for ((part, flow) in watchedOf(b.m)) assertFalse(shownText(flow.value).contains(t), "$mark: $part holds none")
                assertTrue(b.ids().none { it.contains(t) }, "$mark: no id holds one")
            }
        }
        assertTrue(given.contains(b.word) && given.contains(b.name), "the bed: the texts given")
        b.crashes.none()
    }

    /** Attack: a policy of one second reads the many text, the count is not the clip's own time, or an id stands twice. */
    @Test
    fun aPolicyOfOneSecondTakesTheOneSecondText() {
        val b = Bed()
        b.press(IphoneVaultRows.LOCK).tap.press(emptyMap())
        b.seen()
        val server = assertNotNull(b.api.fake.script.server(assertNotNull(b.api.snapshot.locked).prompt.instance.origin))
        server.clipboardClearSeconds = 1
        b.unlock()
        assertEquals(1_000L, b.m.clipboardClearMs(), "the bed: the policy is read")
        for (mark in MARKS) {
            val before = b.rows(b.open(b.coded))
            assertNotNull(b.give(b.copy(mark)), "$mark: a clip")
            val after = b.rows()
            assertSigned(b, before, after, mark, b.coded, "$mark at one second")
            val line = assertIs<IphoneRow.Line>(after.single { it.id == "$mark$SAID" })
            assertEquals(IphonePlaceholder.ITEM_COPIED_NOTE_ONE, assertIs<IphoneText.Ph>(line.text).placeholder, "$mark: the one-second text")
            val ids = b.ids()
            assertEquals(ids.toSet().size, ids.size, "$mark: no id twice")
            b.back()
        }
        b.crashes.none()
    }

    /** Attack: a scene builds no list with a sign standing, or an id stands twice. */
    @Test
    fun everySceneBuildsWithASignAndNoIdStandsTwice() {
        for (scene in FakeScene.entries) {
            val c = KitBed(scene)
            val screens = IphoneScreens(c.m, c.crashes.scope, {})
            val content = c.fake.fakeContent
            fun ids(): List<String> = ArrayList<String>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it.id } }.filter { !it.startsWith("frame.") }
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "q9-scene-word", emptyList(), KEY_ONE)))
                screens.actions.openItem(id)
                for (mark in MARKS) {
                    val rows = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
                    (rows.singleOrNull { it.id == "$mark.$id" } as? IphoneRow.Press)?.let { p -> if (p.givesClip) p.tap.clip() else screens.copyStored(p.tap) }
                    val built = ids()
                    assertTrue(built.none { it.startsWith("drawFailed") }, "$scene, $mark: built")
                    assertEquals(built.toSet().size, built.size, "$scene, $mark: no id twice")
                }
            }
            val l = screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val built = ids()
            assertTrue(built.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(built.toSet().size, built.size, "$scene: no id twice")
            c.crashes.none()
        }
    }
}
