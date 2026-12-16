package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskMethod
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.InMemorySaveQueue
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.app.content.ContentStores
import io.silencelen.andvari.core.client.MemoryDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.passkey.PasskeyAuthenticator
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.TestClocks
import io.silencelen.andvari.core.client.session.TestKeyWrap
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import io.silencelen.andvari.core.crypto.P256Curve
import io.silencelen.andvari.core.crypto.P256PrivateKey
import io.silencelen.andvari.core.crypto.P256PublicKey
import io.silencelen.andvari.core.crypto.P256Spki
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The ask key's engine side: the public key the phone hands in is read strictly and kept per account; the fingerprint ask
 * comes only on Android with quick unlock on, a key kept and no master-password-only; its challenge comes fresh from the
 * crypto provider and answers once; the yes is a signature by the kept key over it, and nothing else opens or counts.
 */
class EngineAskKeyTest {
    /** One device with the real engine over the fake server; started again over the same stores by [restart]. */
    private class Device(val platform: AppPlatform = AppPlatform.ANDROID) {
        val crypto = createCryptoProvider()
        val instance = FakeInstance(crypto)
        val server = RestoredStopRig.Server(instance)
        val files = RestoredStopRig.Files()
        val state = MemoryDeviceState()
        val secure = MemoryDeviceState()
        val records = RestoredStopRig.Records()
        val queue = InMemorySaveQueue()
        val clocks = TestClocks(wall = instance.now)
        val keyWrap = TestKeyWrap()
        var app: EngineAppApi = started()

        private fun started(): EngineAppApi = AppEngine(
            platform, "Device", BearerTransport(mapOf(instance.origin to server)), state, secure, crypto,
            { instance.now }, baked = null, storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
            cacheFiles = files, keepsAtRest = { true }, contentStores = ContentStores(crypto, records, queue), keyWrap = keyWrap, clocks = clocks,
        ).let { if (platform == AppPlatform.ANDROID) EngineAppApi(it) else EngineDesktopAppApi(it) }.also { it.start() }

        private val env: RestoredStopRig.Env
            get() = RestoredStopRig.Env(instance, server, files, state, secure, records, queue, RestoredStopRig.Consent(), app)

        val keys: AskKeyApi get() = app

        suspend fun signUp() = with(RestoredStopRig) { env.signUp() }

        suspend fun signInAgain() {
            assertEquals(SignInAnswer.DONE, with(RestoredStopRig) { env.signInAgain() })
            assertEquals(AppPhase.UNLOCKED, app.snapshot.phase)
            assertEquals(ActionResult.Ok, assertNotNull(app.content).syncQuietly())
        }

        suspend fun unlock() = assertEquals(VaultUnlockResult.DONE, app.unlock(assertNotNull(app.snapshot.locked), RestoredStopRig.STRONG))

        /** The same device started again over its stores and files (a restart), then opened by master password. */
        suspend fun restart() {
            app = started()
            assertEquals(AppPhase.LOCKED, app.snapshot.phase, "the restart starts locked")
            unlock()
        }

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

        fun keep(key: P256PrivateKey) = assertTrue(keys.keepAskPublicKey(P256Spki.write(key.publicKey)), "the key is kept")

        suspend fun bank(): String {
            val c = assertNotNull(app.content)
            assertEquals(ActionResult.Ok, c.saveLogin(null, LoginInput("Bank", "me", PASSWORD, listOf("https://bank.test"), "", "", false), null))
            assertEquals(ActionResult.Ok, c.syncQuietly())
            return bankId()
        }

        fun bankId(): String = assertNotNull(app.content).state.items.single { it.name == "Bank" }.itemId

        fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

        fun method(): AskMethod = asking().method

        fun noAsk(why: String = "no ask is on show") = assertNull(app.snapshot.ask, why)

        fun challenge(): AskChallenge = assertNotNull(app.askChallenge(), "a fingerprint ask hands out a challenge")

