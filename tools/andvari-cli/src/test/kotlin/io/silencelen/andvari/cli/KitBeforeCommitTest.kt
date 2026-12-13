package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.CliDiskRig.Seen
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * A new recovery kit is on disk before the server makes it the account's own.
 *
 * Before, `--kit-out` was checked before anything was sent (the file must not exist), and the kit was written only after
 * the server had made it the account's own. A write that failed then (the name was taken meanwhile, the disk was full,
 * the folder was read-only, the path led nowhere) lost the new kit; after `recover kit` or `account kit` the old kit no
 * longer worked either.
 *
 * Now the new kit is written, owner-only, to `--kit-out` or to a place the tool names in the kit's folder or the
 * device's home, before the request that makes it the account's own is sent (`enrol`, `sign-up`, `account kit`,
 * `recover kit`, `recover assist`). A kit that cannot be written stops the command before that request, and the old kit
 * (or the waiting request, or the free address) still works. A kit the server then refuses is removed or marked as not
 * in force ([CliDiskSeam.markedNotInForce]). A kit whose request got no answer may be in force, so it is kept unmarked,
 * and the tool says where it is and that it may be the one in force ([CliDiskSeam.saysKitMayBeInForce]). The tool never
 * says a kit is saved when it is not ([CliDiskSeam.KIT_SAVED_CLAIM]).
 *
 * Every run whose order matters goes through a [LyingProxy]. At the request that makes the kit the account's own, the
 * proxy takes a picture of the files under the kit's folder and the device's home ([CliDiskRig.snapshot]) before it
 * lets the request through, answers it otherwise, or drops it.
 */
class KitBeforeCommitTest {
    private val newPassword = Steps.PASSWORD + " again"

    private fun pw(p: String): (String) -> String? = { if (it == "ANDVARI_PASSWORD") p else null }

    /** A picture of [roots] taken when [route] arrives, then [then] with the request (forward, refuse or drop it). */
    private class AtCommit(val route: WireRoute, vararg val roots: File) {
        @Volatile var seen: Map<String, Seen>? = null

        fun answer(then: (() -> Pair<Int, ByteArray>) -> Pair<Int, String> = { forward -> forward().let { (st, b) -> st to String(b) } }):
            Pair<WireRoute, (ByteArray, () -> Pair<Int, ByteArray>) -> Pair<Int, String>> =
            route to { _, forward ->
                if (seen == null) seen = CliDiskRig.snapshot(*roots)
                then(forward)
            }
    }

    /**
     * The kit line held by some file in the picture [at] taken at the request: the new kit was on disk, owner-only, before
     * the server made it the account's own. Answers that line.
     */
    private fun assertKitOnDiskAtCommit(at: AtCommit): String {
        val seen = assertNotNull(at.seen, "rig: the request that makes the kit the account's own was sent")
        val lines = CliDiskRig.kitLines(seen)
        assertEquals(1, lines.size, "the new kit is on disk before the server makes it the account's own (kits on disk then: ${lines.size})")
        val line = lines.single()
        for ((path, f) in CliDiskRig.holding(seen, line)) assertEquals("rw-------", f.perms, "the kit written before the request is owner-only: $path")
        return line
    }

    // ---- controls: green today ----

    /** `account kit --kit-out FILE`: the kit is in the file, owner-only, and the tool says so. */
    @Test fun control_aNewKitIsWrittenToKitOut() {
        TestServer().use { s ->
            val w = CliWorld(s)
            val me = "kit-control@example.com"
            val home = w.account(me)
            val out = File(w.tmp, "kit-control").apply { mkdirs() }
            val target = File(out, "new-kit.txt")
            val run = w.run(home, "account", "kit", "--kit-out", target.path).exits(0)
            assertTrue(target.readText().startsWith("andvari recovery kit for account"), target.readText())
            assertNotNull(CliDiskRig.kitLine(target.readText()), "the kit file holds the kit's line")
            assertEquals("rw-------", CliDiskRig.perms(target))
            assertTrue((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), run.out + run.err)
        }
    }

    // ---- what the fix must do: red today ----

