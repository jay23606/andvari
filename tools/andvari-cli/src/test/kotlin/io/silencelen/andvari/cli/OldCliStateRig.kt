package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.Redirect
import io.silencelen.andvari.core.trust.SignedFrame
import io.silencelen.andvari.server.Audit
import io.silencelen.andvari.server.CoreTrust
import io.silencelen.andvari.server.Db
import io.silencelen.andvari.server.HostCli
import io.silencelen.andvari.server.IncompatibleDatabase
import io.silencelen.andvari.server.InstanceTie
import io.silencelen.andvari.server.Services
import io.silencelen.andvari.server.clockFor
import io.silencelen.andvari.server.frameBytesOrNull
import io.silencelen.andvari.server.queryAll
import io.silencelen.andvari.server.queryOne
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.coroutines.Continuation
import kotlin.coroutines.intrinsics.suspendCoroutineUninterceptedOrReturn

/**
 * The state an operator's computer holds on the morning of the release, as the command line and the server of
 * 5 December 2026 wrote it (test resources under `old-cli-state/`, see the README there): the server's data folder and
 * settings file, the command line's whole home folder, and the recovery kit it wrote at enrolment. The operator account
 * was enrolled through the setup link of a public instance with sign-up closed, and holds one login item.
 */
object OldCliState {
    /** The instance's origin: card 0 names it. No test binds its port ([ReleaseServer]). */
    const val ORIGIN = "http://127.0.0.1:47613"
    const val EMAIL = "operator@example.com"

    /** The fixture's master password: a test value, given to the command line through its environment only. */
    const val PASSWORD = "correct horse Battery 9 staple"

    /** The record of the operator's saved session at [ORIGIN], in the secure store (the command line's own key form). */
    const val SESSION_RECORD = "cli.session|$ORIGIN|$EMAIL"

    /** The record of the card this computer pinned for [ORIGIN], in the device state (the shared code's key form). */
    const val PIN_RECORD = "ovh.pin|$ORIGIN"

    private const val RESOURCES = "old-cli-state/"

    /** Every file of the fixture: its path under the resources -> where a test puts it under its own root ([OldCliStateRig]). */
    val FILES: Map<String, String> = linkedMapOf(
        "server.env" to "server.env",
        "server/andvari.db" to "server/andvari.db",
        "server/server.lock" to "server/server.lock",
        "cli-home/andvari-cli.lock" to "home/.andvari-cli/andvari-cli.lock",
        "cli-home/device-state.json" to "home/.andvari-cli/device-state.json",
        "cli-home/secure-state.json" to "home/.andvari-cli/secure-state.json",
        "old-kit" to "old-kit",
    )

    fun bytes(path: String): ByteArray =
        OldCliState::class.java.classLoader.getResourceAsStream(RESOURCES + path)?.use { it.readBytes() }
            ?: error("the fixture file $path is missing from the test resources")
}

/** One run of the release command line: its exit code, standard output and standard error. */
class OldCliRun(val code: Int, val out: String, val err: String) {
    override fun toString(): String = "exit $code\n--- standard output:\n$out--- standard error:\n$err"
}

/**
 * One test's copy of the fixture, laid out as Windows lays out a user's folders, with the RELEASE server running in
 * this JVM on the copied data folder:
 * - `home/` is the user's profile folder (`user.home`); `home/AppData/Local` exists, as on every Windows profile;
 * - `home/.andvari-cli/` is the command line's default home, holding exactly what the old command line wrote there;
 * - `home/AppData/Local/andvari-cli/` is where the release command line keeps its machine key on Windows by default;
 * - `server/` is the server's data folder, `server.env` its settings (the fixture's file, with the database and the
 *   blob folder pointed at `server/`), `old-kit` the recovery kit of the enrolment.
 *
 * The command line is told its home and its key folder through its environment ([ENV_HOME], [ENV_KEY_DIR]), the two
 * places it would find by default on Windows, and nothing else of the machine's: no run reads the real user's home or
 * key folder.
 */