        fun yes() = app.answerAskWithPassword(RestoredStopRig.STRONG.toCharArray())

        fun wrong() = app.answerAskWithPassword(WRONG.toCharArray())

        /** What the call back of one show of [itemId]'s password handed over, in order. */
        fun request(itemId: String): List<String?> =
            ArrayList<String?>().also { got -> app.requestSecret(itemId, SecretField.PASSWORD, SecretUse.SHOW) { got += it } }
    }

    /** A biometric answer as the phone's prompt hands it in: [use] stands for the authenticated key's use. */
    private class Answer(override val challenge: AskChallenge, private val use: (ByteArray) -> ByteArray) : BiometricAnswer {
        var uses = 0

        override fun useKey(input: ByteArray): ByteArray {
            uses++
            return use(input)
        }
    }

    private fun signedBy(key: P256PrivateKey, challenge: AskChallenge) = Answer(challenge) { key.sign(it) }

    /** An Android phone, signed up with its vault open and quick unlock on; no ask key kept. */
    private suspend fun phone(): Device = Device().also {
        it.signUp()
        it.quickOn()
    }

    @Test fun theSpkiReaderTakesOnlyTheStrictShapeOfAnUncompressedPointOnTheCurve() {
        assertTrue(P256Curve.onCurve(GX, GY), "the generator is on the curve")
        val made = P256.generate().publicKey
        assertTrue(P256Curve.onCurve(made.x, made.y), "a key the platform made is on the curve")
        val spki = P256Spki.write(made)
        assertEquals(91, spki.size)
        assertContentEquals(PasskeyAuthenticator.spki(made), spki, "the passkey writer writes the same shape")
        assertEquals(made, P256Spki.read(spki), "the reader is the writer's inverse")
        assertEquals(G, P256Spki.read(P256Spki.write(G)))
        for ((what, bytes) in refusedShapes()) assertNull(P256Spki.read(bytes), "refused: $what")
    }

