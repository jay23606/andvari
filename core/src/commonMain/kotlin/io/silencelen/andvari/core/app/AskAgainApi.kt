package io.silencelen.andvari.core.app

/**
 * Asking again before a secret is shown or copied: the interface the screens draw and answer. The engine runs it, and
 * so does the fake ([io.silencelen.andvari.core.app.fake.FakeAppApi]). An app finds it with
 * `app as? AskAgainApi`; where that is null, screens fail closed: nothing is shown or copied.
 *
 * The rule it will carry: a secret is opened only through the engine's one opening point, and the ask sits there.
 * When the person shows or copies a secret (and, on the phones, fills one) while no grace is open, the engine puts
 * [AskState.Asking] on [AppSnapshot.ask] and the action completes only after a yes; the engine itself then shows,
 * copies or fills. A yes opens a grace of 30 seconds for this app instance, counted from the yes on a clock the person
 * cannot set and kept in memory only; uses inside it pass with no ask and do not extend it. A lock, a sign-out, an
 * account switch or turning the setting on ends the grace at once. A lock while asking drops the action for good: it is
 * not resumed after the next unlock.
 *
 * Kept apart from [AppApi] so that every implementer of [AppApi] compiles unchanged until the engine takes it up.
 */
interface AskAgainApi {
    /**
     * The one road by which a screen gets the value of [field] of the item [itemId] for [use]. While the grace is open
     * (or the setting is off, or the use is a fill this app does not ask) [onResult] is called at once with the value.
     * Otherwise the ask goes on show ([AppSnapshot.ask]) and [onResult] is called after the yes with the value. It is
     * called with null when the ask is cancelled, when a lock (the lock after five wrong answers included), a sign-out
     * or an account switch ends it, when a later request takes its place, when the vault is not open, and when the item
     * or the field is gone. [onResult] is called once. [SecretUse.SETTING_OFF] is not a use of a secret: null at once.
     */
    fun requestSecret(itemId: String, field: SecretField, use: SecretUse, onResult: (String?) -> Unit)

    /**
     * The current one-time code of the item [itemId] for [use]: [OneTimeCodeAnswer.Code] with the code, the seconds it
     * stays valid and its period, never the stored key. [onResult] is called once, as [requestSecret]'s is: at once
     * inside the grace, after the yes outside it, and with null (not answered) on a cancel, a lock (the lock after five
     * wrong answers included), a sign-out, an account switch, a later request in its place, a vault that is not open,
     * or an item that is gone or holds no key. The ask always comes first: [OneTimeCodeAnswer.Unreadable], when the
     * stored key makes no code, is answered only after the yes or inside the grace, never before, and says nothing of
     * the key or why. The screen asks again for the next period: inside the grace that is at once, after it a new ask.
     */
    fun requestOneTimeCode(itemId: String, use: SecretUse, onResult: (OneTimeCodeAnswer?) -> Unit)

    /**
     * An earlier password of the item [itemId], the one of its version [rev], for [use]. [onResult] is called once, as
     * [requestSecret]'s is; null also when [rev] is not a version of [itemId] in this vault.
     */
    fun requestHistoryPassword(itemId: String, rev: Long, use: SecretUse, onResult: (String?) -> Unit)

    /**
     * The password of a save an extension caught and that waits to be checked ([saveId] is its
     * [PendingSaveView.id]), for [use]. [onResult] is called once, as [requestSecret]'s is; null also when the save is
     * gone or was applied.
     */
    fun requestPendingSavePassword(saveId: String, use: SecretUse, onResult: (String?) -> Unit)

    /**
     * The answer with the master password, checked on this device only. The engine wipes [password] after the check,
     * whatever the answer. The caller may zero [password] as soon as the call returns: the engine finishes its check,
     * or copies [password] into a buffer of its own that it wipes after the check, before it returns, and never reads
     * the caller's array later.
     * A yes opens the grace and completes the action that waits. A wrong one leaves the ask on show with
     * [AskState.Asking.wrongTries] one higher and, later, [AskState.Asking.waitUntilMs] set. Wrong answers are counted
     * per account on this device and survive a new tab, a reload and a restart; the fifth wrong answer locks the
     * vault, and [AppSnapshot.askNotice] says why on the lock screen. After that lock the next unlock is by master
     * password only (no quick unlock is offered), over a restart too. Only a correct unlock with the master password
     * sets the count back to 0 and takes the notice away. Nothing happens when no ask is on show.
     */
    fun answerAskWithPassword(password: CharArray)

