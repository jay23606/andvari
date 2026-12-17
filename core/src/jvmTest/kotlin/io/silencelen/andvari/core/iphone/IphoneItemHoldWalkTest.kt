package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.content.ContentState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import java.util.IdentityHashMap
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The item editors' holds and the model keep no text the person typed, and the generated password only until the
 * field's next ask: proven by walking their fields by reflection, never by their text form.
 */
class IphoneItemHoldWalkTest {
    /** The fake, holding its content's login saves unanswered while [holding]. */
    private class Holding(val fake: FakeAppApi) : AppApi by fake {
        var holding = false
        private var gate: CompletableDeferred<Unit>? = null
        private var handed: Content? = null

        fun release() {
            val g = assertNotNull(gate, "the bed: a save is held")
            gate = null
            g.complete(Unit)
        }

        inner class Content(val inner: VaultContent) : VaultContent by inner {
            override suspend fun saveLogin(itemId: String?, input: LoginInput, vaultId: String?): ActionResult {
                if (holding) CompletableDeferred<Unit>().also { gate = it }.await()
                return inner.saveLogin(itemId, input, vaultId)
            }
        }

        override val content: VaultContent?
            get() {
                val c = fake.content ?: return null
                val h = handed
                return if (h != null && h.inner === c) h else Content(c).also { handed = it }
            }
    }

    /**
     * One walk over the fields of a root, by reflection, with bounds: the engine's side (the app, the content and its
     * state) and the running coroutines are not walked; a walk that met its bound on objects says so in [cut].
     */
    private class Walk(val words: Set<String>, val bytes: List<ByteArray> = emptyList()) {
        private val seen = IdentityHashMap<Any, Boolean>()
        val reached = HashSet<String>()
        var cut = false

        fun find(root: Any?): String? = walk(root, 0, "root")

        private fun skipped(o: Any): Boolean =
            o is AppApi || o is VaultContent || o is ContentState || o is CoroutineScope || o is Job || o is CoroutineContext || o is Continuation<*>

