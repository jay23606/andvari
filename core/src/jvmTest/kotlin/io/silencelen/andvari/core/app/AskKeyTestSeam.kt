package io.silencelen.andvari.core.app

import kotlin.test.assertNotNull

/**
 * THE SEAM IN CORE FOR THE FINGERPRINT ASK KEY'S TESTS: the only file of these core tests a builder fills, and only
 * on the right-hand side of an entry, with fully qualified names (no import is added; nothing else in the file
 * changes). Every entry says what it MEANS; a real API that cannot keep that meaning changes the tests themselves,
 * on purpose and with a reason, rather than the entry. Nothing here may decide an outcome a test asserts: an entry
 * hands a value over, builds the phone, or makes the one call it names.
 *
 * Read at the code the tests were written against: the contract ([AskAgainApi], [BiometricAnswer], [AskChallenge])
 * is there, the engine does not answer it yet, and only the fake does. Where an entry needs the engine, today's body
 * is a stand-in that compiles and leaves the outcome to the tests.
 */
internal object AskKeyTestSeam {
    /**
     * MEANING: a new Android phone running the engine as an app gets it, over this device's own stores: signed in,
     * its vault open, quick unlock turned on, the ask-again setting on (as by default), no ask on show and no grace
     * open; one login in the vault. No ask key was ever made on it: the engine keeps no ask key's public key. The
     * phone's [AskKeyPhone.app] is the engine's app object, the login's id, its stored password and the account's
     * master password are handed in as they are.
     * TODAY: the engine does not answer the ask, so the fake stands in for it: the fake's Android phone at its open
     * vault, with a login seeded. The fake asks by fingerprint whenever quick unlock is on and takes any key output
     * that has the form of a signature; it keeps no key.
     */
    fun phone(): AskKeyPhone {
        val w = io.silencelen.andvari.core.app.engine.AskWorld(AppPlatform.ANDROID, quick = true)
        val s = kotlinx.coroutines.runBlocking {
            w.start()
            w.signUp()
            val seeded = w.seed()
            w.turnOnQuickUnlock()
            seeded
        }
        return AskKeyPhone(w.app, s.loginId, io.silencelen.andvari.core.app.engine.AskCanary.PASSWORD, io.silencelen.andvari.core.app.engine.RestoredStopRig.STRONG, w)
    }

    /**
     * MEANING: the key-creation road. The Android app made a new ask key (the person turned the fingerprint ask on)
     * and hands the engine its public key, [spki] (X.509 SubjectPublicKeyInfo, DER), by the one engine call the app
     * makes for that. From then on the engine asks by fingerprint and verifies a fingerprint answer with this key,
     * and with no key it kept before.
     * TODAY: nothing takes it.
     */
    fun keepAskPublicKey(phone: AskKeyPhone, spki: ByteArray) {
        (phone.app as io.silencelen.andvari.core.app.AskKeyApi).keepAskPublicKey(spki)
    }

    /**
     * MEANING: the engine is told that the ask key is unusable for good, by the one engine call the Android app makes
     * when the Keystore throws KeyPermanentlyInvalidatedException while the app readies or uses the key (a new
     * fingerprint was enrolled). The call carries no yes and no key.
     * TODAY: nothing takes it.
     */
    fun askKeyGoneForGood(phone: AskKeyPhone) {
        (phone.app as io.silencelen.andvari.core.app.AskKeyApi).askKeyGoneForGood()
    }

    /**
     * MEANING: the engine's types that implement [AskAgainApi] (what an app reaches as `app as? AskAgainApi`), for the
     * check of their public methods. Every class of core's compiled main code that implements [AskAgainApi] is checked
     * anyway; this names the engine's own types too, so that one that takes the interface in a way the walk misses is
     * still checked. Each must implement [AskAgainApi].
     * TODAY: no engine type implements it: none.
     */
    fun askEngineTypes(): List<Class<*>> = listOf(io.silencelen.andvari.core.app.engine.EngineAppApi::class.java, io.silencelen.andvari.core.app.engine.EngineDesktopAppApi::class.java)

    /**
     * MEANING: the places in core's main sources where the engine uses a biometric answer's key: each a source file
     * (its path from the repository's root) and the name of the function in it that calls [BiometricAnswer.useKey]
     * and hands the bytes it returned to the signature check ([askSignatureCheck]) with the public key it kept.
     * TODAY: the engine uses no key: none.
     */
    fun askVerifySites(): List<AskKeySite> = listOf(io.silencelen.andvari.core.app.AskKeySite("core/src/commonMain/kotlin/io/silencelen/andvari/core/app/engine/EngineAsk.kt", "answerWithBiometric"))

    /**
     * MEANING: the name of the function, as the verify sites call it, that checks an ECDSA P-256 signature over the
     * challenge's bytes with the public key the engine kept and answers whether it holds (core's
     * `P256PublicKey.verify(message, derSignature)`).
     * TODAY: core's P-256 check is named so; no ask calls it.
     */
    fun askSignatureCheck(): String = "verify"

    /**
     * MEANING: folders of core's main sources (paths from the repository's root, ending in "/") that never reach a
     * release build: the stand-in an app's previews and screen tests run on, whose form check of a key's output was
     * accepted for a stand-in only. The verify-site check does not read them; the tests check that no release source
     * of the Android or desktop app, and no core main source outside them that names [BiometricAnswer], names their
     * packages.
     * TODAY: the fake's folder.
     */
    fun standInSources(): List<String> = listOf("core/src/commonMain/kotlin/io/silencelen/andvari/core/app/fake/")
}