    /**
     * Android: a fresh challenge for the biometric prompt. The app hands it, wrapped in the crypto object of an
     * auth-per-use Android Keystore key, to the prompt; the key's successful use on it is the yes. Null when the ask
     * is by master password ([AskMethod.PASSWORD]), and when no ask is on show. Each call makes a new challenge, and a
     * challenge answers once. The Keystore key is made by the Android app, which hands its public key to
     * [AskKeyApi.keepAskPublicKey] and fills [BiometricAnswer] from the authenticated key.
     */
    fun askChallenge(): AskChallenge?

    /**
     * The biometric answer: on Android the authenticated Keystore key's use on [askChallenge]'s challenge, on the
     * iPhone its own platform's outcome in the same form. The yes is the key's successful use, never a yes-or-no
     * handed in: an answer whose key cannot be used (the prompt was not confirmed), or that answers another challenge,
     * opens nothing and leaves the ask on show. On Android the key's use is a signature over the challenge, and only
     * one that verifies with the public key kept by [AskKeyApi.keepAskPublicKey] is the yes. A failed biometric is not
     * counted as a wrong answer.
     */
    fun answerAskWithBiometric(result: BiometricAnswer)

    /** "Use master password" on a biometric ask: the ask stays, its method becomes [AskMethod.PASSWORD]. */
    fun useMasterPasswordForAsk()

    /** The person turned the ask away: it goes, the action is dropped, and no line is shown. */
    fun cancelAsk()

    /**
     * The Settings switch ([AppSnapshot.askAgainOn]). Turning it off is asked first ([SecretUse.SETTING_OFF]) and
     * takes effect only after a yes. Turning it on takes effect at once and ends any grace; a show, copy or fill that
     * waits on its ask keeps it, and only a waiting ask to turn the setting off goes. The setting is kept on
     * this device only, is never synced, and nothing remote can turn it off.
     */
    fun setAskAgain(on: Boolean)
}

/**
 * The ask key of Android's fingerprint ask: the public half of an auth-per-use EC P-256 signing key the app keeps in
 * the Android Keystore. The engine keeps it per account in the device's secure state and verifies every biometric
 * answer with it ([AskAgainApi.answerAskWithBiometric]); with no key kept, every ask is by master password. It is kept
 * over restarts and locks, and goes at sign-out, at the account's removal and when its server is forgotten. Kept apart
 * from [AskAgainApi] so that every implementer of that one compiles unchanged.
 */
interface AskKeyApi {
    /**
     * Keeps [spki], a new key's public key as X.509 SubjectPublicKeyInfo DER, for the account signed in, in place of
     * any earlier one, while its vault is open. Only the strict shape of an uncompressed P-256 point on the curve is
     * taken: anything else (malformed, another curve, a compressed point, trailing bytes) answers false and keeps
     * nothing. True when it is kept.
     */
    fun keepAskPublicKey(spki: ByteArray): Boolean

    /**
     * The ask key can never be used again (on Android, KeyPermanentlyInvalidatedException): the kept public key is
     * forgotten, the ask on show turns to the master password at once and its challenge is void, and every later ask is
     * by master password until a new key is kept.
     */
    fun askKeyGoneForGood()

    /**
     * Turning the fingerprint ask on is asked first, by master password only. [onAnswer] hears null at once unless this
     * is Android, the vault is open and [accountId] ([AccountSnapshot.accountId]) is the account signed in now. Otherwise
     * an ask always goes on show ([AppSnapshot.ask], with [AskState.Asking.turnsOnFingerprint] true): neither an open
     * grace nor the setting being off passes it, it is answered by master password only ([AskAgainApi.askChallenge] stays null and
     * no biometric answer is taken), and it is checked like every other master-password answer (wrong answers counted,
     * the fifth locks the vault). Its yes opens no grace. [onAnswer] hears once: a new [AskKeyTurnOn] after the yes
     * (while the vault is still open for the same account), or null when the ask is cancelled, another ask takes its
     * place, or a lock, a sign-out, an account switch or a close ends it.
     */
    fun askToTurnOn(accountId: String, onAnswer: (AskKeyTurnOn?) -> Unit)

    /**
     * Keeps [spki] exactly as [keepAskPublicKey] does, under [pass]: true when it is kept. [pass] is spent by this call,
     * whatever comes of it. False, and nothing kept, when [pass] was spent before, comes from an earlier session (a lock,
     * a sign-out, an account switch or a close came between), was made for another account than the one signed in now,
     * lapsed ([AskKeyTurnOn]), when the vault is not open, or when [spki] is not the strict shape [keepAskPublicKey] takes.
     */
    fun keepTurnedOnKey(pass: AskKeyTurnOn, spki: ByteArray): Boolean

