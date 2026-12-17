package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.pm.PackageManager
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.security.keystore.StrongBoxUnavailableException
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskChallenge
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskKeyTurnOn
import io.silencelen.andvari.core.app.BiometricAnswer
import io.silencelen.andvari.core.app.SecretUse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume

/**
 * The fingerprint ask's key: an EC P-256 signing key in the Android Keystore, one per account on this phone. Every use
 * needs a strong biometric (no screen lock, no time window), a new enrolment makes it unusable for good, and it works
 * only while the phone is unlocked. StrongBox holds it where the phone has one, else the TEE. The engine keeps its
 * public key and checks every signature with it itself.
 */
internal object AskKey {
    const val SIGNATURE_ALGORITHM = "SHA256withECDSA"
    const val KEYSTORE = "AndroidKeyStore"

    /** The Keystore alias of the account's ask key. */
    fun alias(accountId: String): String = "andvari.ask.$accountId"

    /** The key's rules, under [alias], in StrongBox or not. */
    fun spec(alias: String, strongBox: Boolean): KeyGenParameterSpec {
        val b = KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN)
            .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
            .setDigests(KeyProperties.DIGEST_SHA256)
            .setUserAuthenticationRequired(true)
            .setInvalidatedByBiometricEnrollment(true)
            .setUnlockedDeviceRequired(true)
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            b.setUserAuthenticationParameters(0, KeyProperties.AUTH_BIOMETRIC_STRONG)
        } else {
            @Suppress("DEPRECATION")
            b.setUserAuthenticationValidityDurationSeconds(-1)
        }
        if (strongBox) b.setIsStrongBoxBacked(true)
        return b.build()
    }

    /**
     * Makes the key under [alias] through [generate]: in StrongBox first when [strongBoxAvailable], and once more by the
     * same rules without it when StrongBox says it has none. Any other failure is thrown on, not tried again.
     */
    fun make(alias: String, strongBoxAvailable: Boolean, generate: (algorithm: String, spec: KeyGenParameterSpec) -> Unit) {
        if (strongBoxAvailable) {
            try {
                generate(KeyProperties.KEY_ALGORITHM_EC, spec(alias, strongBox = true))
                return
            } catch (e: StrongBoxUnavailableException) {
                // the phone has no StrongBox after all: the same key in the TEE below
            }
        }
        generate(KeyProperties.KEY_ALGORITHM_EC, spec(alias, strongBox = false))
    }
}

/** No ask key under [alias]: it was deleted, or never made on this phone. */
internal class AskKeyMissingException(alias: String) : Exception("no ask key under $alias")

/** Where the ask key lives: the Android Keystore in the app, a stand-in in tests. */
internal interface AskSigner {
    /** Makes a new key under [alias], in place of any earlier one, and answers its public key (X.509 SPKI DER). */
    fun makeKey(alias: String): ByteArray

    /**
     * The key's Signature, readied for one signature behind the prompt. Throws [KeyPermanentlyInvalidatedException]
     * when a new enrolment made the key unusable, [AskKeyMissingException] when there is no key, and anything else the
     * Keystore throws.
     */
    fun readySignature(alias: String): Signature

    /** Deletes the key under [alias]; nothing when there is none. */
    fun deleteKey(alias: String)

    /** Whether a key is kept under [alias]. */
    fun hasKey(alias: String): Boolean
}

/** The ask key in the Android Keystore. */
internal class KeystoreAskSigner(private val context: Context) : AskSigner {
    private fun store(): KeyStore = KeyStore.getInstance(AskKey.KEYSTORE).apply { load(null) }

    override fun makeKey(alias: String): ByteArray {
        val strongBox = context.packageManager.hasSystemFeature(PackageManager.FEATURE_STRONGBOX_KEYSTORE)
        AskKey.make(alias, strongBox) { algorithm, spec ->
            KeyPairGenerator.getInstance(algorithm, AskKey.KEYSTORE).run {
                initialize(spec)
                generateKeyPair()
            }
        }
        AskKeyInfoLine.logIfDevBuild({ AskKeyInfoLine.read(alias) }, AskKeyInfoLine.logcat)
        return store().getCertificate(alias)?.publicKey?.encoded ?: throw AskKeyMissingException(alias)
    }

