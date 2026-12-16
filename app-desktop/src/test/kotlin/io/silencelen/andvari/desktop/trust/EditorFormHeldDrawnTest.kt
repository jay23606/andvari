package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeSceneContext
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.LoginInput
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Surface as SkiaSurface

/**
 * A login's editor, drawn over the fake as the vault's section draws it and pressed at its real controls: a form is
 * never held across a lock, and an Ok save closes it. A Show asked in the editor and cut by a lock fills nothing, and
 * no editor stands after the next unlock; a password shown in the editor after a yes is gone with the lock, and the
 * next Edit opens its form again, the password kept; an Ok save closes the editor, and the next Edit opens a new form
 * with what was saved.
 */
class EditorFormHeldDrawnTest {
    /** The content with each opening of a login's form counted. */
    private class CountedForms(private val inner: VaultContent, private val opened: MutableList<String>) : VaultContent by inner {
        override fun keptLoginForm(itemId: String): LoginInput? = inner.keptLoginForm(itemId).also { opened += itemId }
    }

    /** The fake app interface with [CountedForms] for its content, one per content it opens. */
    private class CountedFormsApi(private val inner: FakeDesktopAppApi) : DesktopAppApi by inner, AskAgainApi by inner {
        val opened = ArrayList<String>()
        private var from: VaultContent? = null
        private var made: VaultContent? = null
        override val content: VaultContent?
            get() = inner.content?.let { now ->
                if (now !== from) {
                    from = now
                    made = CountedForms(now, opened)
                }
                made
            }
    }

