package io.silencelen.andvari.server

import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.server.BackupFixture.Server
import io.silencelen.andvari.server.BackupFixture.server
import io.silencelen.andvari.server.BackupFixture.startRefusal
import io.silencelen.andvari.server.PutBackSeam.CardField
import io.silencelen.andvari.server.PutBackWorld.RESTORED
import io.silencelen.andvari.server.PutBackWorld.config
import io.silencelen.andvari.server.PutBackWorld.nightly
import io.silencelen.andvari.server.PutBackWorld.placeStopped
import io.silencelen.andvari.server.PutBackWorld.putBack
import io.silencelen.andvari.server.PutBackWorld.restored
import io.silencelen.andvari.server.PutBackWorld.secrets
import io.silencelen.andvari.server.PutBackWorld.start
import io.silencelen.andvari.server.PutBackWorld.state
import io.silencelen.andvari.server.PutBackWorld.withCard0
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * A database that belongs to another instance must not be served at this instance's origin: every device that reached
 * the server would find card 0 different from the one it holds and mark the origin forked for good, and putting the
 * right file back afterwards would not undo that on any device.
 *
 * Pinned here: `andvari admin restored`, and the server's start, refuse a database whose tie to its instance does not
 * match this instance's settings (a database another instance of the same build made, under an `andvari.env` of its
 * own; or this instance's own database under changed settings), and a database whose newest stored card names another
 * origin, another kind or another recovery key than the settings. The refusal says which field differs, carries no
 * secret, and changes no byte of the data folder or the settings file; a put-back snapshot the restored command refused
 * stays refused at the start. Controls: this instance's own snapshot passes the restored command and the start, and so
 * does its own database at the start.
 */
class PutBackOtherInstanceTest {
    /** A server folder of this build with card 0 stored (an operator account, a card naming its settings). */
    private fun instanceWithCard(): Server = server().also { withCard0(it) }

    /** Another instance of the same build, with card 0, whose origin, kind and recovery setting are this one's. */
    private fun anotherWithCard(like: Server): Server {
        val other = PutBackSeam.anotherInstance().also { withCard0(it) }
        val a = config(like)
        val b = config(other)
        assertEquals(a.canonicalOrigin, b.canonicalOrigin, "precondition: the same origin")
        assertEquals(a.instanceKind, b.instanceKind, "precondition: the same kind")
        assertEquals(a.recoveryFpOrNone, b.recoveryFpOrNone, "precondition: the same recovery setting")
        assertNotEquals(secrets(like), secrets(other), "precondition: settings files of their own")
        return other
    }

    /** No secret of [s]'s settings file, before ([was]) or now, is in [text]. */
    private fun assertNoSecret(text: String, s: Server, was: List<String> = emptyList()) {
        for (v in secrets(s) + was) assertFalse(v in text, "a refusal carries no secret: $text")
    }

