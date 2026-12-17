package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.OldCliStateRig.Companion.DEVICE_STATE
import io.silencelen.andvari.cli.OldCliStateRig.Companion.KEY_FILE
import io.silencelen.andvari.cli.OldCliStateRig.Companion.PLAIN_STORE
import io.silencelen.andvari.cli.OldCliStateRig.Companion.SEALED_STORE
import io.silencelen.andvari.cli.OldCliStateRig.Companion.sha256Hex
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Release day on the operator's own computer. The command line built from the release reads the state that the command
 * line of 5 December 2026 wrote when the operator enrolled ([OldCliState]), and the operator runs three lines, in this
 * order: `upgrade-sign-in --origin <origin> --email <operator>` (spec 03 §2.2), `account identity-step` (spec 01 §5.7),
 * and `account kit --kit-out <new file>`. These tests prove what each line changes on this computer and at the server,
 * that nothing else is rewritten, and that the end state opens.
 *
 * A record is one entry of the device state or of the secure store (each a JSON map of text to text). A line may change
 * only the records it owns by design:
 * - the saved session of this origin and account ([OldCliState.SESSION_RECORD]): spec 03 §2.2 makes the device's
 *   session "as at a sign-in", and the command line keeps a session's tokens in its secure store, one record per origin
 *   and account; each line signs in, so each may replace that record or leave it;
 * - the identity step's own records ([OldCliStateSeam.keptStepRecords]): spec 01 §5.7 has the device keep the hash of
 *   the first step it accepted, with the operator pair it checked, beside the account's self-identity record.
 * The first run of the release line also moves the plain secure store of the old line into the sealed store, under a
 * machine key kept in the key folder, never in the home.
 *
 * Each test copies the fixture into a folder of its own and starts the release server on that copy ([OldCliStateRig]).
 */
class OldCliStateReleaseDayTest {
    private val origin = OldCliState.ORIGIN
    private val email = OldCliState.EMAIL

    /** The start of every line `upgrade-sign-in` says when the change went through, whatever this device kept after it. */
    private val doneLine = "Done: $email now uses the new sign-in"

    /** The start of the stored sign-in check of an account still on the old form: the hex of an Argon2id string. */
    private val oldFormCheck = "246172676F6E32696424"

    /** The start of the stored sign-in check of an account in the signing form (spec 03 §2.2). */
    private val signingFormCheck = "ed25519:"

    /** The command line's home and its key folder, by their paths under a test's root ([OldCliStateRig]). */
    private val homePath = "home/.andvari-cli"
    private val keyPath = "home/AppData/Local/andvari-cli"

    private fun OldCliStateRig.upgrade() = run("upgrade-sign-in", "--origin", origin, "--email", email)
    private fun OldCliStateRig.identityStep() = run("account", "identity-step")
    private fun OldCliStateRig.kit(out: File) = run("account", "kit", "--kit-out", out.path)

    /** The keys whose value differs between [before] and [after]: added, removed or changed. */
    private fun changedKeys(before: Map<String, String>, after: Map<String, String>): Set<String> =
        (before.keys + after.keys).filter { before[it] != after[it] }.toSortedSet()

    /** The paths added, removed and changed between two pictures of the files ([OldCliStateRig.snapshot]). */
    private class FileChanges(before: Map<String, ByteArray?>, after: Map<String, ByteArray?>) {
        val added: Set<String> = (after.keys - before.keys).toSortedSet()
        val removed: Set<String> = (before.keys - after.keys).toSortedSet()
        val changed: Set<String> = before.keys.intersect(after.keys).filter { k ->
            val a = before[k]
            val b = after[k]
            if (a == null || b == null) a != b else !a.contentEquals(b)
        }.toSortedSet()
        val none: Boolean get() = added.isEmpty() && removed.isEmpty() && changed.isEmpty()

        override fun toString(): String = "added $added, removed $removed, changed $changed"
    }

    private fun OldCliRun.mustEnd(what: String): OldCliRun {
        if (code != 0) fail("$what was expected to end well (exit 0), and ended otherwise: $this")
        return this
    }

    /** The ids of the account's device rows at the server, without whether each was removed. */
    private fun OldCliStateRig.deviceIds(): List<String> = devices().map { it.substringBefore(' ') }

