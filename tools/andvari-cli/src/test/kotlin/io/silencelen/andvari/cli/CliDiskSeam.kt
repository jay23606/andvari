package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.JsonDeviceState
import java.io.File
import java.nio.file.Path

/**
 * The seam of the disk tests of andvari-cli: the home folder, the sealed secure store, and the recovery kit file
 * ([HomeOwnerOnlyTest], [SealedSecureStoreTest], [KitBeforeCommitTest]).
 *
 * Each entry is either a PLACEHOLDER (it does nothing today, and the fix gives it its meaning) or a plain reading of
 * today's code (REAL). The fix replaces only the right-hand side of an entry and keeps what its comment says the entry
 * MEANS. An entry never repairs, retries, filters or sends anything: it only lets a test reach what the fix built.
 * Changing what an entry means, or an assertion that uses it, needs a written security review.
 */
object CliDiskSeam {
    /**
     * Runs [block] while the tool learns who owns a folder from [owner] instead of from the system. [owner] answers a
     * user name for a path. The person running the tool stays the real user of this process. This is how a test shows
     * the tool a home that belongs to someone else, which a test cannot make (it cannot change a file's owner).
     *
     * The fix: the tool asks one function of its own who owns its home (and each folder it checks). Set that function
     * to [owner] for the length of [block], and put back what was there afterwards, also when [block] throws.
     *
     * Today: PLACEHOLDER. The tool never asks who owns its home, so there is nothing to route; [block] runs as it is.
     */
    fun <T> withHomeOwner(owner: (Path) -> String, block: () -> T): T {
        val was = HomeGuard.ownerOf
        HomeGuard.ownerOf = owner
        try { return block() } finally { HomeGuard.ownerOf = was }
    }

    /**
     * Runs [block] while every change the tool makes to the permissions of its home folder fails, the way the system
     * fails it for a folder the person does not own (an IOException, "Operation not permitted"). Nothing else fails.
     *
     * The fix: the tool changes a home folder's permissions through one function of its own. For the length of [block]
     * that function throws instead of changing anything; put back what was there afterwards, also when [block] throws.
     *
     * Today: PLACEHOLDER. The tool's change of permissions cannot be made to fail from a test; [block] runs as it is.
     */
    fun <T> withHomePermissionsRefused(block: () -> T): T {
        val was = HomeGuard.makeOwnerOnly
        HomeGuard.makeOwnerOnly = { p -> throw java.nio.file.FileSystemException(p.toString(), null, "Operation not permitted") }
        try { return block() } finally { HomeGuard.makeOwnerOnly = was }
    }

    /**
     * The records of the secure store of the home [home], opened the way the tool opens them on this machine, as
     * key to value (the same keys and values the tool keeps, for example `cli.session|<origin>|<email>` and
     * `ovh.assist|<origin>`). [env] is the environment the tool ran with (it carries [keyEnv]). This is the round trip a
     * control uses: what the tool kept is what the test reads back. A record that cannot be opened with what [env] names
     * is left out (or the call throws); it is never returned sealed. It never repairs or rewrites the store.
     *
     * Today: REAL. The store is the plain file `secure-state.json` in the home, read as it is.
     */
    @Suppress("UNUSED_PARAMETER")
    fun openSecureStore(home: File, env: (String) -> String?): Map<String, String> = SealedStateFile.records(home, env)

    /**
     * The environment variables that point the tool at where it keeps the key that seals its secure store, at [place]:
     * a folder of the test's own. Two runs given the same [place] are the same machine. Every run in these tests merges
     * this into its environment (a run in another process gets it as its environment), so no test reaches the key
     * store of the user who runs the tests. On a host with no OS key store, the fix may keep the key in a file of its
     * own (never in the file of the store itself), and [place] may say where.
     *
     * Today: PLACEHOLDER. Nothing is sealed, so the tool reads no such setting: no variables.
     */
    @Suppress("UNUSED_PARAMETER")
    fun keyEnv(place: File): Map<String, String> = mapOf(MachineKey.ENV to place.path)

    /**
     * True when [keyEnv] makes the tool keep its key in an OS key store (a keyring) that a copy of the home does not
     * carry. Only then can a copy of the home, on another machine, be kept from opening the store. On a host without a
     * keyring a home copied together with its key file opens: a stated limit.
     *
     * Today: PLACEHOLDER. No keyring is used, so false.
     */
    @Suppress("UNUSED_PARAMETER")
    fun keyringAvailable(keyEnv: Map<String, String>): Boolean = false

    /**
     * Removes from [place] whatever a restart of the machine removes there: anything held only in memory or in storage
     * that does not outlive a restart (a session keyring, a folder in memory). What survives a restart stays.
     *
     * Today: PLACEHOLDER. Nothing is kept at [place], so there is nothing to remove.
     */
    @Suppress("UNUSED_PARAMETER")
    fun machineRestarted(place: File) {}

    /**
     * The files of the home [home] that hold the secure store as the tool keeps it now. A test removes them to stand a
     * store from before the fix in their place.
     *
     * Today: REAL. `secure-state.json`.
     */
    fun secureStoreFiles(home: File): List<File> = listOf(File(home, SealedStateFile.SEALED_NAME))

    /**
     * True when the text [text] of a kit file says, in the way the fix writes it, that this kit is NOT the account's kit
     * (the server refused to make it the account's own). A kit file that holds no such mark is read as a kit in force.
     *
     * Today: PLACEHOLDER. No kit file is ever marked, so false.
     */
    @Suppress("UNUSED_PARAMETER")
    fun markedNotInForce(text: String): Boolean = text.lineSequence().firstOrNull()?.trim() == KIT_NOT_IN_FORCE_MARK

    /**
     * True when [output] (a run's standard output and standard error together) tells the person plainly that the kit in
     * the file it names may be the account's kit now, because the server's answer did not arrive: keep it.
     *
     * Today: PLACEHOLDER. The tool says only that the old kit may no longer work, and keeps no new kit, so false.
     */
    @Suppress("UNUSED_PARAMETER")
    fun saysKitMayBeInForce(output: String): Boolean = KIT_MAY_BE_IN_FORCE.split("{0}").let { (head, tail) -> output.lines().any { it.contains(head) && it.contains(tail) } }

    /**
     * The words with which the tool says that the recovery kit is saved in a file (followed by the file's path).
     *
     * Today: REAL. The line `captureKit` prints after it wrote `--kit-out`.
     */
    const val KIT_SAVED_CLAIM = "Recovery kit written to"
}