    /** [content] drawn in a window of the desktop's width; every node's text, field text and spoken words readable. */
    @OptIn(InternalComposeUiApi::class)
    private class Scene(content: @Composable () -> Unit) {
        private val owners = LinkedHashSet<SemanticsOwner>()
        private val surface = SkiaSurface.makeRasterN32Premul(900, 3000)
        private var t = 0L
        private val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(900, 3000), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = object : PlatformContext by PlatformContext.Empty {
                    override val semanticsOwnerListener: PlatformContext.SemanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) {
                            owners += semanticsOwner
                        }

                        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) {
                            owners -= semanticsOwner
                        }

                        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) {}

                        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) {}
                    }
                }
            },
            {},
        )

        init {
            scene.setContent { MaterialTheme { Surface { Column { content() } } } }
        }

        fun nodes(): List<SemanticsNode> {
            Snapshot.sendApplyNotifications()
            repeat(3) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
            return owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }
                .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f } }
        }

        fun texts(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

        fun edited(): List<String> = nodes().mapNotNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text }

        fun spoken(): List<String> = nodes().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

        fun everything(): List<String> = texts() + edited() + spoken()

        private fun pressAt(node: SemanticsNode?): Boolean {
            var n = node
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { nodes() }
                n = n.parent
            }
            return false
        }

        fun press(text: String): Boolean = pressAt(nodes().firstOrNull { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } })

        fun pressNamed(name: String): Boolean = pressAt(nodes().firstOrNull { name in it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() })

        /** Types [value] into the field labelled [label] (its label's text, or the words it is read out by), as typing does. */
        fun type(label: String, value: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { n ->
                n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } || label in n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            while (n != null) {
                val set = n.config.getOrNull(SemanticsActions.SetText)
                if (set != null) return (set.action?.invoke(AnnotatedString(value)) ?: false).also { nodes() }
                n = n.parent
            }
            return false
        }

        fun close() = scene.close()
    }

    private val storedPw = "pw-held-1"
    private val itemName = "Held login"
    private val passwordLabel = UiText.ph(Placeholder.ITEM_PASSWORD)
    private val nameLabel = UiText.ph(Placeholder.ITEM_NAME).shown()
    private val saveWord = UiText.ph(Placeholder.ITEM_SAVE).shown()
    private val editWord = UiText.ph(Placeholder.ITEM_EDIT_BUTTON).shown()

    /** What a kept field draws: eight dots, the same for every value. */
    private val eight = Char(0x2022).toString().repeat(8)

    private class World(val fake: FakeDesktopAppApi, val api: CountedFormsApi, val m: TrustModel, val id: String, val scene: Scene)

    /** The vault open over the fake with the login in it, the vault's section drawn as the window draws it. */
    private fun world(): World {
        val fake = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(fake.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, itemName, "me", storedPw, "https://held.example")
        val api = CountedFormsApi(fake)
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        return World(fake, api, m, id, Scene { VaultItemsSection(m) })
    }

    private fun <T> World.use(body: World.() -> T): T = try { body() } finally { scene.close() }

    /** The editor is on show: its name field holds the login's name. */
    private fun World.editorOpen(): Boolean = scene.edited().any { it.startsWith(itemName) }

    /** The item opened from the list where its detail is not on show, then its Edit pressed. */
    private fun World.edit() {
        if (editWord !in scene.texts()) assertTrue(scene.press(itemName), "the item is listed: ${scene.texts()}")
        assertTrue(scene.press(editWord), "its Edit is drawn: ${scene.texts()}")
        assertTrue(editorOpen(), "the editor is drawn: ${scene.edited()}")
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(fake.snapshot.ask, "the ask is on show")

    private fun World.yes() = fake.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())

    private fun World.lockNow() {
        fake.lock()
        m.onSnapshot(api.snapshot)
        scene.nodes()
        assertEquals(AppPhase.LOCKED, fake.snapshot.phase)
    }

    private fun World.unlockNow() {
        m.run({ unlock(assertNotNull(snapshot.locked), FakeScenes.PASSWORD) })
        m.onSnapshot(api.snapshot)
        scene.nodes()
        assertEquals(AppPhase.UNLOCKED, fake.snapshot.phase)
    }

    private fun World.noneSays(secret: String) {
        val all = scene.everything()
        assertTrue(all.none { secret in it }, "no node holds $secret: $all")
    }

    @Test
    fun aShowAskedInTheEditorAndCutByALockFillsNothingAndNoEditorStandsAfterTheUnlock() = world().use {
        edit()
        assertTrue(scene.pressNamed(eyeButtonName(false, passwordLabel).shown()), "the kept password's Show is drawn: ${scene.spoken()}")
        assertEquals(SecretUse.SHOW, asking().use)
        lockNow()
        assertNull(fake.snapshot.ask, "the lock ends the ask")
        noneSays(storedPw)
        unlockNow()
        assertNull(fake.snapshot.ask, "no ask stands after the unlock")
        assertFalse(editorOpen(), "no editor stands after the unlock: ${scene.edited()}")
        noneSays(storedPw)
    }

    @Test
    fun aPasswordShownInTheEditorIsNotHeldAcrossALock() = world().use {
        edit()
        assertTrue(scene.pressNamed(eyeButtonName(false, passwordLabel).shown()), "the kept password's Show is drawn: ${scene.spoken()}")
        yes()
        assertTrue(storedPw in scene.edited(), "the password fills its field after the yes: ${scene.edited()}")
        lockNow()
        noneSays(storedPw)
        unlockNow()
        assertFalse(editorOpen(), "no editor stands after the unlock: ${scene.edited()}")
        val formsBefore = api.opened.size
        edit()
        assertTrue(api.opened.size > formsBefore, "the next Edit opens the form again: ${api.opened}")
        assertTrue(eight in scene.edited(), "the password is kept again: ${scene.edited()}")
        noneSays(storedPw)
        assertNull(fake.snapshot.ask, "opening the editor asks nothing")
    }

    @Test
    fun anOkSaveClosesTheFormAndTheNextEditOpensANewOne() = world().use {
        edit()
        assertTrue(scene.type(nameLabel, "$itemName 2"), "the name field is drawn")
        assertTrue(scene.press(saveWord), "Save is drawn")
        assertEquals("$itemName 2", assertNotNull(api.content).itemDetail(id)?.name, "the save is Ok")
        assertFalse(editorOpen(), "the Ok save closes the editor: ${scene.edited()}")
        val formsBefore = api.opened.size
        edit()
        assertTrue(api.opened.size > formsBefore, "the next Edit opens a new form: ${api.opened}")
        assertTrue("$itemName 2" in scene.edited(), "the new form holds the saved name: ${scene.edited()}")
        assertTrue(eight in scene.edited(), "the password is kept in the new form: ${scene.edited()}")
        noneSays(storedPw)
    }
}