    /** The machine key's bytes, or null when the key folder holds no key. */
    private fun OldCliStateRig.machineKey(): ByteArray? = File(keyDir, KEY_FILE).takeIf { it.isFile }?.readBytes()

    /** The machine key [before] a line is still there after it, byte-equal. */
    private fun OldCliStateRig.assertKeyKept(before: ByteArray?) {
        val after = machineKey()
        assertTrue(before != null && after != null && after.contentEquals(before), "the machine key the upgrade made is there and byte-equal (before: ${before != null}, after: ${after != null})")
    }

    @Test fun theFixtureIsWhatTheOldCommandLineWrote_control() {
        OldCliStateRig().use { r ->
            assertEquals("operator", r.role(), "the release server opens the old database, and the account in it is the instance's operator")
            assertEquals("2", r.genesisVersion(), "the operator account's stored genesis is version 2, as the old server made every account")
            assertTrue(r.verifier().startsWith(oldFormCheck), "the operator account still signs in with the old form (its stored check is the hex of an Argon2id string)")
            val plain = assertNotNull(r.plainStoreRecords(), "the old command line's secure store is its plain file, and it parses")
            assertTrue(OldCliState.SESSION_RECORD in plain, "the plain secure store holds the operator's saved session")
            assertFalse(File(r.cliHome, SEALED_STORE).exists(), "there is no sealed store before the release command line runs")
            assertEquals(r.userId(), r.pinnedOperator(), "the card this computer pinned names the operator account as the operator")
            assertFalse(r.keyDir.exists(), "there is no machine key folder before the release command line runs")
            assertEquals(
                OldCliState.FILES.values.filterNot { it.startsWith("server/") }.toSortedSet(),
                r.snapshot().filterValues { it != null }.keys.toSortedSet(),
                "outside the server's data folder, the copy holds exactly the fixture's files",
            )
        }
    }

    @Test fun whoamiReadsTheOldStateAndWritesNothing_control() {
        OldCliStateRig().use { r ->
            val before = r.snapshot()
            val who = r.run("whoami")
            assertEquals(0, who.code, "whoami reads the old state and ends well: $who")
            assertTrue(who.out.contains(email) && who.out.contains(origin), "whoami names the origin and the account the old command line remembered: $who")
            val changes = FileChanges(before, r.snapshot())
            assertTrue(changes.none, "whoami changes no file and makes none: $changes")
            assertFalse(r.keyDir.exists(), "whoami makes no machine key, and no key folder")
        }
    }

    @Test fun upgradeSignIn_sealsEveryRecordOfThePlainStore_andChangesNothingElseButTheSession() {
        OldCliStateRig().use { r ->
            val devicesBefore = r.deviceIds()
            val genesisBefore = r.genesis()
            val filesBefore = r.snapshot()
            val deviceBefore = r.deviceRecords()
            val plainBefore = r.plainStoreRecords()!!

            val up = r.upgrade()
            assertEquals(0, up.code, "upgrade-sign-in ends well on the state the old command line wrote: $up")
            assertTrue(up.out.lines().any { it.startsWith(doneLine) }, "upgrade-sign-in says that the change went through: $up")
            assertTrue(r.verifier().startsWith(signingFormCheck), "the account now signs in with the signing form")

            // The server: the device of the enrolment, and the genesis as it was.
            assertEquals(devicesBefore, r.deviceIds(), "the server keeps the device of the enrolment and makes no new one")
            assertTrue(r.devices().all { it.endsWith("kept=true") }, "the device of the enrolment is not removed: ${r.devices()}")
            assertEquals(genesisBefore, r.genesis(), "the account's genesis is byte-equal after the upgrade")

            // The secure store: the plain file is gone, and the sealed store holds every one of its records.
            assertFalse(File(r.cliHome, PLAIN_STORE).exists(), "the plain secure store of the old command line is removed")
            val sealed = assertNotNull(r.sealedStoreRecords(), "the sealed secure store is there and opens with the machine key")
            for ((k, v) in plainBefore) {
                if (k == OldCliState.SESSION_RECORD) continue
                assertEquals(v, sealed[k], "the sealed store keeps the plain store's record '$k' with its value")
            }
            val secureChanged = changedKeys(plainBefore, sealed) - OldCliState.SESSION_RECORD
            assertTrue(secureChanged.isEmpty(), "no secure record but the saved session of this origin and account changes: $secureChanged")

            // The device state: every record keeps its value.
            val deviceChanged = changedKeys(deviceBefore, r.deviceRecords())
            assertTrue(deviceChanged.isEmpty(), "no record of the device state changes: $deviceChanged")

            // The files: the store moved and the machine key made in the key folder; nothing else made, removed or changed.
            val files = FileChanges(filesBefore, r.snapshot())
            assertEquals(setOf("$homePath/$PLAIN_STORE"), files.removed, "only the plain secure store is removed: $files")
            assertEquals(setOf("$homePath/$SEALED_STORE", keyPath, "$keyPath/$KEY_FILE"), files.added, "only the sealed store, the key folder and the machine key are made: $files")
            assertTrue(files.changed.isEmpty(), "every other file in the home, and every other file under the test's folder, is byte-equal: $files")

            // The machine key: one, in the key folder only.
            assertEquals(listOf(KEY_FILE), r.keyDir.list()?.sorted(), "the key folder holds the machine key and nothing else")
            assertEquals(32L, File(r.keyDir, KEY_FILE).length(), "the machine key is 32 bytes")
            assertTrue(r.cliHome.walkTopDown().none { it.name.contains(KEY_FILE) }, "no machine key is kept in the home")
        }
    }

