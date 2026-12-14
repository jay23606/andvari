package io.silencelen.andvari.core.client.pin

import io.silencelen.andvari.core.client.net.CardCheckRun
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.ORIGIN_STOPPED
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Design §4.4: the device verifies the server's identity card against its pin before any credential goes to it. A
 * request that carries a credential (a bearer, or a route that is not credential-free: the refresh, the logout, a
 * proof) to a pinned origin waits here until the served chain has been judged against the pin in this run or opening
 * ([InstanceTrust.checkedHere]); when it has not, the chain is fetched (a request with no credential) and judged
 * ([InstanceTrust.refresh]) first.
 *
 * - The chain verifies against the pin: the request goes, and every later one of this run without a new check.
 * - A fork: the pin is marked forked by the judge, and nothing is sent to the origin from then on.
 * - Anything else that does not verify (an empty chain, a chain the verifier refuses): nothing that carries a
 *   credential is sent, the pin stays as it is and the session's tokens are kept; the request is answered as no
 *   answer, nothing of it having left the device, so a change waits as it does offline; the next request checks again.
 * - No chain could be fetched: the request is answered as no answer, nothing of it having left the device.
 *
 * The check holds for the life of the trust (a start of the engine, a run of the tool). The engine's own reads of the
 * card beside its syncs and policy probes judge it again, and one that does not verify makes the next request check
 * again; a lock adds no read of its own, so that a stopped copy asks its server nothing more at an opening.
 *
 * A chain the server refused to serve because it is busy or over its limit (a 5xx or a 429 in its own envelope): the
 * request gets that refusal, nothing of it having left, so the person reads what the server said.
 *
 * With [lendRead] (the command-line tool, whose run is short), a read made here that verified stands for the run's
 * next read of the card ([InstanceTrust.lendToNextRead]), so a run reads the card no more often than without this check.
 *
 * An origin with no pin in force is left to the [io.silencelen.andvari.core.client.net.OriginGuard], which stops a
 * forked or damaged one and lets a first pin's own requests through.
 */
class CardFirst(private val lendRead: Boolean = false, private val trust: () -> InstanceTrust) {
    private val lock = Mutex()

    /** Why the last check of each origin let nothing go: the verdict of its card, for the words a host shows. */
    private val refused = HashMap<String, String>()
    private val refusedLock = SynchronizedObject()

    /** The verdict of the last check of [origin] that did not verify ("withheld", a verifier's code), or null. */
    fun refusal(origin: String): String? = synchronized(refusedLock) { refused[origin] }

    /** [client] behind this check. */
    fun guard(client: WireClient): WireClient = client as? Checked ?: Checked(client, this)

    /**
     * True when [origin]'s pin is in force (pinned, its access open) and its card verifies in this run, checked now (a
     * read with no credential) when it was not yet. A forked, damaged or absent pin, or a move not finished, is never
     * verified: [check] leaves those to the origin guard, so it is not asked alone.
     */
    suspend fun verifiedNow(origin: String): Boolean {
        val t = trust()
        fun inForce() = t.pinState(origin) is PinState.Pinned && t.access(origin) == OriginAccess.OPEN
        return inForce() && check(origin) == null && inForce() && t.checkedHere(origin)
    }

    /** Null when a request that carries a credential may go to [origin] now; else the answer it gets, nothing sent. */
    suspend fun check(origin: String): WireResult<Nothing>? {
        val t = trust()
        if (t.pinState(origin) !is PinState.Pinned || t.checkedHere(origin)) return null
        return lock.withLock {
            if (t.pinState(origin) !is PinState.Pinned || t.checkedHere(origin)) return@withLock null
            // The card's read leaves a stopped copy too, here only: the allowed requests behind it need it first.
            val status = withContext(CardCheckRun()) { t.refresh(origin) }
            if (t.checkedHere(origin) || status == CardStatus.Unreachable) synchronized(refusedLock) { refused.remove(origin) }
            if (t.checkedHere(origin)) {
                if (lendRead) t.lendToNextRead(origin, status)
                return@withLock null
            }
            val verdict = when (status) {
                // No card could be read. Where none has verified since this trust was made, nothing yet proves that this is
                // the pinned server answering: marked held for the card too, so a removal's one try waits for a card
                // that verifies. Where one has, this is an offline device as any other.
                CardStatus.Unreachable -> return@withLock t.cardReadRefused(origin)?.takeIf { it.status >= 500 || it.status == 429 }
                    ?: WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true, heldForCard = !t.cardVerifiedThisStart(origin))
                is CardStatus.Fork -> "fork"
                is CardStatus.Withheld -> "withheld"
                is CardStatus.Refused -> status.verdict
                else -> "not_verified"
            }
            synchronized(refusedLock) { refused[origin] = verdict }
            // A fork stops the origin. Anything else is answered as no answer, nothing of it having left: the copy stays
            // usable, a change waits on the device as it does offline, and the next request checks again (§4.6 step 2).
            // Marked held for the card, unlike a card that could not be fetched (above): a caller that would count the
            // request as never sent (a removal's one try) waits for the card instead.
            if (status is CardStatus.Fork) WireResult.Refused(0, WireError(ORIGIN_STOPPED, "the server's identity card does not verify ($verdict): nothing is sent"))
            else WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true, heldForCard = true)
        }
    }

    private class Checked(private val inner: WireClient, private val first: CardFirst) : WireClient {
        override val origin: String get() = inner.origin
        override val stopped: Boolean get() = inner.stopped

        private suspend fun stop(route: WireRoute, authenticated: Boolean): WireResult<Nothing>? =
            if (authenticated || !route.credentialFree) first.check(inner.origin) else null

        override suspend fun <T> call(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = stop(route, authenticated) ?: inner.call(route, pathParams, query, bodyJson, authenticated, decode)

        // A proof is a credential on every route, so the card is checked first whatever the route says.
        override suspend fun <T> callProved(
            route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, proof: String, authenticated: Boolean,
            decode: (String) -> T,
        ): WireResult<T> = first.check(inner.origin) ?: inner.callProved(route, pathParams, query, bodyJson, proof, authenticated, decode)

        override suspend fun <T> callBytes(
            route: WireRoute, pathParams: Map<String, String>, query: String?, body: ByteArray, authenticated: Boolean, decode: (String) -> T,
        ): WireResult<T> = stop(route, authenticated) ?: inner.callBytes(route, pathParams, query, body, authenticated, decode)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean): WireResult<ByteArray> =
            stop(route, authenticated) ?: inner.fetchBytes(route, pathParams, query, authenticated)

        override suspend fun fetchBytes(route: WireRoute, pathParams: Map<String, String>, query: String?, authenticated: Boolean, maxBytes: Long?): WireResult<ByteArray> =
            stop(route, authenticated) ?: inner.fetchBytes(route, pathParams, query, authenticated, maxBytes)
    }
}
