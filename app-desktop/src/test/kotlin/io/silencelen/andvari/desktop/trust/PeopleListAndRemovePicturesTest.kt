package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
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
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.PersonName
import io.silencelen.andvari.core.app.WhoCanRecover
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Pictures over the stand-in, light and dark, under `people-remove/` beside the demo's, each with its `.lines.tsv`:
 * the people list after a password-only sign-in (`people-list-<theme>.png`), the same for an account whose recovery the
 * server's admin can also do (`people-list-admin-recovery-<theme>.png`), and a shared vault's members before and after
 * Remove on Bo's row (`remove-press-<theme>.png`, `remove-asked-<theme>.png`).
 */
class PeopleListAndRemovePicturesTest {
    private val dir = File(File(System.getProperty("andvari.screens.dir") ?: "build/desktop-screens"), "people-remove")

    private fun model(api: io.silencelen.andvari.core.app.fake.FakeDesktopAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }).also { it.onSnapshot(api.snapshot) }

    @Test
    fun thePeopleListInBothFormsLightAndDark() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val theme = mode.storeValue
            val plain = model(FakeScenes.desktopAt(FakeScene.PEOPLE_LIST))
            val drawn = window(mode, "people-list-$theme") { TrustApp(plain, null, "log") }
            assertTrue(drawn.lines.any { CopyKey.PEOPLE_BODY.english in it }, "the list's line is drawn: ${drawn.lines}")
            drawn.close()

            val api = FakeScenes.desktopAt(FakeScene.SIGN_IN)
            val me = api.script.publicInstance.addAccount(FakeScenes.EMAIL, FakeScenes.PASSWORD)
            me.whoCanRecover = WhoCanRecover.ME_OR_OPERATOR
            me.addContact("Bo", compared = true)
            me.addContact("Cy", compared = false)
            val m = model(api)
            m.run({ entry.submitSignIn(assertNotNull(snapshot.entry as? EntryScreen.SignIn), FakeScenes.EMAIL, FakeScenes.PASSWORD) })
            m.onSnapshot(api.snapshot)
            val admin = window(mode, "people-list-admin-recovery-$theme") { TrustApp(m, null, "log") }
            assertTrue(admin.lines.any { CopyKey.PEOPLE_BODY_OPERATOR.english in it }, "the admin form of the line is drawn: ${admin.lines}")
            admin.close()
        }
    }

    @Test
    fun theRemoveQuestionOverTheMembersLightAndDark() {
        for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
            val theme = mode.storeValue
            val api = FakeScenes.desktopAt(FakeScene.VAULTS)
            val m = model(api)
            m.run({ vaults.openMembers(assertNotNull(snapshot.account).vaults.first { it.name == "Family" }) })
            m.onSnapshot(api.snapshot)
            val s = api.snapshot
            val account = assertNotNull(s.account)
            val members = assertNotNull(account.members).members
            val bo = members.indexOfFirst { (it.who as? PersonName.Contact)?.label == "Bo" }
            assertTrue(bo >= 0, "Bo is a member: $members")
            val d = window(mode, "remove-press-$theme") { SharedVaultsSection(m, s, account) }
            try {
                // The rows' Remove buttons stand in the members' order; the press is Bo's.
                val remove = UiText.ph(Placeholder.VAULT_REMOVE_MEMBER).shown()
                val presses = d.nodes().filter { textOf(it) == remove }.mapNotNull { n ->
                    var p: SemanticsNode? = n
                    while (p != null && p.config.getOrNull(SemanticsActions.OnClick) == null) p = p.parent
                    p
                }.distinctBy { it.id }.sortedBy { it.boundsInRoot.top }
                assertTrue(presses.isNotEmpty(), "a Remove press is drawn: ${d.lines}")
                val removable = members.filter { it.who is PersonName.Contact }
                val at = removable.indexOfFirst { (it.who as? PersonName.Contact)?.label == "Bo" }.coerceIn(0, presses.size - 1)
                assertNotNull(presses[at].config[SemanticsActions.OnClick].action).invoke()
                d.settle("$theme: the remove question over the members") { CopyKey.REMOVE_MEMBER_WARNING.english in it }
                val asked = d.draw("remove-asked-$theme")
                assertTrue(asked.any { it == CopyKey.REMOVE_MEMBER_WARNING.english }, "the warning is drawn: $asked")
            } finally {
                d.close()
            }
        }
    }

    /** One window's scene, drawn once under [name] as soon as it is made; [Window.draw] draws it again after a press. */
    @OptIn(InternalComposeUiApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun window(mode: ThemeMode, name: String, content: @Composable () -> Unit): Window {
        val owners = LinkedHashSet<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            // The window's size, so that a dialog is placed in its middle as in the app (the empty context's is zero).
            override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
                override val isWindowFocused: Boolean = true

                @androidx.compose.ui.ExperimentalComposeUiApi
                override val containerSize: IntSize = IntSize(WIDTH, HEIGHT)
            }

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
        val scene = CanvasLayersComposeScene(
            Density(1f), LayoutDirection.Ltr, IntSize(WIDTH, HEIGHT), Dispatchers.Unconfined,
            object : ComposeSceneContext {
                override val platformContext: PlatformContext = platform
            },
            {},
        )
        scene.setContent { AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { content() } } } }
        val w = Window(scene, owners)
        w.lines = w.draw(name)
        return w
    }

    @OptIn(InternalComposeUiApi::class)
    private inner class Window(private val scene: ComposeScene,private val owners: Set<SemanticsOwner>) {
        private val surface = SkiaSurface.makeRasterN32Premul(WIDTH, HEIGHT)
        private var t = 0L
        var lines: List<String> = emptyList()

        fun nodes(): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = false) }

        @OptIn(InternalComposeUiApi::class)
        fun draw(name: String): List<String> {
            frames()
            dir.mkdirs()
            File(dir, "$name.png").writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
            val drawn = shownNow()
            File(dir, "$name.lines.tsv").writeText(drawn.joinToString("") { (top, text) -> "$top\t$text\n" })
            return drawn.map { it.second }
        }

        /** Waits, as [Settle.screen] does, until the window draws a change made outside it: until [ready] holds. */
        @OptIn(InternalComposeUiApi::class)
        fun settle(what: String, ready: (List<String>) -> Boolean) =
            Settle.screen(what, ::frames, { shownNow().map { it.second } }, { scene.hasInvalidations() }, ready)

        @OptIn(InternalComposeUiApi::class)
        private fun frames() {
            repeat(4) {
                t += 50_000_000L
                surface.canvas.clear(0)
                scene.render(surface.canvas.asComposeCanvas(), t)
            }
        }

        /** Each line of text the window shows now, with its top, top to bottom. */
        private fun shownNow(): List<Pair<Int, String>> = nodes()
            .filter { it.boundsInRoot.let { b -> b.width > 0f && b.height > 0f && b.top < HEIGHT && b.bottom > 0f } }
            .mapNotNull { n -> textOf(n)?.let { n.boundsInRoot.top.toInt() to it } }
            .sortedBy { it.first }

        @OptIn(InternalComposeUiApi::class)
        fun close() = scene.close()
    }

    private fun textOf(n: SemanticsNode): String? =
        n.config.getOrNull(SemanticsProperties.Text)?.joinToString("") { it.text }?.takeIf { it.isNotBlank() }

    private companion object {
        const val WIDTH = 1600
        const val HEIGHT = 1000
    }
}
