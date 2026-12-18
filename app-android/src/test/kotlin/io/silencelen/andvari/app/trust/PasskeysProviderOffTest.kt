package io.silencelen.andvari.app.trust

import android.content.Context
import io.silencelen.andvari.app.autofill.FillLog
import io.silencelen.andvari.app.passkey.ProviderState
import io.silencelen.andvari.app.passkey.ProviderWatch
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import org.junit.After
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * From Android 14 the phone says whether it uses andvari for passkeys. The passkeys card shows that state, keeping its
 * press that opens Android's setting; when the phone stops using andvari after it did, a notice says so once; and a
 * log line names the state (an enum, nothing of the person). The platform's answer comes through one seam.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeysProviderOffTest {
    private val ctx: Context get() = RuntimeEnvironment.getApplication()
    private val lines = mutableListOf<String>()
    private lateinit var keptSink: (String) -> Unit
    private lateinit var keptPlatform: (Context) -> Boolean
    private var platformOn: Boolean? = true
    private var asked = 0

    @Before
    fun seams() {
        keptSink = FillLog.sink
        FillLog.sink = { lines += it }
        keptPlatform = ProviderWatch.platform
        ProviderWatch.platform = { asked++; platformOn ?: throw SecurityException("no answer") }
    }

    @After
    fun putBack() {
        FillLog.sink = keptSink
        ProviderWatch.platform = keptPlatform
    }

    private fun ph(t: UiText?): Placeholder = assertIs<UiText.Ph>(t).placeholder

    @Test
    fun theCardShowsOffKeepingItsPress_andOnWhenItIs() {
        for (sdk in listOf(34, 35, 36)) for (failed in listOf(false, true)) {
            val off = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = failed, provider = ProviderState.OFF))
            assertEquals(Placeholder.PASSKEYS_PROVIDER_OFF, ph(off.line), "sdk $sdk")
            assertEquals(Placeholder.PASSKEYS_OPEN, ph(off.press), "the press that opens the setting stays")
            assertEquals(Placeholder.PASSKEYS_TITLE, ph(off.title))
            assertEquals(failed, off.noSetting != null)
            val on = assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = failed, provider = ProviderState.ON))
            assertEquals(Placeholder.PASSKEYS_PROVIDER_ON, ph(on.line))
            assertEquals(Placeholder.PASSKEYS_OPEN, ph(on.press))
            // Not known: the card's line as before.
            assertEquals(Placeholder.PASSKEYS_LINE, ph(assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = failed, provider = ProviderState.UNKNOWN)).line))
        }
        for (sdk in listOf(29, 33)) for (p in ProviderState.entries) {
            assertEquals(Placeholder.PASSKEYS_BELOW_14, ph(assertNotNull(passkeysCard(sdk, switchOn = true, openFailed = false, provider = p)).line), "sdk $sdk $p")
        }
        for (p in ProviderState.entries) assertEquals(null, passkeysCard(35, switchOn = false, openFailed = false, provider = p))
    }

    @Test
    fun theStateIsAskedOnlyFrom14WithTheSwitchOn_andAFailedAskIsUnknown() {
        assertEquals(ProviderState.ON, ProviderWatch.state(ctx, 34, switchOn = true))
        platformOn = false
        assertEquals(ProviderState.OFF, ProviderWatch.state(ctx, 35, switchOn = true))
        platformOn = null
        assertEquals(ProviderState.UNKNOWN, ProviderWatch.state(ctx, 35, switchOn = true))
        val before = asked
        assertEquals(ProviderState.UNKNOWN, ProviderWatch.state(ctx, 33, switchOn = true))
        assertEquals(ProviderState.UNKNOWN, ProviderWatch.state(ctx, 35, switchOn = false))
        assertEquals(before, asked, "below 14 or with the switch off the phone is not asked")
    }

    @Test
    fun theNoticeComesOnceWhenOnTurnsOff() {
        platformOn = true
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true), "on: nothing to say")
        platformOn = false
        assertTrue(ProviderWatch.look(ctx, 35, switchOn = true), "on, then off: the notice")
        assertTrue(ProviderWatch.look(ctx, 35, switchOn = true), "it stays until the person answers it")
        ProviderWatch.dismiss(ctx)
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true), "answered: not again while it stays off")
        platformOn = true
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true))
        platformOn = false
        assertTrue(ProviderWatch.look(ctx, 35, switchOn = true), "on again, then off again: said again")
        platformOn = true
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true), "turned back on before it was answered: nothing to say")
    }

    @Test
    fun noNoticeOnAFirstLook_below14_withTheSwitchOff_orWhenThePhoneDoesNotAnswer() {
        platformOn = false
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true), "the first look finds it off: never on here, nothing to say")
        platformOn = true
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true))
        platformOn = null
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = true), "no answer is not off")
        platformOn = false
        assertFalse(ProviderWatch.look(ctx, 33, switchOn = true), "below 14 nothing is asked")
        assertFalse(ProviderWatch.look(ctx, 35, switchOn = false), "switch off: nothing is asked")
        assertTrue(ProviderWatch.look(ctx, 35, switchOn = true), "the last answer that counted was on")
    }

    @Test
    fun eachLookWritesOneLineWithTheStateOnly() {
        platformOn = true
        ProviderWatch.look(ctx, 35, switchOn = true)
        platformOn = false
        ProviderWatch.look(ctx, 35, switchOn = true)
        platformOn = null
        ProviderWatch.look(ctx, 35, switchOn = true)
        ProviderWatch.look(ctx, 33, switchOn = true)
        assertEquals(listOf("passkey provider=ON", "passkey provider=OFF", "passkey provider=UNKNOWN", "passkey provider=UNKNOWN"), lines)
    }

    @Test
    fun whatIsRememberedIsTwoMarksAndNothingElse() {
        platformOn = true
        ProviderWatch.look(ctx, 35, switchOn = true)
        platformOn = false
        ProviderWatch.look(ctx, 35, switchOn = true)
        val kept = ctx.getSharedPreferences(ProviderWatch.PREFS, Context.MODE_PRIVATE).all
        assertEquals(setOf(ProviderWatch.WAS_ON, ProviderWatch.NOTICE_DUE), kept.keys)
        assertTrue(kept.values.all { it is Boolean })
    }

    @Test
    fun thePlatformAskNamesOurOwnProviderOnly() {
        val src = File("src/main/kotlin/io/silencelen/andvari/app/passkey/ProviderWatch.kt").readText()
        assertTrue(src.contains("isEnabledCredentialProviderService(ComponentName(context, AndvariPasskeyService::class.java))"))
        assertSame(ProviderState.UNKNOWN, ProviderWatch.state(ctx, 33, switchOn = true))
    }

    @Test
    fun theNoticeAndTheCardAreWired() {
        val screens = File("src/main/kotlin/io/silencelen/andvari/app/trust/SettingsScreens.kt").readText()
        val card = screens.substringAfter("internal fun PasskeysCard(").substringBefore("\n}\n")
        assertTrue(card.contains(".withProvider(android.os.Build.VERSION.SDK_INT, provider)"))
        val notice = screens.substringAfter("internal fun PasskeysDroppedNotice(").substringBefore("\n}\n")
        for (w in listOf("Placeholder.PASSKEYS_DROPPED_TITLE", "Placeholder.PASSKEYS_DROPPED_LINE", "Placeholder.PASSKEYS_OPEN", "Placeholder.NOT_NOW", "openPasskeySetting(", "ProviderWatch.dismiss(")) {
            assertTrue(notice.contains(w), w)
        }
        val app = File("src/main/kotlin/io/silencelen/andvari/app/trust/TrustApp.kt").readText()
        assertTrue(app.contains("PasskeysDroppedNotice()"))
    }

    @Test
    fun theWordsAreTheApprovedOnesByteForByte() {
        val approved = listOf(
            Placeholder.PASSKEYS_PROVIDER_OFF to "andvari isn't turned on for passkeys on this phone, so it won't save or offer passkeys here.",
            Placeholder.PASSKEYS_PROVIDER_ON to "andvari saves your passkeys in your personal vault and signs you in with them on this phone.",
            Placeholder.PASSKEYS_DROPPED_TITLE to "andvari is no longer used for passkeys",
            Placeholder.PASSKEYS_DROPPED_LINE to "Android stopped using andvari for passkeys on this phone. This can happen after an update, or when another app asks to be used instead. Turn it back on to save and use passkeys here.",
            Placeholder.PASSKEYS_OPEN to "Use andvari for passkeys",
            Placeholder.NOT_NOW to "Not now",
        )
        for ((p, words) in approved) assertEquals(words, p.words, p.name)
    }
}
