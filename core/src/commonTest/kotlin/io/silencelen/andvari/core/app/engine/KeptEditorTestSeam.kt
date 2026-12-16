package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.edited
import io.silencelen.andvari.core.client.MemoryDeviceState
import kotlin.test.assertNotNull

/**
 * THE SEAM IN CORE FOR THE SECOND SET: the only file of these core tests that whoever builds the change may edit, and
 * only to align a name with the real code. Every entry says what it must MEAN; if the real code cannot keep that meaning, that is a
 * question for a written security review, not an edit. Nothing here may decide an outcome a test asserts: an entry hands a
 * value over or makes one call, nothing else.
 *
 * The rig is the FIRST set's, used by name and unchanged ([AskWorld], [AskCanary], [RestoredStopRig]); the ask is
 * the contract's [io.silencelen.andvari.core.app.AskAgainApi], reached as `app as? AskAgainApi` ([AskWorld.gate]).
 * Read at the code the tests were written against, with the kit kept on the device and items closed in memory.
 */
internal object KeptEditorTestSeam {
    // ---- the editor's kept form (the contract's "Editing" part) ----

    /**
     * MEANING: the form an editor opens on the existing login [itemId] when the person reveals nothing: every field as
     * stored, except the password, the notes and the one-time code key, which are in their KEPT form: they hold no value
     * (and nothing of its length), and a save of the form takes each of them from the sealed item at the opening point,
     * with no ask. Today there is no kept form: the fields are left empty (which a save reads as "cleared").
     */
    fun keptLoginForm(content: VaultContent, itemId: String): LoginInput {
        return assertNotNull(content.keptLoginForm(itemId), "the login is there")
    }

    /**
     * MEANING: [form] after the person typed [typed] into its password field: the password is no longer kept and is
     * [typed]; every other field, kept ones included, stays as it is in [form].
     */
    fun withTypedPassword(form: LoginInput, typed: String): LoginInput =
        form.edited(password = typed)

    /** MEANING: [form] with only its name changed to [name] (a title-only edit): every kept field stays kept. */
    fun renamed(form: LoginInput, name: String): LoginInput =
        form.edited(name = name)

    /**
     * MEANING: as [keptLoginForm], for the card [itemId]: its number, its security code and its notes KEPT; the name,
     * holder, expiry and postal code as stored. Today there is no kept form: the kept fields are left empty.
     */
    fun keptCardForm(content: VaultContent, itemId: String): CardInput {
        return assertNotNull(content.keptCardForm(itemId), "the card is there")
    }

    /** MEANING: [form] with only its name changed to [name]: every kept field stays kept. */
    fun renamed(form: CardInput, name: String): CardInput =
        form.edited(name = name)

    /** The text values [form] holds, for the scan that it holds no stored secret. */
    fun textOf(form: LoginInput): List<String> = listOf(form.name, form.username, form.password, form.notes, form.totp) + form.uris

    fun textOf(form: CardInput): List<String> =
        listOf(form.name, form.cardholder, form.number, form.expMonth, form.expYear, form.securityCode, form.postalCode, form.notes)

    // ---- the ask key ----

    /**
     * MEANING: the Android app made the ask's Keystore signing key (EC P-256, auth per use, BIOMETRIC_STRONG) and handed
     * the engine its public key, [spki] (X.509 SubjectPublicKeyInfo, DER), as the app does when it makes the key; from
     * now on a biometric ask is answered by a signature over the engine's fresh challenge that the engine verifies with
     * this key. Today nothing takes it.
     */
    fun keepAskPublicKey(app: EngineAppApi, spki: ByteArray) {
        app.keepAskPublicKey(spki)
    }

    // ---- the setting ----

    /**
     * MEANING: whatever this device keeps for the ask-again setting, in [state] or [secure], is made unreadable (a value
     * that does not parse), as a damaged store would hold it. Today nothing is kept: nothing to spoil.
     */
    fun spoilAskSetting(state: MemoryDeviceState, secure: MemoryDeviceState) {
        for (store in listOf(state, secure)) for (key in store.keys()) if (key.startsWith(EngineAsk.SETTING_KEY)) store.set(key, "{not a setting")
    }
}