    override fun readySignature(alias: String): Signature {
        val key = store().getKey(alias, null) as? PrivateKey ?: throw AskKeyMissingException(alias)
        return Signature.getInstance(AskKey.SIGNATURE_ALGORITHM).apply { initSign(key) }
    }

    override fun deleteKey(alias: String) {
        val s = store()
        if (s.containsAlias(alias)) s.deleteEntry(alias)
    }

    override fun hasKey(alias: String): Boolean = store().containsAlias(alias)
}

/** What the system prompt over the ask key came to. */
internal sealed interface AskPromptOutcome {
    /** A strong biometric was recognised; [signature] is the key's Signature, now allowed one use. */
    class Signed(val signature: Signature) : AskPromptOutcome

    /** "Use master password" on the prompt. */
    data object UseMasterPassword : AskPromptOutcome

    /** The person turned the prompt away. */
    data object Cancelled : AskPromptOutcome

    /** The prompt could not end in a yes (a lockout, an error of the platform): the master password asks instead. */
    data object Failed : AskPromptOutcome
}

/** The system prompt's words: its title, the line under it (null: none) and its button to the master password. */
internal class AskPromptWords(val title: String, val subtitle: String?, val negative: String)

/**
 * The prompt's words for [use]: the ask's own title for it (the export's own where [forExport], the engine's mark), the
 * line under it by the same rule as the master password dialog ([askLineFor]: none for turning the ask off, none where
 * the yes opens no 30 seconds, [opensGrace]), and the way to the master password.
 */
internal fun askPromptWords(use: SecretUse, forExport: Boolean = false, opensGrace: Boolean = true): AskPromptWords {
    val title = if (forExport) {
        Placeholder.ASK_TITLE_EXPORT
    } else {
        when (use) {
            SecretUse.SHOW -> Placeholder.ASK_TITLE_SHOW
            SecretUse.CLIPBOARD_COPY -> Placeholder.ASK_TITLE_COPY
            SecretUse.FILL -> Placeholder.ASK_TITLE_FILL
            SecretUse.SETTING_OFF -> Placeholder.ASK_TITLE_SETTING_OFF
        }
    }
    return AskPromptWords(
        title = UiText.ph(title).shown(),
        subtitle = askLineFor(use, turnsOnFingerprint = false, opensGrace = opensGrace)?.shown(),
        negative = AndroidKeyWrap.NEGATIVE,
    )
}

/** A new ask key made off the main thread for [accountId] and not kept yet: its public key (X.509 SPKI DER). */
internal class MadeAskKey internal constructor(val accountId: String, val spki: ByteArray)

/** How one fingerprint ask ended for the app. */
internal enum class FingerprintAskResult {
    /** The signed challenge went to the engine, which checks it itself. */
    ANSWERED,

    /** The ask is by master password now (asked so, chosen so, or the key could not be used this time). */
    BY_PASSWORD,

    /** The key is gone for good: the engine was told, the key deleted, and the ask is by master password. */
    KEY_GONE,

    /** The person turned the ask away. */
    CANCELLED,
}

/** The line said with the master password ask when the ask key is gone for good; nothing in every other case. */
internal fun askKeyGoneLine(result: FingerprintAskResult?): UiText? =
    if (result == FingerprintAskResult.KEY_GONE) UiText.ph(Placeholder.ASK_KEY_GONE) else null

/**
 * The fingerprint ask on Android. Turning it on makes the account's ask key and hands its public key to the engine. An
 * ask by fingerprint takes the engine's challenge, readies the key's Signature, shows [prompt] over it and hands the
 * engine an answer that signs what the engine gives it: the engine verifies that signature with the key it kept, so
 * nothing here says yes. With no challenge the ask is by master password and no key is touched.
 */
