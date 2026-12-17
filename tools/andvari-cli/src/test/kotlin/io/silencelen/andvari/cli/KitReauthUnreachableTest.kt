package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Redirect
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.account.ReauthKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * `account kit` when the re-authentication comes to [ReauthKey.Unreachable]: the password step stopped before the new
 * kit was handed over to be kept, so nothing of the kit's request (its challenge included) left this device. The tool
 * says nothing was sent and the old kit still works, never that the old kit may no longer work, with or without
 * `--kit-out`; no kit is shown and no kit file is written.
 */
class KitReauthUnreachableTest {
    private val me = "me@example.com"
    private val next = Steps.PASSWORD.reversed()

    private class Ran(val code: Int, val out: String, val err: String, val console: List<String>) {
        val all: String get() = "--- standard output:\n$out--- standard error:\n$err--- console:\n" + console.joinToString("\n")
    }

    /**
     * `account kit` on [home] through [dial], its re-authentication answered [ReauthKey.Unreachable] (the key the local
     * proof made is wiped first); on the console road where [kitOut] is null, else with `--kit-out`.
     */
    private fun CliWorld.kit(home: File, dial: String, kitOut: File? = null): Ran {
        val shown = java.util.Collections.synchronizedList(ArrayList<String>())
        val args = listOf("--home", home.path, "--origin", s.origin, "account", "kit") + (kitOut?.let { listOf("--kit-out", it.path) } ?: emptyList())
        val http = { Redirect.client(s.origin, dial) }
        val env = CliRun.withKeyPlace { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD else null }
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val console: ((String) -> Unit)? = if (kitOut == null) { line -> shown += line } else null
        val unreachable: (ReauthKey) -> ReauthKey = { k ->
            (k as? ReauthKey.Key)?.wipe()
            ReauthKey.Unreachable
        }
        val code = synchronized(KitReauthUnreachableTest::class) {
            val old = System.err
            System.setErr(PrintStream(err, true))
            try {
                Cli.runWith(args, PrintStream(out, true), env, { null }, s::now, http, null, console, unreachable)
            } finally {
                System.setErr(old)
            }
        }
        return Ran(code, out.toString(), err.toString(), shown.toList())
    }

    /** The kit in [file] is the account's kit in force: a recovery with it goes through. */
    private fun CliWorld.recoversWith(file: File, tag: String) {
        s.advance(61_000)
        run(File(tmp, "recover-$tag"), "recover", "kit", "--kit-file", file.path, "--kit-out", File(tmp, "after-$tag.txt").path,
            origin = null, env = { if (it == "ANDVARI_PASSWORD") next else null }).ok()
    }

    private fun Ran.saysNothingSent() {
        assertTrue(err.lines().any { it.endsWith(": $NOT_SENT") }, "says nothing was sent, in its form without a file:\n$all")
        for (old in RETIRED) assertFalse((out + err).contains(old), "never says \"$old\":\n$all")
        assertEquals(1, code, "the exit code of a request of which nothing was sent:\n$all")
    }

    @Test fun anUnreachableReauthOnTheConsoleRoadSaysNothingWasSentAndTheOldKitStillWorks() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                p.seen.clear()
                val r = w.kit(home, p.address)
                assertFalse(p.seen.any { it.contains("/recovery/self-setup") || it.contains("/account/challenge") }, "rig check: nothing of the kit request left:\n${p.seen}")
                r.saysNothingSent()
                assertTrue(r.console.none { Regex("^\\s*[0-9]+\\. \\S").containsMatchIn(it) }, "no kit is shown:\n${r.all}")
                w.recoversWith(w.kit(me), "old")
            }
        }
    }

    @Test fun anUnreachableReauthWithAKitFileSaysNothingWasSentAndWritesNoFile() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = CliWorld(s)
                val home = w.account(me)
                val kit = File(w.tmp, "new-kit.txt")
                p.seen.clear()
                val r = w.kit(home, p.address, kitOut = kit)
                assertFalse(p.seen.any { it.contains("/recovery/self-setup") || it.contains("/account/challenge") }, "rig check: nothing of the kit request left:\n${p.seen}")
                r.saysNothingSent()
                assertFalse(kit.exists(), "no kit file is written for a request that never left:\n${r.all}")
                w.recoversWith(w.kit(me), "old")
            }
        }
    }

    private companion object {
        const val NOT_SENT = "nothing was sent, so your old recovery kit still works."
        val RETIRED = listOf("may no longer work", "replaced your kit", "may be the kit in force", "can't confirm whether the kit")
    }
}
