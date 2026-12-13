package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.PreCutoverStore
import io.silencelen.andvari.core.app.PreCutoverStores
import io.silencelen.andvari.core.app.engine.SqliteVaultCacheFiles
import io.silencelen.andvari.core.app.engine.VaultCacheFiles
import io.silencelen.andvari.core.client.DeviceStateFile
import io.silencelen.andvari.core.client.InMemoryVaultCache
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.VaultCache
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.PosixFilePermissions

/**
 * Where the new path keeps its files on this computer.
 *
 * Everything new lives in [dir] (`~/.andvari-desktop/v2/`), a directory the first-launch wipe never enters
 * ([DesktopOldStores] deletes named old files only). Beside it, in the old root, stay what is not vault state: the
 * diagnostic log, the extracted libsodium, and `prefs.json` cut down to the theme, the last-backup time and the update
 * rollback floor.
 *
 * - `device-state.json` ([stateFile]): the engine's device state: server pins, this device's log state, known
 *   devices. Not secrets; always stored.
 * - `secure-state.json` ([secureFile]): the session's tokens and keys. On disk only while the person opted in to keep
 *   the sign-in on this computer ([DesktopTrustPrefs.keepSignIn]); otherwise held in memory for the run. On disk it is
 *   wrapped by this computer's key store ([keyStore], note N2), or plain only where the person chose that because
 *   there is none ([DesktopTrustPrefs.plainFile]).
 * - `vault-cache/` ([cacheFiles]): the vault's offline copy, under the same opt-in, and only where the server's policy
 *   allows one (core decides that part).
 * - `content/` ([content]): what a lock cut short, sealed by core, under the same opt-in and the server's policy.
 * - `desktop-prefs.json` ([prefs]): this device's choices of the new path.
 */
