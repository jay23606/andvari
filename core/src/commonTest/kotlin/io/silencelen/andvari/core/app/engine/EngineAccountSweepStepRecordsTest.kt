package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.client.session.SessionKeeper
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * The two records the session keeper keeps of the first identity step the device accepted for an account (spec 01 §5.7.2
 * step 11: the step's hash, and the checked pair's key) are kept by the account's id alone, beside its identity record.
 * They go with the account's other such records once the device no longer knows the account (the sweep, at the end of a
 * confirmed deletion and at every start), and stay while it does. The records are written here as the keeper writes
 * them; the account they are written for is the sweep world's own, since the sweep reads only the record's key.
 */
class EngineAccountSweepStepRecordsTest {
    private val k = SweepSteps(createCryptoProvider())

    private fun stepRecords(w: SweepWorld): List<String> = listOf(SessionKeeper.STEP_KEY + w.u, SessionKeeper.STEP_PAIR_KEY + w.u)

    private fun writeStepRecords(w: SweepWorld) {
        w.state.inner.set(SessionKeeper.STEP_PAIR_KEY + w.u, Bytes.toB64(ByteArray(32) { 7 }))
        w.state.inner.set(SessionKeeper.STEP_KEY + w.u, "ab".repeat(32))
    }

    private fun kept(w: SweepWorld): List<String> = stepRecords(w).filter { w.state.inner.get(it) != null }

    /** A deletion the server confirmed: the account's step records go with its identity record. */
    @Test fun aDeletedAccountsStepRecordsGoWithIt() = runBlocking<Unit> {
        val w = k.world()
        w.u = k.register(w.app, "h.example", k.alice)
        writeStepRecords(w)
        assertEquals(stepRecords(w), kept(w), "the step records before the deletion")
        k.deleteAt(w, w.home)
        assertNull(w.state.inner.get("ovh.identity|${w.u}"), "the deleted account's identity record went")
        assertEquals(emptyList(), kept(w), "the deleted account's step records went with it")
    }

    /** Step records left for an account the device no longer knows go at the next start. */
    @Test fun stepRecordsOfAnAccountTheDeviceNoLongerKnowsGoAtTheNextStart() = runBlocking<Unit> {
        val w = k.world()
        w.u = k.register(w.app, "h.example", k.alice)
        k.deleteAt(w, w.home)
        writeStepRecords(w)
        k.restart(w)
        assertEquals(emptyList(), kept(w), "the step records of an account no longer known went at the start")
    }

    /** Control: an account signed out and still known by its address record keeps its step records, through a start. */
    @Test fun anAccountStillKnownKeepsItsStepRecords_throughAStart() = runBlocking<Unit> {
        val w = k.world()
        w.u = k.register(w.app, "h.example", k.alice)
        writeStepRecords(w)
        k.signOut(w.app)
        k.restart(w)
        assertEquals(stepRecords(w), kept(w), "a known account keeps its step records")
    }
}
