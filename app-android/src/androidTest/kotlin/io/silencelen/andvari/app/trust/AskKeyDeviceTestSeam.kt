package io.silencelen.andvari.app.trust

import android.content.Context

/**
 * THE ANDROID APP'S SEAM FOR THE FINGERPRINT ASK KEY'S CHECK ON A REAL PHONE: the only file of this check a builder
 * fills, and only on the right-hand side of an entry (nothing else in the file changes). Every entry says what it
 * MEANS; where a real API cannot keep that meaning, the check itself changes, on purpose and with a reason, rather
 * than the entry. Nothing here may decide an outcome the check asserts.
 */
internal object AskKeyDeviceTestSeam {
    /**
     * MEANING: the app makes a new fingerprint ask key on this phone by its own key-making function, the one the
     * fingerprint ask's switch calls when it is turned on (StrongBox first where the phone has it, else the TEE), and
     * answers the Android Keystore alias it made the key under. Making the key shows no prompt (only using it does);
     * the call hands nothing to an engine and changes no setting of an account. The test deletes the key afterwards.
     * TODAY: there is no ask key: the alias names no key.
     */
    fun makeAskKey(context: Context): String {
        val alias = io.silencelen.andvari.app.trust.AskKey.alias("device-check")
        io.silencelen.andvari.app.trust.KeystoreAskSigner(context).makeKey(alias)
        return alias
    }
}