class DesktopHome(
    val root: File = defaultRoot(),
    val keyStore: OsKeyStore = OsKeyStores.forThisComputer(),
    log: (String) -> Unit = io.silencelen.andvari.desktop.DesktopDiagnostics::log,
    keyStorePause: () -> Unit = { Thread.sleep(SignInStoreFile.ASK_AGAIN_MS) },
    /** Where the recovery kit kept for a day is written ([HeldKitPlace]); null keeps it in memory only. */
    val heldDir: File? = HeldKitPlace.forHome(root),
    private val osName: String = System.getProperty("os.name").orEmpty(),
    /** Where assisted recovery's request record is written ([HeldKitPlace.requestFolder]): on Windows beside the kit. */
    val requestDir: File = HeldKitPlace.requestFolder(root),
) {
    val dir: File = File(root, NEW_DIR)

    init {
        ownerOnlyDir(root)
        ownerOnlyDir(dir)
        // On macOS the state folder is marked out of Time Machine as well.
        excludeFromBackups(dir, log = log)
    }

    /**
     * The engine's device state: [stateFile], with the record of a kit kept for a day apart in [heldDir] (or in memory
     * only). Made once; a record an earlier build left in [stateFile] goes when it is made.
     */
    val engineState: io.silencelen.andvari.core.client.DeviceState by lazy {
        HeldKitApartState.over(JsonDeviceState(stateFile()), heldDir, HeldKitPlace.os(osName))
    }

    val prefs = DesktopTrustPrefs(OwnerOnlyFile(File(dir, "desktop-prefs.json")))

    /**
     * What the switch said when this start began. At every start while it is off, the
     * files of a kept sign-in are removed unread (one Windows held open at the switch-off goes now); while it is
     * [Keep.UNKNOWN] (its file could not be read) nothing kept is deleted or read.
     */
    val keepAtStart: Keep = prefs.keep()

    fun stateFile(): DeviceStateFile = OwnerOnlyFile(File(dir, JsonDeviceState.FILE_NAME))

    /** Where [secureFile] keeps the session while the person keeps the sign-in here. */
    val secureStateFile: File = File(dir, "secure-state.json")

    /**
     * The account open is not the one the switch belongs to ([setForeign]): while so, everything kept reads the switch
     * as [Keep.UNKNOWN], so nothing is written, read or deleted on disk, and that account is held in memory.
     */
    @Volatile
    var foreign: Boolean = false
        private set

    /** The switch as what is kept reads it: [Keep.UNKNOWN] while [foreign]. */
    fun keepNow(): Keep = if (foreign) Keep.UNKNOWN else prefs.keep()

    val secureFile = SignInStoreFile(secureStateFile, keyStore, log, plainChosen = { prefs.plainFile }, migration = prefs, pause = keyStorePause, bindings = prefs) { keepNow() }

    /**
     * Assisted recovery's requests (the app interface's `requestStore`): a request waits days for its hold, so it is
     * kept whatever the switch says, wrapped by this computer's key store like the kept sign-in. With no key store it is
     * held in memory only (never an unwrapped file the person did not choose), so it does not outlive the run. Its file
     * is in [requestDir]: on Windows the local application data, never the part of the profile that roams.
     */
    private val requestPath: File = File(requestDir, "assist-requests.json")

    init {
        // At every start, since a roaming profile can bring the file back from its server.
        if (requestDir.absoluteFile != dir.absoluteFile) moveRequestRecordFromStateFolder(dir, requestPath, log)
    }

    val requestFile = SignInStoreFile(requestPath, keyStore, log, pause = keyStorePause) { Keep.ON }

    val cacheDir: File = File(dir, "vault-cache")

    private val contentDir = File(dir, "content")

    /** A copy holds changes never sent also where its kept records on disk hold something to finish ([keptRecordsHold]). */
    val cacheFiles = OptInCacheFiles(cacheDir, root, keptHolds = { copy -> keptRecordsHold(contentDir, OptInCacheFiles.keptPrefixOf(copy)) }) { keepNow() }

    /**
     * What a lock cuts short, under the same opt-in ([DesktopContentStores]). A start with the switch off keeps the
     * records of the copies that stay ([OptInCacheFiles.spared]); an opening with it off carries its own account's.
     */
    val content = DesktopContentStores(
        contentDir, wipeAtStart = keepAtStart == Keep.OFF, within = root,
        spareAtStart = { if (keepAtStart == Keep.OFF) cacheFiles.spared() else emptySet() },
        carryAllowed = { keepNow() == Keep.OFF },
    ) { keepNow() == Keep.ON }

    /**
     * An account other than the one the switch belongs to is open (the kept one could not be
     * opened, so core let another sign in). Nothing of the kept account is deleted for it, and it inherits nothing:
     * while [on], it is held in memory (core is told, so an open vault moves to memory), and a sign-in file this run
     * wrote for it goes. Off again when the kept account is back or that one has ended.
     */
    fun setForeign(on: Boolean) {
        if (foreign == on) return
        foreign = on
        if (on) {
            // The copies opened so far are the kept account's, not the one open now.
            cacheFiles.newOwner()
            consentWithdrawn()
            secureFile.withdrawWrittenThisRun()
        }
    }

    init {
        if (keepAtStart == Keep.OFF) {
            cacheFiles.deleteAll(cacheFiles.spared())
            secureFile.deleteUnread()
        }
    }

    /**
     * The opt-in changed: what is held in memory goes to disk, or what is on disk goes. [account] is the account the
     * switch now belongs to (null when off): another account does not inherit it. [plainFile]: the person chose a file
     * only their account can read, because this computer has no key store (note N2).
     */
    fun setKeepSignIn(on: Boolean, account: String? = null, plainFile: Boolean = false) {
        // A copy at rest stopped at a jump of the server's change counter goes only by its person's own end, after its
        // question was answered (core's keepOffConfirmed deletes it then): while one is here,
        // the switch cannot go off without deleting it, so it stays as it is, and nothing is written or deleted.
        if (!on && stoppedCopyAtRest()) return
        // Switching off: what the content keeps on disk is copied to memory first, so whatever reads it next (core,
        // composing the vault again) finds it there; then the switch reads as off; then core is told, before any file
        // is deleted, so an open vault moves to memory with what is queued; and only then do the files go.
        if (!on) content.carryToMemory()
        // The person switched it on for the account open: it is that account's now, not another's, and the copies
        // opened for another account before are not its own.
        if (on) foreign = false
        if (on && account != prefs.keptFor) cacheFiles.newOwner()
        prefs.write(on, if (on) account else null, plainFile)
        if (!on) consentWithdrawn()
        secureFile.keepChanged(on)
        // Another account's copy that holds changes never sent stays, with its kept records ([OptInCacheFiles.spared]).
        val spared = if (on) emptySet() else cacheFiles.spared()
        content.keepChanged(on, spared)
        if (!on) cacheFiles.deleteAll(spared)
    }

    /**
     * Called once the switch reads as off and before any file is deleted: the app interface's
     * `atRestConsentChanged()` ([TrustSeam] sets it). The engine reads the switch as its at-rest consent
     * ([io.silencelen.andvari.core.app.engine.AppEngine.keepsAtRest]).
     */
    @Volatile
    var consentWithdrawn: () -> Unit = {}

    /**
     * A copy at rest on this computer says that it is stopped at a jump of the server's change counter, or its mark cannot
     * be read, so it may be: while so, "Keep me signed in" does not go off ([setKeepSignIn]) until the person answered the shared code's question
     * and the copy is gone. The screens read it to say why the switch stayed on.
     */
    fun stoppedCopyAtRest(): Boolean = cacheFiles.stoppedAtRest()

    /** Some copy of a vault, stopped or not, is kept on this computer. */
    fun copyAtRest(): Boolean = cacheFiles.anyAtRest()

    /** The platform's consent to keep a copy at rest, as the engine reads it: on only while the switch says on. */
    fun keepsAtRest(): Boolean = keepNow() == Keep.ON

    /**
     * The person answered the question an unreadable settings file raised. The file is kept under a new name first
     * (never deleted for not being readable), then the answer is written as a new one.
     */
    fun answerUnreadablePrefs(on: Boolean, account: String? = null, plainFile: Boolean = false) {
        // "No" would switch off over a stopped copy at rest ([setKeepSignIn]): the settings stay as they are, unread.
        if (!on && stoppedCopyAtRest()) return
        prefs.setAside()
        setKeepSignIn(on, account, plainFile)
    }

    companion object {
        const val NEW_DIR = "v2"

        /** `~/.andvari-desktop`, the old app's root and the new path's. */
        fun defaultRoot(): File = File(System.getProperty("user.home"), ROOT_NAME)

        /** The home's folder in the person's home folder. */
        const val ROOT_NAME = ".andvari-desktop"
    }
}

