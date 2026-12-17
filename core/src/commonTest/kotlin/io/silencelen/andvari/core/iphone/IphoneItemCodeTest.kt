package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppSnapshot
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ClientPolicyClamps
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * An item's one-time code on its own page on the iPhone: asked through the ask at its Show press and at a copy's tap
 * only, shown while its period lasts and hidden at the tick after it, with nothing asked until the next press.
 */
class IphoneItemCodeTest {
    /**
     * The engine's fake, handing a content that counts its code reads, and can answer null or throw instead; its ask
     * stands inside the grace, so each request answers at once with the counted content's code.
     */
    private class Counting(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var codes = 0
        var answersNull = false
        var throws = false
        private var handed: Content? = null

        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            val code = try {
                content?.oneTimeCode(itemId)
            } catch (e: IllegalStateException) {
                null
            }
            onResult(code?.let { OneTimeCodeAnswer.Code(it) })
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override fun oneTimeCode(itemId: String): OneTimeCode? {
                codes++
                if (throws) throw IllegalStateException("the bed: the engine throws")
                return if (answersNull) null else inner.oneTimeCode(itemId)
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
        val clock = HandClock(1_000L)
        val api = Counting(fake(FakeScene.VAULTS))
        val parts = ArrayList<IphoneScreenPart>()
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        var coded = ""
        var other = ""
        var plain = ""

        init {
            val f = fake()
            val v = FakeVaultContent.PERSONAL_VAULT_ID
            coded = f.seed(v, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "q8-shown-word", listOf("https://bank.example"), KEY_ONE)))
            other = f.seed(v, ItemDoc(type = "login", name = "Mail", login = LoginData("rowan-m", "q8-other-word", listOf("https://mail.example"), KEY_TWO)))
            plain = f.seedLogin(v, "Shop", "rowan-s", "q8-plain-word", "https://shop.example")
            seen()
        }

