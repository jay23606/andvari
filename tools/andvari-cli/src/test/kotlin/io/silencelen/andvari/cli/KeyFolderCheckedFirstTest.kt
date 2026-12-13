package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Redirect
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.AccountKem
import io.silencelen.andvari.core.crypto.CryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The folder of the key that seals the secure store, and the key file in it, are judged as the home is ([HomeGuard]):
 * before the command sends anything, and again each time an existing key is opened. A key file that is a link is refused,
 * wherever it leads, and nothing outside the key folder is judged or changed. A refusal says "nothing was sent"
 * only when nothing was. The lines that say the store cannot be opened reach the person as they are, and the way out
 * they give (a new sign-in) works. A home given as a link to a folder that is not there yet is made and judged before it
 * is used. A new kit that cannot be handed over before its commit is never committed.
 *
 * Every run names its own key folder ([MachineKey.ENV]); none uses the key folder of the user running the tests.
 */
class KeyFolderCheckedFirstTest {
    private val newPassword = Steps.PASSWORD + " again"

    private fun env(place: File, password: String = Steps.PASSWORD): (String) -> String? = { k ->
        when (k) {
            "ANDVARI_PASSWORD" -> password
            MachineKey.ENV -> place.path
            else -> null
        }
    }

    /** [email] enrolled and signed in on its own device, with its key kept at [place]. */
    private fun account(w: CliWorld, email: String, place: File): File {
        val home = w.home(email)
        w.run(home, "enrol", Steps.enrolLink(w.s, email), "--email", email, "--kit-out", w.kit(email).path, "--trust-card", w.card0,
            "--device-name", email.substringBefore('@'), env = env(place)).ok()
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(place)).ok()
        return home
    }

    private fun keyFile(place: File) = File(place, MachineKey.FILE_NAME)

    private fun someoneElseOwns(vararg theirs: File): (Path) -> String = { p ->
        if (CliDiskRig.samePlace(p, *theirs)) SOMEONE_ELSE else CliDiskRig.ownerName(p)
    }

    private fun ownerOnlyFolder(f: File): File = f.apply { mkdirs(); CliDiskRig.setPerms(this, "rwx------") }

    /** The run stopped with [line] and nothing went to the server from its [from]-th request on. */
    private fun assertRefusedBeforeSending(run: CliRun, p: LyingProxy, from: Int, line: String, why: String) {
        assertNotEquals(0, run.code, "$why: the command went on. Standard error: ${run.err}")
        assertEquals(emptyList(), synchronized(p.seen) { p.seen.drop(from) }, "$why: nothing is sent before the key folder is judged")
        assertTrue(run.err.contains(line), "$why: the refusal says it ($line): ${run.err}")
    }

    // ---- the key folder is judged before anything is sent ----

    /** `enrol` with a key folder another user owns: refused before any request, the kit is not written, no account. */
    @Test fun anEnrolWithAKeyFolderOfAnotherUserSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "key-enrol@example.com"
                val place = ownerOnlyFolder(File(w.tmp, "key-enrol-machine"))
                val kit = File(w.tmp, "key-enrol-kit.txt")
                val from = p.seen.size
                val run = CliDiskSeam.withHomeOwner(someoneElseOwns(place)) {
                    w.run(w.home(me), "enrol", Steps.enrolLink(s, me), "--email", me, "--kit-out", kit.path, "--trust-card", w.card0,
                        env = env(place), dial = p.address)
                }
                assertRefusedBeforeSending(run, p, from, fill(FOLDER_NOT_YOURS, place.path, SOMEONE_ELSE), "enrol")
                assertFalse(kit.exists(), "nothing is written: no kit file")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.REGISTER, from), "no account is made")
            }
        }
    }

    /** `sign-in` with a key (a copy of this machine's) in a folder others can write: refused before any request. */
    @Test fun aSignInWithAKeyFolderOthersCanWriteSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val machine = File(w.tmp, "key-signin-machine")
                val home = account(w, "key-signin@example.com", machine)
                val open = File(w.tmp, "key-signin-open").apply { mkdirs() }
                Files.copy(keyFile(machine).toPath(), keyFile(open).toPath())
                CliDiskRig.setPerms(keyFile(open), "rw-------")
                CliDiskRig.setPerms(open, "rwxrwxrwx")
                val from = p.seen.size
                val run = w.run(home, "sign-in", "--trust-card", w.card0, env = env(open), dial = p.address)
                assertRefusedBeforeSending(run, p, from, fill(FOLDER_OTHERS_CAN_WRITE, open.path), "sign-in")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.LOGIN, from), "no sign-in is sent")
            }
        }
    }

    /** `account kit` with its key folder owned by another user: no request, the new kit is not written, the old kit stays. */
    @Test fun aNewKitWithAKeyFolderOfAnotherUserSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val machine = File(w.tmp, "key-rotate-machine")
                val home = account(w, "key-rotate@example.com", machine)
                val target = File(w.tmp, "key-rotate-new-kit.txt")
                val from = p.seen.size
                val run = CliDiskSeam.withHomeOwner(someoneElseOwns(machine)) {
                    w.run(home, "account", "kit", "--kit-out", target.path, env = env(machine), dial = p.address)
                }
                assertRefusedBeforeSending(run, p, from, fill(FOLDER_NOT_YOURS, machine.path, SOMEONE_ELSE), "account kit")
                assertFalse(target.exists(), "nothing is written: no new kit file")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_SETUP, from), "the old kit is not replaced")
            }
        }
    }

    /** `recover kit` on a new device whose key folder another user owns: no request, so the old kit still works. */
    @Test fun aKitRecoveryWithAKeyFolderOfAnotherUserSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "key-recover@example.com"
                account(w, me, File(w.tmp, "key-recover-machine"))
                val other = ownerOnlyFolder(File(w.tmp, "key-recover-other"))
                val device = File(w.tmp, "key-recover-device")
                val target = File(w.tmp, "key-recover-new-kit.txt")
                val from = p.seen.size
                val run = CliDiskSeam.withHomeOwner(someoneElseOwns(other)) {
                    w.run(device, "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", target.path, origin = null,
                        env = env(other, newPassword), dial = p.address)
                }
                assertRefusedBeforeSending(run, p, from, fill(FOLDER_NOT_YOURS, other.path, SOMEONE_ELSE), "recover kit")
                assertFalse(target.exists(), "nothing is written: no new kit file")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_COMMIT, from), "the old kit is not retired")
            }
        }
    }

    /**
     * `enrol` into a home that is not there yet, with a key file that is a link: refused with the link line before the home
     * is made, so nothing is created anywhere (no home folder, no key folder, no file) and nothing is sent.
     */
    @Test fun anEnrolIntoAMissingHomeWithAKeyLinkMakesNothingAndSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "key-link-new-home@example.com"
                val place = ownerOnlyFolder(File(w.tmp, "key-link-new-home-machine"))
                val target = File(w.tmp, "key-link-new-home-target.key").apply { writeBytes(ByteArray(MachineKey.KEY_BYTES) { 7 }) }
                CliDiskRig.setPerms(target, "rw-------")
                Files.createSymbolicLink(keyFile(place).toPath(), target.toPath())
                val home = w.home(me)
                val kit = File(w.tmp, "key-link-new-home-kit.txt")
                val link = Steps.enrolLink(s, me)
                assertFalse(Files.exists(home.toPath(), LinkOption.NOFOLLOW_LINKS), "the home is not there yet")
                val before = listing(w.tmp)
                val from = p.seen.size
                val run = w.run(home, "enrol", link, "--email", me, "--kit-out", kit.path, "--trust-card", w.card0, env = env(place), dial = p.address)
                assertLinkRefused(run, place, p, from, before, w.tmp, "enrol")
                assertFalse(Files.exists(home.toPath(), LinkOption.NOFOLLOW_LINKS), "no home folder is made")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.REGISTER, from), "no account is made")
            }
        }
    }

    // ---- an existing key's folder and file are judged at every open ----

    /** A signed-in home, its key kept at [machine], and [check] on it. */
    private fun withSignedIn(name: String, check: (w: CliWorld, home: File, machine: File) -> Unit) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val machine = File(w.tmp, "$name-machine")
            val home = account(w, "$name@example.com", machine)
            check(w, home, machine)
        }
    }

    private fun sealedBytes(home: File): ByteArray = Files.readAllBytes(File(home, SealedStateFile.SEALED_NAME).toPath())

    /** The key's folder became writable by others: the store is neither read nor written with that key. */
    @Test fun anExistingKeyInAFolderOthersCanWriteIsRefused() = withSignedIn("key-open-folder") { w, home, machine ->
        val before = sealedBytes(home)
        CliDiskRig.setPerms(machine, "rwxrwxrwx")
        val run = w.run(home, "item", "list", "personal", env = env(machine))
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_OTHERS_CAN_WRITE, machine.path)), run.err)
        assertTrue(before.contentEquals(sealedBytes(home)), "the store is not written")
    }

    /** The key file itself is writable by others: refused. */
    @Test fun anExistingKeyFileOthersCanWriteIsRefused() = withSignedIn("key-open-file") { w, home, machine ->
        CliDiskRig.setPerms(keyFile(machine), "rw-rw-rw-")
        val run = w.run(home, "item", "list", "personal", env = env(machine))
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_OTHERS_CAN_WRITE, keyFile(machine).path)), run.err)
    }

    /** The key file belongs to another user: refused. */
    @Test fun anExistingKeyFileOfAnotherUserIsRefused() = withSignedIn("key-their-file") { w, home, machine ->
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(keyFile(machine))) { w.run(home, "item", "list", "personal", env = env(machine)) }
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_NOT_YOURS, keyFile(machine).path, SOMEONE_ELSE)), run.err)
    }

    /** The key folder belongs to another user: refused at the open. */
    @Test fun anExistingKeyInAFolderOfAnotherUserIsRefused() = withSignedIn("key-their-folder") { w, home, machine ->
        val before = sealedBytes(home)
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(machine)) { w.run(home, "item", "list", "personal", env = env(machine)) }
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_NOT_YOURS, machine.path, SOMEONE_ELSE)), run.err)
        assertTrue(before.contentEquals(sealedBytes(home)), "the store is not written")
    }

    /** A key file of the person's own that others can read is made owner-only (0600) before it is used. */
    @Test fun anExistingKeyFileOthersCanReadIsMadeOwnerOnly() = withSignedIn("key-read-file") { w, home, machine ->
        CliDiskRig.setPerms(keyFile(machine), "rw-r--r--")
        w.run(home, "item", "list", "personal", env = env(machine)).exits(0)
        assertEquals("rw-------", CliDiskRig.perms(keyFile(machine)))
    }

    /** The key file is a link to a key file of another user elsewhere: refused as a link, and what it leads to is not judged. */
    @Test fun aKeyFileLinkToAFileOfAnotherUserIsRefused() = withSignedIn("key-link-file") { w, home, machine ->
        val elsewhere = ownerOnlyFolder(File(w.tmp, "key-link-elsewhere"))
        val theirs = File(elsewhere, "their.key")
        Files.move(keyFile(machine).toPath(), theirs.toPath())
        Files.createSymbolicLink(keyFile(machine).toPath(), theirs.toPath())
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(theirs)) { w.run(home, "item", "list", "personal", env = env(machine)) }
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(linkLine(machine)), run.err)
    }

    // ---- a key file that is a link is refused, wherever it leads: nothing outside the key folder is judged or changed ----

    /** The key file of [machine] moved to [file] (made where it goes), and a link to it left in its place. */
    private fun keyMovedTo(machine: File, file: File) {
        Files.move(keyFile(machine).toPath(), file.toPath())
        Files.createSymbolicLink(keyFile(machine).toPath(), file.toPath())
    }

    private fun real(f: File): String = f.toPath().toRealPath().toString()

    /**
     * The key file is a link to the person's own owner-only key in a folder others can write: refused at the first
     * command. Someone who can write there then swaps the key for a link to an unrelated file of the person's (32 bytes,
     * others can read it): every command, the sign-in too, is still refused, that file's permissions are not changed, and
     * nothing is sealed under its bytes.
     */
    @Test fun aKeyLinkIntoAFolderOthersCanWriteIsRefusedAndNothingIsSealedUnderSwappedBytes() = withSignedIn("key-link-open") { w, home, machine ->
        val shared = File(w.tmp, "key-link-open-shared").apply { mkdirs() }
        CliDiskRig.setPerms(shared, "rwxrwxrwx")
        val linked = File(shared, "mine.key")
        keyMovedTo(machine, linked)
        val line = linkLine(machine)
        val before = sealedBytes(home)
        val first = w.run(home, "item", "list", "personal", env = env(machine))
        assertNotEquals(0, first.code, "the first command is refused: " + first.out + first.err)
        assertTrue(first.err.contains(line), first.err)

        val known = File(w.tmp, "key-link-open-known.bin").apply { writeBytes(ByteArray(MachineKey.KEY_BYTES) { 7 }) }
        CliDiskRig.setPerms(known, "rw-r--r--")
        Files.delete(linked.toPath())
        Files.createSymbolicLink(linked.toPath(), known.toPath())
        for (args in listOf(listOf("item", "list", "personal"), listOf("sign-in", "--trust-card", w.card0))) {
            val run = w.run(home, *args.toTypedArray(), env = env(machine))
            assertNotEquals(0, run.code, "${args.first()} after the swap is refused: " + run.out + run.err)
            assertTrue(run.err.contains(line), run.err)
            assertEquals("rw-r--r--", CliDiskRig.perms(known), "${args.first()}: the person's unrelated file is not changed")
        }
        assertTrue(before.contentEquals(sealedBytes(home)), "nothing is sealed under the swapped bytes")
    }

    /** The key file is a link to the person's own key in a folder another user owns: refused as a link. */
    @Test fun aKeyLinkIntoAFolderOfAnotherUserIsRefused() = withSignedIn("key-link-their-folder") { w, home, machine ->
        val theirs = ownerOnlyFolder(File(w.tmp, "key-link-their-folder-place"))
        keyMovedTo(machine, File(theirs, "mine.key"))
        val before = sealedBytes(home)
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(theirs)) { w.run(home, "item", "list", "personal", env = env(machine)) }
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(linkLine(machine)), run.err)
        assertTrue(before.contentEquals(sealedBytes(home)), "the store is not written")
    }

    /** A chain of links through a folder others can write: refused as a link, at the key file. */
    @Test fun aKeyLinkChainThroughAFolderOthersCanWriteIsRefused() = withSignedIn("key-link-chain") { w, home, machine ->
        val hop = File(w.tmp, "key-link-chain-hop").apply { mkdirs() }
        CliDiskRig.setPerms(hop, "rwxrwxrwx")
        val end = ownerOnlyFolder(File(w.tmp, "key-link-chain-end"))
        val key = File(end, "mine.key")
        Files.move(keyFile(machine).toPath(), key.toPath())
        val step = File(hop, "step.key")
        Files.createSymbolicLink(step.toPath(), key.toPath())
        Files.createSymbolicLink(keyFile(machine).toPath(), step.toPath())
        val run = w.run(home, "item", "list", "personal", env = env(machine))
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(linkLine(machine)), run.err)
    }

    /**
     * A link to the person's own key in a home-like folder of theirs that others can only read and enter (it holds a
     * public_html folder): refused as a link, and that folder, and the folder in it, are not changed.
     */
    @Test fun aKeyLinkIntoAFolderOthersCanReadIsRefusedAndThatFolderIsNotChanged() = withSignedIn("key-link-read-folder") { w, home, machine ->
        val mine = File(w.tmp, "key-link-read-folder-place").apply { mkdirs() }
        val web = File(mine, "public_html").apply { mkdirs() }
        CliDiskRig.setPerms(mine, "rwxr-xr-x")
        CliDiskRig.setPerms(web, "rwxr-xr-x")
        keyMovedTo(machine, File(mine, "mine.key"))
        val before = listing(w.tmp)
        assertLinkRefused(w.run(home, "item", "list", "personal", env = env(machine)), machine, null, 0, before, w.tmp, "item list")
        assertEquals("rwxr-xr-x", CliDiskRig.perms(mine), "the folder the link leads into is not changed")
        assertEquals("rwxr-xr-x", CliDiskRig.perms(web), "nor the folder in it")
    }

    /** The line that refuses the key file of [machine] as a link. */
    private fun linkLine(machine: File) = fill(KEY_FILE_IS_A_LINK, keyFile(machine).path)

    /**
     * Every entry at and under [roots] as the system lists it, a link never followed: its kind and permissions, and its
     * bytes' digest (for a link, where it points).
     */
    private fun listing(vararg roots: File): Map<String, String> {
        val all = sortedMapOf<String, String>()
        for (r in roots) {
            if (!Files.exists(r.toPath(), LinkOption.NOFOLLOW_LINKS)) {
                all[r.path] = "absent"
                continue
            }
            Files.walk(r.toPath()).use { s -> s.forEach { e -> all[e.toString()] = entry(e) } }
        }
        return all
    }

    private fun entry(p: Path): String = when {
        Files.isSymbolicLink(p) -> "link to " + Files.readSymbolicLink(p)
        Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS) -> "folder " + CliDiskRig.perms(p)
        else -> "file " + CliDiskRig.perms(p) + " " + Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(p)))
    }

    /**
     * [run] refused with the key-file line alone; nothing sent through [p] (when given) from its [from]-th request on; and
     * nothing created or changed at or under [watched], by listing and byte for byte, against [before].
     */
    private fun assertLinkRefused(run: CliRun, machine: File, p: LyingProxy?, from: Int, before: Map<String, String>, watched: File, why: String) {
        assertNotEquals(0, run.code, "$why is refused: " + run.out + run.err)
        assertTrue(run.err.contains(linkLine(machine)), "$why: the line says it: ${run.err}")
        assertFalse(run.err.contains("unexpected error"), "$why: no wrapper around the line: ${run.err}")
        assertFalse(run.err.contains("Exception"), "$why: no class name: ${run.err}")
        if (p != null) assertEquals(emptyList(), synchronized(p.seen) { p.seen.drop(from) }, "$why: nothing is sent")
        assertEquals(before, listing(watched), "$why: nothing is created or changed anywhere")
    }

    /** [withSignedIn], with the account's later requests through a [LyingProxy] that sees each one. */
    private fun withSignedInBehindProxy(name: String, check: (w: CliWorld, home: File, machine: File, p: LyingProxy) -> Unit) {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val machine = File(w.tmp, "$name-machine")
                val home = account(w, "$name@example.com", machine)
                check(w, home, machine, p)
            }
        }
    }

    /**
     * A folder S others can write; S/sub a link to the person's own owner-only folder; the key file a link to
     * S/sub/mine.key. The first command is refused as a link: nothing is sent, nothing anywhere is created or changed.
     * Someone who can write in S then points sub at a folder of the person's (0755) holding a 32-byte file others can read:
     * every later command, the sign-in too, is refused the same way, that folder and file keep their permissions, and
     * nothing is sealed under the file's bytes.
     */
    @Test fun aKeyLinkThroughAFolderLinkInAFolderOthersCanWriteIsRefusedAtTheFirstCommand() = withSignedInBehindProxy("key-probe") { w, home, machine, p ->
        val shared = File(w.tmp, "key-probe-s").apply { mkdirs() }
        CliDiskRig.setPerms(shared, "rwxrwxrwx")
        val mine = ownerOnlyFolder(File(w.tmp, "key-probe-mine"))
        val sub = File(shared, "sub")
        Files.createSymbolicLink(sub.toPath(), mine.toPath())
        Files.move(keyFile(machine).toPath(), File(mine, "mine.key").toPath())
        Files.createSymbolicLink(keyFile(machine).toPath(), File(sub, "mine.key").toPath())
        val sealed = sealedBytes(home)
        var before = listing(w.tmp)
        var from = p.seen.size
        assertLinkRefused(w.run(home, "sync", env = env(machine), dial = p.address), machine, p, from, before, w.tmp, "the first command")

        val known = File(w.tmp, "key-probe-known").apply { mkdirs() }
        CliDiskRig.setPerms(known, "rwxr-xr-x")
        val knownKey = File(known, "mine.key").apply { writeBytes(ByteArray(MachineKey.KEY_BYTES) { 7 }) }
        CliDiskRig.setPerms(knownKey, "rw-r--r--")
        Files.delete(sub.toPath())
        Files.createSymbolicLink(sub.toPath(), known.toPath())
        for (args in listOf(listOf("item", "list", "personal"), listOf("sync"), listOf("sign-in", "--trust-card", w.card0))) {
            before = listing(w.tmp)
            from = p.seen.size
            val run = w.run(home, *args.toTypedArray(), env = env(machine), dial = p.address)
            assertLinkRefused(run, machine, p, from, before, w.tmp, "${args.first()} after the swap")
        }
        assertEquals("rwxr-xr-x", CliDiskRig.perms(known), "the person's folder is not changed")
        assertEquals("rw-r--r--", CliDiskRig.perms(knownKey), "nor the file in it")
        assertTrue(sealed.contentEquals(sealedBytes(home)), "nothing is sealed under the swapped bytes")
    }

    /**
     * The key file is a link to the person's own key in an owner-only folder of theirs: refused all the same. Nothing is
     * sent, nothing anywhere is created or changed, and the link and what it leads to are left exactly as they were.
     */
    @Test fun aKeyLinkIntoThePersonsOwnOwnerOnlyFolderIsRefused() = withSignedInBehindProxy("key-link-own") { w, home, machine, p ->
        val own = ownerOnlyFolder(File(w.tmp, "key-link-own-place"))
        val target = File(own, "mine.key")
        keyMovedTo(machine, target)
        val points = Files.readSymbolicLink(keyFile(machine).toPath())
        val bytes = Files.readAllBytes(target.toPath())
        val before = listing(w.tmp)
        val from = p.seen.size
        assertLinkRefused(w.run(home, "sync", env = env(machine), dial = p.address), machine, p, from, before, w.tmp, "sync")
        assertEquals(points, Files.readSymbolicLink(keyFile(machine).toPath()), "the link is left as it was")
        assertTrue(bytes.contentEquals(Files.readAllBytes(target.toPath())), "what it leads to keeps its bytes")
        assertEquals("rw-------", CliDiskRig.perms(target), "and its permissions")
    }

    /** A key file that is a link to nothing: refused the same way, by every command, and nothing is made where it points. */
    @Test fun aDanglingKeyLinkIsRefusedAndNothingIsMadeWhereItPoints() = withSignedInBehindProxy("key-link-dangling") { w, home, machine, p ->
        val nowhere = File(File(w.tmp, "key-link-dangling-nowhere"), "mine.key")
        Files.delete(keyFile(machine).toPath())
        Files.createSymbolicLink(keyFile(machine).toPath(), nowhere.toPath())
        for (args in listOf(listOf("sync"), listOf("sign-in", "--trust-card", w.card0))) {
            val before = listing(w.tmp)
            val from = p.seen.size
            assertLinkRefused(w.run(home, *args.toTypedArray(), env = env(machine), dial = p.address), machine, p, from, before, w.tmp, args.first())
        }
        assertFalse(nowhere.parentFile.exists(), "nothing is made where the link points")
    }

    /**
     * A key folder given as a link is judged where it leads by the home's rules: a folder others can write is refused,
     * naming both ends, before anything is sent, and nothing anywhere is created or changed.
     */
    @Test fun aKeyFolderLinkToAFolderOthersCanWriteIsRefused() = withSignedInBehindProxy("key-folder-link-open") { w, home, machine, p ->
        val open = File(w.tmp, "key-folder-link-open-real").apply { mkdirs() }
        Files.copy(keyFile(machine).toPath(), keyFile(open).toPath())
        CliDiskRig.setPerms(keyFile(open), "rw-------")
        CliDiskRig.setPerms(open, "rwxrwxrwx")
        val link = File(w.tmp, "key-folder-link-open-link")
        Files.createSymbolicLink(link.toPath(), open.toPath())
        val before = listing(w.tmp)
        val from = p.seen.size
        val run = w.run(home, "sync", env = env(link), dial = p.address)
        assertRefusedBeforeSending(run, p, from, fill(FOLDER_OTHERS_CAN_WRITE, fill(LINK_LEADS_TO, link.path, real(open))), "sync")
        assertEquals(before, listing(w.tmp), "nothing is created or changed anywhere")
    }

    /** Control: a key folder given as a link to the person's own owner-only key folder is used, with the key in it. */
    @Test fun aKeyFolderLinkToThePersonsOwnFolderIsUsed() = withSignedIn("key-folder-link-own") { w, home, machine ->
        val link = File(w.tmp, "key-folder-link-own-link")
        Files.createSymbolicLink(link.toPath(), machine.toPath())
        w.run(home, "item", "list", "personal", env = env(link)).exits(0, "the key folder, linked, is used")
        w.run(home, "sync", env = env(link)).exits(0, "and again")
        assertEquals("rwx------", CliDiskRig.perms(machine))
    }

    /**
     * The key file is judged, then a link is put at its name before it is opened: the open refuses it with the link line
     * naming the key file (never an unexpected error), nothing is read through it, and nothing anywhere is changed.
     */
    @Test fun aKeyLinkPutAtTheNameBetweenTheJudgeAndTheOpenIsRefusedWithTheLinkLine() {
        val machine = ownerOnlyFolder(File(tmp, "judged-then-linked-machine"))
        val key = keyFile(machine).apply { writeBytes(ByteArray(MachineKey.KEY_BYTES) { 1 }) }
        CliDiskRig.setPerms(key, "rw-------")
        val elsewhere = File(tmp, "judged-then-linked-elsewhere.key").apply { writeBytes(ByteArray(MachineKey.KEY_BYTES) { 7 }) }
        CliDiskRig.setPerms(elsewhere, "rw-------")
        val f = HomeGuard.prepare(machine).resolve(MachineKey.FILE_NAME)
        assertTrue(HomeGuard.judgeFile(f, key.path), "the judge finds the key file and lets it through")
        Files.delete(f)
        Files.createSymbolicLink(f, elsewhere.toPath())
        val before = listing(tmp)
        val refused = assertFailsWith<CliError>("the open refuses the link") { MachineKey.readNoFollow(f, key.path) }
        assertEquals(linkLine(machine), refused.message)
        assertEquals(KEY_FOLDER_REFUSED, refused.key)
        assertEquals(before, listing(tmp), "nothing is created or changed anywhere")
    }

    // ---- a change to owner-only that the file system accepts and does not make (vfat, exfat) ----

    /**
     * Runs [block] while the change of a folder's ([HomeGuard.makeOwnerOnly]) and of the key file's
     * ([HomeGuard.makeFileOwnerOnly]) permissions reports success and changes nothing, as a vfat or exfat mount does.
     */
    private fun <T> withModeChangesIgnored(block: () -> T): T {
        val folder = HomeGuard.makeOwnerOnly
        val file = HomeGuard.makeFileOwnerOnly
        HomeGuard.makeOwnerOnly = {}
        HomeGuard.makeFileOwnerOnly = {}
        try { return block() } finally { HomeGuard.makeOwnerOnly = folder; HomeGuard.makeFileOwnerOnly = file }
    }

    /** A home of the person's own at 0755 whose change to owner-only does not take: refused, and nothing is written in it. */
    @Test fun aHomeWhoseChangeToOwnerOnlyDidNotTakeIsRefused() {
        val home = File(tmp, "mode-kept-home").apply { mkdirs() }
        CliDiskRig.setPerms(home, "rwxr-xr-x")
        val before = listing(tmp)
        val run = withModeChangesIgnored { CliDiskRig.runAt(home, "whoami") }
        assertNotEquals(0, run.code, "refused: " + run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_NOT_MADE_OWNER_ONLY, home.path, "rwxr-xr-x")), run.err)
        assertFalse(run.err.contains("unexpected error"), "no wrapper around the line: ${run.err}")
        assertEquals(before, listing(tmp), "nothing is created or changed anywhere")
    }

    /** A key file others can read whose change to owner-only does not take: refused before anything is sent, nothing changed. */
    @Test fun aKeyFileWhoseChangeToOwnerOnlyDidNotTakeIsRefused() = withSignedInBehindProxy("key-mode-kept") { w, home, machine, p ->
        CliDiskRig.setPerms(keyFile(machine), "rw-r--r--")
        val before = listing(w.tmp)
        val from = p.seen.size
        val run = withModeChangesIgnored { w.run(home, "sync", env = env(machine), dial = p.address) }
        assertRefusedBeforeSending(run, p, from, fill(FOLDER_NOT_MADE_OWNER_ONLY, keyFile(machine).path, "rw-r--r--"), "sync")
        assertFalse(run.err.contains("unexpected error"), "no wrapper around the line: ${run.err}")
        assertEquals(before, listing(w.tmp), "nothing is created or changed anywhere")
    }

    // ---- the store's two lines reach the person as they are, and their way out works ----

    private fun assertLineAlone(run: CliRun, line: String) {
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(line), "the line is said: ${run.err}")
        assertFalse(run.err.contains("unexpected error"), "no wrapper around the line: ${run.err}")
        assertFalse(run.err.contains("Exception"), "no class name: ${run.err}")
    }

    /** No key at the key place: the "can't be opened" line alone; then a sign-in works, and so does the next command. */
    @Test fun aStoreWithNoKeySaysSoAndASignInMends() = withSignedIn("key-gone") { w, home, machine ->
        Files.delete(keyFile(machine).toPath())
        val line = fill(SECURE_STORE_UNOPENABLE, File(home, SealedStateFile.SEALED_NAME).path, keyFile(machine).path)
        assertLineAlone(w.run(home, "item", "list", "personal", env = env(machine)), line)
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine)).exits(0, "the line's way out: sign in again")
        w.run(home, "item", "list", "personal", env = env(machine)).exits(0, "after the sign-in the store opens")
    }

    /** A key file of the wrong size: the "damaged" line alone; once the file is deleted as it says, a sign-in works. */
    @Test fun aDamagedKeySaysSoAndDeletingItThenSigningInMends() = withSignedIn("key-damaged") { w, home, machine ->
        Files.write(keyFile(machine).toPath(), ByteArray(5))
        assertLineAlone(w.run(home, "item", "list", "personal", env = env(machine)), fill(SECURE_STORE_KEY_DAMAGED, keyFile(machine).path))
        Files.delete(keyFile(machine).toPath())
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine)).exits(0, "the line's way out: delete the key file, sign in again")
        w.run(home, "item", "list", "personal", env = env(machine)).exits(0, "after the sign-in the store opens")
    }

    /** An old plain store that does not parse: the "can't be opened" line alone; then a sign-in works, and replaces it. */
    @Test fun anOldPlainStoreThatDoesNotParseSaysSoAndASignInMends() = withSignedIn("key-plain-broken") { w, home, machine ->
        Files.delete(File(home, SealedStateFile.SEALED_NAME).toPath())
        val plain = File(home, SealedStateFile.PLAIN_NAME)
        plain.writeText("{\"cli.session|")
        CliDiskRig.setPerms(plain, "rw-------")
        assertLineAlone(w.run(home, "item", "list", "personal", env = env(machine)), fill(SECURE_STORE_UNOPENABLE, plain.path, keyFile(machine).path))
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine)).exits(0, "the line's way out: sign in again")
        assertFalse(plain.exists(), "the sign-in replaced the plain store that did not parse")
        assertTrue(File(home, SealedStateFile.SEALED_NAME).isFile, "with the sealed store")
        w.run(home, "item", "list", "personal", env = env(machine)).exits(0, "after the sign-in the store opens")
    }

    /**
     * An old plain store that does not parse, beside a sealed store that opens: the sign-in that says "signed in" sets the
     * plain file aside under a name that says it is damaged (its bytes kept, nothing of it printed), and the commands after
     * it work.
     */
    @Test fun anOldPlainStoreThatDoesNotParseBesideASealedOneIsSetAsideBySignIn() = withSignedIn("key-plain-beside") { w, home, machine ->
        val plain = File(home, SealedStateFile.PLAIN_NAME)
        val broken = "{\"cli.session|beside"
        plain.writeText(broken)
        CliDiskRig.setPerms(plain, "rw-------")
        val signIn = w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine))
        assertTrue(signIn.exits(0, "the sign-in goes on").out.contains("signed in"), signIn.out)
        assertFalse((signIn.out + signIn.err).contains("cli.session|beside"), "nothing of the store is printed")
        assertFalse(plain.exists(), "the plain store that did not parse is no longer read")
        val aside = File(home, "secure-state.json.damaged")
        assertEquals(broken, aside.takeIf { it.isFile }?.readText(), "it is set aside under a name that says it is damaged, never deleted")
        w.run(home, "sync", env = env(machine)).exits(0, "after the sign-in the next command works")
        w.run(home, "item", "list", "personal", env = env(machine)).exits(0, "and the one after it")
    }

    /** The plain store a sign-in sets aside, which others could read, is made owner-only (0600) once it is moved. */
    @Test fun aDamagedPlainStoreSetAsideBySignInIsMadeOwnerOnly() = withSignedIn("key-plain-aside-mode") { w, home, machine ->
        val plain = File(home, SealedStateFile.PLAIN_NAME)
        val broken = "{\"cli.session|mode"
        plain.writeText(broken)
        CliDiskRig.setPerms(plain, "rw-r--r--")
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine)).exits(0, "the sign-in goes on")
        val aside = File(home, SealedStateFile.DAMAGED_NAME)
        assertEquals(broken, aside.takeIf { it.isFile }?.readText(), "it is set aside, its bytes kept")
        assertEquals("rw-------", CliDiskRig.perms(aside), "and made owner-only")
    }

    /** Control: a plain store that is a link is set aside as a link, and what it leads to is neither changed nor made 0600. */
    @Test fun aPlainStoreThatIsALinkIsSetAsideAsALinkAndWhatItLeadsToIsNotChanged() = withSignedIn("key-plain-aside-link") { w, home, machine ->
        val outside = File(w.tmp, "key-plain-aside-link-target.json")
        val broken = "{\"cli.session|link"
        outside.writeText(broken)
        CliDiskRig.setPerms(outside, "rw-r--r--")
        Files.createSymbolicLink(File(home, SealedStateFile.PLAIN_NAME).toPath(), outside.toPath())
        w.run(home, "sign-in", "--trust-card", w.card0, env = env(machine)).exits(0, "the sign-in goes on")
        val aside = File(home, SealedStateFile.DAMAGED_NAME).toPath()
        assertTrue(Files.isSymbolicLink(aside), "the link is moved as a link")
        assertEquals(outside.toPath(), Files.readSymbolicLink(aside), "pointing where it did")
        assertEquals("rw-r--r--", CliDiskRig.perms(outside), "what it leads to is not made owner-only")
        assertEquals(broken, outside.readText(), "nor changed")
    }

    // ---- a home given as a link to a folder that is not there yet ----

    private val tmp: File = Files.createTempDirectory("key-folder-checked").toFile()

    /** The folder the link leads to is made owner-only, then judged, before the command uses it. */
    @Test fun aLinkToAMissingFolderIsMadeOwnerOnlyAndUsed() {
        val target = File(tmp, "missing-home")
        val link = File(tmp, "link-home")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        CliDiskRig.runAt(link, "whoami").exits(0)
        assertEquals("rwx------", CliDiskRig.perms(target), "the folder the link leads to is made owner-only")
        assertTrue(Files.isSymbolicLink(link.toPath()), "the link stays")
    }

    /** Once made, the folder the link leads to is judged like any home: here it belongs to someone else, so it is refused. */
    @Test fun aLinkToAMissingFolderIsJudgedOnceMade() {
        val target = File(tmp, "missing-theirs")
        val link = File(tmp, "link-theirs")
        Files.createSymbolicLink(link.toPath(), target.toPath())
        val run = CliDiskSeam.withHomeOwner(someoneElseOwns(target)) { CliDiskRig.runAt(link, "whoami") }
        assertNotEquals(0, run.code, run.out + run.err)
        val named = fill(LINK_LEADS_TO, link.path, tmp.toPath().toRealPath().resolve(target.name).toString())
        assertTrue(run.err.contains(fill(FOLDER_NOT_YOURS, named, SOMEONE_ELSE)), run.err)
    }

    // ---- a home or key folder that cannot be made: the approved line, nothing sent ----

    private fun aFile(name: String): File = File(tmp, name).apply { writeText("not a folder") }

    private fun assertNotMade(run: CliRun, named: String) {
        assertNotEquals(0, run.code, run.out + run.err)
        assertTrue(run.err.contains(fill(FOLDER_NOT_MADE_OWNER_ONLY, named, "Not a directory")), run.err)
        assertFalse(run.err.contains("unexpected error"), "no wrapper around the line: ${run.err}")
        assertFalse(run.err.contains("Exception"), "no class name: ${run.err}")
    }

    /** A home under a file cannot be made: the approved line, not an unexpected error. */
    @Test fun aHomeUnderAFileSaysItCannotBeMade() {
        val home = File(aFile("home-under-a-file"), "home")
        assertNotMade(CliDiskRig.runAt(home, "whoami"), home.path)
    }

    /** A home given as a link to a path under a file: the same, naming both ends. */
    @Test fun aHomeLinkToAPathUnderAFileSaysItCannotBeMade() {
        val end = File(aFile("link-end-under-a-file"), "home")
        val link = File(tmp, "link-under-a-file")
        Files.createSymbolicLink(link.toPath(), end.toPath())
        assertNotMade(CliDiskRig.runAt(link, "whoami"), fill(LINK_LEADS_TO, link.path, end.path))
    }

    /** A key folder under a file cannot be made: `enrol` stops with the approved line before any request. */
    @Test fun aKeyFolderUnderAFileStopsEnrolBeforeSending() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "key-under-file@example.com"
                val place = File(File(w.tmp, "key-under-a-file").apply { writeText("not a folder") }, "machine")
                val kit = File(w.tmp, "key-under-file-kit.txt")
                val from = p.seen.size
                val run = w.run(w.home(me), "enrol", Steps.enrolLink(s, me), "--email", me, "--kit-out", kit.path, "--trust-card", w.card0,
                    env = env(place), dial = p.address)
                assertNotMade(run, place.path)
                assertRefusedBeforeSending(run, p, from, fill(FOLDER_NOT_MADE_OWNER_ONLY, place.path, "Not a directory"), "enrol")
                assertFalse(kit.exists(), "nothing is written: no kit file")
            }
        }
    }

    // ---- a new kit that cannot be handed over before its commit is never committed ----

    /**
     * `recover kit` where the new kit's account ID cannot be worked out before the commit (this run's crypto refuses the
     * derivation of the account's post-quantum key from the seed, [AccountKem.INFO]): the commit is not sent, and the old kit
     * still recovers the account.
     */
    @Test fun aRecoveredKitWithNoAccountIdBeforeTheCommitIsNotCommitted() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "key-no-id@example.com"
                val machine = File(w.tmp, "key-no-id-machine")
                account(w, me, machine)
                val from = p.seen.size
                val label = AccountKem.INFO.encodeToByteArray()
                val noKem: (CryptoProvider) -> CryptoProvider = { inner ->
                    object : CryptoProvider by inner {
                        override fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
                            val labelled = data.size > label.size && data.copyOfRange(data.size - 1 - label.size, data.size - 1).contentEquals(label)
                            if (labelled) throw IllegalStateException("this run derives no account key from a seed")
                            return inner.hmacSha256(key, data)
                        }
                    }
                }
                val out = ByteArrayOutputStream()
                val err = ByteArrayOutputStream()
                val code = synchronized(CliDiskRig) {
                    val old = System.err
                    System.setErr(PrintStream(err, true))
                    try {
                        Cli.runWith(
                            listOf("--home", File(w.tmp, "key-no-id-device").path, "recover", "kit", "--kit-file", w.kit(me).path,
                                "--kit-out", File(w.tmp, "key-no-id-new-kit.txt").path),
                            PrintStream(out, true), env(machine, newPassword), { null }, s::now, { Redirect.client(s.origin, p.address) }, noKem,
                        )
                    } finally {
                        System.setErr(old)
                    }
                }
                assertNotEquals(0, code, out.toString() + err.toString())
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_COMMIT, from), "the commit is not sent: ${p.seen.drop(from)}")
                w.run(File(w.tmp, "key-no-id-device-2"), "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", File(w.tmp, "key-no-id-kit-2.txt").path,
                    origin = null, env = env(machine, newPassword)).exits(0, "the old kit still recovers the account")
            }
        }
    }

    companion object {
        const val SOMEONE_ELSE = "someone-else"
    }
}