class OldCliStateRig : AutoCloseable {
    val root: File = Files.createTempDirectory("andvari-old-cli-state").toFile()
    val profile = File(root, "home")
    val cliHome = File(profile, ".andvari-cli")
    val keyDir = File(profile, "AppData/Local/andvari-cli")
    val dataDir = File(root, "server")
    val envFile = File(root, "server.env")
    val oldKit = File(root, "old-kit")
    val server: ReleaseServer = try {
        copyFixture()
        ReleaseServer(envFile)
    } catch (t: Throwable) {
        root.deleteRecursively()
        throw t
    }

    private fun copyFixture() {
        for ((from, to) in OldCliState.FILES) {
            val f = File(root, to)
            f.parentFile.mkdirs()
            f.writeBytes(OldCliState.bytes(from))
        }
        File(dataDir, "blobs").mkdirs()
        File(profile, "AppData/Local").mkdirs()
        // The modes the old command line and server gave their folders and files, where the file system keeps modes.
        posix(cliHome, "rwx------")
        cliHome.listFiles()?.forEach { posix(it, "rw-------") }
        posix(oldKit, "rw-------")
        posix(dataDir, "rwx------")
        HostCli.editEnvFile(envFile, mapOf("ANDVARI_DB" to File(dataDir, "andvari.db").path, "ANDVARI_BLOB_DIR" to File(dataDir, "blobs").path))
    }

