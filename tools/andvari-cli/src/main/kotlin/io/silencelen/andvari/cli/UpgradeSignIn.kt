package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.onboard.AccountOpen
import io.silencelen.andvari.core.client.onboard.PasswordKeys
import io.silencelen.andvari.core.client.onboard.SignInUpgrade
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.model.wire.PreloginRequest
import io.silencelen.andvari.core.model.wire.PreloginResponse
import io.silencelen.andvari.core.model.wire.UpgradeVerifyResponse
import io.silencelen.andvari.core.model.wire.WireErrors
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.TrustGrammar
import kotlinx.serialization.Serializable

/**
 * Row 95's body (spec 03 §2.2): the one request that proves a legacy account by its old key. It lives here alone, and
 * this command builds it once, so no app can name or send it.
 */
@Serializable
internal data class UpgradeVerifyRequest(val email: String, val authKey: String, val totp: String? = null)

/** Said once before the master password is asked; `{email}` is the account. */
const val UPGRADE_BEFORE = "This moves {email} to the new sign-in, and your other devices will be signed out. If this account has an older recovery kit, it stops working, and andvari tells you straight after so you can make a new one."

/** The commit went through and this device is signed in. */
const val UPGRADE_DONE = "Done: {email} now uses the new sign-in, and its other devices were signed out."

/** Said last, after an empty line, once the commit went through and this device is signed in. */
const val UPGRADE_NEW_KIT = "Make a new recovery kit now, with `andvari-cli account kit`. Your old kit stopped working, so until you do, this account has no working kit."

/** The commit went through on an account that asks new devices to be linked: no session here. */
const val UPGRADE_DONE_ALL_OUT = "Done: {email} now uses the new sign-in. New devices must be linked on this account, so every device was signed out, and this one wasn't signed in."

/** Said last, after an empty line, after [UPGRADE_DONE_ALL_OUT]. */
const val UPGRADE_NEW_KIT_ALL_OUT = "Make a new recovery kit now: sign in again on one of your devices and make it there. Your old kit stopped working, so until you do, this account has no working kit."

/** The commit went through, but this device could not keep the session that came back; `{email}` is the account. */
const val UPGRADE_DONE_SESSION_LOST = "Done: {email} now uses the new sign-in, and its other devices were signed out. This device couldn't stay signed in, so sign in again, here with `andvari-cli sign-in` or on another of your devices."

/**
 * The commit went through for the operator account whose version-2 genesis has no identity step yet (spec 01 §5.7.1):
 * it opens only once the step is taken; `{email}` is the account.
 */
const val UPGRADE_DONE_STEP_NEXT = "Done: {email} now uses the new sign-in, and its other devices were signed out. Next, take its identity step with `andvari-cli account identity-step`; until then it doesn't open on this device."

/** Said last, after an empty line, after [UPGRADE_DONE_SESSION_LOST] or [UPGRADE_DONE_STEP_NEXT]. */
const val UPGRADE_NEW_KIT_SESSION_LOST = "Then make a new recovery kit, with `andvari-cli account kit` or in the app's Settings. Your old kit stopped working, so until you do, this account has no working kit."

/**
 * The commit was sent and no clear answer came back (none, or a server error), so whether it went through is unknown;
 * `{email}` is the account.
 */
const val UPGRADE_UNCLEAR_ANSWER = "The server didn't give a clear answer, so andvari can't tell whether {email} was moved to the new sign-in. Sign in with `andvari-cli sign-in`: if that works, the move went through, and if you had an older recovery kit, it no longer works, so make a new one. If signing in doesn't work, run this command again; that's safe either way."

/** The first step's one refusal. */
const val UPGRADE_REFUSED_VERIFY = "The server refused this: the email or master password is wrong, the account is turned off, or it already uses the new sign-in. Nothing was changed."

/** The commit's one refusal. */
const val UPGRADE_REFUSED_COMMIT = "The server refused the change, and nothing was changed. Most often more than 5 minutes passed since your password was checked. Run the command again."

