package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.QuickUnlockSetting
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Quick unlock names the biometric the phone said ([IphoneTrustModel.quickUnlockKind]). The lock screen's press says Face
 * ID or Touch ID in its words and leads with that system symbol; Settings' offer to turn it on asks in the words of the
 * question in front of the vault's list. Where the phone said none, the press keeps the words that name no kind and has
 * no symbol, and the offer keeps the words that name no kind. Each case names the entry of its words, looked up among
 * [IphonePlaceholder.entries] by that name.
 */
class IphoneQuickUnlockKindTest {
    /** The fake locked with quick unlock offered on its lock screen, the model over it and its screens. */
    private class LockBed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.LOCKED)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            api.script.biometricAvailable = true
            api.script.quickUnlock = true
            api.publish()
            seen()
            assertTrue(assertNotNull(api.snapshot.locked, "the bed: the lock screen").quickUnlock, "the bed: quick unlock offered")
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun quick(): IphoneRow.Press = assertIs<IphoneRow.Press>(all().single { it.id == QUICK }, QUICK)
    }

    /** The fake signed in with the vault open and its Settings on show. */
    private class SettingsBed {
        val crashes = Crashes()
        val api: FakeAppApi = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})

        init {
            seen()
            assertIs<IphoneRow.Press>(all().single { it.id == IphoneVaultRows.SETTINGS }, "the bed: Settings' press").tap.press(emptyMap())
            seen()
            assertTrue(m.settingsOnShow(), "the bed: Settings")
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun setting(): QuickUnlockSetting = assertNotNull(api.snapshot.account, "the bed: signed in").quickUnlock
        fun line(): IphoneRow.Line = assertIs<IphoneRow.Line>(all().single { it.id == IphoneQuickUnlockRows.LINE }, "the card's line")

        /** Quick unlock can be had and is off; the engine offers it now where [offered] says so. */
        fun off(offered: Boolean) {
            api.script.biometricAvailable = true
            api.script.quickUnlock = false
            assertNotNull(api.sessionServer, "the bed: a session").offlineCacheAllowed = true
            api.publish()
            seen()
            if (!offered && setting().offerNow) {
                api.settings.quickUnlockNotNow(setting())
                seen()
            }
            assertEquals(QuickUnlockState.OFF, setting().state, "the bed: off")
            assertEquals(offered, setting().offerNow, "the bed: the offer")
        }
    }

    /** What one kind draws: the press's symbol, the name of the entry of its words, and those words. */
    private class Drawn(val symbol: String?, val entry: String, val words: String)

    private companion object {
        const val QUICK = "lock.quick"

        val LOCK_SCREEN = listOf(
            IphoneBiometryKind.FACE_ID to Drawn("faceid", "QUICK_UNLOCK_BUTTON_FACE_ID", "Unlock with Face ID"),
            IphoneBiometryKind.TOUCH_ID to Drawn("touchid", "QUICK_UNLOCK_BUTTON_TOUCH_ID", "Unlock with Touch ID"),
            IphoneBiometryKind.UNKNOWN to Drawn(null, "QUICK_UNLOCK_BUTTON", "Unlock with fingerprint or face"),
        )

        val OFFER = listOf(
            IphoneBiometryKind.FACE_ID to Drawn(null, "QUICK_UNLOCK_FRONT_FACE_ID", "Unlock with Face ID next time?"),
            IphoneBiometryKind.TOUCH_ID to Drawn(null, "QUICK_UNLOCK_FRONT_TOUCH_ID", "Unlock with Touch ID next time?"),
            IphoneBiometryKind.UNKNOWN to Drawn(null, "QUICK_UNLOCK_OFFER", "Unlock with your fingerprint or face next time?"),
        )
    }

    private fun entry(name: String): IphonePlaceholder =
        assertNotNull(IphonePlaceholder.entries.firstOrNull { it.name == name }, "an entry named $name")

    private fun placeholderOf(text: IphoneText, what: String): IphonePlaceholder = assertIs<IphoneText.Ph>(text, what).placeholder

    /** Attack: a kind named the phone did not say, a symbol where it said none, or the press out of its place and style. */
    @Test
    fun theLockScreensQuickUnlockNamesTheKindThePhoneSaid() {
        for ((kind, drawn) in LOCK_SCREEN) {
            val b = LockBed()
            b.m.quickUnlockKindIs(kind)
            val p = b.quick()
            assertEquals(IphonePressStyle.SECOND, p.style, "$kind: a second press")
            assertEquals(IphonePressPlace.LIST, p.place, "$kind: in the rows")
            assertEquals(drawn.symbol, p.symbol, "$kind: its symbol")
            assertEquals(entry(drawn.entry), placeholderOf(p.label, "$kind: its label"), "$kind: the entry of its words")
            assertEquals(drawn.words, p.label.shown(), "$kind: its words")
            assertTrue(p.enabled, "$kind: enabled")
            b.crashes.none()
        }
    }

    /** Attack: the press keeping the kind it was first drawn with after the phone said another, or none. */
    @Test
    fun theLockScreensPressFollowsWhatThePhoneSaysAtEachDrawing() {
        val b = LockBed()
        assertEquals(IphoneBiometryKind.UNKNOWN, b.m.quickUnlockKind, "the bed: the phone said nothing yet")
        assertNull(b.quick().symbol, "nothing said: no symbol")
        assertEquals(entry("QUICK_UNLOCK_BUTTON"), placeholderOf(b.quick().label, "nothing said"))
        for ((kind, drawn) in LOCK_SCREEN) {
            b.m.quickUnlockKindIs(kind)
            val p = b.quick()
            assertEquals(drawn.symbol, p.symbol, "after $kind: its symbol")
            assertEquals(drawn.words, p.label.shown(), "after $kind: its words")
        }
        b.crashes.none()
    }

    /** Attack: Settings' offer naming a kind the phone did not say, or its line without the offer changed by the kind. */
    @Test
    fun settingsOfferAsksInTheWordsOfTheKindThePhoneSaid() {
        for ((kind, drawn) in OFFER) {
            val b = SettingsBed()
            b.m.quickUnlockKindIs(kind)
            b.off(offered = true)
            val line = b.line()
            assertEquals(entry(drawn.entry), placeholderOf(line.text, "$kind: the line"), "$kind: the entry of its words")
            assertEquals(drawn.words, line.text.shown(), "$kind: its words")
            assertEquals(IphoneLineLook.PLAIN, line.look, "$kind: a plain line")
            b.crashes.none()
        }
        // Without the offer the line says the state, whatever the kind.
        for ((kind, _) in OFFER) {
            val b = SettingsBed()
            b.m.quickUnlockKindIs(kind)
            b.off(offered = false)
            assertEquals(IphonePlaceholder.QUICK_UNLOCK_OFF, placeholderOf(b.line().text, "$kind: the state's line"), "$kind: the state's line")
            b.crashes.none()
        }
    }
}
