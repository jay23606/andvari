package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskKeyTurnOn
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256PrivateKey
import io.silencelen.andvari.core.crypto.P256Spki
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Turning the fingerprint ask on is asked first, by master password only: the ask always shows (an open grace and the
 * setting being off pass it by), no fingerprint answers it, its answers are checked and counted as every other's, and its
 * yes opens no grace. The yes hands one pass, good for one keep of a new ask key, in the same session, for the same
 * account, within two minutes.
 */
class EngineAskTurnOnTest {
    /** One device with the real engine over the fake server. */
    private class Device(val platform: AppPlatform = AppPlatform.ANDROID) {
        val crypto = createCryptoProvider()
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()

        /** The engine's secure store: [secure] itself, whose writes can be made to fail. */
        val secureWrites = WritesCanFail(secure)
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val clocks = TestClocks(wall = instance.now)
        val app: EngineAppApi = AppEngine(
            platform, "Device", BearerTransport(mapOf(instance.origin to server)), state, secureWrites, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), keyWrap = TestKeyWrap(), clocks = clocks,
        ).let { if (platform == AppPlatform.ANDROID) EngineAppApi(it) else EngineDesktopAppApi(it) }.also { it.start() }

        private val env: RestoredStopRig.Env
            get() = RestoredStopRig.Env(instance, server, files, state, secure, records, queue, RestoredStopRig.Consent(), app)

        val keys: AskKeyApi get() = app

        suspend fun signUp() = with(RestoredStopRig) { env.signUp() }

