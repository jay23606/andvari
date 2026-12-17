package io.silencelen.andvari.cli

import io.ktor.client.plugins.api.createClientPlugin
import io.silencelen.andvari.cli.e2e.Redirect
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `account kit` once the request for a new kit has left, against the real server behind a proxy that changes its answer.
 * On the console road (no `--kit-out`): a lost answer shows the new kit on the terminal and says this device cannot tell
 * which kit works; a success whose piece id does not read shows it too and says the server took it. With `--kit-out` the
 * second says the same. A request of which nothing left this device says so, and that the old kit still works, with the
 * kit file written before the send named where there is one.
 */
class KitConsoleRoadTest {
    private val me = "me@example.com"
    private val next = Steps.PASSWORD.reversed()

    private class Ran(val code: Int, val out: String, val err: String, val console: List<String>) {
        val all: String get() = "--- standard output:\n$out--- standard error:\n$err--- console:\n" + console.joinToString("\n")
    }

    /** A request for a new kit that fails before anything of it is written: to the tool, no connection was made. */
    private val refuseTheKitRequest = createClientPlugin("refuse-the-kit-request") {
        onRequest { req, _ ->
            if (req.url.buildString().contains("/recovery/self-setup")) throw java.net.ConnectException("refused: nothing was sent")
        }
    }

    /**
     * `account kit` on [home] through [dial], on the console road where [kitOut] is null (a console of the test's own that
     * collects what the tool writes on the terminal), else with `--kit-out`; [refuse] makes the kit request fail before
     * anything of it leaves.
     */
    private fun CliWorld.kit(home: File, dial: String, kitOut: File? = null, refuse: Boolean = false): Ran {
        val shown = java.util.Collections.synchronizedList(ArrayList<String>())
        val args = listOf("--home", home.path, "--origin", s.origin, "account", "kit") + (kitOut?.let { listOf("--kit-out", it.path) } ?: emptyList())
        val http = { Redirect.client(s.origin, dial) { if (refuse) install(refuseTheKitRequest) } }
        val env = CliRun.withKeyPlace { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD else null }
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val console: ((String) -> Unit)? = if (kitOut == null) { line -> shown += line } else null
        val code = synchronized(KitConsoleRoadTest::class) {
            val old = System.err
            System.setErr(PrintStream(err, true))
            try {
                Cli.runWith(args, PrintStream(out, true), env, { null }, s::now, http, null, console)
            } finally {
                System.setErr(old)
            }
        }
        return Ran(code, out.toString(), err.toString(), shown.toList())
    }

    /** The kit's groups as the terminal shows them (`  1. word`), in order. */
    private fun groupsOn(console: List<String>): List<String> =
        console.mapNotNull { Regex("^\\s*[0-9]+\\. (\\S.*)$").find(it)?.groupValues?.get(1)?.trim() }

    /** The kit typed as [groups] is the account's kit in force: a recovery with it goes through. */
    private fun CliWorld.recoversWithGroups(groups: List<String>, tag: String) {
        s.advance(61_000)
        val typed = File(tmp, "typed-$tag.txt").also { f -> f.writeText(groups.withIndex().joinToString("\n") { (i, g) -> "${i + 1}. $g" }) }
        run(File(tmp, "recover-$tag"), "recover", "kit", "--kit-file", typed.path, "--email", me, "--trust-card", card0,
            "--kit-out", File(tmp, "after-$tag.txt").path, env = { if (it == "ANDVARI_PASSWORD") next else null }).ok()
    }

    /** The kit in [file] is the account's kit in force: a recovery with it goes through. */
    private fun CliWorld.recoversWith(file: File, tag: String) {
        s.advance(61_000)
        run(File(tmp, "recover-$tag"), "recover", "kit", "--kit-file", file.path, "--kit-out", File(tmp, "after-$tag.txt").path,
            origin = null, env = { if (it == "ANDVARI_PASSWORD") next else null }).ok()
    }