internal class FingerprintAsk(
    private val signer: AskSigner,
    private val prompt: suspend (Signature, AskPromptWords) -> AskPromptOutcome,
    private val keyWork: CoroutineContext = Dispatchers.Default,
) {
    /**
     * Turns the fingerprint ask on for [accountId] after the engine's master-password ask ([AskKeyApi.askToTurnOn]):
     * suspends until that ask is answered. With no pass (a cancel, a lock, another account) no key is made and this
     * answers false. With a pass, a new ask key is made off the main thread and its public key is kept under the pass.
     * True only when it is kept; on any failure after the key is begun, the engine forgets any public key and the
     * Keystore key is deleted, so neither half is left. A cancel while the ask waits makes and keeps nothing.
     */
    suspend fun askThenTurnOn(keys: AskKeyApi, accountId: String): Boolean {
        val pass = try {
            suspendCancellableCoroutine<AskKeyTurnOn?> { cont ->
                keys.askToTurnOn(accountId) { if (cont.isActive) cont.resume(it) }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        } ?: return false
        val alias = AskKey.alias(accountId)
        return try {
            val spki = withContext(keyWork) { signer.makeKey(alias) }
            if (keys.keepTurnedOnKey(pass, spki)) {
                true
            } else {
                leaveNeither(keys, alias)
                false
            }
        } catch (e: Exception) {
            leaveNeither(keys, alias)
            if (e is CancellationException) throw e
            false
        }
    }

    /** Whether the fingerprint ask is on for [accountId]: the engine keeps its public key AND the Keystore holds the key. */
    fun kept(keys: AskKeyApi, accountId: String): Boolean = try {
        keys.askPublicKeyKept(accountId) && signer.hasKey(AskKey.alias(accountId))
    } catch (e: Exception) {
        false
    }

    /**
     * Makes a new ask key for [accountId] off the main thread ([keyWork]), in place of any earlier one, and keeps nothing:
     * the caller hands it to [turnOn] back on its own thread, or deletes it with [dropMade]. When the making fails or is
     * cancelled, the key under the account's alias is deleted and the failure is thrown on.
     */
    suspend fun makeKeyOffMain(accountId: String): MadeAskKey {
        val spki = try {
            withContext(keyWork) { signer.makeKey(AskKey.alias(accountId)) }
        } catch (e: Exception) {
            dropMade(accountId)
            throw e
        }
        return MadeAskKey(accountId, spki)
    }

    /** A key from [makeKeyOffMain] that is not to be kept: the Keystore key goes. The engine never had its public key. */
    fun dropMade(accountId: String) {
        try {
            signer.deleteKey(AskKey.alias(accountId))
        } catch (e: Exception) {
            // With no public key kept for it, this key answers no ask; the next turn-on replaces it.
        }
    }

    /**
     * Makes a new ask key for [accountId] and hands its public key to [keys], with no pass; with [made], the key made
     * off the main thread for the same account is handed over instead of a new one. True when the engine keeps it; when
     * it does not (the vault is not open, or the key is refused) or anything throws, the engine forgets any public key
     * and the new key is deleted again, and this answers false.
     */
    fun turnOn(keys: AskKeyApi, accountId: String, made: MadeAskKey? = null): Boolean {
        val alias = AskKey.alias(accountId)
        return try {
            require(made == null || made.accountId == accountId) { "a key made for another account" }
            val spki = made?.spki ?: signer.makeKey(alias)
            if (keys.keepAskPublicKey(spki)) {
                true
            } else {
                leaveNeither(keys, alias)
                false
            }
        } catch (e: Exception) {
            leaveNeither(keys, alias)
            false
        }
    }

    /**
     * Has the engine forget the account's public key first, then deletes its ask key: every ask is by master password
     * then, even when the Keystore delete throws.
     */
    fun turnOff(keys: AskKeyApi, accountId: String) {
        keys.askKeyGoneForGood()
        try {
            signer.deleteKey(AskKey.alias(accountId))
        } catch (e: Exception) {
            // The engine no longer takes this key's answers; the key left in the Keystore is replaced at the next turn-on.
        }
    }

    /** A turn-on that did not finish: the engine forgets any public key, then the Keystore key under [alias] goes. */
    private fun leaveNeither(keys: AskKeyApi, alias: String) {
        try {
            keys.askKeyGoneForGood()
        } catch (e: Exception) {
            // The delete below still runs: an engine key with no Keystore key answers no ask.
        }
        try {
            signer.deleteKey(alias)
        } catch (e: Exception) {
            // The engine has forgotten the public key, so this key can answer no ask.
        }
    }

    /**
     * One ask by fingerprint on [gate], before [use], with the ask key of [accountId]; [forExport] and [opensGrace] are the
     * ask's own marks, for the prompt's words.
     */
    suspend fun answer(gate: AskAgainApi, use: SecretUse, accountId: String, forExport: Boolean = false, opensGrace: Boolean = true): FingerprintAskResult {
        val challenge = gate.askChallenge() ?: return FingerprintAskResult.BY_PASSWORD
        val alias = AskKey.alias(accountId)
        val signature = try {
            signer.readySignature(alias)
        } catch (e: Exception) {
            if (goneForGood(e)) signer.deleteKey(alias)
            return keyUnusable(gate, e)
        }
        return when (val outcome = prompt(signature, askPromptWords(use, forExport, opensGrace))) {
            is AskPromptOutcome.Signed -> {
                gate.answerAskWithBiometric(SignedAnswer(challenge, outcome.signature))
                FingerprintAskResult.ANSWERED
            }
            AskPromptOutcome.UseMasterPassword, AskPromptOutcome.Failed -> {
                gate.useMasterPasswordForAsk()
                FingerprintAskResult.BY_PASSWORD
            }
            AskPromptOutcome.Cancelled -> {
                gate.cancelAsk()
                FingerprintAskResult.CANCELLED
            }
        }
    }

    /** The prompt's answer: the authenticated key signs what the engine hands it. */
    private class SignedAnswer(override val challenge: AskChallenge, private val signature: Signature) : BiometricAnswer {
        override fun useKey(input: ByteArray): ByteArray {
            signature.update(input)
            return signature.sign()
        }
    }

    companion object {
        /** Whether [e] means the key can never be used again: a new enrolment made it unusable, or it is not there. */
        fun goneForGood(e: Exception): Boolean = e is KeyPermanentlyInvalidatedException || e is AskKeyMissingException

        /**
         * The ask key could not be readied for the ask on show in [gate]: when it is gone for good the engine is told so
         * (it forgets the key's public key); either way the ask moves to the master password, and nothing is answered.
         */
        fun keyUnusable(gate: AskAgainApi, e: Exception): FingerprintAskResult {
            val gone = goneForGood(e)
            if (gone) (gate as? AskKeyApi)?.askKeyGoneForGood()
            gate.useMasterPasswordForAsk()
            return if (gone) FingerprintAskResult.KEY_GONE else FingerprintAskResult.BY_PASSWORD
        }
    }
}

/**
 * The system prompt of the fingerprint ask, over the ask key's Signature: a strong biometric only, so its one button
 * goes to the master password. It needs [activity] on screen.
 */
internal class SystemAskPrompt(private val activity: FragmentActivity) {
    suspend fun show(signature: Signature, words: AskPromptWords): AskPromptOutcome = withContext(Dispatchers.Main) {
        suspendCancellableCoroutine { cont ->
            val prompt = BiometricPrompt(
                activity,
                activity.mainExecutor,
                object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationError(code: Int, msg: CharSequence) {
                        if (cont.isActive) cont.resume(outcomeOf(code))
                    }

                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        if (!cont.isActive) return
                        val s = result.cryptoObject?.signature
                        cont.resume(if (s == null) AskPromptOutcome.Failed else AskPromptOutcome.Signed(s))
                    }

                    override fun onAuthenticationFailed() { /* one finger not recognised; the prompt stays */ }
                },
            )
            val info = BiometricPrompt.PromptInfo.Builder()
                .setTitle(words.title)
                .setSubtitle(words.subtitle)
                .setNegativeButtonText(words.negative)
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setConfirmationRequired(false)
                .build()
            runCatching { prompt.authenticate(info, BiometricPrompt.CryptoObject(signature)) }
                .onFailure { if (cont.isActive) cont.resume(AskPromptOutcome.Failed) }
            cont.invokeOnCancellation { runCatching { prompt.cancelAuthentication() } }
        }
    }

    private fun outcomeOf(code: Int): AskPromptOutcome = when (code) {
        BiometricPrompt.ERROR_NEGATIVE_BUTTON -> AskPromptOutcome.UseMasterPassword
        BiometricPrompt.ERROR_USER_CANCELED, BiometricPrompt.ERROR_CANCELED -> AskPromptOutcome.Cancelled
        else -> AskPromptOutcome.Failed
    }
}
