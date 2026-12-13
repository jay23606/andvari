package io.silencelen.andvari.cli

import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.NoSuchFileException
import java.nio.file.Paths
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions

/**
 * The tool's own folders (the home, and the place of the key that seals its secure store) and the key file are the
 * person's own and owner-only, or the command stops before it sends anything or writes anything in them.
 *
 * A folder that is not there yet is made owner-only, and so is every folder made on the way to it. An existing folder,
 * or the folder a link leads to, is refused when another user owns it or when others can write it: its owner, or
 * anyone who can write it, could plant a server's pin, delete or swap the tool's files, or hold its lock. A folder of
 * the person's own that others can only read or enter is made owner-only first; when that change fails, the command
 * stops. Only folders the tool works in are judged, never their parents (`--home /tmp/x` keeps working).
 *
 * The key file is taken only from inside its judged key folder: a key file that is a link is refused, wherever it leads,
 * and nothing it leads to is read, judged or changed. No folder outside the home and the key folder is ever changed.
 *
 * Who owns a folder ([ownerOf]) and the change of its permissions ([makeOwnerOnly]; for the key file [makeFileOwnerOnly]) are each one function, asked here and
 * nowhere else. On a file system without POSIX permissions (Windows) nothing of this can be read, and a folder is made as
 * before.
 */
internal object HomeGuard {
    private val OWNER_ONLY: Set<PosixFilePermission> = PosixFilePermissions.fromString("rwx------")

    /** The user name of the owner of [p] itself (a link is not followed). */
    @Volatile
    var ownerOf: (Path) -> String = { p -> Files.getOwner(p, LinkOption.NOFOLLOW_LINKS).name }

    /** Makes the folder [p] owner-only (rwx------); throws as the system does when it cannot. */
    @Volatile
    var makeOwnerOnly: (Path) -> Unit = { p -> Files.setPosixFilePermissions(p, OWNER_ONLY) }

    /** Makes the key file [p] owner-only (rw-------) through a handle opened without following a link; throws as the system does when it cannot. */
    @Volatile
    var makeFileOwnerOnly: (Path) -> Unit = { p ->
        Files.getFileAttributeView(p, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS).setPermissions(FILE_OWNER_ONLY)
    }

    /**
     * The user this process runs as, by the name the system gives a file's owner: on Linux the owner of the process's own
     * entry in `/proc` (the same lookup a folder's owner goes through, also for a user with no name in the user database);
     * elsewhere the user the Java runtime names.
     */
    val me: String by lazy {
        runCatching { Files.getOwner(Paths.get("/proc/self")).name }.getOrNull() ?: System.getProperty("user.name").orEmpty()
    }

    /**
     * [dir] made ready to work in: made owner-only with every folder on the way when it is not there, else judged as the
     * class says. Throws a [CliError] that names [dir] (and the folder it leads to, for a link) when it is refused.
     *
     * Returns the real folder it judged (where a link leads), so that a caller works in that folder from then on and never
     * resolves the link again; on a file system without POSIX permissions, [dir] as given.
     */
    fun prepare(dir: File): Path {
        val given = dir.toPath().toAbsolutePath()
        if (!posix(given)) {
            dir.mkdirs()
            return given
        }
        make(given, dir.path)
        // A link to a folder that is not there yet: the folder is made owner-only where the link leads, and then judged
        // below like any other before anything is read or written in it (made meanwhile by someone else, it is refused).
        if (Files.isSymbolicLink(given) && !Files.exists(given)) linkEnd(given).let { end -> make(end, fill(LINK_LEADS_TO, dir.path, end.toString())) }
        val real = try {
            given.toRealPath()
        } catch (e: java.io.IOException) {
            throw CliError(fill(FOLDER_NOT_MADE_OWNER_ONLY, dir.path, reason(e)), 1, KEY_FOLDER_REFUSED)
        }
        if (!Files.isDirectory(real)) return real
        val named = if (real == given.normalize()) dir.path else fill(LINK_LEADS_TO, dir.path, real.toString())
        judge(real, named, OWNER_ONLY, makeOwnerOnly)
        return real
    }