/** The identity key the password opens is not the served one, or not this device's record of it. */
const val UPGRADE_IDENTITY_STOP = "Stopped before anything changed: your master password opens an identity key that doesn't match the one the server gave, or the one this device keeps. Don't run the upgrade again until you know why."

/** The typed two-step code as the text the request carries; the typed characters are wiped once it is read. */
internal fun typedCodeOnce(typed: CharArray): String =
    try {
        String(typed)
    } finally {
        typed.fill('\u0000')
    }

/**
 * `upgrade-sign-in` (spec 03 §2.2): the operator's one-time move of an account still on the old sign-in to the signing
 * form. The password's keys are derived once; the first step proves the account by its old key and, with two-step
 * sign-in on, its code; the shared code's
 * [io.silencelen.andvari.core.client.onboard.WireOnboarding.upgradeSignIn] makes the second. [gate] runs the Trust Gate
 * for the address before anything is sent; [refused] says any other refusal as a sign-in's.
 */
internal class UpgradeSignIn(private val c: Ctx, private val gate: suspend (String) -> Unit, private val refused: (String) -> CliError) {
    suspend fun run() {
        val host = c.host
        val origin = c.origin
        val email = c.email()
        val emailNorm = TrustGrammar.emailNorm(email) ?: throw CliError("not an email address: $email", 2)
        gate(emailNorm)
        Term.note(UPGRADE_BEFORE.replace("{email}", email))
        val password = c.password(email)
        val client = host.client(origin)
        val pre = try {
            client.call(WireRoute.PRELOGIN, bodyJson = WireJson.json.encodeToString(PreloginRequest.serializer(), PreloginRequest(email)),
                decode = { WireJson.json.decodeFromString(PreloginResponse.serializer(), it) })
        } catch (e: Throwable) {
            password.fill('\u0000')
            throw e
        }
        val p = when (pre) {
            is WireResult.Ok -> pre.value
            is WireResult.Refused -> {
                password.fill('\u0000')
                throw refused(pre.code)
            }
            is WireResult.NoAnswer -> {
                password.fill('\u0000')
                throw CliError("the server did not answer")
            }
        }
        val salt = Bytes.fromB64Canonical(p.kdfSalt)
        if (salt == null) {
            password.fill('\u0000')
            throw CliError(fill(SIGN_IN_UNUSABLE, origin))
        }
        // The password is wiped by the derivation, whatever happens.
        val keys = PasswordKeys.derive(host.crypto, password, salt, p.kdfParams, served = true) ?: throw refused(KDF_REFUSED_CODE)
        try {
            // The first step as a sign-in: when the server asks for the two-step code, it is asked for once and sent with
            // the first step again; the commit then carries none (the ticket is the proof).
            val verified = verify(client, verifyBody(emailNorm, keys, null), codeSent = false) ?: run {
                val totp = typedCodeOnce(c.secrets.read("totp", "ANDVARI_TOTP", "Two-step code: "))
                verify(client, verifyBody(emailNorm, keys, totp), codeSent = true) ?: throw CliError("two-step code refused")
            }
            run {
                when (val r = host.onboarding(origin).upgradeSignIn(email, keys, verified, null)) {
                    // The new-kit line only when the server's answer says the commit retired an old-form kit.
                    is SignInUpgrade.SignedIn -> {
                        c.remember(email)
                        c.term.say(UPGRADE_DONE.replace("{email}", email))
                        if (r.kitRetired) newKitLast(UPGRADE_NEW_KIT)
                        return
                    }
                    is SignInUpgrade.CommittedNoSession -> {
                        c.term.say(UPGRADE_DONE_ALL_OUT.replace("{email}", email))
                        if (r.kitRetired) newKitLast(UPGRADE_NEW_KIT_ALL_OUT)
                        return
                    }
                    is SignInUpgrade.CommittedNotOpened -> {
                        // Spec 01 §5.7.1: the operator account's version-2 genesis opens only with its identity step. The
                        // commit ended this device's earlier session at the server, so its saved record goes; the step is next.
                        if (r.reason == AccountOpen.NO_IDENTITY_STEP) {
                            c.saved.forget(origin, emailNorm)
                            c.term.say(UPGRADE_DONE_STEP_NEXT.replace("{email}", email))
                            if (r.kitRetired) newKitLast(UPGRADE_NEW_KIT_SESSION_LOST)
                            return
                        }
                        c.term.say(UPGRADE_DONE_SESSION_LOST.replace("{email}", email))
                        if (r.kitRetired) newKitLast(UPGRADE_NEW_KIT_SESSION_LOST)
                        return
                    }
                    SignInUpgrade.TotpRequired -> throw CliError("two-step code refused")
                    SignInUpgrade.CommitRefused -> throw CliError(UPGRADE_REFUSED_COMMIT)
                    is SignInUpgrade.IdentityStop -> throw CliError(UPGRADE_IDENTITY_STOP)
                    is SignInUpgrade.Unusable -> throw CliError(fill(SIGN_IN_UNUSABLE, origin))
                    is SignInUpgrade.Refused -> throw refused(r.code)
                    SignInUpgrade.TrustGateFirst -> throw CliError("the Trust Gate is needed first")
                    // The commit was sent: whether it went through is unknown.
                    SignInUpgrade.Unreachable -> throw CliError(UPGRADE_UNCLEAR_ANSWER.replace("{email}", email))
                }
            }
        } finally {
            keys.wipe()
            host.session(origin)?.let { c.saved.save(it) }
            host.dropSession(origin)
        }
    }

