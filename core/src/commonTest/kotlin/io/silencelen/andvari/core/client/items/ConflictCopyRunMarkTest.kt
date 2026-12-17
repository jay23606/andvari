package io.silencelen.andvari.core.client.items

import io.silencelen.andvari.core.client.ConflictCopy
import io.silencelen.andvari.core.client.ItemDoc
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The mark of the copy run a save leaves going past its bound in [ItemEngine]: one job never runs twice at once.
 *
 * A save answered while its copy run still goes leaves that run going by itself, and marks it. A later save starts a
 * run that first waits for the marked one and then clears that mark, outside the engine's lock. Each case holds a run at
 * a chosen server call, lets later saves set their own marks while an earlier run waits at its clear, then lets it go
 * and syncs: the job runs once, its copy lands once, and nothing is given up.
 */
class ConflictCopyRunMarkTest {
    private val copyKinds = listOf(ItemNotice.CONFLICT_COPY_WAITS, ItemNotice.CONFLICT_COPY_FILES_LEFT_OUT, ItemNotice.CONFLICT_COPY_GIVEN_UP, ItemNotice.CONFLICT_COPY_SAVED_OVER)

    private fun said(rig: ConflictFilesRig) = rig.engine.notices().filter { it.kind in copyKinds }.map { it.kind }

    private fun copies(rig: ConflictFilesRig, x: String) = rig.liveRows().filter { it.itemId != x && runCatching { carriesLosingText(rig.open(it)) }.getOrDefault(false) }

    /** Every upload the server took, other than for [x] and [except]: the copy's files, each time one was sent. */
    private fun copyUploads(rig: ConflictFilesRig, x: String, except: String = x) =
        rig.server.trail.filter { it.startsWith("upload:") }.filter { val to = it.substringAfterLast(':'); to != x && to != except }

    /** A hold on the first upload from now on: it signals [at], then waits for [release]. */
    private fun holdFirstUpload(rig: ConflictFilesRig, at: CompletableDeferred<Unit>, release: CompletableDeferred<Unit>) {
        var once = true
        rig.r.server.hold = { route ->
            if (route == "upload" && once) {
                once = false
                at.complete(Unit)
                release.await()
            }
        }
    }

