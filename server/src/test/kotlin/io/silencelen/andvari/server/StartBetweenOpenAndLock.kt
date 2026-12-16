package io.silencelen.andvari.server

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The server's real start, run as a process of its own, held by a file latch between the open of its database and its
 * open of `server.lock` ([ServerLock.betweenOpenAndLock]). Its first argument is the latch's folder: once the database is
 * open and caught up it makes [OPENED] there, then waits until [GO] exists there, for two minutes at most (it throws
 * after that), and the start goes on. The other arguments go to the server's own main as they are.
 */
internal object StartBetweenOpenAndLock {
    const val OPENED = "opened"
    const val GO = "go"

    @JvmStatic
    fun main(args: Array<String>) {
        val dir = File(args[0])
        ServerLock.betweenOpenAndLock = {
            check(File(dir, OPENED).createNewFile()) { "the latch was reached twice" }
            val end = System.nanoTime() + TimeUnit.MINUTES.toNanos(2)
            while (!File(dir, GO).exists()) {
                check(System.nanoTime() < end) { "no $GO in $dir within two minutes" }
                Thread.sleep(10)
            }
        }
        io.silencelen.andvari.server.main(args.drop(1).toTypedArray())
    }

    /**
     * The same real start as [BackupFixture.startServerAtOnce] (the same JVM options, classpath, settings and port), with
     * this class as its main and the latch's folder [dir] as its argument, returned at once.
     */
    fun start(s: BackupFixture.Server, dir: File): BackupFixture.Started {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val pb = ProcessBuilder(
            listOf(
                java, "-Djava.io.tmpdir=" + System.getProperty("java.io.tmpdir"), BackupFixture.sqliteFlag(), "-cp", System.getProperty("java.class.path"),
                StartBetweenOpenAndLock::class.java.name, dir.path,
            ),
        ).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
        pb.environment().keys.removeIf { it.startsWith("ANDVARI_") }
        pb.environment().putAll(HostCli.readEnvFile(s.env))
        pb.environment()["ANDVARI_PORT"] = BackupFixture.freePort().toString()
        return BackupFixture.Started(pb.start())
    }
}