/**
 * One owner-only file, replaced atomically (written beside, then renamed over), for [JsonDeviceState]: the
 * command-line client's `OwnerOnlyFile`, with one difference that matters to the engine: a file that is there but
 * cannot be read **throws** instead of reading as "no file", so a trust record that cannot be read reaches the engine
 * as unknown, never as empty (design §4.4, "a trust record that cannot be read is not an empty one").
 */
class OwnerOnlyFile(private val f: File) : DeviceStateFile {
    override fun read(): String? {
        if (!f.exists()) return null
        return try {
            f.readText()
        } catch (e: IOException) {
            throw IOException("${f.name} is there but could not be read", e)
        }
    }

    override fun replace(text: String) {
        val bytes = text.encodeToByteArray()
        try {
            replaceOwnerOnly(f, bytes)
        } finally {
            bytes.fill(0)
        }
    }

    /** Deletes the file and any temporary one a crash left beside it. */
    fun delete(): Boolean {
        sweepTemps(f)
        return !f.exists() || f.delete()
    }

    /** Keeps the file under a new name (`<name>.unreadable-<time>`), unread; true when nothing is left at the name. */
    fun setAside(): Boolean {
        if (!f.exists()) return true
        val aside = File(f.absoluteFile.parentFile, f.name + ".unreadable-" + System.currentTimeMillis())
        return runCatching { Files.move(f.toPath(), aside.toPath()) }.isSuccess
    }
}

/**
 * Writes [bytes] to [target] by an atomic replace: an owner-only temporary file of its own in the same directory
 * (`Files.createTempFile`: a name no other writer shares), then a rename over [target]. Before,
 * one fixed `.tmp` name let two writers delete and move each other's file. A temporary file that was not moved is
 * deleted.
 */
internal fun replaceOwnerOnly(target: File, bytes: ByteArray) {
    val parent = target.absoluteFile.parentFile
    ownerOnlyDir(parent)
    val attrs = if (posix(parent)) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()
    val tmp = Files.createTempFile(parent.toPath(), target.name + ".", TEMP_SUFFIX, *attrs)
    try {
        Files.write(tmp, bytes)
        Files.move(tmp, target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    } finally {
        Files.deleteIfExists(tmp)
    }
}

private const val TEMP_SUFFIX = ".tmp"

/** Deletes the temporary files [replaceOwnerOnly] (or the old fixed name) may have left beside [target]. */
internal fun sweepTemps(target: File) {
    val prefix = target.name + "."
    target.absoluteFile.parentFile?.listFiles()?.forEach { f ->
        if (f.isFile && f.name.startsWith(prefix) && f.name.endsWith(TEMP_SUFFIX)) f.delete()
    }
}

/**
 * Moves assisted recovery's request record from the state folder [stateDir], where every earlier build kept it, to
 * [target] in the local folder ([HeldKitPlace.requestFolder]). Called at every start, since a roaming profile can bring
 * the old file back from its server. Safe at each step: the new copy is written beside its place and renamed in, read
 * back and compared, and only then is the old one removed, so no moment leaves neither. The bytes move as they are, still
 * wrapped by the key store, so a key store that does not answer at the start costs nothing. Where a copy already stands
 * at [target] (written from the old one by a start cut short, or by the app since), it is the later one and the old one
 * goes. A copy kept aside as unreadable moves the same way. A step that fails leaves the old copy as it was, for the next
 * start; the start goes on.
 */
internal fun moveRequestRecordFromStateFolder(stateDir: File, target: File, log: (String) -> Unit) {
    val old = File(stateDir, "assist-requests.json")
    val targetDir = target.absoluteFile.parentFile
    val aside = stateDir.listFiles()?.filter { it.isFile && it.name.startsWith(old.name + SignInStoreFile.ASIDE) }.orEmpty()
    for ((from, to) in listOf(old to target) + aside.map { it to File(targetDir, it.name) }) {
        if (!from.isFile) continue
        try {
            moveRecordFile(from, to)
        } catch (e: Exception) {
            log("assisted recovery's request: a record in the state folder was not moved this start (${e.javaClass.simpleName}); it is left as it is")
        }
    }
    // What an earlier write cut short left beside the old file goes once the old file itself is gone.
    if (!old.exists()) runCatching { sweepTemps(old) }
}

/** [from] to [to]: the new copy written and read back first, then [from] removed. Throws, with [from] as it was, when a step fails. */
private fun moveRecordFile(from: File, to: File) {
    if (!to.isFile || to.length() == 0L) {
        val bytes = from.readBytes()
        try {
            replaceOwnerOnly(to, bytes)
            val back = to.readBytes()
            val same = back.contentEquals(bytes)
            back.fill(0)
            if (!same) {
                to.delete()
                throw IOException("the new copy did not read back as written")
            }
        } finally {
            bytes.fill(0)
        }
    }
    if (!from.delete() && from.exists()) throw IOException("the old copy could not be removed")
}

/** The names SQLite gives the files beside a database: the database's own name followed by one of these. */
private val BESIDE_DATABASE = listOf("-wal", "-shm", "-journal")

private fun there(f: File): Boolean = Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS)

