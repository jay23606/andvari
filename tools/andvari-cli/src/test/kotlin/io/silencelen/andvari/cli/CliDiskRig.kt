package io.silencelen.andvari.cli

import io.silencelen.andvari.core.model.wire.WireRoute
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.util.Base64

/**
 * Support for the disk tests of andvari-cli: what is on disk, with which permissions, and whether a value is kept
 * readable in a file. The permission reads assume a POSIX file system (the tests run on Linux); a read that fails is
 * null, and a test that compares it with an owner-only mode then fails, never skips.
 */
object CliDiskRig {
    /** An origin no test dials: the runs that use it read and write only their home. */
    const val NO_SERVER = "https://andvari.example.com"

    /** The permissions of [p] itself (a link is not followed) as `rwx------`, or null when they cannot be read. */
    fun perms(p: Path): String? = runCatching {
        java.nio.file.attribute.PosixFilePermissions.toString(Files.getPosixFilePermissions(p, LinkOption.NOFOLLOW_LINKS))
    }.getOrNull()

    fun perms(f: File): String? = perms(f.toPath())

    fun setPerms(f: File, mode: String) {
        Files.setPosixFilePermissions(f.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString(mode))
    }

    /** The owner's user name of [p] as the system says it (a link is not followed); the user running the tests when it cannot be read. */
    fun ownerName(p: Path): String =
        runCatching { Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).name }.getOrDefault(System.getProperty("user.name"))

    /** True when [p] names the same place as one of [places], compared as given and as resolved. */
    fun samePlace(p: Path, vararg places: File): Boolean {
        val forms = setOfNotNull(p.toAbsolutePath().normalize().toString(), runCatching { p.toRealPath().toString() }.getOrNull())
        return places.any { f ->
            val q = f.toPath()
            q.toAbsolutePath().normalize().toString() in forms || runCatching { q.toRealPath().toString() }.getOrNull() in forms
        }
    }

    /** Every path under [root] (the root left out), relative to it, with a trailing `/` for a folder; links not followed. */
    fun listing(root: File): Set<String> {
        if (!root.exists()) return emptySet()
        val base = root.toPath()
        Files.walk(base).use { s ->
            return s.filter { it != base }.map { p ->
                base.relativize(p).toString() + if (Files.isDirectory(p, LinkOption.NOFOLLOW_LINKS)) "/" else ""
            }.collect(java.util.stream.Collectors.toSet())
        }
    }

    /** A regular file as it stood: its bytes and its permissions. */
    class Seen(val bytes: ByteArray, val perms: String?) {
        val text: String get() = String(bytes)
    }

    /** Every regular file under [roots] (links not followed), by absolute path. A root that does not exist adds nothing. */
    fun snapshot(vararg roots: File): Map<String, Seen> {
        val out = LinkedHashMap<String, Seen>()
        for (root in roots) {
            if (!root.exists()) continue
            Files.walk(root.toPath()).use { s ->
                s.filter { Files.isRegularFile(it, LinkOption.NOFOLLOW_LINKS) }.collect(java.util.stream.Collectors.toList()).forEach { p ->
                    runCatching { Files.readAllBytes(p) }.getOrNull()?.let { out[p.toAbsolutePath().toString()] = Seen(it, perms(p)) }
                }
            }
        }
        return out
    }

    /** The kit's own line (`andvari-kit:...`) of a kit text, or null when [text] holds none. */
    fun kitLine(text: String): String? = text.lines().map { it.trim() }.firstOrNull { it.startsWith("andvari-kit:") }

    /** Every kit line held by a file of [files]. */
    fun kitLines(files: Map<String, Seen>): Set<String> = files.values.mapNotNull { kitLine(it.text) }.toSet()

    /** The files of [files] that hold the kit line [line]. */
    fun holding(files: Map<String, Seen>, line: String): Map<String, Seen> = files.filterValues { it.text.contains(line) }

    /** True when the request [seen] (as [LyingProxy.seen] keeps it) is one of [route]. */
    fun isRoute(seen: String, route: WireRoute): Boolean {
        val method = seen.substringBefore(' ')
        val path = seen.substringAfter(' ').substringBefore('?')
        return method == route.method && LyingProxy.pathOf(route).matches(path)
    }

    /** How many requests of [route] the proxy [p] passed from its [from]-th request on. */
    fun sent(p: LyingProxy, route: WireRoute, from: Int = 0): Int =
        synchronized(p.seen) { p.seen.drop(from).count { isRoute(it, route) } }

    /**
     * One run of the tool on [home] that dials no server ([NO_SERVER]): its exit code, standard output and standard
     * error, as [CliRun] keeps them.
     */
    fun runAt(home: File, vararg args: String, env: (String) -> String? = { null }): CliRun {
        val out = ByteArrayOutputStream()
        val err = ByteArrayOutputStream()
        val code = synchronized(this) {
            val old = System.err
            System.setErr(PrintStream(err, true))
            try {
                Cli.run(listOf("--home", home.path, "--origin", NO_SERVER) + args, PrintStream(out, true), env, { null })
            } finally {
                System.setErr(old)
            }
        }
        return CliRun(code, out.toString(), err.toString())
    }

    // ---- is a value kept readable? ----

    /**
     * The paths of the regular files under [root] that hold [value] readable: as it is, as its hex or base64 text, as
     * the bytes it stands for when it is base64 text, or inside any base64 or hex run of the file once that run is
     * opened. A sealed file holds none of these.
     */
    fun filesHolding(root: File, value: String): List<String> =
        snapshot(root).filterValues { holdsReadable(it.bytes, value) }.keys.toList()

    fun holdsReadable(hay: ByteArray, value: String): Boolean {
        val forms = formsOf(value)
        if (forms.isEmpty()) return false
        if (forms.any { indexOf(hay, it) >= 0 }) return true
        return openedRuns(hay).any { opened -> forms.any { indexOf(opened, it) >= 0 } }
    }

    /** The bytes [text] stands for when it is base64 or base64url text (padding optional), else null. */
    fun decodeB64(text: String): ByteArray? {
        val t = text.trim().trimEnd('=')
        if (t.isEmpty() || t.length % 4 == 1) return null
        return runCatching { Base64.getUrlDecoder().decode(t) }.getOrNull() ?: runCatching { Base64.getDecoder().decode(t) }.getOrNull()
    }

    private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it.toInt() and 0xff) }

    /** The base64 text of [b] in whole groups only: the part that stays the same whatever follows [b]. */
    private fun wholeGroups(encoded: String, size: Int): String = encoded.take((size / 3) * 4)

    private fun formsOf(value: String): List<ByteArray> {
        val raw = value.toByteArray()
        val bases = listOfNotNull(raw, decodeB64(value)?.takeIf { it.size >= 8 })
        val out = ArrayList<ByteArray>()
        for (b in bases) {
            out += b
            out += hex(b).toByteArray()
            out += hex(b).uppercase().toByteArray()
            for (enc in listOf(Base64.getEncoder(), Base64.getUrlEncoder())) {
                val e = wholeGroups(enc.withoutPadding().encodeToString(b), b.size)
                if (e.length >= 8) out += e.toByteArray()
            }
        }
        return out.filter { it.size >= 8 }.distinctBy { it.toList() }
    }

    /** Every run of base64 or hex characters in [hay] of 16 or more, opened at each alignment. */
    private fun openedRuns(hay: ByteArray): List<ByteArray> {
        val text = String(hay, Charsets.ISO_8859_1)
        val out = ArrayList<ByteArray>()
        for (m in Regex("[A-Za-z0-9+/_-]{16,}").findAll(text)) {
            val run = m.value
            for (shift in 0..3) {
                val part = run.drop(shift).replace('-', '+').replace('_', '/')
                val whole = part.take(part.length - part.length % 4)
                runCatching { Base64.getDecoder().decode(whole) }.getOrNull()?.let { out += it }
            }
            if (run.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) for (shift in 0..1) {
                val part = run.drop(shift).let { it.take(it.length - it.length % 2) }
                out += ByteArray(part.length / 2) { i -> part.substring(2 * i, 2 * i + 2).toInt(16).toByte() }
            }
        }
        return out
    }

    private fun indexOf(hay: ByteArray, needle: ByteArray): Int {
        if (needle.isEmpty() || needle.size > hay.size) return -1
        outer@ for (i in 0..hay.size - needle.size) {
            for (j in needle.indices) if (hay[i + j] != needle[j]) continue@outer
            return i
        }
        return -1
    }
}
