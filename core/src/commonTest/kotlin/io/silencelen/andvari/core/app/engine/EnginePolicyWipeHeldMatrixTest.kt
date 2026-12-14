package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.DeletionResult
import io.silencelen.andvari.core.app.PlainResult
import io.silencelen.andvari.core.app.SignInAnswer
import io.silencelen.andvari.core.app.VaultActionResult
import io.silencelen.andvari.core.app.VaultUnlockResult
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.VaultCache
import io.silencelen.andvari.core.client.items.ItemNotice
import io.silencelen.andvari.core.client.items.ItemStore
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireClient
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.client.pin.PinStore
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.client.session.PolicyWipeMarks
import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.client.VaultItem
import io.silencelen.andvari.core.model.WireGrant
import io.silencelen.andvari.core.model.WireItem
import io.silencelen.andvari.core.model.WireVault
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushRequest
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncResponse
import io.silencelen.andvari.core.model.wire.WireError
import io.silencelen.andvari.core.model.wire.WireJson
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/*
 * The matrix for held copies through every end of the account's copy (the core half), on the real
 * engine and its real stores, with fakes only at the network (the shared rig's HeldWipeServer, unchanged). Table-driven: every
 * end or event of the rules' table, times every starting state, times the carry (works, a read failure, full storage),
 * times a stop after each durable step of that end and a fresh start on the same stores. A second, non-empty account
 * (Bob, at another server) is on the same device in every row.
 *
 * The stop and the faults are test code only: the device's stores here count each durable write (a device state write,
 * a file made, deleted or renamed, one write to a cache file, one atomic block); after the chosen step the process is
 * dead, so nothing it writes later lands; then it is closed and a new one starts over the same stores. A carry that
 * fails throws at the read of the source's held copies (a read failure) or at the write of a held copy into the
 * destination (full storage).
 *
 * Starting states. Q: the account's queue at rest (empty / two changes). P with held copies: none / some (one withheld
 * vault "Work" and one held copy "Family" of a vault its owner deleted) / some with two parked changes (a third held copy,
 * "Parked"). Regime: A (a rule allows the copy: the copy C is at rest and the held copies are in its holding area) or F
 * (after a rule's removal: the held copies are in the held store H and the opening is in memory).
 *
 * Rows that cannot occur, with the reason, are in [cannotOccur]; each row names its core function in [coreFunction].
 * The rows where the held-copy window under a forbidding rule is accepted are in [ACCEPTED_UNDER_FORBID], each with its reason
 * and the shape it leaves asserted ([leftShape]).
 */
class EnginePolicyWipeHeldMatrixTest {
    private val k = HeldWipeSteps(createCryptoProvider())
    private val sweep = SweepSteps(k.crypto)
    private val day = 86_400_000L
    private val hour = 3_600_000L

    // ---- the table ----

    enum class End {
        SIGN_OUT, ACCOUNT_DELETED, SERVER_END, POLICY_REMOVAL, POLICY_ALLOWS, WITHHELD, OWNER_DELETED, EXPIRY,
    }

    enum class Regime { A, F }

    enum class Carry { WORKS, READ_FAILS, FULL }

    /** A starting state: changes in Q, held copies, changes parked with them. */
    data class Start(val q: Boolean, val held: Boolean, val parked: Boolean) {
        override fun toString() = "Q${if (q) 2 else 0}-H${if (held) "some" else "none"}-P${if (parked) 2 else 0}"
    }

    private val startsA = listOf(false, true).flatMap { q ->
        listOf(Start(q, false, false), Start(q, true, false), Start(q, true, true))
    }

    /** Under F the queue lives in memory only (the rule forbids keeping it at rest): Q is empty there. */
    private val startsF = listOf(Start(false, false, false), Start(false, true, false), Start(false, true, true))

    /** The core function each row runs. */
    private val coreFunction = mapOf(
        End.SIGN_OUT to "EngineAppApi.signOutCheck / signOutConfirmed -> signOutNow -> endVaultCaught -> dropDataLocked(SIGNED_OUT) + EngineHeldStore.delete",
        End.ACCOUNT_DELETED to "EngineAccountSettings.deleteAccount -> EngineAppApi end of the account -> dropDataLocked(ACCOUNT_DELETED) + EngineHeldStore.delete",
        End.SERVER_END to "SessionKeeper.endedByServer -> EngineAppApi session end (CopyDeletion.forSessionEnd(REFRESH_REFUSED) = null: no copy deletion)",
        End.POLICY_REMOVAL to "EnginePolicyWipe.run -> runOver (learnTakenAway, the one pass, EngineHeldStore.carry, counted) -> wipe -> dropCopyLocked",
        End.POLICY_ALLOWS to "EnginePolicyWipe.recorded (lift) -> the next opening at rest -> EngineHeldStore.takeBack",
        End.WITHHELD to "ItemEngine pull (lost, not a verified departure: setTakenAway) -> HeldBackedCache.withheld under F",
        End.OWNER_DELETED to "ItemEngine pull (verified departure) -> moveToHolding -> VaultCache.putHeld (HeldBackedCache.putHeld under F)",
        End.EXPIRY to "ItemEngine.pruneHolding at the opening's pull (HeldBackedCache.removeHeld under F)",
    )

    /** Rows that cannot occur on Android or the desktop, or that this rig cannot drive, with the reason. */
    private val cannotOccur = listOf(
        "every end, P holding with no held copy: a parked change lives only inside a held copy",
        "every end under F, Q holding: the rule forbids keeping the queue at rest; it lives in the opening's memory",
        "SIGN_OUT, ACCOUNT_DELETED, any carry but WORKS: an own end takes H, it carries nothing",
        "SERVER_END, any carry but WORKS: the existing road keeps C (CopyDeletion.forSessionEnd is null), so nothing is carried",
        "EXPIRY, any carry but WORKS: expiry keeps nothing, so nothing is carried",
        "POLICY_REMOVAL and POLICY_ALLOWS with no held copy, FULL: nothing is carried, so no write of a held copy can fail",
        "POLICY_ALLOWS with no held copy, READ_FAILS: no H is kept, so there is nothing to read",
        "POLICY_REMOVAL under F: the copy is already removed; a second removal finds no C",
        "POLICY_ALLOWS under A: nothing is held apart to take back",
        "WITHHELD under A, FULL: the vault stays in place in C, taken away; no held copy is written, so no write can fail",
        "kit time-out (SESSION_NOT_CONFIRMED): the same core function and road as SERVER_END (SessionKeeper.endHere, no copy deletion); this rig's wire cannot cut a refresh off, so it is driven as SERVER_END",
        "remove this account from the device (an operator-held account): the same dropDataLocked(SIGNED_OUT) + EngineHeldStore.delete as SIGN_OUT; the rig has no operator hold, so it is driven as SIGN_OUT",
        "a vault this member was removed from (verified): the same moveToHolding as OWNER_DELETED; the rig's account owns every vault, so it is driven as OWNER_DELETED",
    )

    private fun rows(end: End): List<Triple<Regime, Start, Carry>> {
        val out = ArrayList<Triple<Regime, Start, Carry>>()
        fun carries(regime: Regime): List<Carry> = when (end) {
            End.SIGN_OUT, End.ACCOUNT_DELETED, End.SERVER_END, End.EXPIRY -> listOf(Carry.WORKS)
            End.WITHHELD -> if (regime == Regime.A) listOf(Carry.WORKS, Carry.READ_FAILS) else Carry.entries
            else -> Carry.entries
        }
        val regimes = when (end) {
            End.POLICY_REMOVAL -> listOf(Regime.A)
            End.POLICY_ALLOWS -> listOf(Regime.F)
            else -> listOf(Regime.A, Regime.F)
        }
        for (r in regimes) for (s in if (r == Regime.A) startsA else startsF) for (c in carries(r)) {
            // Nothing held to carry: no write of a held copy can fail (a read can: it cannot know there is none).
            if (!s.held && c == Carry.FULL && (end == End.POLICY_REMOVAL || end == End.POLICY_ALLOWS)) continue
            if (!s.held && c == Carry.READ_FAILS && end == End.POLICY_ALLOWS) continue
            out += Triple(r, s, c)
        }
        return out
    }

    /** A stopped process: an Error, so that the product's `catch (e: Exception)` does not take it for a store's fault. */
    internal class Killed : Error("the process was stopped (injected)")

    /** The durable writes of the process running now. */
    internal class Clock {
        var armed = false
        var stopAt = -1
        var steps = 0
        var dead = false
        var depth = 0
        val labels = ArrayList<String>()
        var carry = Carry.WORKS
        var faultOn = false
        var readFile: String? = null
        var writeFile: String? = null
        var faults = 0

        /** The opening of a file fails where this answers true for its name (the copy cannot be opened); the times it did. */
        var openFails: ((String) -> Boolean)? = null
        var openFaults = 0
        /** Where in the removal the failed opening was made (for the red line). */
        var openFaultAt = ""
        /** The stack at the failed opening: a test tells by it which step made the opening ([hasFrameOf]). */
        var openFaultStack = ""
        /** The openings a test watches (its [openFails] counts them here). */
        var opensSeen = 0

        /**
         * The opening of a file is handed a copy in memory, which does not last, where this answers true for its name: as the
         * computer's files do when "Keep me signed in" reads off at that read, or cannot be read. The times it did.
         */
        var inMemory: ((String) -> Boolean)? = null
        var inMemoryOpens = 0

        /** A read of a copy's vaults fails each time this answers true for its name, until it is let go. */
        var vaultsFail: ((String) -> Boolean)? = null
        var vaultsFaults = 0
        /** Which read of a copy's vaults failed, and of which file (for the red line). */
        var vaultsFaultAt = ""

        /** The faults act only while this holds (a removal's: while its run holds the wipe lock, so at the carry). */
        var gate: () -> Boolean = { true }

        /**
         * The take-back as the rig sees it, by the order of its own calls (never by the stack: a frame's name differs between
         * platforms and may change with inlining). It opens the held store, reads the vaults of the copy, then reads the
         * store's held copies; its writes into the copy follow, and it closes the store last. [takingBack]: the file name of
         * that store, from that read until it is closed; null otherwise.
         */
        var takingBack: String? = null
        private var takingBackVia: VaultCache? = null
        private val lastCalls = ArrayList<String>()

        /** One of the rig's own calls, in order: [what] (open, vaults, held, close) of the file [name], through [cache]. */
        fun called(what: String, name: String, cache: VaultCache) {
            lastCalls += "$what $name"
            if (lastCalls.size > 3) lastCalls.removeAt(0)
            val copyRead = lastCalls.size == 3 && lastCalls[1].startsWith("vaults ") && lastCalls[1] != "vaults $name"
            if (what == "held" && copyRead && lastCalls[0] == "open $name") {
                takingBack = name
                takingBackVia = cache
            }
            if (what == "close" && cache === takingBackVia) {
                takingBack = null
                takingBackVia = null
            }
        }

        /**
         * The durable steps a stop is put after: every write to the account's copy C or held store H (made, written,
         * deleted, renamed), and every write of the marks, rules and session records that guard them (device state
         * `ovh.policy*`, `ovh.held*`, `ovh.app*`, secure `ovh.session*`). Other device records (usage, the account list,
         * the trust logs) are written as usual and get no stop of their own.
         */
        private fun guarded(label: String): Boolean {
            val (what, rest) = label.substringBefore(' ') to label.substringAfter(' ')
            return when (what) {
                "C", "H" -> true
                "make", "delete", "rename" -> rest == "C" || rest == "H"
                "state" -> rest.startsWith("ovh.policy") || rest.startsWith("ovh.held") || rest.startsWith("ovh.app")
                "secure" -> rest.startsWith("ovh.session")
                else -> false
            }
        }

        /** The process was killed at the stop: whatever it touches next (a store, the network) ends it. */
        fun check() {
            if (dead) throw Killed()
        }

        fun write(label: String, block: () -> Unit) {
            check()
            block()
            if (!armed || depth > 0 || !guarded(label)) return
            steps++
            labels += label
            if (steps == stopAt) dead = true
        }

        fun readFault(name: String) {
            if (faultOn && carry == Carry.READ_FAILS && name == readFile && gate()) {
                faults++
                throw IllegalStateException("read failure (injected)")
            }
        }

        fun fullFault(name: String) {
            if (faultOn && carry == Carry.FULL && name == writeFile && gate()) {
                faults++
                throw IllegalStateException("storage full (injected)")
            }
        }
    }

    internal class State(private val c: Clock, private val name: String) : DeviceState {
        val map = HashMap<String, String>()
        override fun get(key: String): String? = run { c.check(); map[key] }
        override fun keys(): Set<String> = run { c.check(); map.keys.toSet() }
        override fun set(key: String, value: String?) = c.write("$name ${key.substringBefore('|')}") {
            if (value == null) map.remove(key) else map[key] = value
        }
    }

    internal class Cache(private val base: VaultCache, private val c: Clock, private val name: String, private val role: () -> String) : VaultCache by base {
        override val durable: Boolean get() = true
        override fun cursor(): Long = run { c.check(); base.cursor() }
        override fun vaults(): List<WireVault> {
            c.check()
            c.called("vaults", name, this)
            if (c.vaultsFail?.invoke(name) == true) {
                c.vaultsFaults++
                c.vaultsFaultAt = "the vaults of ${role()}, failure ${c.vaultsFaults}"
                throw IllegalStateException("read failure of the copy (injected)")
            }
            return base.vaults()
        }
        override fun envelopes(): List<WireItem> = run { c.check(); base.envelopes() }
        override fun grants(): List<WireGrant> = run { c.check(); base.grants() }
        override fun pending(): List<Mutation> = run { c.check(); base.pending() }
        override fun stagedDenied(): List<Mutation> = run { c.check(); base.stagedDenied() }
        override fun queueInOrder(): List<Pair<Mutation, Boolean>> = run { c.check(); base.queueInOrder() }
        override fun getHeld(vaultId: String): HeldVaultRecord? = run { c.check(); base.getHeld(vaultId) }
        override fun clientState(key: String): String? = run { c.check(); base.clientState(key) }
        override fun clientStates(prefix: String): List<Pair<String, String>> = run { c.check(); base.clientStates(prefix) }
        private fun w(op: String, block: () -> Unit) = c.write("${role()} $op", block)
        override fun setCursor(rev: Long) = w("cursor") { base.setCursor(rev) }
        override fun upsertItem(wire: WireItem, item: VaultItem?) = w("item") { base.upsertItem(wire, item) }
        override fun deleteItem(itemId: String) = w("item-") { base.deleteItem(itemId) }
        override fun upsertGrant(grant: WireGrant) = w("grant") { base.upsertGrant(grant) }
        override fun upsertVault(vault: WireVault) = w("vault") { base.upsertVault(vault) }
        override fun dropVault(vaultId: String) = w("vault-") { base.dropVault(vaultId) }
        override fun clear() = w("clear") { base.clear() }
        override fun atomically(block: () -> Unit) {
            c.check()
            c.depth++
            try {
                base.atomically(block)
            } finally {
                c.depth--
            }
            w("atomic") {}
        }
        override fun enqueue(mutation: Mutation) = w("enqueue") { base.enqueue(mutation) }
        override fun dequeue(mutationId: String) = w("dequeue") { base.dequeue(mutationId) }
        override fun dropPending(vaultId: String) = w("dropPending") { base.dropPending(vaultId) }
        override fun markStagedDenied(mutationId: String) = w("staged") { base.markStagedDenied(mutationId) }
        override fun putHeld(held: HeldVaultRecord) {
            c.fullFault(name)
            w("putHeld") { base.putHeld(held) }
        }
        override fun heldVaults(): List<HeldVaultRecord> {
            c.check()
            c.called("held", name, this)
            c.readFault(name)
            return base.heldVaults()
        }
        override fun removeHeld(vaultId: String) = w("removeHeld") { base.removeHeld(vaultId) }
        override fun addConsumedDeleteId(deleteId: String) = w("consumed") { base.addConsumedDeleteId(deleteId) }
        override fun setClientState(key: String, value: String?) {
            if (key.startsWith("held.")) c.fullFault(name)
            w("state ${key.substringBeforeLast('.')}") { base.setClientState(key, value) }
        }
        override fun clearClientStates(prefix: String) = w("clear $prefix") { base.clearClientStates(prefix) }
        override fun setLastVerifiedTransferSeq(vaultId: String, seq: Long) = w("seq") { base.setLastVerifiedTransferSeq(vaultId, seq) }
        override fun addConsumedNonce(vaultId: String, nonce: String, issuedAt: Long) = w("nonce") { base.addConsumedNonce(vaultId, nonce, issuedAt) }
        override fun setLiveSince(vaultId: String, at: Long?) = w("liveSince") { base.setLiveSince(vaultId, at) }
        override fun setItemHome(itemId: String, vaultId: String) = w("itemHome") { base.setItemHome(itemId, vaultId) }
        override fun quarantine(wire: WireItem) = w("quarantine") { base.quarantine(wire) }
        override fun close() {
            c.called("close", name, this)
            base.close()
        }
    }

    internal class Files(private val c: Clock) : VaultCacheFiles {
        val caches = HashMap<String, VaultCache>()
        val roles = HashMap<String, String>()
        private fun role(name: String) = roles[name] ?: "file"
        fun has(name: String) = name in caches