        private fun walk(o: Any?, depth: Int, path: String): String? {
            if (o == null || depth > 16) return null
            if (seen.size > LIMIT) {
                cut = true
                return null
            }
            if (o is String) return if (o in words) "$path (a text)" else null
            if (o is ByteArray) return if (bytes.any { it.contentEquals(o) }) "$path (a file's bytes)" else null
            if (o is Number || o is Boolean || o is Enum<*> || skipped(o)) return null
            if (seen.put(o, true) != null) return null
            reached += o.javaClass.name
            if (o is Map<*, *>) {
                for ((k, v) in o) {
                    walk(k, depth + 1, "$path[k]")?.let { return it }
                    walk(v, depth + 1, "$path[v]")?.let { return it }
                }
                return null
            }
            if (o is Collection<*>) {
                for (e in o) walk(e, depth + 1, "$path[e]")?.let { return it }
                return null
            }
            if (o is Array<*>) {
                for (e in o) walk(e, depth + 1, "$path[a]")?.let { return it }
                return null
            }
            if (o is AtomicReference<*>) return walk(o.get(), depth + 1, "$path.get")
            if (o.javaClass.name.startsWith("java.")) return null
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")?.let { return it }
                }
                c = c.superclass
            }
            return null
        }
    }

    private class Bed {
        val crashes = Crashes()
        val api = Holding(fake(FakeScene.VAULTS))
        val m: IphoneTrustModel = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val login: String = assertNotNull(api.fake.fakeContent).seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", login = LoginData("w9-user", STORED, listOf("https://w9.example"))),
        )

        init {
            m.onSnapshot(api.snapshot)
        }

        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        fun row(id: String): IphoneRow = rows().single { it.id == id }
        fun tap(id: String) = assertIs<IphoneRow.Press>(row(id), id).tap.press(emptyMap())

        /** A login's editor, the existing login's or a new one's: its id's root. */
        fun editor(existing: Boolean): String = if (existing) {
            if (m.itemOnShow.value != null) m.closeItem()
            assertIs<IphoneRow.Many>(row(IphoneVaultRows.ITEMS)).entries.single { it.id == login }.tap.press(emptyMap())
            tap("vault.item.edit.$login")
            "vault.item.edit." + assertNotNull(m.itemOnShow.value?.editor).number
        } else {
            if (m.itemOnShow.value != null) m.closeItem()
            tap("vault.new.login")
            "vault.item.new." + assertNotNull(m.addingItem).number
        }

        fun hold(existing: Boolean): Any = assertNotNull(if (existing) m.itemOnShow.value?.editor else m.addingItem, "the bed: the editor stands")
        fun held(existing: Boolean): String? = if (existing) m.itemOnShow.value?.editor?.generated?.text else m.addingItem?.generated?.text
        fun gen(id: String, typed: String) = assertIs<IphoneRow.Press>(row("$id.generate")).tap.press(mapOf("$id.password" to typed))
        fun start(id: String): String? = assertNotNull(assertIs<IphoneRow.Input>(row("$id.password")).start).start()

        fun save(id: String, name: String, given: Map<String, String>) {
            val p = assertIs<IphoneRow.Press>(row("$id.save"))
            val typed = LinkedHashMap<String, String>()
            for (f in p.mayBeEmpty) typed[f] = ""
            for ((ending, text) in given) typed["$id.$ending"] = text
            typed["$id.name"] = name
            p.tap.press(typed)
        }

        fun leave(id: String) {
            assertIs<IphoneRow.Back>(row("$id.back")).tap.press(emptyMap())
            assertIs<IphoneRow.Ask>(row("$id.leave.ask")).yes.tap.press(emptyMap())
        }

        /** No walk of the model meets one of [words]; the walk was not cut short. */
        fun modelKeepsNone(words: Set<String>, what: String) {
            val w = Walk(words)
            assertNull(w.find(m), "$what: the model")
            assertFalse(w.cut, "$what: the walk was not cut short")
        }
    }

    private companion object {
        const val LIMIT = 200_000
        const val STORED = "w9-stored-Word"
        const val TYPED_TEXT = "w9-typed-text"
        val TYPED = mapOf(
            "username" to "w9-user-typed",
            "password" to " w9 typed pass ",
            "address" to "https://w9-typed.example/in",
            "totp" to "JBSWY3DPEHPK3PXP",
            "notes" to "w9 first line\nsecond line",
        )
        const val NAME = "Walked w9"
        val FILE = "w9 the bytes of a file".encodeToByteArray()
    }

    /** Attack: the model, the page on show or its rows keeping the bytes of a file saved from the page. */
    @Test
    fun aSavedFileLeavesNoBytesInTheModelOrTheRows() {
        val b = Bed()
        val file = assertNotNull(b.api.fake.fakeContent).seedAttachment(b.login, "w9.txt", FILE)
        b.m.onSnapshot(b.api.snapshot)
        assertIs<IphoneRow.Many>(b.row(IphoneVaultRows.ITEMS)).entries.single { it.id == b.login }.tap.press(emptyMap())
        b.tap("vault.item.file.$file.save")
        val handed = assertNotNull(b.screens.rows.takeFile(), "the bed: the file was handed")
        assertTrue(handed.bytes.contentEquals(FILE), "the bed: its bytes")
        val w = Walk(emptySet(), listOf(FILE))
        assertNull(w.find(b.m), "the model")
        assertNull(w.find(b.m.itemOnShow.value), "the page on show")
        assertNull(w.find(b.rows()), "the rows")
        assertFalse(w.cut, "the walk was not cut short")
        assertTrue(w.reached.contains(IphoneTrustModel.ItemOnShow::class.java.name), "the walk reached the page")
        b.crashes.none()
    }

    /** Attack: the new item's hold or the model keeping a typed text while its save runs or after its answer. */
    @Test
    fun aNewLoginsSaveKeepsNoTypedText() {
        val b = Bed()
        val id = b.editor(false)
        val words = TYPED.values.toSet() + NAME
        b.api.holding = true
        b.save(id, NAME, TYPED)
        val adding = assertNotNull(b.m.addingItem, "the bed: the editor stands while its save runs")
        assertTrue(adding.saving, "the bed: the save runs")
        assertNull(Walk(words).find(adding), "the new item's hold, while its save runs")
        val w = Walk(words)
        assertNull(w.find(b.m), "the model, while the save runs")
        assertFalse(w.cut, "the walk was not cut short")
        assertTrue(w.reached.any { it.endsWith("\$AddingItem") }, "the walk reached the new item's hold")
        b.api.release()
        assertNull(b.m.addingItem, "the bed: the save answered and the editor closed")
        b.modelKeepsNone(words, "after the answer")
        b.crashes.none()
    }

    /** Attack: a typed text kept under the question; the generated text kept after its ask, a Save's press, a leaving or a lock. */
    @Test
    fun theGeneratePressKeepsNoTypedTextAndTheGeneratedOneOnlyUntilItsAsk() {
        for (existing in listOf(true, false)) {
            val b = Bed()
            val id = b.editor(existing)
            b.gen(id, TYPED_TEXT)
            assertNull(Walk(setOf(TYPED_TEXT)).find(b.hold(existing)), "$existing: the hold under the question")
            val w = Walk(setOf(TYPED_TEXT))
            assertNull(w.find(b.m), "$existing: the model under the question")
            assertFalse(w.cut)
            assertNull(Walk(setOf(TYPED_TEXT)).find(b.rows()), "$existing: the rows under the question")

            // Generated: held, and the walk finds it there, until the first ask.
            b.gen(id, TYPED_TEXT)
            val made = assertNotNull(b.held(existing), "$existing: held after the press")
            assertNotNull(Walk(setOf(made)).find(b.m), "$existing: the walk finds a held text")
            assertEquals(made, b.start(id))
            b.modelKeepsNone(setOf(made), "$existing: after its ask")

            // Let go at a Save's press.
            b.gen(id, "")
            val atSave = assertNotNull(b.held(existing))
            b.api.holding = true
            b.save(id, if (existing) "Bank" else NAME, mapOf("password" to TYPED_TEXT))
            b.modelKeepsNone(setOf(atSave), "$existing: after the Save's press")
            b.api.release()

            // Let go at the leaving's yes.
            val left = b.editor(existing)
            b.gen(left, "")
            val atLeave = assertNotNull(b.held(existing))
            b.leave(left)
            b.modelKeepsNone(setOf(atLeave), "$existing: after the leaving")

            // Let go at a lock.
            val locked = b.editor(existing)
            b.gen(locked, "")
            val atLock = assertNotNull(b.held(existing))
            b.tap(IphoneVaultRows.LOCK)
            b.m.onSnapshot(b.api.snapshot)
            b.modelKeepsNone(setOf(atLock), "$existing: after a lock")
            b.crashes.none()
        }
    }
}
