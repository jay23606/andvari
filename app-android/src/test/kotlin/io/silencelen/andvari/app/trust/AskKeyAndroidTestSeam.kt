package io.silencelen.andvari.app.trust

/**
 * THE ANDROID APP'S SEAM FOR THE FINGERPRINT ASK'S PROMPT CHECK: the only file of this check a builder fills, and only
 * on the right-hand side of an entry (nothing else in the file changes). Every entry says what it MEANS; a real API
 * that cannot keep that meaning changes the check itself, on purpose and with a reason, rather than the entry.
 * Nothing here may decide an outcome the check asserts.
 *
 * Only the fingerprint ask before a secret is shown, copied or filled is in scope. Quick unlock, the passkey person
 * check and the key wrap use the system prompt for other designs and are not named here.
 */
internal object AskKeyAndroidTestSeam {
    /**
     * MEANING: the app's source files (paths from the repository's root, under app-android/src/main) that show the
     * system prompt for the fingerprint ask or hand the engine its biometric answer: every file that builds or shows
     * that prompt (its prompt info and its authenticate call), and every file that makes the answer call
     * ([askAnswerCall]).
     * TODAY: there is no fingerprint ask on Android: none.
     */
    fun askPromptFiles(): List<String> = listOf("app-android/src/main/kotlin/io/silencelen/andvari/app/trust/FingerprintAsk.kt")

    /**
     * MEANING: the name of the engine call by which the app hands the fingerprint ask's biometric answer to the
     * engine (the contract's AskAgainApi.answerAskWithBiometric).
     * TODAY: the contract's name; no app file calls it.
     */
    fun askAnswerCall(): String = "answerAskWithBiometric"
}
