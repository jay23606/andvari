package io.silencelen.andvari.core.app

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/*
 * The kit of the fingerprint ask key's tests in core. It pins required behaviour and uses only names that exist in the
 * code the tests were written against; nothing in it is a placeholder (those are in AskKeyTestSeam). What it builds or
 * checks changes only on purpose, with a reason, like any assertion.
 */

/**
 * One phone the tests run on, as [AskKeyTestSeam.phone] makes it. The helpers below are the only way the tests reach
 * it: the ask through [gate] (the contract, [AskAgainApi]), its state through the app's snapshot.
 */
internal class AskKeyPhone(
    /** The app on an Android phone: signed in, its vault open, quick unlock on, the ask-again setting on, no ask on show. */
    val app: AppApi,
    /** A login in the open vault. */
    val loginId: String,
    /** The password stored in that login: what a yes to a show of it hands over. */
    val storedPassword: String,
    /** The account's master password. */
    val masterPassword: String,
    /** Whatever else the seam needs to reach this phone again; the tests never read it. */
    val rig: Any? = null,
) {
    /** The ask, as an app reaches it. */
    val gate: AskAgainApi
        get() = assertNotNull(app as? AskAgainApi, "the app answers the ask (AskAgainApi)")

    /** The rig is as [AskKeyTestSeam.phone] says. */
    fun ready() {
        assertEquals(AppPhase.UNLOCKED, app.snapshot.phase, "the rig: the vault is open")
        assertTrue(app.snapshot.askAgainOn, "the rig: the ask-again setting is on")
        assertNull(app.snapshot.ask, "the rig: no ask is on show")
    }

    /** The ask on show. */
    fun asking(): AskState.Asking = assertIs<AskState.Asking>(app.snapshot.ask, "an ask is on show")

    /** A show of the login's password, outside the grace: nothing is handed over before the ask is answered. */
    fun show(): AskKeyKit.Got {
        val got = AskKeyKit.Got()
        gate.requestSecret(loginId, SecretField.PASSWORD, SecretUse.SHOW) { got.values += it }
        assertTrue(got.values.isEmpty(), "the rig: a show outside the grace waits for the ask")
        asking()
        return got
    }

    /** The answer with the master password. */
    fun answerWithMasterPassword() = gate.answerAskWithPassword(masterPassword.toCharArray())

    /** The ask on show is answered by the master password, whatever its method was. */
    fun yesByMasterPassword() {
        gate.useMasterPasswordForAsk()
        answerWithMasterPassword()
    }

    /** The grace ends at once: turning the setting on ends any grace (the contract's setAskAgain). */
    fun endGrace() = gate.setAskAgain(true)
}

/** A place in core's main sources: a file (its path from the repository's root) and the name of a function in it. */
internal data class AskKeySite(val file: String, val function: String)

/** The tests' own keys, signatures and answers. */
internal object AskKeyKit {
    private val random = SecureRandom()

    /** A new EC P-256 key pair (secp256r1): the kind of key the phone's Keystore makes for the ask. */
    fun newKey(): KeyPair = KeyPairGenerator.getInstance("EC").run {
        initialize(ECGenParameterSpec("secp256r1"))
        generateKeyPair()
    }

    /** The ECDSA signature of [input] by [key] with SHA-256, in DER (SHA256withECDSA): what the authenticated key gives. */
    fun sign(key: KeyPair, input: ByteArray): ByteArray = Signature.getInstance("SHA256withECDSA").run {
        initSign(key.private)
        update(input)
        sign()
    }

    /** A challenge the engine never made: 32 random bytes. */
    fun madeUpChallenge(): AskChallenge = AskChallenge(ByteArray(32).also { random.nextBytes(it) })

    /** An answer to [challenge] whose key use is [use]: what the app's authenticated Keystore key does behind the prompt. */
    class Answer(override val challenge: AskChallenge, private val use: (ByteArray) -> ByteArray) : BiometricAnswer {
        override fun useKey(input: ByteArray): ByteArray = use(input)
    }

    /** What a request handed over, in order. */
    class Got {
        val values = ArrayList<String?>()
    }
}
