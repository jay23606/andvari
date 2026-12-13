package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Steps
import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.core.model.wire.WireRoute
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File
import java.nio.file.Files
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The tool's secure store is sealed, not a plain file that only its mode protects.
 *
 * Before, `secure-state.json` held the session's access and refresh tokens and, while an assisted recovery waited, the
 * request's secret key and poll secret, all as plain JSON under mode 0600. Any copy of the home (a backup, a synced
 * dotfile folder, a copied disk) carried them. With the poll secret and the secret key, whoever held such a copy could
 * collect the operator's answer and open the account.
 *
 * Now no file of the home holds any of those values readable, in any encoding; the store opens on the machine whose key
 * sealed it ([CliDiskSeam.openSecureStore], [CliDiskSeam.keyEnv]); the store's own files, without the rest, do not open
 * (the key is never kept in the file it seals); a waiting request survives the end of the tool's process and a restart
 * of the machine (it is never kept in memory only, so a reboot does not lose a recovery); and a store written before the
 * fix is not left readable after the first run. Where the key sits in an OS key store, a copy of the home on another
 * machine cannot collect a waiting request. On a host without one, a home copied together with its key file opens: a
 * stated limit, not tested.
 *
 * Every run passes [CliDiskSeam.keyEnv] for its machine, and goes through a [LyingProxy] that only records: the tokens
 * every sign-in, registration, recovery and refresh answer carried, and every poll the tool sent.
 */
class SealedSecureStoreTest {
    private val crypto = createCryptoProvider()
    private val seed = crypto.randomBytes(32)
    private val serverRecoveryKey = crypto.boxKeypairFromSeed(seed).publicKey
    private val newPassword = Steps.PASSWORD + " again"

    /** One server with a recording proxy in front, an operator, and the key place of "this machine". */
    private inner class World(val s: TestServer, val p: LyingProxy) {
        val tmp: File = Files.createTempDirectory("andvari-cli-sealed").toFile()
        /** Where this machine keeps the key that seals its stores: outside every home. */
        val machine: File = File(tmp, "this machine key place").apply { mkdirs() }
        /** Every access and refresh token an answer carried, in the order they came. */
        val tokens: MutableList<String> = Collections.synchronizedList(ArrayList())
        /** The body of every poll of an assisted-recovery request, and of every request made. */
        val polls: MutableList<String> = Collections.synchronizedList(ArrayList())
        val created: MutableList<String> = Collections.synchronizedList(ArrayList())
        val card0: String

        init {
            val keep: (ByteArray, () -> Pair<Int, ByteArray>) -> Pair<Int, String> = { _, forward ->
                val (status, body) = forward()
                grabTokens(body)
                status to String(body)
            }
            p.answer = mapOf(
                WireRoute.LOGIN to keep, WireRoute.REGISTER to keep, WireRoute.REFRESH to keep,
                WireRoute.RECOVERY_SELF_COMMIT to keep, WireRoute.RECOVERY_REQUEST_COMMIT to keep,
                WireRoute.RECOVERY_REQUEST_POLL to { sent, forward ->
                    polls += String(sent)
                    val (status, body) = forward()
                    status to String(body)
                },
                WireRoute.RECOVERY_REQUEST_CREATE to { sent, forward ->
                    created += String(sent)
                    val (status, body) = forward()
                    status to String(body)
                },
            )
            val op = File(tmp, "operator")
            run(op, "operator", "enrol", s.setupLink, "--email", "op@example.com", "--age-confirm", "--kit-out", File(tmp, "op-kit.txt").path).ok()
            card0 = Regex("card0Hash:\\s+([0-9a-f]{64})").find(run(op, "card", "show").ok())!!.groupValues[1]
        }

        private fun grabTokens(body: ByteArray) {
            val o = runCatching { Json.parseToJsonElement(String(body)) as? JsonObject }.getOrNull() ?: return
            for (k in listOf("accessToken", "refreshToken")) {
                (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }?.let { tokens += it }
            }
        }

        /** The environment of a run on the machine whose key place is [at], with [password] as the master password. */
        fun envOf(password: String? = Steps.PASSWORD, at: File = machine): (String) -> String? {
            val keys = CliDiskSeam.keyEnv(at)
            return { k -> if (k == "ANDVARI_PASSWORD") password else keys[k] }
        }

        fun run(home: File, vararg args: String, env: (String) -> String? = envOf(), stdin: () -> String? = { null }): CliRun =
            CliRun.run(s, home, *args, env = env, stdin = stdin, dial = p.address)

        /** An account of its own on [home]: enrolled, then signed in with the password. */
        fun account(email: String, home: File) {
            run(home, "enrol", Steps.enrolLink(s, email), "--email", email, "--kit-out", File(tmp, "${home.name}-kit.txt").path, "--trust-card", card0).ok()
            run(home, "sign-in", "--trust-card", card0).ok()
        }

        /** Operator recovery turned on for the account of [home], asked again while the server says it offers none yet. */
        fun operatorRecoveryOn(home: File) {
            var r = run(home, "recovery", "operator", "--i-understand")
            var tries = 1
            while (r.code == 1 && r.err.contains("this server offers no operator recovery") && tries < 20) {
                Thread.sleep(250)
                r = run(home, "recovery", "operator", "--i-understand")
                tries++
            }
            r.ok()
        }

        /** No file under [root] holds [value] readable; [what] names the value in the failure. */
        fun assertNotReadable(root: File, value: String, what: String) {
            val at = CliDiskRig.filesHolding(root, value)
            assertTrue(at.isEmpty(), "$what is kept readable on disk in $at")
        }
    }

