package io.silencelen.andvari.core.client.onboard

/** What the second step of the legacy upgrade came to ([WireOnboarding.upgradeSignIn], spec 03 §2.2). */
sealed class SignInUpgrade {
    /**
     * The swap committed and this device holds the session the server opened for it. [kitRetired]: the server's answer
     * says the commit retired the account's old-form recovery kit (so a new kit is owed).
     */
    data class SignedIn(val userId: String, val kitRetired: Boolean = false) : SignInUpgrade()

    /** The swap committed; the account asks new devices to be linked, so every session ended and none was opened. */
    data class CommittedNoSession(val kitRetired: Boolean) : SignInUpgrade()

    /** The swap committed, but the session the server opened was not kept here ([reason]); it was ended there. */
    data class CommittedNotOpened(val reason: String, val kitRetired: Boolean = false) : SignInUpgrade()

    /** The server asked for the two-step code. The ticket is spent: the first step runs again, then this one with the code. */
    data object TotpRequired : SignInUpgrade()

    /** The server refused the commit with its one answer; nothing was changed. */
    data object CommitRefused : SignInUpgrade()

    /** The identity key the password opens is not the served one, or not this device's record of it ([reason]). Nothing was sent. */
    data class IdentityStop(val reason: String) : SignInUpgrade()

    /** The first step's answer cannot be used ([reason]). Nothing was sent after it. */
    data class Unusable(val reason: String) : SignInUpgrade()

    /** Any other refusal, by the server or by this device's rules ([code]). */
    data class Refused(val code: String) : SignInUpgrade()

    /** No pin of the server is in force for a password: the Trust Gate first. Nothing was sent. */
    data object TrustGateFirst : SignInUpgrade()

    /** No answer, or a server error. */
    data object Unreachable : SignInUpgrade()
}