    @Test fun aLostAnswerOnTheConsoleRoadShowsTheNewKitAndSaysWhichKitWorksCannotBeTold() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                // The server takes the kit; its answer is replaced by a body that does not read.
                p.answer = mapOf(WireRoute.RECOVERY_SELF_SETUP to { _, forward ->
                    val (status, _) = forward()
                    assertEquals(200, status, "the server took the kit (rig check)")
                    200 to "{"
                })
                val r = w.kit(home, p.address)
                p.answer = emptyMap()
                val groups = groupsOn(r.console)
                assertTrue(groups.isNotEmpty(), "the new kit is shown on the terminal:\n${r.all}")
                assertTrue(r.err.contains(LOST), "says this device cannot tell which kit works:\n${r.all}")
                assertEquals(1, r.code, r.all)
                w.recoversWithGroups(groups, "new")
            }
        }
    }

    @Test fun aSuccessWhoseIdDoesNotReadOnTheConsoleRoadShowsTheNewKitAndSaysTheServerTookIt() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                p.lie = mapOf(WireRoute.RECOVERY_SELF_SETUP to { j -> JsonObject(j.jsonObject.mapValues { JsonPrimitive("no") }) })
                val r = w.kit(home, p.address)
                p.lie = emptyMap()
                val groups = groupsOn(r.console)
                assertTrue(groups.isNotEmpty(), "the new kit is shown on the terminal:\n${r.all}")
                assertTrue(r.out.contains(TAKEN), "says the server took it:\n${r.all}")
                assertEquals(0, r.code, r.all)
                w.recoversWithGroups(groups, "new")
            }
        }
    }

    @Test fun aSuccessWhoseIdDoesNotReadWithAKitFileSaysTheServerTookIt() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                p.lie = mapOf(WireRoute.RECOVERY_SELF_SETUP to { j -> JsonObject(j.jsonObject.mapValues { JsonPrimitive("no") }) })
                val r = w.kit(home, p.address, kitOut = kit)
                p.lie = emptyMap()
                assertTrue(kit.exists(), r.all)
                assertTrue(r.out.contains(TAKEN), "says the server took it:\n${r.all}")
                assertFalse(kit.readText().startsWith(KIT_NOT_IN_FORCE_MARK), "the kit in force is never marked as not confirmed")
                assertEquals(0, r.code, r.all)
                w.recoversWith(kit, "new")
            }
        }
    }

    @Test fun nothingSentWithAKitFileSaysTheOldKitStillWorksAndTheFileWontWork() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                val r = w.kit(home, p.address, kitOut = kit, refuse = true)
                assertFalse(p.seen.any { it.contains("/recovery/self-setup") }, "rig check: the kit request never left")
                assertTrue(kit.exists(), "rig check: the kit was written before the send:\n${r.all}")
                val said = "nothing was sent, so your old recovery kit still works. The kit in ${kit.path} never reached the server and won't work: delete it."
                assertTrue(r.err.contains(said), "says nothing was sent and names the file:\n${r.all}")
                assertTrue(r.code != 0, r.all)
                w.recoversWith(w.kit(me), "old")
            }
        }
    }

    @Test fun nothingSentOnTheConsoleRoadSaysTheOldKitStillWorksAndShowsNoKit() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val r = w.kit(home, p.address, refuse = true)
                assertFalse(p.seen.any { it.contains("/recovery/self-setup") }, "rig check: the kit request never left")
                assertTrue(r.err.lines().any { it.endsWith(": $NOT_SENT") }, "says nothing was sent, in its form without a file:\n${r.all}")
                assertTrue(groupsOn(r.console).isEmpty(), "a kit that never reached the server is not shown:\n${r.all}")
                assertTrue(r.code != 0, r.all)
                w.recoversWith(w.kit(me), "old")
            }
        }
    }

    private companion object {
        const val LOST = "andvari didn't get a clear answer from the server, so it can't tell whether this new kit is the one that works. Save it now, and keep your old kit too."
        const val TAKEN = "the server took the new kit: it's now this account's only recovery kit, and the old one no longer works. Save the new kit now."
        const val NOT_SENT = "nothing was sent, so your old recovery kit still works."
    }
}
