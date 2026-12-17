package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.OneTimeCode
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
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
 * The one-time code's row on an item's page on the iPhone takes the password row's shape. Hidden (on open, after Hide,
 * once its period is over): one field row, its label over the hidden face, the eye that shows it and the copy through the
 * ask on the row. Shown: one code row with its ring's seconds and period, the eye that hides it and the copy on the row.
 * No row of the code's seconds stands of its own, and the line of a copy stands after the row.
 */
class IphoneItemCodeRowShapeTest {
    /** The fake with its ask, counting each request for the code. */
    private class Asked(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        var codes = 0

        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) {
            codes++
            fake.requestOneTimeCode(itemId, use, onResult)
        }
    }

    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val raw = fake(FakeScene.VAULTS)
        val api = Asked(raw)
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, {})
        var coded = ""

        init {
            val f = assertNotNull(raw.fakeContent, "the bed: the vault is open")
            coded = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k", "r162-held", listOf("https://bank.example"), KEY)))
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun top(): List<IphoneRow> = screens.rows.rows
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(top()) { out += it } }
        fun ids(): List<String> = rows().map { it.id }
        fun press(id: String): IphoneRow.Press = assertIs(rows().single { it.id == id }, id)
        fun tap(id: String) {
            press(id).tap.press(emptyMap())
            seen()
        }

        /** The ids of the code's own rows of the page, its section's gaps included, in order. */
        fun section(): List<String> = top().map { it.id }.filter { it == CODE || it.startsWith("$CODE.") }

        /** The row of the page that holds the press [id] inside it; null where the press stands as a row of its own. */
        fun holder(id: String): IphoneRow? = top().singleOrNull { r ->
            r.id != id && ArrayList<String>().also { out -> IphoneForm.walk(listOf(r)) { out += it.id } }.contains(id)
        }

        fun engine(): OneTimeCode = assertNotNull(raw.fakeContent?.oneTimeCode(coded), "the bed: a code")

        fun open() {
            assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == coded }.tap.press(emptyMap())
            seen()
            assertEquals(coded, m.itemOnShow.value?.itemId, "the bed: the page of the login")
        }

        fun yes() {
            m.answerAsk(FakeScenes.PASSWORD)
            seen()
        }

        /** Every clock moved on: the content's (the code's), the engine's (the grace's) and the model's own. */
        fun move(ms: Long) {
            assertNotNull(raw.fakeContent, "the bed: the vault is open").nowMs += ms
            raw.nowMs += ms
            clock.now += ms
        }

        /** The code's digits are in no text of the page, no id, not in its key and in no flow the screens watch. */
        fun holdsNot(code: String, what: String) {
            for (r in rows()) {
                assertFalse(r.id.contains(code), "$what: no id holds the code")
                if (r is IphoneRow.Field) {
                    assertFalse(r.value.shown().contains(code), "$what: no field's value holds the code")
                    assertFalse(r.spoken?.shown().orEmpty().contains(code), "$what: no field's spoken words hold the code")
                }
            }
            assertFalse(screens.rows.screenKey.contains(code), "$what: the key holds no code")
            for ((part, flow) in watchedOf(m)) assertFalse(shownText(flow.value).contains(code), "$what: $part holds no code")
        }

        fun noLeft(what: String) = assertTrue(ids().none { it == "$CODE.left" || it.startsWith("$CODE.left.") }, "$what: no row of the seconds of its own")

        /** The hidden code: one field row, as the password's, with its eye that shows it and its copy through the ask. */
        fun hiddenField(what: String): IphoneRow.Field {
            assertEquals(listOf(GAP, CODE, END), section(), "$what: one row between the section's gaps")
            val field = assertIs<IphoneRow.Field>(top().single { it.id == CODE }, "$what: the code is one field row")
            assertEquals(IphonePlaceholder.ITEM_CODE, assertIs<IphoneText.Ph>(field.label).placeholder, "$what: its label")
            assertTrue(field.masked, "$what: masked")
            assertEquals(IphoneItemRows.MASK, field.value.shown(), "$what: the password's hidden face")
            assertEquals(IphonePlaceholder.ITEM_HIDDEN_VALUE_SPOKEN, assertIs<IphoneText.Ph>(assertNotNull(field.spoken, "$what: spoken")).placeholder, "$what: the hidden value's words")
            val show = press("$CODE.show.$coded")
            assertEquals(CODE, holder(show.id)?.id, "$what: the Show press stands on the field row")
            assertEquals(IphonePlaceholder.ITEM_REVEAL, assertIs<IphoneText.Ph>(show.label).placeholder, "$what: the eye reads Show")
            assertFalse(show.givesClip || show.handsClip, "$what: the eye gives no clip")
            val copy = press("$CODE.copy.$coded")
            assertEquals(CODE, holder(copy.id)?.id, "$what: the copy press stands on the field row")
            assertTrue(!copy.givesClip && copy.handsClip, "$what: the copy hands its clip over through the ask")
            assertEquals(show.id, field.eyePress?.id, "$what: the field's eye is Show")
            assertEquals(copy.id, field.clipPress?.id, "$what: the field's copy press")
            assertFalse("$CODE.hide.$coded" in ids(), "$what: no Hide press")
            assertFalse(VALUE in ids(), "$what: no code row")
            noLeft(what)
            return field
        }

        /** The shown code: N11's one code row, with its eye that hides it and its copy on the row. */
        fun shownCode(what: String): IphoneRow.Code {
            assertEquals(listOf(GAP, VALUE, END), section(), "$what: one row between the section's gaps")
            val code = assertIs<IphoneRow.Code>(top().single { it.id == VALUE }, "$what: the code is one code row")
            val now = engine()
            assertEquals(now.code.chunked(3), code.groups, "$what: the code in threes")
            assertTrue(code.oneTime && code.large && !code.numbered, "$what: a large one-time code")
            assertEquals(now.periodSeconds, code.periodSeconds, "$what: the ring's period")
            assertTrue(code.secondsLeft in 1..code.periodSeconds, "$what: the ring's seconds lie in the period")
            assertEquals("${code.secondsLeft}s", assertNotNull(code.seconds, "$what: the seconds").shown(), "$what: the seconds beside the ring")
            val hide = press("$CODE.hide.$coded")
            assertEquals(VALUE, holder(hide.id)?.id, "$what: the Hide press stands on the code row")
            assertEquals(IphonePlaceholder.ITEM_HIDE, assertIs<IphoneText.Ph>(hide.label).placeholder, "$what: the eye reads Hide")
            assertFalse(hide.givesClip || hide.handsClip, "$what: the eye gives no clip")
            val copy = press("$CODE.copy.$coded")
            assertEquals(VALUE, holder(copy.id)?.id, "$what: the copy press stands on the code row")
            assertTrue(!copy.givesClip && copy.handsClip, "$what: the copy hands its clip over through the ask")
            assertEquals(hide.id, code.eyePress?.id, "$what: the code row's eye is Hide")
            assertEquals(copy.id, code.clipPress?.id, "$what: the code row's copy press")
            assertFalse("$CODE.show.$coded" in ids(), "$what: no Show press")
            assertFalse(top().any { it.id == CODE }, "$what: no hidden field")
            noLeft(what)
            return code
        }
    }

    private companion object {
        const val KEY = "otpauth://totp/x?secret=JBSWY3DPEHPK3PXP"
        const val CODE = "vault.item.code"
        const val VALUE = "vault.item.code.value"
        const val GAP = "vault.item.code.gap"
        const val END = "vault.item.code.end"
    }

    /** Attack: the hidden code drawn as a loose label and press, its digits in the row, or its eye or copy off the row. */
    @Test
    fun theHiddenCodeIsOneFieldWithItsShowEyeAndItsAskedCopy() {
        val b = Bed()
        b.open()
        b.hiddenField("on open")
        assertEquals(0, b.api.codes, "nothing asked at the build")
        b.holdsNot(b.engine().code, "on open")
        b.crashes.none()
    }

    /** Attack: the shown code drawn with a seconds line of its own, its Hide as a loose press, or the copy off the row. */
    @Test
    fun theShownCodeIsTheCodeRowWithItsHideEyeAndHideTakesItBackToTheField() {
        val b = Bed()
        b.open()
        b.tap("$CODE.show.${b.coded}")
        assertIs<AskState.Asking>(b.raw.snapshot.ask, "the eye asks")
        b.hiddenField("while the ask is on show")
        b.yes()
        b.shownCode("after the yes")
        b.tap("$CODE.hide.${b.coded}")
        b.hiddenField("after Hide")
        b.holdsNot(b.engine().code, "after Hide")
        b.crashes.none()
    }

    /** Attack: once the period is over the code row stays, turns into another shape, or the page asks by itself. */
    @Test
    fun onceThePeriodIsOverTheRowIsTheHiddenFieldAgainAndNothingAsks() {
        val b = Bed()
        b.open()
        b.tap("$CODE.show.${b.coded}")
        b.yes()
        val first = b.engine()
        b.shownCode("shown")
        val asked = b.api.codes
        b.move(1_000L)
        b.m.tick()
        b.seen()
        b.shownCode("a second later")
        b.move((first.secondsRemaining - 1) * 1_000L)
        b.m.tick()
        b.seen()
        b.hiddenField("the period over")
        assertEquals(asked, b.api.codes, "nothing asked by itself")
        assertFalse(b.raw.snapshot.ask is AskState.Asking, "no ask on show")
        assertNull(b.m.itemOnShow.value?.code, "no code held")
        b.holdsNot(first.code, "the period over, the old code")
        b.holdsNot(b.engine().code, "the period over, the new code")
        b.crashes.none()
    }

    /** Attack: the line of a copy stands before the row or inside it, or the row is not drawn done. */
    @Test
    fun theCopiedLineStandsAfterTheRowHiddenOrShown() {
        val b = Bed()
        b.open()
        b.tap("$CODE.copy.${b.coded}")
        b.yes()
        val clip = assertNotNull(b.screens.rows.takeClip(), "the clip")
        clip.written()
        b.seen()
        assertEquals(listOf(GAP, CODE, "$CODE.copy.said", END), b.section(), "hidden: the line after the field row")
        assertTrue(assertIs<IphoneRow.Field>(b.top().single { it.id == CODE }).clipDone, "hidden: the field drawn done")
        b.tap("$CODE.show.${b.coded}")
        assertEquals(listOf(GAP, VALUE, "$CODE.copy.said", END), b.section(), "shown: the line after the code row")
        assertTrue(assertIs<IphoneRow.Code>(b.top().single { it.id == VALUE }).clipDone, "shown: the code row drawn done")
        b.noLeft("copied")
        b.crashes.none()
    }
}
