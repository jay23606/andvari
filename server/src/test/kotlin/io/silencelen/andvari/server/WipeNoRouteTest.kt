package io.silencelen.andvari.server

import io.ktor.server.testing.testApplication
import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The deletion is reached from the host's command line alone: no route of the server leads to it. Two checks: the
 * route table and the routes the running server serves name nothing of the command; and in the server's own sources
 * the function that carries out the deletion is defined once and called only from the host command files.
 */
class WipeNoRouteTest {

    private val words: List<String> = listOf(WipeOldAccountsSeam.COMMAND, WipeOldAccountsSeam.ENTRY_NAME).map { it.lowercase() }

    @Test
    fun noRoute_namesTheCommand() {
        for (r in WireRoute.entries) for (word in words) assertFalse(word in r.path.lowercase(), "${r.name} ${r.path}")
        val s = TestKit.services()
        try {
            var served: List<String> = emptyList()
            testApplication {
                application {
                    andvariModule(s)
                    served = WipeOldAccountsSeam.servedRoutes(this)
                }
                startApplication()
            }
            assertTrue(served.size >= WireRoute.entries.size / 2, "the served routes were read: ${served.size}")
            for (route in served) for (word in words) assertFalse(word in route.lowercase(), route)
        } finally {
            s.close()
        }
    }

    private fun sources(): List<File> {
        val dir = listOf(File("src/main/kotlin"), File("server/src/main/kotlin")).first { it.isDirectory }
        return dir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList().also { assertTrue(it.size > 20) }
    }

    /** [text] without its comments, so that a comment naming the function counts as nothing. */
    private fun code(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), " ").replace(Regex("(?m)^\\s*//.*$"), " ").replace(Regex("\\s//\\s.*"), " ")

    @Test
    fun theDeletion_isCalledOnlyFromTheHostCommandFiles() {
        val name = Regex.escape(WipeOldAccountsSeam.ENTRY_NAME)
        val definition = Regex("\\bfun\\s+(?:<[^>]*>\\s*)?(?:[\\w.]+\\.)?$name\\s*\\(")
        val use = Regex("\\b$name\\b")
        val files = sources().associate { it.name to code(it.readText()) }
        val defining = files.filterValues { definition.containsMatchIn(it) }.keys
        assertEquals(1, defining.size, "the function that carries out the deletion is defined in exactly one main source file: $defining")
        val home = defining.single()
        val wrong = ArrayList<String>()
        for ((file, text) in files) {
            val n = use.findAll(text).count()
            if (n == 0) continue
            when {
                file in WipeOldAccountsSeam.HOST_COMMAND_FILES -> {}
                file == home -> if (n != 1) wrong += "$file names it $n times: only its definition may be there"
                else -> wrong += "$file names it"
            }
        }
        assertEquals(emptyList(), wrong, "only the host command files call it")
        assertTrue(WipeOldAccountsSeam.HOST_COMMAND_FILES.any { use.containsMatchIn(files.getValue(it)) } || home in WipeOldAccountsSeam.HOST_COMMAND_FILES,
            "a host command file calls it")
    }
}