    /** A new-kit line, said last after an empty line. */
    private fun newKitLast(line: String) {
        c.term.say("")
        c.term.say(line)
    }

    /** Row 95's one body, built here alone; [totp] once the server asked for the two-step code. */
    private fun verifyBody(emailNorm: String, keys: PasswordKeys, totp: String?): String =
        WireJson.json.encodeToString(UpgradeVerifyRequest.serializer(), UpgradeVerifyRequest(email = emailNorm, authKey = keys.authKeyB64, totp = totp))

    /**
     * Row 95: its answer, null when the server asks for the two-step code, or the refusal said. After a code was sent
     * ([codeSent]), the server's refusal is its one answer for a wrong code, said as at a sign-in. The request names the
     * origin it is sent to (spec 03 section 2.1); a server that moved answers `origin_moved` having checked no password,
     * and that answer is taken as a sign-in takes it: the card chain is read again now at the same origin, never from a
     * verdict lent by an earlier read, nothing else is sent (no commit, so no session), and the sign-in's line is said.
     */
    private suspend fun verify(client: WireClient, bodyJson: String, codeSent: Boolean): UpgradeVerifyResponse? =
        when (val r = client.call(WireRoute.AUTH_UPGRADE_VERIFY, bodyJson = bodyJson, decode = { WireJson.json.decodeFromString(UpgradeVerifyResponse.serializer(), it) })) {
            is WireResult.Ok -> r.value
            is WireResult.Refused -> when {
                r.code == WireErrors.ORIGIN_MOVED ->
                    throw CliError(serverMovedLine(c.host.trust.refreshUnlent(c.origin) as? CardStatus.Moved))
                r.status == 401 && r.code == WireErrors.TOTP_REQUIRED -> if (codeSent) throw CliError("two-step code refused") else null
                r.status == 401 && codeSent -> throw CliError(fill(WRONG_CODE_AT_SIGN_IN, c.origin))
                r.status == 401 -> throw CliError(UPGRADE_REFUSED_VERIFY)
                else -> throw refused(r.code)
            }
            is WireResult.NoAnswer -> throw CliError("the server did not answer")
        }

    private companion object {
        /** The derivation refused the served cost: said as a sign-in says it. */
        const val KDF_REFUSED_CODE = "kdf_refused"
    }
}