        fun fake(): FakeVaultContent = assertNotNull(api.fake.fakeContent, "the bed: the vault is open")
        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }
        fun line(id: String, list: IphoneRowList = screens.rows): IphoneRow.Line = assertIs(row(id, list), id)
        fun press(id: String, list: IphoneRowList = screens.rows): IphoneRow.Press = assertIs(row(id, list), id)
        fun code(list: IphoneRowList = screens.rows): IphoneRow.Code = assertIs(row(VALUE, list), VALUE)

        /** The engine's code of now, read from the fake itself, past the counting content. */
        fun engine(id: String): OneTimeCode = assertNotNull(fake().oneTimeCode(id), "the bed: $id has a code")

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

        /** The page of [id] opened and its code shown by its Show press. */
        fun shown(id: String): IphoneRowList {
            open(id)
            press("$LABEL.show.$id").tap.press(emptyMap())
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

        /** The code's text is in no row's id, not in the list's key and in no flow the screens watch. */
        fun holdsNot(code: String, list: IphoneRowList, what: String) {
            assertTrue(ids(list).none { it.contains(code) }, "$what: no id holds the code")
            assertFalse(list.screenKey.contains(code), "$what: the key holds no code")
            for ((part, flow) in watchedOf(m)) assertFalse(shownText(flow.value).contains(code), "$what: $part holds no code")
        }
    }

    private companion object {
        const val KEY_ONE = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        const val KEY_TWO = "otpauth://totp/y?secret=GEZDGNBVGY3TQOJQ"
        const val LABEL = "vault.item.code"
        const val VALUE = "vault.item.code.value"
        const val GAP = "vault.item.code.gap"
        const val END = "vault.item.code.end"
        const val COPY = "vault.item.code.copy."
    }

    private fun codeIds(ids: List<String>): List<String> = ids.filter { it == LABEL || it.startsWith("$LABEL.") }

    /**
     * Attack: the code drawn before its press, elsewhere, not in threes, without its seconds, its period or its presses,
     * shares a section with the rows around it, or stands on a page that has no code.
     */
    @Test
    fun theCodeStandsAfterThePasswordOnlyWhereTheEngineGivesOne() {
        val b = Bed()
        val first = b.open(b.coded)
        val show = "$LABEL.show.${b.coded}"
        val copy = "$COPY${b.coded}"
        assertEquals(listOf(GAP, LABEL, show, copy, END), codeIds(b.ids(first)), "before its press: the label, its Show and its copy, in its section")
        assertEquals(0, b.api.codes, "nothing asked before a press")
        b.press(show, first).tap.press(emptyMap())
        val l = b.screens.rows
        val now = b.engine(b.coded)
        val ids = b.ids(l)
        val hide = "$LABEL.hide.${b.coded}"
        val after = ids.indexOf("${IphoneItemRows.PASSWORD_ROW}.copy.${b.coded}")
        assertTrue(after >= 0, "the bed: the password's copy press")
        assertEquals(listOf(GAP, VALUE, hide, copy, END), ids.subList(after + 1, after + 6), "after the password's rows: a gap, the code and the presses it holds, a gap")
        assertEquals("${IphoneItemRows.ADDRESS}.0", ids[after + 6], "then the addresses")
        assertEquals(listOf(GAP, VALUE, hide, copy, END), codeIds(ids), "no other row of the code: no line of seconds")
        assertIs<IphoneRow.Gap>(b.row(GAP, l), "a section of its own: opened by a gap")
        assertIs<IphoneRow.Gap>(b.row(END, l), "and closed by one")
        val top = l.rows.map { it.id }
        assertTrue(VALUE in top && copy !in top && hide !in top, "the presses stand inside the code's row, not as rows of the page")
        val c = b.code(l)
        assertEquals(now.code.chunked(3), c.groups, "the engine's code of now, in threes")
        assertFalse(c.numbered, "not numbered")
        assertTrue(c.large, "large")
        assertTrue(c.oneTime, "a one-time code")
        assertEquals(IphonePlaceholder.ITEM_CODE, assertIs<IphoneText.Ph>(c.label).placeholder, "its label")
        assertEquals(now.secondsRemaining, c.secondsLeft, "the seconds left, for the ring")
        assertEquals(now.periodSeconds, c.periodSeconds, "the period, for the ring")
        assertTrue(c.secondsLeft in 1..c.periodSeconds, "the bed: the seconds lie in the period")
        assertEquals("${now.secondsRemaining}s", assertNotNull(c.seconds).shown(), "the seconds in words, as before")
        val many = IphonePlaceholder.DEVICE_LINK_TIME_LEFT
        val one = IphonePlaceholder.DEVICE_LINK_TIME_LEFT_ONE
        assertEquals(counted(now.secondsRemaining.toLong(), many, one).shown(), assertNotNull(c.secondsSpoken).shown(), "the seconds a screen reader says")
        val p = b.press(copy, l)
        assertSame(p, c.clipPress, "the row holds the copy press")
        assertFalse(c.clipDone, "not done before a copy")
        assertEquals(IphonePlaceholder.ITEM_COPY, assertIs<IphoneText.Ph>(p.label).placeholder, "the press's label")
        assertEquals(IphonePressStyle.QUIET, p.style)
        assertTrue(p.enabled && !p.givesClip, "a press that hands its clip over later, enabled")
        b.holdsNot(now.code, l, "a page with a code")
        b.back()
        b.holdsNot(now.code, b.screens.rows, "back on the list")

        b.open(b.plain)
        assertEquals(emptyList(), codeIds(b.ids()), "a login without a code: none of its rows")
        b.back()

        b.api.answersNull = true
        val none = b.shown(b.coded)
        assertEquals(listOf(GAP, LABEL, show, copy, END), codeIds(b.ids(none)), "a code the engine cannot give: the label with its presses, no code")
        val label = assertIs<IphoneRow.Field>(b.row(LABEL, none), "the hidden code: one field row")
        assertEquals(IphonePlaceholder.ITEM_CODE, assertIs<IphoneText.Ph>(label.label).placeholder)
        assertTrue(label.masked, "masked")
        assertTrue(b.ids(none).indexOf(LABEL) > b.ids(none).indexOf("${IphoneItemRows.PASSWORD_ROW}.copy.${b.coded}"), "at the code's place")
        assertEquals(b.ids(none).toSet().size, b.ids(none).size, "no id twice")
        b.crashes.none()
    }

    /** Attack: a tick changes the code within its period, tells no part, or once the period is over asks for a new code by itself. */
    @Test
    fun aTickMovesOnlyTheSecondsAndOnceThePeriodIsOverHidesTheCode() {
        val b = Bed()
        val l = b.shown(b.coded)
        val first = b.engine(b.coded)
        assertEquals(first.code.chunked(3), b.code(l).groups, "the bed: the code of the build")
        assertTrue(first.secondsRemaining > 1, "the bed: more than a second left")
        b.holdsNot(first.code, l, "built")
        val asked = b.api.codes

        b.move(1_000L)
        val beat = b.m.codeBeat.value
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertTrue(IphoneScreenPart.CODE_BEAT in b.parts, "a second later the beat is told: ${b.parts}")
        assertNotEquals(beat, b.m.codeBeat.value, "the beat moved")
        val later = b.screens.rows
        assertNotEquals(b.code(l).seconds?.shown(), b.code(later).seconds?.shown(), "the seconds differ")
        assertEquals(b.code(l).secondsLeft - 1, b.code(later).secondsLeft, "one second fewer on the ring")
        assertEquals(b.code(l).periodSeconds, b.code(later).periodSeconds, "the period stays")
        assertEquals(b.code(l).groups, b.code(later).groups, "the code does not")
        b.holdsNot(first.code, later, "a second later")

        b.move((first.secondsRemaining - 1) * 1_000L)
        val next = b.engine(b.coded)
        assertNotEquals(first.code, next.code, "the bed: the next period's code differs")
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertTrue(IphoneScreenPart.CODE_BEAT in b.parts, "the tick tells the beat: ${b.parts}")
        val turned = b.screens.rows
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", END), codeIds(b.ids(turned)), "the period over: no code, its Show again")
        assertEquals(asked, b.api.codes, "nothing asked by itself")
        b.holdsNot(first.code, turned, "turned, the old code")
        b.holdsNot(next.code, turned, "turned, the new code")
        b.crashes.none()
    }

    /** Attack: a build after the period turned, with no tick between, draws the old code, or the tick then asks by itself. */
    @Test
    fun aBuildAfterThePeriodTurnedDrawsNoOldCodeAndTheTickAsksNothing() {
        val b = Bed()
        val l = b.shown(b.coded)
        val first = b.engine(b.coded)
        assertEquals(first.code.chunked(3), b.code(l).groups, "the bed: the code of the answer")
        val asked = b.api.codes
        b.move(first.secondsRemaining * 1_000L)
        val next = b.engine(b.coded)
        assertNotEquals(first.code, next.code, "the bed: the next period's code differs")
        val built = b.screens.rows
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", END), codeIds(b.ids(built)), "a build with no tick between: no code, its Show again")
        b.holdsNot(first.code, built, "built anew, the old code")
        b.m.tick()
        val ticked = b.screens.rows
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", END), codeIds(b.ids(ticked)), "after the tick: still no code, its Show")
        assertEquals(asked, b.api.codes, "nothing asked by itself")
        assertNull(b.m.itemOnShow.value?.code, "no code held")
        b.crashes.none()
    }

    /** Attack: the model ticks the engine for a code while no page with a code is on show. */
    @Test
    fun withoutAPageWithACodeATickMovesNoBeatAndAsksForNoCode() {
        val b = Bed()
        fun still(what: String) {
            val beat = b.m.codeBeat.value
            val asked = b.api.codes
            b.move(1_000L)
            b.parts.clear()
            b.m.tick()
            assertEquals(beat, b.m.codeBeat.value, "$what: the beat stays")
            assertEquals(asked, b.api.codes, "$what: no code asked")
            assertFalse(IphoneScreenPart.CODE_BEAT in b.parts, "$what: the beat is not told")
        }
        still("no item")
        b.open(b.plain)
        still("a login without a code")
        b.back()
        b.open(b.coded)
        still("a code not shown")
        b.press("$LABEL.show.${b.coded}").tap.press(emptyMap())
        val beat = b.m.codeBeat.value
        b.move(1_000L)
        b.m.tick()
        assertNotEquals(beat, b.m.codeBeat.value, "the bed: with the page on show the beat moves")
        b.back()
        still("after back")
        b.open(b.coded)
        b.lock()
        still("after a lock")
        b.unlock()
        b.open(b.coded)
        b.m.run({ signOut() })
        b.seen()
        assertNull(b.m.itemOnShow.value, "the bed: signed out")
        still("after a sign-out")
        b.crashes.none()
    }

    /** Attack: the copy gives the code the list was built with, or a kept press gives a code off its own page. */
    @Test
    fun theCopyGivesTheCodeOfTheTapOnlyOnItsOwnPage() {
        val b = Bed()
        val l = b.open(b.coded)
        val built = b.engine(b.coded)
        val copy = b.press("$COPY${b.coded}", l)
        b.move(built.secondsRemaining * 1_000L)
        val now = b.engine(b.coded)
        assertNotEquals(built.code, now.code, "the bed: the period turned since the build")
        val clip = assertNotNull(b.screens.copyStored(copy.tap), "a clip")
        assertEquals(now.code, clip.text, "the code of the tap")
        assertEquals(b.m.clipboardClearMs().coerceIn(1_000L, ClientPolicyClamps.CLIPBOARD_CLEAR_MAX_SECONDS * 1_000L), clip.goneAfterMs, "the model's time")
        b.stillOpen()
        // What the copy changes: only its own sign, the press's mark in the model; it holds no code.
        assertEquals("$LABEL.copy", b.m.itemOnShow.value?.copied, "the model holds the press's mark")
        assertEquals(IphonePlaceholder.ITEM_COPIED, assertIs<IphoneText.Ph>(b.press("$COPY${b.coded}").label).placeholder, "the press's sign")
        // The row is drawn done, and the line of the copy stands after the row, inside the code's own section.
        val signedList = b.screens.rows
        val field = assertIs<IphoneRow.Field>(b.row(LABEL, signedList), "the hidden code's field")
        assertTrue(field.clipDone, "the row drawn done")
        assertSame(b.press("$COPY${b.coded}", signedList), field.clipPress, "the row holds the signed press")
        val signed = b.ids(signedList)
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", "$LABEL.copy.said", END), codeIds(signed), "the line of the copy after the press, before the gap")
        b.holdsNot(now.code, b.screens.rows, "after the copy")

        b.back()
        b.open(b.other)
        assertNull(b.screens.copyStored(copy.tap), "kept from another item's page: no clip")
        b.back()
        assertNull(b.screens.copyStored(copy.tap), "after back: no clip")

        val again = b.open(b.coded)
        val kept = b.press("$COPY${b.coded}", again)
        b.lock()
        b.unlock()
        assertNull(b.screens.copyStored(kept.tap), "the list of the next opening: no clip")
        b.open(b.coded)
        assertNull(b.screens.copyStored(kept.tap), "the page of the next opening: no clip")
        assertNotNull(b.screens.copyStored(b.press("$COPY${b.coded}").tap), "the bed: the page's own press gives one")
        b.crashes.none()
    }

    /** Attack: the copy press is enabled while busy, or a throw of the engine escapes or leaves a code. */
    @Test
    fun busyAndAThrowOfTheEngineGiveNoCode() {
        val b = Bed()
        b.screens.actions.openItem(b.coded)
        val s = b.api.snapshot
        val busy = AppSnapshot(s.phase, s.entry, s.locked, s.account, s.instance, s.oldData, true)
        val form = IphoneForm(b.m, null, {}, {})
        val page = IphoneVaultRows.open(form, b.m, "case", { busy }, b.screens.actions) { it }
        assertFalse(b.press("$COPY${b.coded}", page).enabled, "busy: no copy")
        val free = IphoneVaultRows.open(form, b.m, "case", { s }, b.screens.actions) { it }
        assertTrue(b.press("$COPY${b.coded}", free).enabled, "free: enabled")

        val copy = b.press("$COPY${b.coded}")
        val uses = b.fake().recordedUses
        b.api.throws = true
        val beat = b.m.codeBeat.value
        b.move(1_000L)
        b.m.tick()
        assertEquals(beat, b.m.codeBeat.value, "a throw at a tick moves no beat")
        b.crashes.none()
        val l = b.screens.rows
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", END), codeIds(b.ids(l)), "a throw at a build: the page as for no code")
        b.press("$LABEL.show.${b.coded}", l).tap.press(emptyMap())
        assertEquals(listOf(GAP, LABEL, "$LABEL.show.${b.coded}", "$COPY${b.coded}", END), codeIds(b.ids()), "a throw at a Show: no code")
        b.crashes.none()
        assertNull(b.screens.copyStored(copy.tap), "a throw at a tap: no clip")
        b.crashes.none()
        assertEquals(uses, b.fake().recordedUses, "no use recorded")
        b.api.throws = false
    }

    /** Attack: a scene builds no list with a code's page open, an id stands twice, or a code's read is counted as a use. */
    @Test
    fun everySceneBuildsAndNoReadOfTheCodeIsAUse() {
        for (scene in FakeScene.entries) {
            val c = KitBed(scene)
            val screens = IphoneScreens(c.m, c.crashes.scope, {})
            val content = c.fake.fakeContent
            if (content != null && c.api.snapshot.phase == AppPhase.UNLOCKED) {
                val id = content.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", null, emptyList(), KEY_ONE)))
                screens.actions.openItem(id)
                c.m.tick()
            }
            val l = screens.rows
            assertTrue(l.rows.isNotEmpty(), "$scene: a list")
            val ids = ArrayList<String>().also { out -> IphoneForm.walk(l.rows) { out += it.id } }.filter { !it.startsWith("frame.") }
            assertTrue(ids.none { it.startsWith("drawFailed") }, "$scene: built")
            assertEquals(ids.toSet().size, ids.size, "$scene: no id twice")
            c.crashes.none()
        }
        val b = Bed()
        val uses = b.fake().recordedUses
        val l = b.shown(b.coded)
        assertEquals(b.ids(l).toSet().size, b.ids(l).size, "no id twice on the page")
        for (i in 0 until 3) {
            b.move(1_000L)
            b.m.tick()
            assertEquals(1, codeIds(b.ids()).count { it == VALUE }, "a build with the code")
        }
        assertNotNull(b.screens.copyStored(b.press("$COPY${b.coded}").tap), "the bed: a copy")
        assertEquals(uses, b.fake().recordedUses, "the uses are as they were")
        b.crashes.none()
    }
}
