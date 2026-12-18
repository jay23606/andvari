package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.SaveQueue
import io.silencelen.andvari.core.app.SaveQueued
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The engine's ask: the computer asks by master password and answers a fill at once, a phone asks before a fill; the
 * fill unlock is a master-password unlock that clears the count and the notice, and quick unlock is refused until then;
 * the three request roads ask first outside the grace, hand nothing before the yes, and answer a cancel with null once.
 */
class EngineAskTest {
    /** One device with the real engine over the fake server, signed up with its vault open. */
    private class Device(platform: AppPlatform, quick: Boolean = false) {
        val crypto = createCryptoProvider()
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val clocks = TestClocks(wall = instance.now)
        val keyWrap: TestKeyWrap? = if (quick) TestKeyWrap() else null
        val app: EngineAppApi = (
            AppEngine(
                platform, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), keyWrap = keyWrap, clocks = clocks,
            ).let { if (platform == AppPlatform.ANDROID) EngineAppApi(it) else EngineDesktopAppApi(it) }
            ).also { it.start() }

        /** The engine itself answers the ask, on the computer as on the phone. */
        val gate: AskAgainApi get() = app

        val content: VaultContent get() = assertNotNull(app.content, "the vault's content is open")

        suspend fun signUp() {
            val env = RestoredStopRig.Env(instance, server, files, state, secure, records, queue, RestoredStopRig.Consent(), app)
            with(RestoredStopRig) { env.signUp() }
            assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
        }

        /** A login "Bank" with a password and a one-time code, saved and synced: its id. */
        suspend fun bank(): String {
            val login = LoginInput("Bank", "me", PASSWORD, listOf("https://bank.test"), "", TOTP, false)
            assertEquals(ActionResult.Ok, content.saveLogin(null, login, null), "the login is saved")
            assertEquals(ActionResult.Ok, content.syncQuietly())
            return content.state.items.single { it.name == "Bank" }.itemId
        }

        /** A login for "Bank" an extension caught, older than the last change of the login, waits for the person: its id. */
        suspend fun catchALogin(): String {
            val queued = SaveQueue.enqueue(queue, crypto, "https://bank.test", "me", CAUGHT, instance.now - 86_400_000L, "safari")
            assertEquals(SaveQueued.QUEUED, queued, "the capture is queued")
            assertEquals(ActionResult.Ok, content.readSaveQueue())
            return assertNotNull(content.state.pendingSaves.firstOrNull(), "the capture waits for the person").id
        }

