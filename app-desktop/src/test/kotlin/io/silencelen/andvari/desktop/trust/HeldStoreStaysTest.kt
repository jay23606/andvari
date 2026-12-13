package io.silencelen.andvari.desktop.trust

import io.silencelen.andvari.core.client.HeldVaultRecord
import io.silencelen.andvari.core.model.Mutation
import io.silencelen.andvari.core.model.WireVault
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The held store a server's rule leaves on this computer (`held-*.db`, the held copies kept sealed apart from the copy it
 * removed) is not the person's copy: "Keep me signed in" switched off, a start with it off and an opening with it off
 * never delete it, and it is written to disk sealed whatever the switch says. Only the account's own ends take it.
 */
class HeldStoreStaysTest {
    private companion object {
        const val USER = "0a0a0a0a-0000-4000-8000-000000000001"
        const val HELD = "held-ns1.db"
    }

    private fun temp(name: String): File = java.nio.file.Files.createTempDirectory("andvari-held-$name").toFile()

    private fun home(root: File) = DesktopHome(root, NoKeyStore, log = {}, keyStorePause = {})

    /** One held copy with one change parked in it. */
    private fun record() = HeldVaultRecord(
        WireVault("v1", "shared", 0, "", 0), null, emptyList(), "removed", false, null, null,
        listOf(Mutation("m1", "put", "i1", "v1", 1L)), Long.MAX_VALUE,
    )

    /** The held store [HELD] of [home], with one held copy in it, made while the switch is on. */
    private fun heldMade(home: DesktopHome) {
        home.cacheFiles.open(HELD, USER).also { it.putHeld(record()) }.close()
        assertTrue(File(home.cacheDir, HELD).exists(), "setup: the held store is on disk")
    }

    @Test
    fun theSwitchOffAndAStartWithItOffKeepTheHeldStore() {
        val root = temp("switch")
        val h = home(root).also { it.setKeepSignIn(true, "acct-1") }
        heldMade(h)
        h.setKeepSignIn(false)
        assertTrue(File(h.cacheDir, HELD).exists(), "the switch going off keeps the held store")
        val again = home(root)
        assertTrue(File(again.cacheDir, HELD).exists(), "a start with the switch off keeps the held store")
        val read = again.cacheFiles.open(HELD, USER)
        val n = read.heldVaults().size
        read.close()
        assertEquals(1, n, "and it reads as it was written")
    }

    @Test
    fun anOpeningWithTheSwitchOffWritesTheHeldStoreToDisk() {
        val root = temp("open")
        val h = home(root).also { it.setKeepSignIn(true, "acct-1") }
        h.setKeepSignIn(false)
        h.cacheFiles.open(HELD, USER).also { it.putHeld(record()) }.close()
        assertTrue(File(h.cacheDir, HELD).exists(), "the held store is written to disk with the switch off")
        val read = h.cacheFiles.open(HELD, USER)
        assertTrue(read.durable, "it is a store that lasts")
        val n = read.heldVaults().size
        read.close()
        assertEquals(1, n, "an opening with the switch off reads it and does not delete it")
        assertTrue(File(h.cacheDir, HELD).exists(), "still there after it is read")
    }
}
