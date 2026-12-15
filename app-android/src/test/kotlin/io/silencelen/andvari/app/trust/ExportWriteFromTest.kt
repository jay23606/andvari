package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.client.BackupSource
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The streamed backup's copy into the picked document ([writeAndCheckFrom]): written once from the app's own file in
 * runs, read back and compared run by run, removed if it differs or the write fails, and a place that would not open is
 * left alone. A backup of more than one run is used, so the runs meet.
 */
class ExportWriteFromTest {
    private class Place {
        var data = ByteArray(0)
        var writes = 0
        var deleted = false
        var corrupt = false
        var failWrite = false

        fun open(): OutputStream = object : ByteArrayOutputStream() {
            override fun write(b: ByteArray, off: Int, len: Int) {
                if (failWrite) throw IOException("disk full")
                super.write(b, off, len)
            }

            override fun close() {
                writes++
                data = toByteArray().also { if (corrupt && it.size > 1_500_000) it[1_500_000] = (it[1_500_000] + 1).toByte() }
            }
        }

        fun readBack(): InputStream = ByteArrayInputStream(data)
    }

    private val bytes = ByteArray(2 * 1024 * 1024 + 333) { (it * 7).toByte() }
    private val source = BackupSource.of(bytes)

    private fun write(p: Place) = writeAndCheckFrom({ p.open() }, { p.readBack() }, { p.deleted = true }, source)

    @Test
    fun aGoodCopyIsWrittenOnceReadBackTheSameAndKept() {
        val p = Place()
        assertEquals(ExportWrite.SAVED, write(p))
        assertEquals(1, p.writes)
        assertTrue(p.data.contentEquals(bytes))
        assertFalse(p.deleted)
    }

    @Test
    fun aCopyThatDiffersIsLongerOrCannotBeReadBackIsRemoved() {
        val p = Place().apply { corrupt = true }
        assertEquals(ExportWrite.DIFFERS, write(p))
        assertTrue(p.deleted)

        val q = Place()
        assertEquals(ExportWrite.DIFFERS, writeAndCheckFrom({ q.open() }, { null }, { q.deleted = true }, source))
        assertTrue(q.deleted)

        val r = Place()
        assertEquals(ExportWrite.DIFFERS, writeAndCheckFrom({ r.open() }, { ByteArrayInputStream(bytes + byteArrayOf(0)) }, { r.deleted = true }, source))
        assertTrue(r.deleted)

        val s = Place()
        assertEquals(ExportWrite.DIFFERS, writeAndCheckFrom({ s.open() }, { ByteArrayInputStream(bytes.copyOf(bytes.size - 1)) }, { s.deleted = true }, source))
        assertTrue(s.deleted)
    }

    @Test
    fun aFailedWriteIsRemoved() {
        val p = Place().apply { failWrite = true }
        assertEquals(ExportWrite.NOT_WRITTEN, write(p))
        assertTrue(p.deleted)
    }

    @Test
    fun aPlaceThatWouldNotOpenIsLeftAlone() {
        var deleted = false
        assertEquals(ExportWrite.NOT_OPENED, writeAndCheckFrom({ null }, { null }, { deleted = true }, source))
        assertEquals(ExportWrite.NOT_OPENED, writeAndCheckFrom({ throw SecurityException("no") }, { null }, { deleted = true }, source))
        assertFalse(deleted)
    }
}