/**
 * The cache's rename for a followed move ([VaultCacheFiles.rename]), by path; the engine asks it for the database and
 * then for each file beside it. The database's own rename carries the whole copy: the database and every file SQLite
 * keeps beside it (a write-ahead log can hold rows the database does not have yet), all of them or none. True once the
 * copy is at [to], or when there is no database at [from]. False, with every file as it was, when any file of the copy
 * is already at the new names or the system refuses a rename (on Windows, a file still open); a rename done before the
 * refusal is taken back. Never replaces a file and deletes nothing. A file beside a database never moves alone: its own
 * rename answers true once it is gone from [from] (it went with its database), false while it is still there.
 */
internal fun moveCopyWithoutReplacing(from: String, to: String): Boolean {
    if (BESIDE_DATABASE.any { from.endsWith(it) && to.endsWith(it) }) return !there(File(from))
    val main = File(from) to File(to)
    if (!there(main.first)) return true
    val pairs = listOf(main) + BESIDE_DATABASE.map { File(from + it) to File(to + it) }
    if (pairs.any { there(it.second) }) return false
    val done = ArrayList<Pair<File, File>>()
    for ((a, b) in pairs.filter { there(it.first) }) {
        try {
            // No REPLACE_EXISTING and no ATOMIC_MOVE (which may replace): a file at [b] makes this throw. Same directory: a rename.
            Files.move(a.toPath(), b.toPath())
            done += a to b
        } catch (e: Exception) {
            // Taken back, last first, so that no part of the copy stays at the new name.
            done.asReversed().forEach { (x, y) -> runCatching { Files.move(y.toPath(), x.toPath()) } }
            return false
        }
    }
    return true
}

/**
 * The item engine's cache files under the same opt-in:SQLite files in [dir] while the person keeps the sign-in on
 * this computer, memory otherwise; a copy whose mark says it stopped is its file whatever the switch says, and so is an
 * account's held store. Core makes a cache a file only where the server's policy allows it as well.
 */
