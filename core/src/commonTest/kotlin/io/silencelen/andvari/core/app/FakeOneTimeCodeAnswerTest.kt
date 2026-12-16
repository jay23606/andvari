package io.silencelen.andvari.core.app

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
import kotlin.test.assertNull
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * What [AskAgainApi.requestOneTimeCode] answers on the fake: the ask always comes first; after the yes (or inside the
 * grace) a code, or "unreadable" when the stored key makes no code; null whenever nothing was answered (a cancel, a
 * lock, the setting, an item that is gone or holds no key). Nothing is answered before the yes, and the answer never
 * carries the key.
 */
class FakeOneTimeCodeAnswerTest {
    private val good = "otpauth://totp/Bank?secret=JBSWY3DPEHPK3PXP"
    private val broken = "otpauth://totp/Odd?secret=JBSWY3DPEHPK3PXP&digits=99"

    private class Opened(val app: FakeAppApi, val good: String, val broken: String, val bare: String)

    /** An open vault on a computer, outside the grace: a login with a working key, one with a broken key, one with none. */
    private fun open(): Opened {
        val app = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        val c = assertNotNull(app.fakeContent)
        fun login(name: String, key: String?) = c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = name, login = LoginData(username = "me", password = "pw-a1", totp = key)),
        )
        val opened = Opened(app, login("Bank", good), login("Odd", broken), login("Plain", null))
        app.script.advance(31_000L)
        assertNull(app.snapshot.ask)
        return opened
    }

    private class Results {
        val got = ArrayList<OneTimeCodeAnswer?>()
        val take: (OneTimeCodeAnswer?) -> Unit = { got.add(it) }
    }

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    @Test
    fun aBrokenKeyWithNoGracePutsTheAskOnShowAndAnswersNothingUntilTheYes() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SHOW, r.take)
        assertTrue(r.got.isEmpty(), "nothing before the yes")
        val asking = o.app.asking()
        assertEquals(o.broken, asking.itemId)
        assertEquals(SecretUse.SHOW, asking.use)
        o.app.answerAskWithPassword("pw-bad".toCharArray())
        assertTrue(r.got.isEmpty(), "a wrong answer answers nothing")
        o.app.asking()
        o.app.answerAskWithPassword(PW.toCharArray())
        assertEquals(listOf<OneTimeCodeAnswer?>(OneTimeCodeAnswer.Unreadable), r.got, "unreadable, once, after the yes")
        assertNull(o.app.snapshot.ask)
        assertFalse(r.got.single().toString().contains("JBSWY3DPEHPK3PXP"), "the answer carries no key")
    }

    @Test
    fun aWorkingKeyAnswersACodeAfterTheYesAndNeverTheKey() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.good, SecretUse.CLIPBOARD_COPY, r.take)
        assertTrue(r.got.isEmpty(), "nothing before the yes")
        o.app.asking()
        o.app.answerAskWithPassword(PW.toCharArray())
        val code = assertIs<OneTimeCodeAnswer.Code>(r.got.single()).code
        assertEquals(6, code.code.length)
        assertTrue(code.code.all { it.isDigit() }, "a code of digits, not the key")
        assertEquals(30, code.periodSeconds)
    }

    @Test
    fun insideTheGraceEachKeyIsAnsweredAtOnce() {
        val o = open()
        o.app.requestOneTimeCode(o.good, SecretUse.SHOW) { }
        o.app.answerAskWithPassword(PW.toCharArray())
        o.app.script.advance(29_000L)
        val r = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SHOW, r.take)
        o.app.requestOneTimeCode(o.good, SecretUse.SHOW, r.take)
        o.app.requestOneTimeCode(o.bare, SecretUse.SHOW, r.take)
        assertNull(o.app.snapshot.ask, "nothing is asked inside the grace")
        assertEquals(3, r.got.size)
        assertSame(OneTimeCodeAnswer.Unreadable, r.got[0])
        assertIs<OneTimeCodeAnswer.Code>(r.got[1])
        assertNull(r.got[2], "an item with no key has no code to answer")
    }

    @Test
    fun aCancelOfABrokenKeyAnswersNullNeverUnreadable() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SHOW, r.take)
        o.app.asking()
        o.app.cancelAsk()
        assertEquals(listOf<OneTimeCodeAnswer?>(null), r.got)
        o.app.answerAskWithPassword(PW.toCharArray())
        assertEquals(listOf<OneTimeCodeAnswer?>(null), r.got, "an answer after the cancel hands nothing over")
    }

    @Test
    fun aLaterRequestALockAndTheFiveWrongLockAnswerNullForABrokenKey() {
        val o = open()
        val first = Results()
        val second = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SHOW, first.take)
        o.app.requestOneTimeCode(o.broken, SecretUse.CLIPBOARD_COPY, second.take)
        assertEquals(listOf<OneTimeCodeAnswer?>(null), first.got, "the later request takes its place")
        assertTrue(second.got.isEmpty())
        o.app.lock()
        assertEquals(listOf<OneTimeCodeAnswer?>(null), second.got, "the lock drops it")
        val locked = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SHOW, locked.take)
        assertEquals(listOf<OneTimeCodeAnswer?>(null), locked.got, "locked: null at once")

        val p = open()
        val r = Results()
        p.app.requestOneTimeCode(p.broken, SecretUse.SHOW, r.take)
        repeat(5) { p.app.answerAskWithPassword("pw-bad".toCharArray()) }
        assertEquals(AppPhase.LOCKED, p.app.snapshot.phase)
        assertEquals(listOf<OneTimeCodeAnswer?>(null), r.got)
    }

    @Test
    fun anItemWithNoKeyOrGoneIsAskedFirstAndAnsweredNull() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.bare, SecretUse.SHOW, r.take)
        assertTrue(r.got.isEmpty(), "asked first")
        o.app.asking()
        o.app.answerAskWithPassword(PW.toCharArray())
        assertEquals(listOf<OneTimeCodeAnswer?>(null), r.got, "no key: nothing to answer")
        o.app.script.advance(31_000L)
        val gone = Results()
        o.app.requestOneTimeCode("00000000-0000-4000-8000-00000000ffff", SecretUse.SHOW, gone.take)
        assertTrue(gone.got.isEmpty(), "asked first, even for an item that is not there")
        o.app.asking()
        o.app.answerAskWithPassword(PW.toCharArray())
        assertEquals(listOf<OneTimeCodeAnswer?>(null), gone.got)
    }

    @Test
    fun turningTheSettingOffAnswersNull() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.broken, SecretUse.SETTING_OFF, r.take)
        assertEquals(listOf<OneTimeCodeAnswer?>(null), r.got)
        assertNull(o.app.snapshot.ask)
    }
}
