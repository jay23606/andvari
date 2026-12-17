package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.onboard.IdentityStepDone
import io.silencelen.andvari.core.client.onboard.IdentityStepRoute
import io.silencelen.andvari.core.client.onboard.SignIn
import io.silencelen.andvari.core.client.onboard.WireOnboarding
import io.silencelen.andvari.core.client.pin.OriginAccess
import io.silencelen.andvari.core.model.wire.AccountKeys
import io.silencelen.andvari.core.model.wire.IdentityStepPut
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import io.silencelen.andvari.core.trust.TrustGrammar

/** The step was stored and the account opened with it; `{email}` is the account. */
const val IDENTITY_STEP_TAKEN = "Done: {email} took its identity step, and the account opened with it."

/** A step was already stored (served at the sign-in, or this command's own was answered as taken); none was sent. */
const val IDENTITY_STEP_ALREADY_TAKEN = "{email} had already taken its identity step, so none was sent; the account opened with the one the server keeps."

/** A version-3 genesis: no step is needed, nothing was sent. */
const val IDENTITY_STEP_NOT_NEEDED = "{email} needs no identity step, so nothing was sent; the account opened as it is."

/** The account did not pass the identity checks the step needs; `{verdict}` is the check's verdict. */
const val IDENTITY_STEP_FAULT = "SECURITY: this account did not pass the identity checks ({verdict}), so no identity step was sent and nothing was kept."

/** The server refused the step; `{code}` is its answer. */
const val IDENTITY_STEP_REFUSED = "The server refused the identity step ({code}), so nothing was kept here. Run the command again later; if it is refused again, ask for help."

/** The step was sent and no clear answer came back (none, or a server error); `{email}` is the account. */
const val IDENTITY_STEP_UNCLEAR = "The server didn't give a clear answer, so andvari can't tell whether the identity step of {email} was stored. Run this command again; that's safe either way."

/**
 * The account is not the one this device's pinned card names as the server's operator; no identity step was sent (where
 * the device has no record of the address, the session its sign-in opened is ended at once).
 */
const val IDENTITY_STEP_NOT_OPERATOR = "This command is only for the server's operator account, so no identity step was sent."

internal fun identityStepTaken(email: String): String = IDENTITY_STEP_TAKEN.replace("{email}", email)

internal fun identityStepAlreadyTaken(email: String): String = IDENTITY_STEP_ALREADY_TAKEN.replace("{email}", email)

internal fun identityStepNotNeeded(email: String): String = IDENTITY_STEP_NOT_NEEDED.replace("{email}", email)

internal fun identityStepFault(verdict: String): String = IDENTITY_STEP_FAULT.replace("{verdict}", verdict)

/**
 * `account identity-step` (spec 01 §5.7.1): the one command that takes the operator account's identity step, on a device
 * whose pinned card names the account as operator, with the master password. It signs in on the step's own road
 * ([io.silencelen.andvari.core.client.onboard.WireOnboarding.identityStep]): a served step is taken as served; a
 * version-3 genesis needs none; otherwise the step is made and checked against the open's own checks before it is sent,
 * and the account opens only with the step the server then serves. The step's hash is kept with the identity record as
 * every open that accepts a step keeps it ([Host.operatorPairs], [Host.CLI_IDENTITY_STEP]). [gate] runs the Trust Gate
 * for the address before anything is sent; [refused] says any other refusal as a sign-in's.
 */
