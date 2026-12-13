package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * On Linux and macOS nothing changes: the request store stays in the home's state folder, where every build so far kept
 * it, and a record already there stays as it is and opens. These pass before and after the change.
 */
class LocalRequestOtherSystemsTest {
    private fun stateFolderFile(b: LocalRequestBed) = b.oldFile

    private fun others(b: LocalRequestBed): List<Pair<HeldKitPlace.Os, Map<String, String>>> = listOf(
        HeldKitPlace.Os.OTHER to mapOf("XDG_CACHE_HOME" to File(b.base, "cache").path),
        HeldKitPlace.Os.MAC to emptyMap(),
    )

    @Test
    fun onLinuxAndMacOsANewRequestIsWrittenWhereItAlwaysWas() {
        for (os in listOf(HeldKitPlace.Os.OTHER, HeldKitPlace.Os.MAC)) {
            LocalRequestBed(TestKeyStore(KeyStoreKind.SECRET_SERVICE)).use { b ->
                val env = others(b).first { it.first == os }.second
                val r = KeptRequest(21)
                b.store(b.start(os, env)).set(r.key, r.record())
                val copies = b.liveCopies(r)
                assertEquals(listOf(stateFolderFile(b).canonicalFile), copies.map { it.canonicalFile }, "$os: the state folder, as before")
                assertEquals(r.record(), b.store(b.start(os, env)).get(r.key), "$os: a restart reads it")
            }
        }
    }

    @Test
    fun onLinuxAndMacOsARecordAlreadyThereStaysAsItIsAndOpens() {
        for (os in listOf(HeldKitPlace.Os.OTHER, HeldKitPlace.Os.MAC)) {
            LocalRequestBed(TestKeyStore(KeyStoreKind.SECRET_SERVICE)).use { b ->
                val env = others(b).first { it.first == os }.second
                val r = KeptRequest(22)
                val planted = b.earlierBuildLeft(r)
                val home = b.start(os, env)
                assertTrue(planted.contentEquals(stateFolderFile(b).readBytes()), "$os: the start leaves it as it was")
                assertEquals(r.record(), b.store(home).get(r.key), "$os: and it opens")
                assertEquals(listOf(stateFolderFile(b).canonicalFile), b.liveCopies(r).map { it.canonicalFile }, "$os: nothing moved, nothing copied")
            }
        }
    }
}