    /**
     * A save of [x] with [doc], started now, answered once the engine's clock passes its bound while its copy run waits.
     * The save runs until its bounded wait before the clock moves (nothing it calls before that wait suspends).
     */
    private suspend fun CoroutineScope.saveAnsweredPastTheBound(rig: ConflictFilesRig, x: String, doc: ItemDoc, why: String) {
        val save: Deferred<*> = async { rig.engine.save(x, doc, rig.shared) }
        repeat(3) { yield() }
        rig.r.now += 6_000L
        assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { save.await() }, "rig: $why is answered while the copy run still goes")
    }

    /** Lets the held run go and waits, a bounded number of turns, until a copy of the displaced version is on the server. */
    private fun releasedAndLanded(rig: ConflictFilesRig, release: CompletableDeferred<Unit>, landed: () -> Boolean) = runBlocking {
        release.complete(Unit)
        var turns = 0
        while (turns < MAX_TURNS && !landed()) {
            turns++
            yield()
        }
    }

    /**
     * An item this device holds, then a co-writer's version of it with a file, not pulled here. This device saves from
     * the older revision while the copy's first upload is held, and the save is answered past its bound.
     */
    private class Held(val rig: ConflictFilesRig, val x: String, val release: CompletableDeferred<Unit>)

    private fun heldPastTheBound(): Held {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        rig.peerWrites(x, BASE_DOC)
        runBlocking { rig.engine.sync().ok() }
        rig.peerWrites(x, LOSING_DOC.copy(attachments = listOf(rig.peerFile(x, FILE_RECEIPT))))
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdFirstUpload(rig, atUpload, release)
        runBlocking {
            val save = async { rig.engine.save(x, WINNING_DOC, rig.shared) }
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "rig: the save's copy run reached its first upload")
            rig.r.now += 6_000L
            assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { save.await() }, "rig: the save is answered while its copy run still goes")
            assertTrue(copies(rig, x).isEmpty(), "rig: the copy had not landed when the save was answered")
        }
        return Held(rig, x, release)
    }

    private fun assertRanOnce(rig: ConflictFilesRig, x: String) {
        assertEquals(1, copies(rig, x).size, "the copy landed, once: ${rig.server.trail}")
        assertEquals(1, copyUploads(rig, x).size, "the copy's one file went up once, so the job ran once: ${rig.server.trail}")
        assertFalse(ItemNotice.CONFLICT_COPY_GIVEN_UP in said(rig), "nothing given up: ${said(rig)}")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "no job is left waiting")
        assertTrue(rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX).isEmpty(), "the job ended once its copy landed")
    }

    /**
     * PROVES: a save's copy run held past the bound, a second save whose run waits for it and so stands at its clear of
     * the mark, and a third save that sets its own mark meanwhile; then the held run goes and a sync follows: the job
     * runs once and its copy lands once.
     */
    @Test
    fun aRunWaitingAtItsClear_whileALaterSaveSetsItsMark_theJobRunsOnce() {
        val h = heldPastTheBound()
        val rig = h.rig
        try {
            runBlocking {
                saveAnsweredPastTheBound(rig, h.x, WINNING_DOC.copy(notes = "saved twice"), "the second save")
                saveAnsweredPastTheBound(rig, h.x, WINNING_DOC.copy(notes = "saved three times"), "the third save")
            }
            assertTrue(copies(rig, h.x).isEmpty(), "rig: nothing landed while the first run was held")
        } finally {
            releasedAndLanded(rig, h.release) { copies(rig, h.x).isNotEmpty() }
        }
        rig.settle()
        assertRanOnce(rig, h.x)
    }

    /** PROVES: a save answered past its bound and a sync started while its run still goes: the job runs once, its copy lands once. */
    @Test
    fun aSavePastItsBound_andASyncAtOnce_theJobRunsOnce() {
        val h = heldPastTheBound()
        val rig = h.rig
        try {
            val synced = runBlocking { withTimeoutOrNull(TEST_BOUND_MS) { rig.engine.sync() } }
            assertNotNull(synced, "rig: the sync is answered while the copy run still goes")
        } finally {
            releasedAndLanded(rig, h.release) { copies(rig, h.x).isNotEmpty() }
        }
        rig.settle()
        assertRanOnce(rig, h.x)
    }

    /**
     * PROVES: a flagged job whose files went up bound to the copy id, kept at rest, meets another version under its copy
     * id while the server no longer gives out its source files (403). A save's run moves it to fresh ids and is held at
     * its first fresh upload past the save's bound; a second save, whose run waits for it at its clear, sets its own mark;
     * then the held run goes and a sync follows. The files land once under one fresh id, the job and its kept bodies
     * stand until then, exactly one copy lands, and nothing is given up.
     */
    @Test
    fun aFlaggedJobWithKeptBodiesAndSweptSources_heldPastASavesBound_landsOnce_andIsNeverGivenUp() {
        val rig = ConflictFilesRig()
        val x = rig.r.id()
        val passport = rig.peerFile(x, FILE_PASSPORT)
        rig.peerWrites(x, BASE_DOC.copy(attachments = listOf(passport)))
        runBlocking { rig.engine.sync().ok() }
        val displaced = LOSING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_RECEIPT, ageMs = 0)))
        rig.peerWrites(x, displaced)
        val marked = rig.peerWrites(x, WINNING_DOC.copy(attachments = listOf(passport, rig.peerFile(x, FILE_LEASE, ageMs = 0))), conflict = true)
        val copyId = ConflictCopy.id(rig.r.crypto, x, marked.rev)
        // The first try sends both files bound to the copy id and keeps their bodies; its put is refused, so the job waits.
        rig.server.refusePush = { ms -> if (ms.any { it.itemId == copyId }) 503 to "unavailable" else null }
        rig.settle(1)
        assertEquals(setOf(copyId), rig.engine.waitingConflictCopies(), "rig: the flagged job waits")
        rig.server.refusePush = null
        assertEquals(2, copyUploads(rig, x).size, "rig: the first try sent both files bound to the copy id: ${rig.server.trail}")
        assertEquals(2, rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX).size, "rig: both bodies are kept at rest")
        // Another version under the copy id, so the next run moves the job to fresh ids; the sources are no longer given out.
        rig.peerWrites(copyId, displaced.copy(name = "${displaced.name} (conflict 2026-12-01)", notes = "another version under the copy id", attachments = emptyList()))
        val sources = displaced.attachments.map { it.id }.toSet()
        rig.r.server.refuseDownload = { id -> if (id in sources) 403 to "no_grant" else null }
        val before = rig.server.trail.size
        val atUpload = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        holdFirstUpload(rig, atUpload, release)
        val doc = rig.open(rig.r.server.itemRows.getValue(x))
        var jobsWhileHeld = emptyList<Pair<String, String>>()
        var bodiesWhileHeld = emptyList<Pair<String, String>>()
        try {
            runBlocking {
                val save = async { rig.engine.save(x, doc.copy(notes = "saved over the marked value"), rig.shared) }
                assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { atUpload.await() }, "rig: the save's run of the flagged job reached its first fresh upload")
                rig.r.now += 6_000L
                assertNotNull(withTimeoutOrNull(TEST_BOUND_MS) { save.await() }, "rig: the save is answered while the flagged job's run still goes")
                jobsWhileHeld = rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX)
                bodiesWhileHeld = rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX)
                saveAnsweredPastTheBound(rig, x, doc.copy(notes = "saved again"), "the second save")
            }
            assertEquals(1, jobsWhileHeld.size, "rig: the held run's job is kept")
            assertEquals(2, bodiesWhileHeld.size, "rig: the held run's fresh bodies are kept")
            assertEquals(jobsWhileHeld, rig.r.cache.clientStates(ItemStore.CC_JOB_PREFIX), "the held run's job stands while the second save goes")
            assertEquals(bodiesWhileHeld, rig.r.cache.clientStates(ItemStore.CC_BODY_PREFIX), "the held run's bodies stand while the second save goes")
        } finally {
            releasedAndLanded(rig, release) { copiesElsewhere(rig, x, copyId).isNotEmpty() }
        }
        rig.settle()
        val after = rig.server.trail.drop(before)
        val fresh = after.filter { it.startsWith("upload:") }.map { it.substringAfterLast(':') }.filter { it != x && it != copyId }
        assertEquals(1, fresh.toSet().size, "one fresh id took the files: $after")
        assertEquals(2, fresh.size, "each file went up once under the fresh id, so the job ran once: $after")
        assertTrue(after.none { it.startsWith("download:") && it.removePrefix("download:") in sources }, "no second run fetched the sources: $after")
        assertEquals(listOf(fresh.first()), copiesElsewhere(rig, x, copyId).map { it.itemId }, "exactly one copy lands")
        val copy = rig.open(rig.r.server.itemRows.getValue(fresh.first()))
        assertEquals(setOf(FILE_PASSPORT.name, FILE_RECEIPT.name), copy.attachments.map { it.name }.toSet(), "every file landed")
        for (ref in copy.attachments) assertNotNull(rig.plainOnServer(ref), "${ref.name} opens on the server")
        assertFalse(ItemNotice.CONFLICT_COPY_GIVEN_UP in said(rig), "nothing given up: ${said(rig)}")
        assertTrue(rig.engine.waitingConflictCopies().isEmpty(), "no job is left waiting")
    }

    /** Live rows other than [x] and [copyId] that hold the displaced version's text. */
    private fun copiesElsewhere(rig: ConflictFilesRig, x: String, copyId: String) =
        rig.liveRows().filter { it.itemId != x && it.itemId != copyId && runCatching { carriesLosingText(rig.open(it)) }.getOrDefault(false) }

    private companion object {
        /** How long a test waits for what the engine does at once (a guard against a hang, never a wait the test needs). */
        const val TEST_BOUND_MS = 2_000L

        /** The most turns a test yields while a released run lands. */
        const val MAX_TURNS = 10_000
    }
}
