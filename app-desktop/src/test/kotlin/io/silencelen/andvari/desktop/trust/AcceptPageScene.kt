package io.silencelen.andvari.desktop.trust

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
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
import androidx.compose.ui.unit.toSize
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.CodeResult
import io.silencelen.andvari.core.app.CreateAccountResult
import io.silencelen.andvari.core.app.DesktopAppApi
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.IntentResult
import io.silencelen.andvari.core.app.KitConfirmResult
import io.silencelen.andvari.core.app.NewAccountInput
import io.silencelen.andvari.core.app.OperatorAcceptance
import io.silencelen.andvari.core.app.OperatorApi
import io.silencelen.andvari.core.app.ServerResult
import io.silencelen.andvari.core.app.SignUpStartResult
import io.silencelen.andvari.core.app.engine.AppEngine
import io.silencelen.andvari.core.app.engine.EngineDesktopAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import io.silencelen.andvari.core.client.JsonDeviceState
import io.silencelen.andvari.core.client.onboard.FakeInstance
import io.silencelen.andvari.core.client.session.BearerTransport
import io.silencelen.andvari.core.crypto.createCryptoProvider
import io.silencelen.andvari.desktop.AndvariDesktopTheme
import io.silencelen.andvari.desktop.ThemeMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface as SkiaSurface
import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The desktop's whole window ([TrustApp]) for [model], drawn at [width] by [height] pixels in [mode], with what a test
 * needs to use it as a person does: the lines drawn (in the window, or on the whole page however far it scrolls),
 * pressing what shows some words or carries some name, whether a press is dimmed, scrolling the page so some words
 * stand at its top, and the frame as a picture.
 */
