package io.silencelen.andvari.core.app

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The fake's three further roads to a value behind the ask ([AskAgainApi.requestOneTimeCode],
 * [AskAgainApi.requestHistoryPassword], [AskAgainApi.requestPendingSavePassword]): each asks outside the grace and
 * hands the value after the yes, hands it at once inside the grace, and hands null on a cancel and on a lock.
 */
class FakeAskMoreCallsTest {
    private val older = "pw-old"
    private val newer = "pw-new"
    private val key = "otpauth://totp/Bank?secret=JBSWY3DPEHPK3PXP"

    private class Opened(val app: FakeAppApi, val id: String, val rev: Long)

    /** An open vault on a computer holding one login with a one-time code key and one earlier password. */
    private fun open(): Opened {
        val app = FakeScenes.desktopAt(FakeScene.VAULTS)
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the scene opened the vault")
        val c = assertNotNull(app.fakeContent)
        val id = c.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", login = LoginData(username = "me", password = older, uris = listOf("https://bank.example"), totp = key)),
        )
        val edit = LoginInput("Bank", "me", newer, listOf("https://bank.example"), "", key, false)
        assertEquals(ActionResult.Ok, await { c.saveLogin(id, edit, null) })
        assertEquals(ActionResult.Ok, await { c.openItemHistory(id) })
        val rev = assertNotNull(c.state.history?.versions?.firstOrNull(), "the history is open").rev
        return Opened(app, id, rev)
    }

    private fun FakeAppApi.asking(): AskState.Asking = assertIs<AskState.Asking>(snapshot.ask, "an ask is on show")

    private fun FakeAppApi.answer(password: String) = answerAskWithPassword(password.toCharArray())

    /** What each call back handed over, in order. */
    private class Results {
        val got = ArrayList<Any?>()
        val code: (OneTimeCodeAnswer?) -> Unit = { got.add(it) }
        val text: (String?) -> Unit = { got.add(it) }
    }

    /** The three calls, each with what it hands over for [o] when the yes is given. */
    private fun calls(o: Opened): List<Pair<String, (Results, SecretUse) -> Unit>> = listOf(
        "one-time code" to { r, use -> o.app.requestOneTimeCode(o.id, use, r.code) },
        "earlier password" to { r, use -> o.app.requestHistoryPassword(o.id, o.rev, use, r.text) },
        "pending save" to { r, use -> o.app.requestPendingSavePassword("no-such-save", use, r.text) },
    )

    @Test
    fun eachCallAsksOutsideTheGraceAndHandsOverOnlyAfterTheYes() {
        val o = open()
        for ((name, call) in calls(o)) {
            o.app.script.advance(31_000L)
            val r = Results()
            call(r, SecretUse.SHOW)
            assertTrue(r.got.isEmpty(), "$name: nothing before the yes")
            assertEquals(SecretUse.SHOW, o.app.asking().use, name)
            o.app.answer(PW)
            assertEquals(1, r.got.size, "$name: called once, after the yes")
            assertNull(o.app.snapshot.ask, name)
        }
    }

    @Test
    fun theValuesHandedOverAreTheCodeAndTheEarlierPasswordNeverTheKey() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.id, SecretUse.CLIPBOARD_COPY, r.code)
        assertEquals(o.id, o.app.asking().itemId)
        o.app.answer(PW)
        val code = assertIs<OneTimeCodeAnswer.Code>(r.got.single()).code
        assertEquals(6, code.code.length)
        assertTrue(code.code.all { it.isDigit() }, "a code of digits, not the key")
        assertEquals(30, code.periodSeconds)
        val h = Results()
        o.app.requestHistoryPassword(o.id, o.rev, SecretUse.SHOW, h.text)
        assertEquals(listOf<Any?>(older), h.got, "inside the grace the earlier password comes at once")
        val none = Results()
        o.app.requestHistoryPassword(o.id, o.rev + 999L, SecretUse.SHOW, none.text)
        assertEquals(listOf<Any?>(null), none.got, "null for a revision that is not a version of the item")
        val gone = Results()
        o.app.requestPendingSavePassword("no-such-save", SecretUse.SHOW, gone.text)
        assertEquals(listOf<Any?>(null), gone.got, "null for a save that is not there")
    }

    @Test
    fun insideTheGraceEachCallAnswersAtOnce() {
        val o = open()
        o.app.requestOneTimeCode(o.id, SecretUse.SHOW) { }
        o.app.answer(PW)
        o.app.script.advance(29_000L)
        for ((name, call) in calls(o)) {
            val r = Results()
            call(r, SecretUse.CLIPBOARD_COPY)
            assertEquals(1, r.got.size, "$name: at once inside the grace")
            assertNull(o.app.snapshot.ask, "$name: nothing is asked")
        }
    }

    @Test
    fun theOneTimeCodeIsAskedAgainOnceTheGraceHasEnded() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.id, SecretUse.SHOW, r.code)
        o.app.answer(PW)
        o.app.script.advance(31_000L)
        o.app.requestOneTimeCode(o.id, SecretUse.SHOW, r.code)
        assertEquals(1, r.got.size, "the next period's code waits on a new ask")
        o.app.asking()
        o.app.answer(PW)
        assertEquals(2, r.got.size)
        assertIs<OneTimeCodeAnswer.Code>(r.got[1])
    }

    @Test
    fun aCancelGivesNull() {
        val o = open()
        for ((name, call) in calls(o)) {
            val r = Results()
            call(r, SecretUse.SHOW)
            o.app.cancelAsk()
            assertEquals(listOf<Any?>(null), r.got, name)
            o.app.answer(PW)
            assertEquals(listOf<Any?>(null), r.got, "$name: an answer after the cancel hands nothing over")
            o.app.script.advance(31_000L)
        }
    }

    @Test
    fun aLockWhileAskingGivesNullAndARequestWhileLockedGivesNullAtOnce() {
        for (i in 0 until 3) {
            val o = open()
            val (name, call) = calls(o)[i]
            val r = Results()
            call(r, SecretUse.SHOW)
            o.app.lock()
            assertEquals(listOf<Any?>(null), r.got, "$name: the lock drops it")
            val later = Results()
            call(later, SecretUse.SHOW)
            assertEquals(listOf<Any?>(null), later.got, "$name: locked, null at once")
            assertNull(o.app.snapshot.ask, name)
        }
    }

    @Test
    fun theLockAfterFiveWrongAnswersGivesNull() {
        val o = open()
        val r = Results()
        o.app.requestOneTimeCode(o.id, SecretUse.SHOW, r.code)
        repeat(5) { o.app.answer("pw-bad") }
        assertEquals(AppPhase.LOCKED, o.app.snapshot.phase)
        assertEquals(listOf<Any?>(null), r.got)
    }

    @Test
    fun turningTheSettingOffIsNotAUseOfAValue() {
        val o = open()
        for ((name, call) in calls(o)) {
            val r = Results()
            call(r, SecretUse.SETTING_OFF)
            assertEquals(listOf<Any?>(null), r.got, name)
            assertNull(o.app.snapshot.ask, name)
        }
    }
}