    /** Whether an ask key is kept now for [accountId], the account signed in now: false for any other account. */
    fun askPublicKeyKept(accountId: String): Boolean
}

/**
 * The yes to one ask to turn the fingerprint ask on ([AskKeyApi.askToTurnOn]): good for one [AskKeyApi.keepTurnedOnKey],
 * for the account it was asked for and in the session it was asked in, and only within two minutes of the yes. Only the
 * engine makes one. It holds nothing secret.
 */
class AskKeyTurnOn internal constructor(
    internal val account: String,
    internal val session: Long,
    internal val madeAtMs: Long,
    internal val issuer: Any,
) {
    /** Spent by its one use. */
    internal var spent = false
}

/** What an ask is for. */
enum class SecretUse {
    SHOW,

    /**
     * Copying it. Not named with `COPY` first: Swift and Objective-C treat a member whose name starts so as a copying
     * method and rename it.
     */
    CLIPBOARD_COPY,

    /** Filling into another app or a page: asked on the phones only. */
    FILL,

    /** Turning the ask-again setting off. */
    SETTING_OFF,
}

/** How the ask is answered. */
enum class AskMethod {
    /** On the phones with quick unlock on: the platform's biometric, with a way to the master password. */
    BIOMETRIC,

    /** The master password: everywhere else, and after "Use master password". */
    PASSWORD,
}

/** An ask on show ([AppSnapshot.ask]); null there when none is. */
sealed interface AskState {
    /**
     * The person is asked before [use] of the secret of [itemId] (null for [SecretUse.SETTING_OFF]).
     * [wrongTries] is the count of wrong master-password answers of this account on this device. [waitUntilMs], when
     * set, is when the next answer may be given (unix milliseconds): the screen shows the wait and takes no answer
     * before it. It is for showing only: the engine itself enforces the wait on a monotonic clock, so an answer given
     * early, or after the wall clock was set forward, is refused whatever this value says. [turnsOnFingerprint] is true
     * only for the ask before the fingerprint ask is turned on ([AskKeyApi.askToTurnOn]). [forExport] is true only for
     * the ask before an export (an encrypted backup or a CSV file); its [use] stays [SecretUse.SHOW]. [opensGrace] is
     * whether the yes to this ask opens the 30 seconds in which nothing is asked again: false for an export's ask and for
     * the ask before the fingerprint ask is turned on. A screen draws the 30-second line only where it is true.
     */
    class Asking internal constructor(
        val itemId: String?,
        val use: SecretUse,
        val method: AskMethod,
        val wrongTries: Int,
        val waitUntilMs: Long?,
        val turnsOnFingerprint: Boolean = false,
        val forExport: Boolean = false,
        val opensGrace: Boolean = true,
    ) : AskState
}

/** A notice about the ask, on the lock screen. It has no words yet; a screen shows its own placeholder for it. */
enum class AskNotice {
    /** The vault was locked after five wrong master-password answers to an ask. */
    ASK_LOCKED_AFTER_WRONG_ANSWERS,
}

/**
 * A fresh challenge for one biometric answer ([AskAgainApi.askChallenge]): at least 16 random bytes, made anew at each
 * call. On Android the app has the auth-per-use Keystore key act on [bytes] behind the prompt; the key's output goes
 * back in [BiometricAnswer].
 */
class AskChallenge internal constructor(private val held: ByteArray) {
    /** The challenge's bytes (a copy). */
    fun bytes(): ByteArray = held.copyOf()
}

/**
 * The biometric answer to one [AskChallenge]. On Android it is implemented over the crypto object the prompt
 * authenticated: [useKey] runs the Keystore key on its input and throws when the key was not authenticated for this
 * use. The engine calls [useKey] itself with what it checks, so the yes is the key's successful use.
 */
interface BiometricAnswer {
    /** The challenge this answer was made for. */
    val challenge: AskChallenge

    /**
     * The authenticated key's use on [input]; it throws when the key cannot be used. On Android the key is an
     * auth-per-use EC P-256 signing key, and the output is its ECDSA signature over [input] in DER (SHA256withECDSA);
     * the engine verifies it with the public key it kept when the key was made before it counts a yes.
     */
    fun useKey(input: ByteArray): ByteArray
}
