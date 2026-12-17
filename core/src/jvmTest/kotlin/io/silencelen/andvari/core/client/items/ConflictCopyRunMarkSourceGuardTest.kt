package io.silencelen.andvari.core.client.items

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The mark of the copy run a save leaves going ([ItemEngine]'s copyRunGoing) is cleared by that run itself, apart from the
 * engine's lock, while a later save may set a new mark under the lock. A clear that reads the mark and then writes null can
 * wipe the newer mark between the two, and the next sync then starts a second run of the same job. No single-threaded
 * test can stop a run between that read and that write, so this guard reads the engine's source: the mark is an atomic
 * reference, every clear is one compare-and-set against the run it waited for, and nothing writes it plainly.
 */
class ConflictCopyRunMarkSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val rel = "core/src/commonMain/kotlin/io/silencelen/andvari/core/client/items/ItemEngine.kt"

    private fun lines(): List<String> {
        val f = repo.resolve(rel)
        assertTrue(f.isFile, "found $rel")
        return f.readLines()
    }

    private val declaration = Regex("""\bval\s+copyRunGoing\s*=\s*(kotlinx\.atomicfu\.)?atomic<""")

    /** PROVES: the mark is held in an atomic reference, declared once. */
    @Test
    fun theMarkIsAnAtomicReference() {
        val declared = lines().filter { Regex("""\b(val|var)\s+copyRunGoing\b""").containsMatchIn(it) }
        assertEquals(1, declared.size, "the mark is declared once: $declared")
        assertTrue(declaration.containsMatchIn(declared.single()), "the mark is an atomic reference: ${declared.single().trim()}")
    }

    /** PROVES: every clear of the mark is a compare-and-set, and no line writes the mark plainly. */
    @Test
    fun everyClearIsACompareAndSet_andNothingWritesItPlainly() {
        val code = lines().filter { !declaration.containsMatchIn(it) && !it.trimStart().startsWith("*") && !it.trimStart().startsWith("//") }
        val plain = code.filter { Regex("""\bcopyRunGoing\s*=[^=]""").containsMatchIn(it) }
        assertTrue(plain.isEmpty(), "no plain write of the mark: ${plain.map { it.trim() }}")
        val nulled = code.filter { Regex("""\bcopyRunGoing\.value\s*=\s*null\b""").containsMatchIn(it) }
        assertTrue(nulled.isEmpty(), "no clear of the mark outside a compare-and-set: ${nulled.map { it.trim() }}")
        val cleared = code.filter { Regex("""\bcopyRunGoing\.compareAndSet\(\s*\w+\s*,\s*null\s*\)""").containsMatchIn(it) }
        assertTrue(cleared.size >= 3, "the clears after the wait, after a save's run and after a reconcile run are compare-and-sets: ${cleared.map { it.trim() }}")
        val bare = code.filter { Regex("""\bcopyRunGoing\b(?!\.value\b|\.compareAndSet\()""").containsMatchIn(it) }
        assertTrue(bare.isEmpty(), "every read of the mark goes through the atomic reference: ${bare.map { it.trim() }}")
    }

    /**
     * PROVES: the wait for a run a save left going waits for the very run its caller names, and never reads the mark
     * itself. A wait that read the mark could, after a newer save set its own run there, wait for that newer run, its own
     * caller, forever: the mark would then stay set and no later conflict run would start.
     */
    @Test
    fun theWaitForALeftRunNamesItsRunAndNeverReadsTheMark() {
        val all = lines()
        val start = all.indexOfFirst { Regex("""\bfun\s+afterCopyRunGoing\s*\(""").containsMatchIn(it) }
        assertTrue(start >= 0, "the wait afterCopyRunGoing is in $rel")
        assertTrue(Regex("""\bfun\s+afterCopyRunGoing\s*\(\s*\w+\s*:""").containsMatchIn(all[start]), "the wait takes the run it waits for: ${all[start].trim()}")
        val end = (start + 1 until all.size).firstOrNull { all[it].startsWith("    }") } ?: error("the end of afterCopyRunGoing")
        val body = all.subList(start + 1, end).filter { !it.trimStart().startsWith("//") }
        val reads = body.filter { Regex("""\bcopyRunGoing\.value\b""").containsMatchIn(it) }
        assertTrue(reads.isEmpty(), "the wait never reads the mark: ${reads.map { it.trim() }}")
        assertTrue(body.any { Regex("""\bcopyRunGoing\.compareAndSet\(\s*\w+\s*,\s*null\s*\)""").containsMatchIn(it) }, "the wait clears only its own run, by compare-and-set")
    }
}
