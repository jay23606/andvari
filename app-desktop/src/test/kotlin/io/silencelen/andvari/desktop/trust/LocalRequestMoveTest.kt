package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * A request every earlier build left in the roaming part of the profile is moved at a start: the new copy is written
 * under LOCALAPPDATA first, then the old one is removed, so there is no moment with neither. A start cut short at any
 * step leaves at least one readable copy, and the next start leaves exactly one, the local one. The check runs at every
 * start, since a roaming profile can bring the old file back from the server.
 */
class LocalRequestMoveTest {
    @Test
    fun aRequestAnEarlierBuildLeftInTheRoamingPartIsMovedAtTheFirstStart() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(11)
            b.earlierBuildLeft(r)
            val home = b.start()
            assertEquals(r.record(), b.store(home).get(r.key), "the request is still there for the person")
            b.assertOneCopyUnder(r, File(b.localAppData, "andvari"), "after the first start")
            assertFalse(b.oldFile.exists(), "the old copy is removed")
            b.assertRoamingHoldsNoRequest(r, at = "after the first start")

            assertEquals(r.record(), b.store(b.start()).get(r.key))
            b.assertOneCopyUnder(r, File(b.localAppData, "andvari"), "after the next start")
            b.assertRoamingHoldsNoRequest(r, at = "after the next start")
        }
    }

    @Test
    fun aStartCutShortAfterTheNewCopyWasWrittenEndsWithOneCopyTheNewOne() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(12)
            val hold = r.createdAt + 7 * 86_400_000L
            // The new copy, written by the app (it holds the later state: the hold's end)...
            b.store(b.start()).set(r.key, r.record(hold))
            val newCopy = b.assertOneCopyUnder(r, b.localAppData, "the new copy")
            // ...and the old one still there: the start stopped before removing it, or the profile brought it back.
            b.earlierBuildLeft(r)
            assertEquals(2, b.liveCopies(r).size, "the rig: two copies before the start")

            val home = b.start()
            assertEquals(r.record(hold), b.store(home).get(r.key), "the new copy wins: it was written from the old one, or after it")
            assertEquals(newCopy.canonicalFile, b.assertOneCopyUnder(r, b.localAppData, "after the start").canonicalFile)
            assertFalse(b.oldFile.exists(), "the old copy is removed")
            b.assertRoamingHoldsNoRequest(r, at = "after the start")

            assertEquals(r.record(hold), b.store(b.start()).get(r.key))
            b.assertOneCopyUnder(r, b.localAppData, "after the next start")
        }
    }

    @Test
    fun aStartCutShortWhileTheNewCopyWasBeingWrittenKeepsTheOldOneAndTheNextStartMovesIt() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(13)
            val newFile = b.newPlace()
            val planted = b.earlierBuildLeft(r)
            // What a write cut short leaves beside the new place: part of a file, never renamed into place.
            newFile.parentFile.mkdirs()
            val half = planted.copyOf(planted.size / 2)
            File(newFile.parentFile, newFile.name + ".cut.tmp").writeBytes(half)

            val home = b.start()
            assertEquals(r.record(), b.store(home).get(r.key), "the request is read")
            b.assertOneCopyUnder(r, b.localAppData, "after the start")
            assertFalse(b.oldFile.exists(), "the old copy is removed once the new one stands")
            b.assertRoamingHoldsNoRequest(r, at = "after the start")
        }
    }

    @Test
    fun aLocalFolderThatCannotBeMadeLeavesTheOldCopyAsItWasAndTheNextStartMovesIt() {
        LocalRequestBed().use { b ->
            val r = KeptRequest(14)
            val newFile = b.newPlace()
            val planted = b.earlierBuildLeft(r)
            // A file where the local folder must be: nothing can be written there, whoever runs the app.
            val top = File(b.localAppData, newFile.relativeTo(b.localAppData).path.substringBefore(File.separatorChar))
            assertTrue(top != newFile, "the rig: the request store's file is in a folder of its own under LOCALAPPDATA")
            top.writeText("not a folder")

            b.start()
            assertTrue(b.oldFile.isFile, "the old copy stays while no new one could be written")
            assertTrue(planted.contentEquals(b.oldFile.readBytes()), "and stays as it was")
            assertEquals(listOf(b.oldFile.canonicalFile), b.liveCopies(r).map { it.canonicalFile }, "and no other copy was made")

            top.delete()
            val home = b.start()
            assertEquals(r.record(), b.store(home).get(r.key))
            b.assertOneCopyUnder(r, b.localAppData, "the next start")
            assertFalse(b.oldFile.exists())
            b.assertRoamingHoldsNoRequest(r, at = "the next start")
        }
    }

    @Test
    fun aKeyStoreThatDoesNotAnswerAtTheStartLosesNothingAndTheNextStartMovesIt() {
        val keys = TestKeyStore(KeyStoreKind.WINDOWS_DPAPI)
        LocalRequestBed(keys).use { b ->
            val r = KeptRequest(15)
            val planted = b.earlierBuildLeft(r)
            keys.refuse = true
            b.start()
            assertTrue(
                b.files(b.base).any { it.readBytes().contentEquals(planted) },
                "the earlier file's bytes are still on this computer, at the old place or the new",
            )
            assertTrue(b.files(b.userHome).filter { it.name.startsWith("assist-requests") }.size <= 1, "never a second copy in the roaming part")

            keys.refuse = false
            val home = b.start()
            assertEquals(r.record(), b.store(home).get(r.key))
            b.assertOneCopyUnder(r, b.localAppData, "the next start, the key store answering")
            assertFalse(b.oldFile.exists())
            b.assertRoamingHoldsNoRequest(r, at = "the next start, the key store answering")
        }
    }
}
