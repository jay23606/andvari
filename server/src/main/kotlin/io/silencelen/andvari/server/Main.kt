package io.silencelen.andvari.server

import io.ktor.server.engine.connector
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import kotlin.system.exitProcess

/**
 * `andvari` (the server image's one program): no arguments or `server` runs the server; `setup` and
 * `admin` are the host commands of spec 03 §7.4 and design §9.5.
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        null, "server" -> serve()
        "setup", "admin" -> exitProcess(HostCli.run(args.toList()))
        else -> {
            System.err.println("usage: andvari [server] | andvari setup [options] | andvari admin <command>")
            exitProcess(2)
        }
    }
}

/**
 * What the server prints when it starts. Test mode gets a loud line of its own: it is
 * refused off a loopback http origin, but an operator who left it on must still see it in the log.
 */
internal fun startupLines(config: Config): List<String> = buildList {
    if (config.testMode) {
        add("[andvari] ************************************************************************")
        add("[andvari] TEST MODE IS ON (ANDVARI_TEST_MODE=1): for automated tests only, never for real accounts.")
        config.mailSinkDir?.let { add("[andvari] TEST MODE: mail is written to $it, not sent") }
        config.testClockFile?.let { add("[andvari] TEST MODE: the clock is read from $it") }
        add("[andvari] ************************************************************************")
    }
    add("[andvari] ${config.instanceKind} instance at ${config.canonicalOrigin}, listening on ${config.host}:${config.port}")
}

private fun serve() {
    // Before anything else: a build whose own version has no client-version floor never starts (one plain line, exit 1).
    serverVersionRefusal(SERVER_VERSION)?.let {
        System.err.println(it)
        exitProcess(1)
    }
    val problems = Config.envLint(System.getenv())
    problems.forEach { System.err.println("[andvari] env WARNING: $it") }
    if (Config.parseBool(System.getenv("ANDVARI_STRICT_ENV")) == true && problems.isNotEmpty()) {
        System.err.println("[andvari] ANDVARI_STRICT_ENV=1: refusing to start with ${problems.size} env problem(s)")
        exitProcess(1)
    }
    val config = try {
        Config.fromEnv()
    } catch (e: ConfigError) {
        System.err.println("[andvari] refusing to start: ${e.message}")
        exitProcess(1)
    }
    // Which file is at the database's path before the database is opened: the line in `server.lock` names a file only
    // where the file there when the line is written is this one (ServerLock).
    val before = ServerLock.keyBeforeOpen(config.dbPath)
    val services = try {
        // The database must belong to this server (InstanceTie) before anything else is made from these settings. Whose
        // it is is decided by reading only, inside the opening and before its start-up step can write anything, so a
        // refused one is closed byte for byte as it was. What was accepted is then kept: a database without a tie yet is
        // tied, a tie over an earlier origin is moved. An accepted database stays open and is the server's own opening
        // (the only one, see ServerLock below). Everything made from the settings alone is made first, as before the tie
        // existed: the database's opening is then followed at once by its check and the services.
        val clock = clockFor(config)
        val trust = CoreTrust()
        val audit = Audit(clock, config.auditLogIds)
        val refuseOrPass = { c: java.sql.Connection ->
            InstanceTie.judge(c, config, trust).also { v -> v.refusal?.let { throw IncompatibleDatabase(it) } }
        }
        var judged: InstanceTie.Verdict? = null
        val db = Db(config.dbPath, belongs = { c -> judged = refuseOrPass(c) })
        val moved = try {
            // A database the opening made new was not judged there: it is judged here, with its first rows.
            db.tx { c -> InstanceTie.keep(c, config, audit, judged ?: refuseOrPass(c)) }
        } catch (t: Throwable) {
            runCatching { db.close() }
            throw t
        }
        moved?.let { println("[andvari] $it") }
        Services(config, clock, db, trust)
    } catch (e: IncompatibleDatabase) {
        System.err.println("[andvari] refusing to start: ${e.message}")
        exitProcess(1)
    }
    // The database is open, decided, in write-ahead mode and caught up: from here until this process ends, the two parts
    // of the lock on `server.lock` and the line written between them say that a running server holds that database file
    // (`andvari admin backup` keeps a snapshot only then). This is the one place in the server's process that opens that
    // file: the lock belongs to the process, and closing another opening of the same file here would let go of it
    // (ServerLock).
    ServerLock.betweenOpenAndLock()
    ServerLock.take(config.dbPath, before)?.let { System.err.println(it) }
    startupLines(config).forEach { System.err.println(it) }
    embeddedServer(
        Netty,
        configure = {
            connector {
                host = config.host
                port = config.port
            }
            requestReadTimeoutSeconds = config.requestReadTimeoutSeconds
            responseWriteTimeoutSeconds = config.responseWriteTimeoutSeconds
        },
    ) {
        andvariModule(services)
    }.start(wait = true)
}
