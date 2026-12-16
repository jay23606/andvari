package io.silencelen.andvari.core.app.engine

import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.SecretField
import java.io.File
import java.lang.reflect.GenericArrayType
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType
import java.util.IdentityHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The surface of core, read by reflection and from the sources, against the written list ([PlaintextRoads]):
 *  1. every public member of the scanned surface whose answer (or callback argument) can carry text, bytes or an item
 *     is on the list, so a NEW road to plaintext fails here until it goes through the gate and is listed;
 *  2. the item engine's openers (the members that open an item whole) are exactly the listed ones;
 *  3. no product file outside the listed ones calls an opener;
 *  4. outside the grace, nothing the screens are given (the snapshot, the content's state, an item's detail, the
 *     history, the export screen, the pending saves) carries a stored secret's value.
 *
 * Scanned: every top-level interface declared in `core/app/ *Api.kt`, [io.silencelen.andvari.core.app.content.VaultContent],
 * [io.silencelen.andvari.core.app.AutofillVault], [io.silencelen.andvari.core.app.ExtensionFill], and the members of
 * [EngineAppApi] / [EngineDesktopAppApi] that no interface of theirs declares.
 *
 * JVM only: reflection and source files. These cases pin required behaviour; change one only with a written security review.
 */
class PlaintextSurfaceTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile
    private val appDir = repo.resolve("core/src/commonMain/kotlin/io/silencelen/andvari/core/app")

    // ---- 1. the public surface ----

    /** The types whose value is, or holds, a secret's plaintext or a whole item. */
    private val plainTypes = setOf(
        "java.lang.String", "java.lang.CharSequence", "[C", "[B",
        "io.silencelen.andvari.core.app.ExportFile",
        "io.silencelen.andvari.core.app.FillCredential",
        "io.silencelen.andvari.core.app.OneTimeCode",
        // The ask's answer for a one-time code: it holds the code (decided: its call is on the list as gated).
        "io.silencelen.andvari.core.app.OneTimeCodeAnswer",
        "io.silencelen.andvari.core.app.AttachmentContent",
        "io.silencelen.andvari.core.app.KitDocument",
        "io.silencelen.andvari.core.client.PasskeyRecord",
        "io.silencelen.andvari.core.client.VaultItem",
        "io.silencelen.andvari.core.client.ItemDoc",
    )

    private fun carries(t: Type): Boolean = when (t) {
        is Class<*> -> t.name in plainTypes || (t.isArray && t.componentType.name in plainTypes)
        is ParameterizedType -> {
            val raw = t.rawType as Class<*>
            val args = t.actualTypeArguments
            when {
                Map::class.java.isAssignableFrom(raw) -> carries(args[1])
                Iterable::class.java.isAssignableFrom(raw) || raw.name == "kotlin.sequences.Sequence" -> carries(args[0])
                raw.name.startsWith("kotlin.jvm.functions.Function") -> args.dropLast(1).any(::carries)
                else -> carries(raw) || (raw.name == "kotlin.Pair" && args.any(::carries))
            }
        }
        is WildcardType -> (t.lowerBounds + t.upperBounds).any(::carries)
        is GenericArrayType -> carries(t.genericComponentType)
        else -> false
    }

    /** What [m] hands out: its answer (a suspend function's from its continuation), and its callbacks' arguments. */
    private fun handsOutPlain(m: Method): Boolean {
        val params = m.genericParameterTypes
        val last = params.lastOrNull()
        val answer: Type = if (last is ParameterizedType && (last.rawType as Class<*>).name == "kotlin.coroutines.Continuation") {
            last.actualTypeArguments[0]
        } else {
            m.genericReturnType
        }
        if (carries(answer)) return true
        return params.any { p ->
            p is ParameterizedType && (p.rawType as Class<*>).name.startsWith("kotlin.jvm.functions.Function") && p.actualTypeArguments.dropLast(1).any(::carries)
        }
    }

    private val topLevelInterface = Regex("""(?m)^((?:(?:public|fun|sealed)\s+)*)interface\s+(\w+)""")

    private fun apiInterfaces(): List<Class<*>> =
        appDir.listFiles { f -> f.isFile && f.name.endsWith("Api.kt") }.orEmpty().sortedBy { it.name }.flatMap { f ->
            topLevelInterface.findAll(f.readText()).map { Class.forName("io.silencelen.andvari.core.app.${it.groupValues[2]}") }.toList()
        }

    private fun publicMethods(c: Class<*>): List<Method> = c.declaredMethods.filter {
        Modifier.isPublic(it.modifiers) && !it.isSynthetic && !it.isBridge && '$' !in it.name && it.name !in setOf("toString", "equals", "hashCode")
    }

    private fun interfacesOf(c: Class<*>): Set<Class<*>> {
        val out = LinkedHashSet<Class<*>>()
        fun walk(k: Class<*>?) {
            if (k == null) return
            for (i in k.interfaces) if (out.add(i)) walk(i)
            walk(k.superclass)
        }
        walk(c)
        return out
    }

    /** [m] of a class implements a member some interface of the class declares. */
    private fun declaredByAnInterface(c: Class<*>, m: Method): Boolean =
        interfacesOf(c).any { i -> runCatching { i.getMethod(m.name, *m.parameterTypes) }.isSuccess }

    private fun scanned(): Map<String, Method> {
        val out = LinkedHashMap<String, Method>()
        val interfaces = apiInterfaces() + io.silencelen.andvari.core.app.content.VaultContent::class.java
        assertTrue(interfaces.any { it.simpleName == "AskAgainApi" } && interfaces.any { it.simpleName == "KitApi" } && interfaces.size >= 10, "found ${interfaces.map { it.simpleName }}")
        for (c in interfaces) for (m in publicMethods(c)) if (handsOutPlain(m)) out["${c.simpleName}.${m.name}"] = m
        for (c in listOf(io.silencelen.andvari.core.app.AutofillVault::class.java, io.silencelen.andvari.core.app.ExtensionFill::class.java)) {
            for (m in publicMethods(c)) if (handsOutPlain(m)) out["${c.simpleName}.${m.name}"] = m
        }
        // The engine's own extra surface: anything public it has beyond its interfaces.
        for (c in listOf(EngineAppApi::class.java, EngineDesktopAppApi::class.java)) {
            for (m in publicMethods(c)) if (!declaredByAnInterface(c, m) && handsOutPlain(m)) out["${c.simpleName}.${m.name}"] = m
        }
        return out
    }

    @Test fun everyRoadToPlaintextOnThePublicSurfaceIsOnTheWrittenList() {
        val found = scanned().keys
        val unlisted = found - PlaintextRoads.ALL
        assertEquals(
            emptySet(), unlisted,
            "members that can hand out a secret and are on no list: put each through the gate and list it in PlaintextRoads, " +
                "with a written security review",
        )
    }

    @Test fun everyListedRoadStillExists_soTheListCannotGoStale() {
        val found = scanned().keys
        // A listed road that left the surface is fine only if it was retired on purpose: the list is then shortened
        // with a written security review. Listing a name that was never on the surface hides nothing but is a mistake.
        assertEquals(emptySet(), PlaintextRoads.ALL - found, "listed names not found on the surface")
    }

    @Test fun theListsDoNotOverlap() {
        val all = listOf(PlaintextRoads.GATED.keys, PlaintextRoads.GATED_ELSEWHERE.keys, PlaintextRoads.NOT_A_SECRET.keys, PlaintextRoads.OUTSIDE_THE_ASK.keys)
        assertEquals(all.sumOf { it.size }, all.flatten().toSet().size, "a name is on two lists")
    }

    // ---- 2. the item engine's openers ----

    @Test fun theItemEnginesOpenersAreExactlyTheListedOnes() {
        val engine = Class.forName("io.silencelen.andvari.core.client.items.ItemEngine")
        val openers = publicMethods(engine).map { it.name }.filter { it == "open" || it.startsWith("open") || it == "deletedItemDoc" }.toSet()
        assertEquals(
            PlaintextRoads.ITEM_ENGINE_OPENERS, openers,
            "the item engine's openers changed: a new one is a new way to an item's plaintext; a written security review lists it first",
        )
    }

    // ---- 3. who calls an opener ----

    private val openerCall = Regex("""\.open\([^()]*[iI]temId[^()]*\)|\.(openRefusedChanges|openKeptRefusedChanges|openHeldItem|openItemVersion|deletedItemDoc)\(""")

    /** Product source trees: every source set of core that is not a test, and the apps' main sets. */
    private fun productFiles(): List<File> {
        val roots = (repo.resolve("core/src").listFiles().orEmpty().filter { it.isDirectory && !it.name.endsWith("Test") && !it.name.contains("Tripwire") }.map { it } +
            listOf(repo.resolve("app-android/src/main"), repo.resolve("app-desktop/src/main"), repo.resolve("cli/src/main")))
            .filter { it.isDirectory }
        return roots.flatMap { r -> r.walk().filter { it.isFile && it.extension == "kt" }.toList() }
    }

    private fun stripComments(text: String): String =
        text.replace(Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL), "").lines().joinToString("\n") { it.substringBefore("//") }

    @Test fun noProductFileOutsideTheListCallsAnOpener() {
        val callers = productFiles().filter { f ->
            !f.path.endsWith("core/client/items/ItemEngine.kt") && openerCall.containsMatchIn(stripComments(f.readText()))
        }.map { it.relativeTo(repo).path.replace(File.separatorChar, '/') }.toSet()
        assertTrue(callers.isNotEmpty(), "the scan found no caller at all: the scan is broken")
        assertEquals(
            emptySet(), callers - PlaintextRoads.OPENER_CALLERS.keys,
            "files that open items whole and are not on the list: each new caller needs a written security review first",
        )
    }

    // ---- 4. what the screens are given, outside the grace ----

    /** Every stored canary found in what [root] reaches, with the path to it. */
    private fun canariesIn(root: Any?, rootName: String): List<String> {
        val found = ArrayList<String>()
        val seen = IdentityHashMap<Any, Boolean>()
        fun text(s: String, path: String) {
            for (c in AskCanary.searchable) if (s.contains(c)) found += "$path holds $c"
        }
        fun walk(o: Any?, path: String, depth: Int) {
            if (o == null || depth > 14 || seen.put(o, true) != null) return
            when (o) {
                is String -> text(o, path)
                is CharArray -> text(String(o), path)
                is ByteArray -> text(o.decodeToString(), path)
                is Function<*> -> return
                is Map<*, *> -> o.entries.forEachIndexed { i, e -> walk(e.key, "$path{$i}.key", depth + 1); walk(e.value, "$path{$i}", depth + 1) }
                is Iterable<*> -> o.forEachIndexed { i, e -> walk(e, "$path[$i]", depth + 1) }
                is Array<*> -> o.forEachIndexed { i, e -> walk(e, "$path[$i]", depth + 1) }
                is Enum<*>, is Number, is Boolean, is Char -> return
                else -> {
                    val c = o.javaClass
                    val n = c.name
                    // Only the screens' own value types: never the engine, a fake, a coroutine or a platform class.
                    if (!n.startsWith("io.silencelen.andvari.core.app.") || n.contains(".engine.") || n.contains(".fake.")) return
                    if (c.isAnonymousClass || c.isSynthetic) return
                    var k: Class<*>? = c
                    while (k != null && k.name.startsWith("io.silencelen.andvari.")) {
                        for (f in k.declaredFields) {
                            if (Modifier.isStatic(f.modifiers)) continue
                            val v = runCatching { f.isAccessible = true; f.get(o) }.getOrNull()
                            walk(v, "$path.${f.name}", depth + 1)
                        }
                        k = k.superclass
                    }
                }
            }
        }
        walk(root, rootName, 0)
        return found
    }

    @Test fun outsideTheGraceNothingTheScreensAreGivenCarriesAStoredSecret() = runBlocking<Unit> {
        for (p in listOf(AppPlatform.ANDROID, AppPlatform.LINUX)) {
            val w = AskWorld(p)
            w.start()
            w.signUp()
            val s = w.seed()
            val c = w.content
            val shown = ArrayList<Pair<String, Any?>>()
            fun look(name: String) {
                shown += "$name.snapshot" to w.app.snapshot
                shown += "$name.content" to c.state
            }
            look("open")
            shown += "itemDetail(login)" to c.itemDetail(s.loginId)
            shown += "itemDetail(card)" to c.itemDetail(s.cardId)
            shown += "fillLogins" to c.fillLogins(listOf("bank.test"))
            shown += "fillCards" to c.fillCards()
            c.openItemHistory(s.loginId)
            look("history")
            c.closeItemHistory()
            // The export asks when it opens (decided): look while it asks, then after its yes, which opens no grace.
            val opening = CoroutineScope(Dispatchers.Unconfined).async { c.openExport(ExportKind.CSV) }
            if (w.app.snapshot.ask != null) {
                look("export asking")
                w.yes()
            }
            opening.await()
            look("export")
            c.closeExport()
            c.openHealth()
            c.refreshHealth()
            look("health")
            shown += "itemHealth" to c.itemHealth()
            c.closeHealth()
            w.catchALogin()
            look("pending")
            c.setQuery(AskCanary.PASSWORD.take(6))
            look("search")
            c.setQuery("")
            // A show asked and cancelled: still nothing.
            w.gate.requestSecret(s.loginId, SecretField.PASSWORD, io.silencelen.andvari.core.app.SecretUse.SHOW) {}
            look("asking")
            w.gate.cancelAsk()
            look("cancelled")
            val leaks = shown.flatMap { (name, v) -> canariesIn(v, "$p:$name") }
            assertEquals(emptyList(), leaks, "the screens were given a stored secret outside the grace")
        }
    }
}
