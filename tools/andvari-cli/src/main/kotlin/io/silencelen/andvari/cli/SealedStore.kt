package io.silencelen.andvari.cli

import io.silencelen.andvari.core.client.DeviceStateFile
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFileAttributeView
import java.nio.file.attribute.PosixFilePermissions
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Where this machine keeps the key that seals the secure stores of its homes ([SealedStateFile]): one 32-byte key in a
 * file of its own, [FILE_NAME], in a folder outside every home. A copy of a home (a backup, a synced folder) does not
 * carry it, and the store's own file never holds it. What it does not do: there is no OS key store here, so a copy that
 * takes this folder along with the home opens (a stated limit), and any program of the same user can read the key.
 *
 * The folder is [ENV] when that is set (one folder per machine: a test, or a person who keeps it elsewhere), else
 * `~/.local/state/andvari-cli` (on Windows `~/AppData/Local/andvari-cli`). It is judged as a home is ([HomeGuard]), and a
 * key file that is a link is refused.
 */
internal object MachineKey {
    const val ENV = "ANDVARI_CLI_KEY_DIR"
    const val FILE_NAME = "secure-store.key"
    const val KEY_BYTES = 32
    private val random = SecureRandom()

    fun place(env: (String) -> String?): File = env(ENV)?.takeIf { it.isNotBlank() }?.let(::File) ?: defaultPlace()

    private fun defaultPlace(): File {
        val home = System.getProperty("user.home").orEmpty()
        val windows = System.getProperty("os.name").orEmpty().lowercase().contains("win")
        return if (windows) File(home, "AppData/Local/andvari-cli") else File(home, ".local/state/andvari-cli")
    }

    /**
     * The key kept at [place], or null when there is none. The folder, when it is there, and the key file are judged first
     * as a home is ([HomeGuard]: refused when another user owns them or others can write them, and a key file that is a
     * link is refused); nothing else is made or changed.
     */
    fun read(place: File): ByteArray? {
        if (!Files.exists(place.toPath(), LinkOption.NOFOLLOW_LINKS)) return null
        return readJudged(HomeGuard.prepare(place), place)
    }