    /** A device that asked the operator for help, with its request kept and polled once since. */
    private class Asked(val device: File, val email: String, val record: JsonObject, val rSec: String, val pollSecret: String)

    private fun asked(w: World): Asked {
        val email = "asking@example.com"
        val home = File(w.tmp, "asking")
        w.account(email, home)
        w.operatorRecoveryOn(home)
        val device = File(w.tmp, "new device")
        val seen = Steps.mailCount(w.s, email, "recovery_request_code")
        w.run(device, "recover", "assist", "--email", email, "--trust-card", w.card0, env = w.envOf(newPassword),
            stdin = { Steps.awaitCode(w.s, email, "recovery_request_code", seen) }).exits(0)
        // The next run polls the request with what the device kept.
        assertTrue(w.run(device, "recover", "assist", env = w.envOf(newPassword)).ok().contains("request kept"), "the request is kept")

        val opened = CliDiskSeam.openSecureStore(device, w.envOf(newPassword))
        val text = assertNotNull(opened["ovh.assist|${w.s.origin}"], "the store opens to the kept request: ${opened.keys}")
        val record = Json.parseToJsonElement(text) as JsonObject
        fun field(k: String) = assertNotNull((record[k] as? JsonPrimitive)?.content, "the kept request has $k")
        val rSec = field("rSec")
        val pollSecret = field("pollSecret")
        // The record opened is the one the device used: its public key is the one it sent, and its poll secret is the one it polled with.
        val sentKey = Json.parseToJsonElement(assertNotNull(w.created.lastOrNull(), "a request was made")) as JsonObject
        assertContentEquals(CliDiskRig.decodeB64((sentKey["rPub"] as JsonPrimitive).content), CliDiskRig.decodeB64(field("rPub")), "the request's public key")
        val polled = Json.parseToJsonElement(assertNotNull(w.polls.lastOrNull(), "the device polled its request")) as JsonObject
        assertEquals((polled["pollSecret"] as JsonPrimitive).content, pollSecret, "the poll secret the device polled with")
        return Asked(device, email, record, rSec, pollSecret)
    }

    /**
     * The tool in a process of its own (the shipped classes, as LoggingTest and HomeLockTest start it) on [home] at
     * [origin], with [keys] as its only extra environment and no master password. It dials [origin] itself.
     */
    private fun inAnotherProcess(home: File, origin: String, keys: Map<String, String>, vararg args: String): CliRun {
        val javaBin = File(System.getProperty("java.home"), "bin/java").path
        val classpath = assertNotNull(System.getProperty("andvari.cli.runtimeClasspath"), "rig: the build passes the shipped classpath")
        val out = File(home.parentFile, "${home.name}.process-out")
        val err = File(home.parentFile, "${home.name}.process-err")
        val pb = ProcessBuilder(listOf(javaBin, "-cp", classpath, "io.silencelen.andvari.cli.MainKt", "--home", home.path, "--origin", origin) + args)
            .redirectOutput(out).redirectError(err)
        pb.environment().remove("ANDVARI_PASSWORD")
        pb.environment().putAll(keys)
        val proc = pb.start()
        proc.outputStream.close()
        assertTrue(proc.waitFor(120, java.util.concurrent.TimeUnit.SECONDS), "rig: the other process ended")
        return CliRun(proc.exitValue(), out.readText(), err.readText())
    }

