package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.DeviceState
import io.silencelen.andvari.core.client.DeviceStateFile
import io.silencelen.andvari.core.client.JsonDeviceState
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One assisted-recovery request as the engine keeps it: a record under its origin's key, holding the request key
 * ([rSec]) and the poll secret ([pollSecret]). The values are made here at run time, distinct for each [n].
 */
internal class KeptRequest(n: Int, val origin: String = "https://h.example", val email: String = "alice@example.com") {
    val requestId: String = hexOf(16, n * 4 + 1)
    val rPub: String = hexOf(32, n * 4 + 2)
    val rSec: String = hexOf(32, n * 4 + 3)
    val pollSecret: String = hexOf(32, n * 4 + 4)
    val createdAt: Long = 1_700_000_000_000L + n

    /** The engine's key for this request's record. */
    val key: String get() = "ovh.assist|$origin"

    /** What only this request's record holds: a file holding either holds the request. */
    val secrets: List<String> get() = listOf(rSec, pollSecret)

    /** The record, before its code was checked ([holdEndsAt] null) or after (the hold's end set). */
    fun record(holdEndsAt: Long? = null): String = buildString {
        append("{\"origin\":\"").append(origin)
        append("\",\"email\":\"").append(email)
        append("\",\"requestId\":\"").append(requestId)
        append("\",\"rPub\":\"").append(rPub)
        append("\",\"rSec\":\"").append(rSec)
        append("\",\"pollSecret\":\"").append(pollSecret)
        append("\",\"createdAt\":").append(createdAt)
        if (holdEndsAt != null) append(",\"holdEndsAt\":").append(holdEndsAt)
        append("}")
    }

    private companion object {
        fun hexOf(size: Int, seed: Int): String =
            ByteArray(size) { ((it * 37 + seed * 101 + 7) and 0xff).toByte() }.joinToString("") { "%02x".format(it) }
    }
}

/**
 * A computer with one person's profile: [userHome] is the profile a roaming setup copies to the server (everything in it
 * but `AppData\Local`), [localAppData] is LOCALAPPDATA, set apart from it in this rig so that "under LOCALAPPDATA" and
 * "in the roaming part" never overlap. One key store for the whole life of the computer ([keyStore]), as the system's.
 */
internal class LocalRequestBed(val keyStore: OsKeyStore = TestKeyStore(KeyStoreKind.WINDOWS_DPAPI)) : AutoCloseable {
    val base: File = Files.createTempDirectory("local-request").toFile()
    val userHome: File = File(base, "profile").apply { mkdirs() }
    val localAppData: File = File(base, "local").apply { mkdirs() }

    /** Where every build so far wrote the request store: under the home's state folder in the profile. */
    val oldFile: File = File(File(File(userHome, DesktopHome.ROOT_NAME), DesktopHome.NEW_DIR), "assist-requests.json")

    /** The profile's own local folder, the one Windows names when LOCALAPPDATA is not set. */
    val profileLocal: File = File(File(userHome, "AppData"), "Local")

    val windowsEnv: Map<String, String>
        get() = mapOf("LOCALAPPDATA" to localAppData.path, "APPDATA" to File(File(userHome, "AppData"), "Roaming").path)

    fun start(os: HeldKitPlace.Os = HeldKitPlace.Os.WINDOWS, env: Map<String, String> = windowsEnv): DesktopHome =
        LocalRequestSeam.homeAtStart(os, userHome, env, keyStore)

    fun store(home: DesktopHome): DeviceState = LocalRequestSeam.requestStore(home)

    override fun close() {
        base.deleteRecursively()
    }

    fun files(dir: File): List<File> = if (!dir.exists()) emptyList() else dir.walkTopDown().filter { it.isFile }.toList()

    /** The text [f] holds as this computer opens it: unwrapped where it is wrapped; null where it is wrapped and does not open. */
    fun opened(f: File): String? {
        val text = runCatching { f.readText() }.getOrNull() ?: return null
        if (!SessionWrap.isWrapped(text)) return text
        return runCatching { SessionWrap.open(text, keyStore).plain }.getOrNull()
    }

    /** Every file of the computer whose opened text holds a secret of [r]: the live copies of its record. */
    fun liveCopies(r: KeptRequest): List<File> = files(base).filter { f -> opened(f)?.let { t -> r.secrets.any { it in t } } == true }

    /** The files of the profile that roam: all of [userHome] but its own local folder. */
    fun roamingFiles(): List<File> = files(userHome).filterNot { it.isUnder(profileLocal) }

    fun where(f: File): String = f.relativeTo(base).path

    /**
     * Nothing in the roaming part of the profile holds the request: no file whose opened text holds a secret of any of
     * [requests], no wrapped file this computer cannot open (it could be one), and no file of the request store's name
     * (a copy set aside or a temporary one included).
     */
    fun assertRoamingHoldsNoRequest(vararg requests: KeptRequest, at: String) {
        for (f in roamingFiles()) {
            val text = opened(f)
            val raw = runCatching { f.readText() }.getOrDefault("")
            assertTrue(text != null || !SessionWrap.isWrapped(raw), "$at: a wrapped file in the roaming part that does not open: ${where(f)}")
            for (r in requests) assertTrue(r.secrets.none { (text ?: raw).contains(it) }, "$at: the request is in the roaming part: ${where(f)}")
            assertTrue(!f.name.startsWith("assist-requests"), "$at: the request store's file is in the roaming part: ${where(f)}")
        }
    }

    /** The one live copy of [r], which must lie under [dir]. */
    fun assertOneCopyUnder(r: KeptRequest, dir: File, at: String): File {
        val copies = liveCopies(r)
        assertEquals(1, copies.size, "$at: one live copy of the request, found ${copies.map(::where)}")
        val f = copies.single()
        assertTrue(f.isUnder(dir), "$at: the request lives under ${where(dir)}, not at ${where(f)}")
        return f
    }

    /** Writes [r]'s record at [oldFile] as every build so far did: the store's map, wrapped by this computer's key store. */
    fun earlierBuildLeft(r: KeptRequest, holdEndsAt: Long? = null): ByteArray {
        val plain = mapText(mapOf(r.key to r.record(holdEndsAt)))
        val key = SessionWrap.newKey()
        val handle = keyStore.keep(key)
        val sealed = SessionWrap.seal(plain, key, keyStore.kind, handle)
        key.fill(0)
        oldFile.parentFile.mkdirs()
        oldFile.writeText(sealed)
        return oldFile.readBytes()
    }

    /**
     * Where the request store writes on Windows, found by writing one request on a computer of its own: the file's path
     * under LOCALAPPDATA. Fails when the write lands anywhere else.
     */
    fun newPlace(): File {
        val rel = LocalRequestBed(TestKeyStore(KeyStoreKind.WINDOWS_DPAPI)).use { scratch ->
            val probe = KeptRequest(99)
            scratch.store(scratch.start()).set(probe.key, probe.record())
            scratch.assertOneCopyUnder(probe, scratch.localAppData, "the request store's place on Windows").relativeTo(scratch.localAppData).path
        }
        return File(localAppData, rel)
    }

    companion object {
        /** The text the store's map takes when it holds [entries]. */
        fun mapText(entries: Map<String, String>): String {
            var held: String? = null
            val map = JsonDeviceState(object : DeviceStateFile {
                override fun read(): String? = held

                override fun replace(text: String) {
                    held = text
                }
            })
            entries.forEach { (k, v) -> map.set(k, v) }
            return held ?: "{}"
        }
    }
}

internal fun File.isUnder(dir: File): Boolean = canonicalFile.toPath().startsWith(dir.canonicalFile.toPath())