        override fun open(fileName: String, userId: String): VaultCache {
            c.check()
            if (c.openFails?.invoke(fileName) == true) {
                c.openFaults++
                c.openFaultStack = Throwable().stackTraceToString()
                c.openFaultAt = c.openFaultStack.lines().filter { "EnginePolicyWipe" in it }.take(4).joinToString(" < ") { it.trim() }
                throw IllegalStateException("the file cannot be opened (injected)")
            }
            if (c.inMemory?.invoke(fileName) == true) {
                c.inMemoryOpens++
                return InMemoryVaultCache()
            }
            val base = caches[fileName] ?: InMemoryVaultCache().also { made -> c.write("make ${role(fileName)}") { caches[fileName] = made } }
            return Cache(base, c, fileName) { role(fileName) }.also { c.called("open", fileName, it) }
        }

        override fun delete(fileName: String): Boolean {
            c.write("delete ${role(fileName)}") { caches.remove(fileName) }
            deletedAfter.getOrPut(fileName) { c.opensSeen }
            return true
        }

        /** Each file deleted, with how many of the watched openings ([Clock.opensSeen]) came before its first deletion. */
        val deletedAfter = HashMap<String, Int>()

        override fun rename(from: String, to: String): Boolean {
            if (to in caches) return false
            c.write("rename ${role(from)}") { caches.remove(from)?.let { caches[to] = it } }
            return true
        }
    }

    /** The delta read the removal learns from, made to fail (a removal learns before it deletes). */
    enum class Learn { THROWS, GONE_410, TIMEOUT, FULL_ANSWER }

    internal class Device(val servers: List<HeldWipeServer>) {
        val clock = Clock()
        val files = Files(clock)
        val state = State(clock, "state")
        val secure = State(clock, "secure")
        var consent = true
        var learn: Learn? = null
        var forbidRead = false
        var learnHits = 0
        /** The home server ends the session at its next read of a rule that forbids the copy (the server's end, at once). */
        var endAtPolicy = false
        /** The home server's sync reads after a forbidding rule was read: whether the wipe lock was held at each (the rig of the learn-before-delete tests). */
        val syncsAfterForbid = ArrayList<String>()
        /** The home server refuses every change pushed for this vault while it still serves the vault (null: none refused). */
        var refusePushTo: String? = null
        /** The home server takes every change pushed for this vault, but its answer never comes back (null: every answer comes). */
        var takeWithNoAnswerFor: String? = null
        lateinit var app: EngineAppApi
        val home: HeldWipeServer get() = servers[0]
        val other: HeldWipeServer get() = servers[1]
    }

    private fun wire(d: Device, s: HeldWipeServer, caller: () -> String?): WireClient {
        val inner = s.client(caller)
        return object : WireClient by inner {
            override suspend fun <T> call(route: WireRoute, pathParams: Map<String, String>, query: String?, bodyJson: String?, authenticated: Boolean, decode: (String) -> T): WireResult<T> {
                d.clock.check()
                if (route == WireRoute.CLIENT_POLICY && s.forbid && s === d.home) d.forbidRead = true
                val f = d.learn
                if (route == WireRoute.SYNC && f != null && s === d.home) {
                    // The opening's own pull gets no answer, so the device learns nothing before the removal; the fault
                    // is for the removal's own delta read, which it makes while its run holds the wipe lock.
                    val locked = runCatching { d.app.policyWipe.lock.held }.getOrDefault(false)
                    d.syncsAfterForbid += "sync(lock=$locked, ruleRead=${d.forbidRead}, query=$query)"
                    if (!locked || !d.forbidRead) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    // Every try of the removal meets the fault (a later try with a verified answer may remove, as it should).
                    d.learnHits++
                    when (f) {
                        Learn.THROWS -> throw IllegalStateException("the delta read throws (injected)")
                        Learn.GONE_410 -> return WireResult.Refused(410, WireError("gone", "m"))
                        Learn.TIMEOUT -> {
                            kotlinx.coroutines.delay(5_000)
                            return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                        }
                        Learn.FULL_ANSWER -> {
                            val r = inner.call(route, pathParams, query, bodyJson, authenticated) { WireJson.json.decodeFromString(SyncResponse.serializer(), it) }
                            val ok = r as? WireResult.Ok<SyncResponse> ?: return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                            val full = ok.value.copy(full = true, removedGrants = emptyList(), removedGrantsInfo = emptyList())
                            return WireResult.Ok(decode(WireJson.json.encodeToString(SyncResponse.serializer(), full)), 200)
                        }
                    }
                }
                val unanswered = d.takeWithNoAnswerFor
                if (route == WireRoute.PUSH && unanswered != null && s === d.home && !s.down && !s.offline) {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    if (req.mutations.isNotEmpty() && req.mutations.all { it.vaultId == unanswered }) {
                        inner.call(route, pathParams, query, bodyJson, authenticated, decode)
                        return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
                    }
                }
                val refused = d.refusePushTo
                if (route == WireRoute.PUSH && refused != null && s === d.home && !s.down && !s.offline) {
                    val req = WireJson.json.decodeFromString(PushRequest.serializer(), bodyJson!!)
                    if (req.mutations.isNotEmpty() && req.mutations.all { it.vaultId == refused }) {
                        val results = req.mutations.map { m ->
                            s.pushed += Triple(m.vaultId, m.mutationId, "denied")
                            MutationResult(m.mutationId, "denied")
                        }
                        return WireResult.Ok(decode(WireJson.json.encodeToString(PushResponse.serializer(), PushResponse(s.rev, results))), 200)
                    }
                }
                if (route == WireRoute.CLIENT_POLICY && s.forbid && s === d.home && d.endAtPolicy) {
                    d.endAtPolicy = false
                    val r = inner.call(route, pathParams, query, bodyJson, authenticated, decode)
                    d.app.keeper.endedByServer(s.instance.origin)
                    return r
                }
                return inner.call(route, pathParams, query, bodyJson, authenticated, decode)
            }
        }
    }

    private fun start(d: Device) {
        val caller = { runCatching { d.app.keeper.session?.userId }.getOrNull() }
        val wires = d.servers.associate { it.instance.origin to wire(d, it, caller) }
        EngineAppApi(
            AppEngine(AppPlatform.ANDROID, "Pixel", BearerTransport(wires), d.state, d.secure, k.crypto, { d.home.instance.now }, baked = null,
                storeBuild = false, stores = null, main = Dispatchers.Unconfined, work = Dispatchers.Unconfined, cacheFiles = d.files,
                keepsAtRest = { d.consent }),
        ).also {
            d.app = it
            it.linksFlow.answersPollMs = Long.MAX_VALUE
            it.start()
        }
    }

    /** The process ends (whatever it had not written is gone) and a new one starts over the same stores. */
    private fun restart(d: Device) {
        runCatching { d.app.close() }
        d.clock.dead = false
        d.clock.armed = false
        d.clock.faultOn = false
        d.clock.stopAt = -1
        start(d)
    }

    private suspend fun unlock(d: Device) = assertEquals(VaultUnlockResult.DONE, d.app.unlock(assertNotNull(d.app.snapshot.locked, "locked"), k.strong))

    private suspend fun settle(d: Device) {
        d.app.policyWipe.running?.join()
        d.app.policyWipe.counting?.join()
        d.app.policyWipe.running?.join()
    }

    // ---- the world of one row ----

    internal class World(val d: Device, val origin: String, val user: String, val bobOrigin: String, val bob: String) {
        val roles = HashMap<String, String>()
        var family: String? = null
        var familyDay = 0L
        var team: String? = null
        val copy: String get() = EngineVault.cacheName(d.app, origin, user)
        val held: String get() = EngineHeldStore.fileName(d.app, origin, user)
    }