    /**
     * The key kept at [place], or null when there is none, read as it is (nothing judged, made or changed). A key file that
     * is a link is refused all the same, and never followed.
     */
    fun readUnjudged(place: File): ByteArray? {
        val f = File(place, FILE_NAME).toPath()
        val attrs = try {
            Files.readAttributes(f, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
        } catch (e: java.io.IOException) {
            return null
        }
        if (attrs.isSymbolicLink) throw HomeGuard.linkRefused(f.toString())
        return if (attrs.isRegularFile) readNoFollow(f, f.toString()) else null
    }

    /**
     * The key file in the real key folder [folder] that [HomeGuard.prepare] judged (named under [place], as the person gave
     * it), judged ([HomeGuard.judgeFile]) and read; null when there is none.
     */
    private fun readJudged(folder: Path, place: File): ByteArray? {
        if (!Files.isDirectory(folder)) return null
        val named = File(place, FILE_NAME).path
        val f = folder.resolve(FILE_NAME)
        return if (HomeGuard.judgeFile(f, named)) readNoFollow(f, named) else null
    }

    /**
     * The key at [f], read through a handle opened without following a link: one put at its name since it was judged is
     * refused with [KEY_FILE_IS_A_LINK] naming [named], never read through. The system's refusal of that open is not always
     * a [java.nio.file.FileSystemException] (for a link the JDK throws a plain IOException), so any failed open is told
     * apart by what is at [f] then, read without following a link: a link is refused with that line, anything else is
     * thrown as it is.
     */
    internal fun readNoFollow(f: Path, named: String): ByteArray? {
        val ch = try {
            Files.newByteChannel(f, setOf(StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS))
        } catch (e: NoSuchFileException) {
            return null
        } catch (e: java.io.IOException) {
            if (Files.isSymbolicLink(f)) throw HomeGuard.linkRefused(named)
            throw e
        }
        val buf = java.nio.ByteBuffer.allocate(KEY_BYTES + 1)
        ch.use { while (buf.hasRemaining() && it.read(buf) >= 0) continue }
        val key = buf.array().copyOf(buf.position())
        buf.array().fill(0)
        if (key.size != KEY_BYTES) {
            key.fill(0)
            throw CliError(fill(SECURE_STORE_KEY_DAMAGED, named))
        }
        return key
    }

    /**
     * A key file at [place] that is a link refused ([HomeGuard.linkRefused]), looked at without following a link at its
     * name; nothing is read, made or changed. A command checks this before it makes a home that is not there yet, so that
     * refusal leaves nothing made.
     */
    fun refuseLink(place: File) {
        val f = File(place, FILE_NAME)
        if (Files.isSymbolicLink(f.toPath())) throw HomeGuard.linkRefused(f.path)
    }

    /**
     * The key folder [place] made ready, and its key file judged, before a command sends anything: made owner-only when it
     * is not there, else judged as a home is ([HomeGuard]); a refusal stops the command before any request leaves. Returns
     * the real folder it judged.
     */
    fun ready(place: File): Path {
        val folder = HomeGuard.prepare(place)
        if (Files.isDirectory(folder)) HomeGuard.judgeFile(folder.resolve(FILE_NAME), File(place, FILE_NAME).path)
        return folder
    }

    /**
     * The key kept at [place], made first when there is none: owner-only from the call that creates it, written whole to a
     * temporary file and linked in at its name in one step, so two runs that make one at once both end with the one that
     * stands. The folder and the key file are judged first ([ready]), and the key is made and read only in the real folder
     * that was judged.
     */
    fun readOrMake(place: File): ByteArray {
        val dir = ready(place)
        readJudged(dir, place)?.let { return it }
        val posix = runCatching { Files.getFileStore(dir).supportsFileAttributeView("posix") }.getOrDefault(false)
        val tmp = if (posix) {
            Files.createTempFile(dir, ".$FILE_NAME.", ".part", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")))
        } else {
            Files.createTempFile(dir, ".$FILE_NAME.", ".part").also { p ->
                val t = p.toFile()
                t.setReadable(false, false); t.setReadable(true, true); t.setWritable(false, false); t.setWritable(true, true)
            }
        }
        val key = ByteArray(KEY_BYTES).also { random.nextBytes(it) }
        try {
            java.nio.channels.FileChannel.open(tmp, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING).use { ch ->
                val buf = java.nio.ByteBuffer.wrap(key)
                while (buf.hasRemaining()) ch.write(buf)
                ch.force(true)
            }
            val target = dir.resolve(FILE_NAME)
            try {
                Files.createLink(target, tmp)
            } catch (e: FileAlreadyExistsException) {
                // Another run made one first: that one stands.
            } catch (e: UnsupportedOperationException) {
                runCatching { Files.move(tmp, target) }
            } catch (e: java.nio.file.FileSystemException) {
                runCatching { Files.move(tmp, target) }
            }
        } finally {
            key.fill(0)
            runCatching { Files.deleteIfExists(tmp) }
        }
        return readJudged(dir, place) ?: throw CliError(fill(SECURE_STORE_KEY_DAMAGED, File(place, FILE_NAME).path))
    }
}

/**
 * The secure store of a home (the saved sessions' tokens, a waiting assisted-recovery request's secret key and poll
 * secret), sealed: the JSON map [io.silencelen.andvari.core.client.JsonDeviceState] keeps is written to [SEALED_NAME] only
 * as AES-256-GCM under this machine's key ([MachineKey]), never as plain text, and never with the key. The file is
 * `{"andvari.cli.seal":"1","nonce":...,"sealed":...}`, replaced whole through [OwnerOnlyFile].
 *
 * A store from before the seal (the plain [PLAIN_NAME]) is read once, at the first read: its records are sealed (over
 * those of a sealed store already there) and the plain file is removed.
 *
 * A store that cannot be opened here (no key, a key that does not open it, or a plain store that does not parse) stops
 * the command with [SECURE_STORE_UNOPENABLE], whose way out is a new sign-in. A sign-in ([startOver]) therefore reads such
 * a store as empty, and its first write replaces it: the sealed file is sealed anew under this machine's key, and a plain
 * store that does not parse is set aside under a name that says it is damaged ([DAMAGED_NAME]) and made owner-only, never
 * deleted. A plain store that parses is never removed before its records are sealed, and nothing of a store is ever
 * printed.
 */
internal class SealedStateFile(private val home: File, private val keyPlace: File, private val startOver: Boolean = false) : DeviceStateFile {
    private val sealed = OwnerOnlyFile(File(home, SEALED_NAME))
    private val plain = File(home, PLAIN_NAME)
    private var key: ByteArray? = null

    override fun read(): String? {
        if (plain.isFile) {
            val records = plainRecords()
            if (records != null) sealPlain(records)
            else if (startOver) setAsideDamaged()
            else throw CliError(fill(SECURE_STORE_UNOPENABLE, plain.path, File(keyPlace, MachineKey.FILE_NAME).path))
        }
        val text = sealed.read() ?: return null
        val k = key ?: MachineKey.read(keyPlace)?.also { key = it }
        if (k == null) {
            if (startOver) return null
            throw unopenable()
        }
        return try {
            open(text, k)
        } catch (e: IllegalStateException) {
            if (startOver) null else throw unopenable()
        }
    }

    override fun replace(text: String) {
        val k = key ?: MachineKey.readOrMake(keyPlace).also { key = it }
        sealed.replace(seal(text, k))
        // A sign-in that started over: a plain store that did not parse (come since the read) is set aside, never deleted.
        if (startOver && plain.isFile && plainRecords() == null) setAsideDamaged()
    }

    /**
     * A sign-in that starts over, at a plain store of an earlier build that does not parse: the file is moved aside, under a
     * name that says it is damaged ([DAMAGED_NAME], numbered when that is taken), never deleted and never read again, so
     * the sign-in goes on and the commands after it are not stopped by it.
     */
    private fun setAsideDamaged() {
        var n = 1
        while (true) {
            val aside = File(home, if (n == 1) DAMAGED_NAME else "$DAMAGED_NAME-$n").toPath()
            try {
                Files.move(plain.toPath(), aside)
            } catch (e: FileAlreadyExistsException) {
                n++
                continue
            }
            ownerOnly(aside)
            return
        }
    }

    /**
     * The file set aside at [p] made owner-only (rw-------), through a handle opened without following a link: a plain
     * store that was a link is moved as a link and left as it is, and nothing it leads to is changed. When the change
     * cannot be made, the file stays as it was, in the owner-only home.
     */
    private fun ownerOnly(p: Path) {
        if (Files.isSymbolicLink(p)) return
        runCatching {
            Files.getFileAttributeView(p, PosixFileAttributeView::class.java, LinkOption.NOFOLLOW_LINKS)
                ?.setPermissions(PosixFilePermissions.fromString("rw-------"))
        }
    }

    private fun unopenable() = CliError(fill(SECURE_STORE_UNOPENABLE, File(home, SEALED_NAME).path, File(keyPlace, MachineKey.FILE_NAME).path))

    /** The records of the plain store of an earlier build, or null when it does not parse. */
    private fun plainRecords(): Map<String, String>? = runCatching { json.decodeFromString(codec, plain.readText()) }.getOrNull()

    /** The plain store of an earlier build ([records]), sealed and removed. */
    private fun sealPlain(records: Map<String, String>) {
        val k = key ?: MachineKey.readOrMake(keyPlace).also { key = it }
        val kept = sealed.read()?.let { s ->
            runCatching { json.decodeFromString(codec, open(s, k)) }.getOrNull() ?: if (startOver) emptyMap() else throw unopenable()
        }.orEmpty()
        sealed.replace(seal(json.encodeToString(codec, kept + records), k))
        Files.delete(plain.toPath())
    }

    companion object {
        const val SEALED_NAME = "secure-state.sealed"
        const val PLAIN_NAME = "secure-state.json"
        const val DAMAGED_NAME = "secure-state.json.damaged"
        private const val MARK = "andvari.cli.seal"
        private const val VERSION = "1"
        private val AAD = "andvari-cli secure store $VERSION".encodeToByteArray()
        private val json = Json { ignoreUnknownKeys = true }
        private val codec = MapSerializer(String.serializer(), String.serializer())
        private val random = SecureRandom()
        private val b64 = Base64.getUrlEncoder().withoutPadding()
        private val unb64 = Base64.getUrlDecoder()

        fun seal(text: String, key: ByteArray): String {
            val nonce = ByteArray(12).also { random.nextBytes(it) }
            val bytes = text.encodeToByteArray()
            try {
                val out = cipher(Cipher.ENCRYPT_MODE, key, nonce).doFinal(bytes)
                return json.encodeToString(codec, linkedMapOf(MARK to VERSION, "nonce" to b64.encodeToString(nonce), "sealed" to b64.encodeToString(out)))
            } finally {
                bytes.fill(0)
            }
        }

        /** The text [text] seals; throws when it is not a sealed store of this version or does not open under [key]. */
        fun open(text: String, key: ByteArray): String {
            val m = runCatching { json.decodeFromString(codec, text) }.getOrNull()
            if (m == null || m[MARK] != VERSION) throw IllegalStateException("the sealed store is not of a known form")
            val nonce = m["nonce"]?.let { runCatching { unb64.decode(it) }.getOrNull() } ?: throw IllegalStateException("the sealed store has no nonce")
            val body = m["sealed"]?.let { runCatching { unb64.decode(it) }.getOrNull() } ?: throw IllegalStateException("the sealed store has no sealed part")
            val plainBytes = try {
                cipher(Cipher.DECRYPT_MODE, key, nonce).doFinal(body)
            } catch (e: Exception) {
                throw IllegalStateException("the sealed store does not open with this machine's key")
            }
            try {
                return plainBytes.decodeToString()
            } finally {
                plainBytes.fill(0)
            }
        }

        private fun cipher(mode: Int, key: ByteArray, nonce: ByteArray): Cipher {
            require(key.size == MachineKey.KEY_BYTES) { "a key of the wrong size" }
            return Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
                updateAAD(AAD)
            }
        }

        /**
         * The records of [home]'s secure store as the tool opens them on the machine whose environment is [env]: from the
         * sealed file with that machine's key (throws when there is no key, or it does not open), else from a plain store of
         * an earlier build. Nothing is made, sealed or removed.
         */
        fun records(home: File, env: (String) -> String?): Map<String, String> {
            val s = File(home, SEALED_NAME)
            if (s.isFile) {
                val key = MachineKey.readUnjudged(MachineKey.place(env)) ?: throw IllegalStateException("no key on this machine")
                try {
                    return json.decodeFromString(codec, open(s.readText(), key))
                } finally {
                    key.fill(0)
                }
            }
            val p = File(home, PLAIN_NAME)
            return if (p.isFile) json.decodeFromString(codec, p.readText()) else emptyMap()
        }
    }
}

/**
 * The secure store cannot be opened on this machine: its key is not at the key place, or does not open it.
 * `{0}` the store's file, `{1}` the key's file.
 */
const val SECURE_STORE_UNOPENABLE = "the saved sign-in in {0} can't be opened with this computer's key in {1}. Sign in again with `andvari-cli sign-in`."

/** The key file at the key place is not a key. `{0}` the key's file. */
const val SECURE_STORE_KEY_DAMAGED = "the key file {0} is damaged, so the saved sign-in can't be opened. Delete {0}, then sign in again with `andvari-cli sign-in`. Your account and vault on the server aren't affected."
