package io.silencelen.andvari.app.trust

import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.os.Looper
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import io.silencelen.andvari.app.AndvariTheme
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.CopyKey
import io.silencelen.andvari.core.app.EntryScreen
import io.silencelen.andvari.core.app.MasterPasswordPrompt
import io.silencelen.andvari.core.app.ServerKind
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Every master-password screen names whose vault and which server in two quiet lines above the field: the account's
 * email, and the full address this phone sends the password to. The server's own name is not shown beside the
 * password, the field's label is "Master password" alone, and the field is described by both lines. On the sign-in,
 * where the email is a field of its own, only the server line is drawn and the description follows the typed email.
 * Drawn on a narrow phone with real text measurement, so lines wrap as they would on a device. A picture of each
 * screen it draws is saved under the build's output, light and dark, at a phone's width and at the largest text.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK], qualifiers = "w320dp-h640dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SignInTwoLinesTest {
    /**
     * This module's unit tests carry no compiled resources, so the words the Material library looks up for a text
     * field's semantics are not found under Robolectric: here such a lookup answers an empty text, and a drawing (the
     * lock's wordmark) a one-dot picture.
     */
    private class LibraryWordsStandIn(base: Context) : ContextWrapper(base) {
        @Suppress("DEPRECATION")
        private val words = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getText(id: Int): CharSequence = try { super.getText(id) } catch (_: NotFoundException) { "" }
            override fun getString(id: Int): String = getText(id).toString()
            override fun getValue(id: Int, outValue: TypedValue, resolveRefs: Boolean) {
                try { super.getValue(id, outValue, resolveRefs) } catch (_: NotFoundException) {
                    outValue.type = TypedValue.TYPE_STRING
                    outValue.string = "res/drawable/stand_in.png"
                }
            }
            override fun getDrawable(id: Int, theme: Theme?): Drawable =
                try { super.getDrawable(id, theme) } catch (_: NotFoundException) { BitmapDrawable(this, Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)) }
        }

        override fun getResources(): Resources = words
    }

    /** A screen drawn on the phone at [fontScale] in the app's theme, read as a screen reader reads it. */
    private class Drawn(fontScale: Float, content: @Composable () -> Unit) {
        private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        var background: Color = Color.Unspecified
        var surface: Color = Color.Unspecified

        init {
            activity.setContent {
                val d = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(d.density, fontScale)) {
                    AndvariTheme {
                        background = MaterialTheme.colorScheme.background
                        surface = MaterialTheme.colorScheme.surface
                        CompositionLocalProvider(LocalContext provides LibraryWordsStandIn(activity)) { content() }
                    }
                }
            }
            settle()
        }

        fun settle() {
            repeat(30) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16)) }
        }

        /** The screen as drawn, saved as [name].png in [PICTURES]. */
        fun picture(name: String) {
            // The content view, not the window's decor: the decor carries the bare activity's own dark window and title
            // bar, which would paint over the theme's background.
            val root = activity.findViewById<View>(android.R.id.content)
            val image = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(image)
            canvas.drawColor(background.toArgb())
            root.draw(canvas)
            PICTURES.mkdirs()
            val file = File(PICTURES, "$name.png")
            file.outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            assertTrue(file.length() > 0, "the picture $name is saved")
        }

        private fun roots(v: View): List<RootForTest> = buildList {
            if (v is RootForTest) add(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) addAll(roots(v.getChildAt(i)))
        }

        fun nodes(merged: Boolean): List<SemanticsNode> =
            roots(activity.window.decorView).flatMap { it.semanticsOwner.getAllSemanticsNodes(mergingEnabled = merged) }

        /** Every drawn text, one entry per node. */
        fun lines(): List<String> = nodes(merged = false).mapNotNull { textOf(it) }

        /** Every spoken label and description on the screen. */
        fun spoken(): List<String> = (nodes(merged = false) + nodes(merged = true)).flatMap { described(it) }

        /** The text fields, each as one stop. */
        fun fields(): List<SemanticsNode> = nodes(merged = true).filter { it.config.getOrNull(SemanticsActions.SetText) != null }

        /** The master-password field: the only field, or the one labelled or marked as a password. */
        fun passwordField(): SemanticsNode {
            val all = fields()
            val found = if (all.size == 1) all else all.filter { isPassword(it) }
            assertEquals(1, found.size, "one master-password field; fields: ${all.map { texts(it) + described(it) }}")
            return found.single()
        }

        /** The sign-in's email field: the field that is not the master password's. */
        fun emailField(): SemanticsNode {
            val all = fields()
            val found = all.filterNot { isPassword(it) }
            assertEquals(1, found.size, "one email field; fields: ${all.map { texts(it) + described(it) }}")
            return found.single()
        }

        fun type(field: SemanticsNode, text: String) {
            val set = assertNotNull(field.config.getOrNull(SemanticsActions.SetText)?.action, "the field takes typing")
            assertTrue(set(AnnotatedString(text)), "the field took \"$text\"")
            settle()
        }

        /** How [n]'s text is laid out where it is drawn. */
        fun layoutOf(n: SemanticsNode): TextLayoutResult {
            val results = ArrayList<TextLayoutResult>()
            val get = assertNotNull(n.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action, "\"${textOf(n)}\" is laid-out text")
            assertTrue(get(results), "\"${textOf(n)}\" has its layout")
            return results.first()
        }

        /** The drawn nodes whose text carries [part] (address breaks aside). */
        fun carrying(part: String): List<SemanticsNode> = nodes(merged = false).filter { n -> textOf(n)?.let { plain(it).contains(part) } == true }

        private fun isPassword(n: SemanticsNode): Boolean =
            n.config.getOrNull(SemanticsProperties.Password) != null || texts(n).any { it == FIELD_LABEL }

        fun texts(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

        fun described(n: SemanticsNode): List<String> = n.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()

        fun textOf(n: SemanticsNode): String? = texts(n).joinToString(" ").takeIf { it.isNotBlank() }
    }

    private fun model(api: FakeAppApi): TrustModel =
        TrustModel(api, CoroutineScope(Dispatchers.Unconfined), BuildConstants.JOIN_BASE, { 0L }).also { it.onSnapshot(api.snapshot) }

    /**
     * The lock of a stored session of [email] on a server named [NAME] at [origin]. The fake takes only a well-formed
     * address for an account, so the session is stored under [EMAIL] and any other [email] (one with hidden characters,
     * or none at all) is then put on the lock's prompt, as a stored session could hold it.
     */
    private fun lock(origin: String = ORIGIN, email: String = EMAIL, fontScale: Float = 1f): Drawn {
        val api = FakeAppApi(AppPlatform.ANDROID, null)
        api.script.storeSession(api.script.addServer(origin, NAME, ServerKind.PRIVATE_SERVER).addAccount(EMAIL, FakeScenes.PASSWORD))
        api.start()
        val m = model(api)
        val locked = assertNotNull(api.snapshot.locked, "the app starts on the lock")
        if (email != EMAIL) held(locked.prompt, email)
        assertEquals(email, locked.prompt.email, "the lock names the stored email")
        return Drawn(fontScale) { LockScreen(m, api.snapshot, locked) }
    }

    /** [prompt] holding [email] as its account's address. */
    private fun held(prompt: MasterPasswordPrompt, email: String) {
        val field = MasterPasswordPrompt::class.java.getDeclaredField("email")
        field.isAccessible = true
        field.set(prompt, email)
    }

    /** One signed-in master-password field (as Settings' re-asks and the password change draw it). */
    private fun signedInField(fontScale: Float = 1f): Drawn {
        val api = FakeAppApi(AppPlatform.ANDROID, null)
        api.script.signedInAs(api.script.addServer(ORIGIN, NAME, ServerKind.PRIVATE_SERVER).addAccount(EMAIL, FakeScenes.PASSWORD))
        val s = api.snapshot
        assertNotNull(s.account, "signed in")
        assertEquals(ORIGIN, assertNotNull(s.instance, "on the server").label.origin)
        return Drawn(fontScale) { Column { MasterPasswordField(s, "") {} } }
    }

    /** What a password step names: its drawing, the account's email, the server's origin, and the server's own name. */
    private class OnBaked(val drawn: Drawn, val email: String, val origin: String, val name: String)

    /** The sign-in's password step, nothing typed yet. */
    private fun signIn(fontScale: Float = 1f): OnBaked {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.SIGN_IN)
        val screen = assertIs<EntryScreen.SignIn>(api.snapshot.entry)
        val m = model(api)
        val d = Drawn(fontScale) { SignInScreen(m, api.snapshot, screen) }
        return OnBaked(d, TYPED, screen.prompt.instance.origin, screen.prompt.instance.name)
    }

    /**
     * The kit's step that asks for the master password again, on a server named [NAME] at [ORIGIN] (a name that is not
     * also the app's own word, so a check for it means something): the stored account's kit was never saved, the
     * unlock makes one, and the server does not keep it.
     */
    private fun kit(fontScale: Float = 1f): OnBaked {
        val api = FakeAppApi(AppPlatform.ANDROID, null)
        val account = api.script.addServer(ORIGIN, NAME, ServerKind.PRIVATE_SERVER).addAccount(EMAIL, FakeScenes.PASSWORD)
        account.kitSaved = false
        api.script.kitCommitFails = true
        api.script.storeSession(account)
        api.start()
        val locked = assertNotNull(api.snapshot.locked, "the app starts on the lock")
        model(api).run({ unlock(locked, FakeScenes.PASSWORD) })
        val kit = assertIs<EntryScreen.Kit>(api.snapshot.entry, "the unlock asks for a kit").kit
        assertEquals("NOT_MADE", "${kit.step}", "the kit was not kept")
        assertEquals(NAME, kit.instance.name, "the kit's server is the named one")
        val m = model(api)
        val d = Drawn(fontScale) { KitScreenView(m, api.snapshot, kit) }
        return OnBaked(d, kit.email, kit.instance.origin, kit.instance.name)
    }

    /** The link-device step that asks for the master password, after the other device approved. */
    private fun linkPassword(fontScale: Float = 1f): Drawn {
        val api = FakeScenes.onPlatform(AppPlatform.ANDROID, FakeScene.LINK_DEVICE_PASSWORD)
        val screen = assertIs<EntryScreen.LinkDevicePassword>(api.snapshot.entry)
        val m = model(api)
        return Drawn(fontScale) { LinkDevicePasswordScreen(m, api.snapshot, screen) }
    }

    private fun assertOriginOwnLine(d: Drawn, origin: String) {
        assertTrue(d.lines().any { plain(it) == origin }, "the full origin is a line of its own: ${d.lines()}")
    }

    private fun assertNoOldLine(d: Drawn) {
        assertTrue(d.lines().none { it.contains(OLD_LINE) }, "the long line is gone: ${d.lines()}")
    }

    /** The server's own name is drawn and spoken nowhere on the screen (the origin's own letters aside). */
    private fun assertNameNowhere(d: Drawn, name: String, origin: String) {
        assertTrue(d.lines().none { plain(it).replace(origin, "").contains(name) }, "\"$name\" is not drawn: ${d.lines()}")
        assertTrue(d.spoken().none { it.replace(origin, "").contains(name) }, "\"$name\" is not spoken: ${d.spoken()}")
    }

    /**
     * The baked server's name is also the app's own word, so on its screens the name is checked where it would name
     * the server: alone, or in any line or label that carries the email or the origin.
     */
    private fun assertNameNotBesideThem(on: OnBaked) {
        val naming = (on.drawn.lines() + on.drawn.spoken()).filter { plain(it).contains(on.origin) || it.contains(on.email) }
        assertTrue(naming.none { plain(it).replace(on.origin, "").replace(on.email, "").contains(on.name) }, "\"${on.name}\" is not beside them: $naming")
        assertTrue(on.drawn.lines().none { it == on.name }, "\"${on.name}\" is not a line: ${on.drawn.lines()}")
    }

    private fun assertLabelAndDescription(d: Drawn, description: String) {
        assertTrue(FIELD_LABEL in d.lines(), "the field's label is drawn: ${d.lines()}")
        assertTrue(d.lines().none { it != FIELD_LABEL && it.startsWith(FIELD_LABEL) }, "the label is \"$FIELD_LABEL\" alone: ${d.lines()}")
        val field = d.passwordField()
        val told = d.described(field) + d.texts(field)
        assertTrue(description in told, "the field is described as \"$description\"; it tells: $told")
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    private fun assertLinesReadable(d: Drawn) {
        val lines = d.carrying(ORIGIN) + d.carrying(EMAIL)
        assertTrue(lines.isNotEmpty(), "the lines are drawn: ${d.lines()}")
        for (n in lines) {
            val ink = d.layoutOf(n).layoutInput.style.color
            assertTrue(ink != Color.Unspecified, "\"${d.textOf(n)}\" has its colour")
            for (ground in listOf(d.background, d.surface)) {
                val ratio = contrast(ink.compositeOver(ground), ground)
                assertTrue(ratio >= 4.5f, "\"${d.textOf(n)}\" at $ratio:1 against $ground")
            }
        }
    }

    // ---- the lock ----

    @Test
    fun lockDrawsTheEmailAndTheFullOriginEachOnALineOfItsOwn() {
        val d = lock()
        assertTrue(EMAIL in d.lines().map { plain(it) }, "the email is a line of its own: ${d.lines()}")
        assertOriginOwnLine(d, ORIGIN)
        assertNoOldLine(d)
        assertNameNowhere(d, NAME, ORIGIN)
        val selfNamed = UiText.of(CopyKey.AS_THE_SERVER_NAMES_ITSELF).shown()
        assertTrue(d.lines().none { it == selfNamed }, "no self-named mark under a name that is not shown: ${d.lines()}")
    }

    @Test
    fun lockSpeaksTheAccountAndTheServer() {
        val d = lock()
        assertTrue("$ACCOUNT, $EMAIL" in d.spoken(), "the account is spoken: ${d.spoken()}")
        assertTrue("$SERVER, $ORIGIN" in d.spoken(), "the server is spoken: ${d.spoken()}")
    }

    @Test
    fun lockFieldIsMasterPasswordDescribedByBothLines() {
        assertLabelAndDescription(lock(), "$ACCOUNT, $EMAIL, $SERVER, $ORIGIN")
    }

    @Test
    fun lockNeverCutsALongOriginOnANarrowPhoneAtTheLargestFont() {
        assertEquals(120, LONG_ORIGIN.length, "the long origin's own length")
        val d = lock(origin = LONG_ORIGIN, fontScale = LARGEST_FONT)
        val carrying = d.carrying(LONG_ORIGIN)
        assertTrue(carrying.isNotEmpty(), "the whole origin is drawn in one text: ${d.lines()}")
        for (n in carrying) {
            val laid = d.layoutOf(n)
            assertTrue(plain(laid.layoutInput.text.text).contains(LONG_ORIGIN), "the whole origin is laid out")
            assertFalse(laid.hasVisualOverflow, "the origin does not overflow: ${d.textOf(n)}")
            for (i in 0 until laid.lineCount) assertFalse(laid.isLineEllipsized(i), "line $i of the origin is not cut")
        }
    }

    @Test
    fun lockShowsAPunycodeOriginExactlyAsHeld() {
        val d = lock(origin = PUNYCODE_ORIGIN)
        val carrying = d.lines().filter { plain(it).contains(PUNYCODE_ORIGIN) }
        assertTrue(carrying.isNotEmpty(), "the origin is drawn as held: ${d.lines()}")
        assertTrue(carrying.all { line -> plain(line).all { it.code < 128 } }, "drawn in ASCII, never decoded: $carrying")
        val spoken = d.spoken().filter { it.contains("xn--") }
        assertTrue(spoken.all { line -> line.all { it.code < 128 } }, "spoken in ASCII, never decoded: $spoken")
    }

    @Test
    fun lockDrawsAndSpeaksTheEmailCleaned() {
        val d = lock(email = UNCLEAN_EMAIL)
        val hidden = listOf(Char(0x202E), Char(0x200B), Char(0x0A))
        // A wrap opportunity the screen itself puts in an address is not the email's own zero-width character, which
        // sits inside a word here.
        assertTrue(d.lines().none { it.contains("exa${Char(0x200B)}mple") }, "the email's zero-width character is not drawn: ${d.lines()}")
        assertTrue(d.lines().none { it.contains(Char(0x202E)) || it.contains(Char(0x0A)) }, "no override or line break is drawn: ${d.lines()}")
        assertTrue(d.spoken().none { line -> hidden.any { it in line } }, "none is spoken: ${d.spoken()}")
        assertTrue(CLEANED_EMAIL in d.lines().map { plain(it) }, "the cleaned email is its line: ${d.lines()}")
        assertTrue("$ACCOUNT, $CLEANED_EMAIL" in d.spoken(), "the cleaned email is spoken: ${d.spoken()}")
    }

    @Test
    fun lockLinesKeepSmallTextContrastInLight() {
        val d = lock()
        assertTrue(d.background.luminance() >= 0.5f, "the light theme draws light")
        assertLinesReadable(d)
    }

    @Test
    @Config(qualifiers = "+night")
    fun lockLinesKeepSmallTextContrastInDark() {
        val d = lock()
        assertTrue(d.background.luminance() < 0.5f, "the theme draws dark under the night setting")
        assertLinesReadable(d)
    }

    @Test
    fun lockWithNoStoredEmailShowsTheServerLineAlone() {
        val d = lock(email = "")
        assertOriginOwnLine(d, ORIGIN)
        assertNoOldLine(d)
        assertNameNowhere(d, NAME, ORIGIN)
        assertTrue("$SERVER, $ORIGIN" in d.spoken(), "the server is spoken: ${d.spoken()}")
        assertTrue(d.spoken().none { it.startsWith("$ACCOUNT,") }, "no account is named: ${d.spoken()}")
    }

    // ---- the sign-in, where the email is a field of its own ----

    @Test
    fun signInDrawsOnlyTheServerLineBeforeAndAfterTheEmailIsTyped() {
        val on = signIn()
        assertOriginOwnLine(on.drawn, on.origin)
        assertNoOldLine(on.drawn)
        assertNameNotBesideThem(on)
        on.drawn.type(on.drawn.emailField(), on.email)
        assertOriginOwnLine(on.drawn, on.origin)
        assertNoOldLine(on.drawn)
        assertNameNotBesideThem(on)
        assertTrue(on.drawn.lines().none { plain(it) == on.email }, "no account line repeats the typed email: ${on.drawn.lines()}")
    }

    @Test
    fun signInSpeaksOnlyTheServer() {
        val on = signIn()
        on.drawn.type(on.drawn.emailField(), on.email)
        assertTrue("$SERVER, ${on.origin}" in on.drawn.spoken(), "the server is spoken: ${on.drawn.spoken()}")
        assertTrue("$ACCOUNT, ${on.email}" !in on.drawn.spoken(), "no account label repeats the field: ${on.drawn.spoken()}")
    }

    @Test
    fun signInFieldIsMasterPasswordDescribedByTheServerAloneThenByTheTypedEmailAndTheServer() {
        val on = signIn()
        assertLabelAndDescription(on.drawn, "$SERVER, ${on.origin}")
        on.drawn.type(on.drawn.emailField(), on.email)
        assertLabelAndDescription(on.drawn, "$ACCOUNT, ${on.email}, $SERVER, ${on.origin}")
    }

    // ---- one signed-in master-password field ----

    @Test
    fun signedInFieldDrawsTheEmailAndTheFullOriginEachOnALineOfItsOwn() {
        val d = signedInField()
        assertTrue(EMAIL in d.lines().map { plain(it) }, "the email is a line of its own: ${d.lines()}")
        assertOriginOwnLine(d, ORIGIN)
        assertNoOldLine(d)
        assertNameNowhere(d, NAME, ORIGIN)
    }

    @Test
    fun signedInFieldSpeaksTheAccountAndTheServer() {
        val d = signedInField()
        assertTrue("$ACCOUNT, $EMAIL" in d.spoken(), "the account is spoken: ${d.spoken()}")
        assertTrue("$SERVER, $ORIGIN" in d.spoken(), "the server is spoken: ${d.spoken()}")
    }

    @Test
    fun signedInFieldIsMasterPasswordDescribedByBothLines() {
        assertLabelAndDescription(signedInField(), "$ACCOUNT, $EMAIL, $SERVER, $ORIGIN")
    }

    // ---- the kit's password step ----

    @Test
    fun kitPasswordStepDrawsTheEmailAndTheFullOriginEachOnALineOfItsOwn() {
        val on = kit()
        assertTrue(on.email in on.drawn.lines().map { plain(it) }, "the email is a line of its own: ${on.drawn.lines()}")
        assertOriginOwnLine(on.drawn, on.origin)
        assertNoOldLine(on.drawn)
        assertNameNowhere(on.drawn, on.name, on.origin)
    }

    @Test
    fun kitPasswordStepSpeaksTheAccountAndTheServer() {
        val on = kit()
        assertTrue("$ACCOUNT, ${on.email}" in on.drawn.spoken(), "the account is spoken: ${on.drawn.spoken()}")
        assertTrue("$SERVER, ${on.origin}" in on.drawn.spoken(), "the server is spoken: ${on.drawn.spoken()}")
    }

    @Test
    fun kitPasswordStepFieldIsMasterPasswordDescribedByBothLines() {
        val on = kit()
        assertLabelAndDescription(on.drawn, "$ACCOUNT, ${on.email}, $SERVER, ${on.origin}")
    }

    // ---- where a drawn origin breaks ----

    /** [text] laid out as [like] was (the same face, size, density and fonts), [width] wide. */
    private fun measure(like: TextLayoutInput, text: String, width: Int): TextLayoutResult =
        TextMeasurer(like.fontFamilyResolver, like.density, like.layoutDirection).measure(
            text = AnnotatedString(text), style = like.style, overflow = like.overflow, softWrap = like.softWrap,
            maxLines = like.maxLines, constraints = Constraints(maxWidth = width),
        )

    /** Each laid-out line's text, with the zero-width marks and spaces at its end aside. */
    private fun drawnLines(laid: TextLayoutResult): List<String> = (0 until laid.lineCount).map { i ->
        laid.layoutInput.text.text.substring(laid.getLineStart(i), laid.getLineEnd(i)).trimEnd { it.isWhitespace() || it == ZWSP || it == WJ }
    }

    /**
     * No line ends with "-", and every line but the last ends on "/" or ".", unless one part too long for a whole line
     * fills it (it then holds no "/" or "." of its own).
     */
    private fun breaksWell(lines: List<String>): Boolean =
        lines.none { it.endsWith("-") } &&
            lines.dropLast(1).all { it.endsWith("/") || it.endsWith(".") || it.none { c -> c == '/' || c == '.' } }

    /**
     * [address] with a break point BEFORE each "/" and "." after its scheme: the wrong side, fixed here so the
     * contrast below shows what such a break draws on a lookalike host.
     */
    private fun breaksBeforeADot(address: String): String {
        val start = address.indexOf("://").let { if (it < 0) 0 else it + 3 }
        return buildString(address.length + 8) {
            append(address, 0, start)
            for (i in start until address.length) {
                val ch = address[i]
                if ((ch == '.' || ch == '/') && i > start) append(ZWSP)
                append(ch)
            }
        }
    }

    @Test
    fun aLookalikeOriginBreaksOnlyAfterASlashOrADotAndNeverAfterAHyphenAtEveryWidth() {
        val before = ArrayList<List<String>>()
        for (scale in listOf(1f, LARGEST_FONT)) {
            val d = lock(origin = LOOKALIKE_ORIGIN, fontScale = scale)
            val laid = d.layoutOf(assertNotNull(d.carrying(LOOKALIKE_ORIGIN).firstOrNull(), "the origin is drawn: ${d.lines()}"))
            val input = laid.layoutInput
            val drawn = input.text.text
            assertEquals(LOOKALIKE_ORIGIN, plain(drawn), "the whole origin is drawn")
            assertTrue("$SERVER, $LOOKALIKE_ORIGIN" in d.spoken(), "the origin is spoken as held: ${d.spoken()}")
            val lines = drawnLines(laid)
            assertTrue(lines.size > 1, "the origin wraps at font scale $scale: $lines")
            assertTrue(breaksWell(lines), "at font scale $scale: $lines")
            // The same drawn text at every width from the one that holds its longest part to the one that holds it all.
            val narrowest = measure(input, holdHyphens("andvari-pass."), Constraints.Infinity).size.width + 1
            val widest = measure(input, drawn, Constraints.Infinity).size.width
            for (w in narrowest..widest step 2) {
                val at = drawnLines(measure(input, drawn, w))
                assertTrue(breaksWell(at), "at font scale $scale, $w px wide: $at")
                // What a break before each "/" and "." draws at that width, for the contrast below.
                before += drawnLines(measure(input, breaksBeforeADot(LOOKALIKE_ORIGIN), w))
            }
        }
        assertTrue(before.any { plain(it.first()) == "https://andvari-pass.com" }, "a break before a dot ends a line on the lookalike host: ${before.map { plain(it.first()) }.distinct()}")
    }

    // ---- where a drawn email breaks ----

    /**
     * No line ends with "-", and every line but the last ends on "@", "_" or ".", unless one part too long for a
     * whole line fills it (it then holds none of them).
     */
    private fun emailBreaksWell(lines: List<String>): Boolean =
        lines.none { it.endsWith("-") } &&
            lines.dropLast(1).all { line -> (line.isNotEmpty() && line.last() in EMAIL_BREAKS) || line.none { it in EMAIL_BREAKS } }

    @Test
    fun aLongEmailBreaksOnlyAfterAnAtSignAnUnderscoreOrADotAndNeverAfterAHyphen() {
        for (scale in listOf(1f, 1.5f, LARGEST_FONT)) {
            val d = lock(email = LONG_EMAIL, fontScale = scale)
            val laid = d.layoutOf(assertNotNull(d.carrying(LONG_EMAIL).firstOrNull(), "the email is drawn: ${d.lines()}"))
            val input = laid.layoutInput
            val drawn = input.text.text
            assertEquals(LONG_EMAIL, plain(drawn), "the whole email is drawn")
            assertTrue("$ACCOUNT, $LONG_EMAIL" in d.spoken(), "the email is spoken as held: ${d.spoken()}")
            assertLabelAndDescription(d, "$ACCOUNT, $LONG_EMAIL, $SERVER, $ORIGIN")
            val lines = drawnLines(laid)
            assertTrue(lines.size > 1, "the email wraps at font scale $scale: $lines")
            assertTrue(emailBreaksWell(lines), "at font scale $scale: $lines")
            // The same drawn text at every width from the one that holds its longest part to the one that holds it all.
            val narrowest = measure(input, holdHyphens("an-example-company."), Constraints.Infinity).size.width + 1
            val widest = measure(input, drawn, Constraints.Infinity).size.width
            for (w in narrowest..widest step 2) {
                val at = drawnLines(measure(input, drawn, w))
                assertTrue(emailBreaksWell(at), "at font scale $scale, $w px wide: $at")
            }
        }
    }

    // ---- a picture of each screen ----

    /**
     * A picture of every screen this class draws, in [theme], at the phone's width at the usual text size and at the
     * largest: the lock with and without a stored email, the sign-in before and after the email is typed, one
     * signed-in master-password field, the link-device step and the kit's password step.
     */
    private fun pictures(theme: String) {
        for (scale in listOf(1f, LARGEST_FONT)) {
            val size = "360dp-font${scale.toInt()}"
            lock(fontScale = scale).picture("lock-email_${theme}_$size")
            lock(email = "", fontScale = scale).picture("lock-no-email_${theme}_$size")
            val on = signIn(scale)
            on.drawn.picture("sign-in-before-typing_${theme}_$size")
            on.drawn.type(on.drawn.emailField(), on.email)
            on.drawn.picture("sign-in-after-typing_${theme}_$size")
            signedInField(scale).picture("signed-in-field_${theme}_$size")
            linkPassword(scale).picture("link-device-password_${theme}_$size")
            kit(scale).drawn.picture("kit-password_${theme}_$size")
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp")
    fun savesAPictureOfEachScreenInLight() {
        pictures("light")
    }

    @Test
    @Config(qualifiers = "w360dp-h800dp-night")
    fun savesAPictureOfEachScreenInDark() {
        pictures("dark")
    }

    private companion object {
        const val FIELD_LABEL = "Master password"
        const val ACCOUNT = "Account"
        const val SERVER = "Server"
        const val OLD_LINE = "Master password for"
        const val ORIGIN = "https://vault.quill.example"
        const val NAME = "Quillfeather"
        const val EMAIL = "ada@example.com"
        const val TYPED = "bo@example.org"
        const val LONG_ORIGIN =
            "https://a-really-long-name-for-a-vault-server.backup-and-sync-node.kept-by-the-family.in-the-north-wing.example.com:8443"
        const val PUNYCODE_ORIGIN = "https://xn--vault-ffa.example"
        const val LARGEST_FONT = 2f
        const val CLEANED_EMAIL = "ada@example.com"
        const val LOOKALIKE_ORIGIN = "https://andvari-pass.com.evil.example"
        const val LONG_EMAIL = "first_middle-last.name@an-example-company.example.org"

        /** The marks a drawn email line may end on: it breaks after each. */
        val EMAIL_BREAKS = setOf('@', '_', '.')

        /** Where the pictures land: a folder of the build's own output. */
        val PICTURES = File(System.getProperty("andvari.screens.dir") ?: "build/android-screens", "signin-two-lines")
        val ZWSP = Char(0x200B)
        val WJ = Char(0x2060)
        val UNCLEAN_EMAIL = "ad${Char(0x202E)}a@exa${Char(0x200B)}mple${Char(0x0A)}.com"

        /**
         * A drawn text with the marks the screens put in a naming line taken out: the address breaks, and the joiner
         * after each "-".
         */
        fun plain(text: String): String = text.replace(ZWSP.toString(), "").replace(WJ.toString(), "")
    }
}
