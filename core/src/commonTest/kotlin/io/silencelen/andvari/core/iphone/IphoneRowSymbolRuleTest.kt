package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Which presses of the page's rows may carry a symbol that leads their words ([IphoneForm.press]): a quiet, a choice and
 * a second press may; a main and a danger press may not, and a symbol with no name is no symbol. A press built without
 * one has none, whatever its style.
 */
class IphoneRowSymbolRuleTest {
    private fun form(): IphoneForm {
        val crashes = Crashes()
        return IphoneForm(model(fake(FakeScene.VAULTS), crashes), null, {}, {})
    }

    private fun press(form: IphoneForm, style: IphonePressStyle, symbol: String?): IphoneRow.Press =
        form.press("case.${style.name}", IphoneText.Plain("Case"), null, style, true, false, emptyList(), emptyList(), symbol = symbol) { _, run -> run.done() }

    /** Attack: a symbol dropped, or the press moved out of the rows, on a style that may carry one. */
    @Test
    fun aQuietAChoiceAndASecondPressCarryTheirSymbolInTheRows() {
        val f = form()
        for (style in listOf(IphonePressStyle.QUIET, IphonePressStyle.CHOICE, IphonePressStyle.SECOND)) {
            val p = press(f, style, "case.symbol")
            assertEquals("case.symbol", p.symbol, "$style: its symbol")
            assertEquals(IphonePressPlace.LIST, p.place, "$style: in the rows")
            assertEquals(style, p.style, "$style: its style")
            assertTrue(p.enabled, "$style: enabled")
        }
    }

    /** Attack: a main or a danger press given a symbol. */
    @Test
    fun aMainOrADangerPressWithASymbolIsRefused() {
        val f = form()
        for (style in listOf(IphonePressStyle.MAIN, IphonePressStyle.DANGER)) {
            assertFailsWith<IllegalArgumentException>("$style") { press(f, style, "case.symbol") }
            // Without a symbol the same press stands as before.
            assertNull(press(f, style, null).symbol, "$style: no symbol")
        }
    }

    /** Attack: a symbol with no name taken as a symbol. */
    @Test
    fun aSymbolWithNoNameIsRefused() {
        val f = form()
        for (style in listOf(IphonePressStyle.QUIET, IphonePressStyle.CHOICE, IphonePressStyle.SECOND)) {
            assertFailsWith<IllegalArgumentException>("$style") { press(f, style, "") }
        }
    }

    /** Attack: a press built without a symbol given one, by either way of building it. */
    @Test
    fun aPressBuiltWithoutASymbolHasNone() {
        val f = form()
        for (style in IphonePressStyle.entries) {
            assertNull(f.press("case.plain.${style.name}", IphoneText.Plain("Case"), null, style, true, false, emptyList()) { _, run -> run.done() }.symbol, "$style")
            assertNull(f.press("case.empty.${style.name}", IphoneText.Plain("Case"), null, style, true, false, emptyList(), emptyList()) { _, run -> run.done() }.symbol, "$style")
        }
    }
}
