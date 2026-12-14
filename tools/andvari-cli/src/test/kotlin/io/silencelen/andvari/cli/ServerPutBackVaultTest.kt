package io.silencelen.andvari.cli

import io.silencelen.andvari.cli.e2e.TestServer
import io.silencelen.andvari.server.HostCli
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A shared vault after the server was put back from a backup (design §3.9): the devices verified entries of the vault's
 * log that the put-back server no longer serves. At the command line the vault is then read-only on those devices:
 * `vault list` gives its state in one word, a change to it is refused with a sentence that says why, and what the
 * device holds of it still opens.
 */
class ServerPutBackVaultTest {
    private fun item(name: String) = CliRun.lines("""{"type":"login","name":"$name","login":{"username":"u","password":"p-$name"}}""")

    /** The server's database taken while it runs (`VACUUM INTO`), beside a copy of its blobs: the operator's nightly backup. */
    private class Backup(val db: File, val blobs: File)

    private fun backup(s: TestServer): Backup {
        val config = HostCli.configFrom(s.envFile)
        val dir = Files.createTempDirectory(s.dir.toPath(), "backup").toFile()
        val db = File(dir, "andvari.db")
        DriverManager.getConnection("jdbc:sqlite:${config.dbPath}").use { c -> c.createStatement().use { it.execute("VACUUM INTO '${db.path}'") } }
        val blobs = File(dir, "blobs").apply { mkdirs() }
        File(config.blobDir).takeIf { it.isDirectory }?.copyRecursively(blobs, overwrite = true)
        return Backup(db, blobs)
    }

    /**
     * The backup put back as the guide says: the files in place (a new folder, which the server has never opened),
     * `andvari admin restored` run on them with no server running, and the server started on them.
     */
    private fun putBack(s: TestServer, b: Backup) {
        val dir = Files.createTempDirectory(s.dir.toPath(), "putback").toFile()
        val db = b.db.copyTo(File(dir, "andvari.db"))
        val blobs = File(dir, "blobs").apply { mkdirs() }
        b.blobs.copyRecursively(blobs, overwrite = true)
        val put = mapOf("ANDVARI_DB" to db.path, "ANDVARI_BLOB_DIR" to blobs.path)
        val env = File(dir, "andvari.env").apply { writeText(s.envFile.readText()) }
        HostCli.editEnvFile(env, put)
        val out = ByteArrayOutputStream()
        assertEquals(0, HostCli.run(listOf("admin", "restored", "--env-file", env.path), PrintStream(out, true)) { null }, out.toString())
        s.restart(put)
    }

    /**
     * Alice shares "Family" with Bob, who accepts, and puts an item in it; the backup. Alice then changes Bob's role twice
     * (back to writer), and both devices verify those entries. The server is put back; both sign in again. [block] gets the
     * world, both homes, the vault, Bob's id and the item's id.
     */
    private fun afterPutBack(block: (w: CliWorld, alice: File, bob: File, v: String, bobId: String, itemId: String) -> Unit) {
        TestServer().use { s ->
            val w = CliWorld(s)
            val alice = w.account("alice@example.org")
            val bob = w.account("bob@example.org")
            val (_, bobId) = w.connect(alice, bob)
            val v = CliWorld.vaultId(w.run(alice, "vault", "create", "Family").ok())
            w.run(alice, "vault", "add", v, bobId).ok()
            w.run(bob, "vault", "incoming", v, "--accept").ok()
            w.run(alice, "item", "put", v, stdin = item("Router")).ok()
            val itemId = w.run(bob, "item", "list", v).ok().lines().first { it.endsWith("  Router") }.substringBefore(' ')
            val saved = backup(s)

            w.run(alice, "vault", "role", v, bobId, "reader").ok()
            w.run(alice, "vault", "role", v, bobId, "writer").ok()
            for (home in listOf(alice, bob)) {
                val line = w.run(home, "vault", "list").ok().lines().first { it.startsWith(v) }
                assertTrue(line.contains("  shared, ") && line.contains(" members, seq "), "before the put-back the log verifies: $line")
            }

            putBack(s, saved)
            w.run(alice, "sign-in", "--trust-card", w.card0).ok()
            w.run(bob, "sign-in", "--trust-card", w.card0).ok()
            block(w, alice, bob, v, bobId, itemId)
        }
    }

    @Test fun aVaultWhoseServerHistoryWentBackIsListedAsWithheldAndAChangeToItIsRefusedWithWhy() {
        afterPutBack { w, alice, bob, v, bobId, _ ->
            for (home in listOf(alice, bob)) {
                val line = w.run(home, "vault", "list").ok().lines().first { it.startsWith(v) }
                assertEquals("withheld", line.substringAfterLast("  "), "the vault's state in one word: $line")
            }
            val change = w.run(alice, "vault", "role", v, bobId, "reader")
            assertEquals(1, change.code, change.out + change.err)
            assertTrue(change.err.contains("this vault is read-only on this device (its history doesn't check out, or the server withheld it)"), change.err)
            // Asked again, the same: the state is kept on the device, not judged afresh from what the server serves.
            val again = w.run(alice, "vault", "list").ok().lines().first { it.startsWith(v) }
            assertEquals("withheld", again.substringAfterLast("  "), again)
        }
    }

    @Test fun aWithheldVaultsItemsStillOpenButAnItemWriteIsRefused() {
        afterPutBack { w, _, bob, v, _, itemId ->
            val listed = w.run(bob, "item", "list", v).ok()
            assertTrue(listed.lines().any { it == "$itemId  Router" }, "what the device holds of the vault is listed: $listed")
            val doc = w.run(bob, "item", "get", v, itemId).ok()
            assertTrue(doc.contains("\"name\":\"Router\"") && doc.contains("p-Router"), "the item opens: $doc")

            val write = w.run(bob, "item", "put", v, stdin = item("Late"))
            assertEquals(1, write.code, write.out + write.err)
            assertTrue(write.err.contains("not stored: vault_read_only"), write.err)
            assertFalse(w.run(bob, "item", "list", v).ok().contains("Late"), "nothing was written into the vault")
        }
    }
}
