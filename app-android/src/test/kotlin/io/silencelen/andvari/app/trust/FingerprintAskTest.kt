package io.silencelen.andvari.app.trust

import android.security.keystore.KeyPermanentlyInvalidatedException
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskKeyTurnOn
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.OneTimeCodeAnswer
import io.silencelen.andvari.core.app.SecretField
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The fingerprint ask on Android, over a stand-in signer (a software EC P-256 key in place of the Keystore's) and a
 * stand-in prompt: turning it on keeps the new key's public key; an ask by fingerprint signs the engine's challenge
 * behind the prompt and hands the engine an answer it verifies itself; a key that is gone for good is reported and the
 * ask moves to the master password; any other trouble moves just that ask to the master password.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class FingerprintAskTest {
    private val account = "0123456789abcdef0123456789abcdef"

    /** A signer over software keys, one per alias, failing as told. */
    private class StandInSigner : AskSigner {
        val keys = HashMap<String, KeyPair>()
        val deleted = ArrayList<String>()
        var readied = 0
        var failReady: Exception? = null

        override fun makeKey(alias: String): ByteArray {
            made++
            failMake?.let { throw it }
            val pair = KeyPairGenerator.getInstance("EC").run {
                initialize(ECGenParameterSpec("secp256r1"))
                generateKeyPair()
            }
            keys[alias] = pair
            return pair.public.encoded
        }

        override fun readySignature(alias: String): Signature {
            readied++
            failReady?.let { throw it }
            val pair = keys[alias] ?: throw AskKeyMissingException(alias)
            return Signature.getInstance(AskKey.SIGNATURE_ALGORITHM).apply { initSign(pair.private) }
        }

        var made = 0
        var failMake: Exception? = null
        var failDelete: Exception? = null

        override fun deleteKey(alias: String) {
            deleted += alias
            failDelete?.let { throw it }
            keys.remove(alias)
        }

        override fun hasKey(alias: String): Boolean = alias in keys
    }

    /** The ask and its key as the engine offers them, recording every call. */
    private class Gate(var challenge: AskChallenge?, val keeps: Boolean = true) : AskAgainApi, AskKeyApi {
        val calls = ArrayList<String>()
        val answers = ArrayList<BiometricAnswer>()
        var kept: ByteArray? = null

        override fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit) { calls += "requestSecret" }
        override fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit) { calls += "requestOneTimeCode" }
        override fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit) { calls += "requestHistoryPassword" }
        override fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit) { calls += "requestPendingSavePassword" }
        override fun answerAskWithPassword(password: CharArray) { calls += "answerAskWithPassword" }
        override fun askChallenge(): AskChallenge? = challenge.also { calls += "askChallenge" }
        override fun answerAskWithBiometric(result: BiometricAnswer) {
            calls += "answerAskWithBiometric"
            answers += result
        }
        override fun useMasterPasswordForAsk() { calls += "useMasterPasswordForAsk" }
        override fun cancelAsk() { calls += "cancelAsk" }
        override fun setAskAgain(on: Boolean) { calls += "setAskAgain" }
        override fun keepAskPublicKey(spki: ByteArray): Boolean {
            calls += "keepAskPublicKey"
            if (keeps) kept = spki
            return keeps
        }
        override fun askKeyGoneForGood() {
            calls += "askKeyGoneForGood"
            kept = null
        }

        /** What the turn-on ask answers; with [holdAnswer] it answers nothing until [held] is called. */
        var pass: AskKeyTurnOn? = null
        var holdAnswer = false
        var held: ((AskKeyTurnOn?) -> Unit)? = null
        var keptThrows = false

        override fun askToTurnOn(accountId: String, onAnswer: (AskKeyTurnOn?) -> Unit) {
            calls += "askToTurnOn"
            if (holdAnswer) held = onAnswer else onAnswer(pass)
        }

        override fun keepTurnedOnKey(given: AskKeyTurnOn, spki: ByteArray): Boolean {
            calls += "keepTurnedOnKey"
            if (keeps) kept = spki
            return keeps
        }

        override fun askPublicKeyKept(accountId: String): Boolean {
            if (keptThrows) throw IllegalStateException("the store could not be read")
            return kept != null
        }
    }

    /** A pass as the engine hands it (its constructor is core's own, reached here by reflection). */
    private fun passOf(): AskKeyTurnOn {
        val c = AskKeyTurnOn::class.java.declaredConstructors.first { !it.isSynthetic }.apply { isAccessible = true }
        val args = c.parameterTypes.map {
            when (it) {
                String::class.java -> "account"
                java.lang.Long.TYPE -> 0L
                else -> Any()
            }
        }
        return c.newInstance(*args.toTypedArray()) as AskKeyTurnOn
    }

    @Test fun withNoPassNoKeyIsMade() = runBlocking<Unit> {
        val signer = StandInSigner()
        val gate = Gate(null)
        assertFalse(FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show).askThenTurnOn(gate, account))
        assertEquals(0, signer.made, "no key is made")
        assertEquals(listOf("askToTurnOn"), gate.calls, "nothing is kept")
    }

    @Test fun withAPassTheKeyIsKept_andKeptSaysSo() = runBlocking<Unit> {
        val signer = StandInSigner()
        val gate = Gate(null).also { it.pass = passOf() }
        val ask = FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show)
        assertFalse(ask.kept(gate, account), "nothing kept before")
        assertTrue(ask.askThenTurnOn(gate, account), "turned on")
        val made = assertNotNull(signer.keys[AskKey.alias(account)])
        assertContentEquals(made.public.encoded, gate.kept, "the engine keeps the new key's public key under the pass")
        assertEquals(listOf("askToTurnOn", "keepTurnedOnKey"), gate.calls)
        assertTrue(ask.kept(gate, account), "both halves are there")
    }

    @Test fun keptIsFalseWithEitherHalfMissing() = runBlocking<Unit> {
        val signer = StandInSigner()
        val gate = Gate(null).also { it.pass = passOf() }
        val ask = FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show)
        assertTrue(ask.askThenTurnOn(gate, account))
        val pair = assertNotNull(signer.keys.remove(AskKey.alias(account)))
        assertFalse(ask.kept(gate, account), "no Keystore key")
        signer.keys[AskKey.alias(account)] = pair
        val spki = gate.kept
        gate.kept = null
        assertFalse(ask.kept(gate, account), "no public key kept by the engine")
        gate.kept = spki
        gate.keptThrows = true
        assertFalse(ask.kept(gate, account), "a read that throws")
    }

    @Test fun aRefusedKeepLeavesNeitherHalf() = runBlocking<Unit> {
        val signer = StandInSigner()
        val gate = Gate(null, keeps = false).also { it.pass = passOf() }
        assertFalse(FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show).askThenTurnOn(gate, account))
        assertNull(signer.keys[AskKey.alias(account)], "no Keystore key stays")
        assertTrue("askKeyGoneForGood" in gate.calls, "the engine forgets any public key")
    }

    @Test fun aKeyThatCannotBeMadeLeavesNeitherHalf() = runBlocking<Unit> {
        val signer = StandInSigner().also { it.failMake = IllegalStateException("the Keystore refused") }
        val gate = Gate(null).also { it.pass = passOf() }
        assertFalse(FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show).askThenTurnOn(gate, account))
        assertEquals(listOf(AskKey.alias(account)), signer.deleted, "the key is deleted")
        assertEquals(listOf("askToTurnOn", "askKeyGoneForGood"), gate.calls, "nothing kept, and the engine forgets any public key")
    }

    @Test fun anAskCancelledBeforeItsAnswerMakesNothing() = runBlocking<Unit> {
        val signer = StandInSigner()
        val gate = Gate(null).also { it.holdAnswer = true }
        val ask = FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show)
        val job = launch(start = CoroutineStart.UNDISPATCHED) { ask.askThenTurnOn(gate, account) }
        job.cancelAndJoin()
        assertNotNull(gate.held, "the ask was put").invoke(passOf())
        assertEquals(0, signer.made, "no key is made after the cancel")
        assertEquals(listOf("askToTurnOn"), gate.calls)
    }

    @Test fun turnOnThatFailsLeavesNeitherHalf() {
        val refused = StandInSigner()
        val gate = Gate(null, keeps = false)
        assertFalse(FingerprintAsk(refused, Prompt { AskPromptOutcome.Failed }.show).turnOn(gate, account))
        assertNull(refused.keys[AskKey.alias(account)])
        assertEquals(listOf("keepAskPublicKey", "askKeyGoneForGood"), gate.calls)
        val throwing = StandInSigner().also { it.failMake = IllegalStateException("the Keystore refused") }
        val other = Gate(null)
        assertFalse(FingerprintAsk(throwing, Prompt { AskPromptOutcome.Failed }.show).turnOn(other, account))
        assertEquals(listOf(AskKey.alias(account)), throwing.deleted)
        assertEquals(listOf("askKeyGoneForGood"), other.calls)
    }

    @Test fun turningItOffForgetsThePublicKeyEvenWhenTheDeleteThrows() {
        val signer = StandInSigner()
        val gate = Gate(null)
        val ask = FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show)
        assertTrue(ask.turnOn(gate, account))
        signer.failDelete = IllegalStateException("the Keystore refused")
        ask.turnOff(gate, account)
        assertEquals(listOf("keepAskPublicKey", "askKeyGoneForGood"), gate.calls, "the engine forgets the key first")
        assertNull(gate.kept)
    }

    /** A challenge as the engine hands it out (its constructor is core's own, reached here by reflection). */
    private fun challengeOf(bytes: ByteArray): AskChallenge =
        AskChallenge::class.java.getDeclaredConstructor(ByteArray::class.java).apply { isAccessible = true }.newInstance(bytes)

    private class Prompt(val outcome: (Signature) -> AskPromptOutcome) {
        val shown = ArrayList<AskPromptWords>()
        val show: suspend (Signature, AskPromptWords) -> AskPromptOutcome = { s, w ->
            shown += w
            outcome(s)
        }
    }

    private fun verifies(spki: ByteArray, message: ByteArray, der: ByteArray): Boolean {
        val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(spki))
        return Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(message)
            verify(der)
        }
    }

    @Test fun turningItOnMakesAKeyAndTheEngineKeepsItsPublicKey() {
        val signer = StandInSigner()
        val gate = Gate(null)
        assertTrue(FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show).turnOn(gate, account), "turned on")
        val made = assertNotNull(signer.keys[AskKey.alias(account)], "the key is made under the account's alias")
        assertContentEquals(made.public.encoded, gate.kept, "the engine keeps the new key's public key")
        assertTrue(signer.deleted.isEmpty())
    }

    @Test fun aKeyTheEngineDidNotKeepIsDeletedAgain() {
        val signer = StandInSigner()
        val gate = Gate(null, keeps = false)
        assertFalse(FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show).turnOn(gate, account), "not turned on")
        assertEquals(listOf(AskKey.alias(account)), signer.deleted, "the key the engine refused does not stay")
        assertNull(signer.keys[AskKey.alias(account)])
    }

    @Test fun turningItOffDeletesTheKeyAndTheEngineForgetsIt() {
        val signer = StandInSigner()
        val gate = Gate(null)
        val ask = FingerprintAsk(signer, Prompt { AskPromptOutcome.Failed }.show)
        assertTrue(ask.turnOn(gate, account))
        ask.turnOff(gate, account)
        assertNull(signer.keys[AskKey.alias(account)], "the key is deleted")
        assertEquals(listOf("keepAskPublicKey", "askKeyGoneForGood"), gate.calls, "the engine forgets the key, nothing else")
    }

    @Test fun withNoChallengeTheAskIsByPassword_noPromptAndNoKeyUse() = runBlocking<Unit> {
        val signer = StandInSigner()
        signer.makeKey(AskKey.alias(account))
        val prompt = Prompt { AskPromptOutcome.Failed }
        val gate = Gate(null)
        assertEquals(FingerprintAskResult.BY_PASSWORD, FingerprintAsk(signer, prompt.show).answer(gate, SecretUse.SHOW, account))
        assertTrue(prompt.shown.isEmpty(), "no prompt")
        assertEquals(0, signer.readied, "the key is not readied")
        assertEquals(listOf("askChallenge"), gate.calls, "nothing is answered")
    }

    @Test fun theSignedChallengeGoesToTheEngine_whichCallsTheKeyItself() = runBlocking<Unit> {
        val signer = StandInSigner()
        val spki = signer.makeKey(AskKey.alias(account))
        val bytes = ByteArray(32) { it.toByte() }
        val challenge = challengeOf(bytes)
        val gate = Gate(challenge)
        var handed: Signature? = null
        val prompt = Prompt { s -> handed = s; AskPromptOutcome.Signed(s) }
        assertEquals(FingerprintAskResult.ANSWERED, FingerprintAsk(signer, prompt.show).answer(gate, SecretUse.SHOW, account))
        val answer = gate.answers.single()
        assertSame(challenge, answer.challenge, "the answer names the engine's challenge")
        assertEquals(listOf("askChallenge", "answerAskWithBiometric"), gate.calls, "nothing else is told to the engine")
        val der = answer.useKey(bytes)
        assertTrue(verifies(spki, bytes, der), "the key's use is a signature over what the engine hands it, by the kept key")
        assertNotNull(handed, "the prompt was shown over the key's Signature")
        val words = prompt.shown.single()
        assertEquals(UiText.ph(Placeholder.ASK_TITLE_SHOW).shown(), words.title, "the ask's own title")
        assertEquals(UiText.ph(Placeholder.ASK_LINE).shown(), words.subtitle, "the ask's own line")
        assertEquals(AndroidKeyWrap.NEGATIVE, words.negative, "the way to the master password")
    }

    @Test fun eachUseHasItsOwnTitle_theLineOfItsDialogAndTheSameWayToTheMasterPassword() {
        val titles = mapOf(
            SecretUse.SHOW to Placeholder.ASK_TITLE_SHOW,
            SecretUse.CLIPBOARD_COPY to Placeholder.ASK_TITLE_COPY,
            SecretUse.FILL to Placeholder.ASK_TITLE_FILL,
            SecretUse.SETTING_OFF to Placeholder.ASK_TITLE_SETTING_OFF,
        )
        assertEquals(SecretUse.entries.toSet(), titles.keys, "every use is named")
        for ((use, key) in titles) {
            val words = askPromptWords(use)
            assertEquals(UiText.ph(key).shown(), words.title, "$use")
            assertEquals(if (use == SecretUse.SETTING_OFF) null else UiText.ph(Placeholder.ASK_LINE).shown(), words.subtitle, "$use: the line its dialog has, none for turning the ask off")
            assertEquals(AndroidKeyWrap.NEGATIVE, words.negative, "$use")
        }
    }

    @Test fun aFillIsAskedByFingerprintUnderItsOwnTitle() = runBlocking<Unit> {
        val signer = StandInSigner()
        signer.makeKey(AskKey.alias(account))
        val prompt = Prompt { AskPromptOutcome.Signed(it) }
        val gate = Gate(challengeOf(ByteArray(32)))
        assertEquals(FingerprintAskResult.ANSWERED, FingerprintAsk(signer, prompt.show).answer(gate, SecretUse.FILL, account))
        assertEquals(UiText.ph(Placeholder.ASK_TITLE_FILL).shown(), prompt.shown.single().title)
        assertEquals(listOf("askChallenge", "answerAskWithBiometric"), gate.calls)
    }

    @Test fun aKeyGoneForGoodIsReported_deleted_andTheAskMovesToTheMasterPassword() = runBlocking<Unit> {
        for (fault in listOf<(String) -> Exception>({ KeyPermanentlyInvalidatedException() }, { AskKeyMissingException(it) })) {
            val signer = StandInSigner()
            val alias = AskKey.alias(account)
            signer.makeKey(alias)
            signer.failReady = fault(alias)
            val prompt = Prompt { AskPromptOutcome.Signed(it) }
            val gate = Gate(challengeOf(ByteArray(32)))
            assertEquals(FingerprintAskResult.KEY_GONE, FingerprintAsk(signer, prompt.show).answer(gate, SecretUse.CLIPBOARD_COPY, account))
            assertTrue("askKeyGoneForGood" in gate.calls, "the engine is told the key is gone")
            assertTrue("useMasterPasswordForAsk" in gate.calls, "the ask moves to the master password")
            assertFalse("answerAskWithBiometric" in gate.calls, "no biometric answer")
            assertTrue(prompt.shown.isEmpty(), "no prompt")
            assertEquals(listOf(alias), signer.deleted, "the unusable key is deleted")
        }
    }

    @Test fun anyOtherTroubleMovesThatAskToTheMasterPassword_andKeepsTheKey() = runBlocking<Unit> {
        val signer = StandInSigner()
        signer.makeKey(AskKey.alias(account))
        signer.failReady = IllegalStateException("the key could not be readied")
        val prompt = Prompt { AskPromptOutcome.Signed(it) }
        val gate = Gate(challengeOf(ByteArray(32)))
        assertEquals(FingerprintAskResult.BY_PASSWORD, FingerprintAsk(signer, prompt.show).answer(gate, SecretUse.SHOW, account))
        assertEquals(listOf("askChallenge", "useMasterPasswordForAsk"), gate.calls, "only that ask moves to the master password")
        assertTrue(signer.deleted.isEmpty(), "the key stays")
        assertTrue(prompt.shown.isEmpty())
    }

    @Test fun thePromptsOtherOutcomesNeverAnswerByFingerprint() = runBlocking<Unit> {
        val expected = mapOf(
            AskPromptOutcome.UseMasterPassword to (FingerprintAskResult.BY_PASSWORD to "useMasterPasswordForAsk"),
            AskPromptOutcome.Failed to (FingerprintAskResult.BY_PASSWORD to "useMasterPasswordForAsk"),
            AskPromptOutcome.Cancelled to (FingerprintAskResult.CANCELLED to "cancelAsk"),
        )
        for ((outcome, want) in expected) {
            val signer = StandInSigner()
            signer.makeKey(AskKey.alias(account))
            val gate = Gate(challengeOf(ByteArray(32)))
            assertEquals(want.first, FingerprintAsk(signer, Prompt { outcome }.show).answer(gate, SecretUse.SHOW, account), "$outcome")
            assertEquals(listOf("askChallenge", want.second), gate.calls, "$outcome")
            assertTrue(signer.deleted.isEmpty(), "$outcome: the key stays")
        }
    }

    @Test fun theKeyGoneLineIsSaidOnlyWhenTheKeyIsGone() {
        assertEquals(Placeholder.ASK_KEY_GONE, assertIs<UiText.Ph>(askKeyGoneLine(FingerprintAskResult.KEY_GONE)).placeholder)
        for (other in FingerprintAskResult.entries.filter { it != FingerprintAskResult.KEY_GONE }) {
            assertNull(askKeyGoneLine(other), "$other: no line")
        }
        assertNull(askKeyGoneLine(null), "before any fingerprint ask: no line")
    }

    @Test fun everyAccountHasItsOwnKey() {
        assertFalse(AskKey.alias(account) == AskKey.alias("fedcba9876543210fedcba9876543210"))
    }
}
