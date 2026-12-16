package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ComparisonResult
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.DeviceLinkScanResult
import io.silencelen.andvari.core.app.InviteResult
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitScanResult
import io.silencelen.andvari.core.app.LinkDeviceEnd
import io.silencelen.andvari.core.app.LinkPasswordResult
import io.silencelen.andvari.core.app.MoveResult
import io.silencelen.andvari.core.app.ProofResult
import io.silencelen.andvari.core.app.QuickEnrolResult
import io.silencelen.andvari.core.app.QuickUnlockResult
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.Trouble
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultLogState

/**
 * What the app says for a result, a trouble or a state that the shared code gives no sentence for. A person never
 * reads a type's name: an outcome is said in the wording page's words, drawn as nothing, or said in the one refusal
 * line. `OutcomeWordsTest` walks every result type of the shared code, so a new result fails until it has words or
 * says nothing.
 */
internal object OutcomeWords {

    /** A trouble any intent can have. */
    fun trouble(t: Trouble, retryAfterSeconds: Int): UiText = when (t) {
        Trouble.STALE -> UiText.ph(Placeholder.TROUBLE_STALE)
        Trouble.UNREACHABLE -> UiText.ph(Placeholder.TROUBLE_UNREACHABLE)
        Trouble.RATE_LIMITED -> counted(retryAfterSeconds.coerceAtLeast(1).toLong(), Placeholder.TROUBLE_RATE_LIMITED, Placeholder.TROUBLE_RATE_LIMITED_ONE)
        Trouble.UPDATE_REQUIRED -> UiText.ph(Placeholder.TROUBLE_UPDATE_REQUIRED)
        Trouble.FAILED -> UiText.ph(Placeholder.TROUBLE_FAILED)
        Trouble.SERVER_STOPPED -> UiText.of(CopyKey.RESTORED_NOT_ASKED)
    }

    /**
     * An intent's own refusal with no sentence of the design's: the wording page's words ([OutcomePageWords]), or null
     * where it has none, so that [UiText.forResult] says the one refusal line. A refusal of another account kept is said
     * by its own line before the result is ([keptAccountWords]); the operator's results are never asked on a phone.
     */
    fun refusal(r: IntentResult): UiText? = (r as? Enum<*>)?.let { e -> OutcomePageWords.words[e]?.let { UiText.Plain(it) } }

    /**
     * Outcomes that are drawn as nothing in place: nothing draws a cancelled prompt; the others move the person to a
     * screen of their own, or come with that screen's own words (the server-changed and the address-mismatch screens,
     * the Trust Gate, a device link's end, the compare screen's line, the new-address card, the sign-up words, the
     * uncompared-codes warning, the deletion's own lines), which say it already.
     */
    val saysNothing: Set<IntentResult> = setOf(
        QuickUnlockResult.CANCELLED,
        QuickEnrolResult.CANCELLED,
        SignInAnswer.LINK_REQUIRED,
        SignInAnswer.TRUST_GATE_FIRST,
        SignInAnswer.SERVER_MOVED,
        LinkPasswordResult.ENDED,
        ProofResult.PROOF_REFUSED_LINK_ENDED,
        ComparisonResult.LINK_FAILED,
        ServerResult.SERVER_CHANGED,
        InviteResult.SERVER_CHANGED,
        DeviceLinkScanResult.SERVER_CHANGED,
        KitScanResult.SERVER_CHANGED,
        DeviceLinkScanResult.OTHER_ADDRESS,
        KitScanResult.OTHER_ADDRESS,
        ServerResult.NOT_TAKING_ACCOUNTS,
        MoveResult.ALREADY_PINNED_THERE,
        VaultActionResult.NEEDS_UNCOMPARED_WARNING,
        DeletionResult.BLOCKED,
        DeletionResult.OUTCOME_UNKNOWN,
    )

    /** How a link of this device to another ended. */
    /**
     * A sentence of the shared code that may carry the server's wait in its slot ({0}: a link refused as one of too many
     * requests): filled with the wait where the server named one, empty where it did not. [tooMany] false: the sentence
     * as it is. Null where there is no sentence.
     */
    fun tooManyLine(sentence: io.silencelen.andvari.core.app.CopyKey?, tooMany: Boolean, retryAfterSeconds: Int): UiText? = when {
        sentence == null -> null
        tooMany -> UiText.of(sentence, waitLength(retryAfterSeconds).shown())
        else -> UiText.of(sentence)
    }

