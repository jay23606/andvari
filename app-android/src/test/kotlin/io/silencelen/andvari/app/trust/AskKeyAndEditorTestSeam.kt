package io.silencelen.andvari.app.trust

import android.security.keystore.KeyGenParameterSpec
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.SecretField

/**
 * THE ANDROID APP'S SEAM FOR THE SECOND SET: the only file of these Android tests that whoever builds the change may
 * edit, and only to align a name with the real code. Every entry says what it must MEAN; a real API that cannot keep that meaning
 * changes the tests themselves, on purpose and with a reason, rather than the entry. Nothing here may decide an
 * outcome a test asserts.
 *
 * Read at the code the tests were written against. The Keystore entries belong to THE ASK KEY, the editor entries to
 * asking before showing or copying.
 */
internal object AskKeyAndEditorTestSeam {
    // ---- the ask key ----

    /**
     * MEANING: the app makes the ask's Keystore key, as it does when the biometric ask is set up: it hands
     * [generate] the key algorithm (a `KeyProperties.KEY_ALGORITHM_*` name) and the [KeyGenParameterSpec] it builds,
     * and [generate] makes the key in the Android Keystore (in the test it records them, and may throw what the
     * Keystore throws). With [strongBoxAvailable] the first spec asks for StrongBox; when that generation throws
     * `StrongBoxUnavailableException`, the app makes the key again without StrongBox, every other rule the same. A
     * generation that throws anything else is not retried and the exception is not swallowed.
     * Today there is no ask key.
     */
    fun makeAskKey(strongBoxAvailable: Boolean, generate: (algorithm: String, spec: KeyGenParameterSpec) -> Unit) {
        io.silencelen.andvari.app.trust.AskKey.make(io.silencelen.andvari.app.trust.AskKey.alias("0123456789abcdef"), strongBoxAvailable, generate)
    }

    /**
     * MEANING: what the app does when the ask key cannot be used for a biometric ask on show in [gate] ([error] is what
     * the Keystore threw when the app readied the key's Signature for the prompt: KeyPermanentlyInvalidatedException
     * after a new enrolment, or any other): the ask moves to the master password, and no biometric answer is sent.
     * Today there is no ask key.
     */
    fun askKeyUnusable(gate: AskAgainApi, error: Exception) {
        io.silencelen.andvari.app.trust.FingerprintAsk.keyUnusable(gate, error)
    }

    // ---- the editor's kept form ----

    /**
     * MEANING: what the editor draws in a hidden field [field] it holds KEPT (not typed into, not shown): the stand-in
     * in the field's place. Today the editor loads the secret into its field: there is no kept stand-in.
     */
    fun editorKeptStandIn(field: SecretField): String? {
        field.hashCode()
        return null
    }

    /**
     * MEANING: what a screen reader hears for the editor's kept field named [name] (its content description or
     * hint): the approved line "{0}, unchanged. Type a new one to replace it." with {0} = [name] (the approved
     * wording "editor-secret-kept-hint"). Today there is no such line.
     */
    fun editorKeptSpoken(name: String): String? {
        name.hashCode()
        return null
    }
}
