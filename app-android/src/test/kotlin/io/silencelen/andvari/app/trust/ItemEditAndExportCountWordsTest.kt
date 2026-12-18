package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.ExportKind
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The words of the item's Edit button and editing title, of the export's count and of the attached files' tick,
 * through the calls the screens make.
 */
class ItemEditAndExportCountWordsTest {
    private fun src(name: String) = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

    @Test
    fun theButtonSaysEditWithNoKind() {
        assertEquals("Edit", UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown())
        val view = src("VaultItemsScreens.kt").substringAfter("Edit, the main action").substringBefore("DeleteItem(c, d, onBack)")
        assertTrue(view.contains("UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()"), "the button takes its key and no kind")
        assertFalse(view.contains("Placeholder.ITEM_EDIT,"), "no kind goes into the button")
    }

    @Test
    fun theTitleNamesTheKind() {
        assertEquals("Edit login", itemEditorTitle("id", "login").shown())
        assertEquals("Edit note", itemEditorTitle("id", "note").shown())
        assertEquals("Edit card", itemEditorTitle("id", "card").shown())
        assertTrue(src("VaultItemsScreens.kt").contains("PageTopBar(itemEditorTitle(editorOnShow.itemId, editorOnShow.kind))"), "the screen draws the title through the call, in the page bar")
        assertEquals(listOf("login", "card", "note"), EDITOR_KINDS)
    }

    @Test
    fun theCountHasAFormForOne() {
        assertEquals("10 items in this export", exportCountWords(10).shown())
        assertEquals("2 items in this export", exportCountWords(2).shown())
        assertEquals("0 items in this export", exportCountWords(0).shown())
        assertEquals("1 item in this export", exportCountWords(1).shown())
        assertTrue(src("VaultTransferScreens.kt").contains("Say(exportCountWords(v.count))"))
    }

    @Test
    fun theFilesTickSaysTheSize() {
        assertEquals("Include attached files (0 B)", UiText.ph(Placeholder.EXPORT_FILES, sizeText(0)).shown())
        assertEquals("Include attached files (3 B)", UiText.ph(Placeholder.EXPORT_FILES, sizeText(3)).shown())
        assertEquals("Include attached files (2 KB)", UiText.ph(Placeholder.EXPORT_FILES, sizeText(1025)).shown())
        assertTrue(src("VaultTransferScreens.kt").contains("Say(Placeholder.EXPORT_FILES, sizeText(v.attachmentBytesAll))"))
    }

    @Test
    fun theCountAsTheExportViewShowsIt() {
        for ((n, line) in listOf(0 to "0 items in this export", 1 to "1 item in this export", 2 to "2 items in this export")) {
            val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LOCKED)
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L })
            m.onSnapshot(api.snapshot)
            m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            m.onSnapshot(api.snapshot)
            val fake = assertNotNull(api.fakeContent)
            repeat(n) { fake.seedLogin(FakeVaultContent.PERSONAL_VAULT_ID, "Bank $it", "me", "pw", "https://bank$it.example") }
            val c = assertNotNull(m.content.value)
            assertEquals(ActionResult.Ok, runBlocking { c.openExport(ExportKind.CSV) })
            val v = assertNotNull(c.state.exporting)
            assertEquals(n, v.count)
            assertEquals(line, exportCountWords(v.count).shown())
        }
    }
}
