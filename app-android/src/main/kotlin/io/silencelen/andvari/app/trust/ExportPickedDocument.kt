package io.silencelen.andvari.app.trust

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream

/**
 * The one document the person picked in the system's picker for an export: what the export may do with it. Blocking
 * calls: use them off the main thread.
 */
internal interface PickedDocument {
    /** Whether it holds any bytes; null when that cannot be read. */
    fun holdsBytes(): Boolean?

    /** Open it for writing in [mode] ("wt" empties it first); null, or a throw, when it cannot be opened. */
    fun openForWriting(mode: String): OutputStream?

    /** Open it for reading; null, or a throw, when it cannot be opened. */
    fun openForReading(): InputStream?

    /** Its name as the system shows it, or null. */
    fun name(): String?

    /**
     * Remove it, only while it holds no bytes: a document that holds anything is never removed. True only when it is
     * known to be gone.
     */
    fun removeIfStillEmpty(): Boolean

    /**
     * Whether it is still there: true when it is known to be there, false when it is known to be gone, null when that
     * cannot be told. By default it is there when it can be read, and cannot be told otherwise.
     */
    fun stillThere(): Boolean? = runCatching { holdsBytes() }.getOrNull()?.let { true }
}

/** [PickedDocument] over the content resolver and DocumentsContract. */
internal class ResolverPickedDocument(private val context: Context, private val uri: Uri) : PickedDocument {
    private val resolver get() = context.contentResolver

    override fun holdsBytes(): Boolean? = runCatching { resolver.openInputStream(uri)?.use { it.read() != -1 } }.getOrNull()

    override fun openForWriting(mode: String): OutputStream? = resolver.openOutputStream(uri, mode)

    override fun openForReading(): InputStream? = resolver.openInputStream(uri)

    override fun name(): String? = PickedFiles.queriedName(context, uri)

    override fun removeIfStillEmpty(): Boolean {
        if (holdsBytes() != false) return false
        if (runCatching { DocumentsContract.deleteDocument(resolver, uri) }.getOrNull() == true) return true
        // The provider did not say it removed it: it is gone only when it no longer opens at all.
        return stillThere() == false
    }

    override fun stillThere(): Boolean? = try {
        resolver.openInputStream(uri)?.use { true }
    } catch (e: FileNotFoundException) {
        false
    } catch (e: Exception) {
        null
    }
}