class OptInCacheFiles(
    private val dir: File,
    private val within: File,
    /** Whether the kept records of the copy (by its file name) hold something to finish: such a copy holds unsent changes too. */
    private val keptHolds: (String) -> Boolean = { false },
    private val keep: () -> Keep,
) : VaultCacheFiles {
    private val files = SqliteVaultCacheFiles(dir.absolutePath, ::moveCopyWithoutReplacing) { path -> File(path).let { f -> !f.exists() || f.delete() } }

    /**
     * A followed move carries the copy to the new address's name ([moveCopyWithoutReplacing]): the database and the files
     * SQLite keeps beside it go together or not at all, and never over a file that is there.
     */
    override fun rename(from: String, to: String): Boolean = files.rename(from, to)

    /**
     * The rename above is expected to carry the copy where its database is a plain file and no file of the copy's is at
     * the new names: read from the folder, without opening the copy, so its files go as they were left.
     */
    override fun renameExpected(from: String, to: String): Boolean =
        SafeDelete.isRealFile(File(dir, from)) && (listOf("") + BESIDE_DATABASE).none { there(File(dir, to + it)) }

    override fun open(fileName: String, userId: String): VaultCache {
        // An account's held store (the held copies a server's rule kept, sealed, apart from the copy it removed) is not the
        // person's copy: it is a file whatever the switch says, and nothing here deletes it. Only its account's own ends do.
        if (isHeldStore(fileName)) {
            ownerOnlyDir(dir)
            ownerOnlyDatabase(File(dir, fileName))
            return files.open(fileName, userId)
        }
        val keep = keep()
        // A copy whose mark says it stopped is opened as it is, whatever the switch says: it goes only by its person, so
        // the vault shown, the stop's lines, what is sent and the sign-out's backup are that copy's. A mark that cannot
        // be read opens nothing here.
        if (keep == Keep.ON || markOf(fileName) == true) {
            ownerOnlyDir(dir)
            ownerOnlyDatabase(File(dir, fileName))
            if (keep == Keep.ON) synchronized(own) { own += fileName }
            return files.open(fileName, userId)
        }
        // The switch off: a copy that is not stopped is deleted, unless it is not the switch's account's own and holds
        // changes never sent ([spares]). The settings could not be read: the file is neither opened nor deleted here;
        // this run keeps its copy in memory.
        if (keep == Keep.OFF && !spares(fileName)) deleteUnlessStopped(fileName)
        return InMemoryVaultCache()
    }

    /**
     * The copies opened at rest while the switch was on in this run, by file name: the switch's account's own, whose
     * queue core carries to memory before they go. Emptied when the switch becomes another account's ([newOwner]).
     */
    private val own = HashSet<String>()

    /** The switch now belongs to another account, or another account is open: no copy opened so far is its own. */
    fun newOwner() = synchronized(own) { own.clear() }

    /**
     * Whether this computer's own deletion leaves the copy [fileName]: it is not the switch's account's own ([own]) and
     * holds changes that were never sent, or that cannot be told ([holdsUnsent]). Such a copy stays, as it is, until
     * its own account signs out or forgets its server here (the shared code's [delete]).
     */
    private fun spares(fileName: String): Boolean = synchronized(own) { fileName !in own } && (holdsUnsent(fileName, "") != false || keptHolds(fileName))

    /** Read from the database as it is, without its account's key; nothing is opened as a cache, made or deleted. */
    override fun holdsUnsent(fileName: String, userId: String): Boolean? {
        val f = File(dir, fileName)
        if (!there(f)) return false
        if (!SafeDelete.isRealFile(f)) return null
        return files.unsentAt(fileName)
    }

    /**
     * The copy [fileName] opened as it is with the switch off too, so that the shared code reads what waits in it into
     * its own account's opening in memory before it deletes it ([open] hands a cache in memory then). Settings that
     * cannot be read open nothing, as [open] opens nothing then; nor does a copy that is not there or not a plain file.
     */
    override fun openToCarry(fileName: String, userId: String): VaultCache {
        if (keep() == Keep.UNKNOWN) throw IllegalStateException("the settings cannot be read: no copy is opened")
        val f = File(dir, fileName)
        if (!there(f) || !SafeDelete.isRealFile(f)) throw IllegalStateException("no copy to open as it is")
        ownerOnlyDatabase(f)
        return files.open(fileName, userId)
    }

    /**
     * The copies this computer's own deletion leaves ([deleteAll]), by file name: a stopped copy, one whose mark cannot
     * be read, and another account's that holds changes never sent or cannot tell ([spares]).
     */
    fun spared(): Set<String> = copies().filter { markOf(it) != false || spares(it) }.toSet()

    /** The engine's own deletion, which already refused a stopped copy on every road but its person's own end. */
    override fun delete(fileName: String): Boolean = files.delete(fileName)

    /** The mark read from the database as it is, whatever the switch says: nothing is opened as a cache, made or deleted. */
    override fun stopMarked(fileName: String, userId: String): Boolean? = markOf(fileName)

    private fun markOf(fileName: String): Boolean? {
        val f = File(dir, fileName)
        if (!f.exists()) return false
        if (!SafeDelete.isRealFile(f)) return null
        return files.stopMarkedAt(fileName)
    }

    /** The vault copies here, by file name (each one database; its journal files beside it are named after it). */
    private fun copies(): List<String> =
        SafeDelete.entries(dir).filter { SafeDelete.isRealFile(it) && it.name.startsWith(COPY_PREFIX) && it.name.endsWith(COPY_SUFFIX) }.map { it.name }

    /**
     * Some copy here says that it is stopped at a jump of the server's change counter, or may: a copy whose mark cannot be
     * read is held as a stopped one is.
     */
    fun stoppedAtRest(): Boolean = copies().any { markOf(it) != false }

    /** Some copy of a vault is kept here, stopped or not; read from the folder, whatever the settings say. */
    fun anyAtRest(): Boolean = copies().isNotEmpty()

    /**
     * This computer's own deletion of one copy (the switch off at a start, at an opening, at its switch-off): no answer of
     * the person reaches it, so a copy whose mark says it is stopped stays, and so does one
     * whose mark cannot be read, which may be a stopped one, as on the shared code's roads that are not a stop's own end
     *. Such a copy goes only by the shared code's own deletion ([delete]) at its person's
     * answer. True when the copy is gone.
     */
    private fun deleteUnlessStopped(fileName: String): Boolean = markOf(fileName) == false && files.delete(fileName)

    /**
     * Core opens the cache with the SQLite driver (`SqlBox`), which creates the database with the process's umask, so
     * `rw-r--r--` (seen in the run, inside the owner-only directory). The database is made here first, empty and
     * `rw-------`, before core opens it; SQLite then creates its `-wal`, `-shm` and `-journal` files with the database's
     * own mode. Files an earlier build left readable by others are made owner-only.
     */
    private fun ownerOnlyDatabase(db: File) {
        if (!db.exists()) runCatching { Files.createFile(db.toPath(), *ownerOnlyFileAttrs(dir)) }
        for (f in listOf(db, File(db.path + "-wal"), File(db.path + "-shm"), File(db.path + "-journal"))) ownerOnlyFile(f)
    }

    /**
     * The opt-in went off, or a start found it off: every cache file goes but the copies [kept] names ([spared], read
     * before the content's records are wiped, so both leave the same copies) and every account's held store. One Windows
     * still holds open goes at the next start ([DesktopHome.keepAtStart]) where it holds no change that was never sent.
     */
    fun deleteAll(kept: Set<String> = spared()) {
        // A copy kept stays with its journal files, and so does a held store; everything else goes as before.
        SafeDelete.entries(dir).forEach { f ->
            val base = JOURNALS.firstOrNull { f.name.endsWith(it) }?.let { f.name.removeSuffix(it) } ?: f.name
            if (base !in kept && !isHeldStore(base)) SafeDelete.tree(f, within)
        }
    }

    companion object {
        /** A copy's database is `vault-….db` ([io.silencelen.andvari.core.client.items.ItemCacheNames.fileName]). */
        private const val COPY_PREFIX = "vault-"
        private const val COPY_SUFFIX = ".db"
        private val JOURNALS = listOf("-wal", "-shm", "-journal")

        /** An account's held store is `held-….db` ([io.silencelen.andvari.core.client.items.ItemCacheNames.heldFileName]). */
        private const val HELD_PREFIX = "held-"

        private fun isHeldStore(fileName: String): Boolean = fileName.startsWith(HELD_PREFIX) && fileName.endsWith(COPY_SUFFIX)

        /**
         * The prefix of the kept records beside the copy [fileName]: core names both after the same key
         * ([io.silencelen.andvari.core.client.items.ItemCacheNames.keptPrefix]).
         */
        fun keptPrefixOf(fileName: String): String = "kept-" + fileName.removePrefix(COPY_PREFIX).removeSuffix(COPY_SUFFIX)
    }
}