    private suspend fun saveIn(d: Device, name: String, vaultId: String?) =
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content, "open").saveLogin(null, k.login(name), vaultId), "rig: save $name")

    private suspend fun newVault(d: Device, name: String): String {
        assertEquals(VaultActionResult.DONE, d.app.vaults.createVault(name), "rig: $name made")
        val id = d.home.logs.keys.last()
        saveIn(d, "$name-item", id)
        assertEquals(ActionResult.Ok, assertNotNull(d.app.content).syncQuietly())
        return id
    }

    private suspend fun ownerDeletes(d: Device, vaultId: String) {
        val c = assertNotNull(d.app.content)
        assertEquals(VaultActionResult.DONE, d.app.vaults.deleteVault(assertNotNull(d.app.snapshot.account).vaults.single { it.vaultId == vaultId }))
        c.syncQuietly()
        d.home.gone[vaultId] = "deleted"
        c.syncQuietly()
    }

    private suspend fun removalByRule(d: Device) {
        if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
        d.home.forbid = true
        d.home.upAfterPolicy = true
        unlock(d)
        settle(d)
    }

    /** One row's world: Bob beside, then Alice (the subject) in [s] under [regime], ready for [end]. */
    private suspend fun world(end: End, regime: Regime, s: Start): World {
        val home = k.server()
        val other = k.server("https://other.example", "dddddddd-dddd-4ddd-8ddd-dddddddddddd")
        val d = Device(listOf(home, other))
        start(d)
        // Bob: the second account on this device, at rest, one item and one change waiting.
        k.signUp(d.app, "other.example", k.bob)
        d.app.lock()
        unlock(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "rig: Bob at rest")
        saveIn(d, "bob-item", null)
        assertNotNull(d.app.content).syncQuietly()
        other.down = true
        saveIn(d, "bob-waits", null)
        other.down = false
        val bob = assertNotNull(d.app.keeper.session).let { it.origin to it.userId }
        d.app.lock()
        d.app.close()
        d.secure.set(SessionKeeper.KEY, null)
        start(d)
        // Alice: made elsewhere, signed in here, at rest.
        k.otherDevice(home).also { o -> try { k.signUp(o, "h.example", k.alice) } finally { runCatching { o.close() } } }
        assertEquals(SignInAnswer.DONE, sweep.signInAt(d.app, home.instance.origin, k.alice), "rig: Alice signs in")
        d.app.lock()
        unlock(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "rig: Alice at rest")
        val alice = assertNotNull(d.app.keeper.session).let { it.origin to it.userId }
        val w = World(d, alice.first, alice.second, bob.first, bob.second)
        d.files.roles[w.copy] = "C"
        d.files.roles[w.held] = "H"
        d.files.roles[EngineVault.cacheName(d.app, bob.first, bob.second)] = "bob-C"
        saveIn(d, "mine", null)
        assertNotNull(d.app.content).syncQuietly()
        d.files.caches[w.copy]?.vaults()?.firstOrNull { it.type == "personal" }?.let { w.roles[it.vaultId] = "personal" }
        if (s.held) {
            val fam = newVault(d, "Family")
            ownerDeletes(d, fam)
            w.family = fam
            w.roles[fam] = "Family"
            w.familyDay = assertNotNull(assertNotNull(d.app.content).state.held.firstOrNull { it.vaultId == fam }, "rig: Family held").expungeAtMs
            home.instance.now += day
            val work = newVault(d, "Work")
            w.roles[work] = "Work"
            home.gone[work] = "removed"
            assertNotNull(d.app.content).syncQuietly()
            assertEquals("1", d.files.caches[w.copy]?.clientState(ItemStore.TAKEN_AWAY_PREFIX + work), "rig: Work withheld in place")
        }
        if (s.parked) {
            d.app.lock()
            val parked = (1..2).map { Mutation("parked-$it", "put", "parked-item-$it", "parked-vault", 1L) }
            assertNotNull(d.files.caches[w.copy]).putHeld(
                HeldVaultRecord(WireVault("parked-vault", "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, parked, home.instance.now + 30 * day),
            )
            w.roles["parked-vault"] = "Parked"
            unlock(d)
        }
        if (end == End.WITHHELD || end == End.OWNER_DELETED) {
            val team = newVault(d, "Team")
            w.team = team
            w.roles[team] = "Team"
        }
        if (s.q) {
            home.down = true
            saveIn(d, "q1", null)
            saveIn(d, "q2", w.team)
            home.down = false
        }
        if (regime == Regime.F) {
            removalByRule(d)
            d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
            assertTrue(!assertNotNull(d.app.vault).keptAtRest, "rig: F opens in memory")
        }
        return w
    }

    // ---- what is measured ----

    /** U's unsent changes (id -> vault) and held copies (vault -> items), at rest and in an opening held in memory. */
    data class Recs(val unsent: Map<String, String>, val held: Map<String, Int>)

    private fun recs(w: World): Recs {
        val unsent = LinkedHashMap<String, String>()
        val held = LinkedHashMap<String, Int>()
        fun from(c: VaultCache) {
            for (m in c.pending() + c.stagedDenied()) unsent[m.mutationId] = m.vaultId
            for (h in c.heldVaults()) {
                held[h.vault.vaultId] = h.items.size
                for (m in h.parked) unsent[m.mutationId] = m.vaultId
            }
            for (v in EngineHeldStore.takenAway(c)) held[v] = c.envelopes().count { it.vaultId == v && !it.deleted }
        }
        w.d.files.caches[w.copy]?.let { from(it) }
        w.d.files.caches[w.held]?.let { from(it) }
        val v = w.d.app.vault?.takeIf { !it.closed && it.origin == w.origin && it.userId == w.user && !it.keptAtRest }
        if (v != null) runCatching { from(v.copyForRun()) }
        return Recs(unsent, held)
    }

    private fun role(w: World, vaultId: String) = w.roles[vaultId] ?: "other"

    /** The live copy (C at rest, or the opening's in memory) still holds items of [vaultId]. */
    private fun liveHas(w: World, vaultId: String): Boolean {
        if (w.d.files.caches[w.copy]?.envelopes()?.any { it.vaultId == vaultId && !it.deleted } == true) return true
        val v = w.d.app.vault?.takeIf { !it.closed && it.userId == w.user && !it.keptAtRest } ?: return false
        return runCatching { v.copyForRun().envelopes().any { it.vaultId == vaultId && !it.deleted } }.getOrDefault(false)
    }

    /** C is at rest with something in it (a read of a missing file makes an empty one, as the rig's files do). */
    private fun copyHolds(w: World): Boolean = w.d.files.caches[w.copy]?.let { c -> c.vaults().isNotEmpty() || c.queueInOrder().isNotEmpty() || c.heldVaults().isNotEmpty() } == true

    /**
     * The end state, by role (ids differ between worlds): what the stop check compares after a restart. [drop]: a vault left out of
     * it (its held copy, and H's being non-empty for it), to tell whether two end states differ in that vault only.
     */
    private fun fingerprint(w: World, drop: String? = null): String {
        val r = recs(w)
        val marks = PolicyWipeMarks(w.d.state)
        val m = marks.mark(w.origin, w.user)?.let { if (it.count == null) "owed" else "counted" } ?: "none"
        val n = marks.notices().firstOrNull { it.userId == w.user }?.count?.text() ?: "none"
        val session = w.d.app.keeper.session?.let { if (it.userId != w.user) "other" else if (it.endedByServer) "ended" else "kept" } ?: "none"
        val held = r.held.filterKeys { it != drop }.map { (id, n) -> "${role(w, id)}#$n" }.sorted()
        val unsent = r.unsent.values.groupingBy { role(w, it) }.eachCount().entries.sortedBy { it.key }.joinToString(", ", "{", "}") { "${it.key}=${it.value}" }
        val inH = w.d.files.caches[w.held]?.heldVaults()?.any { it.vault.vaultId != drop } == true
        return "session=$session C=${w.d.files.caches[w.copy]?.let { c -> c.vaults().isNotEmpty() || c.queueInOrder().isNotEmpty() || c.heldVaults().isNotEmpty() } == true} H=$inH/${EngineHeldStore.kept(w.d.app, w.origin, w.user)} held=$held unsent=$unsent mark=$m notice=$n"
    }

    // ---- the held-copy window, accepted under a forbidding rule ----

    /**
     * The rows where the held copy of the row's vault "Team" (taken away from the account, or deleted by its owner, while
     * the rule forbids a copy at rest) can be lost, accepted as built (write first, retry while the process lives): the
     * held copy is written before the vault leaves the opening's memory and is retried while the process lives, but a
     * stop before it is durable, or a failed write followed by a restart, takes the memory with it, and the server no
     * longer serves the vault. Only that held copy is in this window: the person's own unsent changes (Q, P) never are,
     * and every other check of these rows stays strict. For each, [leftShape] asserts what is left. A row with this
     * loss that is not listed is red, and so is a listed row where it does not show.
     */
    private val ACCEPTED_UNDER_FORBID: Map<String, String> = mapOf(
        "WITHHELD/F/Q0-Hnone-P0/WORKS" to "a stop after the held store's mark or after its file is made, before the held copy of the vault taken away is written: the vault was only in the opening's memory, so it goes with the process",
        "WITHHELD/F/Q0-Hnone-P0/READ_FAILS" to "a stop after the held store's mark or after its file is made, before the held copy of the vault taken away is written: the vault was only in the opening's memory, so it goes with the process",
        "WITHHELD/F/Q0-Hnone-P0/FULL" to "the held copy of the vault taken away cannot be written (full storage): the vault stays as it was, in memory only, and the restart takes it",
        "WITHHELD/F/Q0-Hsome-P0/READ_FAILS" to "the held store cannot be read, so the held copy of the vault taken away is not written: the vault stays as it was, in memory only, and the restart takes it",
        "WITHHELD/F/Q0-Hsome-P2/READ_FAILS" to "the held store cannot be read, so the held copy of the vault taken away is not written: the vault stays as it was, in memory only, and the restart takes it; the parked changes stay",
        "WITHHELD/F/Q0-Hsome-P0/FULL" to "the held copy of the vault taken away cannot be written (full storage): the vault stays as it was, in memory only, and the restart takes it",
        "WITHHELD/F/Q0-Hsome-P2/FULL" to "the held copy of the vault taken away cannot be written (full storage): the vault stays as it was, in memory only, and the restart takes it; the parked changes stay",
        "OWNER_DELETED/F/Q0-Hnone-P0/FULL" to "the held copy of the vault its owner deleted cannot be written (full storage): the vault was only in the opening's memory, and the restart takes it",
        "OWNER_DELETED/F/Q0-Hsome-P0/FULL" to "the held copy of the vault its owner deleted cannot be written (full storage): the vault was only in the opening's memory, and the restart takes it",
        "OWNER_DELETED/F/Q0-Hsome-P2/FULL" to "the held copy of the vault its owner deleted cannot be written (full storage): the vault was only in the opening's memory, and the restart takes it; the parked changes stay",
    )

    /** The window's mark: the row's vault "Team" is neither held nor live after a restart. */
    private fun teamGone(w: World): Boolean {
        val team = w.team ?: return false
        return team !in recs(w).held && !liveHas(w, team)
    }

    /**
     * What an accepted row leaves after its restart ([label]: the run with no stop, or the stop after a step): the next
     * start opens the account and does not throw; the person's own changes ([unsentBefore], less what the server took)
     * are all there; no partial H (every held copy whole, as many items as it had); no orphan mark (no held mark in H
     * without its held copy, no taken-away mark in the opening without its vault, no wipe mark left); and the vault comes
     * back on the next pull where the server serves it (a vault taken away that the server serves again; a vault its
     * owner deleted, where the stop came before the server stopped serving it). Last, as it changes the world.
     */
    private suspend fun leftShape(end: End, x: World, unsentBefore: Set<String>, items: Map<String, Int>, label: String, startErr: Throwable?): List<String> {
        val out = ArrayList<String>()
        val team = assertNotNull(x.team)
        if (startErr != null) out += "$label: the next start threw: ${startErr::class.simpleName}: ${startErr.message?.take(160)}"
        if (x.d.app.snapshot.phase != AppPhase.UNLOCKED || x.d.app.content == null) out += "$label: the next start did not open the account (phase ${x.d.app.snapshot.phase})"
        val now = recs(x)
        val lost = unsentBefore - now.unsent.keys - x.d.home.taken
        if (lost.isNotEmpty()) out += "$label: the person's own changes lost: ${lost.size}"
        x.d.files.caches[x.held]?.let { h ->
            val records = runCatching { h.heldVaults() }.getOrElse { out += "$label: H cannot be read"; emptyList() }
            val ids = records.mapTo(HashSet()) { it.vault.vaultId }
            for (r in records) {
                val want = items[r.vault.vaultId] ?: if (r.vault.vaultId == team) 1 else null
                if (want != null && r.items.size != want) out += "$label: partial H: ${role(x, r.vault.vaultId)} holds ${r.items.size} items, had $want"
            }
            for ((k, _) in runCatching { h.clientStates("held.") }.getOrDefault(emptyList())) {
                val id = k.removePrefix("held.").substringAfter('.')
                if (id !in ids) out += "$label: orphan mark in H: ${k.substringBeforeLast('.')}.${role(x, id)}"
            }
        }
        x.d.app.vault?.takeIf { !it.closed && it.userId == x.user }?.let { v ->
            runCatching { v.copyForRun() }.getOrNull()?.let { c ->
                for ((k, value) in c.clientStates(ItemStore.TAKEN_AWAY_PREFIX)) {
                    val id = k.removePrefix(ItemStore.TAKEN_AWAY_PREFIX)
                    if (value == "1" && c.vaults().none { it.vaultId == id }) out += "$label: orphan taken-away mark: ${role(x, id)}"
                }
            }
        }
        PolicyWipeMarks(x.d.state).mark(x.origin, x.user)?.let { out += "$label: a wipe mark is left (${if (it.count == null) "owed" else "counted"})" }
        val c = x.d.app.content
        if (c != null) when (end) {
            End.WITHHELD -> {
                x.d.home.gone.remove(team)
                c.syncQuietly()
                if (!liveHas(x, team)) out += "$label: the vault the server serves again did not come back on the next pull"
            }
            End.OWNER_DELETED -> if (team !in x.d.home.gone) {
                c.syncQuietly()
                if (team !in recs(x).held && !liveHas(x, team)) out += "$label: the vault the server still serves did not come back on the next pull"
            }
            else -> {}
        }
        return out
    }

    /** Bob's records, byte for byte as the stores hold them (accounts stay separate). */
    private fun bobBytes(w: World): String = buildString {
        for (name in listOf(EngineVault.cacheName(w.d.app, w.bobOrigin, w.bob), EngineHeldStore.fileName(w.d.app, w.bobOrigin, w.bob))) {
            val c = w.d.files.caches[name] ?: continue
            append(name).append(": cursor=").append(c.cursor())
            append(c.vaults().sortedBy { it.vaultId }).append(c.grants().sortedBy { it.vaultId }).append(c.envelopes().sortedBy { it.itemId })
            append(c.queueInOrder()).append(c.heldVaults().sortedBy { it.vault.vaultId }).append(c.clientStates("").sortedBy { it.first })
            append('\n')
        }
        for (st in listOf(w.d.state, w.d.secure)) for (key in st.map.keys.sorted()) {
            val value = st.map.getValue(key)
            if (w.bob in key) append(key).append('=').append(value).append('\n')
            else value.split('\n').filter { w.bob in it }.forEach { append(key).append(':').append(it).append('\n') }
        }
    }

    // ---- the ends ----

    /** What the row's end shows or asks, read by [act]. */
    private class Said {
        var question: io.silencelen.andvari.core.app.SignOutCheck? = null
        var deletion: io.silencelen.andvari.core.app.DeletionScreen? = null
        var lostBefore: Recs? = null
        val red = ArrayList<String>()
    }

    /** The end's own act, armed (counted, faulted); [said] collects what it asked. */
    private suspend fun act(end: End, w: World, said: Said, armed: () -> Unit) {
        val d = w.d
        when (end) {
            End.SIGN_OUT -> {
                // True counts at the confirm: another write lands between the question and the confirm. Only at rest can it wait
                // unsent (the server down); under the rule a change cannot wait offline in memory, so there is none.
                if (d.app.vault?.keptAtRest == true) {
                    val first = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
                    d.home.down = true
                    saveIn(d, "between", null)
                    d.home.down = false
                    val stale = d.app.signOutConfirmed(first)
                    if (stale == PlainResult.DONE) said.red += "count: a confirm of a question taken before another write signed out (the count was not taken again)"
                }
                if (d.app.snapshot.phase != AppPhase.UNLOCKED) return
                said.lostBefore = recs(w)
                val check = assertNotNull(d.app.signOutCheck())
                said.question = check
                armed()
                d.app.signOutConfirmed(check)
            }
            End.ACCOUNT_DELETED -> {
                said.lostBefore = recs(w)
                val server = d.home.instance
                server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
                    """{"blockers":[],"deletedVaults":[],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
                server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
                try {
                    assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
                    val screen = assertNotNull(assertNotNull(d.app.snapshot.account).deletion)
                    said.deletion = screen
                    armed()
                    assertEquals(DeletionResult.DONE, d.app.settings.deleteAccount(screen, k.alice, k.strong, null))
                } finally {
                    server.override.remove(WireRoute.ACCOUNT_DELETE_PREVIEW)
                    server.override.remove(WireRoute.ACCOUNT_DELETE)
                }
            }
            End.SERVER_END -> {
                armed()
                d.app.keeper.endedByServer(w.origin)
                settle(d)
            }
            End.POLICY_REMOVAL -> {
                d.app.lock()
                d.home.forbid = true
                d.home.upAfterPolicy = true
                armed()
                d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
                settle(d)
            }
            End.POLICY_ALLOWS -> {
                d.app.lock()
                d.home.forbid = false
                armed()
                d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
                settle(d)
                if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
                d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
                settle(d)
            }
            End.WITHHELD -> {
                d.home.gone[assertNotNull(w.team)] = "removed"
                armed()
                assertNotNull(d.app.content).syncQuietly()
            }
            End.OWNER_DELETED -> {
                armed()
                ownerDeletes(d, assertNotNull(w.team))
            }
            End.EXPIRY -> {
                d.app.lock()
                d.home.instance.now = (if (w.familyDay > 0) w.familyDay else d.home.instance.now + 30 * day) + hour
                armed()
                d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
                settle(d)
            }
        }
    }

    /** After a restart: what lets the end converge (a removal resumes at the next opening). */
    private suspend fun afterStart(end: End, w: World) {
        when (end) {
            End.SIGN_OUT, End.ACCOUNT_DELETED, End.SERVER_END -> settle(w.d)
            // The lift is learned by one opening and taken back by the next one at rest, as the end itself does.
            End.POLICY_ALLOWS -> {
                if (w.d.app.snapshot.phase == AppPhase.LOCKED) runCatching { unlock(w.d) }
                settle(w.d)
                if (w.d.app.snapshot.phase == AppPhase.UNLOCKED) w.d.app.lock()
                runCatching { unlock(w.d) }
                settle(w.d)
            }
            else -> {
                if (w.d.app.snapshot.phase == AppPhase.LOCKED) runCatching { unlock(w.d) }
                settle(w.d)
            }
        }
    }

    // ---- one row ----

    private val log = ArrayList<String>()

    private suspend fun row(end: End, regime: Regime, s: Start, carry: Carry, stops: Boolean = true): List<String> {
        val name = "$end/$regime/$s/$carry"
        val red = ArrayList<String>()
        fun arm(w: World, stopAt: Int) {
            w.d.clock.armed = true
            w.d.clock.stopAt = stopAt
            w.d.clock.steps = 0
            w.d.clock.labels.clear()
            w.d.clock.carry = carry
            w.d.clock.faultOn = carry != Carry.WORKS
            val app = w.d.app
            w.d.clock.gate = if (end == End.POLICY_REMOVAL) ({ app.policyWipe.lock.held }) else ({ true })
            when (end) {
                End.POLICY_ALLOWS -> {
                    w.d.clock.readFile = w.held
                    w.d.clock.writeFile = w.copy
                }
                else -> {
                    w.d.clock.readFile = if (regime == Regime.F) w.held else w.copy
                    w.d.clock.writeFile = if (regime == Regime.F || end == End.POLICY_REMOVAL) w.held else w.copy
                }
            }
        }

        // The run with no stop: losses, counts, the carry and the words at once; the stops' reference after a restart; the second account throughout.
        val w = world(end, regime, s)
        val bobBefore = bobBytes(w)
        val before = recs(w)
        val takenBefore = w.d.home.taken.toSet()
        val said = Said()
        val thrown = runCatching { act(end, w, said) { arm(w, -1) } }.exceptionOrNull()
        w.d.clock.armed = false
        w.d.clock.faultOn = false
        if (thrown != null) red += (if (carry != Carry.WORKS && thrown.message?.contains("(injected)") == true) "INFO" else "") + "the end threw: ${thrown::class.simpleName}: ${thrown.message?.take(160)}"
        red += said.red
        val steps = ArrayList(w.d.clock.labels)
        val after = recs(w)
        val start = said.lostBefore ?: before
        val takenNow = w.d.home.taken - takenBefore
        val faulted = carry != Carry.WORKS && w.d.clock.faults > 0
        if (carry != Carry.WORKS && w.d.clock.faults == 0) red += "rig: the $carry fault was never met"
        // No silent loss: after = before minus exactly what the table says.
        val expectUnsent: Map<String, String>
        val expectHeld: Map<String, Int>
        when (end) {
            End.SIGN_OUT, End.ACCOUNT_DELETED -> {
                expectUnsent = emptyMap()
                expectHeld = emptyMap()
            }
            End.SERVER_END, End.POLICY_ALLOWS -> {
                expectUnsent = start.unsent.filterKeys { it !in takenNow }
                expectHeld = start.held
            }
            End.POLICY_REMOVAL -> {
                expectUnsent = start.unsent.filterKeys { it !in takenNow }
                expectHeld = start.held
            }
            End.WITHHELD, End.OWNER_DELETED -> {
                expectUnsent = start.unsent.filterKeys { it !in takenNow }
                // A failed carry moves nothing: the vault stays live where it was (checked below), or is held.
                expectHeld = if (faulted) start.held else start.held + (assertNotNull(w.team) to 1)
            }
            End.EXPIRY -> {
                expectUnsent = start.unsent.filterKeys { it !in takenNow }
                expectHeld = start.held - (w.family ?: "")
            }
        }
        val lostChanges = expectUnsent.keys - after.unsent.keys
        val gainedChanges = after.unsent.keys - expectUnsent.keys
        if (lostChanges.isNotEmpty()) red += "loss: changes lost: ${lostChanges.map { role(w, expectUnsent.getValue(it)) }}"
        if (gainedChanges.isNotEmpty()) red += "loss: changes that should have gone stay: ${gainedChanges.map { role(w, after.unsent.getValue(it)) }}"
        val heldLost = expectHeld.keys - after.held.keys
        val heldExtra = after.held.keys - expectHeld.keys - (if (faulted) setOfNotNull(w.team) else emptySet())
        if (faulted && (end == End.WITHHELD || end == End.OWNER_DELETED) && w.team !in after.held && !liveHas(w, assertNotNull(w.team))) red += "loss: the vault's copy is gone after a failed carry (neither live nor held)"
        if (heldLost.isNotEmpty()) red += "loss: held copies lost: ${heldLost.map { role(w, it) }}"
        if (heldExtra.isNotEmpty()) red += "loss: held copies that should have gone stay: ${heldExtra.map { role(w, it) }}"
        for ((id, n) in expectHeld) if (id in after.held && after.held[id] != n) red += "loss: held copy ${role(w, id)} has ${after.held[id]} items, had $n"
        // True counts: the count shown equals what the removal loses (asked first by the own ends; said by the removal's notice).
        when (end) {
            End.SIGN_OUT -> said.question?.let { q ->
                val changes = start.unsent.size
                val heldN = start.held.size
                if (q.unsentChanges != changes) red += "count: the sign-out's question counts ${q.unsentChanges} changes, it loses $changes"
                if (q.heldCopies != heldN) red += "count: the sign-out's question counts ${q.heldCopies} held copies, it loses $heldN"
                if ((changes > 0 || heldN > 0) && !q.needsConfirmation) red += "count: the sign-out asks nothing while it loses $changes changes and $heldN held copies"
                // The held line itself: its own key, and the count in its slot (another line's equal count never stands in).
                val heldLine = q.heldLine
                val heldKey = if (heldN == 1) CopyKey.SIGN_OUT_HELD_LOST_ONE else CopyKey.SIGN_OUT_HELD_LOST
                if (heldN > 0 && (heldLine?.key != heldKey || heldLine.values.firstOrNull() != heldN.toString())) red += "count line: no line of the sign-out's question counts the $heldN held copies it loses (${heldLine?.key} ${heldLine?.values})"
                if (heldN == 0 && heldLine != null) red += "words: the sign-out's question counts held copies while it loses none (${heldLine.key})"
                if (heldN > 0 && heldLine != null && "Recently removed" !in heldLine.english) red += "words: the sign-out's held line does not name the place the vaults are kept"
            }
            End.ACCOUNT_DELETED -> {
                val changes = start.unsent.size
                val heldN = start.held.size
                val sc = said.deletion
                if (sc == null) {
                    red += "count: the deletion's question was never shown"
                } else {
                    if (sc.unsentChanges != changes) red += "count: the deletion's question counts ${sc.unsentChanges} changes, it loses $changes"
                    if (sc.heldCopies != heldN) red += "count: the deletion's question counts ${sc.heldCopies} held copies, it loses $heldN"
                    // Each count in its own line's slot: the changes in {0} of the UNSENT line, the held copies in {1} of the HELD line.
                    val unsentKey = if (changes == 1) CopyKey.DELETION_UNSENT_ONE else CopyKey.DELETION_UNSENT
                    val heldKey = if (heldN == 1) CopyKey.DELETION_HELD_ONE else CopyKey.DELETION_HELD
                    if (changes > 0 && sc.countLines.none { it.key == unsentKey && it.values.getOrNull(0) == changes.toString() }) red += "words: no line of the deletion's question counts the $changes changes it loses"
                    if (heldN > 0 && sc.countLines.none { it.key == heldKey && it.values.getOrNull(1) == heldN.toString() }) red += "count line: no line of the deletion's question counts the $heldN held copies it loses"
                    if (changes == 0 && sc.countLines.any { it.key == CopyKey.DELETION_UNSENT || it.key == CopyKey.DELETION_UNSENT_ONE }) red += "words: the deletion's question counts changes while it loses none"
                    if (heldN == 0 && sc.countLines.any { it.key == CopyKey.DELETION_HELD || it.key == CopyKey.DELETION_HELD_ONE }) red += "words: the deletion's question counts held copies while it loses none"
                    if (heldN > 0 && sc.countLines.filter { it.key == heldKey }.any { "Recently removed" !in it.english }) red += "words: the deletion's held line does not name the place the vaults are kept"
                    if (sc.countLines.isNotEmpty() && sc.countLines.last().key != CopyKey.DELETION_COUNTS_CLOSE) red += "words: the deletion's closing line is not last"
                    if ((changes > 0 || heldN > 0) && sc.countLines.none { it.key == CopyKey.DELETION_COUNTS_CLOSE }) red += "words: the deletion's question does not say that it removes them without sending"
                    if (changes == 0 && heldN == 0 && sc.countLines.isNotEmpty()) red += "words: the deletion's question counts lines while nothing is lost"
                }
            }
            End.POLICY_REMOVAL -> if (!faulted) {
                val notice = d(w).app.snapshot.policyWipe
                if (notice == null) red += "count: no notice after the removal" else {
                    val lost = expectUnsent.size - expectUnsent.keys.count { it in after.unsent }
                    val hAfter = w.d.files.caches[w.held]?.heldVaults().orEmpty()
                    val pAfter = hAfter.sumOf { it.parked.size }
                    if (notice.notSent != lost) red += "count: the notice says ${notice.notSent} not sent, $lost were lost"
                    if (notice.held != hAfter.size) red += "count: the notice counts ${notice.held} held copies, H keeps ${hAfter.size}"
                    if (notice.parked != pAfter) red += "count: the notice counts ${notice.parked} parked, H keeps $pAfter"
                    val keys = notice.lines.map { it.key }
                    if (hAfter.isNotEmpty() && CopyKey.POLICY_COPY_REMOVED_NOTHING_LOST in keys) red += "words: 'nothing was lost' while held copies are kept"
                    if (pAfter > 0 && CopyKey.POLICY_COPY_REMOVED_ALL_SYNCED in keys) red += "words: 'every change had synced' while changes are parked"
                    if (hAfter.isNotEmpty() && notice.lines.none { hAfter.size.toString() in it.values }) red += "words: no line carries the held count ${hAfter.size}"
                }
            }
            else -> {}
        }
        // Carry first: a failed carry removes nothing, leaves the wipe owed and the copy sealed.
        if (faulted && end == End.POLICY_REMOVAL) {
            if (!copyHolds(w)) red += "carry: the copy was removed although its carry failed"
            if (!w.d.app.policyWipeOwed(w.origin, w.user)) red += "carry: the wipe is not owed after a failed carry"
            val c = w.d.app.content
            if (c != null && w.d.app.snapshot.phase == AppPhase.UNLOCKED) {
                val r = c.saveLogin(null, k.login("sealed"), null)
                if (r == ActionResult.Ok) red += "carry: a write landed in the copy after a failed carry (not sealed)"
            }
        }
        // The second account now, and the stops' reference after a restart.
        if (bobBytes(w) != bobBefore) red += "second account: Bob's records changed"
        restart(w.d)
        val startErr = runCatching { afterStart(end, w) }.exceptionOrNull()
        val reference = fingerprint(w)
        // The window (the row's vault "Team" neither held nor live after a restart): accepted only in ACCEPTED_UNDER_FORBID.
        val team = w.team
        val accepted = ACCEPTED_UNDER_FORBID[name]
        val referenceBesideTeam = team?.let { fingerprint(w, drop = it) }
        val seenWindow = ArrayList<String>()
        if (teamGone(w)) seenWindow += "no stop: Team is neither held nor live after the restart ($reference)"
        if (bobBytes(w) != bobBefore) red += "second account: Bob's records changed after a restart"
        val itemsBefore = before.held
        if (accepted != null) red += leftShape(end, w, start.unsent.keys - takenNow, itemsBefore, "no stop", startErr)
        val n = steps.size
        runCatching { w.d.app.close() }
        println("ROW $name | core: ${coreFunction[end]} | steps=$n | ${steps.joinToString(",").take(600)} | ref: $reference")
        // A stop after each durable step, then a fresh start: the same end state.
        if (stops) for (stopAt in 1..n) {
            val x = world(end, regime, s)
            val xBob = bobBytes(x)
            val xBefore = recs(x)
            val xTaken = x.d.home.taken.toSet()
            runCatching { act(end, x, Said()) { arm(x, stopAt) } }
            val label = x.d.clock.labels.getOrNull(stopAt - 1) ?: "?"
            restart(x.d)
            val xErr = runCatching { afterStart(end, x) }.exceptionOrNull()
            val got = fingerprint(x)
            if (got != reference) {
                // Different from the run with no stop in "Team" only, and "Team" lost on one side: the window.
                val teamOnly = team != null && x.team != null && fingerprint(x, drop = x.team) == referenceBesideTeam
                if (teamOnly && (teamGone(x) || seenWindow.isNotEmpty())) seenWindow += "restart after a stop at step $stopAt/$n ($label): $got"
                else red += "restart after a stop at step $stopAt/$n ($label): $got"
            } else if (teamGone(x) && seenWindow.isEmpty()) {
                seenWindow += "stop after step $stopAt/$n ($label): Team is neither held nor live after the restart"
            }
            if (bobBytes(x) != xBob) red += "second account: Bob's records changed (stop after step $stopAt)"
            if (accepted != null) {
                val xNewTaken = x.d.home.taken - xTaken
                red += leftShape(end, x, xBefore.unsent.keys - xNewTaken, xBefore.held, "stop after step $stopAt ($label)", xErr)
            }
            runCatching { x.d.app.close() }
        }
        when {
            accepted != null && seenWindow.isEmpty() -> red += "listed in ACCEPTED_UNDER_FORBID, but the window did not show"
            accepted != null -> {
                println("ACCEPTED $name | $accepted")
                seenWindow.forEach { println("ACCEPTED $name | $it") }
            }
            else -> seenWindow.forEach { red += "the held-copy window outside ACCEPTED_UNDER_FORBID: $it" }
        }
        red.filter { it.startsWith("INFO") }.forEach { println("INFO $name | ${it.removePrefix("INFO")}") }
        return red.filterNot { it.startsWith("INFO") }.map { "RED $name | $it" }.also { r -> r.forEach { println(it) } }
    }

    private fun d(w: World) = w.d

    /** The rows of [end] under [regime] with [carry]; each group is one test, so a run can take one group at a time. */
    private suspend fun matrix(end: End, regime: Regime, carry: Carry) {
        val red = ArrayList<String>()
        val group = rows(end).filter { it.first == regime && it.third == carry }
        assertTrue(group.isNotEmpty(), "rig: the group $end/$regime/$carry has rows")
        for ((r, s, c) in group) red += row(end, r, s, c)
        for (l in cannotOccur) println("CANNOT $l")
        if (red.isNotEmpty()) fail("${red.size} red in $end/$regime/$carry:\n" + red.joinToString("\n"))
    }

    /** Every row of the table is in exactly one group below. */
    @Test fun everyRowIsInOneGroup() {
        val groups = listOf(
            Triple(End.SIGN_OUT, Regime.A, Carry.WORKS), Triple(End.SIGN_OUT, Regime.F, Carry.WORKS),
            Triple(End.ACCOUNT_DELETED, Regime.A, Carry.WORKS), Triple(End.ACCOUNT_DELETED, Regime.F, Carry.WORKS),
            Triple(End.SERVER_END, Regime.A, Carry.WORKS), Triple(End.SERVER_END, Regime.F, Carry.WORKS),
            Triple(End.POLICY_REMOVAL, Regime.A, Carry.WORKS), Triple(End.POLICY_REMOVAL, Regime.A, Carry.READ_FAILS), Triple(End.POLICY_REMOVAL, Regime.A, Carry.FULL),
            Triple(End.POLICY_ALLOWS, Regime.F, Carry.WORKS), Triple(End.POLICY_ALLOWS, Regime.F, Carry.READ_FAILS), Triple(End.POLICY_ALLOWS, Regime.F, Carry.FULL),
            Triple(End.WITHHELD, Regime.A, Carry.WORKS), Triple(End.WITHHELD, Regime.A, Carry.READ_FAILS),
            Triple(End.WITHHELD, Regime.F, Carry.WORKS), Triple(End.WITHHELD, Regime.F, Carry.READ_FAILS), Triple(End.WITHHELD, Regime.F, Carry.FULL),
            Triple(End.OWNER_DELETED, Regime.A, Carry.WORKS), Triple(End.OWNER_DELETED, Regime.A, Carry.READ_FAILS), Triple(End.OWNER_DELETED, Regime.A, Carry.FULL),
            Triple(End.OWNER_DELETED, Regime.F, Carry.WORKS), Triple(End.OWNER_DELETED, Regime.F, Carry.READ_FAILS), Triple(End.OWNER_DELETED, Regime.F, Carry.FULL),
            Triple(End.EXPIRY, Regime.A, Carry.WORKS), Triple(End.EXPIRY, Regime.F, Carry.WORKS),
        )
        val all = End.entries.flatMap { e -> rows(e).map { Triple(e, it.first, it.third) } }.toSet()
        assertEquals(all, groups.toSet())
    }

    @Test fun signOutA() = runBlocking<Unit> { matrix(End.SIGN_OUT, Regime.A, Carry.WORKS) }
    @Test fun signOutF() = runBlocking<Unit> { matrix(End.SIGN_OUT, Regime.F, Carry.WORKS) }
    @Test fun accountDeletedA() = runBlocking<Unit> { matrix(End.ACCOUNT_DELETED, Regime.A, Carry.WORKS) }
    @Test fun accountDeletedF() = runBlocking<Unit> { matrix(End.ACCOUNT_DELETED, Regime.F, Carry.WORKS) }
    @Test fun serverEndA() = runBlocking<Unit> { matrix(End.SERVER_END, Regime.A, Carry.WORKS) }
    @Test fun serverEndF() = runBlocking<Unit> { matrix(End.SERVER_END, Regime.F, Carry.WORKS) }
    @Test fun policyRemovalWorks() = runBlocking<Unit> { matrix(End.POLICY_REMOVAL, Regime.A, Carry.WORKS) }
    @Test fun policyRemovalReadFails() = runBlocking<Unit> { matrix(End.POLICY_REMOVAL, Regime.A, Carry.READ_FAILS) }
    @Test fun policyRemovalFull() = runBlocking<Unit> { matrix(End.POLICY_REMOVAL, Regime.A, Carry.FULL) }
    @Test fun policyAllowsWorks() = runBlocking<Unit> { matrix(End.POLICY_ALLOWS, Regime.F, Carry.WORKS) }
    @Test fun policyAllowsReadFails() = runBlocking<Unit> { matrix(End.POLICY_ALLOWS, Regime.F, Carry.READ_FAILS) }
    @Test fun policyAllowsFull() = runBlocking<Unit> { matrix(End.POLICY_ALLOWS, Regime.F, Carry.FULL) }
    @Test fun withheldAWorks() = runBlocking<Unit> { matrix(End.WITHHELD, Regime.A, Carry.WORKS) }
    @Test fun withheldAReadFails() = runBlocking<Unit> { matrix(End.WITHHELD, Regime.A, Carry.READ_FAILS) }
    @Test fun withheldFWorks() = runBlocking<Unit> { matrix(End.WITHHELD, Regime.F, Carry.WORKS) }
    @Test fun withheldFReadFails() = runBlocking<Unit> { matrix(End.WITHHELD, Regime.F, Carry.READ_FAILS) }
    @Test fun withheldFFull() = runBlocking<Unit> { matrix(End.WITHHELD, Regime.F, Carry.FULL) }
    @Test fun ownerDeletedAWorks() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.A, Carry.WORKS) }
    @Test fun ownerDeletedAReadFails() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.A, Carry.READ_FAILS) }
    @Test fun ownerDeletedAFull() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.A, Carry.FULL) }
    @Test fun ownerDeletedFWorks() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.F, Carry.WORKS) }
    @Test fun ownerDeletedFReadFails() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.F, Carry.READ_FAILS) }
    @Test fun ownerDeletedFFull() = runBlocking<Unit> { matrix(End.OWNER_DELETED, Regime.F, Carry.FULL) }
    @Test fun expiryA() = runBlocking<Unit> { matrix(End.EXPIRY, Regime.A, Carry.WORKS) }
    @Test fun expiryF() = runBlocking<Unit> { matrix(End.EXPIRY, Regime.F, Carry.WORKS) }

    // ---- the single tests ----

    /** Under the rule no offline key opens H: after a restart with no connection, no held copy is read. */
    @Test fun noOfflineKeyOpensTheHeldStore() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.F, Start(false, true, false))
        val d = w.d
        assertTrue(d.files.has(w.held), "rig: H is kept")
        d.app.lock()
        restart(d)
        d.home.offline = true
        d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong)
        settle(d)
        d.app.content?.let { c ->
            assertTrue(c.state.held.none { it.readable }, "no held copy is read without the server: ${c.state.held.map { it.vaultId to it.readable }}")
            assertEquals(emptyList(), runCatching { c.heldItems(assertNotNull(w.family)).map { it.name } }.getOrDefault(emptyList()))
        }
    }

    /** The removal waits for a verified delta answer; [learn] HOLDS it (owed, sealed, nothing moved). */
    private suspend fun learnHolds(learn: Learn) {
        val w = world(End.WITHHELD, Regime.A, Start(true, false, false))
        val d = w.d
        d.app.policyWipe.requestMs = 1_000
        val before = recs(w)
        val teamItems = d.files.caches[w.copy]?.envelopes()?.count { it.vaultId == w.team }
        d.app.lock()
        d.home.gone[assertNotNull(w.team)] = "removed"
        d.home.forbid = true
        d.home.upAfterPolicy = true
        d.learn = learn
        runCatching { d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong) }
        runCatching { settle(d) }
        assertTrue(d.learnHits >= 1, "rig: the removal's delta read met the fault (syncs after the rule: ${d.syncsAfterForbid}; " +
            "owed=${d.app.policyWipeOwed(w.origin, w.user)} copy=${copyHolds(w)} phase=${d.app.snapshot.phase} " +
            "away=${d.files.caches[w.copy]?.let { EngineHeldStore.takenAway(it) }?.map { role(w, it) }} wait=${d.app.vault?.wipeWait})")
        val red = ArrayList<String>()
        if (!copyHolds(w)) red += "the copy was removed"
        if (d.files.caches[w.copy]?.envelopes()?.count { it.vaultId == w.team } != teamItems) red += "the withheld vault's items left the copy"
        if (!d.app.policyWipeOwed(w.origin, w.user)) red += "the wipe is not owed"
        val after = recs(w)
        val lost = before.unsent.keys - after.unsent.keys - d.home.taken
        if (lost.isNotEmpty()) red += "changes lost: ${lost.size}"
        d.app.content?.takeIf { d.app.snapshot.phase == AppPhase.UNLOCKED }?.let { c ->
            if (c.saveLogin(null, k.login("sealed"), null) == ActionResult.Ok) red += "a write landed (not sealed)"
        }
        if (red.isNotEmpty()) fail("learn before delete, $learn: the removal does not hold: $red")
    }

    @Test fun aDeltaReadThatThrowsHoldsTheWipe() = runBlocking<Unit> { learnHolds(Learn.THROWS) }

    @Test fun aDeltaAnswered410HoldsTheWipe() = runBlocking<Unit> { learnHolds(Learn.GONE_410) }

    @Test fun aDeltaReadThatTimesOutHoldsTheWipe() = runBlocking<Unit> { learnHolds(Learn.TIMEOUT) }

    @Test fun aFullAnswerHoldsTheWipe() = runBlocking<Unit> { learnHolds(Learn.FULL_ANSWER) }

    /**
     * A stale mark after a crash never removes anything and never hides H: a wipe owed left from before a lift (the
     * rule allows now), and a held-store mark with no store under it.
     */
    @Test fun aStaleMarkAfterACrashRemovesNothingAndHidesNothing() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.A, Start(true, true, true))
        val d = w.d
        val before = recs(w)
        d.app.lock()
        PolicyWipeMarks(d.state).owe(w.origin, w.user)
        d.state.set("ovh.held.store|${w.origin}|${w.user}", "1")
        restart(d)
        unlock(d)
        settle(d)
        val after = recs(w)
        val red = ArrayList<String>()
        if (!copyHolds(w)) red += "the copy was removed"
        if ((before.unsent.keys - after.unsent.keys - d.home.taken).isNotEmpty()) red += "changes lost"
        if ((before.held.keys - after.held.keys).isNotEmpty()) red += "held copies lost: ${(before.held.keys - after.held.keys).map { role(w, it) }}"
        val shown = assertNotNull(d.app.content).state.held.map { it.vaultId }.toSet()
        if (assertNotNull(w.family) !in shown) red += "the held copy is hidden"
        if (red.isNotEmpty()) fail("a stale mark: $red")
    }

    /** No orphan H: a held store left by a removal is shown from the account's opening (here with the copy kept off). */
    @Test fun everyHeldStoreIsShownFromItsAccountsOpening() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.F, Start(false, true, true))
        val d = w.d
        assertTrue(d.files.has(w.held), "rig: H is kept")
        val inH = assertNotNull(d.files.caches[w.held]).heldVaults().map { it.vault.vaultId }.toSet()
        d.app.lock()
        d.consent = false
        d.home.forbid = false
        unlock(d)
        settle(d)
        d.app.lock()
        unlock(d)
        settle(d)
        val shown = assertNotNull(d.app.content).state.held.map { it.vaultId }.toSet()
        val stillInH = d.files.caches[w.held]?.heldVaults()?.map { it.vault.vaultId }?.toSet().orEmpty()
        val orphan = (inH intersect stillInH) - shown
        if (orphan.isNotEmpty()) fail("orphan held store: held copies at rest that the opening does not show: ${orphan.map { role(w, it) }}")
    }

    /**
     * A served deletion is a newer change; the take-back row: "Work" is withheld
     * with a change of its item parked (refused by the server, kept), held through the rule's removal; while it is held,
     * the server deletes that item ([forever]: the row is served with no body, as after "delete forever"; else a plain
     * delete, the body kept for the Trash), and serves the vault again as the rule allows the copy again. The take-back
     * (EngineHeldStore.takeBack, then the pull's return step in ItemEngine) never brings the item back from the held copy,
     * and never sends the parked change as a re-creation.
     */
    private suspend fun servedDeletionIsNewerAtTakeBack(forever: Boolean) {
        val t = takenBackAfterAServedDeletion(forever)
        val w = t.w
        val d = w.d
        val work = t.work
        val itemId = t.itemId
        val parked = t.parked
        val pushedBefore = t.pushedBefore
        val red = ArrayList<String>()
        val c = assertNotNull(d.app.content)
        if (c.state.held.any { it.vaultId == work }) {
            if (runCatching { c.heldItems(work) }.getOrDefault(emptyList()).any { it.itemId == itemId }) red += "the held copy still shows the deleted item"
        }
        val live = d.files.caches[w.copy]?.envelopes()?.firstOrNull { it.itemId == itemId }
        if (live != null && !live.deleted) red += "the deleted item came back into the copy"
        val sent = d.home.pushed.drop(pushedBefore).filter { it.second in parked }
        if (sent.isNotEmpty()) red += "the parked change was sent: $sent"
        if (d.home.items[itemId]?.deleted != true) red += "the server's item was made again"
        // Not sent, and not dropped either: it stays parked with its held copy and counted, until that copy's own day.
        val keptNow = recs(w).unsent
        if (!keptNow.keys.containsAll(parked)) red += "the parked change was dropped unsent and uncounted: kept now ${keptNow.keys.intersect(parked)} of $parked"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted == null || counted < parked.size) red += "the sign-out's question does not count the parked change (it counts $counted)"
        // As every held copy with a change parked in it, it has no end day (the holding area's pruning never ends one): past
        // its day the change is still kept, still counted, and still never sent.
        val ends = d.files.caches[w.copy]?.getHeld(work)?.expungeAt
        if (ends == null) red += "the held record that keeps the parked change is gone" else {
            d.app.lock()
            d.home.instance.now = ends + hour
            unlock(d)
            settle(d)
            if (!recs(w).unsent.keys.containsAll(parked)) red += "the parked change was dropped at its held copy's day"
            if (d.home.pushed.drop(pushedBefore).any { it.second in parked }) red += "the parked change was sent after its held copy's day"
        }
        if (red.isNotEmpty()) fail("take-back (${if (forever) "deleted forever" else "deleted"}): $red")
    }

    /** What [takenBackAfterAServedDeletion] leaves: the world, the vault "Work", its item the server deleted, the change parked for it. */
    private class TakenBack(val w: World, val work: String, val itemId: String, val parked: Set<String>, val pushedBefore: Int)

    /**
     * The take-back row's world (see [servedDeletionIsNewerAtTakeBack]): "Work" withheld with a change of its item parked,
     * held through the rule's removal; the server deletes that item while it is held, serves the vault again, and the
     * rule allows the copy again; two openings at rest take it back. "Work" is live again, and its held record keeps only
     * the change parked for the deleted item.
     */
    private suspend fun takenBackAfterAServedDeletion(forever: Boolean): TakenBack {
        val w = world(End.SERVER_END, Regime.A, Start(false, false, false))
        val d = w.d
        val work = newVault(d, "Work")
        w.roles[work] = "Work"
        val itemId = assertNotNull(d.files.caches[w.copy]?.envelopes()?.firstOrNull { it.vaultId == work && !it.deleted }, "rig: Work's item").itemId
        d.home.gone[work] = "removed"
        // Saved before the device learns it is withheld: the server refuses it, and it is kept.
        assertNotNull(d.app.content).saveLogin(itemId, k.login("Work-edit"), work)
        assertNotNull(d.app.content).syncQuietly()
        val parked = recs(w).unsent.filterValues { it == work }.keys
        assertTrue(parked.isNotEmpty(), "rig: the change of Work's item waits, refused: ${recs(w).unsent}")
        removalByRule(d)
        d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
        assertTrue(assertNotNull(d.files.caches[w.held]).heldVaults().any { it.vault.vaultId == work }, "rig: Work is held in H")
        // While it is held: the server deletes the item, then serves the vault again; the rule allows the copy again.
        val row = assertNotNull(d.home.items[itemId], "rig: the server holds the item")
        d.home.items[itemId] = row.copy(rev = d.home.rev++, deleted = true, blob = if (forever) null else row.blob)
        d.home.gone.remove(work)
        val pushedBefore = d.home.pushed.size
        d.app.lock()
        d.home.forbid = false
        unlock(d)
        settle(d)
        d.app.lock()
        unlock(d)
        settle(d)
        return TakenBack(w, work, itemId, parked, pushedBefore)
    }

    /**
     * [takenBackAfterAServedDeletion], checked: "Work" is live again in the copy, and its held record keeps only the change
     * parked for the item the server deleted (no items).
     */
    private suspend fun keptOnlyForAParkedChange(): TakenBack {
        val t = takenBackAfterAServedDeletion(forever = false)
        val c = assertNotNull(t.w.d.files.caches[t.w.copy], "rig: the copy at rest")
        assertTrue(c.vaults().any { it.vaultId == t.work }, "rig: Work is live again")
        val r = assertNotNull(c.getHeld(t.work), "rig: the held record that keeps the parked change")
        assertTrue(r.items.isEmpty() && r.parked.map { it.mutationId }.toSet() == t.parked, "rig: the record keeps only the parked change (${r.items.size} items, ${r.parked.size} parked)")
        return t
    }

    /** The change of the live vault "Work" the server refused: written, then answered by a sync. */
    private suspend fun refusedWriteTo(t: TakenBack): Pair<ActionResult, Set<String>> {
        val d = t.w.d
        val c = assertNotNull(d.app.content)
        d.refusePushTo = t.work
        val before = recs(t.w).unsent.keys
        val saved = c.saveLogin(null, k.login("Work-new"), t.work)
        c.syncQuietly()
        val mine = recs(t.w).unsent.filterValues { it == t.work }.keys - before
        assertTrue(d.home.pushed.any { it.second in mine && it.third == "denied" } || mine.isEmpty(), "rig: the write was pushed and refused")
        return saved to mine
    }

    /**
     * A record kept only for the change parked for an item the server deleted, for a vault live again: a write to that
     * vault the server refuses is the live vault's refusal. It is said, and kept in the vault's own queue; it is not parked
     * with the record. The kept change stays kept and counted.
     */
    @Test fun aRefusedWriteToAVaultLiveAgainIsNotParkedWithItsKeptChange() = runBlocking<Unit> {
        val t = keptOnlyForAParkedChange()
        val d = t.w.d
        d.app.vault?.items?.clearNotices()
        val (saved, mine) = refusedWriteTo(t)
        val red = ArrayList<String>()
        if (mine.size != 1) red += "rig: the refused write is not kept as one change (${mine.size})"
        val r = d.files.caches[t.w.copy]?.getHeld(t.work)
        if (r != null && r.parked.any { it.mutationId in mine }) red += "the refused write was parked with the record kept for the deleted item's change"
        val queue = d.files.caches[t.w.copy]?.queueInOrder()?.map { it.first.mutationId }.orEmpty()
        if (!queue.containsAll(mine)) red += "the refused write is not kept in the vault's own queue"
        val kinds = d.app.vault?.items?.notices()?.filter { it.vaultId == t.work }?.map { it.kind }.orEmpty()
        if (saved == ActionResult.Ok && ItemNotice.WRITE_DENIED !in kinds) red += "the refusal is not said (the write answered $saved; notices $kinds)"
        if (!recs(t.w).unsent.keys.containsAll(t.parked)) red += "the kept change is no longer kept"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted == null || counted < t.parked.size + mine.size) red += "the sign-out's question counts $counted changes, ${t.parked.size + mine.size} wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a refused write to a vault live again: $red")
    }

    /**
     * The same record at the pulls after such a refusal: it is not taken back again, so no line says that the vault, which
     * never left, was restored, and nothing of it is put back in the queue.
     */
    @Test fun aRecordKeptForAParkedChangeIsNotRestoredAtEachPull() = runBlocking<Unit> {
        val t = keptOnlyForAParkedChange()
        val d = t.w.d
        refusedWriteTo(t)
        d.app.vault?.items?.clearNotices()
        val c = assertNotNull(d.app.content)
        c.syncQuietly()
        c.syncQuietly()
        val red = ArrayList<String>()
        val restored = d.app.vault?.items?.notices()?.count { it.vaultId == t.work && it.kind == ItemNotice.RESTORED } ?: 0
        if (restored > 0) red += "the vault that never left is said to be restored ($restored times in two pulls)"
        val queue = d.files.caches[t.w.copy]?.queueInOrder()?.map { it.first.mutationId }.orEmpty()
        if (queue.any { it in t.parked }) red += "the kept change was put back in the queue"
        if (!recs(t.w).unsent.keys.containsAll(t.parked)) red += "the kept change is no longer kept"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a record kept for a parked change, at the next pulls: $red")
    }

    /** The changes waiting for the live vault "Work" are read from its own queue, not from the record kept for the parked change. */
    @Test fun theWaitingChangesOfAVaultLiveAgainAreItsQueues() = runBlocking<Unit> {
        val t = keptOnlyForAParkedChange()
        val d = t.w.d
        d.home.down = true
        saveIn(d, "Work-waits", t.work)
        d.home.down = false
        val queued = assertNotNull(d.files.caches[t.w.copy]).pending().filter { it.vaultId == t.work }.map { it.itemId }.toSet()
        val red = ArrayList<String>()
        if (queued.isEmpty()) red += "rig: no change of Work waits in the queue"
        val answer = assertNotNull(d.app.vault).items.waitingChanges(t.work)
        if (!answer.containsAll(queued)) red += "the waiting changes of the live vault are ${answer.size} (read from the record), the queue holds ${queued.size}"
        if (!recs(t.w).unsent.keys.containsAll(t.parked)) red += "the kept change is no longer kept"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("waiting changes of a vault live again: $red")
    }

    /**
     * "Recently removed" does not list the live vault "Work" (its record keeps only a parked change, no items), and the
     * sign-out's question counts no vault kept there; the kept change is still counted among the changes.
     */
    @Test fun aVaultLiveAgainIsNotListedAsRemoved() = runBlocking<Unit> {
        val t = keptOnlyForAParkedChange()
        val d = t.w.d
        val red = ArrayList<String>()
        val c = assertNotNull(d.app.content)
        if (c.state.held.any { it.vaultId == t.work }) red += "Recently removed lists the live vault"
        val q = d.app.signOutCheck()
        if (q?.heldCopies != 0) red += "the sign-out's question counts ${q?.heldCopies} vaults kept under Recently removed, none is listed there"
        val changes = q?.unsentChanges
        if (changes == null || changes < t.parked.size) red += "the sign-out's question does not count the kept change ($changes)"
        if (!recs(t.w).unsent.keys.containsAll(t.parked)) red += "the kept change is no longer kept"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a vault live again: $red")
    }

    /** What [parkedDeletionAtTakeBack] leaves: the world, "Work", the deletion parked, the change parked (if any), the pushes before the take-back. */
    private class ParkedDeletion(val w: World, val work: String, val deletion: String, val edit: String?, val pushedBefore: Int)

    /**
     * "Work" holds two items. This device deletes the first: the server takes the deletion, but its answer never comes
     * back, so the deletion stays queued here. With [withEdit], a change of the second item is saved next. The server
     * withholds "Work" and refuses what is sent for it, and the rule's removal carries "Work" into H with what waits
     * parked. While it is held, the server serves the first item deleted (deleted forever where [forever]), and with
     * [withEdit] the second item too; then it serves "Work" again and the rule allows the copy again: two openings at
     * rest take it back.
     */
    private suspend fun parkedDeletionAtTakeBack(forever: Boolean, withEdit: Boolean): ParkedDeletion {
        val w = world(End.SERVER_END, Regime.A, Start(false, false, false))
        val d = w.d
        val work = newVault(d, "Work")
        w.roles[work] = "Work"
        saveIn(d, "Work-second", work)
        assertNotNull(d.app.content).syncQuietly()
        val rows = assertNotNull(d.files.caches[w.copy]).envelopes().filter { it.vaultId == work && !it.deleted }
        assertEquals(2, rows.size, "rig: Work holds two items")
        val first = rows[0].itemId
        val second = rows[1].itemId
        val firstRow = assertNotNull(d.home.items[first], "rig: the server holds the first item")
        d.takeWithNoAnswerFor = work
        assertNotNull(d.app.content).deleteItem(first)
        d.takeWithNoAnswerFor = null
        val queued = assertNotNull(d.files.caches[w.copy]).pending()
        val deletion = assertNotNull(queued.singleOrNull { it.itemId == first && it.op == "delete" }, "rig: the deletion waits in the queue (${queued.map { it.op }})").mutationId
        assertTrue(d.home.items[first]?.deleted == true, "rig: the server took the deletion")
        d.home.gone[work] = "removed"
        if (withEdit) assertNotNull(d.app.content).saveLogin(second, k.login("Work-edit"), work)
        assertNotNull(d.app.content).syncQuietly()
        val waiting = recs(w).unsent.filterValues { it == work }.keys
        assertTrue(deletion in waiting, "rig: the deletion still waits once the server withheld Work ($waiting)")
        val edit = if (withEdit) assertNotNull((waiting - deletion).singleOrNull(), "rig: the change of the second item waits ($waiting)") else null
        removalByRule(d)
        d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
        val inH = assertNotNull(d.files.caches[w.held]).heldVaults().firstOrNull { it.vault.vaultId == work }
        assertTrue(inH != null && inH.parked.any { it.mutationId == deletion }, "rig: Work is held in H with the deletion parked (${inH?.parked?.map { it.op }})")
        if (edit != null) assertTrue(inH!!.parked.any { it.mutationId == edit }, "rig: the change of the second item is parked in H")
        d.home.items[first] = firstRow.copy(rev = d.home.rev++, deleted = true, blob = if (forever) null else firstRow.blob)
        if (withEdit) {
            val row = assertNotNull(d.home.items[second], "rig: the server holds the second item")
            d.home.items[second] = row.copy(rev = d.home.rev++, deleted = true, blob = if (forever) null else row.blob)
        }
        d.home.gone.remove(work)
        val pushedBefore = d.home.pushed.size
        d.app.lock()
        d.home.forbid = false
        unlock(d)
        settle(d)
        d.app.lock()
        unlock(d)
        settle(d)
        assertTrue(assertNotNull(d.files.caches[w.copy]).vaults().any { it.vaultId == work }, "rig: Work is live again")
        return ParkedDeletion(w, work, deletion, edit, pushedBefore)
    }

    /**
     * This device's own deletion, taken by the server with no answer, parked when "Work" left and taken back once the
     * server serves "Work" again with that item deleted: the deletion already happened, so it is dropped. No change
     * stays parked for it, and no record is kept for it.
     */
    @Test fun aParkedDeletionOfAnItemTheServerDeletedIsDroppedAtTakeBack() = runBlocking<Unit> {
        val t = parkedDeletionAtTakeBack(forever = false, withEdit = false)
        val d = t.w.d
        val red = ArrayList<String>()
        if (t.deletion in recs(t.w).unsent) red += "the deletion is still kept as a change that waits"
        val r = d.files.caches[t.w.copy]?.getHeld(t.work)
        if (r != null) red += "a record is still kept for it (${r.items.size} items, parked: ${r.parked.map { it.op }})"
        if (d.files.caches[t.w.held]?.heldVaults()?.any { it.vault.vaultId == t.work } == true) red += "H still keeps Work"
        if (d.home.pushed.drop(t.pushedBefore).any { it.second == t.deletion }) red += "the deletion was sent again"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a parked deletion of an item the server deleted: $red")
    }

    /**
     * As above with the item deleted forever, and a change of another item the server deleted parked beside the
     * deletion: the deletion is dropped, the change stays parked and counted.
     */
    @Test fun aParkedEditOfAnItemTheServerDeletedStaysWhenTheDeletionIsDropped() = runBlocking<Unit> {
        val t = parkedDeletionAtTakeBack(forever = true, withEdit = true)
        val d = t.w.d
        val edit = assertNotNull(t.edit)
        val red = ArrayList<String>()
        val now = recs(t.w).unsent
        if (t.deletion in now) red += "the deletion is still kept as a change that waits"
        if (edit !in now) red += "the change of the item the server deleted is no longer kept"
        val r = d.files.caches[t.w.copy]?.getHeld(t.work)
        if (r == null || r.parked.map { it.mutationId } != listOf(edit) || r.items.isNotEmpty()) {
            red += "the record does not keep the change alone (${r?.items?.size} items, parked: ${r?.parked?.map { it.op }})"
        }
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted == null || counted < 1) red += "the sign-out's question counts $counted changes, the change waits"
        if (d.home.pushed.drop(t.pushedBefore).any { it.second == t.deletion || it.second == edit }) red += "a parked change was sent"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a parked change beside a dropped deletion: $red")
    }

    /**
     * Under the rule (the opening in memory, the held copies in H): "Work" is live again, and its held record in H keeps
     * only the change parked for an item the server deleted. The server withholds "Work", then serves it again. The
     * parked change is never lost: it stays kept and counted.
     */
    @Test fun aRecordKeptForAParkedChangeKeepsItWhenTheVaultIsWithheldAndServedAgain() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.A, Start(false, false, false))
        val d = w.d
        val work = newVault(d, "Work")
        w.roles[work] = "Work"
        val itemId = assertNotNull(d.files.caches[w.copy]?.envelopes()?.firstOrNull { it.vaultId == work && !it.deleted }, "rig: Work's item").itemId
        d.home.gone[work] = "removed"
        assertNotNull(d.app.content).saveLogin(itemId, k.login("Work-edit"), work)
        assertNotNull(d.app.content).syncQuietly()
        val parked = recs(w).unsent.filterValues { it == work }.keys
        assertTrue(parked.isNotEmpty(), "rig: the change of Work's item waits, refused: ${recs(w).unsent}")
        removalByRule(d)
        d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
        // While it is held: the server deletes the item, then serves the vault again; the rule still forbids the copy.
        val row = assertNotNull(d.home.items[itemId], "rig: the server holds the item")
        d.home.items[itemId] = row.copy(rev = d.home.rev++, deleted = true)
        d.home.gone.remove(work)
        d.app.lock()
        unlock(d)
        settle(d)
        val c = assertNotNull(d.app.content)
        c.syncQuietly()
        assertTrue(assertNotNull(d.app.vault).let { !it.keptAtRest && it.copyForRun().vaults().any { v -> v.vaultId == work } }, "rig: Work is live in the opening in memory")
        val r0 = assertNotNull(d.files.caches[w.held]?.getHeld(work), "rig: H keeps the record of the parked change")
        assertTrue(r0.items.isEmpty() && r0.parked.map { it.mutationId }.toSet() == parked, "rig: the record keeps only the parked change (${r0.items.size} items, ${r0.parked.size} parked)")
        // The server withholds "Work", then serves it again.
        d.home.gone[work] = "removed"
        c.syncQuietly()
        val away = assertNotNull(d.app.vault).copyForRun().clientState(ItemStore.TAKEN_AWAY_PREFIX + work) == "1"
        d.home.gone.remove(work)
        c.syncQuietly()
        c.syncQuietly()
        val red = ArrayList<String>()
        if (!away) red += "rig: Work was not withheld in the opening"
        val lost = parked - recs(w).unsent.keys - d.home.taken
        if (lost.isNotEmpty()) red += "the parked change was lost (H keeps Work: ${d.files.caches[w.held]?.getHeld(work) != null})"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted == null || counted < parked.size) red += "the sign-out's question counts $counted changes, ${parked.size} parked wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a record kept for a parked change, withheld and served again: $red")
    }

    /**
     * A policy removal over a record kept only for the change parked for an item the server deleted (its vault live
     * again): nothing is under Recently removed, so the notice says the change alone, with the words for a change whose
     * item was deleted, and never "Nothing was lost" beside an unsent line.
     */
    @Test fun aRemovalOverARecordKeptForAParkedChangeSaysTheChangeAlone() = runBlocking<Unit> {
        val t = keptOnlyForAParkedChange()
        val d = t.w.d
        removalByRule(d)
        val red = ArrayList<String>()
        val notice = d.app.snapshot.policyWipe
        if (notice == null) red += "no notice after the removal" else {
            val keys = notice.lines.map { it.key.name }
            val want = listOf("POLICY_COPY_REMOVED_SYNCED_EXCEPT_PARKED", "POLICY_COPY_PARKED_DELETED_ONE")
            if (keys != want) red += "the notice says $keys (held=${notice.held}, parked=${notice.parked}), not $want"
            if ("POLICY_COPY_REMOVED_NOTHING_LOST" in keys && keys.size > 1) red += "'Nothing was lost' beside an unsent line"
            if (keys.any { it.startsWith("POLICY_COPY_HELD_") }) red += "a line about what is kept under Recently removed, where nothing is"
            if (notice.lines.firstOrNull()?.values?.contains(notice.serverName) != true) red += "the first line does not carry the server's name"
        }
        if (!recs(t.w).unsent.keys.containsAll(t.parked)) red += "the kept change is no longer kept"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a removal over a record kept for a parked change: $red")
    }

    @Test fun anItemDeletedOnTheServerWhileHeldStaysDeletedAtTakeBack() = runBlocking<Unit> { servedDeletionIsNewerAtTakeBack(forever = false) }

    @Test fun anItemDeletedForeverOnTheServerWhileHeldStaysDeletedAtTakeBack() = runBlocking<Unit> { servedDeletionIsNewerAtTakeBack(forever = true) }

    /** The line per row, for each starting state of the removal and of the sign-out (no stop). */
    @Test fun theLinePerRow() = runBlocking<Unit> {
        val red = ArrayList<String>()
        for (s in startsA) {
            red += row(End.POLICY_REMOVAL, Regime.A, s, Carry.WORKS, stops = false).filter { "| words:" in it || "| count" in it }
            red += row(End.SIGN_OUT, Regime.A, s, Carry.WORKS, stops = false).filter { "| words:" in it || "| count" in it }
        }
        if (red.isNotEmpty()) fail("${red.size} lines:\n" + red.joinToString("\n"))
    }

    // ---- a held count that cannot be told, a copy that cannot be read, a write while a run holds the lock ----

    private fun keyName(line: io.silencelen.andvari.core.app.CopyLine?): String? = line?.key?.name

    /** The server's answers to the deletion's preview and to the deletion itself, for [block]. */
    private suspend fun <T> withDeletionAnswers(d: Device, block: suspend () -> T): T {
        val server = d.home.instance
        server.override[WireRoute.ACCOUNT_DELETE_PREVIEW] = WireResult.Ok(
            """{"blockers":[],"deletedVaults":[],"leftVaults":[],"memberships":[],"totpRequired":false}""", 200)
        server.override[WireRoute.ACCOUNT_DELETE] = WireResult.Ok("""{"deletedAt":1}""", 200)
        try {
            return block()
        } finally {
            server.override.remove(WireRoute.ACCOUNT_DELETE_PREVIEW)
            server.override.remove(WireRoute.ACCOUNT_DELETE)
        }
    }

    /** Locked, the held copies cannot be counted without opening the copy: the sign-out's question says that kept vaults may go. */
    @Test fun aLockedSignOutSaysThatKeptVaultsMayGo() = runBlocking<Unit> {
        val w = world(End.SIGN_OUT, Regime.A, Start(false, true, false))
        val d = w.d
        d.app.lock()
        val q = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
        val red = ArrayList<String>()
        if (q.heldCopies != null) red += "rig: locked, the held count is told (${q.heldCopies})"
        if (!q.needsConfirmation) red += "the sign-out asks nothing"
        if (keyName(q.heldLine) != "SIGN_OUT_HELD_UNKNOWN") red += "no line says that kept vaults may go (${keyName(q.line)}, ${keyName(q.heldLine)})"
        if (red.isNotEmpty()) fail("held count unknown, locked: $red")
    }

    /**
     * The held copies cannot be read (the copy's holding area throws): the sign-out's question and the deletion's say that
     * kept vaults may go, the deletion's with its closing line after it.
     */
    @Test fun aHeldCountThatCannotBeReadIsSaidAtTheSignOutAndTheDeletion() = runBlocking<Unit> {
        val w = world(End.ACCOUNT_DELETED, Regime.A, Start(false, true, false))
        val d = w.d
        val red = ArrayList<String>()
        d.clock.carry = Carry.READ_FAILS
        d.clock.readFile = w.copy
        d.clock.gate = { true }
        d.clock.faultOn = true
        try {
            val q = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
            if (q.heldCopies != null) red += "rig: the held count is told (${q.heldCopies})"
            if (!q.needsConfirmation) red += "the sign-out asks nothing"
            if (keyName(q.heldLine) != "SIGN_OUT_HELD_UNKNOWN") red += "sign-out: no line says that kept vaults may go (${keyName(q.line)}, ${keyName(q.heldLine)})"
            withDeletionAnswers(d) {
                assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
                val sc = assertNotNull(assertNotNull(d.app.snapshot.account).deletion, "the deletion's question")
                if (sc.heldCopies != null) red += "rig: the deletion's held count is told (${sc.heldCopies})"
                val keys = sc.countLines.map { it.key.name }
                if ("DELETION_HELD_UNKNOWN" !in keys) red += "deletion: no line says that kept vaults may go ($keys)"
                if (keys.lastOrNull() != "DELETION_COUNTS_CLOSE") red += "deletion: the closing line is not last ($keys)"
            }
        } finally {
            d.clock.faultOn = false
        }
        if (d.clock.faults == 0) red += "rig: the read failure was never met"
        if (red.isNotEmpty()) fail("held count unknown: $red")
    }

    /**
     * One removal over a session its server ended as it served a rule that forbids the copy (the removal then runs with no
     * vault open, so it opens the copy's file itself). [at]: the run's [at]-th opening of the copy fails (the copy cannot
     * be opened there); null: none fails. [qWaits]: the copy's queue still waits when the run starts (no push answers
     * before the rule is read, and the ended session sends nothing after it). [before]: called with the world just before
     * the run. Returns the world after the run.
     */
    private suspend fun removalOverAnEndedSession(at: Int?, qWaits: Boolean = false, before: (World) -> Unit = {}): World {
        val w = world(End.SERVER_END, Regime.A, Start(true, true, true))
        val d = w.d
        d.app.lock()
        before(w)
        d.home.forbid = true
        d.home.upAfterPolicy = true
        d.endAtPolicy = true
        if (qWaits) d.home.down = true
        // The openings of the copy while the run that found it not stopped holds the lock, in order.
        d.clock.openFails = { name ->
            if (name == w.copy && d.app.policyWipe.runningOver(w.origin, w.user)) {
                d.clock.opensSeen++
                d.clock.opensSeen == at
            } else {
                false
            }
        }
        runCatching { d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong) }
        runCatching { settle(d) }
        d.clock.openFails = null
        return w
    }

    /**
     * The copy cannot be opened at one of the removal's openings of it, each in turn (the reading of its stop, the reading
     * for the count, the carry, the removal's own): a held copy is never lost. Where the reading for the count or the
     * carry cannot open the copy, what it holds cannot be told or carried: nothing is removed, the wipe stays owed and the
     * copy stays whole. A removal that goes on says so in its notice.
     */
    @Test fun aCopyThatCannotBeOpenedIsNotRemoved() = runBlocking<Unit> {
        val clean = removalOverAnEndedSession(null)
        val opens = clean.d.files.deletedAfter[clean.copy]
        assertNotNull(opens, "rig: with nothing failing, the removal ends with the copy removed (owed=${clean.d.app.policyWipeOwed(clean.origin, clean.user)})")
        assertTrue(opens >= 1, "rig: the removal opens the copy before it removes it ($opens)")
        val cleanHeld = recs(clean).held.keys.map { role(clean, it) }.sorted()
        runCatching { clean.d.app.close() }
        val red = ArrayList<String>()
        for (at in 1..opens) {
            val w = removalOverAnEndedSession(at)
            val d = w.d
            val label = "opening $at of $opens fails"
            if (d.clock.openFaults != 1) red += "rig: $label: ${d.clock.openFaults} openings failed"
            val held = recs(w).held.keys.map { role(w, it) }.sorted()
            if (held != cleanHeld) red += "$label: the held copies are $held, they were $cleanHeld"
            val removed = !copyHolds(w)
            if (removed && d.app.snapshot.policyWipe == null) red += "$label: the copy was removed with no notice"
            if (!removed && !d.app.policyWipeOwed(w.origin, w.user)) red += "$label: the copy stays, and the wipe is not owed"
            println("UNOPENABLE $label: removed=$removed owed=${d.app.policyWipeOwed(w.origin, w.user)} held=$held notice=${d.app.snapshot.policyWipe?.let { "notSent=${it.notSent} cannotTell=${it.cannotTell} held=${it.held}" }}")
            runCatching { d.app.close() }
        }
        if (red.isNotEmpty()) fail("a copy that cannot be opened: $red")
    }

    /**
     * The removal's reading of the copy for the count fails (the copy cannot be opened there) while two changes of a vault
     * still served wait in its queue: what waits cannot be told, sent or carried, so nothing may go. The removal holds:
     * nothing is removed, the changes are all still there, the held copies too, and the wipe stays owed.
     */
    @Test fun aCountThatCannotOpenTheCopyHoldsTheWipe() = runBlocking<Unit> {
        // Which opening of the run is the count's: the one after the reading of the copy's stop (see the test above).
        var before: Recs? = null
        val w = removalOverAnEndedSession(2, qWaits = true) { before = recs(it) }
        val d = w.d
        val start = assertNotNull(before)
        val red = ArrayList<String>()
        if (d.clock.openFaults != 1) red += "rig: ${d.clock.openFaults} openings failed"
        if (!hasFrameOf(d.clock.openFaultStack, "EnginePolicyWipe", "readCopy")) red += "rig: the failed opening is not the count's (${d.clock.openFaultAt})"
        val waiting = start.unsent.filterValues { role(w, it) == "personal" }.keys
        if (waiting.size != 2) red += "rig: the queue's two changes do not wait at the start (${start.unsent.values.map { role(w, it) }})"
        val after = recs(w)
        val lost = start.unsent.keys - after.unsent.keys - d.home.taken
        if (lost.isNotEmpty()) red += "changes lost: ${lost.map { role(w, start.unsent.getValue(it)) }} (unsent before ${start.unsent.size}, after ${after.unsent.size})"
        val heldLost = start.held.keys - after.held.keys
        if (heldLost.isNotEmpty()) red += "held copies lost: ${heldLost.map { role(w, it) }}"
        if (!copyHolds(w)) red += "the copy was removed (notice: ${d.app.snapshot.policyWipe?.let { "notSent=${it.notSent} cannotTell=${it.cannotTell} unopened=${it.unopened}" }})"
        if (!d.app.policyWipeOwed(w.origin, w.user)) red += "the wipe is not owed"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("the count's reading of the copy fails: $red")
    }

    /**
     * The removal's step that learns which shared vaults the server took away cannot read the copy (its read of the copy's
     * vaults fails, in every run): it learns nothing, so the removal holds (owed, the copy kept), every try, and the vault
     * the server took away is not lost.
     */
    @Test fun aLearnStepThatCannotReadTheCopyHoldsTheWipe() = runBlocking<Unit> {
        val w = world(End.WITHHELD, Regime.A, Start(false, false, false))
        val d = w.d
        val team = assertNotNull(w.team)
        d.app.lock()
        d.home.gone[team] = "removed"
        d.home.forbid = true
        d.home.upAfterPolicy = true
        // The first read of the copy's vaults in each run is its learn step's (the run reads nothing of the copy before it).
        var faultedRun: Any? = null
        d.clock.vaultsFail = { name ->
            val run = d.app.policyWipe.running
            if (name == w.copy && d.forbidRead && d.app.policyWipe.lock.held && run != null && run !== faultedRun) {
                faultedRun = run
                true
            } else {
                false
            }
        }
        runCatching { d.app.unlock(assertNotNull(d.app.snapshot.locked), k.strong) }
        runCatching { settle(d) }
        d.clock.vaultsFail = null
        val red = ArrayList<String>()
        if (d.clock.vaultsFaults == 0) red += "rig: the read failure was never met"
        if (team !in recs(w).held && !liveHas(w, team)) red += "the vault the server took away is lost (neither held nor in the copy)"
        if (!copyHolds(w)) red += "the copy was removed"
        if (!d.app.policyWipeOwed(w.origin, w.user)) red += "the wipe is not owed"
        if (red.isNotEmpty()) fail("a learn step that cannot read the copy: $red (the read failed at ${d.clock.vaultsFaultAt})")
    }

    /**
     * The learn step itself, called as it is, where the copy keeps a shared vault the server has not taken away (it needs
     * asking): with the session kept and the server open it asks and may go on; with no session kept here it cannot ask,
     * so it answers hold, not go on.
     */
    @Test fun theLearnStepWithNoSessionHolds() = runBlocking<Unit> {
        val w = world(End.WITHHELD, Regime.A, Start(false, false, false))
        val d = w.d
        val red = ArrayList<String>()
        if (!d.app.policyWipe.learnTakenAway(w.origin, w.user)) red += "rig: with the session kept and the server open, the learn step does not go on"
        d.app.lock()
        d.app.close()
        d.secure.set(SessionKeeper.KEY, null)
        start(d)
        if (d.app.sessionOf(w.origin, w.user)) red += "rig: a session is still kept"
        if (!d.files.has(w.copy)) red += "rig: the copy is not kept"
        if (d.app.policyWipe.learnTakenAway(w.origin, w.user)) red += "with no session kept, the learn step goes on (it cannot ask; it must hold)"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("the learn step, no session: $red")
    }

    /** As above, with the session kept but the server stopped here (its pin forked): the learn step answers hold. */
    @Test fun theLearnStepWithAStoppedServerHolds() = runBlocking<Unit> {
        val w = world(End.WITHHELD, Regime.A, Start(false, false, false))
        val d = w.d
        val red = ArrayList<String>()
        if (!d.app.policyWipe.learnTakenAway(w.origin, w.user)) red += "rig: with the session kept and the server open, the learn step does not go on"
        val pins = PinStore(d.state)
        if (!pins.markForked(assertNotNull(pins.get(w.origin), "rig: the server is pinned"))) red += "rig: the fork is not recorded"
        if (!d.app.serverStoppedFor(w.origin)) red += "rig: the server is not stopped here"
        if (!d.app.sessionOf(w.origin, w.user)) red += "rig: the session is not kept"
        if (d.app.policyWipe.learnTakenAway(w.origin, w.user)) red += "with the server stopped, the learn step goes on (it cannot ask; it must hold)"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("the learn step, server stopped: $red")
    }

    /** Stands in for a run of the policy's wipe under way: the wipe's lock is held until [release]. */
    private fun CoroutineScope.holdTheLock(d: Device, release: CompletableDeferred<Unit>) {
        launch(Dispatchers.Unconfined) { d.app.policyWipe.lock.hold { release.await() } }
        assertTrue(d.app.policyWipe.lock.held, "rig: the lock is held")
    }

    /**
     * The person confirms the sign-out while a run holds the wipe's lock; another write lands while the confirm waits for
     * it. Once the run lets go, the count is taken again: it changed, so the question is asked again and nothing is removed.
     */
    @Test fun aWriteWhileTheSignOutWaitsForARunAsksAgain() = runBlocking<Unit> {
        val w = world(End.SIGN_OUT, Regime.A, Start(true, false, false))
        val d = w.d
        val first = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
        assertEquals(2, first.unsentChanges, "rig: two changes wait")
        val release = CompletableDeferred<Unit>()
        holdTheLock(d, release)
        val answer = async(Dispatchers.Unconfined) { d.app.signOutConfirmed(first) }
        assertTrue(!answer.isCompleted, "rig: the confirm waits for the run")
        d.home.down = true
        saveIn(d, "between", null)
        d.home.down = false
        release.complete(Unit)
        val r = answer.await()
        val red = ArrayList<String>()
        if (r != PlainResult.UNSENT_NOT_CONFIRMED) red += "the confirm of a question taken before another write signed out ($r)"
        if (d.app.snapshot.phase != AppPhase.UNLOCKED) red += "the account is no longer open (${d.app.snapshot.phase})"
        val again = d.app.signOutCheck()?.unsentChanges
        if (again != 3) red += "the question asked again does not count the write ($again)"
        if (red.isNotEmpty()) fail("a write while the sign-out waits: $red")
    }

    /**
     * The person confirms the account's deletion while a run holds the wipe's lock; another write lands meanwhile. The
     * deletion waits for the run, takes the count again, finds it changed and asks again (nothing is sent or removed).
     */
    @Test fun aWriteWhileTheDeletionWaitsForARunAsksAgain() = runBlocking<Unit> {
        val w = world(End.ACCOUNT_DELETED, Regime.A, Start(true, false, false))
        val d = w.d
        val red = ArrayList<String>()
        withDeletionAnswers(d) {
            assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
            val screen = assertNotNull(assertNotNull(d.app.snapshot.account).deletion, "the deletion's question")
            assertEquals(2, screen.unsentChanges, "rig: two changes wait")
            val release = CompletableDeferred<Unit>()
            holdTheLock(d, release)
            val answer = async(Dispatchers.Unconfined) { d.app.settings.deleteAccount(screen, k.alice, k.strong, null) }
            if (answer.isCompleted) {
                red += "the deletion went on while a run held the lock, with the count taken before (${answer.await()})"
                release.complete(Unit)
                return@withDeletionAnswers
            }
            d.home.down = true
            saveIn(d, "between", null)
            d.home.down = false
            release.complete(Unit)
            val r = answer.await()
            if (r != DeletionResult.STALE) red += "the confirm of a question taken before another write deleted the account ($r)"
            val now = d.app.snapshot.account?.deletion?.unsentChanges
            if (now != 3) red += "the question asked again does not count the write ($now)"
        }
        if (red.isNotEmpty()) fail("a write while the deletion waits: $red")
    }


    /**
     * A take-back that fails once: "Work" is held in H with a change parked in it (refused while the server withheld the
     * vault, carried through the rule's removal). The rule allows the copy again and the server serves "Work" again. The
     * take-back's read of H fails once (H unreadable), so H stays; that opening's pull serves "Work" again, live in the
     * copy. At the next opening the take-back runs again. The parked change is never lost: it is still kept and counted,
     * or the server took it.
     */
    @Test fun aTakeBackThatFailsOnceKeepsTheParkedChange() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.A, Start(false, false, false))
        val d = w.d
        val work = newVault(d, "Work")
        w.roles[work] = "Work"
        val itemId = assertNotNull(d.files.caches[w.copy]?.envelopes()?.firstOrNull { it.vaultId == work && !it.deleted }, "rig: Work's item").itemId
        d.home.gone[work] = "removed"
        assertNotNull(d.app.content).saveLogin(itemId, k.login("Work-edit"), work)
        assertNotNull(d.app.content).syncQuietly()
        val parked = recs(w).unsent.filterValues { it == work }.keys
        assertTrue(parked.isNotEmpty(), "rig: the change of Work's item waits, refused: ${recs(w).unsent}")
        removalByRule(d)
        d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
        assertTrue(assertNotNull(d.files.caches[w.held]).heldVaults().any { h -> h.vault.vaultId == work && h.parked.any { it.mutationId in parked } }, "rig: Work is held in H with its parked change")
        d.home.gone.remove(work)
        d.app.lock()
        d.home.forbid = false
        // The take-back's read of H fails once.
        d.clock.carry = Carry.READ_FAILS
        d.clock.readFile = w.held
        d.clock.gate = { d.clock.faults == 0 && d.clock.takingBack == w.held }
        d.clock.faultOn = true
        val openings = ArrayList<String>()
        for (i in 1..3) {
            if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
            runCatching { unlock(d) }.exceptionOrNull()?.let { openings += "opening $i threw: ${it.message?.take(120)}" }
            runCatching { settle(d) }
            openings += "after opening $i: faults=${d.clock.faults} H=${d.files.has(w.held)} WorkLive=${d.files.caches[w.copy]?.vaults()?.any { it.vaultId == work }} keptAtRest=${d.app.vault?.keptAtRest}"
        }
        d.clock.faultOn = false
        println("TAKEBACK-ONCE ${openings.joinToString(" | ")}")
        val red = ArrayList<String>()
        if (d.clock.faults != 1) red += "rig: the take-back's read of H failed ${d.clock.faults} times"
        if (d.files.caches[w.copy]?.vaults()?.any { it.vaultId == work } != true) red += "rig: the pull did not serve Work again"
        val now = recs(w).unsent.keys
        val lost = parked - now - d.home.taken
        if (lost.isNotEmpty()) red += "the parked change was lost, neither kept nor taken by the server (H kept: ${d.files.has(w.held)})"
        val counted = d.app.signOutCheck()?.unsentChanges
        val waiting = (parked - d.home.taken).size
        if (counted == null || counted < waiting) red += "the sign-out's question counts $counted changes, $waiting parked wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back that fails once: $red (${openings.joinToString(" | ")})")
    }

    /** What [heldForAParkedChangeUnderTheRule] leaves: the world, the vault "Work", the change parked for its item the server deleted. */
    private class HeldForAParkedChange(val w: World, val work: String, val parked: Set<String>)

    /**
     * Under the rule (the opening in memory, the held copies in H): a change of "Work"'s item, refused while the server
     * withheld the vault, is carried into H by the rule's removal; while it is held, the server deletes that item and serves
     * "Work" again. "Work" is live in the opening, and its record in H keeps only that change, which is never sent.
     */
    private suspend fun heldForAParkedChangeUnderTheRule(): HeldForAParkedChange {
        val w = world(End.SERVER_END, Regime.A, Start(false, false, false))
        val d = w.d
        val work = newVault(d, "Work")
        w.roles[work] = "Work"
        val itemId = assertNotNull(d.files.caches[w.copy]?.envelopes()?.firstOrNull { it.vaultId == work && !it.deleted }, "rig: Work's item").itemId
        d.home.gone[work] = "removed"
        assertNotNull(d.app.content).saveLogin(itemId, k.login("Work-edit"), work)
        assertNotNull(d.app.content).syncQuietly()
        val parked = recs(w).unsent.filterValues { it == work }.keys
        assertTrue(parked.isNotEmpty(), "rig: the change of Work's item waits, refused: ${recs(w).unsent}")
        removalByRule(d)
        d.app.policyWipe.notice()?.let { d.app.policyWipe.dismiss(it) }
        val row = assertNotNull(d.home.items[itemId], "rig: the server holds the item")
        d.home.items[itemId] = row.copy(rev = d.home.rev++, deleted = true)
        d.home.gone.remove(work)
        d.app.lock()
        unlock(d)
        settle(d)
        assertNotNull(d.app.content).syncQuietly()
        assertTrue(assertNotNull(d.app.vault).let { !it.keptAtRest && it.copyForRun().vaults().any { v -> v.vaultId == work } }, "rig: Work is live in the opening in memory")
        val r = assertNotNull(d.files.caches[w.held]?.getHeld(work), "rig: H keeps the record of the parked change")
        assertTrue(r.items.isEmpty() && r.parked.map { it.mutationId }.toSet() == parked, "rig: the record keeps only the parked change (${r.items.size} items, ${r.parked.size} parked)")
        return HeldForAParkedChange(w, work, parked)
    }

    /**
     * A take-back that fails once, over a change that is never sent: "Work" is live, and its record in H keeps only a
     * change of an item the server deleted. The rule allows the copy again; after the first opening (in memory) the
     * process ends, so nothing of that opening is carried in memory. The first take-back's read of H fails once, so H
     * stays, and that opening's pull serves "Work" live into the copy. At the next opening the take-back runs again. The
     * change is never sent, and never lost: it is still kept and counted.
     */
    @Test fun aTakeBackThatFailsOnceKeepsAChangeThatIsNeverSent() = runBlocking<Unit> {
        val t = heldForAParkedChangeUnderTheRule()
        val w = t.w
        val d = w.d
        val pushedBefore = d.home.pushed.size
        d.app.lock()
        d.home.forbid = false
        unlock(d)
        settle(d)
        val openings = arrayListOf("after opening 1: H=${d.files.has(w.held)} keptAtRest=${d.app.vault?.keptAtRest}")
        d.app.lock()
        restart(d)
        // The take-back's read of H fails once.
        d.clock.carry = Carry.READ_FAILS
        d.clock.readFile = w.held
        d.clock.gate = { d.clock.faults == 0 && d.clock.takingBack == w.held }
        d.clock.faultOn = true
        for (i in 2..3) {
            if (d.app.snapshot.phase == AppPhase.UNLOCKED) d.app.lock()
            runCatching { unlock(d) }.exceptionOrNull()?.let { openings += "opening $i threw: ${it.message?.take(120)}" }
            runCatching { settle(d) }
            openings += "after opening $i: faults=${d.clock.faults} H=${d.files.has(w.held)} WorkLive=${d.files.caches[w.copy]?.vaults()?.any { it.vaultId == t.work }} keptAtRest=${d.app.vault?.keptAtRest}"
        }
        d.clock.faultOn = false
        println("TAKEBACK-ONCE-UNSENT ${openings.joinToString(" | ")}")
        val red = ArrayList<String>()
        if (d.clock.faults != 1) red += "rig: the take-back's read of H failed ${d.clock.faults} times"
        if (d.files.caches[w.copy]?.vaults()?.any { it.vaultId == t.work } != true) red += "rig: the pull did not serve Work again"
        if (d.app.vault?.keptAtRest != true) red += "rig: the last opening is not at rest"
        if (d.home.pushed.drop(pushedBefore).any { it.second in t.parked }) red += "the parked change was sent"
        val lost = t.parked - recs(w).unsent.keys
        if (lost.isNotEmpty()) red += "the parked change was lost, kept nowhere (H kept: ${d.files.has(w.held)})"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted != t.parked.size) red += "the sign-out's question counts $counted changes, ${t.parked.size} parked wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back that fails once, over a change never sent: $red (${openings.joinToString(" | ")})")
    }

    /**
     * Under the rule, "Work" is live and its record in H keeps only a change of an item the server deleted; the server then
     * withholds "Work". Before it is served again, the sign-out's question and the deletion's count that change (both
     * remove H, and the change with it) and ask.
     */
    @Test fun aKeptChangeOfAWithheldVaultIsCountedAtTheSignOutAndTheDeletion() = runBlocking<Unit> {
        val t = heldForAParkedChangeUnderTheRule()
        val w = t.w
        val d = w.d
        d.home.gone[t.work] = "removed"
        assertNotNull(d.app.content).syncQuietly()
        val red = ArrayList<String>()
        if (assertNotNull(d.app.vault).copyForRun().clientState(ItemStore.TAKEN_AWAY_PREFIX + t.work) != "1") red += "rig: Work was not withheld in the opening"
        if (d.files.caches[w.held]?.getHeld(t.work)?.parked?.map { it.mutationId }?.containsAll(t.parked) != true) red += "rig: H does not keep the parked change"
        val q = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
        if (q.unsentChanges != t.parked.size) red += "the sign-out's question counts ${q.unsentChanges} changes, ${t.parked.size} parked wait"
        if (!q.needsConfirmation) red += "the sign-out asks nothing"
        withDeletionAnswers(d) {
            assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
            val sc = assertNotNull(assertNotNull(d.app.snapshot.account).deletion, "the deletion's question")
            if (sc.unsentChanges != t.parked.size) red += "the deletion's question counts ${sc.unsentChanges} changes, ${t.parked.size} parked wait"
            val keys = sc.countLines.map { it.key.name }
            if (keys.none { it.startsWith("DELETION_UNSENT") }) red += "the deletion's question says no unsent change ($keys)"
        }
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a kept change of a withheld vault, counted: $red")
    }

    /** How many times each of [ids] is kept at rest: queued, refused or parked, in the copy and in H. */
    private fun timesKept(w: World, ids: Set<String>): Map<String, Int> {
        val n = HashMap<String, Int>()
        for (name in listOf(w.copy, w.held)) {
            val c = w.d.files.caches[name] ?: continue
            for (m in c.pending() + c.stagedDenied() + c.heldVaults().flatMap { it.parked }) if (m.mutationId in ids) n[m.mutationId] = (n[m.mutationId] ?: 0) + 1
        }
        return ids.associateWith { n[it] ?: 0 }
    }

    /**
     * [heldForAParkedChangeUnderTheRule], then the rule allows the copy again: the first opening is in memory, then the
     * process ends, so nothing of it is carried in memory. At the next opening, at rest, the take-back's read of H fails
     * once, so H stays with the parked change, and that opening's pull serves "Work" live into the copy. That opening
     * stays open.
     */
    private suspend fun afterATakeBackThatFailed(): HeldForAParkedChange {
        val t = heldForAParkedChangeUnderTheRule()
        val w = t.w
        val d = w.d
        d.app.lock()
        d.home.forbid = false
        unlock(d)
        settle(d)
        d.app.lock()
        restart(d)
        d.clock.carry = Carry.READ_FAILS
        d.clock.readFile = w.held
        d.clock.gate = { d.clock.faults == 0 && d.clock.takingBack == w.held }
        d.clock.faultOn = true
        try {
            unlock(d)
            settle(d)
        } finally {
            d.clock.faultOn = false
        }
        assertEquals(1, d.clock.faults, "rig: the take-back's read of H failed once")
        assertTrue(EngineHeldStore.kept(d.app, w.origin, w.user) && d.files.has(w.held), "rig: H stays")
        assertTrue(assertNotNull(d.app.vault).keptAtRest, "rig: the opening is at rest")
        assertTrue(d.files.caches[w.copy]?.vaults()?.any { it.vaultId == t.work } == true, "rig: the pull served Work live into the copy")
        assertEquals(null, d.files.caches[w.copy]?.getHeld(t.work), "rig: the copy holds no record for Work")
        assertEquals(t.parked, d.files.caches[w.held]?.getHeld(t.work)?.parked?.map { it.mutationId }?.toSet(), "rig: H keeps the parked change")
        return t
    }

    /**
     * While a take-back that failed leaves H beside the copy at rest, the sign-out's question and the deletion's count the
     * change parked in H, exactly, and ask: both remove H, and the change with it.
     */
    @Test fun theChangeInTheHeldStoreIsCountedWhileAFailedTakeBackLeavesIt() = runBlocking<Unit> {
        val t = afterATakeBackThatFailed()
        val w = t.w
        val d = w.d
        val n = t.parked.size
        val red = ArrayList<String>()
        val q = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
        if (q.unsentChanges != n) red += "the sign-out's question counts ${q.unsentChanges} changes, it loses $n"
        if (!q.needsConfirmation) red += "the sign-out asks nothing"
        withDeletionAnswers(d) {
            assertEquals(PlainResult.DONE, d.app.settings.openDeletion())
            val sc = assertNotNull(assertNotNull(d.app.snapshot.account).deletion, "the deletion's question")
            if (sc.unsentChanges != n) red += "the deletion's question counts ${sc.unsentChanges} changes, it loses $n"
            val key = if (n == 1) CopyKey.DELETION_UNSENT_ONE else CopyKey.DELETION_UNSENT
            if (sc.countLines.none { it.key == key && it.values.getOrNull(0) == n.toString() }) red += "no line of the deletion's question counts the $n changes it loses (${sc.countLines.map { it.key.name }})"
        }
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("the counts while a failed take-back leaves H: $red")
    }

    /**
     * A take-back that failed leaves H beside the copy at rest. Then "Work" leaves (its owner deletes it): the copy's pull
     * makes a record of its own for it, which lacks the change parked in H. At the next opening the take-back finds a
     * record for "Work" in both: the change parked in H is kept in the copy's record, once, counted exactly, and never
     * sent (the vault is gone).
     */
    @Test fun aTakeBackAfterTheVaultLeftKeepsTheChangeParkedInTheHeldStore() = runBlocking<Unit> {
        val t = afterATakeBackThatFailed()
        val w = t.w
        val d = w.d
        val pushedBefore = d.home.pushed.size
        ownerDeletes(d, t.work)
        val own = assertNotNull(d.files.caches[w.copy]?.getHeld(t.work), "rig: the copy holds a record of its own for Work once it left")
        assertTrue(own.parked.none { it.mutationId in t.parked }, "rig: the copy's record lacks the change parked in H")
        assertTrue(d.files.has(w.held), "rig: H stays")
        d.app.lock()
        unlock(d)
        settle(d)
        val red = ArrayList<String>()
        val times = timesKept(w, t.parked)
        if (times.values.any { it != 1 }) red += "the parked change is not kept exactly once: $times (H kept: ${d.files.has(w.held)})"
        if (d.files.caches[w.copy]?.getHeld(t.work)?.parked?.map { it.mutationId }?.containsAll(t.parked) != true) red += "the copy's record for Work does not keep the parked change"
        if (d.home.pushed.drop(pushedBefore).any { it.second in t.parked }) red += "the parked change was sent"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted != t.parked.size) red += "the sign-out's question counts $counted changes, ${t.parked.size} parked wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back after the vault left: $red")
    }

    /**
     * A take-back that failed leaves H beside the copy at rest, and both hold a record for the same vault (one no longer
     * served): the copy's with a change of its own and one change both hold, H's with that change and one of its own.
     * After the next opening's take-back every change is there once, in the copy's record, and counted exactly.
     */
    @Test fun aTakeBackWhereTheCopyAndTheHeldStoreHoldTheSameVaultKeepsEveryChangeOnce() = runBlocking<Unit> {
        val t = afterATakeBackThatFailed()
        val w = t.w
        val d = w.d
        d.app.lock()
        val vault = "both-vault"
        val ends = d.home.instance.now + 30 * day
        fun record(vararg ids: String) = HeldVaultRecord(
            WireVault(vault, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, ids.map { Mutation(it, "put", "item-of-$it", vault, 1L) }, ends,
        )
        assertNotNull(d.files.caches[w.copy], "rig: the copy at rest").putHeld(record("copy-own", "in-both"))
        assertNotNull(d.files.caches[w.held], "rig: H").putHeld(record("in-both", "held-own"))
        w.roles[vault] = "Both"
        val mine = setOf("copy-own", "in-both", "held-own")
        val pushedBefore = d.home.pushed.size
        unlock(d)
        settle(d)
        val red = ArrayList<String>()
        val times = timesKept(w, mine + t.parked)
        if (times.values.any { it != 1 }) red += "not every change is kept exactly once: $times (H kept: ${d.files.has(w.held)})"
        val kept = d.files.caches[w.copy]?.getHeld(vault)?.parked?.map { it.mutationId }
        if (kept != listOf("copy-own", "in-both", "held-own")) red += "the copy's record keeps $kept"
        if (d.home.pushed.drop(pushedBefore).any { it.second in mine }) red += "a change of the vault no longer served was sent"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted != mine.size + t.parked.size) red += "the sign-out's question counts $counted changes, ${mine.size + t.parked.size} wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back where both hold the same vault: $red")
    }

    /**
     * A carry into a cache that holds a record for the same vault already (a lock's carry into the copy at rest): the
     * carried record keeps the changes of the record it replaces, each once, and the two records of served deletions
     * become one.
     */
    @Test fun aCarryIntoACacheThatHoldsTheSameVaultKeepsTheChangesOfBoth() {
        val vault = "55555555-5555-4555-8555-555555555555"
        val older = "66666666-6666-4666-8666-666666666666"
        val newer = "77777777-7777-4777-8777-777777777777"
        fun record(vararg ids: String) = HeldVaultRecord(
            WireVault(vault, "shared", 1, "", 0L), null, emptyList(), "removed", true, null, null, ids.map { Mutation(it, "put", "item-of-$it", vault, 1L) }, Long.MAX_VALUE,
        )
        val into = InMemoryVaultCache()
        into.putHeld(record("older-change", "in-both"))
        into.setClientState(ItemStore.HELD_DELETED_PREFIX + vault, older)
        QueuedCarry("https://h.example", "u", emptyList(), emptyList(), listOf(record("in-both", "newer-change")), mapOf(vault to newer)).into(into)
        val red = ArrayList<String>()
        val kept = into.getHeld(vault)?.parked?.map { it.mutationId }
        if (kept != listOf("older-change", "in-both", "newer-change")) red += "the record keeps $kept"
        val deleted = into.clientState(ItemStore.HELD_DELETED_PREFIX + vault)?.split(',')?.toSet()
        if (deleted != setOf(older, newer)) red += "the record of served deletions is $deleted"
        if (red.isNotEmpty()) fail("a carry over a record of the same vault: $red")
    }

    /**
     * A take-back stopped between its writes: "Work" is live, and its record in H keeps only an edit of an item the server
     * deleted. The rule allows the copy again; the process ends after the first opening (in memory). At the next opening
     * the copy fails at the take-back's second write into it (full storage), so the take-back stops there and H stays;
     * that opening's pull runs over what the take-back left. Then the process ends again, and the next opening takes back.
     * The edit is never sent, the server's item stays deleted, and the edit is kept once and counted exactly.
     */
    @Test fun aTakeBackStoppedBetweenItsWritesSendsNoEditOfADeletedItem() = runBlocking<Unit> {
        val t = heldForAParkedChangeUnderTheRule()
        val w = t.w
        val d = w.d
        val items = assertNotNull(d.files.caches[w.held]?.getHeld(t.work), "rig: H keeps Work's record").parked.map { it.itemId }.toSet()
        val pushedBefore = d.home.pushed.size
        d.app.lock()
        d.home.forbid = false
        unlock(d)
        settle(d)
        d.app.lock()
        restart(d)
        var writes = 0
        d.clock.carry = Carry.FULL
        d.clock.writeFile = w.copy
        d.clock.gate = { d.clock.takingBack == w.held && ++writes == 2 }
        d.clock.faultOn = true
        try {
            unlock(d)
            settle(d)
        } finally {
            d.clock.faultOn = false
        }
        val stopped = "after the stop: faults=${d.clock.faults} H=${d.files.has(w.held)} record=${d.files.caches[w.copy]?.getHeld(t.work) != null} " +
            "sent=${d.home.pushed.drop(pushedBefore).count { it.second in t.parked }}"
        d.app.lock()
        restart(d)
        unlock(d)
        settle(d)
        val red = ArrayList<String>()
        if (d.clock.faults != 1) red += "rig: the take-back's write failed ${d.clock.faults} times"
        if (d.home.pushed.drop(pushedBefore).any { it.second in t.parked }) red += "the edit of the item the server deleted was sent"
        if (items.any { d.home.items[it]?.deleted != true }) red += "the item the server deleted came back"
        val times = timesKept(w, t.parked)
        if (times.values.any { it != 1 }) red += "the edit is not kept exactly once: $times (H kept: ${d.files.has(w.held)})"
        val counted = d.app.signOutCheck()?.unsentChanges
        if (counted != t.parked.size) red += "the sign-out's question counts $counted changes, ${t.parked.size} parked wait"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back stopped between its writes: $red ($stopped)")
    }

    /**
     * "Keep me signed in" reads differently between the two reads of one opening: the engine's read says the copy is kept
     * at rest, then the platform's own read hands the copy in memory (as the computer's files do when the switch now reads
     * off, or cannot be read). After a rule's removal, H keeps held copies ("Family", "Work") and two parked changes; the
     * rule allows the copy again and that opening gets the copy in memory. Then the process ends and starts again: the held
     * copies and the parked changes are still at rest, each kept once. A later opening with a lasting copy takes them back,
     * and they are kept once and counted exactly.
     */
    @Test fun aTakeBackIntoACopyInMemoryLeavesTheHeldStoreUntilALastingCopyTakesItBack() = runBlocking<Unit> {
        val w = world(End.SERVER_END, Regime.F, Start(false, true, true))
        val d = w.d
        d.app.lock()
        val before = recs(w)
        assertTrue(d.files.has(w.held) && !copyHolds(w), "rig: after the removal, H only")
        assertTrue(before.held.keys.containsAll(listOfNotNull(w.family, "parked-vault")) && before.held.size == 3, "rig: H keeps three held copies: ${before.held}")
        assertEquals(setOf("parked-1", "parked-2"), before.unsent.keys, "rig: H keeps the two parked changes")
        // The first opening learns that the rule allows the copy (it is in memory over H); the process ends after it, so
        // nothing of it is carried in memory. The next opening is at rest, and its copy is handed in memory.
        d.home.forbid = false
        unlock(d)
        settle(d)
        assertTrue(assertNotNull(d.app.vault).keptAtRest != true && d.files.has(w.held), "rig: the first opening is in memory over H")
        d.app.lock()
        restart(d)
        d.clock.inMemory = { name -> name == w.copy && d.clock.inMemoryOpens == 0 && hasFrameOf(Throwable().stackTraceToString(), "EngineVault", "cacheFor") }
        try {
            unlock(d)
            settle(d)
        } finally {
            d.clock.inMemory = null
        }
        val inMemory = "after the opening over a copy in memory: handed=${d.clock.inMemoryOpens} H=${d.files.has(w.held)} " +
            "kept=${EngineHeldStore.kept(d.app, w.origin, w.user)} keptAtRest=${d.app.vault?.keptAtRest}"
        d.app.lock()
        restart(d)
        val red = ArrayList<String>()
        if (d.clock.inMemoryOpens != 1) red += "rig: the copy was handed in memory ${d.clock.inMemoryOpens} times"
        val restarted = recs(w)
        if (restarted.held != before.held) red += "after the restart the held copies at rest are ${restarted.held}, before ${before.held}"
        if (restarted.unsent.keys != before.unsent.keys) red += "after the restart the parked changes at rest are ${restarted.unsent.keys}, before ${before.unsent.keys}"
        val timesRestarted = timesKept(w, before.unsent.keys)
        if (timesRestarted.values.any { it != 1 }) red += "after the restart the parked changes are not kept exactly once: $timesRestarted"
        // A later opening, with a lasting copy, takes them back.
        unlock(d)
        settle(d)
        if (assertNotNull(d.app.vault).keptAtRest != true) red += "rig: the later opening is not at rest"
        if (d.files.has(w.held)) red += "the later opening with a lasting copy did not take H back"
        val takenBack = recs(w)
        if (takenBack.held != before.held) red += "after the take-back the held copies are ${takenBack.held}, before ${before.held}"
        val times = timesKept(w, before.unsent.keys)
        if (times.values.any { it != 1 }) red += "after the take-back the parked changes are not kept exactly once: $times"
        val q = assertNotNull(d.app.signOutCheck(), "a sign-out is possible")
        if (q.unsentChanges != before.unsent.size) red += "the sign-out's question counts ${q.unsentChanges} changes, ${before.unsent.size} parked wait"
        if (!q.needsConfirmation) red += "the sign-out asks nothing"
        runCatching { d.app.close() }
        if (red.isNotEmpty()) fail("a take-back into a copy in memory: $red ($inMemory)")
    }

    /**
     * [hasFrameOf], over frame lines as the JVM and Kotlin/Native print them: the rig tells two steps by it (the opening of
     * the copy that an opening at rest composes, and the opening for the removal's count), where nothing the rig sees by
     * its own calls tells them apart.
     */
    @Test fun aFrameIsToldByItsClassAndFunctionAsBothPlatformsPrintIt() {
        val p = "io.silencelen.andvari.core.app.engine."
        val holds = listOf(
            // The JVM: a frame, and a continuation's frame.
            Triple("\tat ${p}EngineVault\$Companion.cacheFor(EngineVault.kt:912)", "EngineVault", "cacheFor"),
            Triple("\tat ${p}EnginePolicyWipe.readCopy(EnginePolicyWipe.kt:830)", "EnginePolicyWipe", "readCopy"),
            Triple("\tat ${p}EnginePolicyWipe\$runOver\$1.invokeSuspend(EnginePolicyWipe.kt:519)", "EnginePolicyWipe", "runOver"),
            // Kotlin/Native: a frame, private functions' frames, and a coroutine's frame.
            Triple("at 4   test.kexe   0x0000000100a3c1f0 kfun:${p}EngineHeldStore#takeBack(${p}EngineAppApi;kotlin.String;kotlin.String;io.silencelen.andvari.core.client.VaultCache){} + 312", "EngineHeldStore", "takeBack"),
            Triple("at 5   test.kexe   0x0000000100a41b2c kfun:${p}EngineVault.Companion.cacheFor#internal + 228", "EngineVault", "cacheFor"),
            Triple("at 7   test.kexe   0x0000000100a4c3d4 kfun:${p}EnginePolicyWipe.readCopy#internal + 540", "EnginePolicyWipe", "readCopy"),
            Triple("at 9   test.kexe   0x0000000100a52e10 kfun:${p}EnginePolicyWipe.\$runOverCOROUTINE\$7#invokeSuspend(kotlin.Result<kotlin.Any?>){}kotlin.Any? + 1880", "EnginePolicyWipe", "runOver"),
        )
        val never = listOf(
            // Another function of the same class, whose name begins with the one asked for.
            Triple("\tat ${p}EngineHeldStore.takeBackOne(EngineHeldStore.kt:190)", "EngineHeldStore", "takeBack"),
            Triple("at 6   test.kexe   0x0000000100a47d08 kfun:${p}EngineHeldStore.takeBackOne#internal + 96", "EngineHeldStore", "takeBack"),
            // A frame that names the class only in its file name (another class of that file).
            Triple("\tat ${p}HeldBackedCache.heldVaults(EngineHeldStore.kt:322)", "EngineHeldStore", "heldVaults"),
            // The class on one frame line and the function on the next.
            Triple("\tat ${p}EngineVault\$Companion.compose(EngineVault.kt:794)\n\tat ${p}QueuedCarry.cacheFor(EngineVault.kt:1023)", "EngineVault", "cacheFor"),
        )
        val red = ArrayList<String>()
        for ((line, owner, fn) in holds) if (!hasFrameOf("java.lang.Throwable\n$line\n\tat kotlin.Last.frame(Last.kt:1)", owner, fn)) red += "not told: $owner $fn in $line"
        for ((line, owner, fn) in never) if (hasFrameOf("java.lang.Throwable\n$line\n\tat kotlin.Last.frame(Last.kt:1)", owner, fn)) red += "told wrongly: $owner $fn in $line"
        if (red.isNotEmpty()) fail("frames: $red")
    }
}

/**
 * True when one line of the stack text [stack] is a frame of the function [fn] of the class [owner]: the class, then on the
 * same line the function's own name, as the JVM prints a frame (`Owner.fn(`, a continuation `Owner$fn$1.invokeSuspend`)
 * and as Kotlin/Native does (`Owner#fn(`, a private function `Owner.fn#internal`, a coroutine
 * `Owner.$fnCOROUTINE$1#invokeSuspend`). Never for another function of the class whose name begins with [fn], nor for a
 * frame that names [owner] only in its file name. Only for a step the rig cannot tell by its own calls.
 */
private fun hasFrameOf(stack: String, owner: String, fn: String): Boolean {
    val frame = Regex("(^|[^A-Za-z0-9_])" + Regex.escape(owner) + "[.$#]([A-Za-z0-9_]+[.$#])*\\$?" + Regex.escape(fn) + "(COROUTINE\\$|[($#.]|$)")
    return stack.lines().any { frame.containsMatchIn(it) }
}
