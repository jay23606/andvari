package io.silencelen.andvari.app.autofill

import io.silencelen.andvari.app.passkey.Refusal

/**
 * One line in the system log, at level I under [TAG], for each step of a fill: when the system asks, how the request
 * was answered, how an unlock or a browser trust step ended, and when the system connects or leaves. So a fill that
 * showed nothing can be told apart from one that was never asked. A passkey creation refused for its caller gets one
 * line too, naming why.
 *
 * A line holds the requesting package, enums, counts and times only. Never a field value, a user name, a host, an
 * address or an item's name: a package that is not a plain package name is written as `?`. Every call is throw-proof,
 * so the log can never break a fill.
 */
internal object FillLog {
    const val TAG = "AndvariFill"

    /** How an unlock window for a fill ended. */
    enum class UnlockResult {
        OK, // unlocked, and the fill went back to the requesting app
        NO_MATCH, // unlocked, but there was nothing to offer for this form
        CANCELED, // the person closed the window, or it was left without a result
        NONCE_SPENT, // the row's sender already gave a result, or this process never made it
        BINDING_REFUSED, // the launch carried no form baked by the service
        SIGNED_OUT, // nobody is signed in, or the vault did not open
        FAULT, // the unlock or the build of the answer threw
    }

    /** How a browser trust step ended. */
    enum class TrustResult {
        TRUSTED_FILLED, // trusted, and the refill went back to the browser
        TRUSTED_NO_FILL, // trusted, but no refill could be made (the field is tapped again)
        CANCELED, // the person closed the window, or it was left without a result
        SIGNER_CHANGED, // the browser's signer changed while the window was open: nothing trusted
        NO_DIGEST, // the browser's signer could not be read
        NO_PACKAGE, // the launch named no browser
        NOT_VOUCHED, // neither installed by the Play Store nor a system app: no card, nothing trusted
    }

    /** Where a line goes: the system log, or a test's list. */
    @Volatile
    internal var sink: (String) -> Unit = { line -> android.util.Log.i(TAG, line) }

    private val packageName = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")

    /** The package as written in a line: `-` when unknown, `?` when it is not a plain package name. */
    internal fun pkg(p: String?): String = when {
        p == null -> "-"
        p.length > 255 || !packageName.matches(p) -> "?"
        else -> p
    }

    fun ask(pkg: String?, flags: Int, inline: Boolean) = emit { "ask pkg=${pkg(pkg)} flags=$flags inline=$inline" }

    fun answer(
        origin: String,
        reason: AutofillDebugLog.FillReason,
        pkg: String?,
        trust: AutofillDebugLog.TrustReason?,
        fields: Int,
        datasets: Int,
        ms: Long,
    ) = emit {
        val from = if (origin == "unlock") "unlock" else "service"
        "answer origin=$from reason=${reason.name} pkg=${pkg(pkg)} trust=${trust?.name ?: "-"} fields=$fields datasets=$datasets ms=$ms"
    }

    fun unlock(result: UnlockResult) = emit { "unlock result=${result.name}" }

    fun trust(result: TrustResult) = emit { "trust result=${result.name}" }

    /** A passkey creation refused because the caller may not speak for the site: the reason and the package only. */
    fun passkeyCreateRefused(pkg: String?, reason: Refusal) = emit { "passkey create refused reason=${reason.name} pkg=${pkg(pkg)}" }

    /** Whether the phone uses andvari for passkeys, as the app last asked: the state's enum name only (ON, OFF, UNKNOWN). */
    fun passkeyProvider(state: String) = emit { "passkey provider=${if (state in PROVIDER_STATES) state else "?"}" }

    private val PROVIDER_STATES = setOf("ON", "OFF", "UNKNOWN")

    fun connected() = emit { "service connected" }

    fun disconnected() = emit { "service disconnected" }

    private inline fun emit(line: () -> String) {
        runCatching { sink(line()) }
    }
}