/** The switch "keep me signed in on this computer", as its settings file says: on, off, or not readable. */
enum class Keep { ON, OFF, UNKNOWN }

/** The new path's own choices on this device. */
class DesktopTrustPrefs(private val file: OwnerOnlyFile) : PlainMigration, BindingRecord {
    /**
     * [plainFile]: the person chose, on a computer with no key store, to keep the sign-in in a file only their account
     * can read (note N2). It belongs with the switch: it goes when the switch goes off.
     *
     * [wraps] says these settings were written by a build that wraps the kept sign-in, so an
     * unwrapped `secure-state.json` is no longer an earlier build's file and is accepted only by [plainFile]. Settings an
     * earlier build wrote lack it: their unwrapped file is accepted once, as that build's migration, and the migration is
     * recorded: [migratedPlain] is the SHA-256 of the file accepted (it alone is accepted again, until it is wrapped or
     * the person answers the no-key-store question), [migratedAt] when it happened.
     */
    @Serializable
    private data class Prefs(
        val keepSignIn: Boolean = false,
        val keptFor: String? = null,
        val plainFile: Boolean = false,
        val wraps: Boolean = false,
        val migratedPlain: String? = null,
        val migratedAt: Long? = null,
        val sealedFor: String? = null,
        val sealedAt: String? = null,
    )

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The settings, or null when the file is there but cannot be read or parsed. A
     * preferences file that cannot be read is unknown, never "off", so nothing kept is deleted because of it. No file
     * at all is the default (off).
     */
    private fun load(): Prefs? = try {
        file.read()?.let { json.decodeFromString(Prefs.serializer(), it) } ?: Prefs()
    } catch (e: Exception) {
        null
    }

    fun keep(): Keep = load()?.let { if (it.keepSignIn) Keep.ON else Keep.OFF } ?: Keep.UNKNOWN

    /** The person opted in to keep the sign-in (tokens, keys, the offline copy) on this computer. Off by default. */
    val keepSignIn: Boolean get() = keep() == Keep.ON

    /** The account the switch belongs to (its account ID), or null: another account does not inherit it. */
    val keptFor: String? get() = load()?.keptFor

    /** The person chose a file only their account can read where there is no key store; false while off or unreadable. */
    val plainFile: Boolean get() = load()?.let { it.keepSignIn && it.plainFile } ?: false

    /**
     * Writes the switch. Every file this build writes says it [Prefs.wraps]; a migration still in progress (its file
     * neither wrapped nor answered yet) is kept while the switch stays on, and its record always.
     */
    fun write(on: Boolean, keptFor: String?, plainFile: Boolean = false) {
        val old = load()
        val migrating = old?.migratedPlain?.takeIf { on && !plainFile }
        save(
            Prefs(
                on, keptFor, on && plainFile, wraps = true, migratedPlain = migrating, migratedAt = old?.migratedAt,
                sealedFor = old?.sealedFor?.takeIf { on }, sealedAt = old?.sealedAt?.takeIf { on },
            ),
        )
    }

    /**
     * The account and server the kept file was last sealed for. A file sealed for another does
     * not open here ([SessionWrap.open]). None recorded (settings answered anew): the file's own, which its seal binds.
     */
    override fun expected(): KeptBinding? = load()?.let { p -> if (p.sealedFor != null && p.sealedAt != null) KeptBinding(p.sealedFor, p.sealedAt) else null }

    override fun record(binding: KeptBinding) {
        val p = load() ?: return
        if (p.sealedFor != binding.account || p.sealedAt != binding.origin) save(p.copy(sealedFor = binding.account, sealedAt = binding.origin))
    }

    private fun save(p: Prefs) = file.replace(json.encodeToString(Prefs.serializer(), p))

    override fun accept(text: String, now: Long): Boolean {
        val p = load() ?: return false
        val digest = sha256(text)
        if (!p.wraps) {
            save(p.copy(wraps = true, migratedPlain = digest, migratedAt = now))
            return true
        }
        return p.migratedPlain != null && p.migratedPlain == digest
    }

    override fun done() {
        val p = load() ?: return
        if (p.migratedPlain != null) save(p.copy(migratedPlain = null))
    }

    /** When an earlier build's unwrapped file was accepted as its migration, or null (for tests and Settings). */
    val migratedAt: Long? get() = load()?.migratedAt

