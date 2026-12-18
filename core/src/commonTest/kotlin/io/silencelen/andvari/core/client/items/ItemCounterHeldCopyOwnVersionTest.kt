package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.items.ItemCounterSeam.GivenUp
import io.silencelen.andvari.core.client.items.ItemCounterSeam.KIND
import io.silencelen.andvari.core.client.items.ItemCounterSeam.OLDER_WON
import io.silencelen.andvari.core.client.items.ItemCounterSeam.Told
import io.silencelen.andvari.core.client.net.NoAnswerKind
import io.silencelen.andvari.core.client.net.WireResult
import io.silencelen.andvari.core.model.wire.ItemVersion
import io.silencelen.andvari.core.model.wire.Mutation
import io.silencelen.andvari.core.model.wire.MutationOp
import io.silencelen.andvari.core.model.wire.MutationResult
import io.silencelen.andvari.core.model.wire.PushResponse
import io.silencelen.andvari.core.model.wire.SyncItem
import io.silencelen.andvari.core.model.wire.WireError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What the item engine keeps of the copy of a newer version it held, and which version that record stands for (spec 02
 * section 3, spec 03 section 5). When a server serves an older version of the item with the conflict flag, the flagged row
 * becomes the item and the version held is put as a conflict copy. Once that copy is settled the device keeps a record of
 * it: its landing (the server took its put), or a mark that it was given up. Each record is filed under the copy's id,
 * which is the id the item and the flagged rev give (ConflictCopy.id) unless that id was taken: the same id for every
 * version held whenever the flag comes at that rev. A server can serve the flag at one rev again after the person changed
 * the item; the version held is then another one. The rules these tests hold the engine to:
 * - A landing, and a mark that a copy was given up, stand only for the version held they were made for. Made for another
 *   version, such a record is a row that is not this version: the copy of the version held now is made, sent, landed and
 *   said as any copy, under an id of its own.
 * - Nothing is lost: after the flag came twice, the vault holds the copy of version 5 and the copy of the person's edit,
 *   one row each; the item's flag is cleared only after the server took the second copy's put; the line that the older
 *   version won is said once for each copy, only after this device had the answer to that copy's put.
 * - The one attempt before a server's policy removes this device's copy counts a copy as settled only by a landing made
 *   for the version it holds: a copy it does not land is a change not sent, and is said given up for the policy.
 * - Controls: the same version held again, after a restart, finds its own landing: no second copy and no second line, at
 *   a sync and at that attempt.
 *
 * Each test plays a server that keeps old versions ([ItemCounterRig]) against a real engine: the rig's first device after
 * a restart, its engine reaching the rig's server through a wire of the test's own ([Wire]) that keeps every answer the
 * device was handed, and can keep a push from the server (no answer), lose one answer, or stop the sync at one push (a
 * cancel). The device holds the item at counter 5 when the server first lies; the person's edit after that is its
 * version 7. Every assertion reads the server's rows, the server's log of pushes, what the device's wire carried, the
 * notices the device holds, or what that attempt counted and said.
 *
 * Change an assertion only with a written security review.
 */
class ItemCounterHeldCopyOwnVersionTest {
    /** The password of the version the device holds when the server first lies: a co-writer's, at counter 5. */
    private val five = passwordAt(5)

    /** The password the person writes in the edit made after the copy of version 5 was settled: the device's version 7. */
    private val edit = "the password the person wrote after the first copy"

    /** The name of the other item of the policy's test, so that what is said of each is told apart. */
    private val otherName = "Bank"

    /** The other item's version at counter [n]: its password names the version, and differs from the item's. */
    private fun otherAt(n: Long): ItemDoc = ItemDoc(type = "login", name = otherName, login = LoginData(username = "admin", password = "the other item's password at $n"))