    private fun posix(f: File, mode: String) {
        runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString(mode)) }
    }

    /**
     * Runs the release command line on this computer with [args], as the operator types them. The master password comes
     * from the environment ([OldCliState.PASSWORD]), and the command line sees no other variable. Every request for the
     * origin is sent to the release server's own listener ([ReleaseServer.address]); every check still uses the origin.
     */
    fun run(vararg args: String): OldCliRun {
        val vars = mapOf(ENV_HOME to cliHome.path, ENV_KEY_DIR to keyDir.path, "ANDVARI_PASSWORD" to OldCliState.PASSWORD)
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = synchronized(errLock) {
            val was = System.err
            System.setErr(PrintStream(err, true))
            try {
                Cli.runWith(
                    args.toList(), PrintStream(out, true), { vars[it] }, { null }, System::currentTimeMillis,
                    { Redirect.client(OldCliState.ORIGIN, server.address) },
                )
            } finally {
                System.setErr(was)
            }
        }
        return OldCliRun(code, out.toString(), err.toString())
    }

    // ------------------------------------------------------------------------------------------------------------------
    // This computer: files and records
    // ------------------------------------------------------------------------------------------------------------------

    /**
     * Every folder and file under [root] except the server's data folder, by its path under [root] (with `/`): a file
     * as its bytes, a folder as null.
     */
    fun snapshot(): Map<String, ByteArray?> {
        val out = sortedMapOf<String, ByteArray?>()
        val data = dataDir.canonicalFile
        root.walkTopDown().onEnter { it.canonicalFile != data }.forEach { f ->
            if (f == root) return@forEach
            out[f.relativeTo(root).invariantSeparatorsPath] = if (f.isDirectory) null else f.readBytes()
        }
        return out
    }

    /** The device state's records (the old and the release command line keep it as one plain JSON map). */
    fun deviceRecords(): Map<String, String> = jsonMap(File(cliHome, DEVICE_STATE).readText())

    /** The plain secure store's records, as the old command line wrote them, or null when the file is not there. */
    fun plainStoreRecords(): Map<String, String>? = File(cliHome, PLAIN_STORE).takeIf { it.isFile }?.let { jsonMap(it.readText()) }

    /**
     * The sealed secure store's records, opened here with the machine key in [keyDir] (AES-256-GCM under the 32-byte key,
     * the store's own form), or null when there is no sealed store.
     */
    fun sealedStoreRecords(): Map<String, String>? {
        val sealed = File(cliHome, SEALED_STORE).takeIf { it.isFile } ?: return null
        val key = File(keyDir, KEY_FILE).readBytes()
        check(key.size == 32) { "the machine key is ${key.size} bytes, not 32" }
        val outer = jsonMap(sealed.readText())
        check(outer[SEAL_MARK] == "1") { "the sealed store is not of the form this test reads" }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, b64url.decode(outer.getValue("nonce"))))
        cipher.updateAAD(SEAL_AAD.encodeToByteArray())
        return jsonMap(cipher.doFinal(b64url.decode(outer.getValue("sealed"))).decodeToString())
    }

    /** The secure store's records wherever they are now: the sealed store when there is one, else the plain one. */
    fun secureRecords(): Map<String, String> = sealedStoreRecords() ?: plainStoreRecords() ?: emptyMap()

    /** The user id that the card pinned on this computer names as the operator. */
    fun pinnedOperator(): String? = deviceRecords()[OldCliState.PIN_RECORD]?.let { text ->
        runCatching { Json.parseToJsonElement(text).jsonObject["operator"]?.jsonPrimitive?.content }.getOrNull()
    }

    // ------------------------------------------------------------------------------------------------------------------
    // The server's rows
    // ------------------------------------------------------------------------------------------------------------------

    private fun <T> column(sql: String, read: (java.sql.ResultSet) -> T): T? =
        server.services.db.read { c -> c.queryOne(sql, OldCliState.EMAIL) { read(it) } }

    fun userId(): String = column("SELECT userId FROM users WHERE email=?") { it.getString(1) } ?: error("no account ${OldCliState.EMAIL} in the database")

    fun role(): String? = column("SELECT role FROM users WHERE email=?") { it.getString(1) }

    /** The account's genesis exactly as stored. */
    fun genesis(): String = column("SELECT genesis FROM users WHERE email=?") { it.getString(1) }!!

    /** The `v` of the statement in the stored genesis frame. */
    fun genesisVersion(): String? {
        val frame = frameBytesOrNull(genesis()) ?: return null
        if (frame.size <= SignedFrame.STATEMENT_OFFSET) return null
        val statement = frame.copyOfRange(SignedFrame.STATEMENT_OFFSET, frame.size).decodeToString()
        return runCatching { Json.parseToJsonElement(statement).jsonObject["v"]?.jsonPrimitive?.content }.getOrNull()
    }

    /** The account's stored sign-in check. */
    fun verifier(): String = column("SELECT verifier FROM users WHERE email=?") { it.getString(1) }!!

    /** The ids of the account's device rows, each with whether the row was removed. */
    fun devices(): List<String> = server.services.db.read { c ->
        c.queryAll("SELECT deviceId, revokedAt IS NULL FROM devices WHERE userId=? ORDER BY deviceId", userId()) {
            "${it.getString(1)} kept=${it.getInt(2) == 1}"
        }
    }

    /** Every column of the account's users row and kit row, as text: what a refused kit must leave as it was. */
    fun accountRows(): String = server.services.db.read { c ->
        val id = userId()
        listOf("users", "member_recovery").joinToString("\n") { t ->
            c.queryAll("SELECT * FROM $t WHERE userId=?", id) { r ->
                (1..r.metaData.columnCount).joinToString(" | ") { i -> "${r.metaData.getColumnName(i)}=${r.getString(i)}" }
            }.joinToString("\n")
        }
    }

    override fun close() {
        try {
            server.close()
        } finally {
            root.deleteRecursively()
        }
    }

    companion object {
        /** The command line's home and its key folder, as its environment names them. */
        const val ENV_HOME = "ANDVARI_CLI_HOME"
        const val ENV_KEY_DIR = "ANDVARI_CLI_KEY_DIR"

        /** The files of the command line's home and key folder these tests know by name. */
        const val DEVICE_STATE = "device-state.json"
        const val PLAIN_STORE = "secure-state.json"
        const val SEALED_STORE = "secure-state.sealed"
        const val KEY_FILE = "secure-store.key"

        private const val SEAL_MARK = "andvari.cli.seal"
        private const val SEAL_AAD = "andvari-cli secure store 1"
        private val b64url = Base64.getUrlDecoder()
        private val json = Json { ignoreUnknownKeys = true }
        private val map = MapSerializer(String.serializer(), String.serializer())
        private val errLock = Any()

        fun jsonMap(text: String): Map<String, String> = json.decodeFromString(map, text)

        /** Lowercase hex of SHA-256 over [bytes]. */
        fun sha256Hex(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}

/**
 * The RELEASE server, started in this JVM on the fixture's database the way its own start opens a database: the
 * settings read from the settings file; the database judged as this server's ([InstanceTie.judge]: the newest card
 * against the settings, then the tie) before its start-up step can write anything, and refused with
 * [IncompatibleDatabase] when it is not; what was accepted kept ([InstanceTie.keep]); then the server's own module
 * serves it. Its background workers do not run (nothing here waits for mail or the janitor).
 *
 * The listener binds a free loopback port of its own ([address]); the origin's port is never bound. The command line
 * sends every request for the origin there ([OldCliStateRig.run]), and the server does not read the `Host` header.
 * The engine is started by name: the test source set does not see the web framework's server API at compile time (the
 * test fixtures depend on it for their own use), and these few calls are all these tests need of it.
 */
class ReleaseServer(envFile: File) : AutoCloseable {
    /** What reading the settings warned of. */
    val warnings: MutableList<String> = ArrayList()
    val services: Services
    private val embedded: Any
    val address: String

    init {
        val config = HostCli.configFrom(envFile) { warnings += it }
        val clock = clockFor(config)
        val trust = CoreTrust()
        val judge = { c: java.sql.Connection ->
            InstanceTie.judge(c, config, trust).also { v -> v.refusal?.let { throw IncompatibleDatabase(it) } }
        }
        var judged: InstanceTie.Verdict? = null
        val db = Db(config.dbPath, belongs = { c -> judged = judge(c) })
        try {
            db.tx { c -> InstanceTie.keep(c, config, Audit(clock), judged ?: judge(c)) }
        } catch (t: Throwable) {
            runCatching { db.close() }
            throw t
        }
        services = Services(config, clock, db, trust).also { it.backgroundWorkers = false }
        embedded = try {
            start(services)
        } catch (t: Throwable) {
            services.close()
            throw t
        }
        address = try {
            "http://127.0.0.1:${boundPort(embedded)}"
        } catch (t: Throwable) {
            close()
            throw t
        }
    }

    private fun start(s: Services): Any {
        val factory = Class.forName("io.ktor.server.netty.Netty").getField("INSTANCE").get(null)
        val application = Class.forName("io.ktor.server.application.Application")
        val module = Class.forName("io.silencelen.andvari.server.AppKt").getMethod("andvariModule", application, Services::class.java)
        val make = Class.forName("io.ktor.server.engine.EmbeddedServerKt").getMethod(
            "embeddedServer", Class.forName("io.ktor.server.engine.ApplicationEngineFactory"), Integer.TYPE, String::class.java,
            List::class.java, Class.forName("kotlin.jvm.functions.Function1"),
        )
        val body: (Any?) -> Unit = { app -> module.invoke(null, app, s) }
        val server = make.invoke(null, factory, 0, "127.0.0.1", emptyList<String>(), body) ?: error("no server was made")
        server.javaClass.getMethod("start", java.lang.Boolean.TYPE).invoke(server, false)
        return server
    }

    private fun boundPort(server: Any): Int {
        val engine = server.javaClass.getMethod("getEngine").invoke(server)
        val resolved = Class.forName("io.ktor.server.engine.ApplicationEngine").getMethod("resolvedConnectors", Continuation::class.java)
        val connectors = runBlocking { suspendCoroutineUninterceptedOrReturn<Any?> { cont -> resolved.invoke(engine, cont) } } as List<*>
        val first = connectors.firstOrNull() ?: error("the server bound no port")
        return Class.forName("io.ktor.server.engine.EngineConnectorConfig").getMethod("getPort").invoke(first) as Int
    }

    override fun close() {
        try {
            embedded.javaClass.getMethod("stop", java.lang.Long.TYPE, java.lang.Long.TYPE).invoke(embedded, 100L, 1000L)
        } finally {
            services.close()
        }
    }
}
