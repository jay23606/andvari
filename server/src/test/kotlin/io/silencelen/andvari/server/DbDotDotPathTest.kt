package io.silencelen.andvari.server

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * A database path that the guard and SQLite would read differently is refused before anything is opened: one with a
 * `..` name in it, whatever lies before the `..`; one that goes through a link whose target has a `..` after a name
 * that does not exist; one that starts with `file:` or holds a `?`. A name that only holds two dots is a name like
 * any other, and a link whose target climbs with `..` through folders that exist is followed as before.
 */
class DbDotDotPathTest {
    private val root: File = Files.createTempDirectory("dotdot").toFile()

    /** Removes the test's folder without following any link out of it. */
    @AfterTest
    fun tidy() {
        Files.walk(root.toPath()).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
    }

    private fun refusal(path: String) =
        "could not open the database $path: it is not a plain file path (it starts with \"file:\" or \":\", has a \"..\" or a \"?\" in it, or goes " +
            "through a link whose target has a \"..\" after a folder that doesn't exist); give the plain path to the file; " +
            "nothing was opened or changed"

    private fun link(at: File, target: String): File = at.also { Files.createSymbolicLink(it.toPath(), File(target).toPath()) }

    @Test
    fun aPathThatIsNotPlain_isRefusedBeforeAnythingIsOpened() {
        val real = File(root, "real").apply { mkdirs() }
        File(root, "plain").mkdirs()
        val elsewhere = File(root, "elsewhere/sub").apply { mkdirs() }
        link(File(root, "toElsewhere"), elsewhere.path)
        val x = File(root, "x").apply { mkdirs() }
        link(File(x, "real"), real.path)
        link(File(x, "climb"), "missing/../real")
        link(File(x, "dangling"), "${root.path}/nowhere/dir")
        link(File(x, "throughDangling"), "dangling/../real")
        val wrong = ArrayList<String>()
        for (path in listOf(
            "${root.path}/missing/../real/andvari.db",
            "${root.path}/toElsewhere/../real/andvari.db",
            "${root.path}/plain/../real/andvari.db",
            "${root.path}/real/..",
            "../${root.name}/real/andvari.db",
            "${x.path}/climb/andvari.db",
            "${x.path}/throughDangling/andvari.db",
            "file:${real.path}/andvari.db",
            "FILE:${real.path}/andvari.db",
            "file:${root.path}/missing/%2E%2E/real/andvari.db",
            "${real.path}/andvari.db?journal_mode=DELETE",
            "${real.path}/andvari.db?CACHE_SIZE=10",
            ":resource:file:${real.path}/andvari.db",
            ":resource:${real.path}/andvari.db",
        )) {
            val e = runCatching { Db(path).close() }.exceptionOrNull()
            if (e !is IncompatibleDatabase || e.message != refusal(path)) wrong += "$path: the refusal expected, got $e"
        }
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
        assertEquals(emptyList(), real.list()!!.toList(), "nothing was made where the text leads")
    }

    @Test
    fun twoDotsInsideAName_isNoDotDotName() {
        for (made in listOf(
            File(File(root, "x..y").apply { mkdirs() }, "andvari.db"),
            File(File(root, "...").apply { mkdirs() }, "andvari.db"),
            File(File(root, "plainer").apply { mkdirs() }, "andvari..db"),
        )) {
            Db(made.path).close()
            assertEquals(true, made.isFile, "a new database at ${made.path}")
        }
    }

    /** `here/db` leads to `../there/andvari.db`; every folder on the way exists, so the system and SQLite agree. */
    @Test
    fun aLinkWhoseTargetClimbsThroughFoldersThatExist_isFollowedAsBefore() {
        val there = File(File(root, "there").apply { mkdirs() }, "andvari.db")
        val here = File(root, "here").apply { mkdirs() }
        val db = link(File(here, "andvari.db"), "../there/andvari.db")
        Db(db.path).close()
        assertEquals(true, there.isFile, "the database is made where the link leads")
    }

    /**
     * A name that ends in a space, a tab or another control character is that name and no other: the database is opened
     * by its URI, which the driver does not trim, so nothing is made at the name without the last character.
     */
    @Test
    fun aNameEndingInASpaceOrAControlCharacter_isThatNameAndNoOther() {
        val dir = File(root, "trail").apply { mkdirs() }
        for (end in listOf(Char(32), Char(9), Char(1))) {
            val made = File(dir, "andvari.db$end")
            Db(made.path).close()
            assertEquals(true, made.isFile, "a new database at the exact name ending in character ${end.code}")
        }
        assertEquals(false, File(dir, "andvari.db").exists(), "nothing at the name without the last character")
    }

    /**
     * A link whose target's name holds a byte that is not text (0xFF) is refused as a way that is blocked: read back as
     * text, that name has another character in its place and names another file than the one the system and SQLite
     * follow the link to. A link to such a folder, to a file in it, and to a file not yet made there. The shell makes
     * the names and removes them, since the Java library cannot name them.
     */
    @Test
    fun aLinkWhoseTargetsNameIsNotText_isRefusedAsAWayThatIsBlocked() {
        val dir = File(root, "bytes").apply { mkdirs() }
        try {
            val made = ProcessBuilder(
                "sh", "-c",
                "n=\$(printf 'r\\377') && mkdir \"\$n\" && touch \"\$n/andvari.db\" && ln -s \"\$n\" folder && " +
                    "ln -s \"\$n/andvari.db\" file && ln -s \"\$n/new.db\" notYet",
            ).directory(dir).redirectErrorStream(true).start()
            assertEquals(0, made.waitFor(), made.inputStream.bufferedReader().readText())
            val wrong = ArrayList<String>()
            for (name in listOf("folder/andvari.db", "file", "notYet")) {
                val path = File(dir, name).path
                val e = runCatching { Db(path).close() }.exceptionOrNull()
                if (e !is IncompatibleDatabase || e.message != HostCli.cannotOpen(path, Db.UNRESOLVED_LINKS)) wrong += "$name: the refusal expected, got $e"
            }
            assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
        } finally {
            ProcessBuilder("rm", "-rf", "--", dir.path).start().waitFor()
        }
    }

    /** The one path starting with `:` that is plain: SQLite's database in memory, which has no file to compare. */
    @Test
    fun theDatabaseInMemory_isStillOpened() {
        Db(":memory:").close()
    }

    @Test
    fun theRefusalIsTheGuardsOwn_beforeAnyLinkIsRead() {
        val path = "${root.path}/a/../b/andvari.db"
        val e = assertFailsWith<IncompatibleDatabase> { Db.refuseForeignWriteAhead(path) }
        assertEquals(refusal(path), e.message)
    }
}
