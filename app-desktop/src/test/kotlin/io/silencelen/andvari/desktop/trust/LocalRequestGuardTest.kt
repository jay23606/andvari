package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The folder guard over the desktop's own code: every store that writes a secret of the assisted-recovery request or of
 * the kit kept for a day takes its folder from the local, never roaming, helper. Its scan is proved first on planted
 * code, so a scan that sees nothing cannot pass for a clean app.
 */
class LocalRequestGuardTest {
    private val markers = listOf(
        StorePlaceScan.Marker("request store", "\"assist-requests.json\"", folderArg = 0),
        StorePlaceScan.Marker("kit kept for a day", "HeldKitApartState.over(", folderArg = 1),
        StorePlaceScan.Marker("kit file", "HeldKitFile(", folderArg = 0, passThrough = setOf("over")),
    )
    private val names = setOf("heldDir")
    private val helpers = setOf("HeldKitPlace.forHome(", "HeldKitPlace.folder(")

    private fun planted(body: String): String =
        "package p\n\nclass H(val root: File, val heldDir: File? = HeldKitPlace.forHome(root)) {\n    val dir = File(root, \"state\")\n" + body + "\n}\n"

    private fun scanOf(source: String, movers: Set<String> = emptySet(), localNames: Set<String> = names) =
        StorePlaceScan.scan(mapOf("Planted.kt" to source), markers, localNames, helpers, movers)

    private fun findings(body: String, movers: Set<String> = emptySet()) = scanOf(planted(body), movers).findings

