package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.content.FakeVaultContent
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
 * The sign that Settings' account ID was copied: the same as an item field's copy draws it. The field draws the check
 * (Swift's haptic follows it), the press reads the copied word, and the quiet line of the copy stands directly after the
 * field, under the item field's own keys. It is set only by a copy that gives a clip, goes at the model's first tick at
 * its time, and goes with the page and with a lock.
 */
class IphoneSettingsAccountIdCopiedSignTest {
    private class Bed {
        val crashes = Crashes()
        val clock = HandClock(1_000L)
        val api = fake(FakeScene.VAULTS)
        val parts = ArrayList<IphoneScreenPart>()
        val m: IphoneTrustModel = model(api, crashes, clock.read)
        val screens = IphoneScreens(m, crashes.scope, { parts += it })
        var coded = ""

        init {
            val f = assertNotNull(api.fakeContent, "the bed: the vault is open")
            coded = f.seed(FakeVaultContent.PERSONAL_VAULT_ID, ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-s", "q9-held-word", listOf("https://bank.example"))))
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun rows(list: IphoneRowList = screens.rows): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list.rows) { out += it } }
        fun ids(list: IphoneRowList = screens.rows): List<String> = rows(list).map { it.id }.filter { !it.startsWith("frame.") }
        fun row(id: String, list: IphoneRowList = screens.rows): IphoneRow = rows(list).single { it.id == id }

        /** The account ID's field row of [list]. */
        fun field(list: List<IphoneRow> = rows()): IphoneRow.Field = assertIs(list.single { it.id == IphoneVaultRows.SETTINGS_ACCOUNT_ID })

        /** The account ID's copy press of [list]. */
        fun copy(list: List<IphoneRow> = rows()): IphoneRow.Press = assertNotNull(field(list).clipPress, "the bed: the copy press")

        /** Both clocks moved on: the engine's wall clock, while a content is open, and the model's own. */
        fun move(ms: Long) {
            api.fakeContent?.let { it.nowMs += ms }
            clock.now += ms
        }

        fun settings(): IphoneRowList {
            assertIs<IphoneRow.Press>(row(IphoneVaultRows.SETTINGS)).tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
            return screens.rows
        }

        fun back() {
            assertIs<IphoneRow.Back>(row(IphoneVaultRows.SETTINGS_BACK)).tap.press(emptyMap())
            seen()
            assertFalse(m.settingsOnShow(), "the bed: back on the list")
        }

        fun item(id: String): IphoneRowList {
            val many = assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS))
            many.entries.single { it.id == id }.tap.press(emptyMap())
            assertEquals(id, m.itemOnShow.value?.itemId, "the bed: the page of $id")
            return screens.rows
        }

        fun lock() {
            screens.actions.lock()
            seen()
            assertEquals(AppPhase.LOCKED, api.snapshot.phase, "the bed: locked")
        }

        fun unlock() {
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            seen()
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: opened again")
        }

        fun stillOpen() = assertEquals(AppPhase.UNLOCKED, api.snapshot.phase, "the bed: the vault stays open")

        /** Whether the page on show draws the account ID's sign: the check, the copied word, the line. */
        fun signed(): Boolean {
            val all = rows()
            val f = field(all)
            return f.clipDone && label(assertNotNull(f.clipPress)) == IphonePlaceholder.ITEM_COPIED && all.any { it.id == SAID }
        }
    }

    private companion object {
        /** The id of the line of a copy of the account ID: its copy press's id and the item field's own suffix. */
        const val SAID = "vault.settings.accountId.copy.said"
        const val ITEM_COPY = "vault.item.username.copy"
        const val ITEM_SAID = "$ITEM_COPY.said"
        const val COPIED_MS = 3_500L

        fun label(p: IphoneRow.Press): IphonePlaceholder = assertIs<IphoneText.Ph>(p.label).placeholder
    }

    /** What a row shows, by its kind. */
    private fun look(r: IphoneRow): String = when (r) {
        is IphoneRow.Title -> r.text.shown()
        is IphoneRow.Line -> r.text.shown() + "|" + r.look
        is IphoneRow.Press -> r.label.shown() + "|" + r.enabled + "|" + r.style
        is IphoneRow.Back -> r.label.shown() + "|" + r.enabled
        is IphoneRow.Field -> r.label.shown() + "|" + r.value.shown() + "|" + r.valueId + "|" + r.mono + "|" + r.masked + "|" + r.clipDone
        else -> r::class.simpleName.orEmpty()
    }

    /** Attack: the copy draws no check, no copied word or no line, draws them unlike an item field's, or changes another row. */
    @Test
    fun aCopyDrawsTheSignAsAnItemFieldsCopyDoes() {
        val b = Bed()
        // The yardstick: an item field's copy in the same bed.
        val itemCopy = "$ITEM_COPY.${b.coded}"
        b.item(b.coded)
        assertNotNull(assertIs<IphoneRow.Press>(b.row(itemCopy)).tap.clip(), "the bed: the item field's clip")
        val itemRows = b.rows()
        val itemField = itemRows.filterIsInstance<IphoneRow.Field>().single { it.clipPress?.id == itemCopy }
        val itemLine = assertIs<IphoneRow.Line>(itemRows.single { it.id == ITEM_SAID })
        assertTrue(itemField.clipDone, "the bed: the item field draws its check")
        b.screens.actions.closeItem()
        assertNull(b.m.itemOnShow.value, "the bed: back on the list")

        val before = b.rows(b.settings())
        val account = assertNotNull(b.api.snapshot.account)
        assertFalse(b.field(before).clipDone, "the bed: no check before")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy(before)), "the bed: the copy word before")
        b.parts.clear()
        val clip = assertNotNull(b.copy(before).tap.clip(), "a clip")
        assertEquals(account.accountId, clip.text, "the ID as the account holds it")
        assertEquals(IphoneForm.clipTime(b.m.clipboardClearMs()), clip.goneAfterMs, "the model's clipboard time")
        val after = b.rows()
        val f = b.field(after)
        assertTrue(f.clipDone, "the copy sets the sign: the field draws the check, and the haptic follows it")
        assertEquals(itemField.clipDone, f.clipDone, "as the item field's")
        val p = assertNotNull(f.clipPress)
        assertEquals(label(assertNotNull(itemField.clipPress)), label(p), "the press reads the item field's copied word")
        assertEquals(IphonePlaceholder.ITEM_COPIED, label(p))
        assertEquals(b.copy(before).enabled, p.enabled, "as enabled as before")
        assertEquals(IphonePressStyle.QUIET, p.style)
        val line = assertIs<IphoneRow.Line>(after.single { it.id == SAID })
        assertEquals(itemLine.look, line.look, "the item field's look of the line")
        assertEquals(IphoneLineLook.QUIET, line.look)
        assertEquals(assertIs<IphoneText.Ph>(itemLine.text).placeholder, assertIs<IphoneText.Ph>(line.text).placeholder, "the item field's key")
        assertEquals(itemLine.text.shown(), line.text.shown(), "the item field's words, the same seconds")
        val n = IphoneForm.clipTime(b.m.clipboardClearMs()) / 1000
        assertEquals(counted(n, IphonePlaceholder.ITEM_COPIED_NOTE, IphonePlaceholder.ITEM_COPIED_NOTE_ONE).shown(), line.text.shown(), "the clip's seconds")
        assertTrue(b.parts.isNotEmpty(), "a part is told, so the phone draws the sign: ${b.parts}")

        // Directly after the field and its press, before the account ID's own line; no other row differs.
        val was = b.ids(b.screens.rows).filter { it != SAID }
        val now = b.ids()
        val at = now.indexOf(IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY)
        assertEquals(listOf(IphoneVaultRows.SETTINGS_ACCOUNT_ID, IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY, SAID, IphoneVaultRows.SETTINGS_ACCOUNT_ID_LINE), now.subList(at - 1, at + 3))
        assertEquals(before.map { it.id }.filter { !it.startsWith("frame.") }, was, "the line is the one row added")
        fun others(rows: List<IphoneRow>) = rows.filter { it.id != IphoneVaultRows.SETTINGS_ACCOUNT_ID && it.id != IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY && it.id != SAID }.map { it.id to look(it) }
        assertEquals(others(before), others(after), "no other row differs")
        assertEquals(1, now.count { it.endsWith(".said") && it.startsWith("vault.settings.") }, "one line of a copy")
        assertEquals(now.toSet().size, now.size, "no id twice")
        b.stillOpen()
        b.crashes.none()
    }

    /** Attack: the sign is never taken away, goes before its time or without a tick, or a copy again keeps the first time. */
    @Test
    fun theSignGoesAtTheFirstTickAtItsTimeAndOnlyAtATick() {
        val b = Bed()
        b.settings()
        assertNotNull(b.copy().tap.clip(), "the bed: a clip")
        assertTrue(b.signed(), "the copy sets the sign")
        b.move(COPIED_MS - 100L)
        b.m.tick()
        b.stillOpen()
        assertTrue(b.signed(), "3,400 ms on: the sign stands")
        b.move(100L)
        b.parts.clear()
        b.m.tick()
        b.stillOpen()
        assertFalse(b.field().clipDone, "3,500 ms on: the check is gone")
        assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy()), "the press reads the copy word again")
        assertFalse(SAID in b.ids(), "the line is gone")
        assertTrue(b.parts.isNotEmpty(), "a part is told, so the phone draws it again: ${b.parts}")

        assertNotNull(b.copy().tap.clip(), "the bed: a clip again")
        b.move(60_000L)
        assertTrue(b.signed(), "far on with no tick: the sign stands")
        b.m.tick()
        b.stillOpen()
        assertFalse(b.signed(), "far on, at a tick: gone")

        assertNotNull(b.copy().tap.clip(), "the bed: a clip")
        b.move(3_000L)
        assertNotNull(b.copy().tap.clip(), "the same press again")
        b.move(3_400L)
        b.m.tick()
        assertTrue(b.signed(), "the second copy starts the time anew")
        b.move(100L)
        b.m.tick()
        assertFalse(b.signed(), "and it ends 3,500 ms after the second")
        b.stillOpen()
        b.crashes.none()
    }

    /** Attack: the sign outlives Settings or a lock, comes back with the page, or a kept press signs after the page went. */
    @Test
    fun everyWayThePageGoesLetsTheSignGo() {
        val b = Bed()
        fun sign() {
            assertNotNull(b.copy().tap.clip(), "the bed: a clip")
            assertTrue(b.signed(), "the copy sets the sign")
        }
        fun reopened(what: String) {
            val l = b.rows(b.settings())
            assertFalse(b.field(l).clipDone, "$what: opened again, no check")
            assertEquals(IphonePlaceholder.ITEM_COPY, label(b.copy(l)), "$what: opened again, the copy word")
            assertTrue(l.none { it.id == SAID }, "$what: opened again, no line")
        }
        fun noMarkHeld(what: String) {
            for ((part, flow) in watchedOf(b.m)) {
                assertFalse(shownText(flow.value).contains(IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY), "$what: $part holds no mark")
            }
        }

        b.settings()
        sign()
        val kept = b.copy()
        b.back()
        noMarkHeld("the way back")
        assertNull(kept.tap.clip(), "kept after the page went: no clip")
        noMarkHeld("a kept press")
        reopened("the way back")

        sign()
        b.lock()
        noMarkHeld("a lock by the press")
        b.unlock()
        assertFalse(b.m.settingsOnShow(), "the bed: the list after the unlock")
        reopened("a lock by the press")

        sign()
        b.m.touched()
        b.move(b.m.autoLockMs())
        b.m.tick()
        b.seen()
        assertEquals(AppPhase.LOCKED, b.api.snapshot.phase, "the bed: locked by idle time")
        noMarkHeld("a lock by idle time")
        b.unlock()
        reopened("a lock by idle time")

        sign()
        b.m.run({ signOut() })
        b.seen()
        assertFalse(b.m.settingsOnShow(), "the bed: signed out")
        noMarkHeld("a sign-out")

        val c = Bed()
        c.settings()
        assertNotNull(c.copy().tap.clip(), "the bed: a clip")
        assertTrue(c.signed(), "the copy sets the sign")
        c.m.close()
        for ((part, flow) in watchedOf(c.m)) {
            assertFalse(shownText(flow.value).contains(IphoneVaultRows.SETTINGS_ACCOUNT_ID_COPY), "the model's close: $part holds no mark")
        }
        b.crashes.none()
        c.crashes.none()
    }
}