    /** `account kit`: the new kit is on disk before `PUT /recovery/self-setup`, and it is the kit the file holds at the end. */
    @Test fun accountKitIsOnDiskBeforeTheServerTakesIt() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account("kit-order@example.com")
                val out = File(w.tmp, "kit-order").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val at = AtCommit(WireRoute.RECOVERY_SELF_SETUP, out, home)
                p.answer = mapOf(at.answer())
                w.run(home, "account", "kit", "--kit-out", target.path, dial = p.address).exits(0)
                val line = assertKitOnDiskAtCommit(at)
                assertEquals(line, CliDiskRig.kitLine(target.readText()), "the kit written first is the kit in the file")
                assertEquals("rw-------", CliDiskRig.perms(target))
            }
        }
    }

    /** `recover kit`: the new kit is on disk before `POST /recovery/self/commit` retires the old one. */
    @Test fun recoverKitIsOnDiskBeforeTheServerTakesIt() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "recover-order@example.com"
                w.account(me)
                val device = File(w.tmp, "recover-order-device")
                val out = File(w.tmp, "recover-order").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val at = AtCommit(WireRoute.RECOVERY_SELF_COMMIT, out, device)
                p.answer = mapOf(at.answer())
                w.run(device, "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", target.path, origin = null, env = pw(newPassword), dial = p.address).exits(0)
                val line = assertKitOnDiskAtCommit(at)
                assertEquals(line, CliDiskRig.kitLine(target.readText()), "the kit written first is the kit in the file")
            }
        }
    }

    /** `enrol`: the account's first kit is on disk before `POST /auth/register` makes the account. */
    @Test fun enrolKitIsOnDiskBeforeTheServerMakesTheAccount() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "enrol-order@example.com"
                val home = w.home(me)
                val out = File(w.tmp, "enrol-order").apply { mkdirs() }
                val target = File(out, "kit.txt")
                val at = AtCommit(WireRoute.REGISTER, out, home)
                p.answer = mapOf(at.answer())
                w.run(home, "enrol", Steps.enrolLink(s, me), "--email", me, "--kit-out", target.path, "--trust-card", w.card0, dial = p.address).exits(0)
                val line = assertKitOnDiskAtCommit(at)
                assertEquals(line, CliDiskRig.kitLine(target.readText()), "the kit written first is the kit in the file")
            }
        }
    }

    /**
     * `account kit` with a `--kit-out` that cannot be written (its folder is a file): the command stops before
     * `PUT /recovery/self-setup`, says nothing is saved, and the old kit still opens the account.
     */
    @Test fun anAccountKitThatCannotBeWrittenSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "kit-unwritable@example.com"
                val home = w.account(me)
                val notAFolder = File(w.tmp, "not-a-folder").apply { writeText("a file, not a folder\n") }
                val run = w.run(home, "account", "kit", "--kit-out", File(notAFolder, "new-kit.txt").path, dial = p.address)
                assertNotEquals(0, run.code, "a kit that cannot be written fails the command")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_SETUP), "nothing that replaces the kit is sent when the kit cannot be written")
                assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), "the tool does not say the kit is saved: ${run.out + run.err}")
                // The old kit still works.
                w.run(File(w.tmp, "old-kit-check"), "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", File(w.tmp, "after-check.txt").path,
                    origin = null, env = pw(newPassword)).exits(0, "the old kit still opens the account")
            }
        }
    }

    /**
     * `recover kit` with a `--kit-out` that cannot be written: the command stops before `POST /recovery/self/commit`,
     * and the old kit still works. Before, the server retired the old kit and the new one was lost.
     */
    @Test fun aRecoveryKitThatCannotBeWrittenSendsNothing() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "recover-unwritable@example.com"
                w.account(me)
                val notAFolder = File(w.tmp, "not-a-folder").apply { writeText("a file, not a folder\n") }
                val run = w.run(File(w.tmp, "recover-unwritable-device"), "recover", "kit", "--kit-file", w.kit(me).path,
                    "--kit-out", File(notAFolder, "new-kit.txt").path, origin = null, env = pw(newPassword), dial = p.address)
                assertNotEquals(0, run.code, "a kit that cannot be written fails the command")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_COMMIT), "nothing that retires the old kit is sent when the new kit cannot be written")
                assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), "the tool does not say the kit is saved: ${run.out + run.err}")
                w.run(File(w.tmp, "old-kit-check"), "recover", "kit", "--kit-file", w.kit(me).path, "--kit-out", File(w.tmp, "after-check.txt").path,
                    origin = null, env = pw(newPassword)).exits(0, "the old kit still opens the account")
            }
        }
    }

    /**
     * `account kit` while another user takes the `--kit-out` name after the check and before the request (here: when the
     * device reads the account's keys). Either nothing that replaces the kit is sent and the command fails, or the new kit
     * was on disk before the request and is still there afterwards, owner-only, at a path the tool names.
     */
    @Test fun aKitOutNameTakenMeanwhileNeverLosesTheNewKit() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account("kit-race@example.com")
                val out = File(w.tmp, "kit-race").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val planted = java.util.concurrent.atomic.AtomicBoolean(false)
                val at = AtCommit(WireRoute.RECOVERY_SELF_SETUP, out, home)
                p.answer = mapOf(
                    WireRoute.ACCOUNT_KEYS to { _, forward ->
                        if (planted.compareAndSet(false, true)) {
                            // Another user's file at the name; one the tool already holds is left alone (as a sticky folder would).
                            runCatching { Files.write(target.toPath(), "someone else's file\n".toByteArray(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE) }
                        }
                        val (status, body) = forward()
                        status to String(body)
                    },
                    at.answer(),
                )
                val run = w.run(home, "account", "kit", "--kit-out", target.path, dial = p.address)
                assertTrue(planted.get(), "rig:the device read the account's keys after the check")
                if (CliDiskRig.sent(p, WireRoute.RECOVERY_SELF_SETUP) == 0) {
                    assertNotEquals(0, run.code, "a command that sent nothing did not do what it was asked")
                    assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), run.out + run.err)
                } else {
                    val line = assertKitOnDiskAtCommit(at)
                    val now = CliDiskRig.holding(CliDiskRig.snapshot(out, home), line)
                    assertTrue(now.isNotEmpty(), "the new kit, now the account's own, is still on disk")
                    for ((path, f) in now) assertEquals("rw-------", f.perms, "the kit is owner-only: $path")
                    assertTrue(now.keys.any { (run.out + run.err).contains(it) || (it == target.absolutePath && (run.out + run.err).contains(target.path)) },
                        "the tool names where the kit is: ${now.keys} in ${run.out + run.err}")
                }
            }
        }
    }

    /**
     * `account kit` whose request the server refuses: the kit was written before the request, and afterwards no file
     * holds it as a kit in force (removed, or marked as not in force). The tool does not say it is saved.
     */
    @Test fun aKitTheServerRefusedIsNotLeftAsAKitInForce() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account("kit-refused@example.com")
                val out = File(w.tmp, "kit-refused").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val at = AtCommit(WireRoute.RECOVERY_SELF_SETUP, out, home)
                // Never forwarded: the server keeps the old kit.
                p.answer = mapOf(at.answer { _ -> 400 to """{"error":"bad_request","message":"refused"}""" })
                val run = w.run(home, "account", "kit", "--kit-out", target.path, dial = p.address)
                val line = assertKitOnDiskAtCommit(at)
                assertNotEquals(0, run.code, "a refused kit fails the command")
                val inForce = CliDiskRig.holding(CliDiskRig.snapshot(out, home), line).filterValues { !CliDiskSeam.markedNotInForce(it.text) }
                assertTrue(inForce.isEmpty(), "a kit the server refused is left on disk as a kit in force: ${inForce.keys}")
                assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), "the tool does not say the kit is saved: ${run.out + run.err}")
            }
        }
    }

    /**
     * `account kit` whose request gets no answer: the server may have made the new kit the account's own, so the kit
     * written before the request is kept, not marked as not in force, and the tool names where it is.
     */
    @Test fun aKitWhoseRequestGotNoAnswerIsKept() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account("kit-no-answer@example.com")
                val out = File(w.tmp, "kit-no-answer").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val at = AtCommit(WireRoute.RECOVERY_SELF_SETUP, out, home)
                // The connection is closed with nothing answered, as the proxy's cut does.
                p.answer = mapOf(at.answer { _ -> throw java.io.IOException("no answer from the proxy") })
                val run = w.run(home, "account", "kit", "--kit-out", target.path, dial = p.address)
                val line = assertKitOnDiskAtCommit(at)
                assertNotEquals(0, run.code, "an unknown outcome is not reported as done")
                val kept = CliDiskRig.holding(CliDiskRig.snapshot(out, home), line).filterValues { !CliDiskSeam.markedNotInForce(it.text) }
                assertTrue(kept.isNotEmpty(), "a kit that may be in force is kept")
                assertTrue(kept.keys.any { (run.out + run.err).contains(it) || (it == target.absolutePath && (run.out + run.err).contains(target.path)) },
                    "the tool names where the kit is: ${kept.keys} in ${run.out + run.err}")
                assertTrue(CliDiskSeam.saysKitMayBeInForce(run.out + run.err), "the tool says plainly that this kit may be the one in force: ${run.out + run.err}")
            }
        }
    }

    // ---- sign-up: a public server, the emailed code read from the environment ----

    private fun publicServer() = TestServer(kind = "public", mode = "open", extraEnv = mapOf("ANDVARI_SIGNUP_POW_BITS" to "10"))

    /** The master password, and the newest sign-up code mailed to [email] after [seen] of them, asked only when the tool asks. */
    private fun signUpEnv(s: TestServer, email: String, seen: Int): (String) -> String? = { name ->
        when (name) {
            "ANDVARI_PASSWORD" -> Steps.PASSWORD
            "ANDVARI_SIGNUP_CODE" -> Steps.awaitCode(s, email, seen = seen)
            else -> null
        }
    }

    /** `sign-up`: the account's first kit is on disk before `POST /auth/register` makes the account. */
    @Test fun signUpKitIsOnDiskBeforeTheServerMakesTheAccount() {
        publicServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "signup-order@example.com"
                val home = w.home(me)
                val out = File(w.tmp, "signup-order").apply { mkdirs() }
                val target = File(out, "kit.txt")
                val at = AtCommit(WireRoute.REGISTER, out, home)
                p.answer = mapOf(at.answer())
                val seen = Steps.mailCount(s, me, "signup_code")
                w.run(home, "sign-up", "--email", me, "--age-confirm", "--kit-out", target.path, "--trust-card", w.card0,
                    env = signUpEnv(s, me, seen), dial = p.address).exits(0)
                val line = assertKitOnDiskAtCommit(at)
                assertEquals(line, CliDiskRig.kitLine(target.readText()), "the kit written first is the kit in the file")
            }
        }
    }

    /**
     * `sign-up` with a `--kit-out` that cannot be written: no `POST /auth/register` is sent and the command fails; the
     * address is still free, so a sign-up with a kit file that can be written then makes the account.
     */
    @Test fun aSignUpKitThatCannotBeWrittenMakesNoAccount() {
        publicServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val me = "signup-unwritable@example.com"
                val home = w.home(me)
                val notAFolder = File(w.tmp, "not-a-folder").apply { writeText("a file, not a folder\n") }
                val run = w.run(home, "sign-up", "--email", me, "--age-confirm", "--kit-out", File(notAFolder, "kit.txt").path, "--trust-card", w.card0,
                    env = signUpEnv(s, me, Steps.mailCount(s, me, "signup_code")), dial = p.address)
                assertNotEquals(0, run.code, "a kit that cannot be written fails the command")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.REGISTER), "no account is made when its kit cannot be written")
                assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), "the tool does not say the kit is saved: ${run.out + run.err}")
                val again = w.run(w.home("signup-unwritable-again@example.com"), "sign-up", "--email", me, "--age-confirm",
                    "--kit-out", File(w.tmp, "signup-after.txt").path, "--trust-card", w.card0,
                    env = signUpEnv(s, me, Steps.mailCount(s, me, "signup_code")))
                again.exits(0, "the address is still free")
            }
        }
    }

    // ---- recover assist: the operator's answer, then the device's commit ----

    /** A device whose request for help the operator has answered: the last run (account ID, password, kit) is the commit. */
    private class Answered(val w: CliWorld, val device: File, val accountId: String)

    private fun answered(s: TestServer, name: String): Answered {
        val w = CliWorld(s)
        val instanceId = s.setup["instanceId"]!!.toString().trim('"')
        val email = "$name@example.com"
        val home = w.account(email)
        val accountId = Regex("account ([0-9a-f]{32})").find(w.kit(email).readLines().first())!!.groupValues[1]
        w.onceTheOfferComes(home, "recovery", "operator", "--i-understand").ok()
        val device = File(w.tmp, "$name new device")
        val seen = Steps.mailCount(s, email, "recovery_request_code")
        val asked = w.run(device, "recover", "assist", "--email", email, "--trust-card", w.card0, env = pw(newPassword),
            stdin = { Steps.awaitCode(s, email, "recovery_request_code", seen) }).exits(0)
        val requestCode = Regex("request code: ([A-Za-z0-9 -]+?)\\s{3}").find(asked.out)!!.groupValues[1].trim()
        s.advance(7 * 86_400_000L + 60_000)
        val listed = w.run(w.op, "operator", "recovery-requests").ok()
        val m = Regex("^(\\S+)\\s+for ${Regex.escape(email)}\\s+request key (\\S+)\\s+user (\\S+)", RegexOption.MULTILINE).find(listed)!!
        val (requestId, rPub, userId) = m.destructured
        val escrow = File(w.tmp, "$name-escrow.json")
        w.run(w.op, "operator", "escrow", email, "--out", escrow.path).ok()
        val answer = s.recoveryCli(
            listOf("assist", "--instance", instanceId, "--request", requestId, "--request-key", rPub, "--request-code", requestCode,
                "--email", email, "--user", userId, "--identity-fp", accountId, "--identity-file", escrow.path),
            Bytes.toB64(operatorSeed) + "\n" + "RECOVER ${userId.take(8)}\n",
        )
        val sealed = File(w.tmp, "$name-answer.txt").apply { writeText(answer) }
        w.run(w.op, "operator", "fulfil", requestId, "--sealed-file", sealed.path).ok()
        return Answered(w, device, accountId)
    }

    private val crypto = createCryptoProvider()
    private val operatorSeed = crypto.randomBytes(32)
    private fun assistServer() = TestServer(extraSetup = listOf("--recovery-pubkey", Bytes.toB64(crypto.boxKeypairFromSeed(operatorSeed).publicKey)))

    /** `recover assist`: the new kit is on disk before `POST /recovery/requests/{id}/commit` sets the new password. */
    @Test fun assistedRecoveryKitIsOnDiskBeforeTheServerTakesIt() {
        assistServer().use { s ->
            LyingProxy(s).use { p ->
                val a = answered(s, "assist-order")
                val out = File(a.w.tmp, "assist-order").apply { mkdirs() }
                val target = File(out, "new-kit.txt")
                val at = AtCommit(WireRoute.RECOVERY_REQUEST_COMMIT, out, a.device)
                p.answer = mapOf(at.answer())
                a.w.run(a.device, "recover", "assist", "--account-id", a.accountId, "--kit-out", target.path, env = pw(newPassword), dial = p.address).exits(0)
                val line = assertKitOnDiskAtCommit(at)
                assertEquals(line, CliDiskRig.kitLine(target.readText()), "the kit written first is the kit in the file")
            }
        }
    }

    /**
     * `recover assist` with a `--kit-out` that cannot be written: no commit is sent and the command fails; the request is
     * still there, so a run with a kit file that can be written then recovers the account.
     */
    @Test fun anAssistedRecoveryKitThatCannotBeWrittenSendsNothing() {
        assistServer().use { s ->
            LyingProxy(s).use { p ->
                val a = answered(s, "assist-unwritable")
                val notAFolder = File(a.w.tmp, "not-a-folder").apply { writeText("a file, not a folder\n") }
                val run = a.w.run(a.device, "recover", "assist", "--account-id", a.accountId, "--kit-out", File(notAFolder, "new-kit.txt").path,
                    env = pw(newPassword), dial = p.address)
                assertNotEquals(0, run.code, "a kit that cannot be written fails the command")
                assertEquals(0, CliDiskRig.sent(p, WireRoute.RECOVERY_REQUEST_COMMIT), "nothing that sets the new password is sent when the kit cannot be written")
                assertFalse((run.out + run.err).contains(CliDiskSeam.KIT_SAVED_CLAIM), "the tool does not say the kit is saved: ${run.out + run.err}")
                val done = a.w.run(a.device, "recover", "assist", "--account-id", a.accountId, "--kit-out", File(a.w.tmp, "assist-after.txt").path,
                    env = pw(newPassword)).exits(0, "the request is still there and recovers the account")
                assertTrue(done.out.contains("recovered:"), done.out)
            }
        }
    }
}