    // ---- controls: green today ----

    /** The store opens, on the machine that sealed it, to the session the server last handed out; the next command uses it. */
    @Test fun control_theStoreOpensToTheSessionSeenOnTheWire() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val me = "round-trip@example.com"
                val home = File(w.tmp, "round-trip")
                w.account(me, home)
                val opened = CliDiskSeam.openSecureStore(home, w.envOf())
                val record = assertNotNull(opened["cli.session|${s.origin}|$me"], "the store opens to the session: ${opened.keys}")
                val refresh = assertNotNull(w.tokens.lastOrNull(), "the rig saw the session's tokens")
                assertTrue(record.contains(refresh), "the kept session is the one the server last handed out")
                val from = p.seen.size
                w.run(home, "item", "list", "personal").ok()
                assertEquals(0, CliDiskRig.sent(p, WireRoute.LOGIN, from), "the next command used the kept session, not a new sign-in")
            }
        }
    }

    /**
     * A waiting request is never kept in memory only: after the process that made it has ended, and after a restart of
     * the machine ([CliDiskSeam.machineRestarted]), a new andvari-cli process (its own JVM, the shipped classes) on the
     * same home and the same key place still finds it and polls it. A request lost at a reboot is a lost recovery.
     */
    @Test fun control_aWaitingRequestSurvivesTheProcessAndARestart() {
        TestServer(extraSetup = listOf("--recovery-pubkey", Bytes.toB64(serverRecoveryKey))).use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val a = asked(w)
                CliDiskSeam.machineRestarted(w.machine)
                val run = inAnotherProcess(a.device, s.origin, CliDiskSeam.keyEnv(w.machine), "recover", "assist")
                assertEquals(0, run.code, "a new process finds the waiting request: ${run.out}${run.err}")
                assertTrue(run.out.contains("request kept"), run.out + run.err)
            }
        }
    }

    // ---- what the fix must do: red today ----

    /**
     * The key that seals the store is never kept in the file it seals: the store's own files
     * ([CliDiskSeam.secureStoreFiles]), copied without the rest of the home and opened on a machine with no key, give
     * none of the session's tokens.
     */
    @Test fun theStoresOwnFilesAloneDoNotOpen() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val home = File(w.tmp, "store-alone")
                w.account("store-alone@example.com", home)
                assertTrue(w.tokens.isNotEmpty(), "the rig saw the session's tokens")
                val lone = File(w.tmp, "store files only").apply { mkdirs() }
                CliDiskRig.setPerms(lone, "rwx------")
                for (f in CliDiskSeam.secureStoreFiles(home)) if (f.exists()) f.copyTo(File(lone, f.name))
                val noKey = File(w.tmp, "no key here").apply { mkdirs() }
                val opened = runCatching { CliDiskSeam.openSecureStore(lone, w.envOf(at = noKey)) }.getOrNull().orEmpty()
                val leaked = w.tokens.toList().filter { t -> opened.values.any { it.contains(t) } }
                assertTrue(leaked.isEmpty(), "the store's own files opened without the key (${leaked.size} tokens)")
            }
        }
    }

    /** A signed-in home holds no access or refresh token readable, in any file and any encoding. */
    @Test fun aSignedInHomeHoldsNoTokenReadable() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val home = File(w.tmp, "tokens")
                w.account("tokens@example.com", home)
                w.run(home, "item", "list", "personal").ok()
                assertTrue(w.tokens.isNotEmpty(), "the rig saw the session's tokens")
                for (t in w.tokens.toList()) w.assertNotReadable(home, t, "a session token")
            }
        }
    }

    /** While an assisted recovery waits, no file of the device holds the request's secret key or its poll secret readable. */
    @Test fun aWaitingRecoveryRequestKeepsNeitherSecretReadable() {
        TestServer(extraSetup = listOf("--recovery-pubkey", Bytes.toB64(serverRecoveryKey))).use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val a = asked(w)
                w.assertNotReadable(a.device, a.rSec, "the request's secret key")
                w.assertNotReadable(a.device, a.pollSecret, "the request's poll secret")
            }
        }
    }

    /**
     * Where the key is kept in an OS key store ([CliDiskSeam.keyringAvailable]): a copy of the device's home, taken while
     * the request waits and used on a machine that holds no key, cannot poll the request; the device itself still can.
     * Without a key store this test has nothing to check and ends at once: a home copied together with its key file
     * opens, which is a stated limit on such hosts.
     */
    @Test fun aCopyOfTheHomeAloneCannotCollectTheRequestWhereAKeyringKeepsTheKey() {
        val probe = Files.createTempDirectory("andvari-cli-keyring-probe").toFile()
        if (!CliDiskSeam.keyringAvailable(CliDiskSeam.keyEnv(probe))) {
            System.err.println("aCopyOfTheHomeAloneCannotCollectTheRequestWhereAKeyringKeepsTheKey: no OS key store; a copied home and key file open (stated limit)")
            return
        }
        TestServer(extraSetup = listOf("--recovery-pubkey", Bytes.toB64(serverRecoveryKey))).use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val a = asked(w)
                val copy = File(w.tmp, "copied home")
                a.device.copyRecursively(copy)
                // The copy is a home of the person's own, owner-only: only the missing key may stop it.
                copy.walkTopDown().filter { it.isDirectory }.forEach { CliDiskRig.setPerms(it, "rwx------") }
                val elsewhere = File(w.tmp, "another machine key place").apply { mkdirs() }

                val from = w.polls.size
                w.run(copy, "recover", "assist", env = w.envOf(newPassword, at = elsewhere))
                val leaked = w.polls.drop(from).filter { it.contains(a.pollSecret) }
                assertTrue(leaked.isEmpty(), "a copy of the home polled the request with its poll secret (${leaked.size} polls)")

                // The device itself, on its own machine, still reaches its request.
                assertTrue(w.run(a.device, "recover", "assist", env = w.envOf(newPassword)).ok().contains("request kept"))
            }
        }
    }

    /**
     * A store written before the fix (the plain `secure-state.json`) is read on the first run and is not left readable
     * after it: the run either goes on with the session (no new sign-in) and keeps it sealed, or stops and says which
     * file to remove. Either way no token stays readable in the home.
     */
    @Test fun aStoreFromBeforeTheFixIsNotLeftReadableAfterTheFirstRun() {
        TestServer().use { s ->
            LyingProxy(s).use { p ->
                val w = World(s, p)
                val home = File(w.tmp, "older")
                w.account("older@example.com", home)
                val records = CliDiskSeam.openSecureStore(home, w.envOf())
                assertTrue(records.keys.any { it.startsWith("cli.session|") }, "the store opens to the session: ${records.keys}")

                // The store as the tool kept it before the fix: plain JSON, owner-only.
                CliDiskSeam.secureStoreFiles(home).forEach { Files.deleteIfExists(it.toPath()) }
                val plain = JsonDeviceState(OwnerOnlyFile(File(home, "secure-state.json")))
                records.forEach { (k, v) -> plain.set(k, v) }
                assertTrue(w.tokens.any { CliDiskRig.filesHolding(home, it).isNotEmpty() }, "rig: the older store holds the token readable")

                val from = p.seen.size
                val run = w.run(home, "item", "list", "personal")
                for (t in w.tokens.toList()) w.assertNotReadable(home, t, "after the first run, a session token")
                if (run.code == 0) {
                    assertEquals(0, CliDiskRig.sent(p, WireRoute.LOGIN, from), "the older store's session was used, not a new sign-in")
                } else {
                    assertTrue(run.err.contains(home.path) || run.err.contains("secure-state.json"), "a stop says which home or file: ${run.err}")
                }
            }
        }
    }
}
