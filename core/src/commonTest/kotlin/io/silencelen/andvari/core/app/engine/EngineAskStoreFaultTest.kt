package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskNotice
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.DeviceState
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

/**
 * The fifth wrong answer to the ask locks the vault and leaves master password only even when the device state cannot
 * keep the count: the engine keeps the count and the lock in memory too. A lock mark that cannot be read is master
 * password only.
 */
class EngineAskStoreFaultTest {
    /** The device state, whose ask keys can be made to fail on a write or on a read. */
    private class FaultyState(val inner: MemoryDeviceState) : DeviceState {
        var failWrites = false
        var failReads = false

        override fun get(key: String): String? {
            if (failReads && key.startsWith(ASK_KEYS)) throw IllegalStateException("the state cannot be read")
            return inner.get(key)
        }

        override fun set(key: String, value: String?) {
            if (failWrites && key.startsWith(ASK_KEYS)) throw IllegalStateException("the state cannot be written")
            inner.set(key, value)
        }

        override fun keys(): Set<String>? = inner.keys()
    }

    /** One phone with the real engine over the fake server, signed up with its vault open and quick unlock on. */
    private class Device {
        val crypto = createCryptoProvider()
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val memory = MemoryDeviceState()
        val state = FaultyState(memory)
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val clocks = TestClocks(wall = instance.now)
        val app: EngineAppApi = EngineAppApi(
            AppEngine(
                AppPlatform.ANDROID, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
                { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), keyWrap = TestKeyWrap(), clocks = clocks,
            ),
        ).also { it.start() }

        val gate: AskAgainApi get() = app

        val content: VaultContent get() = assertNotNull(app.content, "the vault's content is open")

        suspend fun signUp() {
            val env = RestoredStopRig.Env(instance, server, files, memory, secure, records, queue, RestoredStopRig.Consent(), app)
            with(RestoredStopRig) { env.signUp() }
            assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
            val setting = assertNotNull(app.snapshot.account).quickUnlock
            assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(setting), "quick unlock is turned on")
        }

        suspend fun bank(): String {
            val login = LoginInput("Bank", "me", BANK_PW, listOf("https://bank.test"), "", "", false)
            assertEquals(ActionResult.Ok, content.saveLogin(null, login, null), "the login is saved")
            assertEquals(ActionResult.Ok, content.syncQuietly())
            return content.state.items.single { it.name == "Bank" }.itemId
        }

        suspend fun quickUnlock(): QuickUnlockResult = app.quickUnlock(assertNotNull(app.snapshot.locked, "on the lock screen"))

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

        fun wrong() = gate.answerAskWithPassword(WRONG.toCharArray())

        fun request(itemId: String): List<String?> =
            ArrayList<String?>().also { got -> gate.requestSecret(itemId, SecretField.PASSWORD, SecretUse.SHOW) { got += it } }
    }

    private suspend fun open(): Device = Device().also { it.signUp() }

    @Test fun theFifthWrongAnswerLocksWithMasterPasswordOnlyWhenTheStateCannotBeWritten() = runBlocking<Unit> {
        val d = open()
        val id = d.bank()
        d.state.failWrites = true
        val shown = d.request(id)
        repeat(LOCK_AFTER - 1) { d.wrong() }
        assertEquals(AppPhase.UNLOCKED, d.app.snapshot.phase, "the vault locked before the fifth wrong answer")
        assertEquals(LOCK_AFTER - 1, d.asking().wrongTries, "a wrong answer was not counted")
        d.wrong()
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase, "the fifth wrong answer did not lock the vault")
        assertEquals(listOf<String?>(null), shown, "the show ended with nothing, once")
        assertEquals(AskNotice.ASK_LOCKED_AFTER_WRONG_ANSWERS, d.app.snapshot.askNotice, "the lock screen has no notice")
        assertEquals(QuickUnlockResult.USE_PASSWORD, d.quickUnlock(), "the ask lock left a quick unlock open")
    }

    @Test fun aLockMarkThatCannotBeReadIsMasterPasswordOnly() = runBlocking<Unit> {
        val d = open()
        d.app.lock()
        d.state.failReads = true
        assertEquals(QuickUnlockResult.USE_PASSWORD, d.quickUnlock(), "a lock mark that cannot be read let a quick unlock in")
    }

    private companion object {
        const val ASK_KEYS = "askAgain."
        const val BANK_PW = "pw-fa-1"
        const val WRONG = "not the master password"
        const val LOCK_AFTER = 5
    }
}
