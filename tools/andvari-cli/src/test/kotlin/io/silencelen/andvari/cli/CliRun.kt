package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Redirect
import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import kotlin.test.assertEquals

/**
 * One run of the tool: its exit code, standard output and standard error. [record], when the run had a test server,
 * gives that server's record of the run's requests (each path with its status, or how it got no answer); a failure
 * message shows it after the tool's output, and only a failure reads it.
 */
class CliRun(val code: Int, val out: String, val err: String, private val record: (() -> String)? = null) {
    /** Standard output of a run that must succeed. */
    fun ok(): String { assertEquals(0, code, if (code == 0) null else out + err + recordText()); return out }

    /**
     * This run, once it is known to have ended with [expected]; otherwise a failure that carries [why] (when given), the
     * run's standard output and its standard error, so a run that ended another way says what the tool answered.
     */
    fun exits(expected: Int, why: String? = null): CliRun {
        assertEquals(
            expected, code,
            if (code == expected) null else (why?.let { "$it\n" } ?: "") + "--- standard output:\n$out--- standard error:\n$err" + recordText(),
        )
        return this
    }

    private fun recordText(): String = record?.let { "\n" + it() } ?: ""

    companion object {
        private val errLock = Any()

        /**
         * The folder of the key that seals the secure store for every run of the tests in this JVM that names none of its
         * own ([MachineKey.ENV]), never the key folder of the user who runs the tests: the one the test task names in the
         * environment (so a tool this JVM starts as a process of its own, which inherits it, is the same machine), else a
         * temporary folder. One per JVM, so every such run is on the same machine.
         */
        val KEY_PLACE: File by lazy {
            System.getenv(MachineKey.ENV)?.takeIf { it.isNotBlank() }?.let(::File)
                ?: File(java.nio.file.Files.createTempDirectory("andvari-cli-keys").toFile(), "machine")
        }

        /** [env], with [KEY_PLACE] as the key folder when [env] names none. */
        fun withKeyPlace(env: (String) -> String?): (String) -> String? = { k -> env(k) ?: if (k == MachineKey.ENV) KEY_PLACE.path else null }

        /** The home [dir] as a test reads it directly, on the same machine as the runs ([KEY_PLACE]). */
        fun home(dir: File): CliHome = CliHome(dir, withKeyPlace { null })

        /**
         * Runs the tool on the device [home] against [s] (its test clock); [origin] is passed as `--origin` unless null. The
         * master password comes from the environment, [stdin] answers line by line, and standard error is captured
         * unless [captureErr] is false (one run at a time captures it, so runs that wait on each other pass false; [out]
         * may be shared with a thread that watches it). With [dial], every request for [origin] is sent to that listener
         * instead ([Redirect]). [clock] is the clock the tool goes by: the server's test clock unless a test reads it otherwise.
         */
        fun run(
            s: TestServer, home: File, vararg args: String, origin: String? = s.origin, stdin: () -> String? = { null },
            env: (String) -> String? = { if (it == "ANDVARI_PASSWORD") Steps.PASSWORD else null }, out: ByteArrayOutputStream = ByteArrayOutputStream(),
            captureErr: Boolean = true, dial: String? = null, crypto: CountingCrypto? = null, clock: () -> Long = s::now,
        ): CliRun {
            val global = listOf("--home", home.path) + (origin?.let { listOf("--origin", it) } ?: emptyList())
            val http = dial?.let { d -> { Redirect.client(origin ?: s.origin, d) } }
            val view = crypto?.let { c -> { p: io.silencelen.andvari.core.crypto.CryptoProvider -> c.over(p) } }
            val err = ByteArrayOutputStream()
            val mark = s.record.mark()
            val record = { s.record.text(since = mark) }
            if (!captureErr) return CliRun(Cli.runWith(global + args, PrintStream(out, true), withKeyPlace(env), stdin, clock, http, view), out.toString(), "", record)
            val code = synchronized(errLock) {
                val old = System.err
                System.setErr(PrintStream(err, true))
                try { Cli.runWith(global + args, PrintStream(out, true), withKeyPlace(env), stdin, clock, http, view) } finally { System.setErr(old) }
            }
            return CliRun(code, out.toString(), err.toString(), record)
        }

        /**
         * [run], asked again while the tool says the server offers no operator recovery. A read that got no answer reads the
         * same as an offer the server does not make, and under load that happened right after a sign-up although the server
         * offers recovery; a step that only needs the choice to be ON waits for the offer with at most 20 runs, and says on
         * standard error each time it ran again. The last run is returned whatever its code, so the caller judges it as before.
         */
        fun onceTheOfferComes(s: TestServer, home: File, vararg args: String): CliRun {
            var run = run(s, home, *args)
            var tries = 1
            while (run.code == 1 && run.err.contains(NO_OFFER) && tries < OFFER_RUNS) {
                System.err.println("OFFER-ASKED-AGAIN tool try $tries\n${run.recordText()}")
                Thread.sleep(OFFER_WAIT_MS)
                run = run(s, home, *args)
                tries++
            }
            return run
        }

        private const val NO_OFFER = "this server offers no operator recovery"
        private const val OFFER_RUNS = 20
        private const val OFFER_WAIT_MS = 250L

        /** [run] with [text]'s non-empty lines as standard input. */
        fun lines(text: String): () -> String? {
            val it = text.lines().filter { l -> l.isNotEmpty() }.iterator()
            return { if (it.hasNext()) it.next() else null }
        }
    }
}
