package io.silencelen.andvari.core.client.account

import io.silencelen.andvari.core.client.onboard.OpenedAccount
import io.silencelen.andvari.core.client.pin.CardStatus
import io.silencelen.andvari.core.client.pin.InstanceTrust
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.trust.InstanceKind
import io.silencelen.andvari.core.trust.OperatorAccept
import io.silencelen.andvari.core.trust.OperatorAcceptFields

/** What the accept step ([OperatorAcceptStep.make]) came to. Nothing is signed on any result but [Made]. */
sealed class OperatorAcceptResult {
    /**
     * The acceptance: [frame] is the whole 0x0D frame, to be passed to the operator as it is (as text, base64url);
     * [fields] is what it names (the position of the card after the verified head, this account, its key, the window).
     */
    class Made internal constructor(val frame: ByteArray, val fields: OperatorAcceptFields) : OperatorAcceptResult()

    /**
     * The served chain did not verify forward from this device's pin to a head this device holds ([status] is the
     * refresh's word: a fork, a withheld chain, a refused card, no answer, an unconfirmed move or kind change).
     */
    data class NotCurrent(val status: CardStatus) : OperatorAcceptResult()

    /** The verified head names this account as the operator already: there is nothing to hand over to it. */
    data object AlreadyOperator : OperatorAcceptResult()

    /**
     * On a public instance, this account owns shared vaults: the server refuses such an account as the new operator
     * (spec 03 section 17.2, `handover_target_invalid`), so no acceptance is made for it.
     */
    data object OwnsSharedVaults : OperatorAcceptResult()
}

/**
 * The accept step (spec 01 section 5.8), run on the incoming account's own device: the account agrees to become the
 * operator at exactly one position of the instance's card chain, and passes the frame to the operator out of band.
 *
 * Trust:
 * - The chain is first refreshed through [InstanceTrust.refresh], the one path that verifies the served chain forward
 *   from this device's pin and moves the pin. Only an ok refresh makes a frame; every other status makes nothing.
 * - The position is the verified head's: `seq` = its `seq` plus one, `prev` = its hash, `instanceId` = the pinned
 *   instance's. No served value that the refresh did not verify becomes a field.
 * - The frame is signed by the account's own Ed25519 key (the key that signed its genesis), naming the account itself
 *   as `operator` and that key as `operatorSignKey`, through the shared [OperatorAccept.sign], which refuses anything
 *   outside the grammar or the window rule.
 * - The window is [WINDOW_MS] from the clock's now, inside the 7 days the statement allows.
 */
object OperatorAcceptStep {
    /** The window the step gives an acceptance: 24 hours. */
    const val WINDOW_MS: Long = 86_400_000L

    /**
     * Make the acceptance of the card after the head of [origin]'s chain, as [trust] verifies it now, for [account] at
     * [clock]'s time. [ownedSharedVaults] is how many shared vaults the account owns, when the caller knows it (null:
     * unknown, and the server's own refusal stands); on a public instance any number above zero makes nothing.
     * A wiped account throws, as every use of its keys does.
     */
    suspend fun make(
        crypto: CryptoProvider,
        account: OpenedAccount,
        trust: InstanceTrust,
        origin: String,
        clock: () -> Long,
        ownedSharedVaults: Long? = null,
    ): OperatorAcceptResult {
        val head = when (val s = trust.refresh(origin)) {
            is CardStatus.Ok -> s.pin
            else -> return OperatorAcceptResult.NotCurrent(s)
        }
        if (head.operator == account.userId) return OperatorAcceptResult.AlreadyOperator
        if (head.kind == InstanceKind.PUBLIC.literal && ownedSharedVaults != null && ownedSharedVaults > 0) return OperatorAcceptResult.OwnsSharedVaults
        val issuedAt = clock()
        val fields = OperatorAcceptFields(
            instanceId = head.instanceId, seq = head.seq + 1, prev = head.hash, operator = account.userId,
            operatorSignKey = account.signingKeyB64(), issuedAt = issuedAt, expiresAt = issuedAt + WINDOW_MS,
        )
        val frame = account.signing.use { OperatorAccept.sign(crypto, it, fields) }
        return OperatorAcceptResult.Made(frame, fields)
    }
}
