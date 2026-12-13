package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.app.engine.KEPT_KIT_KEY_PREFIX
import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.DeviceStateFile
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.MemoryDeviceState
import java.io.File

/**
 * Where this computer keeps the record of a recovery kit made in Settings, kept for at most a day: apart from the rest of
 * the device state, in a folder that backups and roaming profiles skip. The record is sealed under the account's vault
 * key, which a password change keeps, so a copy of it in a backup would still open with the password of that day.
 *
 * - Windows: `%LOCALAPPDATA%\andvari\held`, the local application data, which a roaming profile does not carry and which
 *   File History and the known folders a sync client takes leave out by default. The folder inherits the profile's
 *   owner-only ACL, as the rest of the app's files do.
 * - Linux and other Unix: `$XDG_CACHE_HOME/andvari/held` (`~/.cache` without it), with a `CACHEDIR.TAG` that backup tools
 *   such as borg, restic and tar honour; desktop backups skip `~/.cache` by default.
 * - macOS: memory only while [MAC_ON_DISK] is off; with it on, `~/Library/Caches/andvari/held` with Time Machine's
 *   exclusion mark ([excludeFromBackups]).
 */
internal object HeldKitPlace {
    /**
     * Off until a run on a real Mac shows `tmutil isexcluded` saying the folder is excluded: until then macOS keeps the
     * record in memory only, and a lock or a close of the app leaves nothing of the kit on disk.
     */
    const val MAC_ON_DISK = false

    /** The tag file of the Cache Directory Tagging specification, and the line it begins with. */
    const val CACHE_DIR_TAG = "CACHEDIR.TAG"
    const val CACHE_DIR_SIGNATURE = "Signature: 8a477f597d28d172789f06886806bc55"

    enum class Os { MAC, WINDOWS, OTHER }

    fun os(name: String): Os = name.lowercase().let {
        when {
            it.startsWith("mac") -> Os.MAC
            it.startsWith("windows") -> Os.WINDOWS
            else -> Os.OTHER
        }
    }

    /** The folder on [os], from its environment [env] and the person's home folder [userHome]; null for memory only. */
    fun folder(os: Os, env: (String) -> String?, userHome: String, macOnDisk: Boolean = MAC_ON_DISK): File? = when (os) {
        Os.WINDOWS -> File(windowsLocal(env, userHome), "held")
        Os.OTHER -> {
            // The base directory rules: a relative value is ignored.
            val cache = env("XDG_CACHE_HOME")?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.isAbsolute } ?: File(userHome, ".cache")
            File(File(cache, "andvari"), "held")
        }
        Os.MAC -> if (macOnDisk) File(File(File(File(userHome, "Library"), "Caches"), "andvari"), "held") else null
    }

    /**
     * The folder for the app's home at [root]: the platform's [folder] for the home at its usual place in [userHome];
     * a home at another root keeps it under that root, so that it shares nothing with the person's own. Null for memory
     * only, wherever the home is.
     */
    fun forHome(
        root: File,
        os: Os = os(System.getProperty("os.name").orEmpty()),
        env: (String) -> String? = System::getenv,
        userHome: String = System.getProperty("user.home").orEmpty(),
        macOnDisk: Boolean = MAC_ON_DISK,
    ): File? {
        val place = folder(os, env, userHome, macOnDisk) ?: return null
        return if (root.absoluteFile == File(userHome, DesktopHome.ROOT_NAME).absoluteFile) place else File(root, "held")
    }

    /** `%LOCALAPPDATA%\andvari` on Windows (`<userHome>\AppData\Local\andvari` without the variable): the app's local folder. */
    private fun windowsLocal(env: (String) -> String?, userHome: String): File {
        val local = env("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let(::File) ?: File(File(userHome, "AppData"), "Local")
        return File(local, "andvari")
    }

    /**
     * The folder of assisted recovery's request record for the app's home at [root]. The record holds the request key and
     * the poll secret, which together pick up the operator's answer and open the account's vault key, so on Windows it
     * lives beside the kit: `%LOCALAPPDATA%\andvari\requests`, the local application data a roaming profile does not
     * carry. Everywhere else, and for a home at another root, it stays in the home's state folder (`<root>/v2`), where
     * every earlier build kept it.
     */
    fun requestFolder(
        root: File,
        os: Os = os(System.getProperty("os.name").orEmpty()),
        env: (String) -> String? = System::getenv,
        userHome: String = System.getProperty("user.home").orEmpty(),
    ): File {
        val atUsualPlace = root.absoluteFile == File(userHome, DesktopHome.ROOT_NAME).absoluteFile
        return if (os == Os.WINDOWS && atUsualPlace) File(windowsLocal(env, userHome), "requests") else File(root, DesktopHome.NEW_DIR)
    }

    /**
     * Made ready before a record is written in [dir]: owner-only, with the mark backups honour: the cache tag on Linux,
     * Time Machine's mark ([mark]) on macOS. A mark that cannot be set leaves the folder as it is.
     */
    fun prepare(dir: File, os: Os, mark: (File) -> Boolean = { excludeFromBackups(it, mac = true) }) {
        ownerOnlyDir(dir)
        when (os) {
            Os.OTHER -> {
                val tag = File(dir, CACHE_DIR_TAG)
                if (runCatching { tag.readText().startsWith(CACHE_DIR_SIGNATURE) }.getOrDefault(false)) return
                runCatching { replaceOwnerOnly(tag, (CACHE_DIR_SIGNATURE + "\n").encodeToByteArray()) }
            }
            Os.MAC -> mark(dir)
            Os.WINDOWS -> Unit
        }
    }
}

/** The kept kit's own file in [dir]: the folder is made ready ([HeldKitPlace.prepare]) before each write. */
internal class HeldKitFile(private val dir: File, private val os: HeldKitPlace.Os) : DeviceStateFile {
    private val file = OwnerOnlyFile(File(dir, JsonDeviceState.FILE_NAME))

    override fun read(): String? = file.read()

    override fun replace(text: String) {
        HeldKitPlace.prepare(dir, os)
        file.replace(text)
    }
}

/**
 * The engine's device state with the kept kit's record apart: every key that starts with [KEPT_KIT_KEY_PREFIX] is read and
 * written in [held], every other one in [main]. A record an earlier build left in [main] is removed when this is made (at
 * the start of the app), not carried over: the kit is made again.
 */
internal class HeldKitApartState(private val main: DeviceState, private val held: DeviceState) : DeviceState {
    init {
        runCatching { main.keys()?.filter(::isHeld)?.forEach { main.set(it, null) } }
    }

    private fun isHeld(key: String) = key.startsWith(KEPT_KIT_KEY_PREFIX)

    private fun of(key: String): DeviceState = if (isHeld(key)) held else main

    override fun get(key: String): String? = of(key).get(key)

    override fun set(key: String, value: String?) = of(key).set(key, value)

    override fun keys(): Set<String>? {
        val m = main.keys() ?: return null
        val h = held.keys() ?: return null
        return m.filterNot(::isHeld).toSet() + h.filter(::isHeld)
    }

    companion object {
        /** Over [main], with the record in [heldDir] on [os], or in memory only where there is none. */
        fun over(main: DeviceState, heldDir: File?, os: HeldKitPlace.Os): HeldKitApartState =
            HeldKitApartState(main, heldDir?.let { JsonDeviceState(HeldKitFile(it, os)) } ?: MemoryDeviceState())
    }
}
