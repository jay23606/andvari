package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AccountSettingsApi
import io.silencelen.andvari.core.app.AccountSnapshot
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.fake.FakeAppApi
import kotlinx.coroutines.CompletableDeferred
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A card of Settings whose ask is awaited (the deletion's open, or the open of two-step sign-in), then a press of
 * Settings' first section, then the engine's answer: nothing of the answer acts on the page that press opened or is
 * drawn over it or beside it, and the answer stands in its card once the page's own way back brings Settings again.
 */
class IphoneSettingsPagesCardAnswerTest {
    /** The engine's account settings, whose two opens wait for [gate] and then answer [answer], or open as the fake does. */
    private class Held(val inner: AccountSettingsApi) : AccountSettingsApi by inner {
        var gate: CompletableDeferred<Unit>? = null
        var answer: PlainResult? = null
        var asked = 0

        override suspend fun openDeletion(): PlainResult {
            asked++
            gate?.await()
            return answer ?: inner.openDeletion()
        }

        override suspend fun openTwoStep(): PlainResult {
            asked++
            gate?.await()
            return answer ?: inner.openTwoStep()
        }
    }

    private class Api(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake {
        val held = Held(fake.settings)
        override val settings: AccountSettingsApi get() = held
    }

    /** A card: its open's press, its line, whether its open is awaited, and what of its open screen stands in its card. */
    private class Card(
        val what: String,
        val open: String,
        val said: String,
        val awaited: (IphoneTrustModel) -> Boolean,
        val screen: (AccountSnapshot) -> Any?,
        val opened: String,
    )

    private val cards = listOf(
        Card("the deletion's open", IphoneDeletionRows.OPEN, IphoneDeletionRows.SAID, { it.deletionOpenAwaited }, { it.deletion }, IphoneDeletionRows.CLOSE),
        Card("two-step's open", IphoneTwoStepRows.OPEN, IphoneTwoStepRows.SAID, { it.twoStepOpenAwaited }, { it.twoStep }, IphoneTwoStepRows.CLOSE),
    )

    /** [card]'s open awaited, [page] opened by its press of Settings' first section, then the engine's answer [answer]. */
    private fun answeredUnder(card: Card, page: SettingsPage, answer: PlainResult?) {
        val what = "${card.what}, ${page.what}, ${answer ?: "opened"}"
        var made: Api? = null
        val b = SheetBed(wrap = { f -> Api(f).also { made = it } })
        val api = assertNotNull(made, "the bed: the engine")
        b.settings()
        val gate = CompletableDeferred<Unit>()
        api.held.gate = gate
        api.held.answer = answer
        b.tap(card.open)
        assertEquals(1, api.held.asked, "$what: the bed: the open asked")
        assertTrue(card.awaited(b.m), "$what: the bed: the open awaited")

        b.tap(page.press)
        assertTrue(page.stands(b.m), "$what: the page opens over Settings while the open is awaited")
        assertTrue(b.m.settingsOnShow(), "$what: Settings is held under the page")
        b.inSheet(SheetKeys.SETTINGS, "$what: the page")
        val before = b.ids()
        val mark = b.list().pageMark
        val words = sheetWords(b.rows())

        gate.complete(Unit)
        b.seen()
        assertFalse(card.awaited(b.m), "$what: answered")
        assertTrue(page.stands(b.m), "$what: the page still stands")
        assertTrue(b.m.settingsOnShow(), "$what: Settings still held under it")
        assertEquals(before, b.ids(), "$what: nothing drawn over or beside the page")
        assertEquals(mark, b.list().pageMark, "$what: still the page drawn")
        assertEquals(words, sheetWords(b.rows()), "$what: no word of the answer over the page")
        b.inSheet(SheetKeys.SETTINGS, "$what: the page after the answer")
        assertTrue(b.ids().none { it.startsWith("vault.settings.") }, "$what: no row of Settings over the page: ${b.ids()}")

        b.back(page.back)
        assertFalse(page.stands(b.m), "$what: the page left")
        val ids = b.ids()
        assertTrue(IphoneVaultRows.SETTINGS_TITLE in ids, "$what: Settings again: $ids")
        if (answer != null) {
            val line = assertIs<IphoneRow.Line>(b.row(card.said), "$what: the answer's line in its card")
            assertTrue(line.text.shown().isNotEmpty(), "$what: the line says something")
        } else {
            assertNotNull(card.screen(assertNotNull(b.api.snapshot.account, "$what: the account")), "$what: the screen opened")
            assertTrue(card.opened in ids, "$what: the open card stands in Settings: $ids")
        }
        b.crashes.none()
    }

    /** Attack: the deletion's answer, come while a page of Settings' first section stands, drawn over that page or acting on it. */
    @Test
    fun theDeletionsAnswerUnderAPageOfTheFirstSectionWaitsForSettings() {
        for (page in SettingsPages.ALL) for (answer in listOf(PlainResult.UNREACHABLE, null)) answeredUnder(cards[0], page, answer)
    }

    /** Attack: two-step's answer, come while a page of Settings' first section stands, drawn over that page or acting on it. */
    @Test
    fun theTwoStepAnswerUnderAPageOfTheFirstSectionWaitsForSettings() {
        for (page in SettingsPages.ALL) for (answer in listOf(PlainResult.UNREACHABLE, null)) answeredUnder(cards[1], page, answer)
    }
}