@OptIn(InternalComposeUiApi::class)
internal class AcceptPageScene(model: TrustModel, mode: ThemeMode, val width: Int, val height: Int) : AutoCloseable {
    private val owners = LinkedHashSet<SemanticsOwner>()
    private val surface = SkiaSurface.makeRasterN32Premul(width, height)
    private var t = 0L
    private val platform = object : PlatformContext by PlatformContext.Empty {
        // The window's size, so that what is placed by it is placed as in the app (the empty context's is zero).
        override val windowInfo: androidx.compose.ui.platform.WindowInfo = object : androidx.compose.ui.platform.WindowInfo {
            override val isWindowFocused: Boolean = false

            @androidx.compose.ui.ExperimentalComposeUiApi
            override val containerSize: IntSize = IntSize(width, height)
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
    private val scene = CanvasLayersComposeScene(
        Density(1f), LayoutDirection.Ltr, IntSize(width, height), Dispatchers.Unconfined,
        object : ComposeSceneContext {
            override val platformContext: PlatformContext = platform
        },
        {},
    )

    init {
        scene.setContent { AndvariDesktopTheme(mode) { Surface { Column(Modifier.fillMaxSize()) { TrustApp(model, null, "log") } } } }
    }

    /** Draws [frames] frames, 50 ms apart, after every change made on this thread has reached the drawing. */
    fun render(frames: Int = 4) {
        if (!java.awt.EventQueue.isDispatchThread()) java.awt.EventQueue.invokeAndWait {}
        repeat(frames) {
            t += 50_000_000L
            surface.canvas.clear(0)
            scene.render(surface.canvas.asComposeCanvas(), t)
        }
    }

    private fun nodes(merged: Boolean): List<SemanticsNode> = owners.toList().flatMap { it.getAllSemanticsNodes(mergingEnabled = merged) }

    /** The words a node shows. */
    fun textOf(n: SemanticsNode): String? =
        (n.config.getOrNull(SemanticsProperties.Text).orEmpty() + listOfNotNull(n.config.getOrNull(SemanticsProperties.EditableText)))
            .joinToString(" ") { it.text }.takeIf { it.isNotBlank() }

    /**
     * Where a node is laid out in the window, whether or not it is scrolled out of sight (a node's bounds in the root
     * are cut to what its scrolling parent shows, so a line below the window would have none).
     */
    fun at(n: SemanticsNode): Rect = Rect(n.positionInRoot, n.size.toSize())

    /** Every line laid out on the page, however far down it stands, with where it stands, top to bottom. */
    fun placed(): List<Pair<Rect, String>> {
        render()
        return nodes(merged = false)
            .filter { at(it).let { b -> b.width > 0f && b.height > 0f } }
            .mapNotNull { n -> textOf(n)?.let { at(n) to it } }
            .sortedBy { it.first.top }
    }

    /** Every line laid out on the page, top to bottom. */
    fun lines(): List<String> = placed().map { it.second }

    /** The lines inside the window as it is scrolled now, top to bottom. */
    fun seen(): List<Pair<Rect, String>> = placed().filter { (b, _) -> b.top < height && b.bottom > 0f }

    /** Where the first line that is exactly [words] is laid out. */
    fun bounds(words: String): Rect? = placed().firstOrNull { it.second == words }?.first

    private fun named(n: SemanticsNode): List<String> =
        n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() + n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    /** The presses that show [words] or are named [words], top to bottom. */
    fun presses(words: String): List<SemanticsNode> {
        render()
        return nodes(merged = true).filter { n -> n.config.getOrNull(SemanticsActions.OnClick) != null && named(n).any { it == words } }
            .sortedBy { at(it).top }
    }

    /** Whether the one press that shows [words] is dimmed (null when there is none). */
    fun dimmed(words: String): Boolean? = presses(words).singleOrNull()?.config?.contains(SemanticsProperties.Disabled)

    /** Presses the one press that shows [words], as a click on it does, then draws. */
    fun press(words: String) {
        val p = presses(words)
        assertEquals(1, p.size, "one press shows $words: ${lines()}")
        assertNotNull(p.single().config[SemanticsActions.OnClick].action).invoke()
        render()
    }

    /**
     * The page's own scroller: the tallest node that scrolls. The notices above the app scroll too, in at most half the
     * window, and stand before the page, so the first scroller found is theirs, not the page's.
     */
    private fun pageScroller(): SemanticsNode? =
        nodes(merged = false).filter { it.config.getOrNull(SemanticsActions.ScrollBy) != null }.maxByOrNull { it.boundsInRoot.height }

    /** Scrolls the page so the line [words] stands [margin] pixels below the window's top, as far as the page goes. */
    fun scrollTo(words: String, margin: Int = 16) {
        val target = assertNotNull(bounds(words), "the page shows $words: ${lines()}")
        val scroller = pageScroller()
        assertNotNull(scroller, "the page scrolls")
        assertNotNull(scroller.config[SemanticsActions.ScrollBy].action).invoke(0f, target.top - margin)
        // The scroll is animated: enough frames for it to end.
        render(frames = 40)
    }

    /** How much further the page scrolls than the window shows (0 when it fits). */
    fun overflow(): Float {
        render()
        val range = pageScroller()?.config?.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        return range?.maxValue?.invoke() ?: 0f
    }

    /** The frame as a PNG file at [file]. */
    fun picture(file: File) {
        render()
        file.parentFile.mkdirs()
        file.writeBytes(assertNotNull(surface.makeImageSnapshot().encodeToData(EncodedImageFormat.PNG)).bytes)
        file.resolveSibling(file.nameWithoutExtension + ".lines.tsv")
            .writeText(seen().joinToString("") { (b, text) -> "${b.top.toInt()}\t${b.left.toInt()}\t${b.right.toInt()}\t$text\n" })
    }

    override fun close() = scene.close()

    companion object {
        /** The desktop's smallest window: the app sets the window's minimum size to this. */
        const val SMALL_W = 480
        const val SMALL_H = 600

        /** A usual window, wider than the signed-in column's 760 so the column stands centred. */
        const val USUAL_W = 1000
        const val USUAL_H = 760

        /**
         * A real engine over the shared code's test server, with a new account (not the operator) signed up on a
         * private server of its own and unlocked: the shared accept step makes a real acceptance there.
         */
        fun engineWithAnAccount(crashes: MutableList<Throwable>): EngineAccount {
            val crypto = createCryptoProvider()
            val strong = "correct horse Battery 9 staple"
            val server = FakeInstance(crypto)
            val transport = BearerTransport(mapOf(server.origin to server))
            val dir = java.nio.file.Files.createTempDirectory("andvari-accept").toFile()
            val home = DesktopHome(dir, NoKeyStore, log = {}, keyStorePause = {})
            val api = EngineDesktopAppApi(
                AppEngine(
                    platform = TrustSeam.desktopPlatform(), deviceName = "test", transport = transport,
                    state = JsonDeviceState(home.stateFile()), secure = JsonDeviceState(home.secureFile), requestStore = JsonDeviceState(home.requestFile),
                    crypto = crypto, clock = { server.now }, baked = null, storeBuild = false, stores = null,
                    main = Dispatchers.Unconfined, work = Dispatchers.Unconfined,
                    cacheFiles = home.cacheFiles, contentStores = home.content.stores, keepsAtRest = home::keepsAtRest,
                ),
            )
            val m = TrustModel(api, CoroutineScope(Dispatchers.Unconfined), { 0L }, faultLog = { crashes += IllegalStateException(it) })
            m.start()
            m.onSnapshot(api.snapshot)
            fun <R : IntentResult> done(intent: suspend DesktopAppApi.() -> R): R {
                var result: R? = null
                runBlocking { m.run(intent) { result = it }.join() }
                return assertNotNull(result, "the intent ended without a result")
            }
            m.act { entry.openOwnServer(assertIs(snapshot.entry)) }
            assertEquals(ServerResult.DONE, done { entry.submitServerAddress(assertIs(snapshot.entry), "h.example") })
            assertEquals(ServerResult.DONE, done { entry.confirmTrustGate(assertIs(snapshot.entry)) })
            assertEquals(ServerResult.DONE, done { entry.createAccountHere(assertIs(snapshot.entry)) })
            assertEquals(SignUpStartResult.DONE, done { entry.startSignUp(assertIs(snapshot.entry), "ada@example.com", true) })
            assertEquals(CodeResult.DONE, done { entry.verifySignUpCode(assertIs(snapshot.entry), server.codes.getValue("ada@example.com")) })
            assertEquals(CreateAccountResult.DONE, done { entry.createAccount(assertIs(snapshot.entry), NewAccountInput("", "Ada", strong, true)) })
            val reveal = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
            val doc = assertNotNull(api.kit.kitDocument(reveal))
            m.act { kit.proceedToConfirm(reveal) }
            val confirm = assertIs<EntryScreen.Kit>(api.snapshot.entry).kit
            assertEquals(KitConfirmResult.DONE, done { kit.confirmKit(confirm, confirm.groupsToType.map { doc.groups[it - 1] }) })
            m.onSnapshot(api.snapshot)
            assertEquals(AppPhase.UNLOCKED, api.snapshot.phase)
            assertTrue(m.operator.acceptanceAvailable(), "the new account may make an acceptance")
            return EngineAccount(api, m, server)
        }

        /**
         * An account that is not the operator, on a server whose card checks out until "Make my acceptance" is pressed:
         * the press itself finds a change of the server's kind, as the real engine's press does (its own check of the
         * card), so the card changes and then the step answers that nothing was made.
         */
        fun kindChangeFoundAtThePress(): DesktopAppApi {
            val fake = FakeScenes.desktopAt(FakeScene.CARD_KIND_CHANGED)
            fake.script.cardOk()
            return object : DesktopAppApi by fake {
                override val operatorApi: OperatorApi = object : OperatorApi by fake.operatorApi {
                    override suspend fun makeAcceptance(ownedSharedVaults: Long): OperatorAcceptance {
                        fake.script.cardKindChanged()
                        return fake.operatorApi.makeAcceptance(ownedSharedVaults)
                    }
                }
            }
        }
    }

    /** What [engineWithAnAccount] made: the engine, the model over it and the test server it talks to. */
    class EngineAccount(val api: EngineDesktopAppApi, val model: TrustModel, val server: FakeInstance)
}