    @Test
    fun theScanFindsEveryPlantedCaseAndNothingElse() {
        assertEquals(emptyList(), findings("").map { it.toString() }, "the frame alone is clean")

        // The request store's file name.
        val roaming = findings("""    val a = SignInStoreFile(File(dir, "assist-requests.json"), k) { Keep.ON }""")
        assertEquals(1, roaming.size, roaming.toString())
        assertTrue(roaming.single().why.contains("`dir`"), roaming.toString())
        assertEquals(emptyList(), findings("""    val a = SignInStoreFile(File(heldDir!!, "assist-requests.json"), k) { Keep.ON }""").map { it.toString() })
        assertEquals(1, findings("""    val a = File(File(root, "state"), "assist-requests.json")""").size, "a folder made beside the roaming root")
        assertEquals(emptyList(), findings("""    val a = File(File(heldDir, "requests"), "assist-requests.json")""").map { it.toString() }, "a folder inside the local one")
        assertEquals(emptyList(), findings("""    val a = File(HeldKitPlace.forHome(root)!!, "assist-requests.json")""").map { it.toString() }, "the helper's call itself")
        assertEquals(1, findings("""    val a = File(HeldKitPlace.forHome(root) ?: dir, "assist-requests.json")""").size, "an elvis to the roaming folder")
        assertEquals(1, findings("""    val a = File(heldDir ?: dir, "assist-requests.json")""").size, "an elvis after a local name")
        val outside = findings("""    val a = File(dir, pick("assist-requests.json"))""")
        assertEquals(1, outside.size)
        assertTrue(outside.single().why.startsWith("named outside"), outside.toString())
        assertEquals(1, findings("""    val n = "assist-requests.json"""").size, "the name kept in a value is checked where it can be: nowhere")

        // Mentions that are no use of the name.
        val mentions = scanOf(
            planted(
                """
                |    // File(dir, "assist-requests.json")
                |    /** File(dir, "assist-requests.json") */
                |    /* outer /* nested */ File(dir, "assist-requests.json") */
                |    val said = "moved the file assist-requests.json away"
                """.trimMargin(),
            ),
        )
        assertEquals(emptyList(), mentions.findings.map { it.toString() })
        assertEquals(0, mentions.seen.getValue("request store"), "comments and words in a sentence are not uses")

        // Functions: the finding names the function; a mover may name the old place, nothing else may.
        val inFun = findings("""    fun place() = File(dir, "assist-requests.json")""")
        assertEquals(listOf("place"), inFun.map { it.function })
        assertEquals(emptyList(), findings("""    fun place() = File(dir, "assist-requests.json")""", movers = setOf("place")).map { it.toString() })
        val block = "    fun moveOnce() {\n        val old = File(dir, \"assist-requests.json\")\n    }\n    fun elsewhere() {\n        val old = File(dir, \"assist-requests.json\")\n    }"
        assertEquals(listOf("elsewhere"), findings(block, movers = setOf("moveOnce")).map { it.function })
        assertEquals(listOf("moveOnce", "elsewhere"), findings(block).map { it.function })

        // The kit: the folder argument of its call, and its file only through the function that takes the checked folder.
        assertEquals(1, findings("    val e = HeldKitApartState.over(main, dir, os)").size)
        assertEquals(emptyList(), findings("    val e = HeldKitApartState.over(main, heldDir, os)").map { it.toString() })
        assertEquals(1, findings("    val f = HeldKitFile(dir, os)").size)
        assertEquals(
            emptyList(),
            findings("    fun over(m: DeviceState, heldDir: File?, os: Os) = HeldKitApartState(m, heldDir?.let { JsonDeviceState(HeldKitFile(it, os)) })").map { it.toString() },
            "inside the function every call of which is checked",
        )
        val declared = scanOf(planted("    internal class HeldKitFile(private val dir: File)\n    val g = MyHeldKitFile(dir)"))
        assertEquals(emptyList(), declared.findings.map { it.toString() }, "a declaration and a longer name are not uses")
        assertEquals(0, declared.seen.getValue("kit file"))

        // The local names themselves.
        val bad = scanOf("class G(val root: File) {\n    val heldDir = File(root, \"held\")\n}\n").findings
        assertEquals(listOf("heldDir"), bad.map { it.label }, bad.toString())
        assertEquals(emptyList(), scanOf("class G(val root: File) {\n    val heldDir: File? by lazy { HeldKitPlace.forHome(root) }\n}\n").findings.map { it.toString() })
        val nowhere = scanOf(planted(""), localNames = names + "requestDir").findings
        assertEquals(listOf("requestDir"), nowhere.map { it.label }, nowhere.toString())
    }

    private fun mainSources(): Map<String, String> = File("src/main/kotlin/io/silencelen/andvari/desktop")
        .walkTopDown().filter { it.isFile && it.extension == "kt" }.associate { it.path to it.readText() }

    @Test
    fun everyDesktopStoreThatWritesTheseSecretsTakesItsFolderFromTheLocalHelper() {
        val result = StorePlaceScan.scan(
            mainSources(),
            LocalRequestSeam.SECRET_STORES,
            LocalRequestSeam.LOCAL_FOLDER_NAMES,
            LocalRequestSeam.LOCAL_HELPER_CALLS,
            LocalRequestSeam.ONE_TIME_MOVERS,
        )
        assertEquals(emptyList(), result.findings.map { it.toString() })
    }

    @Test
    fun theGuardSeesTheAppAndEveryListedStoreInIt() {
        val main = mainSources()
        assertTrue(main.size > 40, "the app's code is read: ${main.size} files")
        assertTrue(main.keys.any { it.endsWith("DesktopStores.kt") } && main.keys.any { it.endsWith("HeldKitApart.kt") })
        val labels = LocalRequestSeam.SECRET_STORES.map { it.label }
        assertTrue("request store" in labels && labels.count { it.startsWith("kit") } >= 1, "both secrets keep their stores in the list: $labels")
        val result = StorePlaceScan.scan(main, LocalRequestSeam.SECRET_STORES, LocalRequestSeam.LOCAL_FOLDER_NAMES, LocalRequestSeam.LOCAL_HELPER_CALLS, emptySet())
        for ((label, n) in result.seen) assertTrue(n >= 1, "the guard finds the $label in the code")
        val code = main.values.joinToString("\n") { SourceText.blank(it).bare }
        val declared = SourceText.functions(code).map { it.name }.toSet()
        for (h in LocalRequestSeam.LOCAL_HELPER_CALLS) {
            assertTrue(h.removeSuffix("(").substringAfterLast('.') in declared, "the local helper $h is the app's own function")
        }
        for (m in LocalRequestSeam.ONE_TIME_MOVERS) assertTrue(m in declared, "the mover $m is a function of the app")
    }
}
