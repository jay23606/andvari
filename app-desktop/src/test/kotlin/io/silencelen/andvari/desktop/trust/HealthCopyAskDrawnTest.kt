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
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.CLIPBOARD_COPY_FAILED
import io.silencelen.andvari.desktop.clearVaultClipboard
import io.silencelen.andvari.desktop.secretClipboard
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
 * Vault health's check run on one login, drawn over the fake as the vault's section draws it and pressed at its real
 * Copy: outside the grace the press puts the ask on show and the copy is tried only after a yes; a cancel or a lock
 * while asking tries no copy. A copy tried lands on the clipboard, or, on a test machine with no clipboard, draws the
 * line that says it could not.
 */
class HealthCopyAskDrawnTest {
    /** [content] drawn in a window of the desktop's width; every node's text readable. */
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

        fun press(text: String): Boolean {
            var n: SemanticsNode? = nodes().firstOrNull { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } }
            while (n != null) {
                val click = n.config.getOrNull(SemanticsActions.OnClick)
                if (click != null) return (click.action?.invoke() ?: false).also { nodes() }
                n = n.parent
            }
            return false
        }

        fun close() = scene.close()
    }

    /** The login's password: none other in the vault is the same. */
    private val stored = "Bank-pass-c7"
    private val copyWord = UiText.ph(Placeholder.ITEM_COPY).shown()

    private class World(val api: FakeDesktopAppApi, val m: TrustModel, val id: String, val scene: Scene)

    /**
     * The vault open over the fake with "Bank" in it, vault health open and its check run on "Bank", drawn as the vault's
     * section draws it; [held]: the health page alone, held drawn over that vault whatever comes, so a copy tried after
     * a lock still draws its line.
     */
    private fun world(held: Boolean = false): World {
        clearVaultClipboard()
        val api = FakeScenes.desktopAt(FakeScene.VAULTS)
        val c = assertIs<FakeVaultContent>(api.content, "the vault is open")
        val vault = c.state.vaults.firstOrNull()?.vaultId ?: FakeVaultContent.PERSONAL_VAULT_ID
        val id = c.seedLogin(vault, "Bank", "me", stored, "https://bank.example")
        c.openHealth()
        c.checkLogin(id)
        val h = assertNotNull(c.state.health, "vault health is open")
        assertEquals(id, assertNotNull(h.run, "the check run is open").itemId)
        val state = c.state
        val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }
        return World(api, m, id, Scene { if (held) HealthPanel(m, c, state, h) { _, _ -> } else VaultItemsSection(m) })
    }

    private fun <T> World.use(body: World.() -> T): T = try { body() } finally {
        scene.close()
        clearVaultClipboard()
    }

    private fun World.asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "the ask is on show")

    /** Whether a copy was tried: it landed on the clipboard, or the line that says it could not is drawn. */
    private fun World.copyTried(): Boolean = secretClipboard.holding || scene.texts().any { it == CLIPBOARD_COPY_FAILED }

    @Test
    fun copyAsksFirstAndTheCopyIsTriedOnlyAfterAYes() = world().use {
        assertTrue(scene.press(copyWord), "the check run's Copy is drawn: ${scene.texts()}")
        val asked = asking()
        assertEquals(SecretUse.CLIPBOARD_COPY, asked.use)
        assertEquals(id, asked.itemId)
        assertFalse(copyTried(), "no copy before the yes")
        api.answerAskWithPassword(FakeScenes.PASSWORD.toCharArray())
        assertNull(api.snapshot.ask, "the yes ends the ask")
        assertTrue(copyTried(), "the copy is tried after the yes: ${scene.texts()}")
        assertFalse(scene.texts().any { stored in it }, "a copy draws nothing of the password")
    }

    @Test
    fun aCancelTriesNoCopy() = world().use {
        assertTrue(scene.press(copyWord), "the check run's Copy is drawn: ${scene.texts()}")
        assertEquals(SecretUse.CLIPBOARD_COPY, asking().use)
        api.cancelAsk()
        assertNull(api.snapshot.ask, "the cancel ends the ask")
        assertFalse(copyTried(), "no copy is tried")
    }

    @Test
    fun aLockWhileAskingTriesNoCopy() = world(held = true).use {
        assertTrue(scene.press(copyWord), "the check run's Copy is drawn: ${scene.texts()}")
        assertEquals(SecretUse.CLIPBOARD_COPY, asking().use)
        api.lock()
        m.onSnapshot(api.snapshot)
        assertEquals(AppPhase.LOCKED, api.snapshot.phase)
        assertNull(api.snapshot.ask, "the lock ends the ask")
        assertTrue(copyWord in scene.texts(), "the page is still drawn, so a copy tried would say so: ${scene.texts()}")
        assertFalse(copyTried(), "no copy is tried")
    }
}
