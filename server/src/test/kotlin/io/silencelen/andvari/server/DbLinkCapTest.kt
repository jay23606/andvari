package io.silencelen.andvari.server

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The guard follows at most 32 symbolic links on the way to a database file, counted by itself: links one after another,
 * links to folders on the way, relative links with `..` in them, and a link that leads to itself all count each time they
 * are followed. Past 32 it gives up ([Db.resolved] is null) before the system is asked, so no answer turns on where the
 * system stops (40).
 */
class DbLinkCapTest {
    private val root: File = Files.createTempDirectory("linkcap").toFile()

    /** Removes the test's folder without following any link out of it. */
    @AfterTest
    fun tidy() {
        Files.walk(root.toPath()).use { s -> s.sorted(Comparator.reverseOrder()).forEach { Files.delete(it) } }
    }

    private fun newDir(label: String): File = Files.createTempDirectory(root.toPath(), label).toFile()

    /** [n] file links one after another, each in a folder of its own, the first of them to [end]; the last of them. */
    private fun fileChain(end: File, label: String, n: Int): File {
        var prev = end
        for (i in 1..n) prev = File(newDir("$label$i"), "andvari.db").also { Files.createSymbolicLink(it.toPath(), prev.toPath()) }
        return prev
    }

    /** [n] folder links one after another, the first of them to the folder [target]; the last of them. */
    private fun folderChain(target: File, label: String, n: Int): File {
        var prev = target
        for (i in 1..n) prev = File(newDir("$label$i"), "d").also { Files.createSymbolicLink(it.toPath(), prev.toPath()) }
        return prev
    }

    /** [n] file links one after another, each written relative to its own folder (`../<folder>/andvari.db`). */
    private fun relativeChain(end: File, label: String, n: Int): File {
        var prev = end
        for (i in 1..n) {
            val dir = newDir("$label$i")
            val rel = "../${prev.parentFile.name}/${prev.name}"
            prev = File(dir, "andvari.db").also { Files.createSymbolicLink(it.toPath(), File(rel).toPath()) }
        }
        return prev
    }

    @Test
    fun thirtyTwoLinksAreFollowed_andThirtyThreeAreNot_whereverTheyLie() {
        val db = File(newDir("end"), "andvari.db").apply { writeText("a database") }
        val missing = File(newDir("missingEnd"), "andvari.db")
        val wrong = ArrayList<String>()
        fun followed(what: String, path: File, to: File) {
            val r = Db.resolved(path)
            if (r != to.canonicalFile && r != File(to.parentFile.canonicalFile, to.name)) wrong += "$what: followed to $to expected, got $r"
        }
        fun refused(what: String, path: File) {
            val r = Db.resolved(path)
            if (r != null) wrong += "$what: refused expected, got $r"
        }
        followed("32 links one after another", fileChain(db, "a", 32), db)
        followed("32 links to a file that does not exist yet", fileChain(missing, "m", 32), missing)
        followed("16 folder links on the way to 16 links", File(folderChain(fileChain(db, "b", 16).parentFile, "bh", 16), "andvari.db"), db)
        followed("32 relative links", relativeChain(db, "r", 32), db)
        refused("33 links one after another", fileChain(db, "c", 33))
        refused("33 links to a file that does not exist yet", fileChain(missing, "n", 33))
        refused("17 folder links on the way to 16 links", File(folderChain(fileChain(db, "d", 16).parentFile, "dh", 17), "andvari.db"))
        refused("33 relative links", relativeChain(db, "s", 33))
        val loop = File(newDir("loop"), "andvari.db").also { Files.createSymbolicLink(it.toPath(), it.toPath()) }
        refused("a link to itself", loop)
        assertEquals(emptyList(), wrong, wrong.joinToString("\n"))
    }

    /** One folder link followed many times counts each time: `d/up` leads to `d` itself, so `d/up/up/.../andvari.db`. */
    @Test
    fun theSameFolderLink_countsEachTimeItIsFollowed() {
        val d = newDir("same")
        val db = File(d, "andvari.db").apply { writeText("a database") }
        Files.createSymbolicLink(File(d, "up").toPath(), File(".").toPath())
        fun through(n: Int) = File(d, List(n) { "up" }.joinToString("/") + "/andvari.db")
        assertEquals(db.canonicalFile, Db.resolved(through(32)), "the same link 32 times is followed")
        assertEquals(null, Db.resolved(through(33)), "the same link 33 times is refused")
    }

    /**
     * A `..` inside a link's target, after a link to a folder elsewhere, is taken from the folder that link leads to, as
     * the system takes it, and the links counted are the ones on that way: `x/l` leads to `fl/../end/andvari.db` and
     * `x/fl` to `other/sub`, so the way goes on at `other/end/andvari.db`, the start of a chain to the database, never at
     * the plain file `x/end/andvari.db`. With 29 links in that chain the way has 32 and is followed; with 30 it has 33 and
     * is refused (a walk that took `..` from the text would count 1 and follow both).
     */
    @Test
    fun aDotDotInALinkTarget_afterAFolderLink_isTakenFromWhereThatLinkLeads() {
        val db = File(newDir("chainEnd"), "andvari.db").apply { writeText("the database") }
        fun way(label: String, chain: Int): File {
            val x = newDir("x$label")
            val other = newDir("other$label")
            File(other, "sub").mkdirs()
            Files.createSymbolicLink(File(File(other, "end").apply { mkdirs() }, "andvari.db").toPath(), fileChain(db, "t$label", chain).toPath())
            File(File(x, "end").apply { mkdirs() }, "andvari.db").writeText("the wrong one")
            Files.createSymbolicLink(File(x, "fl").toPath(), File(other, "sub").toPath())
            return File(x, "l").also { Files.createSymbolicLink(it.toPath(), File("fl/../end/andvari.db").toPath()) }
        }
        assertEquals(db.canonicalFile, Db.resolved(way("32", 29)), "32 links on the way the system takes: followed to the database")
        assertEquals(null, Db.resolved(way("33", 30)), "33 links on the way the system takes: refused")
    }

    @Test
    fun aPathWithNoLinks_orAMissingFolder_isLeftToTheSystemAsBefore() {
        val db = File(newDir("plain"), "andvari.db").apply { writeText("a database") }
        assertEquals(db.canonicalFile, Db.resolved(db))
        val inMissingFolder = File(File(newDir("gone"), "not-there"), "andvari.db")
        assertEquals(inMissingFolder, Db.resolved(inMissingFolder))
    }
}