    @Test fun aKeptKeyStaysOverALockAndARestart_aNewOneReplacesIt_aRefusedOneKeepsNothing_andSignOutTakesIt() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        for ((what, bytes) in refusedShapes()) assertFalse(d.keys.keepAskPublicKey(bytes), "not kept: $what")
        d.request(id)
        assertEquals(AskMethod.PASSWORD, d.method(), "no key kept: the ask is by master password")
        assertNull(d.app.askChallenge(), "and hands out no challenge")
        d.app.cancelAsk()
        val first = P256.generate()
        d.keep(first)
        d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.method(), "a key kept: by fingerprint")
        d.app.cancelAsk()
        d.app.lock()
        d.unlock()
        d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.method(), "kept over a lock")
        d.app.cancelAsk()
        d.restart()
        d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.method(), "kept over a restart")
        d.app.cancelAsk()
        assertFalse(d.keys.keepAskPublicKey(refusedShapes().getValue("a trailing byte")))
        val second = P256.generate()
        d.keep(second)
        val shown = d.request(id)
        d.app.answerAskWithBiometric(signedBy(first, d.challenge()))
        assertTrue(shown.isEmpty(), "the replaced key's signature is no yes")
        d.app.answerAskWithBiometric(signedBy(second, d.challenge()))
        assertEquals(listOf<String?>(PASSWORD), shown, "the new key's signature is the yes")
        d.signOut()
        d.signInAgain()
        d.quickOn()
        d.request(d.bankId())
        assertEquals(AskMethod.PASSWORD, d.method(), "the sign-out took the key")
        assertNull(d.app.askChallenge())
    }

    @Test fun aChallengeOnlyWhileTheAskIsByFingerprint_newAtEveryCall_theEarlierVoid_andGoodForOneAnswer() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val key = P256.generate()
        d.keep(key)
        assertNull(d.app.askChallenge(), "no challenge with no ask on show")
        val shown = d.request(id)
        val c1 = d.challenge()
        val c2 = d.challenge()
        assertEquals(32, c1.bytes().size)
        assertFalse(c1.bytes().contentEquals(c2.bytes()), "each call makes a new challenge")
        c2.bytes().fill(0)
        assertFalse(c2.bytes().all { it == 0.toByte() }, "the bytes are handed out as copies")
        val earlier = signedBy(key, c1)
        d.app.answerAskWithBiometric(earlier)
        assertTrue(shown.isEmpty(), "an answer to the earlier challenge is no yes")
        assertEquals(0, earlier.uses, "and the key is not used for it")
        d.wrong()
        val c3 = d.challenge()
        d.app.answerAskWithBiometric(Answer(c3) { ByteArray(0) })
        val again = signedBy(key, c3)
        d.app.answerAskWithBiometric(again)
        assertTrue(shown.isEmpty(), "a second answer to the same challenge is no yes")
        assertEquals(0, again.uses)
        assertEquals(1, d.asking().wrongTries, "no answer by fingerprint is counted")
        val c4 = d.challenge()
        d.app.answerAskWithBiometric(signedBy(key, c4))
        assertEquals(listOf<String?>(PASSWORD), shown)
        d.noAsk()
        d.app.setAskAgain(true)
        val next = d.request(id)
        d.app.answerAskWithBiometric(signedBy(key, c4))
        assertTrue(next.isEmpty(), "the challenge of a yes answers no later ask")
        d.yes()
        assertEquals(listOf<String?>(PASSWORD), next, "the master password answers")
    }

    @Test fun byFingerprintOnlyOnAndroidWithQuickUnlockOnAndAKeyKept() = runBlocking<Unit> {
        val key = P256.generate()
        val computer = Device(AppPlatform.LINUX).also { it.signUp() }
        computer.keys.keepAskPublicKey(P256Spki.write(key.publicKey))
        computer.request(computer.bank())
        assertEquals(AskMethod.PASSWORD, computer.method(), "the computer asks by master password, a key kept or not")
        assertNull(computer.app.askChallenge())
        val d = Device().also { it.signUp() }
        val id = d.bank()
        d.keep(key)
        d.request(id)
        assertEquals(AskMethod.PASSWORD, d.method(), "quick unlock off: by master password")
        assertNull(d.app.askChallenge())
        d.app.cancelAsk()
        d.quickOn()
        val shown = d.request(id)
        assertEquals(AskMethod.BIOMETRIC, d.method(), "quick unlock on and a key kept: by fingerprint")
        d.app.answerAskWithBiometric(signedBy(key, d.challenge()))
        assertEquals(listOf<String?>(PASSWORD), shown)
    }

    @Test fun afterTheAskLockTheAskIsByMasterPasswordUntilAMasterPasswordUnlock() = runBlocking<Unit> {
        val d = phone()
        val key = P256.generate()
        d.keep(key)
        d.request(d.bank())
        assertEquals(AskMethod.BIOMETRIC, d.method())
        repeat(LOCK_AFTER) { d.wrong() }
        assertEquals(AppPhase.LOCKED, d.app.snapshot.phase, "the fifth wrong answer locks the vault")
        d.signOut()
        d.signInAgain()
        d.quickOn()
        d.keep(key)
        d.request(d.bankId())
        assertEquals(AskMethod.PASSWORD, d.method(), "master-password-only, kept by a sign-in: by master password")
        assertNull(d.app.askChallenge())
        d.app.cancelAsk()
        d.app.lock()
        d.unlock()
        d.request(d.bankId())
        assertEquals(AskMethod.BIOMETRIC, d.method(), "a master-password unlock ends it")
    }

    @Test fun aSignatureByTheKeptKeyOverTheChallengeIsTheYes_nothingElseOpensOrCounts() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val key = P256.generate()
        d.keep(key)
        val shown = d.request(id)
        d.wrong()
        d.app.answerAskWithBiometric(signedBy(P256.generate(), d.challenge()))
        val madeUp = signedBy(key, AskChallenge(ByteArray(32) { 7 }))
        d.app.answerAskWithBiometric(madeUp)
        assertEquals(0, madeUp.uses, "the key is not used for a challenge the engine did not hand out")
        d.app.answerAskWithBiometric(Answer(d.challenge()) { throw IllegalStateException("the key was not confirmed") })
        d.app.answerAskWithBiometric(Answer(d.challenge()) { ByteArray(72) { 1 } })
        assertTrue(shown.isEmpty(), "another key, another challenge, a key that throws, no signature: no yes")
        assertEquals(1, d.asking().wrongTries, "and nothing counted")
        assertEquals(AskMethod.BIOMETRIC, d.method(), "the ask stays")
        val good = signedBy(key, d.challenge())
        d.app.answerAskWithBiometric(good)
        assertEquals(1, good.uses)
        assertEquals(listOf<String?>(PASSWORD), shown, "the kept key's signature over the challenge is the yes")
        d.noAsk()
        assertEquals(listOf<String?>(PASSWORD), d.request(id), "the yes opened the grace")
    }

    @Test fun aKeyGoneForGoodTurnsTheAskOnShowToTheMasterPassword_voidsItsChallenge_andEveryLaterAsk() = runBlocking<Unit> {
        val d = phone()
        val id = d.bank()
        val key = P256.generate()
        d.keep(key)
        val shown = d.request(id)
        val c = d.challenge()
        d.keys.askKeyGoneForGood()
        assertEquals(AskMethod.PASSWORD, d.method(), "the ask on show turns to the master password at once")
        assertNull(d.app.askChallenge())
        d.app.answerAskWithBiometric(signedBy(key, c))
        assertTrue(shown.isEmpty(), "its challenge is void")
        d.yes()
        assertEquals(listOf<String?>(PASSWORD), shown)
        d.app.setAskAgain(true)
        d.request(id)
        assertEquals(AskMethod.PASSWORD, d.method(), "a later ask is by master password")
        assertNull(d.app.askChallenge())
        d.app.cancelAsk()
        d.keep(key)
        val more = d.request(id)
        val c2 = d.challenge()
        d.app.useMasterPasswordForAsk()
        assertEquals(AskMethod.PASSWORD, d.method(), "use master password: the ask stays, by master password")
        assertNull(d.app.askChallenge())
        d.app.answerAskWithBiometric(signedBy(key, c2))
        assertTrue(more.isEmpty())
        d.yes()
        assertEquals(listOf<String?>(PASSWORD), more)
    }

    private companion object {
        const val PASSWORD = "pw-ask-key-R7n3Vb6Q"
        const val WRONG = "not the master password"
        const val LOCK_AFTER = 5

        fun hex(text: String): ByteArray = assertNotNull(Bytes.fromHexLower(text))

        /** P-256's generator point and prime. */
        val GX = hex("6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296")
        val GY = hex("4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5")
        val G = P256PublicKey(GX, GY)
        val P = hex("ffffffff00000001000000000000000000000000ffffffffffffffffffffffff")

        /** Every shape the reader refuses, by name, made from the generator's own SPKI. */
        fun refusedShapes(): Map<String, ByteArray> {
            val spki = P256Spki.write(G)
            return linkedMapOf(
                "nothing" to ByteArray(0),
                "a byte short" to spki.copyOf(spki.size - 1),
                "a trailing byte" to spki + byteArrayOf(0),
                "another curve" to spki.copyOf().also { it[22] = 0x01 },
                "a compressed point" to hex("3039301306072a8648ce3d020106082a8648ce3d030107032200") + byteArrayOf((2 + (GY[31].toInt() and 1)).toByte()) + GX,
                "a hybrid point" to spki.copyOf().also { it[26] = (6 + (GY[31].toInt() and 1)).toByte() },
                "a point off the curve" to spki.copyOf().also { it[90] = (it[90].toInt() xor 1).toByte() },
                "a coordinate not below the prime" to spki.copyOfRange(0, 27) + P + GY,
            )
        }
    }
}