    /**
     * A wait the server named, in seconds, as a length of time a person reads: seconds under a minute, else whole minutes
     * under an hour, else whole hours, each rounded up so a wait is never said shorter than the server asked; "a while"
     * where it named none (0). The one place a wait in seconds becomes words of time.
     */
    fun waitLength(seconds: Int): UiText = when {
        seconds <= 0 -> UiText.ph(Placeholder.WAIT_A_WHILE)
        seconds < 60 -> counted(seconds.toLong(), Placeholder.WAIT_SECONDS, Placeholder.WAIT_ONE_SECOND)
        seconds < 3600 -> counted(((seconds + 59) / 60).toLong(), Placeholder.WAIT_MINUTES, Placeholder.WAIT_ONE_MINUTE)
        else -> counted(((seconds.toLong() + 3599) / 3600), Placeholder.WAIT_HOURS, Placeholder.WAIT_ONE_HOUR)
    }

    /**
     * How a link of this device to another ended: the design's sentence, or the wording page's words of an end that has
     * none. Every end is named here, so a new one does not compile until it has its line.
     */
    fun linkDeviceEnd(e: LinkDeviceEnd, retryAfterSeconds: Int = 0): UiText = when (e) {
        LinkDeviceEnd.EXPIRED,
        LinkDeviceEnd.ALREADY_CLAIMED,
        LinkDeviceEnd.DID_NOT_CHECK_OUT,
        LinkDeviceEnd.NO_ANSWER,
        LinkDeviceEnd.OLD_SEAL,
        LinkDeviceEnd.NEEDS_NEWER_ANDVARI,
        -> OutcomePageWords.words[e]?.let { UiText.Plain(it) } ?: UiText.ph(Placeholder.REFUSAL)
        LinkDeviceEnd.CANCELLED,
        LinkDeviceEnd.WRONG_SERVER,
        LinkDeviceEnd.SERVER_KEYS_NOT_KNOWN_HERE,
        LinkDeviceEnd.ANOTHER_SESSION_KEPT,
        LinkDeviceEnd.IDENTITY_FAULT,
        LinkDeviceEnd.IDENTITY_FAULT_CANNOT_TELL,
        LinkDeviceEnd.OPERATOR_ACCOUNT_HELD,
        LinkDeviceEnd.KEPT_COPY_DAMAGED,
        LinkDeviceEnd.REFUSED_AFTER_CODE,
        LinkDeviceEnd.TOO_MANY,
        -> tooManyLine(e.sentence, e == LinkDeviceEnd.TOO_MANY, retryAfterSeconds) ?: UiText.ph(Placeholder.REFUSAL)
    }

    /**
     * A shared vault's history state: the design's sentence, or the approved words of a state that has none. The row's
     * own lines ([logStateLine]) come first where the row carries more (who removed, who to confirm). Every state is
     * named here, so a new one does not compile until it has its line.
     */
    fun vaultLogState(s: VaultLogState): UiText? = when (s) {
        VaultLogState.VERIFIED -> null
        VaultLogState.FROZEN -> UiText.Plain(Approved.VAULT_HISTORY_FORKED)
        VaultLogState.KEY_MISSING -> UiText.Plain(Approved.VAULT_KEY_MISSING)
        VaultLogState.REMOVED -> UiText.ph(Placeholder.VAULT_REMOVED_UNVERIFIED)
        VaultLogState.NOT_CHECKED_YET,
        VaultLogState.CONNECT_FIRST,
        VaultLogState.CONFIRM_FIRST,
        VaultLogState.LINK_AGAIN,
        VaultLogState.NEEDS_NEWER,
        -> OutcomePageWords.words[s]?.let { UiText.Plain(it) } ?: UiText.ph(Placeholder.REFUSAL)
        VaultLogState.FAILED,
        VaultLogState.WITHHELD,
        VaultLogState.PURGED,
        VaultLogState.KEY_REFUSED,
        VaultLogState.OLD_SEAL,
        -> s.sentence?.let { UiText.of(it) } ?: UiText.ph(Placeholder.REFUSAL)
    }
}