        suspend fun turnOnQuickUnlock() {
            val setting = assertNotNull(app.snapshot.account).quickUnlock
            assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(setting), "quick unlock is turned on")
        }

        suspend fun quickUnlock(): QuickUnlockResult = app.quickUnlock(assertNotNull(app.snapshot.locked, "on the lock screen"))

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

        fun noAsk(why: String = "no ask is on show") = assertNull(app.snapshot.ask, why)

        fun yes() = gate.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())

        fun wrong() = gate.answerAskWithPassword(WRONG.toCharArray())

        /** What the call back of one show, copy or fill of [itemId]'s password handed over, in order. */
        fun request(itemId: String, use: SecretUse = SecretUse.SHOW): List<String?> =
            ArrayList<String?>().also { got -> gate.requestSecret(itemId, SecretField.PASSWORD, use) { got += it } }
    }

    private suspend fun open(platform: AppPlatform = AppPlatform.ANDROID, quick: Boolean = false): Device =
        Device(platform, quick).also { it.signUp() }

    @Test fun theComputerAsksByMasterPasswordAndAnswersAFillAtOnce() = runBlocking<Unit> {
        val d = open(AppPlatform.LINUX)
        val id = d.bank()
        val shown = d.request(id)
        assertTrue(shown.isEmpty(), "a show outside the grace waits on the ask")
        assertEquals(AskMethod.PASSWORD, d.asking().method)
        assertNull(d.gate.askChallenge(), "no challenge for a master-password ask")
        d.gate.cancelAsk()
        assertEquals(listOf<String?>(null), shown, "a cancel answers null, once")
        d.noAsk("the cancel takes the ask away")
        val filled = d.request(id, SecretUse.FILL)
        assertEquals(listOf<String?>(PASSWORD), filled, "a computer does not ask before a fill")
        d.noAsk()
        val copied = d.request(id, SecretUse.CLIPBOARD_COPY)
        assertTrue(copied.isEmpty(), "a copy outside the grace waits on the ask")
        d.yes()
        assertEquals(listOf<String?>(PASSWORD), copied, "the master password is the yes on the computer")
        d.noAsk()
    }

    @Test fun aPhoneAsksBeforeAFill() = runBlocking<Unit> {
        val d = open()
        val id = d.bank()
        val filled = d.request(id, SecretUse.FILL)
        assertTrue(filled.isEmpty(), "a phone asks before a fill")
        assertEquals(SecretUse.FILL, d.asking().use)
        assertEquals(id, d.asking().itemId)
        d.yes()
        assertEquals(listOf<String?>(PASSWORD), filled)
        d.noAsk()
    }

    @Test fun aFillUnlockClearsTheCountAndTheNotice_andQuickUnlockIsRefusedUntilThen() = runBlocking<Unit> {
        val d = open(quick = true)
        d.turnOnQuickUnlock()
        val id = d.bank()
        d.request(id)
        repeat(LOCK_AFTER) { d.wrong() }
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase, "the fifth wrong answer locks the vault")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, d.app.snapshot.askNotice)
        assertEquals(QuickUnlockResult.USE_PASSWORD, d.quickUnlock(), "no quick unlock after the ask lock")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, d.app.snapshot.askNotice, "a refused quick unlock keeps the notice")
        assertEquals(VaultUnlockResult.DONE, d.app.unlockForFilling(assertNotNull(d.app.snapshot.locked), RestoredStopRig.STRONG, null))
        d.app.lock()
        assertNull(d.app.snapshot.askNotice, "the fill unlock took the notice away")
        assertEquals(QuickUnlockResult.DONE, d.quickUnlock(), "quick unlock again after the fill unlock")
        d.request(id)
        assertEquals(0, d.asking().wrongTries, "the fill unlock set the count back to 0")
    }

    @Test fun outsideTheGraceTheThreeRequestRoadsAskFirst_handNothingBeforeTheYes_andACancelAnswersNullOnce() = runBlocking<Unit> {
        val d = open()
        val id = d.bank()
        val saveId = d.catchALogin()
        val codes = ArrayList<OneTimeCodeAnswer?>()
        d.gate.requestOneTimeCode(id, SecretUse.SHOW) { codes += it }
        assertTrue(codes.isEmpty(), "no code before the yes")
        assertEquals(SecretUse.SHOW, d.asking().use)
        assertEquals(id, d.asking().itemId)
        d.gate.cancelAsk()
        assertEquals(listOf<OneTimeCodeAnswer?>(null), codes)
        // A cancel answers null before any version is looked up, so any version number serves here.
        val earlier = ArrayList<String?>()
        d.gate.requestHistoryPassword(id, 1L, SecretUse.CLIPBOARD_COPY) { earlier += it }
        assertTrue(earlier.isEmpty(), "no earlier password before the yes")
        assertEquals(SecretUse.CLIPBOARD_COPY, d.asking().use)
        d.gate.cancelAsk()
        assertEquals(listOf<String?>(null), earlier)
        val caught = ArrayList<String?>()
        d.gate.requestPendingSavePassword(saveId, SecretUse.SHOW) { caught += it }
        assertTrue(caught.isEmpty(), "no caught password before the yes")
        assertNull(d.asking().itemId)
        d.gate.cancelAsk()
        assertEquals(listOf<String?>(null), caught)
        d.noAsk()
        // A yes hands the code once; inside the grace it opened, the caught password comes at once.
        d.gate.requestOneTimeCode(id, SecretUse.SHOW) { codes += it }
        d.yes()
        assertEquals(2, codes.size)
        assertIs<OneTimeCodeAnswer.Code>(codes[1])
        d.gate.requestPendingSavePassword(saveId, SecretUse.SHOW) { caught += it }
        assertEquals(listOf<String?>(null, CAUGHT), caught)
        d.noAsk()
    }

    private companion object {
        const val PASSWORD = "pw-ask-own-T4q8Lm2X"
        const val CAUGHT = "caught-ask-own-W9d2Kp5R"

        /** A base32 TOTP secret (RFC 6238's example key). */
        const val TOTP = "JBSWY3DPEHPK3PXP"
        const val WRONG = "not the master password"
        const val LOCK_AFTER = 5
    }
}