    /**
     * The key file [f] (the key that seals the secure store), given inside the real key folder [prepare] judged, and named
     * [named] in lines, judged when it is there. Returns whether a file is there to read.
     *
     * A key file that is a link, wherever it leads and even to nothing, is refused with [KEY_FILE_IS_A_LINK]: what it leads
     * to is never read, judged or changed. A file another user owns, or one others can write, is refused; one others can
     * only read is made owner-only (rw-------) first, through a handle opened without following a link. Nothing here
     * follows a link at the file's own name, and only the person can change what is at that name: the key folder is theirs
     * and owner-only.
     */
    fun judgeFile(f: Path, named: String): Boolean {
        val attrs = try {
            Files.readAttributes(f, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (e: NoSuchFileException) {
            return false
        }
        if (attrs.isSymbolicLink) throw linkRefused(named)
        if (!attrs.isRegularFile) return false
        if (!posix(f)) return true
        judge(f, named, FILE_OWNER_ONLY, makeFileOwnerOnly)
        return true
    }

    /** The refusal of a key file that is a link, named [named]: before anything is read, sent or written. */
    fun linkRefused(named: String) = CliError(fill(KEY_FILE_IS_A_LINK, named), 1, KEY_FOLDER_REFUSED)

    /**
     * [real] refused when another user owns it or others can write it, else made [ownerOnly] through [change], and refused
     * when that change fails or, read back, did not take.
     */
    private fun judge(real: Path, named: String, ownerOnly: Set<PosixFilePermission>, change: (Path) -> Unit) {
        val owner = ownerOf(real)
        if (owner != me) throw CliError(fill(FOLDER_NOT_YOURS, named, owner), 1, KEY_FOLDER_REFUSED)
        val perms = Files.getPosixFilePermissions(real, LinkOption.NOFOLLOW_LINKS)
        if (PosixFilePermission.GROUP_WRITE in perms || PosixFilePermission.OTHERS_WRITE in perms) {
            throw CliError(fill(FOLDER_OTHERS_CAN_WRITE, named), 1, KEY_FOLDER_REFUSED)
        }
        if (perms != ownerOnly) {
            try {
                change(real)
            } catch (e: Exception) {
                throw CliError(fill(FOLDER_NOT_MADE_OWNER_ONLY, named, e.message ?: e::class.simpleName.orEmpty()), 1, KEY_FOLDER_REFUSED)
            }
            // A file system that keeps no such modes (vfat, exfat) accepts the change and keeps the old mode: read it back,
            // and refuse naming the mode it kept.
            val now = Files.getPosixFilePermissions(real, LinkOption.NOFOLLOW_LINKS)
            if (now != ownerOnly) throw CliError(fill(FOLDER_NOT_MADE_OWNER_ONLY, named, PosixFilePermissions.toString(now)), 1, KEY_FOLDER_REFUSED)
        }
    }

    private fun reason(e: java.io.IOException): String =
        (e as? java.nio.file.FileSystemException)?.reason ?: e.message ?: e::class.simpleName.orEmpty()

    /** Where the link [p] leads in the end (each link of a chain followed, at most [MAX_LINKS]), as a path. */
    private fun linkEnd(p: Path): Path {
        var at = p
        var hops = 0
        while (Files.isSymbolicLink(at) && hops++ < MAX_LINKS) at = at.resolveSibling(Files.readSymbolicLink(at))
        return at.toAbsolutePath()
    }

    private const val MAX_LINKS = 40
    private val FILE_OWNER_ONLY: Set<PosixFilePermission> = PosixFilePermissions.fromString("rw-------")

    /** Whether the nearest existing folder at or above [p] keeps POSIX permissions. */
    private fun posix(p: Path): Boolean {
        var at: Path? = p
        while (at != null && !Files.exists(at)) at = at.parent
        return at != null && runCatching { Files.getFileStore(at).supportsFileAttributeView("posix") }.getOrDefault(false)
    }

    /**
     * Makes [p] and every missing folder above it, each owner-only from the call that creates it. When one cannot be made
     * (a file stands where a folder should be, say), refused with [FOLDER_NOT_MADE_OWNER_ONLY] naming [named].
     */
    private fun make(p: Path, named: String) {
        val missing = ArrayList<Path>()
        var at: Path? = p
        while (at != null && !Files.exists(at, LinkOption.NOFOLLOW_LINKS)) {
            missing.add(at)
            at = at.parent
        }
        for (m in missing.asReversed()) {
            try {
                Files.createDirectory(m, PosixFilePermissions.asFileAttribute(OWNER_ONLY))
            } catch (e: FileAlreadyExistsException) {
                // Made meanwhile by someone else: judged below like any existing folder (the home), or left (a parent).
            } catch (e: java.io.IOException) {
                throw CliError(fill(FOLDER_NOT_MADE_OWNER_ONLY, named, reason(e)), 1, KEY_FOLDER_REFUSED)
            }
        }
    }
}

/**
 * The message key of a refused folder ([FOLDER_NOT_YOURS], [FOLDER_OTHERS_CAN_WRITE], [FOLDER_NOT_MADE_OWNER_ONLY]) or key
 * file ([KEY_FILE_IS_A_LINK]).
 */
const val KEY_FOLDER_REFUSED = "home_refused"

/**
 * A folder of the tool (the home, or its key place) another user owns: refused, nothing written in it.
 * `{0}` the folder as given ([LINK_LEADS_TO] for a link), `{1}` its owner.
 */
const val FOLDER_NOT_YOURS = "refusing to use {0}: it belongs to another user ({1}). Nothing was sent or written."

/** A folder of the tool that others can write: refused, nothing written in it. `{0}` the folder. */
const val FOLDER_OTHERS_CAN_WRITE = "refusing to use {0}: other users can write to it. Make it writable only by you, then try again. Nothing was written."

/**
 * A folder of the tool that others can read or enter, whose change to owner-only failed: the command stops.
 * `{0}` the folder, `{1}` what the system said.
 */
const val FOLDER_NOT_MADE_OWNER_ONLY = "couldn't make {0} private to you ({1}). Nothing was written."

/** A folder given as a link, in those lines: `{0}` the link as given, `{1}` the folder it leads to. */
const val LINK_LEADS_TO = "{0} (a link to {1})"

/** The key file is a link (to anything, or to nothing): refused, nothing it leads to used. `{0}` the key file as named. */
const val KEY_FILE_IS_A_LINK = "refusing to use {0}: it's a link, and andvari-cli won't use a key file that's a link. Put the real file in that folder, or set ANDVARI_CLI_KEY_DIR to the folder where you want the key kept. Nothing was sent or written."