    private fun sha256(text: String): String {
        val bytes = text.encodeToByteArray()
        try {
            return java.util.Base64.getEncoder().encodeToString(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        } finally {
            bytes.fill(0)
        }
    }

    /** Keeps an unreadable settings file under a new name. */
    fun setAside(): Boolean = file.setAside()
}

/**
 * §12.4 on desktop: the first launch of a new build removes the old design's stores from `~/.andvari-desktop/`
 * It deletes named files only and never enters [DesktopHome.NEW_DIR].
 *
 * - The offline copy (`vault-*.db` and the files beside it) is deleted only where its queue is counted and holds no
 *   change the server never took. Otherwise it is moved whole into [OldQueue.KEPT_DIR] ([kept] says so, for the notice),
 *   and a move that fails leaves every file where it was and the store left, as a file that could not be deleted.
 * - `prefs.json` is cut down to the theme, the last-backup time and the update rollback floor; the old server address
 *   and every per-origin record go with [PreCutoverStore.SAVED_SESSIONS].
 * - A file that cannot be deleted (Windows holds it open) makes its store answer false: core then reports the store
 *   as left ([io.silencelen.andvari.core.app.OldDataLeft]) and the app starts nothing new beside it.
 */
class DesktopOldStores(
    private val root: File,
    private val log: (String) -> Unit = {},
    private val move: OldFileMove = OldQueue.renameOrCopy,
) : PreCutoverStores {
    private val ns = File(root, "ns")

    /** The offline copy this run moved aside, or null; set once, by the pass whose move worked. */
    @Volatile
    var kept: OldQueueKept? = null
        private set

    override fun wipe(store: PreCutoverStore): Boolean = runCatching {
        when (store) {
            PreCutoverStore.OFFLINE_CACHE -> offlineCache()
            PreCutoverStore.SAVED_SESSIONS ->
                deleteAll(listOf(File(root, "session.json"), File(root, "pending-server.json"), File(root, "account-keys.json")) + namespaced { it.name == "account-keys.json" }) &&
                    cutDownPrefs()
            PreCutoverStore.TRUST_RECORDS ->
                // The old device state held the trust records too (with the personal wrap, below).
                deleteAll(namespaced { it.name == "self-identity-pub" || it.name == "device-state.json" } + selfIdentityByEmail()) && pruneEmpty()
            // The personal wrap and the pinned personal vault lived in the old device state.
            PreCutoverStore.PERSONAL_WRAP_CACHE -> deleteAll(namespaced { it.name == "device-state.json" })
            PreCutoverStore.QUICK_UNLOCK_KEYS, PreCutoverStore.APP_GROUP_SNAPSHOT_AND_SAVE_QUEUE -> true
        }
    }.getOrDefault(false)

    private fun oldCopy(): List<File> =
        namespaced { it.name.startsWith("vault-") && it.name.contains(".db") } + rootFiles { it.name.startsWith("vault-") && it.name.contains(".db") }

    /**
     * Deleted where every old database is counted and none holds a change the server never took; otherwise moved whole
     * into [OldQueue.KEPT_DIR], never deleted. A database part of whose family already lies there cannot be counted.
     * The files are listed again after the count, so whatever the read left beside a database goes with it.
     */
    private fun offlineCache(): Boolean {
        if (oldCopy().isEmpty()) return true
        val folder = File(root, OldQueue.KEPT_DIR)
        val unsent = OldQueue.unsentIn(oldCopy(), root, folder)
        val files = oldCopy()
        if (unsent == 0) return deleteAll(files)
        if (!OldQueue.keep(files, root, folder, move)) return false
        kept = OldQueueKept(unsent, folder)
        runCatching { log("first start: the earlier version's offline copy was kept, not deleted (unsent changes: ${unsent ?: "could not be counted"}): ${folder.absolutePath}") }
        return true
    }

    // Note N1: every listing below enters plain directories only and every delete goes through [SafeDelete], so a link
    // or a Windows junction planted in `ns/` is removed as itself and nothing is deleted through it.

    /** Files in `ns/<originKey>/<userId>/`, plain directories only; a link where a file was is listed (and goes as itself). */
    private fun namespaced(match: (File) -> Boolean): List<File> =
        SafeDelete.entries(ns).filter(SafeDelete::isRealDir).flatMap { o -> SafeDelete.entries(o).filter(SafeDelete::isRealDir) }
            .flatMap { u -> SafeDelete.entries(u).filter { !SafeDelete.isRealDir(it) && match(it) } }

    private fun rootFiles(match: (File) -> Boolean): List<File> = SafeDelete.entries(root).filter { !SafeDelete.isRealDir(it) && match(it) }

    /** `ns/<originKey>/self-identity-by-email`, whatever it is: a plain directory goes with what is in it, a link as itself. */
    private fun selfIdentityByEmail(): List<File> =
        SafeDelete.entries(ns).filter(SafeDelete::isRealDir).map { File(it, "self-identity-by-email") }.filter(SafeDelete::exists)
            .flatMap { d -> SafeDelete.entries(d) + d }

    private fun deleteAll(files: List<File>): Boolean = files.map { SafeDelete.entry(it, root) }.all { it }

    /**
     * Removes `ns/` directories left empty, and any link found among them (as itself). A directory still holding
     * something is left, and does not fail the wipe.
     */
    private fun pruneEmpty(): Boolean {
        // A link or junction is neither a plain directory nor a plain file: it goes as itself.
        fun planted(f: File) = !SafeDelete.isRealDir(f) && !SafeDelete.isRealFile(f)
        for (o in SafeDelete.entries(ns)) {
            if (planted(o)) SafeDelete.tree(o, root)
            if (!SafeDelete.isRealDir(o)) continue
            for (u in SafeDelete.entries(o)) {
                if (planted(u)) SafeDelete.tree(u, root) else if (SafeDelete.isRealDir(u) && SafeDelete.entries(u).isEmpty()) u.delete()
            }
            if (SafeDelete.entries(o).isEmpty()) o.delete()
        }
        if (SafeDelete.isRealDir(ns) && SafeDelete.entries(ns).isEmpty()) ns.delete()
        return true
    }

    /** `prefs.json` keeps only [KEPT_PREFS]; anything else in it (the server address, per-origin records) goes. */
    private fun cutDownPrefs(): Boolean {
        val f = File(root, "prefs.json")
        if (!f.exists()) return true
        val json = Json { ignoreUnknownKeys = true }
        val old = runCatching { json.parseToJsonElement(f.readText()).jsonObject }.getOrNull()
        val kept: Map<String, JsonElement> = old?.filterKeys { it in KEPT_PREFS } ?: emptyMap()
        if (old != null && old.keys == kept.keys) return true
        OwnerOnlyFile(f).replace(JsonObject(kept).toString())
        return true
    }

    companion object {
        /**
         * What the old `prefs.json` keeps across the cut-over, and the update check's record of its
         * last verified list (written by this app only, so a wipe that runs again keeps it).
         */
        val KEPT_PREFS = setOf("themeMode", "lastExportAt", "lastAcceptedSeq", "lastUpdateCheckAt", "lastUpdateCheckFrom", "lastUpdateListSignedAt")
    }
}

internal fun posix(dir: File): Boolean = runCatching { Files.getFileStore(dir.toPath()).supportsFileAttributeView("posix") }.getOrDefault(false)

/**
 * Keeps [dir] out of the computer's own backup where the system has a mark for that: on macOS, Time Machine's exclusion
 * attribute, the one `tmutil addexclusion` sets, which stays with the folder. It is written by its exact name through
 * libc's `setxattr` ([setXattr]): Java's own user-attribute view puts `user.` before every name, and Time Machine does
 * not read the mark under that name. Windows and Linux have no such mark. True when the mark was written; a failure is
 * logged (the error number or the kind of failure, never the path) and leaves the folder as it was.
 */
internal fun excludeFromBackups(
    dir: File,
    mac: Boolean = System.getProperty("os.name").orEmpty().lowercase().startsWith("mac"),
    log: (String) -> Unit = {},
    setXattr: (path: String, name: String, value: ByteArray) -> Int = ::macSetXattr,
): Boolean {
    if (!mac) return false
    return try {
        val rc = setXattr(dir.absolutePath, TIME_MACHINE_EXCLUDE, timeMachineExcludeValue())
        if (rc != 0) log("the backup exclusion of the state folder was not set: errno ${com.sun.jna.Native.getLastError()}")
        rc == 0
    } catch (e: Throwable) {
        if (e is VirtualMachineError) throw e
        log("the backup exclusion of the state folder was not set: ${e::class.simpleName}")
        false
    }
}

/** macOS libc's `setxattr(path, name, value, size, position, options)`: six arguments, unlike Linux's five. */
private interface MacLibC : com.sun.jna.Library {
    fun setxattr(path: String, name: String, value: ByteArray, size: Long, position: Int, options: Int): Int
}

/** [excludeFromBackups]'s write on macOS: the attribute [name] exactly as given, at position 0, with no options. */
private fun macSetXattr(path: String, name: String, value: ByteArray): Int =
    com.sun.jna.Native.load("c", MacLibC::class.java).setxattr(path, name, value, value.size.toLong(), 0, 0)

/** Time Machine's exclusion attribute. */
internal const val TIME_MACHINE_EXCLUDE = "com.apple.metadata:com_apple_backup_excludeItem"

/** Its value: a binary property list holding the one string `com.apple.backupd`, as `tmutil addexclusion` writes it. */
internal fun timeMachineExcludeValue(): ByteArray {
    val name = "com.apple.backupd".encodeToByteArray()
    val head = "bplist00".encodeToByteArray() + byteArrayOf(0x5F, 0x10, name.size.toByte()) + name
    val offsetTable = byteArrayOf(8)
    // The trailer: six unused bytes, offset size 1, reference size 1, one object, top object 0, offset table's offset.
    val trailer = ByteArray(32)
    trailer[6] = 1
    trailer[7] = 1
    trailer[15] = 1
    trailer[31] = head.size.toByte()
    return head + offsetTable + trailer
}

/** Made `rwx------` on POSIX; Windows relies on the profile's ACL, as the old app did. */
internal fun ownerOnlyDir(dir: File) {
    // Every directory this call creates is made owner-only, not only the last one (`content/<store>` made `content` with
    // the umask's mode); directories that were there already, the person's home among them, are left as they are.
    val created = generateSequence(dir.absoluteFile) { it.parentFile }.takeWhile { !it.exists() }.toList()
    dir.mkdirs()
    if (posix(dir)) (created + dir).distinct().forEach { d -> runCatching { Files.setPosixFilePermissions(d.toPath(), PosixFilePermissions.fromString("rwx------")) } }
}

/** The create-time attribute for an owner-only file in [dir] (`rw-------`), or none where the file system has no POSIX modes. */
internal fun ownerOnlyFileAttrs(dir: File): Array<java.nio.file.attribute.FileAttribute<*>> =
    if (posix(dir)) arrayOf(PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))) else emptyArray()

/** An existing file made `rw-------` on POSIX (one an earlier build, or another library, created readable by others). */
internal fun ownerOnlyFile(f: File) {
    if (f.isFile && posix(f.absoluteFile.parentFile)) runCatching { Files.setPosixFilePermissions(f.toPath(), PosixFilePermissions.fromString("rw-------")) }
}