        /** A second account signs up on this device, at the same server, through the screens. */
        suspend fun signUpOther() = with(RestoredStopRig) {
            val a = app
            a.entry.openOwnServer(a.at())
            assertEquals(ServerResult.DONE, a.entry.submitServerAddress(a.at(), "h.example"))
            (a.snapshot.entry as? EntryScreen.TrustGate)?.let { assertEquals(ServerResult.DONE, a.entry.confirmTrustGate(it)) }
            assertEquals(ServerResult.DONE, a.entry.createAccountHere(a.at()))
            assertEquals(SignUpStartResult.DONE, a.entry.startSignUp(a.at(), OTHER_EMAIL, true))
            assertEquals(CodeResult.DONE, a.entry.verifySignUpCode(a.at(), "482915"))
            assertEquals(CreateAccountResult.DONE, a.entry.createAccount(a.at(), NewAccountInput("", "Bob", RestoredStopRig.STRONG, true)))
            val kit = a.at<EntryScreen.Kit>()
            val doc = assertNotNull(a.kit.kitDocument(kit.kit))
            a.kit.proceedToConfirm(kit.kit)
            val confirm = a.at<EntryScreen.Kit>().kit
            assertEquals(KitConfirmResult.DONE, a.kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }))
            assertEquals(AppPhase.UNLOCKED, a.snapshot.phase)
        }

        suspend fun unlock() = assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), RestoredStopRig.STRONG))

        suspend fun signOut() {
            val check = assertNotNull(app.signOutCheck(), "a sign-out is possible")
            assertEquals(PlainResult.DONE, app.signOutConfirmed(check))
            assertEquals(AppPhase.ENTRY, app.snapshot.phase)
        }

        suspend fun quickOn() {
            val setting = assertNotNull(app.snapshot.account).quickUnlock
            if (setting.state != QuickUnlockState.ON) assertEquals(QuickEnrolResult.DONE, app.settings.turnOnQuickUnlock(setting))
            assertEquals(QuickUnlockState.ON, assertNotNull(app.snapshot.account).quickUnlock.state, "quick unlock is on")
        }

        fun accountId(): String = assertNotNull(app.snapshot.account).accountId

        fun keep(key: P256PrivateKey) = assertTrue(keys.keepAskPublicKey(P256Spki.write(key.publicKey)), "the key is kept")

        suspend fun bank(): String {
            val c = assertNotNull(app.content)
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "me", SAMPLE, listOf("https://bank.test"), "", "", false), null))
            assertEquals(ActionResult.Ok, c.syncQuietly())
            return c.state.items.single { it.name == "Bank" }.itemId
        }

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

        fun noAsk(why: String = "no ask is on show") = assertNull(app.snapshot.ask, why)

        fun challenge(): AskChallenge = assertNotNull(app.askChallenge(), "a fingerprint ask hands out a challenge")

        fun yes() = app.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())

        fun wrong() = app.answerAskWithPassword(WRONG.toCharArray())

        fun request(itemId: String): List<String?> =
            ArrayList<String?>().also { got -> app.requestSecret(itemId, SecretField.PASSWORD, SecretUse.SHOW) { got += it } }

        /** What one ask to turn the fingerprint ask on handed over, in order. */
        fun turnOn(accountId: String = accountId()): List<AskKeyTurnOn?> =
            ArrayList<AskKeyTurnOn?>().also { got -> keys.askToTurnOn(accountId) { got += it } }

        /** The pass of one turn-on ask answered with the master password. */
        fun pass(): AskKeyTurnOn {
            val heard = turnOn()
            yes()
            return assertNotNull(heard.single(), "the yes hands a pass")
        }
    }

    /** A secure store over [held] whose writes throw while [failing] is set; reads always answer what [held] keeps. */
    private class WritesCanFail(private val held: MemoryDeviceState) : DeviceState {
        var failing = false

        override fun get(key: String): String? = held.get(key)

        override fun keys(): Set<String> = held.keys()

        override fun set(key: String, value: String?) {
            if (failing) throw IllegalStateException("the store cannot be written")
            held.set(key, value)
        }
    }

    private class Answer(override val challenge: AskChallenge, private val use: (ByteArray) -> ByteArray) : BiometricAnswer {
        override fun useKey(input: ByteArray): ByteArray = use(input)
    }

    private fun signedBy(key: P256PrivateKey, challenge: AskChallenge) = Answer(challenge) { key.sign(it) }

    private fun spkiOf(key: P256PrivateKey): ByteArray = P256Spki.write(key.publicKey)

    /** An Android phone, signed up with its vault open and quick unlock on. */
    private suspend fun phone(): Device = Device().also {
        it.signUp()
        it.quickOn()
    }

    @Test fun theTurnOnAskShowsInsideTheGraceAndWithTheSettingOff_andNoFingerprintAnswersIt() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val key = P256.generate()
        d.keep(key)
        val shown = d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.asking().method)
        assertFalse(d.asking().turnsOnFingerprint, "a show is not the turn-on ask")
        val earlier = d.challenge()
        val heard = d.turnOn()
        assertEquals(listOf<String?>(null), shown, "the turn-on ask takes the place of the show")
        val asking = d.asking()
        assertTrue(asking.turnsOnFingerprint)
        assertEquals(SecretUse.SHOW, asking.use)
        assertNull(asking.itemId)
        assertEquals(AskMethod.PASSWORD, asking.method, "by master password, with a key kept and quick unlock on")
        assertNull(d.app.askChallenge(), "no challenge for it")
        d.app.answerAskWithBiometric(signedBy(key, earlier))
        d.app.answerAskWithBiometric(signedBy(key, AskChallenge(ByteArray(32) { 7 })))
        d.app.useMasterPasswordForAsk()
        assertTrue(heard.isEmpty(), "no fingerprint answers it")
        assertTrue(d.asking().turnsOnFingerprint, "it stays on show")
        d.app.cancelAsk()
        assertEquals(listOf<AskKeyTurnOn?>(null), heard, "a cancel: nothing")
        d.noAsk()

        val inGrace = d.request(id)
        d.app.answerAskWithBiometric(signedBy(key, d.challenge()))
        assertEquals(listOf<String?>(SAMPLE), inGrace)
        assertEquals(listOf<String?>(SAMPLE), d.request(id), "the grace is open")
        val graceHeard = d.turnOn()
        assertTrue(d.asking().turnsOnFingerprint, "shown inside the grace")
        assertTrue(graceHeard.isEmpty())
        d.app.cancelAsk()

        d.app.setAskAgain(false)
        d.yes()
        d.clocks.advance(EngineAsk.GRACE_MS)
        assertEquals(listOf<String?>(SAMPLE), d.request(id), "the setting is off: a show passes")
        val offHeard = d.turnOn()
        assertTrue(d.asking().turnsOnFingerprint, "shown with the setting off")
        assertTrue(offHeard.isEmpty())
    }

    @Test fun nullAtOnceForAnotherAccount_aLockedVault_andOffAndroid() = runBlocking<Unit> {
        val d = phone()
        val acc = d.accountId()
        assertEquals(listOf<AskKeyTurnOn?>(null), d.turnOn(OTHER_ID), "another account")
        d.noAsk()
        d.app.lock()
        assertEquals(listOf<AskKeyTurnOn?>(null), d.turnOn(acc), "the vault is locked")
        d.unlock()
        d.noAsk("nothing was left waiting")
        val computer = Device(AppPlatform.LINUX).also { it.signUp() }
        assertEquals(listOf<AskKeyTurnOn?>(null), computer.turnOn(computer.accountId()), "not Android")
        computer.noAsk()
    }

    @Test fun aWrongAnswerIsCountedAndKeepsItOnShow_theRightOneHandsOnePass_heardOnce() = runBlocking<Unit> {
        val d = phone()
        val heard = d.turnOn()
        d.wrong()
        assertEquals(1, d.asking().wrongTries, "the wrong answer is counted")
        assertTrue(d.asking().turnsOnFingerprint, "and the ask stays")
        assertTrue(heard.isEmpty(), "no pass on a wrong answer")
        d.yes()
        assertNotNull(heard.single(), "the yes hands one pass")
        d.noAsk()
        d.app.cancelAsk()
        d.app.lock()
        assertEquals(1, heard.size, "heard once")
    }

    @Test fun theFifthWrongAnswerLocksAndHandsNothing() = runBlocking<Unit> {
        val d = phone()
        val heard = d.turnOn()
        repeat(EngineAsk.LOCK_AFTER) { d.wrong() }
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase)
        assertEquals(listOf<AskKeyTurnOn?>(null), heard)
    }

    @Test fun aLockASignOutOrALaterAskEndItWithNothing() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val locked = d.turnOn()
        d.app.lock()
        assertEquals(listOf<AskKeyTurnOn?>(null), locked, "a lock")
        d.unlock()
        val replaced = d.turnOn()
        d.request(id)
        assertEquals(listOf<AskKeyTurnOn?>(null), replaced, "a later ask takes its place")
        assertFalse(d.asking().turnsOnFingerprint)
        d.app.cancelAsk()
        val first = d.turnOn()
        val second = d.turnOn()
        assertEquals(listOf<AskKeyTurnOn?>(null), first, "a second turn-on ask takes the first one's place")
        assertTrue(second.isEmpty())
        d.signOut()
        assertEquals(listOf<AskKeyTurnOn?>(null), second, "a sign-out")
    }

    @Test fun itsYesOpensNoGrace() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        d.pass()
        val shown = d.request(id)
        assertTrue(shown.isEmpty(), "a show right after its yes still asks")
        assertFalse(d.asking().turnsOnFingerprint)
    }

    @Test fun aPassKeepsTheKeyOnce_andTheKeptKeyAnswersTheNextAsk() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val acc = d.accountId()
        assertFalse(d.keys.askPublicKeyKept(acc), "nothing kept yet")
        val pass = d.pass()
        val key = P256.generate()
        val other = P256.generate()
        assertTrue(d.keys.keepTurnedOnKey(pass, spkiOf(key)), "kept under the pass")
        assertTrue(d.keys.askPublicKeyKept(acc))
        assertFalse(d.keys.askPublicKeyKept(OTHER_ID), "not for another account")
        assertFalse(d.keys.keepTurnedOnKey(pass, spkiOf(other)), "a pass keeps once")
        val shown = d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.asking().method)
        d.app.answerAskWithBiometric(signedBy(other, d.challenge()))
        assertTrue(shown.isEmpty(), "the second key was not kept")
        d.app.answerAskWithBiometric(signedBy(key, d.challenge()))
        assertEquals(listOf<String?>(SAMPLE), shown, "the kept key answers")
        d.keys.askKeyGoneForGood()
        assertFalse(d.keys.askPublicKeyKept(acc), "gone for good")
    }

    @Test fun aMalformedKeyKeepsNothingAndSpendsThePass() = runBlocking<Unit> {
        val d = phone()
        val acc = d.accountId()
        val pass = d.pass()
        assertFalse(d.keys.keepTurnedOnKey(pass, spkiOf(P256.generate()) + byteArrayOf(0)), "a trailing byte")
        assertFalse(d.keys.askPublicKeyKept(acc))
        assertFalse(d.keys.keepTurnedOnKey(pass, spkiOf(P256.generate())), "the pass was spent")
        assertFalse(d.keys.askPublicKeyKept(acc))
    }

    @Test fun aPassFromAnEndedSessionKeepsNothing() = runBlocking<Unit> {
        val d = phone()
        val acc = d.accountId()
        val beforeLock = d.pass()
        d.app.lock()
        d.unlock()
        assertFalse(d.keys.keepTurnedOnKey(beforeLock, spkiOf(P256.generate())), "a lock came between")
        assertFalse(d.keys.askPublicKeyKept(acc))
        val whileLocked = d.pass()
        d.app.lock()
        assertFalse(d.keys.keepTurnedOnKey(whileLocked, spkiOf(P256.generate())), "the vault is locked")
        d.unlock()
        assertFalse(d.keys.askPublicKeyKept(acc))
    }

    @Test fun aPassFromAnotherAccountKeepsNothing() = runBlocking<Unit> {
        val d = phone()
        val first = d.accountId()
        val pass = d.pass()
        d.signOut()
        d.signUpOther()
        val now = d.accountId()
        assertNotEquals(first, now, "another account is signed in")
        assertFalse(d.keys.keepTurnedOnKey(pass, spkiOf(P256.generate())), "the pass was for the first account")
        assertFalse(d.keys.askPublicKeyKept(now))
        assertFalse(d.keys.askPublicKeyKept(first))
    }

    @Test fun aPassLapsesTwoMinutesAfterItsYes() = runBlocking<Unit> {
        val d = phone()
        val acc = d.accountId()
        val late = d.pass()
        d.clocks.advance(EngineAsk.TURN_ON_PASS_MS)
        assertFalse(d.keys.keepTurnedOnKey(late, spkiOf(P256.generate())), "used two minutes after its yes")
        assertFalse(d.keys.askPublicKeyKept(acc))
        val inTime = d.pass()
        d.clocks.advance(EngineAsk.TURN_ON_PASS_MS - 1)
        assertTrue(d.keys.keepTurnedOnKey(inTime, spkiOf(P256.generate())), "used just inside the two minutes")
        assertTrue(d.keys.askPublicKeyKept(acc))
    }

    @Test fun aKeyGoneForGoodStaysGoneWhenTheStoreCannotForgetIt_untilANewKeyIsKept() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val acc = d.accountId()
        val key = P256.generate()
        d.keep(key)
        val shown = d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.asking().method)
        val earlier = d.challenge()

        d.secureWrites.failing = true
        d.keys.askKeyGoneForGood()
        assertTrue(d.secure.keys().any { it.startsWith(PUBLIC_KEY_PREFIX) }, "the store still holds the key it could not forget")
        assertFalse(d.keys.askPublicKeyKept(acc), "gone, though the store still holds it")
        assertEquals(AskMethod.PASSWORD, d.asking().method, "the ask on show is by master password now")
        assertNull(d.app.askChallenge(), "no challenge for it")
        d.app.answerAskWithBiometric(signedBy(key, earlier))
        assertTrue(shown.isEmpty(), "a signed answer to the earlier challenge opens nothing")
        d.app.cancelAsk()
        assertEquals(listOf<String?>(null), shown)

        val next = d.request(id)
        assertEquals(AskMethod.PASSWORD, d.asking().method, "the next ask is by master password")
        assertNull(d.app.askChallenge(), "and hands out no challenge")
        d.app.answerAskWithBiometric(signedBy(key, AskChallenge(ByteArray(32) { 3 })))
        assertTrue(next.isEmpty(), "a signed answer opens nothing")
        assertFalse(d.keys.keepAskPublicKey(spkiOf(P256.generate())), "a key the store cannot take is not kept")
        assertFalse(d.keys.askPublicKeyKept(acc), "and it stays gone")
        d.app.cancelAsk()

        d.secureWrites.failing = false
        val fresh = P256.generate()
        d.keep(fresh)
        assertTrue(d.keys.askPublicKeyKept(acc), "a new key is kept")
        val after = d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.asking().method, "the ask is by fingerprint again")
        d.app.answerAskWithBiometric(signedBy(fresh, d.challenge()))
        assertEquals(listOf<String?>(SAMPLE), after, "the new key answers")
    }

    private companion object {
        const val PUBLIC_KEY_PREFIX = "askAgain.publicKey."
        const val SAMPLE = "pw-turn1"
        const val WRONG = "not it"
        const val OTHER_EMAIL = "bob@example.com"
        const val OTHER_ID = "0123456789abcdef0123456789abcdef"
    }
}
