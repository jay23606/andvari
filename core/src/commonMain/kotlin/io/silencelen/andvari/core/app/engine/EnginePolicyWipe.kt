package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.CopyLine
import io.silencelen.andvari.core.app.PolicyWipeNotice
import io.silencelen.andvari.core.app.content.PolicyRemovalWait
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.CopyDeletion
import io.silencelen.andvari.core.client.items.ItemEngine
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemResult
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.items.ItemTransport
import io.silencelen.andvari.core.client.items.WireItemTransport
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.OriginAccess
import io.silencelen.andvari.core.client.session.KeptPolicy
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.crypto.KeysGoneException
import io.silencelen.andvari.core.model.wire.ItemUpload
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationStatus
import io.silencelen.andvari.core.model.wire.WireErrors
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One lock that every wipe of a copy on this device takes (a sign-out, forgetting the server, an account deletion, the
 * switch that keeps data on the device turned off, the settling at a start, the policy's run). One account is open at a
 * time on a device, so one lock serves every copy. The policy's run [hold]s it for its whole length; a wipe that cannot
 * wait (it is not suspending) takes it [now] when it is free, and otherwise is made by the holder as it lets go, so it
 * never removes a copy under a run that is counting it. A sign-out waits for it ([idle]) before it starts.
 */
internal class WipeLock {
    private val mutex = Mutex()
    private val after = ArrayList<() -> Unit>()

    /** True while a run holds the lock. */
    val held: Boolean get() = mutex.isLocked

    /** [body] under the lock: at once when it is free, else when the holder lets go (before anyone else takes it). */
    fun now(body: () -> Unit) {
        if (!mutex.tryLock()) {
            after += body
            return
        }
        try {
            body()
        } finally {
            release()
        }
    }

    /** [body] holding the lock for its whole length. */
    suspend fun <T> hold(body: suspend () -> T): T {
        mutex.lock()
        try {
            return body()
        } finally {
            release()
        }
    }

    /** Wait until no run holds the lock. */
    suspend fun idle() {
        mutex.lock()
        release()
    }

    private fun release() {
        try {
            while (after.isNotEmpty()) {
                val b = after.removeAt(0)
                try {
                    b()
                } catch (e: Exception) {
                    // A wipe that failed is the caller's own to say; the lock is let go all the same.
                }
            }
        } finally {
            mutex.unlock()
        }
    }
}

/**
 * The server's policy forbids the offline copy (it tries once to send what waits, then wipes as
 * specified and says afterwards how many could not be sent). The road, from the reading to the notice:
 *
 * 1. Every road that records a policy calls [recorded] ([io.silencelen.andvari.core.client.session.KeptPolicies.onRecorded]).
 *    A forbidding policy sets the mark that a wipe is owed for each copy of that server this device may hold; a policy
 *    that allows ends the marks not yet made (the copy is used again). Nothing is removed there.
 * 2. A composition over an owed copy opens it as it is, halted: nothing new is taken in and a change is refused with its
 *    own line ([EngineVault.wipeOwed]); nothing is synced or pulled.
 * 3. The run ([run]), once per copy at a time under the [lock]: its first request reads the server's rules anew, and
 *    with no answer nothing is sent or removed (the wipe stays owed); then the count is taken from the copy (a part that
 *    cannot be read is "cannot tell"); one pass through what waits with the kept session of the copy's own account,
 *    checked at each request, [wholeMs] for the whole and [requestMs] for each request; the outcomes per change.
 * 4. The count is kept with the mark; then the wipe; the mark ends only once the copy is gone ([PolicyWipeMarks]), and
 *    the notice waits for the person ([notice], [dismiss]).
 */
internal class EnginePolicyWipe(private val app: EngineAppApi) {
    val lock = WipeLock()

    /** The whole attempt's limit and each request's (sixty and thirty seconds; tests shorten them). */
    var wholeMs = 60_000L
    var requestMs = 30_000L

    /** The run in progress, if any (tests wait for it). */
    var running: Job? = null
        private set

    /** The read at a start or an opening that a counted copy's wipe waits for, if any (tests wait for it). */
    var counting: Job? = null
        private set

    private val marks: PolicyWipeMarks get() = PolicyWipeMarks(app.engine.state)

    /** The marks' writes, under one short lock: a policy is recorded on whichever thread read it, the rest on main. */
    private val marksLock = kotlinx.atomicfu.locks.SynchronizedObject()
    private fun <T> marking(body: PolicyWipeMarks.() -> T): T = kotlinx.atomicfu.locks.synchronized(marksLock) { marks.body() }

    /**
     * Per account, as (origin, user id): the kept moves and own departures that were there when this process's start put
     * the wipe of a copy counted earlier aside to wait for the server's answer. That wipe takes only those; what an
     * opening beside the counted copy began since stays. Held under [marksLock]; gone once that mark ends or is counted
     * again.
     */
    private val countedAtStart = HashMap<Pair<String, String>, CountedRecords>()

    private fun forgetCountedAtStart(origin: String, userId: String) {
        kotlinx.atomicfu.locks.synchronized(marksLock) { countedAtStart.remove(origin to userId) }
    }

    /**
     * The own departure from [vaultId] of the account was answered and forgotten since this process's start: a record
     * of it noted later is not the one counted, and the wipe that waits leaves it.
     */
    fun departureSinceStart(origin: String, userId: String, vaultId: String) {
        kotlinx.atomicfu.locks.synchronized(marksLock) {
            val r = countedAtStart[origin to userId]
            if (r != null && vaultId in r.departures) {
                countedAtStart[origin to userId] = CountedRecords(r.moves, r.notes, r.departures - vaultId, r.legacyDepartures)
            }
        }
    }

    /** A wipe is owed for this copy and its run has not counted it yet: a composition opens it halted for the run. */
    fun owed(origin: String, userId: String): Boolean = marks.mark(origin, userId)?.let { it.count == null } == true

    /**
     * A wipe is owed for this copy, counted or not: from the policy's record until the copy is gone and its count taken
     * ([io.silencelen.andvari.core.app.AppSnapshot.policyWipeOwed]). A store that throws on the read says false here (the
     * snapshot is never left unpublished); the run itself reads the same record and stops on it.
     */
    fun marked(origin: String, userId: String): Boolean = runCatching { marks.mark(origin, userId) != null }.getOrDefault(false)

    /** The copy was counted and its wipe was not made yet: it is never opened again. */
    fun counted(origin: String, userId: String): Boolean = marks.mark(origin, userId)?.count != null

    /**
     * Step 1: a policy was recorded for [origin], by whichever read, on the thread that read it. The marks are written
     * here at once (a process that ends after the record keeps them); only the start of the run hops to the main thread.
     */
    fun recorded(origin: String, kept: KeptPolicy, couldHoldCopy: Boolean) {
        if (kept.offlineCacheAllowed) {
            // Lifted: what was owed and not made ends; the copy is used again. A notice of a copy already gone stays.
            marking { for (mark in marks().filter { it.origin == origin }) end(mark.origin, mark.userId) }
            // The snapshot's answer whether a removal is owed follows the record at once. The open vault closed for a
            // removal that no run is making opens again ([openLifted]); a run that is active meets the lift itself.
            app.scope.launch {
                if (running?.isActive != true) app.vault?.let { openLifted(origin, it.userId) }
                app.publish()
            }
            return
        }
        // Owed before the record already ([beforeRecord]); again here, which changes nothing then.
        if (couldHoldCopy) oweHeld(origin, kept.lastJumpRev)
        // The open vault of such a copy is closed to new changes at once, and the run starts. Not on the run's own read:
        // a run that ends with the removal still owed would start the next one at once, and that one would read again,
        // without an end; such a removal waits for the next start, opening or record from elsewhere.
        val own = ownRead
        app.scope.launch {
            if (!own) startIfOwed()
            app.publish()
        }
    }

    /**
     * A rule that forbids copies is about to be recorded for [origin], over one kept before that allowed a copy (or could
     * not be read): the wipe of each copy this device may hold there is owed first, before the record (the mark is
     * written before the step it guards). A stop between the two then leaves the copy at rest owed, never at rest under a
     * forbidding rule with nothing owed. [lastJump]: the number of the server's last jump the rule carries.
     */
    fun beforeRecord(origin: String, forbids: Boolean, lastJump: Long?, couldHoldCopy: Boolean) {
        if (forbids && couldHoldCopy) oweHeld(origin, lastJump)
    }

    /**
     * The wipe is owed for each copy at [origin] this device may hold. A copy can be at rest here only where the policy
     * kept before allowed one (or could not be read) and the platform consents to keeping one: anywhere else there is
     * nothing at rest to wipe. The jump first: a copy that meets it in the rules' own number [lastJump] stops and owes
     * nothing; one whose cursor cannot be read is left as it is.
     */
    private fun oweHeld(origin: String, lastJump: Long?) {
        if (!app.engine.keepsAtRest()) return
        val held = app.heldCopies().filter { it.first == origin }.associateWith { (o, u) -> jumpFirst(o, u, lastJump) }
        marking {
            for ((copy, met) in held) when (met) {
                JumpFirst.NOT_ABOVE -> owe(copy.first, copy.second)
                JumpFirst.STOPPED -> end(copy.first, copy.second)
                JumpFirst.CANNOT_TELL -> {}
            }
        }
    }

    /**
     * The origins whose rules wait for their card to verify: a rule against copies read while it did not
     * ([io.silencelen.andvari.core.client.session.KeptPolicies.fetch] kept nothing), or a run whose one try the card held
     * back ([runOver]). Held under [marksLock], in memory only: a new start reads the rules and the card anew.
     */
    private val waitingForCard = HashSet<String>()

    /** The rules of [origin] wait for its card: they are read again once it verifies ([cardVerified]). */
    fun waitForCard(origin: String) {
        kotlinx.atomicfu.locks.synchronized(marksLock) { waitingForCard += origin }
    }

    /** Runs at a held try just before its rules wait for the card ([runOver]); tests land a verify there with it. */
    internal var beforeWaiting: (suspend (origin: String) -> Unit)? = null

    /** An origin whose card verified while its held run went to wait: taken up when that run ends ([startIfOwed]). */
    @kotlin.concurrent.Volatile
    private var retakeFor: String? = null

    /**
     * [origin]'s card read again now, within one request's limit: true only when it verifies against a pin in force. Every
     * read that does not verify makes the next verify a new one, so what waits for the card is told of it ([cardVerified]).
     * Used right before a count ([runOver]) and by the completion of a counted copy ([countedRead]).
     */
    private suspend fun cardVerifiesNow(origin: String): Boolean {
        if (pinOutOfForce(origin)) return false
        withTimeoutOrNull(requestMs) { app.trust.refresh(origin) } ?: return false
        return !pinOutOfForce(origin) && app.trust.checkedHere(origin)
    }

    /**
     * True when [origin]'s pin is not in force now (a fork recorded, a damaged pin, a move not finished): its card does
     * not verify, as with a withheld one, so a removal's try that meets it waits for the card ([runOver]) instead of
     * counting what it could not send.
     */
    private fun pinOutOfForce(origin: String): Boolean = app.trust.access(origin) != OriginAccess.OPEN

    /**
     * [origin]'s card verified after it had not, on the thread that read it. Where its rules waited for the card they are
     * read again now, once: that read keeps what the server says ([recorded]), so a rule that still forbids the copy owes
     * its removal and starts the run, and one that allows it ends what was owed. Only the card's verify takes this up,
     * never a timer, so a card that keeps failing makes no loop; a read with no answer leaves it to the next opening.
     */
    fun cardVerified(origin: String) {
        val waited = kotlinx.atomicfu.locks.synchronized(marksLock) { waitingForCard.remove(origin) }
        if (!waited) return
        app.scope.launch {
            app.policies.fetch(app.clientFor(origin), app.engine.clock())
            // A copy counted earlier whose removal waited for the card: the read of the rules that completes it, now.
            if (marks.marks().any { it.origin == origin && it.count != null }) atStart()
            app.publish()
        }
    }

    /** True while the run's own read of the rules is out ([run]): the record it makes starts no run ([recorded]). */
    @kotlin.concurrent.Volatile
    private var ownRead = false

    /** At an opening and after a policy was recorded: the run for the open account's copy, when its wipe is owed. */
    fun startIfOwed() {
        if (running?.isActive == true) return
        val s = app.keeper.session ?: return
        if (!owed(s.origin, s.userId)) return
        val v = app.vault?.takeIf { !it.closed && it.origin == s.origin && it.userId == s.userId }
        // A copy stopped at a jump of the server's change counter: the policy waits for its sign-out (the operator's rule waits for the sign-out).
        // Nothing of it is sent, closed or removed.
        if (v != null && v.keptAtRest && v.items.stoppedAtJump) return
        if (app.phase == AppPhase.UNLOCKED) {
            // Not composed yet (a copy kept closed for a policy that could not be read): its composition starts the run.
            if (v == null) return
            // The open vault over this copy takes nothing new from now on (a vault held in memory is not the copy at rest).
            if (v.keptAtRest && !v.wipeOwed) v.closeForWipe()
        } else if (!s.endedByServer) {
            // Locked: the next opening runs it. A session its server ended sends nothing, so its wipe needs no opening.
            return
        }
        val job = app.scope.launch { run(s.origin, s.userId) }
        running = job
        // A run that returned because another opening took the account hands the removal to that opening once it has
        // ended. Only a new opening is handed anything, so a run that ends owing for any other reason starts none.
        job.invokeOnCompletion {
            retakeFor?.let { o ->
                retakeFor = null
                cardVerified(o)
            }
            if (!handOver) return@invokeOnCompletion
            handOver = false
            val from = handOverFrom
            handOverFrom = null
            app.scope.launch { if (app.vault.let { it != null && it !== from }) startIfOwed() }
        }
    }

    /** True when a run returned because another opening took the account ([run]): it hands the removal on. */
    @kotlin.concurrent.Volatile
    private var handOver = false

    /** The vault of the opening that run ran for; null for a run that started with no opening. */
    @kotlin.concurrent.Volatile
    private var handOverFrom: EngineVault? = null

    /** What the run read from the copy before anything was sent or removed. */
    private class Read(
        val pending: List<io.silencelen.andvari.core.model.Mutation>, val notSendable: Int, val cannotTell: Boolean, val unopened: Boolean, val moves: Int,
        val kept: List<io.silencelen.andvari.core.app.content.ContentController.KeptChange>,
        /** Plans of a move or a copy into another vault kept to finish: each one change that may or may not have arrived. */
        val keptPlans: Int,
        /** The item engine's push that was out when the run began (the opening's own sync, say): its rows are its own. */
        val out: io.silencelen.andvari.core.client.items.ItemEngine.Outbound?,
        /** The open content over the copy, if any. */
        val content: io.silencelen.andvari.core.app.content.EngineVaultContent?,
        /** The queued puts made over a row that carries the conflict flag ([ItemEngine.overFlaggedRow]), by change id. */
        val flagged: Set<String>,
        /** The kept saves' puts made over such a row, by change id. */
        val keptFlagged: Set<String>,
        /** The item engine of the vault open over the copy, which seals such a put again above what the run read; if any. */
        val items: ItemEngine?,
        /**
         * The copies of a newer version the copy held that wait ([ItemEngine.heldCopiesWaiting]), by the source's id (the
         * mark id of its held version, as [ItemEngine.HeldRemovalTally] counts them): each runs once in the pass,
         * and one the pass does not land is a change not sent, or one that may have arrived where its put got no answer.
         */
        val held: Set<String>,
        /** The item engine whose cache is the copy, which runs those copies ([ItemEngine.runHeldBeforeRemoval]); if any. */
        val heldBy: ItemEngine?,
    )

    /** Step 3 and 4. */
    /** The copy this run found not stopped, while the run holds the lock ([runningOver]). */
    private var runningNotStopped: Pair<String, String>? = null

    /**
     * True while this run, which found the copy of [userId] at [origin] not stopped, holds the lock: its own sends are
     * not held by the rule of a stopped copy ([EngineAppApi.copyStopOf]).
     */
    fun runningOver(origin: String, userId: String): Boolean = lock.held && runningNotStopped == (origin to userId)

    private suspend fun run(origin: String, userId: String) = lock.hold {
        // Nothing owed when the run begins: a rule lifted since it was started opens the vault closed for it ([openLifted]).
        if (!owed(origin, userId)) {
            openLifted(origin, userId)
            return@hold
        }
        // A stopped copy waits for its sign-out: no attempt, no count, no wipe, no notice ([startIfOwed]). A copy whose
        // stop cannot be read may be a stopped one: it is left as it is, and the removal stays owed for the next try.
        if (stopLeaves(origin, userId)) return@hold
        runningNotStopped = origin to userId
        waitsFor(origin, userId, PolicyRemovalWait.RUNNING)
        try {
            // The run's first request reads the server's rules (and the number of its last jump) anew: the number kept
            // with the rules that owed this run may come from before the server was put back from a backup. Nothing is
            // sent and nothing is removed until this read is answered.
            val at = app.vault
            // No answer within one request's limit: null (a sign-out that waits for the lock waits no longer). A record the
            // store refuses throws here, as at every read of the rules, before anything is sent.
            val fresh = withTimeoutOrNull(requestMs) {
                ownRead = true
                try {
                    app.policies.fetch(app.clientFor(origin), app.engine.clock())
                } finally {
                    ownRead = false
                }
            }
            // The answer may have lifted the rule, or stopped the copy, as it was recorded; a stop that cannot be read now
            // leaves the copy as well. Nothing owed any more opens the vault closed for this removal again ([openLifted]).
            if (!owed(origin, userId)) {
                openLifted(origin, userId)
                return@hold
            }
            if (stopLeaves(origin, userId)) return@hold
            // Locked, or opened again, while the read was out: the opening that holds the account now, if it is another
            // one, takes the removal up once this run has ended ([startIfOwed]); a lock waits for the next opening (a
            // session its server ended needs no opening).
            if (fresh != null && !sameOpening(at)) {
                handOverFrom = at
                handOver = true
                return@hold
            }
            // The jump first: by the number this read answered; with no answer, by the number kept (it can stop the copy,
            // never remove it). With no answer, or a jump that cannot be told, the removal waits unchecked.
            when (jumpFirst(origin, userId, if (fresh != null) fresh.lastJumpRev else app.policies.get(origin)?.lastJumpRev)) {
                JumpFirst.NOT_ABOVE -> if (fresh == null) {
                    waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
                    return@hold
                }
                JumpFirst.STOPPED -> {
                    marking { end(origin, userId) }
                    app.publish()
                    return@hold
                }
                JumpFirst.CANNOT_TELL -> {
                    waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
                    return@hold
                }
            }
            runOver(origin, userId)
        } finally {
            runningNotStopped = null
        }
    }

    /**
     * True when the copy's stop leaves it as it is: stopped (it waits for its sign-out, no line speaks of a removal), or
     * not readable, where the removal waits unchecked until the next try.
     */
    private fun stopLeaves(origin: String, userId: String): Boolean {
        val stop = app.copyStopRead(origin, userId)
        if (stop == null) waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
        return stop != false
    }

    /** The open vault closed for the removal of [userId]'s copy at [origin] waits for [why] from now ([EngineVault.wipeWait]). */
    private fun waitsFor(origin: String, userId: String, why: PolicyRemovalWait) {
        app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.wipeOwed }?.wipeWaits(why)
    }

    /**
     * Nothing is owed for the copy of [userId] at [origin] any more, before anything was sent or removed (the rule was
     * lifted, read by the run or by another read while no run is active): the open vault that was closed for this
     * removal is composed again over the same copy at rest, as when the rule is lifted during the attempt. The
     * composition is the true form: the closed vault's item engine stays halted, rings no bell and keeps its records for
     * the removal, so only a new one takes changes, syncs and keeps them as under any rule that allows the copy.
     *
     * Its callers call it only where nothing is owed. It takes only the open vault of this account that is closed for the
     * removal over its copy at rest (a copy that stopped at a jump is no longer closed for one, and a counted copy is never
     * kept at rest again), and composes only where the copy's mark, read at rest as the composition reads it, says "not
     * stopped", and where the jump served with the rules kept is not above the copy's cursor. A mark that says stopped or
     * cannot be read leaves the vault as it is; a jump above the cursor stops the copy, as at every read of the rules that
     * forbid copies, and one that cannot be told leaves it as it is: nothing of such a copy is sent. Once composed, the
     * vault is no longer closed for a removal, so a second caller for the same lift composes nothing.
     */
    private fun openLifted(origin: String, userId: String) {
        app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.keptAtRest && it.wipeOwed } ?: return
        if (runCatching { app.engine.cacheFiles?.stopMarked(EngineVault.cacheName(app, origin, userId), userId) }.getOrNull() != false) return
        if (jumpFirst(origin, userId, app.policies.get(origin)?.lastJumpRev) != JumpFirst.NOT_ABOVE) return
        val fault = app.closeVaultForWipe()
        app.afterClose({ fault }) {
            app.reopenAfterWipe()
            app.publish()
        }
    }

    /** The opening the run began in is still the one: the same vault open, unlocked; or a session its server ended. */
    private fun sameOpening(at: EngineVault?): Boolean {
        if (app.keeper.session?.endedByServer == true) return true
        return app.phase == AppPhase.UNLOCKED && at != null && app.vault === at && !at.closed
    }

    /**
     * The copy of [userId] at [origin] as the run reads it: the vault open over it, or else its file, opened for [block]
     * and closed after it. Null where there is none or it cannot be read.
     */
    private fun <T> withCopy(origin: String, userId: String, block: (VaultCache) -> T): T? {
        val v = app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.keptAtRest }
        if (v != null) return runCatching { block(v.copyForRun()) }.getOrNull()
        val files = app.engine.cacheFiles ?: return null
        val cache = runCatching { files.open(EngineVault.cacheName(app, origin, userId), userId) }.getOrNull() ?: return null
        try {
            return runCatching { block(cache) }.getOrNull()
        } finally {
            runCatching { cache.close() }
        }
    }

    /**
     * Learn before the removal (spec 02 section 10.6): one read of what the server serves this account now, within one
     * request's limit, asked only where the copy keeps a shared vault the server has not taken away yet. A vault the
     * answer names as no longer served is marked taken away in the copy, as the opening's own pull marks it: the
     * removal keeps it as a held copy, and its changes are not sent. Nothing else of the answer is taken; an answer that
     * names none leaves the copy as it is.
     *
     * True when the removal may go on: nothing needed asking, or the answer was a verified delta. A throw, a refusal (a
     * 410 among them), no answer within the limit, or a full answer (it names no vault taken away, so it cannot say which
     * were) learns nothing: false, and the removal HOLDS, owed and sealed, for the next try. So does a copy that cannot
     * be read (it cannot tell whether a shared vault needs asking), and a shared vault that needs asking where no session
     * of the account is kept or the server is stopped here (no answer can be had).
     *
     * A session its server ended takes the road of the server's end: the held copies are carried first and kept, and
     * nothing is asked. Internal for its own test, which calls it as it is.
     */
    internal suspend fun learnTakenAway(origin: String, userId: String): Boolean {
        if (app.keeper.session?.let { it.origin == origin && it.userId == userId && it.endedByServer } == true) return true
        // A platform with no copy at rest has nothing to read and nothing to ask about.
        if (app.engine.cacheFiles == null && app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.keptAtRest } == null) return true
        // The cursor to ask from, where a shared vault the server has not taken away yet needs asking; none where nothing does.
        val asks = withCopy(origin, userId) { c ->
            val shared = c.vaults().filter { it.type != PERSONAL }.map { it.vaultId }
            listOfNotNull(if (shared.isNotEmpty() && (shared - EngineHeldStore.takenAway(c).toSet()).isNotEmpty()) c.cursorRead() ?: 0L else null)
        } ?: return false
        val since = asks.firstOrNull() ?: return true
        if (!app.sessionOf(origin, userId) || app.serverStoppedFor(origin)) return false
        val answer = try {
            withTimeoutOrNull(requestMs) { WireItemTransport(app.clientFor(origin), null).pull(since) }
        } catch (c: kotlin.coroutines.cancellation.CancellationException) {
            throw c
        } catch (e: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        val delta = (answer as? WireResult.Ok)?.value?.takeIf { !it.full } ?: return false
        val gone = delta.removedGrants.toSet()
        if (gone.isEmpty()) return true
        // Marked in the copy, or the removal holds: a vault named taken away that the copy does not keep so is not kept.
        return withCopy(origin, userId) { c ->
            for (v in c.vaults()) if (v.type != PERSONAL && v.vaultId in gone) c.setClientState(ItemStore.TAKEN_AWAY_PREFIX + v.vaultId, "1")
            true
        } == true
    }

    private suspend fun runOver(origin: String, userId: String) {
        // Learn before delete: with no verified answer nothing is sent or removed; the wipe stays owed, the copy sealed.
        if (!learnTakenAway(origin, userId)) {
            waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
            app.publish()
            return
        }
        val read = readCopy(origin, userId)
        // A copy that cannot be opened for the count: what waits in it cannot be told, sent or carried, so nothing of it may
        // go. The removal holds (owed, the copy sealed) and is tried again, as where the carry cannot open it below.
        if (read.unopened) {
            waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
            app.publish()
            return
        }
        var sent = 0
        var unsure = 0
        var notSent = read.notSendable
        // Who sends what, from the moment the policy is recorded: the item engine is halted then, so it sends nothing more.
        // A push of its that was already out keeps its rows until it ends: answered (taken or refused), they are counted by
        // that answer and not sent again; ended without an answer, or not answered within one request's limit, they still
        // wait and get this run's one try with the rest, in the queue's order (the server takes a change once). A push the
        // halt stopped before it left gives its rows back to this run. Every other row that waits is this run's own.
        val out = read.out
        val outRows = if (out == null) emptyList() else read.pending.filter { it.mutationId in out.mutationIds }
        var rows = if (outRows.isEmpty()) read.pending else read.pending.filter { it.mutationId !in out!!.mutationIds }
        // The request out is waited for (its rows not judged yet).
        var outOpen = outRows.isNotEmpty()
        // Rows whose earlier request ended without an answer: it may have arrived, so such a row is "not sent" only where
        // the server answered, for that row, that it did not take it; anything else not seen taken may or may not have.
        val doubtful = HashSet<String>()
        fun notTaken(ms: List<io.silencelen.andvari.core.model.Mutation>) {
            for (m in ms) if (m.mutationId in doubtful) unsure++ else notSent++
        }
        var reached = 0
        var inFlight = 0
        // The pass ended before what remains (no answer, a refusal that is not of the changes as sent, an ended session).
        var stopped = false
        val kept = read.kept
        var keptReached = 0
        var keptInFlight = false
        // A request the check of the server's card held back on this device (a card served that does not verify, or no
        // card read while none has verified since this start), or one that met a pin no longer in force: not a change lost
        // but a try not made. The run then ends with nothing counted or removed, and waits for the card.
        var heldForCard = false
        // The card does not verify at this moment: its pin not in force (forked, damaged, a move not finished), or a card
        // served that does not verify read since it last verified (the card check's own record and the engine's reads; no
        // request is made here), even when a later read got no answer. A card that was only unreadable in this run, after
        // one verified in it, is not this; the count is then held by the card's read right before it, as below.
        fun cardNotVerifiedNow(): Boolean = pinOutOfForce(origin) || app.keeper.cardHeldNow(origin)
        // An answer that met a card that does not verify at the try: held back by the card check; refused because the pin
        // left force (the check's own fork refusal, or a fork, damage or move found meanwhile); or a try that ended with no
        // answer for its changes (none, the request's limit, or a 401 whose one refresh did not get the session renewed)
        // while the card no longer verifies. Either way the try is not counted, and it waits for the card as one held back
        // does; the server takes a change once, so the try made again later sends nothing twice.
        fun cardHeld(answer: WireResult<*>?): Boolean = when {
            answer is WireResult.NoAnswer && answer.heldForCard -> true
            answer is WireResult.Refused -> pinOutOfForce(origin) || (answer.status == 401 && cardNotVerifiedNow())
            answer == null || answer is WireResult.NoAnswer -> cardNotVerifiedNow()
            else -> false
        }
        // Nothing more may go: the session ended, or the server is stopped here. A pin that left force meanwhile (a fork,
        // a damaged pin, a move not finished) holds the try back instead of ending it.
        fun cannotGoOn(): Boolean {
            if (app.sessionOf(origin, userId) && !app.serverStoppedFor(origin)) return false
            if (pinOutOfForce(origin)) heldForCard = true
            return true
        }
        val transport = WireItemTransport(app.clientFor(origin), null)
        // A put over a row that carries the conflict flag goes only above its item's archived versions (spec 02 section 3):
        // one read of them per item, on this pass's own transport and under its session and card checks. The highest
        // counter among them that opens here, or null where the read failed or did not decode, or no engine is open over
        // the copy to seal such a put again; a read the card held back, or one the session no longer allows, ends the pass
        // as a push would.
        val tops = HashMap<String, Long?>()
        suspend fun archivedTop(itemId: String, vaultId: String): Long? {
            if (tops.containsKey(itemId)) return tops[itemId]
            val items = read.items
            if (items == null) {
                tops[itemId] = null
                return null
            }
            if (cannotGoOn()) {
                stopped = true
                return null
            }
            val answer = withTimeoutOrNull(requestMs) { transport.versions(itemId) }
            currentCoroutineContext().ensureActive()
            if (cardHeld(answer)) {
                heldForCard = true
                stopped = true
                return null
            }
            val versions = (answer as? WireResult.Ok)?.value
            val top = if (versions == null) null else runCatching { items.archivedTopOf(itemId, vaultId, versions) }.getOrNull()
            tops[itemId] = top
            return top
        }
        // The queued puts sealed again above what the run read, by change id: each goes in place of the one queued.
        val aboveTop = HashMap<String, io.silencelen.andvari.core.model.wire.Mutation>()
        // The copies of a newer version the copy held that wait: each runs once, after the kept saves, through the engine
        // whose cache is the copy, on this pass's own transport. Each request of theirs is checked as every request of the
        // pass is: none once the pass ended or may not go on, each within one request's limit, the first that gets no
        // answer ends the pass, and one the card held back ends it as a push would. A refusal is the copy's own run's to
        // judge, as at any sync. What landed, or was given up for a reason of its own, is in [heldTally]. A copy's put
        // that left and got no answer, or was still out when the whole limit struck, may have arrived (R11): that copy is
        // kept in [heldMayHaveArrived], by its source's id ([ItemEngine.HeldRemovalTally.sourceOf]).
        val heldTally = ItemEngine.HeldRemovalTally()
        var heldInFlight = false
        var heldPutsOut: List<String> = emptyList()
        val heldMayHaveArrived = LinkedHashSet<String>()
        suspend fun <T> checked(copies: List<String> = emptyList(), call: suspend () -> WireResult<T>): WireResult<T> {
            if (stopped || cannotGoOn()) {
                stopped = true
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT, neverLeft = true)
            }
            heldInFlight = true
            heldPutsOut = copies
            val answer = withTimeoutOrNull(requestMs) { call() }
            currentCoroutineContext().ensureActive()
            heldInFlight = false
            heldPutsOut = emptyList()
            if (cardHeld(answer)) {
                heldForCard = true
                stopped = true
            }
            if (answer == null || (answer is WireResult.NoAnswer && !answer.neverLeft)) heldMayHaveArrived += copies
            if (answer == null || answer is WireResult.NoAnswer) stopped = true
            return answer ?: WireResult.NoAnswer(NoAnswerKind.TIMEOUT)
        }
        val heldTransport = object : ItemTransport by transport {
            override suspend fun push(mutations: List<io.silencelen.andvari.core.model.wire.Mutation>) =
                checked(mutations.mapNotNull { heldTally.sourceOf[it.itemId] }) { transport.push(mutations) }
            override suspend fun uploadAttachment(attachmentId: String, itemId: String, vaultId: String, body: ByteArray) =
                checked { transport.uploadAttachment(attachmentId, itemId, vaultId, body) }
            override suspend fun downloadAttachment(attachmentId: String, expectedBytes: Long) = checked { transport.downloadAttachment(attachmentId, expectedBytes) }
        }
        withTimeoutOrNull(wholeMs) {
            if (outOpen) {
                // The request out comes first in the pass: its answer, as the engine settled it, within one request's limit.
                val answer = withTimeoutOrNull(requestMs) { out!!.await() }
                currentCoroutineContext().ensureActive()
                outOpen = false
                when {
                    // Refused at a fork of the card: its rows were not sent, and the try waits for the card.
                    answer is WireResult.Refused && cardHeld(answer) -> {
                        heldForCard = true
                        stopped = true
                    }
                    // It never left: its rows are this run's own, in order.
                    answer is WireResult.NoAnswer && answer.neverLeft -> rows = read.pending
                    // Out, and no answer in time (or it ended without one): its rows get this run's one try, in order.
                    answer == null || answer is WireResult.NoAnswer -> {
                        rows = read.pending
                        outRows.mapTo(doubtful) { it.mutationId }
                    }
                    answer is WireResult.Refused -> {
                        notSent += outRows.size
                        if (answer.status != 400 && answer.status != 413) stopped = true
                    }
                    answer is WireResult.Ok -> {
                        val byId = answer.value.results.associateBy { it.mutationId }
                        for (m in outRows) if (taken(m.op, byId[m.mutationId])) sent++ else notSent++
                    }
                }
            }
            // Each queued put over a row that carries the conflict flag goes above its item's archived versions, sealed again
            // above them under its own change id. One whose versions cannot be read, or that cannot be sealed again, is not
            // sent, and is counted as a row not sent is; the pass goes on with the rest.
            if (!stopped && read.flagged.isNotEmpty()) {
                val going = ArrayList<io.silencelen.andvari.core.model.Mutation>(rows.size)
                for ((i, m) in rows.withIndex()) {
                    if (m.mutationId !in read.flagged) {
                        going += m
                        continue
                    }
                    val top = archivedTop(m.itemId, m.vaultId)
                    if (stopped) {
                        going += rows.subList(i, rows.size)
                        break
                    }
                    val above = if (top == null) null else sealedAbove(read.items, m, top)
                    if (above == null) {
                        notTaken(listOf(m))
                    } else {
                        aboveTop[m.mutationId] = above
                        going += m
                    }
                }
                rows = going
            }
            while (!stopped && reached < rows.size) {
                // Each request with the kept session of this copy's own account, checked now: an ended one sends nothing
                // more. So is whether the server is stopped here (a fork another call found meanwhile stops the pass).
                if (cannotGoOn()) {
                    stopped = true
                    break
                }
                val chunk = rows.subList(reached, minOf(rows.size, reached + BATCH))
                inFlight = chunk.size
                val answer = withTimeoutOrNull(requestMs) { transport.push(chunk.map { aboveTop[it.mutationId] ?: it.wire() }) }
                // The app interface closed meanwhile (the process ends): nothing is counted or removed; the mark stays,
                // and the next opening runs the attempt again from the start (a transport may answer a cancel as no answer).
                currentCoroutineContext().ensureActive()
                inFlight = 0
                reached += chunk.size
                if (cardHeld(answer)) {
                    heldForCard = true
                    stopped = true
                    break
                }
                if (answer is WireResult.NoAnswer && answer.neverLeft) {
                    // The request never left this device (no connection was made): not sent, and the pass ends.
                    notTaken(chunk)
                    stopped = true
                    break
                }
                when (answer) {
                    null, is WireResult.NoAnswer -> {
                        // Sent, no answer in time: neither sent nor lost. The run ends at the first such request.
                        unsure += chunk.size
                        stopped = true
                        break
                    }
                    is WireResult.Refused -> {
                        notTaken(chunk)
                        // A batch the server refused as sent (400, 413) is not tried again; any other refusal ends the run.
                        if (answer.status != 400 && answer.status != 413) {
                            stopped = true
                            break
                        }
                    }
                    is WireResult.Ok -> {
                        val byId = answer.value.results.associateBy { it.mutationId }
                        for (m in chunk) if (taken(m.op, byId[m.mutationId])) sent++ else notSent++
                    }
                }
            }
            // Then each kept save, as one more change of the same pass: its files first, then its item. One that cannot
            // be sent as it was made is not sent; a refusal of it as sent goes on to the next; anything else ends the pass.
            while (!stopped && keptReached < kept.size) {
                if (cannotGoOn()) break
                val k = kept[keptReached]
                val made = k.put
                // A kept save over a row that carries the conflict flag goes above its item's archived versions as a queued
                // put does, sealed again above them before its files go up; where they cannot be read, it is not sent.
                var above = made
                if (made != null && made.mutationId in read.keptFlagged) {
                    val top = archivedTop(made.itemId, made.vaultId)
                    if (stopped) break
                    above = if (top == null) null else k.sealAbove(top)
                }
                val put = above
                if (put == null) {
                    notSent++
                    keptReached++
                    continue
                }
                var filesUp = true
                for ((fileId, body) in k.files) {
                    if (cannotGoOn()) {
                        stopped = true
                        break
                    }
                    val up = withTimeoutOrNull(requestMs) { transport.uploadAttachment(fileId, k.itemId, k.vaultId, body) }
                    currentCoroutineContext().ensureActive()
                    if (up is WireResult.Ok || (up is WireResult.Refused && up.code == WireErrors.ATTACHMENT_ID_TAKEN)) continue
                    if (cardHeld(up)) {
                        heldForCard = true
                        stopped = true
                        break
                    }
                    filesUp = false
                    // A file the server refused as sent: this save is not sent, and the pass goes on. No answer to a file,
                    // or any other refusal: the item was not sent, and the pass ends there.
                    if (!(up is WireResult.Refused && (up.status == 400 || up.status == 413))) stopped = true
                    break
                }
                if (stopped) break
                if (!filesUp) {
                    notSent++
                    keptReached++
                    continue
                }
                keptInFlight = true
                val answer = withTimeoutOrNull(requestMs) { transport.push(listOf(put)) }
                currentCoroutineContext().ensureActive()
                keptInFlight = false
                keptReached++
                when {
                    cardHeld(answer) -> {
                        heldForCard = true
                        stopped = true
                    }
                    answer is WireResult.NoAnswer && answer.neverLeft -> {
                        notSent++
                        stopped = true
                    }
                    answer == null || answer is WireResult.NoAnswer -> {
                        unsure++
                        stopped = true
                    }
                    answer is WireResult.Refused -> {
                        notSent++
                        if (answer.status != 400 && answer.status != 413) stopped = true
                    }
                    answer is WireResult.Ok -> if (taken(put.op, answer.value.results.firstOrNull { it.mutationId == put.mutationId })) sent++ else notSent++
                }
            }
            // The write or sync whose request was out answers what became of it (made, or not, or not known) before the copy
            // goes, as it would have while this run sent that request itself; within one request's limit.
            if (out != null) read.content?.let { c -> withTimeoutOrNull(requestMs) { c.settled() } }
            // Then each copy of a newer version the copy held that waits, once, whatever its spacing says; its run counts
            // under that spacing as any other. A lock ends them; a copy not run, or not landed, is a change not sent, but
            // one whose put may have arrived.
            val heldBy = read.heldBy
            if (!stopped && heldBy != null && read.held.isNotEmpty()) {
                try {
                    heldBy.runHeldBeforeRemoval(heldTransport, { if (!stopped && cannotGoOn()) stopped = true; !stopped }, heldTally)
                } catch (c: kotlin.coroutines.cancellation.CancellationException) {
                    throw c
                } catch (e: Exception) {
                    // A copy that cannot be read for them runs none: each is counted below.
                }
            }
        }
        currentCoroutineContext().ensureActive()
        // A count rests on the server's card verified right before it, read once more now (one request per run that
        // would count; none where the try is already held): an answerer that was not the pinned server cannot count or
        // remove on the word of a card that verified earlier in this start. Read before the lift below, so that a lift
        // recorded meanwhile is still seen.
        val cardReadNow = heldForCard || cardVerifiesNow(origin)
        // Whether the card stood verified just after a read that did not verify: a verify after it is a new one.
        val checkedAfterRead = !cardReadNow && app.trust.checkedHere(origin)
        currentCoroutineContext().ensureActive()
        // The policy was lifted while the attempt ran (a later read allows the copy): nothing is wiped or said on the
        // strength of the old policy; the copy is used again.
        if (app.policies.get(origin)?.offlineCacheAllowed == true) {
            marking { end(origin, userId) }
            val v = app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.wipeOwed }
            val fault = if (v != null) app.closeVaultForWipe() else null
            app.afterClose({ fault }) {
                if (v != null && app.phase == AppPhase.UNLOCKED) {
                    app.reopenAfterWipe()
                    // A copy of a newer version that landed in the pass is told by the vault composed again; one that did not
                    // waits in the copy, as before the rule.
                    sayAfterRemoval(heldTally.said)
                }
                app.publish()
            }
            return
        }
        // The card, withheld or forked, held the one try back: nothing is counted and nothing removed; the removal stays
        // owed, the open vault stays closed for writing, and the try is made again once the card verifies ([cardVerified])
        // or at the next opening. So does a try the whole limit ended with a request out while the card no longer verifies.
        if (!heldForCard && (outOpen || inFlight > 0 || keptInFlight || heldInFlight) && cardNotVerifiedNow()) heldForCard = true
        // And so does every try while no card of this server has verified since this start, whatever road brought it
        // here: a card route the server answered with a refusal, a try that made no request carrying a credential, a
        // session its server ended. Nothing yet proves that the rules came from the pinned server, so nothing is counted
        // or removed on its word. A device with no answer at all never comes here (the run's own read of the rules got
        // none); a server whose card verified in this start gets its one try and the true count, on its card read again
        // right before the count.
        val noCardThisStart = !heldForCard && !app.trust.cardVerifiedThisStart(origin)
        if (noCardThisStart) heldForCard = true
        // And so does a try whose card, read right before the count, did not verify: no answer, a card that does not
        // verify, or a pin no longer in force. The copy stays, closed for writing, until a card verifies, however long.
        val cardNotReadNow = !heldForCard && !cardReadNow
        if (cardNotReadNow) heldForCard = true
        if (heldForCard) {
            beforeWaiting?.invoke(origin)
            waitForCard(origin)
            // A card that verified on another thread after the check above and before the wait found nothing waiting
            // ([cardVerified]) and is not told again: taken up once this run has ended ([startIfOwed]).
            if (noCardThisStart && app.trust.cardVerifiedThisStart(origin)) retakeFor = origin
            if (cardNotReadNow && !checkedAfterRead && !pinOutOfForce(origin) && app.trust.checkedHere(origin)) retakeFor = origin
            // The vault's line and each refusal say that the removal waits for the card, not that it comes in a moment.
            waitsFor(origin, userId, PolicyRemovalWait.HELD)
            app.publish()
            return
        }
        // The whole limit struck with a request out: that request's changes may or may not have arrived.
        if (outOpen) unsure += outRows.size
        unsure += inFlight
        reached += inFlight
        // Not reached: not sent, except a row whose earlier request ended without an answer (it may have arrived).
        notTaken(rows.subList(minOf(reached, rows.size), rows.size))
        // A kept save's item out when the limit struck may or may not have arrived; one whose files were still going up,
        // and every one not reached, was not sent.
        if (keptInFlight) {
            unsure++
            keptReached++
        }
        notSent += kept.size - keptReached
        unsure += read.keptPlans
        // A copy of a newer version the copy held that the pass did not land, or did not reach, is a change not sent; it
        // goes with the copy, and is said given up beside the removal's notice. One whose put left and got no answer, or
        // was still out when the whole limit struck, may have arrived: it goes with the copy too, counted as a change that
        // may or may not have arrived, and that count is all that is said of it.
        if (heldInFlight) heldMayHaveArrived += heldPutsOut
        val heldNotLanded = read.held - heldTally.settled
        val heldUnsure = heldNotLanded.filterTo(LinkedHashSet()) { it in heldMayHaveArrived }
        val heldNotSent = heldNotLanded - heldUnsure
        notSent += heldNotSent.size
        unsure += heldUnsure.size
        // Before the count, and before anything is removed: the copy's held copies, and the vaults the server took away
        // from it, are written to the account's held store, apart from the copy (spec 02 section 10.6: a server can never
        // make a device drop a held copy). A store that cannot be written leaves the copy as it is, and the removal owed.
        // So does a copy that cannot be opened: what it holds cannot be carried, so nothing of it may go (a platform with
        // no copy at rest has nothing to carry).
        val carried = withCopy(origin, userId) { EngineHeldStore.carry(app, origin, userId, it) }
        if (carried == false || (carried == null && app.engine.cacheFiles != null)) {
            waitsFor(origin, userId, PolicyRemovalWait.UNCHECKED)
            app.publish()
            return
        }
        // Counted beside the rest: the held copies kept, and the changes parked with them (never "not sent").
        val (held, parked) = EngineHeldStore.counts(app, origin, userId)
        val count = PolicyWipeMarks.Count(notSent, unsure, read.cannotTell, 0, read.unopened, read.moves, held, parked)
        // The count is kept before anything is removed.
        marking { counted(origin, userId, count) }
        forgetCountedAtStart(origin, userId)
        // The given-up notices of the copies of a newer version the pass did not land, made while the engine that holds
        // them is still open; none for a copy that may have arrived.
        val heldGivenUp = runCatching { read.heldBy?.heldGivenUpForRemoval(heldNotSent) }.getOrNull().orEmpty()
        wipe(origin, userId, heldTally.said, heldGivenUp)
    }

    /**
     * The copy as it is, before anything is sent: the queue in order, what waits that is not sent (held as refused,
     * parked with a held vault, kept saves not finished, a put held over a replaced flagged row), and whether a part
     * could not be read. The replaced flagged rows the copy keeps are settled first, read only (nothing of the copy is
     * written): with the engine open over the copy, each put made over one is judged as that engine's settle judges it
     * ([ItemEngine.replacedFlaggedAtAttempt]); with none, every such put is held, as nothing can be opened to tell it
     * from a clear the sync queued on its own.
     */
    private fun readCopy(origin: String, userId: String): Read {
        val open = app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId }
        // The open vault is over the copy (its cache is the file) or owed to this run (its content holds the kept records).
        val v = open?.takeIf { it.keptAtRest || it.wipeOwed }
        // The engine's push out now, read BEFORE the queue: the engine is halted, so no push of its leaves after this, and
        // one that is answered meanwhile has settled its rows out of the queue read below (they are then not counted here).
        val outNow = v?.items?.outbound()
        var cannotTell = false
        // The vaults the server took away from the copy (kept in place, read-only): held through the removal, with their
        // changes parked with them.
        var away: Set<String> = emptySet()
        // The queued puts made over a row that carries the conflict flag, as the copy holds its rows: each goes only above
        // its item's archived versions, read in the run.
        var flagged: Set<String> = emptySet()
        // The copies of a newer version the copy held that wait, as the copy holds their sources and landings.
        var held: Set<String> = emptySet()
        // The queued puts made over a replaced flagged row the copy keeps (a pull replaced the row while its vault did not
        // read), as the settle first finds them: the clears of its flag the sync queued on its own, where the row's vault
        // reads (neither sent nor counted, as a drain would have taken them out), and the puts held (not sent, and counted
        // as not sent).
        var ownClears: Set<String> = emptySet()
        var heldOverKept: Set<String> = emptySet()
        val q: QueuedCarry? = if (v != null && v.keptAtRest) {
            runCatching {
                v.queued().also {
                    away = EngineHeldStore.takenAway(v.copyForRun()).toSet()
                    flagged = flaggedPuts(v.copyForRun(), it.pending)
                    held = ItemEngine.heldCopiesWaiting(v.copyForRun(), app.crypto)
                    val settled = v.items.replacedFlaggedAtAttempt(it.pending.map { m -> m.wire() })
                    ownClears = settled.own
                    heldOverKept = settled.held
                }
            }.getOrNull()
        } else {
            val files = app.engine.cacheFiles
            if (files == null) {
                QueuedCarry(origin, userId, emptyList(), emptyList(), emptyList())
            } else {
                var cache: VaultCache? = null
                try {
                    cache = files.open(EngineVault.cacheName(app, origin, userId), userId)
                    QueuedCarry.of(origin, userId, cache).also {
                        away = EngineHeldStore.takenAway(cache).toSet()
                        flagged = flaggedPuts(cache, it.pending)
                        held = ItemEngine.heldCopiesWaiting(cache, app.crypto)
                        heldOverKept = madeOverKept(it.pending, it.replacedFlagged)
                    }
                } catch (e: Exception) {
                    null
                } finally {
                    runCatching { cache?.close() }
                }
            }
        }
        if (q == null) cannotTell = true
        val pending = q?.pending.orEmpty().distinctBy { it.mutationId }
        val staged = q?.staged.orEmpty().map { it.mutationId }.toSet()
        // Changes parked with a held copy, or waiting for a vault the server took away, stay with that held copy: never
        // sent, never counted as not sent ([PolicyWipeMarks.Count.parked] counts them beside the held copies).
        val parked = (q?.held.orEmpty().flatMap { it.parked } + (q?.pending.orEmpty() + q?.staged.orEmpty()).filter { it.vaultId in away })
            .map { it.mutationId }.toSet()
        // A sync's own clear or a put held over a replaced flagged row never reaches the flagged loop nor the sends: it is
        // neither sealed again nor sent as it is. Each held one not counted otherwise is one more change not sent.
        val rows = pending.filter { it.mutationId !in staged && it.mutationId !in parked && it.mutationId !in ownClears && it.mutationId !in heldOverKept }
        val notSendable = (staged - parked).size + (heldOverKept - staged - parked).size
        // Saves kept to be finished (a lock cut them short): part of the copy, and of the attempt, each one more change of
        // the pass (its files first, then its item), sealed now while the account is open.
        val kept = if (v != null) v.content.keptChangesForAttempt() else null
        // Without the open content the kept saves cannot be read (they are sealed to the account): cannot tell, only where
        // a record of them is there (found without opening it). The known numbers are kept beside it.
        if (kept == null && app.mayHoldKeptRecords(origin, userId)) cannotTell = true
        // The kept saves' puts made over a row that carries the conflict flag, as for the queue. Where the copy's rows
        // cannot be read for one, it is taken as such: no put goes over a flagged row without a read.
        val keptFlagged = if (v == null) emptySet() else kept.orEmpty().mapNotNull { it.put }.filter { p ->
            runCatching { ItemEngine.overFlaggedRow(v.copyForRun(), p.itemId, p.vaultId, p.baseItemRev) }.getOrDefault(true)
        }.mapTo(HashSet()) { it.mutationId }
        // Plans of a move or a copy into another vault kept to be finished: a plan is kept when its request got no answer
        // or a lock cut it, so the server may hold that copy, or the whole move. The attempt does not finish them, and the
        // wipe deletes them with the kept records, so each is one change that may or may not have arrived, never one not
        // sent. Without the open content they cannot be read: cannot tell, only where a record of them is there.
        val keptMoves = v?.content?.movesWaiting()
        if (keptMoves == null && app.stores.mayHoldKeptMoves(origin, userId)) cannotTell = true
        // "Move everything" runs not finished: their records go with the copy, so each is counted on its own. A record
        // that cannot be read makes the count cannot tell, as at every end of the account.
        val moves = EngineSharedVaults.unfinishedMovesCounted(app.engine.state, origin, userId)
        if (moves == null) cannotTell = true
        val out = outNow?.takeIf { o -> rows.any { it.mutationId in o.mutationIds } }
        // Those copies run only in the engine whose cache is the copy; with none, each is a change not sent.
        val heldBy = v?.takeIf { it.keptAtRest }?.items
        return Read(rows, notSendable, cannotTell, q == null, moves ?: 0, kept.orEmpty(), keptMoves ?: 0, out, v?.content, flagged, keptFlagged, v?.items, held, heldBy)
    }

    /**
     * [m], a queued put over a row that carries the conflict flag, sealed again above [top] by [items], the engine open
     * over the copy, under its own change id ([ItemEngine.sealedAbove]); null where it cannot be (no engine, a lock, or a
     * seal the vault refuses).
     */
    private fun sealedAbove(items: ItemEngine?, m: io.silencelen.andvari.core.model.Mutation, top: Long): io.silencelen.andvari.core.model.wire.Mutation? {
        if (items == null) return null
        return try {
            (items.sealedAbove(m.wire(), top) as? ItemResult.Ok)?.value
        } catch (e: KeysGoneException) {
            null
        }
    }

    /** The change ids of the puts in [pending] made over a row that carries the conflict flag in [cache]. */
    private fun flaggedPuts(cache: VaultCache, pending: List<io.silencelen.andvari.core.model.Mutation>): Set<String> =
        pending.filter { it.op == MutationOp.PUT && ItemEngine.overFlaggedRow(cache, it.itemId, it.vaultId, it.baseItemRev) }.mapTo(HashSet()) { it.mutationId }

    /**
     * The change ids of the puts in [pending] made over one of [kept], the replaced flagged rows of a copy read with no
     * engine over it: a put of the row's item into its vault from its revision. Nothing can be opened then, so such a put
     * cannot be told from a clear the sync queued on its own, and the attempt holds it.
     */
    private fun madeOverKept(pending: List<io.silencelen.andvari.core.model.Mutation>, kept: List<io.silencelen.andvari.core.model.WireItem>): Set<String> =
        pending.filter { m -> m.op == MutationOp.PUT && kept.any { it.itemId == m.itemId && it.vaultId == m.vaultId && it.rev == m.baseItemRev } }
            .mapTo(HashSet()) { it.mutationId }

    /**
     * The wipe of a counted copy: the vault over it closes (it is composed again in memory, empty, while the account is
     * open), then its cache file and every kept record go. The mark ends and the notice is set only once the cache file is
     * gone; otherwise the mark stays and the wipe is tried again at the next start. Needs no key: works locked.
     * [said]: what the one attempt said of the copies of a newer version the copy held ([ItemEngine.HeldRemovalTally]);
     * [givenUp]: the given-up notices of those it did not land, said only once the copy is gone. Both are said by the
     * vault composed again, while the account is open.
     */
    private fun wipe(origin: String, userId: String, said: List<ItemNotice>, givenUp: List<ItemNotice>) {
        val v = app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && (it.keptAtRest || it.wipeOwed) }
        // The wipe completes whatever the vault's close threw (the forbidden copy goes in this run), then throws it on.
        val fault = if (v != null) app.closeVaultForWipe() else null
        app.afterClose({ fault }) {
            val gone = app.dropCopyLocked(origin, userId)
            val count = marks.mark(origin, userId)?.count
            if (gone && count != null) {
                marks.gone(origin, userId, count)
                marking { end(origin, userId) }
            }
            // A deletion that refused (a stop that cannot be read at the deletion) leaves the copy at rest with its count:
            // the opening is composed in memory beside it, as after a wipe, and does not read that copy's stop again.
            if (v != null && app.phase == AppPhase.UNLOCKED) {
                app.reopenAfterWipe(besideCopy = !gone)
                sayAfterRemoval(if (gone) said + givenUp else said)
            }
            app.publish()
        }
    }

    /**
     * [notices], what the one attempt said of the copies of a newer version the copy held, said by the vault composed
     * after the removal or the lift ([ItemEngine.sayAfterRemoval]): the vault it closed took its own notices with it.
     */
    private fun sayAfterRemoval(notices: List<ItemNotice>) {
        if (notices.isEmpty()) return
        val nv = app.vault?.takeIf { !it.closed } ?: return
        nv.launch {
            nv.items.sayAfterRemoval(notices)
            nv.content.republish()
        }
    }

    /**
     * At a start, and at an opening: a counted copy whose wipe was not made is wiped while the policy still forbids it,
     * but never on the kept record alone: the number of the server's last jump kept with it may come from before the
     * server was put back from a backup. What the kept record says at once is taken at once (a lifted policy ends the
     * mark; a copy marked stopped, or stopped by the kept number, is not removed and nothing is owed of it). The wipe
     * itself waits for an answer to a read of the server's rules made now ([countedRead]); the start or the opening goes
     * on meanwhile, and the copy is not opened again in the while. [fromStart]: this is the process's start, and the kept
     * moves and own departures there now are noted for each wipe put aside ([countedAtStart]).
     */
    fun atStart(fromStart: Boolean = false) {
        val waiting = LinkedHashSet<String>()
        for (m in marks.marks()) {
            if (m.count == null) continue
            val p = app.policies.get(m.origin)
            when {
                p == null -> {}
                p.offlineCacheAllowed -> marking { end(m.origin, m.userId) }
                // A copy marked stopped is not removed here: the rule waits for its sign-out, and nothing is owed of it.
                app.copyStopped(m.origin, m.userId) -> marking { end(m.origin, m.userId) }
                else -> when (jumpFirst(m.origin, m.userId, p.lastJumpRev)) {
                    JumpFirst.STOPPED -> marking { end(m.origin, m.userId) }
                    JumpFirst.CANNOT_TELL -> {}
                    JumpFirst.NOT_ABOVE -> {
                        if (fromStart) EngineSharedVaults.countedRecords(app.engine.state, m.origin, m.userId)?.let { r ->
                            kotlinx.atomicfu.locks.synchronized(marksLock) { countedAtStart[m.origin to m.userId] = r }
                        }
                        waiting += m.origin
                    }
                }
            }
        }
        if (waiting.isEmpty() || counting?.isActive == true) return
        counting = app.scope.launch { countedRead(waiting) }
    }

    /**
     * The read the wipes of [origins]' counted copies wait for: one read of each server's rules, within one request's
     * limit, made outside the [lock] (a request is held while the lock is, and a sign-out does not wait for it). No
     * answer: nothing is deleted and the marks stay, for the next start or opening that gets one. An answer, then under
     * the lock: a lifted policy ends the mark; a copy stopped meanwhile, or whose place the answer's number lies above,
     * stops and stays and nothing is owed of it; otherwise the wipe is made, with its notice. Nothing is sent.
     */
    private suspend fun countedRead(origins: Set<String>) {
        // A record the store refuses throws here, as at every read of the rules, before anything is removed.
        val answers = origins.mapNotNull { origin ->
            withTimeoutOrNull(requestMs) { app.policies.fetch(app.clientFor(origin), app.engine.clock()) }?.let { origin to it }
        }
        if (answers.isEmpty()) return
        // A rule that still forbids the copy completes its removal only on a card of that server verified in this start:
        // where none has, the card is read now (one request, outside the lock); no answer or no verify leaves the mark.
        for ((origin, fresh) in answers) {
            if (!fresh.offlineCacheAllowed && !app.trust.cardVerifiedThisStart(origin)) cardVerifiesNow(origin)
        }
        lock.hold { decideCounted(answers) }
        app.publish()
    }

    private fun decideCounted(answers: List<Pair<String, KeptPolicy>>) {
        for ((origin, fresh) in answers) {
            for (m in marks.marks()) {
                if (m.origin != origin || m.count == null) continue
                when {
                    fresh.offlineCacheAllowed -> forget(m.origin, m.userId)
                    app.copyStopped(m.origin, m.userId) -> forget(m.origin, m.userId)
                    else -> when (jumpFirst(m.origin, m.userId, fresh.lastJumpRev)) {
                        JumpFirst.STOPPED -> forget(m.origin, m.userId)
                        JumpFirst.CANNOT_TELL -> {}
                        // An answer alone, with no card verified in this start, may pre-empt a lift the server made
                        // since the count: the mark stays, and the card's verify reads the rules again ([cardVerified]).
                        JumpFirst.NOT_ABOVE -> if (app.trust.cardVerifiedThisStart(origin)) wipeCounted(m) else waitForCard(origin)
                    }
                }
            }
        }
    }

    /**
     * The wipe of a counted copy, made by the holder of the [lock]: the copy at rest goes; what an opening of this process
     * holds in memory was not counted, and stays with that opening, and so do the kept moves and own departures begun
     * since this process's start noted them ([countedAtStart]).
     */
    private fun wipeCounted(m: PolicyWipeMarks.Mark) {
        val count = m.count ?: return
        val counted = kotlinx.atomicfu.locks.synchronized(marksLock) { countedAtStart[m.origin to m.userId] }
        if (app.dropCountedCopyLocked(m.origin, m.userId, counted)) {
            // The held copies the removal carried are counted as at the run's own count: a count kept by an earlier build
            // kept none, and the notice must never say that nothing was lost while it keeps some.
            val held = EngineHeldStore.counts(app, m.origin, m.userId).first
            val told = if (held > count.held) {
                PolicyWipeMarks.Count(count.notSent, count.unsure, count.cannotTell, count.captures, count.unopened, count.moves, held, count.parked)
            } else count
            marks.gone(m.origin, m.userId, told)
            forget(m.origin, m.userId)
        }
    }

    /** What the number of the server's last jump, served with its rules, says of one copy before a rule that forbids copies acts on it. */
    internal enum class JumpFirst {
        /** No number above the copy's cursor (none served, 0, a cursor of 0 or none, equal or below): the rule acts as before. */
        NOT_ABOVE,

        /** The number lies above the cursor: the copy is stopped now, as at a pull that met the jump. */
        STOPPED,

        /** The number lies above 0 and the copy's cursor cannot be read: the copy is left as it is. */
        CANNOT_TELL,
    }

    /**
     * Before a rule that forbids copies acts on the copy of [userId] at [origin] (the stop
     * comes first: no copy goes without its person. A device looks for the jump before it reads the server's rules, and
     * the operator's rule waits for the sign-out): [lastJump], the number the rules' answer carried, is held against the
     * copy's own cursor, read without the vault's key, from the vault open over the copy or else from the copy at rest.
     * Above it, the copy stops by the same road as a jump met at a pull (its mark, then the halt), and stays.
     */
    private fun jumpFirst(origin: String, userId: String, lastJump: Long?): JumpFirst {
        if (lastJump == null || lastJump <= 0) return JumpFirst.NOT_ABOVE
        val open = app.vault?.takeIf { !it.closed && it.origin == origin && it.userId == userId && it.keptAtRest }
        if (open != null) {
            return when (runCatching { open.stopAtJumpInRules(lastJump) }.getOrNull()) {
                true -> JumpFirst.STOPPED
                false -> JumpFirst.NOT_ABOVE
                null -> JumpFirst.CANNOT_TELL
            }
        }
        val files = app.engine.cacheFiles ?: return JumpFirst.NOT_ABOVE
        val cache = runCatching { files.open(EngineVault.cacheName(app, origin, userId), userId) }.getOrNull() ?: return JumpFirst.CANNOT_TELL
        try {
            val cursor = runCatching { cache.cursorRead() }.getOrNull() ?: return JumpFirst.CANNOT_TELL
            if (cursor <= 0 || lastJump <= cursor) return JumpFirst.NOT_ABOVE
            runCatching { io.silencelen.andvari.core.client.items.ItemStore(cache).setRestoredStop(cursor, lastJump) }.getOrNull() ?: return JumpFirst.CANNOT_TELL
        } finally {
            runCatching { cache.close() }
        }
        app.stopStaysAtRest(origin, userId)
        return JumpFirst.STOPPED
    }

    /** A followed move carried the copy of [userId] from [from] to [to]: what is owed or said of it follows it. */
    fun moved(from: String, to: String, userId: String, partly: Boolean) = marking { moved(from, to, userId, partly) }

    /** The account's server dropped this device's account by the person's own act: its mark goes with its copy. */
    fun forget(origin: String, userId: String) {
        marking { end(origin, userId) }
        forgetCountedAtStart(origin, userId)
    }

    /** The account was deleted on this device, or forgotten with its server: nothing of it stays, its notice neither. */
    fun forgetNotice(origin: String, userId: String) = marks.dismiss(origin, userId)

    /** The person forgot the server at [origin]: every notice of an account there goes. */
    fun forgetNoticesAt(origin: String) = marks.dropNoticesAt(origin)

    /** A wipe of the person's own act waits behind the run: kept durably first ([PolicyWipeMarks.ownWipeWaits]). */
    fun ownWipeWaits(origin: String, userId: String, why: CopyDeletion) = marks.ownWipeWaits(origin, userId, why.name)

    fun ownWipeMade(origin: String, userId: String) = marks.ownWipeMade(origin, userId)

    /** At a start: the own wipes a stop left waiting behind a run, each with its act, to be made now. */
    fun ownWipesLeft(): List<Triple<String, String, CopyDeletion>> = marks.ownWipes().mapNotNull { (o, u, w) ->
        // An act this build does not know is a sign-out's wipe: the copy goes, which every own act does.
        Triple(o, u, CopyDeletion.entries.firstOrNull { it.name == w && it != CopyDeletion.POLICY_FORBIDS_OFFLINE_COPY } ?: CopyDeletion.SIGNED_OUT)
    }

    private var shown: PolicyWipeNotice? = null

    /**
     * The notices the screens may show now: inside an account, only that account's own; where no account is signed in
     * on this device, any. Another person's session neither reads a notice nor puts it away.
     */
    private fun visible(): List<PolicyWipeMarks.Gone> {
        val all = marks.notices()
        val s = if (app.keeperReady) app.keeper.session else null
        return if (s == null) all else all.filter { it.origin == s.origin && it.userId == s.userId }
    }

    /** [io.silencelen.andvari.core.app.AppSnapshot.policyWipe]: the first notice not dismissed, the same object while it stands. */
    fun notice(): PolicyWipeNotice? {
        val g = visible().firstOrNull()
        if (g == null) {
            shown = null
            return null
        }
        val name = app.labelFor(g.origin)?.name?.takeIf { it.isNotBlank() } ?: g.origin
        val s = shown
        val c = g.count
        if (s != null && shownFor == g.origin to g.userId && s.serverName == name && s.notSent == c.notSent && s.unsure == c.unsure &&
            s.cannotTell == c.cannotTell && s.unopened == c.unopened && s.unfinishedMoves == c.moves &&
            s.held == c.held && s.parked == c.parked
        ) return s
        shownFor = g.origin to g.userId
        return PolicyWipeNotice(g.origin, name, c.notSent, c.unsure, c.cannotTell, c.unopened, c.moves, c.held, c.parked).also { shown = it }
    }

    /** The account whose notice [shown] is. */
    private var shownFor: Pair<String, String>? = null

    fun dismiss(notice: PolicyWipeNotice) {
        // Only the notice on show, and only where it may be shown now (never from another account's session).
        if (notice !== shown || notice() !== notice) return
        val (o, u) = shownFor ?: return
        marks.dismiss(o, u)
        shown = null
        shownFor = null
        app.publish()
    }

    /** [io.silencelen.andvari.core.app.AppSnapshot.closedForPolicy]'s line, while the open account's kept policy cannot be read. */
    fun closedLine(): CopyLine? {
        if (app.phase != AppPhase.UNLOCKED && app.phase != AppPhase.LOCKED) return null
        val s = app.keeper.session ?: return null
        if (!app.policies.unreadable(s.origin)) return null
        return closed ?: CopyLine.of(CopyKey.POLICY_UNREADABLE_COPY_CLOSED).also { closed = it }
    }

    private var closed: CopyLine? = null

    /**
     * Whether the server took a change of [op] by its result [r]: a put over a newer version is stored (the displaced one
     * stays in the item's history); a deletion over a newer edit is not made; a refusal is not taken; a status this client
     * does not know removes the row in the ordinary drain: taken. No copy of a version a conflict displaces is made during
     * the attempt; the copies of a newer version the copy held that already waited are sent once in it, by their own runs.
     */
    private fun taken(op: String, r: io.silencelen.andvari.core.model.wire.MutationResult?): Boolean = when {
        r == null -> false
        r.status == MutationStatus.APPLIED -> true
        r.status == MutationStatus.CONFLICT -> op != MutationOp.DELETE
        r.status == MutationStatus.REJECTED || r.status == MutationStatus.DENIED -> false
        else -> true
    }

    private fun io.silencelen.andvari.core.model.Mutation.wire() = io.silencelen.andvari.core.model.wire.Mutation(
        mutationId, op, itemId, vaultId, baseItemRev, item?.let { ItemUpload(it.formatVersion, it.attachmentIds, it.blob) },
    )

    companion object {
        /** Changes per request of the attempt (the server's batch limit is larger). */
        const val BATCH = 100

        /** The type of the account's own vault: never taken away, never held. */
        private const val PERSONAL = "personal"
    }
}