    @Test fun identityStep_storesOneStep_keepsItsHash_andChangesNothingElse() {
        OldCliStateRig().use { r ->
            val userId = r.userId()
            r.upgrade().mustEnd("upgrade-sign-in (the first line)")
            val genesisBefore = r.genesis()
            val devicesBefore = r.deviceIds()
            val deviceBefore = r.deviceRecords()
            val secureBefore = r.secureRecords()
            val keyBefore = r.machineKey()
            val filesBefore = r.snapshot()

            val step = r.identityStep()
            assertEquals(0, step.code, "account identity-step ends well after the upgrade: $step")

            // The server: exactly one step; the genesis and the device as they were.
            assertEquals(1, OldCliStateSeam.storedSteps(r.server.services, userId), "the server stores exactly one identity step for the operator account")
            val stored = assertNotNull(OldCliStateSeam.storedStep(r.server.services, userId), "the server holds the step it stores")
            assertEquals(genesisBefore, r.genesis(), "the account's genesis is byte-equal after the step")
            assertEquals(devicesBefore, r.deviceIds(), "the server keeps the same device and makes no new one")

            // This computer: the step's hash kept beside the self-identity record, and nothing else changed.
            val deviceAfter = r.deviceRecords()
            val secureAfter = r.secureRecords()
            val frame = Base64.getUrlDecoder().decode(stored)
            assertEquals(sha256Hex(frame), OldCliStateSeam.keptStepHash(deviceAfter, secureAfter, origin, userId), "the command line keeps the hash of the stored step frame (lowercase hex of SHA-256)")
            val own = OldCliStateSeam.keptStepRecords(origin, userId)
            assertTrue(own.isNotEmpty() && own.all { it in deviceAfter }, "the step's records are kept in the device state, beside the self-identity record: $own")
            val changed = changedKeys(deviceBefore, deviceAfter) + changedKeys(secureBefore, secureAfter) - own - OldCliState.SESSION_RECORD
            assertTrue(changed.isEmpty(), "no record changes but the step's own records and the session of this origin and account: $changed")
            r.assertKeyKept(keyBefore)
            assertEquals(deviceBefore[OldCliState.PIN_RECORD], deviceAfter[OldCliState.PIN_RECORD], "the pinned card is byte-equal")
            val files = FileChanges(filesBefore, r.snapshot())
            assertTrue(files.added.isEmpty() && files.removed.isEmpty(), "the step makes and removes no file: $files")
            assertTrue((files.changed - "$homePath/$DEVICE_STATE" - "$homePath/$SEALED_STORE").isEmpty(), "the step changes no file but the two that hold records: $files")
        }
    }