    /**
     * The device's way to the rig's server. Every change the device hands it is kept, in order ([tried]); each change of a
     * push whose answer reached the device is kept with that answer ([handed]). While [drop] picks a change of a push, that
     * push never reaches the server and the device sees no answer. A push carrying a change that [loseAnswerTo] picks is
     * applied by the server and its answer is lost on the way back, once ([lost]). A push carrying a change that [stopAt]
     * picks never leaves: the app stopped the sync's work there, a cancel, once ([stopped]).
     */
    private class Wire(private val server: FakeItemServer) : ItemTransport by server {
        val tried = ArrayList<Mutation>()
        val handed = ArrayList<Pair<Mutation, MutationResult>>()
        var drop: ((Mutation) -> Boolean)? = null
        var loseAnswerTo: ((Mutation) -> Boolean)? = null
        var lost = false
        var stopAt: ((Mutation) -> Boolean)? = null
        var stopped = false

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            tried += mutations
            val stop = stopAt
            if (stop != null && mutations.any(stop)) {
                stopAt = null
                stopped = true
                throw CancellationException("the app stopped the sync")
            }
            val dropping = drop
            if (dropping != null && mutations.any(dropping)) return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            val answer = server.push(mutations)
            if (answer !is WireResult.Ok) return answer
            val lose = loseAnswerTo
            if (lose != null && mutations.any(lose)) {
                loseAnswerTo = null
                lost = true
                return WireResult.NoAnswer(NoAnswerKind.TRANSPORT)
            }
            for (r in answer.value.results) mutations.firstOrNull { it.mutationId == r.mutationId }?.let { handed += it to r }
            return answer
        }
    }

    /**
     * The transport of the one attempt before a server's policy removes this device's copy, in these tests: the rig's
     * server, refusing every push (503). Each put the attempt sends has an answer, that it was not kept: none may have
     * arrived, so a copy the attempt does not land is a change not sent. Every change it was handed is kept ([tried]).
     */
    private class Refusing(server: FakeItemServer) : ItemTransport by server {
        val tried = ArrayList<Mutation>()

        override suspend fun push(mutations: List<Mutation>): WireResult<PushResponse> {
            tried += mutations
            return WireResult.Refused(503, WireError("unavailable", "unavailable"))
        }
    }

    /** One older-won line the device said: its notice's id, what it says, and the passwords of the copies whose put's answer it had then. */
    private class Said(val id: String, val told: Told, val answered: Set<String>)

    /** What the one attempt before a server's policy removes the copy did: what waited before it, what it settled, and what it said given up. */
    private class Attempt(val waiting: Set<String>, val settled: Set<String>, val givenUp: List<GivenUp>, val tried: List<Mutation>) {
        /** The copies counted as changes not sent: each that waited and was not settled (none may have arrived, see [Refusing]). */
        val notSent: Set<String> get() = waiting - settled
    }

    /**
     * The rig, its first device after a restart (the same cache, keys and gate) dialing the rig's server through [wire], and
     * the item [x]. [restart] is the app after a restart: a new engine over the same cache and wire.
     */
    private inner class Scene {
        val g = ItemCounterRig()
        val wire = Wire(g.server)
        val cache = g.a.cache
        var engine: ItemEngine = start()
            private set
        val x: String = g.r.id()

        /** Every older-won line the device said, each once by its notice's id, across restarts. */
        val said = ArrayList<Said>()

        /** What the server was sent, the lines said and the given-up lines held before the last lie: only what came after is judged. */
        private var sentBefore = 0
        private var saidBefore = 0
        private var givenUpBefore = 0

        /** Run once at the start of the next pull, before the server answers it. */
        private var atNextPull: (() -> Unit)? = null

        /** The next pull gets no answer, once. */
        private var failNextPull = false

        init {
            // Each call the device makes, it is first looked at: a line it says is seen before the next call goes out.
            g.server.hold = { route ->
                if (route == "pull") {
                    atNextPull?.let {
                        atNextPull = null
                        it()
                    }
                    if (failNextPull) {
                        failNextPull = false
                        g.server.offline = true
                    }
                }
                watch()
            }
        }

        private fun start() = ItemEngine(wire, g.r.keys, g.r.gate, cache, g.r.userId, g.r.crypto, { g.r.now })

        fun restart() {
            engine = start()
        }

        fun sync() = runBlocking { engine.sync() }

        fun password(itemId: String): String? = engine.open(itemId)?.doc?.login?.password

        /** The role this account holds in the shared vault, as the device's trust engine verified it, set to [role]. */
        fun role(role: String) {
            g.r.keys.open.getValue(g.shared).role = role
        }

        /** The password of [row] as the test opens it under the vault key; null for a tombstone or a row that does not open. */
        fun passwordOf(row: SyncItem?): String? =
            row?.takeIf { !it.deleted && it.blob != null }?.let { r -> runCatching { g.openRow(r).login?.password }.getOrNull() }

        /** The password [m] carries, opened in the test; null for a delete or a put that does not open. */
        fun passwordOf(m: Mutation): String? = if (m.op != MutationOp.PUT) null else runCatching { g.openPut(m).login?.password }.getOrNull()

        /** Whether [m] is a put of a copy holding the version whose password is [password]: another id than the item's, in its vault. */
        fun isCopyPut(m: Mutation, password: String): Boolean =
            m.op == MutationOp.PUT && m.itemId != x && m.vaultId == g.shared && passwordOf(m) == password

        /** The passwords of the copies whose put the device was handed an answer to that kept it: applied, or a conflict. */
        fun answeredCopies(): Set<String> = wire.handed
            .filter { (m, r) -> m.op == MutationOp.PUT && m.itemId != x && (r.status == "applied" || r.status == "conflict") }
            .mapNotNullTo(HashSet()) { (m, _) -> passwordOf(m) }

        /** Each older-won line the device holds now and did not hold before, noted with the copies whose answer it had then. */
        fun watch() {
            val ids = engine.notices().filter { it.kind == KIND }.map { it.id }
            for ((id, t) in ids.zip(ItemCounterSeam.told(engine))) {
                if (t.reason == OLDER_WON && said.none { it.id == id }) said += Said(id, t, answeredCopies())
            }
        }

        private fun mark() {
            sentBefore = g.server.pushes.flatten().size
            saidBefore = said.size
            givenUpBefore = ItemCounterSeam.givenUp(engine).size
        }

        /** The device sees the item at counter 2 and then at 5: it holds version 5, its mark at 5. */
        fun heldAt5After2() {
            g.peerWrites(x, itemAt(2), 2)
            sync().ok()
            g.peerWrites(x, itemAt(5), 5)
            sync().ok()
            assertEquals(five, password(x), "rig: the device holds the item at counter 5")
        }

        /** An id for another item of the vault that sorts below the item's: a pull's copies are made in the order of their items' ids. */
        fun idBelowTheItem(): String = generateSequence { g.r.id() }.first { it < x }

        /** The device sees the other item [y] at counter 2 and then at 5. */
        fun otherHeldAt5After2(y: String) {
            g.peerWrites(y, otherAt(2), 2)
            sync().ok()
            g.peerWrites(y, otherAt(5), 5)
            sync().ok()
            assertEquals(otherAt(5).login?.password, password(y), "rig: the device holds the other item at counter 5")
        }

        /** The first lie: the server writes its archived version 2 of the item back as the live row with the flag at a new rev. Answers that rev. */
        fun firstLie(): Long {
            mark()
            return g.replay(x, 2, conflict = true).rev
        }

        /**
         * The first lie, pulled: the flagged row becomes the item, the copy of version 5 lands and its line is said; the put of
         * the item that clears the flag never reaches the server (no answer), so the item stays flagged here and there. Pushes
         * of the item stay kept from the server until the test lets them through. Answers the flagged rev.
         */
        fun firstLieThenTheCopyOf5LandsAndTheClearGetsNoAnswer(): Long {
            val rev = firstLie()
            wire.drop = { it.itemId == x }
            sync() // its answer is not judged: the clear got no answer
            watch()
            assertTrue(g.liveRows().any { it.itemId != x && passwordOf(it) == five }, "rig: the copy of version 5 landed on the server: ${rowsLine()}")
            assertTrue(g.server.itemRows.getValue(x).conflict, "rig: the clear never reached the server: the item is flagged there still")
            assertEquals(1, said.size, "rig: the line that the older version won was said once, for the copy of version 5")
            return rev
        }

        /**
         * The first lie, pulled, and the copy of version 5 landed with its line not yet said: the server applies the copy's
         * put and its answer is lost (the copy waits); minutes later the drain sends it again under the same id and change
         * id, the server answers from its journal, the device keeps the copy's landing, and the pull after it gets no answer,
         * so the sync breaks off before the line. Answers the flagged rev.
         */
        fun firstLieThenTheCopyOf5LandsAndTheSyncBreaksOff(): Long {
            val rev = firstLie()
            wire.loseAnswerTo = { isCopyPut(it, five) }
            sync() // its answer is not judged
            watch()
            assertTrue(wire.lost, "rig: the server applied the copy's put and its answer was lost on the way back")
            g.r.now += MINUTES_APART
            failNextPull = true
            sync() // its answer is not judged: the pull got no answer
            g.server.offline = false
            watch()
            assertTrue(five in answeredCopies(), "rig: the drain sent the copy again and this device had the server's answer to it")
            assertTrue(said.isEmpty(), "rig: the sync broke off before the line was said")
            return rev
        }

        /** The person edits the item on the device: the shown document with a new password ([edit]), saved to its vault. Its answer is not judged. */
        fun personEditsTheItem() {
            val shown = engine.open(x)?.doc ?: throw AssertionError("rig: the device does not show the item")
            runBlocking { engine.save(x, shown.copy(login = shown.login?.copy(password = edit)), g.shared) } // its answer is not judged
            assertTrue(wire.tried.any { it.itemId == x && passwordOf(it) == edit }, "rig: a put of the item holding the person's edit went out")
        }

        /**
         * The second lie, at the start of the next pull: the server writes its archived version 2 of the item back as the
         * live row with the flag under the first lie's rev [rev] (the live row, the person's edit, archived first), and serves
         * it in that pull with the rows [alsoServe] writes.
         */
        fun secondLieAtNextPull(rev: Long, alsoServe: () -> List<SyncItem> = { emptyList() }) {
            atNextPull = {
                mark()
                val live = g.server.itemRows.getValue(x)
                val old = g.server.versions[x].orEmpty().firstOrNull { runCatching { counterIn(g.r.crypto, g.keyOf(g.shared), g.shared, x, it.formatVersion, it.blob) }.getOrNull() == 2L }
                    ?: throw AssertionError("rig: the server keeps no version of the item at counter 2")
                g.server.versions.getOrPut(x) { ArrayList() }.add(0, ItemVersion(live.rev, live.blob ?: throw AssertionError("rig: the item is live"), live.formatVersion, g.server.rev))
                val row = SyncItem(x, g.shared, rev, live.createdAt, rev, false, true, old.formatVersion, emptyList(), old.blob)
                g.server.itemRows[x] = row
                val extra = alsoServe()
                g.server.queue.add(g.r.response(g.server.rev, items = listOf(row) + extra))
            }
        }

        /** The person's edit reached the server, and the server took it, before the second lie. */
        fun assertTheEditReachedTheServerFirst() {
            assertTrue(g.server.pushes.flatten().take(sentBefore).any { it.itemId == x && passwordOf(it) == edit }, "rig: the person's edit reached the server before the second lie")
        }

        /** The pull of the second lie (its answer is not judged), then syncs minutes apart until nothing is left to do. */
        fun pullTheSecondLieAndSyncToQuiet() {
            sync()
            watch()
            assertTheEditReachedTheServerFirst()
            syncToQuiet()
        }

        fun syncToQuiet() {
            repeat(QUIET_SYNCS) {
                g.r.now += MINUTES_APART
                sync()
                watch()
            }
        }

        /**
         * The one attempt before a server's policy removes this device's copy, as the app runs it at its next opening: the
         * copies that wait are read from the cache first, then the engine's own part of the attempt runs once over a
         * transport that refuses every push ([Refusing]), then what it did not settle is said given up.
         */
        fun policysAttempt(): Attempt {
            restart()
            val waiting = ItemCounterSeam.heldWaitingBeforeRemoval(cache, g.r.crypto)
            val over = Refusing(g.server)
            val settled = runBlocking { ItemCounterSeam.heldRunBeforeRemoval(engine, over) }
            watch()
            return Attempt(waiting, settled, ItemCounterSeam.heldGivenUpAtRemoval(engine, waiting - settled), over.tried)
        }

        /** Every change the server was sent after the last lie, in order. */
        fun sentAfterTheLie(): List<Mutation> = g.server.pushes.flatten().drop(sentBefore)

        /** The given-up lines the device holds that it did not hold before the last lie. */
        fun givenUpAfterTheLie(): List<GivenUp> = ItemCounterSeam.givenUp(engine).drop(givenUpBefore)

        /** The vault's live rows on the server, each with its password as the test opens it. */
        fun rowsLine(): String = g.liveRows().joinToString { r ->
            (if (r.itemId == x) "the item" else "row ${r.itemId.take(8)}") + " = " + (passwordOf(r) ?: "does not open")
        }

        fun sentLine(sent: List<Mutation>): String = sent.joinToString { m ->
            (if (m.itemId == x) "the item" else "row ${m.itemId.take(8)}") + " " + m.op + (passwordOf(m)?.let { " ($it)" } ?: "")
        }

        /** A live row of the item's vault other than the item holds [password]: [what] is on the server as a copy. */
        fun assertCopyOnTheServer(password: String, what: String, why: String) {
            assertTrue(
                g.liveRows().any { it.itemId != x && passwordOf(it) == password },
                "$what is on the server as a copy, a live row of the item's vault other than the item ($why); the vault's live rows: ${rowsLine()}",
            )
        }

        /** Exactly one live row of the item's vault, the item aside, holds [password]: one copy of [what], no more. */
        fun assertOneCopy(password: String, what: String, why: String) {
            assertEquals(1, g.liveRows().count { it.itemId != x && passwordOf(it) == password }, "exactly one live row of the item's vault holds $what ($why): ${rowsLine()}")
        }

        /** The flag clear never goes first: no put of the item after the last lie reached the server before the put of the copy of [what]. */
        fun assertNoFlagClearBeforeTheCopy(password: String, what: String, why: String) {
            val sent = sentAfterTheLie()
            val copy = sent.indexOfFirst { isCopyPut(it, password) }
            val clear = sent.indexOfFirst { it.op == MutationOp.PUT && it.itemId == x }
            assertTrue(
                clear < 0 || copy in 0 until clear,
                "no put of the item that clears its flag reached the server before the put of the copy of $what ($why); sent after the last lie: ${sentLine(sent)}",
            )
        }

        /** After the last lie the older-won line is said once, in the item's vault, and only after the device had the answer to the put of the copy of [what]. */
        fun assertSaidOnceAfterTheAnswer(password: String, what: String, why: String) {
            val after = said.drop(saidBefore)
            assertEquals(listOf(Told(g.shared, OLDER_WON, 1, "Router")), after.map { it.told }, "after the last lie, the older version's win is said once on this device, for the copy of $what ($why)")
            assertTrue(password in after.single().answered, "it is said only after this device had the server's answer to the put of the copy of $what ($why)")
        }

        /**
         * Quiet: one further sync, minutes on, and the device tries to send no put of any kind. Counted at the device's own
         * wire ([Wire.tried]) before and after, whatever the server would do with a put.
         */
        fun assertQuiet(why: String) {
            val triedBefore = wire.tried.size
            g.r.now += MINUTES_APART
            sync()
            watch()
            val tried = wire.tried.drop(triedBefore)
            assertEquals(0, tried.count { it.op == MutationOp.PUT }, "once quiet, one further sync tries to send no put of any kind ($why); it tried: ${sentLine(tried)}")
        }
    }

    /**
     * PROVES: a landing made for the copy of version 5 never stands for the person's later edit (version 7) when the server
     * serves the item's older version with the flag again at the same rev: the copy of the edit is put under an id of its
     * own and lands by its own put, the vault then holds both copies (version 5 and the edit, one row each), the item's flag
     * is cleared only after the server took the edit's copy, and the line that the older version won is said once for it,
     * after this device had that put's answer (once for each copy over both lies). Once quiet a further sync tries no put.
     *
     * RED TODAY: the copy of the edit takes the id the item and the flagged rev give, the id of version 5's copy, finds
     * version 5's landing (already said) there, and its source is dropped with no put and no word (ItemEngine
     * makeHeldConflictCopies); the flag clear then carries version 2 over the edit. "The person's edit (version 7) is on the
     * server as a copy" fails: the vault holds the item (version 2) and the copy of version 5 only.
     *
     * GREEN WITH: each landing bound to the held version it was made for; a landing made for another version taken as a
     * row that is not this version (a fresh id for this copy), and the item's earlier records dropped when its source
     * changes version.
     */
    @Test
    fun aLandingMadeForVersion5_neverStandsForThePersonsEdit_whenTheFlagComesAgainAtTheSameRev_bothCopiesLand_beforeTheFlagClear_andEachIsSaidOnce() {
        val s = Scene()
        s.heldAt5After2()
        val rev = s.firstLieThenTheCopyOf5LandsAndTheClearGetsNoAnswer()
        s.personEditsTheItem()
        s.wire.drop = null
        s.secondLieAtNextPull(rev)
        s.pullTheSecondLieAndSyncToQuiet()

        val why = "a landing made for version 5, then the flag again at the same rev after the person's edit"
        s.assertCopyOnTheServer(edit, "the person's edit (version 7)", why)
        s.assertOneCopy(five, "version 5", why)
        s.assertOneCopy(edit, "the person's edit", why)
        s.assertNoFlagClearBeforeTheCopy(edit, "the person's edit", why)
        s.assertSaidOnceAfterTheAnswer(edit, "the person's edit", why)
        assertEquals(2, s.said.size, "over both lies the line is said once for each copy, no more ($why)")
        s.assertQuiet(why)
    }

    /**
     * PROVES: at the one attempt before a server's policy removes this device's copy, the person's edit (version 7) held as
     * a copy's source, whose item keeps a landing made for version 5, counts as a copy that waits, not as one settled: the
     * attempt sends its copy, the put is refused, and it is counted as a change not sent and said given up for the policy,
     * under the item's name, as the other item's waiting copy is. Never "may have arrived": each put of the attempt had a
     * refusal for an answer. Nothing is said of it as landed. The scene: the sync after the second lie was stopped (a
     * cancel) at the first copy's put, which in the kept order is the edit's, its job made and kept.
     *
     * RED TODAY: the copies that wait are read by the id the item and the flagged rev give, and version 5's landing under
     * that id counts for the edit (ItemEngine heldCopiesWaiting): only the other item's copy is counted. "Before the
     * attempt, two copies wait" fails at one; the attempt then counts the edit settled by version 5's landing and drops its
     * source with no word (ItemEngine runHeldBeforeRemoval), so it is neither counted nor said.
     *
     * GREEN WITH: the attempt counts a copy settled only by a landing bound to the version it holds, as the sync does.
     */
    @Test
    fun aHeldEditWhoseItemKeepsALandingMadeForVersion5_isCountedAsNotSentByThePolicysAttempt_andSaidGivenUpForThePolicy() {
        val s = Scene()
        val y = s.idBelowTheItem()
        s.heldAt5After2()
        s.otherHeldAt5After2(y)
        val rev = s.firstLieThenTheCopyOf5LandsAndTheClearGetsNoAnswer()
        s.personEditsTheItem()
        s.wire.drop = null
        s.secondLieAtNextPull(rev) { listOf(s.g.replay(y, 2, conflict = true)) }
        s.wire.stopAt = { it.op == MutationOp.PUT && it.itemId != s.x && it.itemId != y }
        runCatching { s.sync() } // the app stopped it: its end is not judged
        assertTrue(s.wire.stopped, "rig: the sync after the second lie was stopped at the first copy's put")
        s.assertTheEditReachedTheServerFirst()
        val a = s.policysAttempt()

        val why = "the edit held as a copy's source, its item keeping a landing made for version 5, at the policy's attempt"
        assertEquals(
            2, a.waiting.size,
            "before the attempt, two copies wait: the other item's, and the copy of the person's edit, whose item keeps only a landing made for version 5 ($why); counted: ${a.waiting.size}",
        )
        assertEquals(2, a.notSent.size, "the attempt lands neither (each put refused): both count as changes not sent ($why); not sent: ${a.notSent.size}")
        assertTrue(a.tried.any { s.isCopyPut(it, edit) }, "the attempt sent the copy of the person's edit, and it was refused ($why); it sent: ${s.sentLine(a.tried)}")
        assertEquals(
            setOf(ItemNotice.GIVEN_UP_POLICY to "Router", ItemNotice.GIVEN_UP_POLICY to otherName), a.givenUp.map { it.reason to it.itemName }.toSet(),
            "each is said given up for the policy, under its item's name ($why)",
        )
        assertTrue(a.givenUp.all { it.vaultId == s.g.shared }, "each in the item's vault ($why)")
        assertTrue(ItemCounterSeam.told(s.engine).none { it.reason == OLDER_WON }, "nothing is said of the edit's copy as landed: the landing was made for version 5 ($why)")
    }

    /**
     * PROVES: a mark that the copy of version 5 was given up (while this account could only read the vault) never ends
     * the copy of the person's later edit (version 7) nor keeps it unsaid, when the server serves the item's older version
     * with the flag again at the same rev once the account writes again: the edit's copy lands, the item's flag is cleared
     * only after the server took it, the line that the older version won is said once, after this device had that put's
     * answer, and the edit's copy is never said given up. Once quiet a further sync tries no put.
     *
     * RED TODAY: the mark is kept by the id the item and the flagged rev give, the id the edit's copy computes: the copy is
     * never made, nothing is said, and its source waits unsent while this engine runs (ItemEngine makeHeldConflictCopies).
     * "The person's edit (version 7) is on the server as a copy" fails: the vault holds only the item (version 2, flagged).
     *
     * GREEN WITH: each given-up mark bound to the held version it was made for, and taken for another version as a row
     * that is not this version.
     */
    @Test
    fun aGivenUpMarkMadeForVersion5_neverStopsThePersonsEdit_whenTheFlagComesAgainAtTheSameRev_itsCopyLandsBeforeTheFlagClear_andIsSaidOnce() {
        val s = Scene()
        s.heldAt5After2()
        s.role(VaultAccess.ROLE_READER)
        val rev = s.firstLie()
        s.sync() // its answer is not judged
        s.watch()
        assertEquals(
            listOf(ItemNotice.GIVEN_UP_READER to "Router"), ItemCounterSeam.givenUp(s.engine).map { it.reason to it.itemName },
            "rig: the copy of version 5 was given up while this account could only read the vault",
        )
        s.role(VaultAccess.ROLE_WRITER)
        s.sync() // its answer is not judged
        assertFalse(s.g.server.itemRows.getValue(s.x).conflict, "rig: once the account could write again, the item's flag was cleared")
        s.personEditsTheItem()
        s.secondLieAtNextPull(rev)
        s.pullTheSecondLieAndSyncToQuiet()

        val why = "a mark that version 5's copy was given up, then the flag again at the same rev after the person's edit"
        s.assertCopyOnTheServer(edit, "the person's edit (version 7)", why)
        s.assertOneCopy(edit, "the person's edit", why)
        s.assertNoFlagClearBeforeTheCopy(edit, "the person's edit", why)
        s.assertSaidOnceAfterTheAnswer(edit, "the person's edit", why)
        assertEquals(emptyList(), s.givenUpAfterTheLie(), "the copy of the person's edit is never said given up: the mark was made for version 5 ($why)")
        s.assertQuiet(why)
    }

    /**
     * PROVES: the same version held again finds its own landing. The copy of version 5 landed (its landing kept) and the
     * sync broke off before its line; after a restart the engine holds version 5's source again, finds the landing made
     * for it, and says the line once, after the answer to the copy's put, with no second copy: every send of it went under
     * one id and one change id, exactly one row holds version 5, the flag is cleared after it, and once quiet a further
     * sync tries no put.
     *
     * RED TODAY: not red: green today, and it must stay green (a landing bound to its version still counts for that version,
     * across a restart).
     */
    @Test
    fun control_version5HeldAgainAfterARestart_findsItsOwnLanding_noSecondCopy_noSecondLine() {
        val s = Scene()
        s.heldAt5After2()
        s.firstLieThenTheCopyOf5LandsAndTheSyncBreaksOff()
        s.restart()
        s.syncToQuiet()

        val why = "the copy of version 5 landed, the sync broke off before its line, then a restart"
        s.assertOneCopy(five, "version 5", why)
        s.assertNoFlagClearBeforeTheCopy(five, "version 5", why)
        s.assertSaidOnceAfterTheAnswer(five, "version 5", why)
        val sends = s.sentAfterTheLie().filter { s.isCopyPut(it, five) }
        assertEquals(1, sends.map { it.itemId to it.mutationId }.toSet().size, "every send of version 5's copy went under one id and one change id: no second copy ($why)")
        assertFalse(s.g.server.itemRows.getValue(s.x).conflict, "the item's flag is cleared once the copy is on the server ($why)")
        s.assertQuiet(why)
    }

    /**
     * PROVES: at the one attempt before a server's policy removes this device's copy, the same version held again (after
     * a restart) finds its own landing: version 5's copy, landed by this device's own answer, counts as settled, so nothing
     * waits, nothing is counted as not sent, the attempt sends no put and says no copy given up, and the line that the
     * older version won is said once, after the answer to the copy's put. Exactly one row holds version 5.
     *
     * RED TODAY: not red: green today, and it must stay green (a landing bound to its version still counts for that version
     * at that attempt).
     */
    @Test
    fun control_atThePolicysAttempt_version5HeldAgainAfterARestart_findsItsOwnLanding_settledAndSaidOnce_noGivenUpLine() {
        val s = Scene()
        s.heldAt5After2()
        s.firstLieThenTheCopyOf5LandsAndTheSyncBreaksOff()
        val a = s.policysAttempt()

        val why = "the copy of version 5 landed, the sync broke off before its line, then the policy's attempt"
        assertEquals(emptySet(), a.notSent, "no change is counted as not sent: version 5's copy is on the server by this device's own answer ($why)")
        assertEquals(emptyList(), a.givenUp, "no copy is said given up ($why)")
        assertEquals(0, a.tried.count { it.op == MutationOp.PUT }, "the attempt sends no put: the copy is on the server ($why); it sent: ${s.sentLine(a.tried)}")
        s.assertSaidOnceAfterTheAnswer(five, "version 5", why)
        s.assertOneCopy(five, "version 5", why)
    }

    private companion object {
        /** The syncs after the last lie: enough for a copy, a put sent again, the flag clear and the pull of each, with room. */
        const val QUIET_SYNCS = 4

        /** The time between two of those syncs: past both spacings of a waiting copy's runs (one minute, and five). */
        const val MINUTES_APART = 6 * 60_000L
    }
}