    /** Changes the setting that holds [field] in the settings file of [s], to a valid value the stored card does not name. */
    private fun change(s: Server, field: CardField) {
        val values = when (field) {
            CardField.ORIGIN -> mapOf(field.setting to "http://127.0.0.1:8081")
            CardField.KIND -> mapOf(field.setting to "public", "ANDVARI_REQUIRE_AGE_CONFIRM" to "1")
            CardField.RECOVERY_FP -> {
                val key = ByteArray(32) { 3 }
                mapOf("ANDVARI_RECOVERY_PUBKEY" to Bytes.toB64(key) + "." + Bytes.toB64(TestKit.DEFAULT_RECOVERY_KEM), field.setting to TestKit.recoveryFp(key))
            }
        }
        HostCli.editEnvFile(s.env, values)
        config(s)
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Another instance's database
    // ---------------------------------------------------------------------------------------------------------------

    /** Another instance's nightly snapshot put back here: the restored command refuses it, names the tie, changes nothing. */
    @Test
    fun restored_refusesAnotherInstancesSnapshot_namesTheTie_andChangesNoByte() {
        val s = instanceWithCard()
        val other = anotherWithCard(s)
        nightly(other)
        putBack(s, other.nightly)
        val before = state(s)
        val r = restored(s)
        assertNotEquals(0, r.code, "`$RESTORED` must refuse another instance's snapshot; it took it:\n${r.out}")
        assertEquals(1, r.code, "${r.out} ${r.err}")
        assertTrue(PutBackSeam.namesTheTie(r.err), "the refusal names the tie as the field that differs: ${r.err}")
        assertNoSecret(r.err, s)
        assertNoSecret(r.err, other)
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
        // A refused run leaves the put-back snapshot refused at the start.
        assertTrue(RESTORED in (startRefusal(s.db) ?: ""), "the start still refuses the put-back snapshot")
    }

    /** Another instance's database, which a server of that instance stopped cleanly, put in place here: the start refuses it. */
    @Test
    fun theStart_refusesAnotherInstancesDatabase_namesTheTie_andChangesNoByte() {
        val s = instanceWithCard()
        val other = anotherWithCard(s)
        placeStopped(s, other.db)
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse another instance's database; it served it:\n$started")
        assertEquals(1, started.code, "$started")
        assertTrue(PutBackSeam.namesTheTie(started.refusal), "the refusal names the tie: $started")
        assertNoSecret(started.toString(), s)
        assertNoSecret(started.toString(), other)
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // This instance's database under changed settings
    // ---------------------------------------------------------------------------------------------------------------

    /** This instance's own snapshot, after the settings the tie is keyed with changed: the restored command refuses it. */
    @Test
    fun restored_refusesTheSameSnapshotUnderChangedSettings_andChangesNoByte() {
        val s = instanceWithCard()
        nightly(s)
        val was = secrets(s)
        PutBackSeam.changeTheTiedSettings(s.env)
        putBack(s)
        val before = state(s)
        val r = restored(s)
        assertNotEquals(0, r.code, "`$RESTORED` must refuse the snapshot under settings it is not tied to; it took it:\n${r.out}")
        assertEquals(1, r.code, "${r.out} ${r.err}")
        assertTrue(PutBackSeam.namesTheTie(r.err), "the refusal names the tie: ${r.err}")
        assertNoSecret(r.err, s, was)
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    /** This instance's own database, stopped cleanly, after the settings the tie is keyed with changed: the start refuses it. */
    @Test
    fun theStart_refusesTheSameDatabaseUnderChangedSettings_andChangesNoByte() {
        val s = instanceWithCard()
        val was = secrets(s)
        PutBackSeam.changeTheTiedSettings(s.env)
        val before = state(s)
        val started = start(s)
        assertFalse(started.listened, "the start must refuse the database under settings it is not tied to; it served it:\n$started")
        assertEquals(1, started.code, "$started")
        assertTrue(PutBackSeam.namesTheTie(started.refusal), "the refusal names the tie: $started")
        assertNoSecret(started.toString(), s, was)
        assertEquals(before, state(s), "the data folder and the settings file are byte for byte as they were")
    }

    // ---------------------------------------------------------------------------------------------------------------
    // The newest stored card against the settings
    // ---------------------------------------------------------------------------------------------------------------

    /** For each field of the newest card: a snapshot whose card names another value than the settings is refused by the restored command. */
    @Test
    fun restored_refusesASnapshotWhoseNewestCardDiffersFromTheSettings_namingTheField() {
        for (field in CardField.values()) {
            val s = instanceWithCard()
            nightly(s)
            change(s, field)
            putBack(s)
            val before = state(s)
            val r = restored(s)
            assertNotEquals(0, r.code, "$field: `$RESTORED` must refuse a snapshot whose newest card names another $field; it took it:\n${r.out}")
            assertEquals(1, r.code, "$field: ${r.out} ${r.err}")
            assertTrue(PutBackSeam.namesTheField(r.err, field), "$field: the refusal names the field that differs, and only it: ${r.err}")
            assertNoSecret(r.err, s)
            assertEquals(before, state(s), "$field: the data folder and the settings file are byte for byte as they were")
            assertTrue(RESTORED in (startRefusal(s.db) ?: ""), "$field: the start still refuses the put-back snapshot")
        }
    }

    /** For each field of the newest card: a database whose card names another value than the settings is refused by the start. */
    @Test
    fun theStart_refusesADatabaseWhoseNewestCardDiffersFromTheSettings_namingTheField() {
        for (field in CardField.values()) {
            val s = instanceWithCard()
            change(s, field)
            val before = state(s)
            val started = start(s)
            assertFalse(started.listened, "$field: the start must refuse a database whose newest card names another $field; it served it:\n$started")
            assertEquals(1, started.code, "$field: $started")
            assertTrue(PutBackSeam.namesTheField(started.refusal, field), "$field: the refusal names the field that differs, and only it: $started")
            assertNoSecret(started.toString(), s)
            assertEquals(before, state(s), "$field: the data folder and the settings file are byte for byte as they were")
        }
    }

    // ---------------------------------------------------------------------------------------------------------------
    // Controls: this instance's own
    // ---------------------------------------------------------------------------------------------------------------

    /** Control: this instance's own snapshot (with card 0) passes the restored command, and the start proceeds after it. */
    @Test
    fun control_thisInstancesOwnSnapshot_passesRestored_andTheStart() {
        val s = instanceWithCard()
        nightly(s)
        putBack(s)
        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        val started = start(s)
        assertTrue(started.listened, "the start proceeds:\n$started")
    }

    /**
     * Control: the secrets the guide lets the operator change ([PutBackSeam.rotatableSecrets]), all given new values
     * after the snapshot: this instance's own snapshot still passes the restored command, and the start proceeds.
     */
    @Test
    fun control_rotatingTheSecretsTheGuideAllows_keepsTheRestoreAndTheStartWorking() {
        val s = instanceWithCard()
        nightly(s)
        HostCli.editEnvFile(s.env, PutBackSeam.rotatableSecrets.associateWith { Bytes.toB64(TestKit.crypto.randomBytes(32)) })
        config(s)
        putBack(s)
        val r = restored(s)
        assertEquals(0, r.code, "${r.out} ${r.err}")
        val started = start(s)
        assertTrue(started.listened, "the start proceeds:\n$started")
    }

    /** Control: this instance's own database, with card 0 and without, stopped cleanly, starts. */
    @Test
    fun control_thisInstancesOwnDatabase_starts() {
        for (s in listOf(instanceWithCard(), server())) {
            val started = start(s)
            assertTrue(started.listened, "the start proceeds:\n$started")
        }
    }
}