    @Test fun accountKit_afterTheStep_writesAKitInForce_andChangesNothingElse() {
        OldCliStateRig().use { r ->
            val userId = r.userId()
            r.upgrade().mustEnd("upgrade-sign-in (the first line)")
            r.identityStep().mustEnd("account identity-step (the second line)")
            val deviceBefore = r.deviceRecords()
            val secureBefore = r.secureRecords()
            val keyBefore = r.machineKey()
            val filesBefore = r.snapshot()
            val newKit = File(r.root, "new-kit")

            val kit = r.kit(newKit)
            assertEquals(0, kit.code, "account kit ends well after the identity step: $kit")
            assertTrue(newKit.isFile, "the new kit is written to the file named")
            val lines = newKit.readText().lines()
            assertTrue(lines.first().startsWith("andvari recovery kit for account "), "the new kit is not marked as not in force: its first line is the kit's own (${lines.first()})")
            assertFalse(lines.any { it.trim() == KIT_NOT_IN_FORCE_MARK }, "the new kit file holds no mark that it is not in force")
            assertTrue(lines.any { it.trim().startsWith("andvari-kit:") }, "the new kit file holds the kit's line")

            val changed = changedKeys(deviceBefore, r.deviceRecords()) + changedKeys(secureBefore, r.secureRecords()) - OldCliState.SESSION_RECORD
            assertTrue(changed.isEmpty(), "no record changes but the session of this origin and account: $changed")
            r.assertKeyKept(keyBefore)
            val files = FileChanges(filesBefore, r.snapshot())
            assertEquals(setOf("new-kit"), files.added, "the kit line makes the new kit file and nothing else: $files")
            assertTrue(files.removed.isEmpty(), "the kit line removes no file: $files")
            assertTrue((files.changed - "$homePath/$DEVICE_STATE" - "$homePath/$SEALED_STORE").isEmpty(), "the kit line changes no file but the two that hold records: $files")
            assertEquals(1, OldCliStateSeam.storedSteps(r.server.services, userId), "the server still stores exactly one identity step")
        }
    }

    @Test fun theEndState_opensOnAFreshSignIn_runsOperatorStatus_andRefusesTheOldKit() {
        OldCliStateRig().use { r ->
            val userId = r.userId()
            val genesis = r.genesis()
            r.upgrade().mustEnd("upgrade-sign-in (the first line)")
            r.identityStep().mustEnd("account identity-step (the second line)")
            r.kit(File(r.root, "new-kit")).mustEnd("account kit (the third line)")

            // A fresh ordinary sign-in: the saved session is ended first, so the sign-in is a new one, with the password.
            r.run("sign-out").mustEnd("sign-out before the fresh sign-in")
            val signIn = r.run("sign-in", "--origin", origin, "--email", email)
            assertEquals(0, signIn.code, "a fresh sign-in with the release command line opens the operator account: $signIn")
            assertTrue(signIn.out.contains(email), "the sign-in names the account: $signIn")
            val status = r.run("operator", "status")
            assertEquals(0, status.code, "operator status works for the operator account: $status")

            // The kit of the enrolment: refused, and nothing changes.
            val filesBefore = r.snapshot()
            val rowsBefore = r.accountRows()
            val devicesBefore = r.devices()
            val fromOld = File(r.root, "kit-from-old-kit")
            val old = r.run("recover", "kit", "--kit-file", r.oldKit.path, "--kit-out", fromOld.path)
            assertTrue(old.code != 0, "the recovery kit of the enrolment is refused: $old")
            assertTrue(old.err.contains(Commands.KIT_REJECTED), "the refusal is the kit's own refusal: $old")
            val files = FileChanges(filesBefore, r.snapshot())
            assertTrue(files.none, "the refused old kit changes no file on this computer and makes none: $files")
            assertEquals(rowsBefore, r.accountRows(), "the refused old kit changes nothing of the account at the server")
            assertEquals(devicesBefore, r.devices(), "the refused old kit makes no device and removes none")

            assertEquals(1, OldCliStateSeam.storedSteps(r.server.services, userId), "the server stores exactly one identity step at the end")
            assertEquals(genesis, r.genesis(), "the account's genesis is byte-equal at the end")
        }
    }
}