internal class IdentityStepCommand(private val c: Ctx, private val gate: suspend (String) -> Unit, private val refused: (String) -> CliError) {
    suspend fun run() {
        val host = c.host
        val origin = c.origin
        host.access(origin).let { if (it != OriginAccess.OPEN) throw stoppedError(origin, it) }
        val email = c.email()
        val emailNorm = TrustGrammar.emailNorm(email) ?: throw CliError("not an email address: $email", 2)
        // Spec 01 §5.7.1: only on a device whose pinned card (or a step it kept) names the account as operator. Where this
        // home already knows the address's account and no pair it holds names it, the account is a member, whatever its
        // genesis: decided from this device's own records alone, before anything is sent (no password, no Trust Gate),
        // with its own line and a non-zero exit, not the identity fault. A home with no record of the address signs in and
        // decides the same right after the sign-in's answer ([WireOnboarding.STEP_NOT_OPERATOR]).
        host.addressAccount(origin, emailNorm)?.let { userId ->
            if (host.operatorPairs(origin, userId).none { it.first == userId }) throw CliError(IDENTITY_STEP_NOT_OPERATOR)
        }
        gate(emailNorm)
        val password = c.password(email)
        val route = Route(host, origin)
        try {
            var r = host.onboarding(origin).identityStep(email, password, null, route)
            if (r is SignIn.TotpRequired) r = host.onboarding(origin).signInCode(r, typedCodeOnce(c.secrets.read("totp", "ANDVARI_TOTP", "Two-step code: ")))
            when (r) {
                is SignIn.SignedIn -> {
                    c.remember(email)
                    c.term.say(
                        when (route.done) {
                            IdentityStepDone.TAKEN -> identityStepTaken(email)
                            IdentityStepDone.ALREADY_TAKEN -> identityStepAlreadyTaken(email)
                            IdentityStepDone.NOT_NEEDED -> identityStepNotNeeded(email)
                            null -> throw CliError("the identity step didn't run, so nothing was sent")
                        },
                    )
                }
                is SignIn.IdentityFault -> throw CliError(identityStepFault(r.reason))
                // The step's own answer: a refusal, or none that is clear (the sign-in ended its session either way).
                SignIn.Unreachable -> throw CliError(if (route.refused != null) IDENTITY_STEP_UNCLEAR.replace("{email}", email) else "the server did not answer")
                // A home with no record of the address decides right after the sign-in's answer, as the check above does
                // from its records: a member, its session ended, nothing opened or kept.
                is SignIn.Refused -> throw if (r.code == WireOnboarding.STEP_NOT_OPERATOR) CliError(IDENTITY_STEP_NOT_OPERATOR) else route.refused.let { step ->
                    if (step is WireResult.Refused) CliError(IDENTITY_STEP_REFUSED.replace("{code}", step.code)) else refused(r.code)
                }
                SignIn.InvalidCredentials -> throw CliError("wrong email or master password")
                SignIn.LinkRequired -> throw CliError("new devices must be linked from one of yours: run `andvari-cli link-device <link>` with a link from your other device")
                SignIn.TrustGateFirst -> throw CliError("the Trust Gate is needed first")
                is SignIn.TotpRequired -> throw CliError("two-step code refused")
                // The server moved, and checked no password: said as the sign-in says it (Commands.signIn).
                is SignIn.ServerMoved -> {
                    val move = r.move
                    throw CliError(
                        when {
                            move == null -> SIGN_IN_SERVER_MOVED_UNCONFIRMED
                            move.storeBuildMustUpdate -> CARD_MOVED_UPDATE_TOOL
                            else -> fill(SIGN_IN_SERVER_MOVED, move.newest.origin)
                        },
                    )
                }
            }
        } finally {
            password.fill('\u0000')
            host.session(origin)?.let { c.saved.save(it) }
            host.dropSession(origin)
        }
    }

    /** The step's route and the keys, on the session the road's sign-in opened (no session layer holds it yet). */
    private class Route(private val host: Host, private val origin: String) : IdentityStepRoute {
        override var done: IdentityStepDone? = null
        override var refused: WireResult<Unit>? = null

        override suspend fun put(accessToken: String, stepB64: String): WireResult<Unit> =
            host.withToken(origin, accessToken).call(
                WireRoute.ACCOUNT_IDENTITY_STEP, bodyJson = WireJson.json.encodeToString(IdentityStepPut.serializer(), IdentityStepPut(stepB64)), decode = { },
            )

        override suspend fun keys(accessToken: String): WireResult<AccountKeys> =
            host.withToken(origin, accessToken).call(WireRoute.ACCOUNT_KEYS, decode = { WireJson.json.decodeFromString(AccountKeys.serializer(), it) })
    }
}
