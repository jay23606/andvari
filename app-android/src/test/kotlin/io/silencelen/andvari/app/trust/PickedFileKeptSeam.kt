package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.ExportView
import io.silencelen.andvari.core.app.content.VaultContent
import java.io.InputStream
import java.io.OutputStream

/**
 * THE seam: the names the fix supplies, and nothing else. Each entry states its MEANING; the fix points each one at
 * product code in one call or one constant, and changes nothing else in these tests.
 *
 * Today the export's two steps live inside the panel's composable lambdas, so there is nothing to call: the bodies
 * marked as today's mirror are transcripts of today's panel over the fake document store. They make the tests red for the
 * reason they will be red on a phone; the fix replaces every such body, and its mark (a guard test checks that).
 */
internal object PickedFileKeptSeam {
    /**
     * MEANING: what tapping the export dialog's main action ("Choose where to save") does in this state, as the product
     * runs it. Every check that needs no file (the passphrases match, the passphrase is strong enough, the formula cells
     * are ticked) comes first; the picker opens through [launch], with the name it suggests, only when they all pass. A
     * main action that is not enabled in this state launches nothing.
     */
    @Suppress("UNUSED_PARAMETER")
    fun choosePlace(c: VaultContent, v: ExportView, ack: Boolean, passphrase: String, confirm: String, launch: (String) -> Unit) {
        exportChoosePlace(v, ack, true, passphrase, confirm, launch)
    }

    /**
     * MEANING: everything the product does once the picker answered [uri], to the end: the file made by the content, the
     * picked document written, checked and kept, or left as it was; with the picked document served by [docs] in place
     * of the content resolver and DocumentsContract. [passphrase] and [confirm] are the two fields as they stand.
     */
    suspend fun afterPick(
        c: VaultContent,
        kind: ExportKind,
        ack: Boolean,
        passphrase: CharArray,
        confirm: CharArray,
        docs: FakeDocuments,
        uri: String,
    ) {
        exportToPicked(c, kind, ack, true, passphrase, confirm, object : PickedDocument {
            override fun holdsBytes(): Boolean? = docs.size(uri)?.let { it > 0 }
            override fun openForWriting(mode: String): OutputStream? = docs.openOutputStream(uri, mode)
            override fun openForReading(): InputStream? = docs.openInputStream(uri)
            override fun name(): String? = null
            override fun removeIfStillEmpty(): Boolean = docs.size(uri) == 0L && docs.deleteDocument(uri)
        })
    }

    /**
     * MEANING: the text of the call, inside the export panel's composable, that is [choosePlace] in product code (the
     * main action's gate).
     */
    const val GATE_CALL: String = "exportChoosePlace("

    /**
     * MEANING: the text of the call, inside the export panel's composable, that is [afterPick] in product code (the
     * picker answer's flow).
     */
    const val AFTER_PICK_CALL: String = "exportToPicked("

    /**
     * MEANING: the product functions (by name) that may remove a document. Each removes only a document that is empty
     * and that the app can show it made in this run (the picker's fresh document, or a sibling it made itself), never
     * one the person picked that held bytes. Today: none is named, so every removal in the app is a finding.
     */
    val MAY_REMOVE_DOCUMENT: Set<String> = setOf("removeIfStillEmpty")
}
