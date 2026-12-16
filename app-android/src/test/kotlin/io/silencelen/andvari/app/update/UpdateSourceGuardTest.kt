package io.silencelen.andvari.app.update

import io.silencelen.andvari.app.update.AndroidUpdatesSeam.UPDATES_NAME
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.UPDATE_FILE
import io.silencelen.andvari.app.update.AndroidUpdatesSeam.UPDATE_FOLDER
import io.silencelen.andvari.app.update.UpdateSourceScan.CORE_UPDATE_CALL
import io.silencelen.andvari.app.update.UpdateSourceScan.appCode
import io.silencelen.andvari.app.update.UpdateSourceScan.appFiles
import io.silencelen.andvari.app.update.UpdateSourceScan.installPathFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.installPermissionFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.keyCopyFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.keyShapedFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.moduleFile
import io.silencelen.andvari.app.update.UpdateSourceScan.ownKeyListFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.permissions
import io.silencelen.andvari.app.update.UpdateSourceScan.secondVerifierFindings
import io.silencelen.andvari.app.update.UpdateSourceScan.sourceManifests
import io.silencelen.andvari.app.update.UpdateSourceScan.withoutComments
import io.silencelen.andvari.core.client.UpdateVerify
import io.silencelen.andvari.core.crypto.Bytes
import java.io.File
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * The source guards over the app's own files (main, debug and release), read as text.
 *
 * 1. No install from the app: no AndroidManifest.xml of the module, nor the manifest the build under test merges (debug
 *    or release), asks for REQUEST_INSTALL_PACKAGES or INSTALL_PACKAGES; no code of the app reaches the platform's
 *    installer, the install or unknown-sources intents, the package archive's type or the download manager.
 * 2. One verifier: the update notice's code reaches core's `UpdateVerify.verify` and `UpdateVerify.updatesEnabled`;
 *    nothing in the app calls a second Ed25519 verify; no file holds a copy of a pinned update key; no call of core's
 *    verifier or of its on/off is handed a key list of the app's own; and the update notice's code holds no string
 *    with the shape of a key.
 *
 * Each rule is first proved on planted text, so a scan that sees nothing cannot pass for a clean app. Each guard reads
 * the update notice's own file first: a guard over code that does not exist yet proves nothing.
 */
class UpdateSourceGuardTest {
    /** The update notice's own code: its file, which declares the notice, and every file of its folder. */
    private fun updateCode(): List<Pair<String, String>> {
        val file = moduleFile(UPDATE_FILE)
        assertNotNull(file, "the update notice's code is at $UPDATE_FILE: the guard reads the code it guards")
        assertTrue(Regex("\\b(class|interface|object)\\s+$UPDATES_NAME\\b").containsMatchIn(withoutComments(file.readText())), "$UPDATE_FILE declares $UPDATES_NAME")
        val folder = assertNotNull(moduleFile(UPDATE_FOLDER), "the update notice's folder is $UPDATE_FOLDER")
        return folder.walkTopDown().filter { it.isFile && (it.name.endsWith(".kt") || it.name.endsWith(".java")) }
            .map { it.path to withoutComments(it.readText()) }.toList()
    }

    /**
     * The manifest the build under test merges (the module's own with every library's), as the test task names it: the
     * debug build's for the debug tests, the release build's, the one that ships, for the release tests.
     */
    private fun mergedManifest(): Pair<String, String> {
        val path = System.getProperty("andvari.mergedManifest") ?: fail("the test task names no merged manifest")
        assertTrue("/merged_manifest/" in path.replace('\\', '/'), "the test task names a merged manifest, not a source one: $path")
        val file = File(path)
        assertTrue(file.isFile, "the merged manifest the test task names was built: $path")
        val xml = file.readText()
        assertTrue("<manifest" in xml, "the merged manifest the test task names is a manifest: $path")
        return path to xml
    }

    @Test
    fun theAppAsksForNoInstallPermissionAndHoldsNoInstallPath() {
        // The rules, on planted text.
        val asks = "<manifest>\n  <uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\" />\n" +
            "  <uses-permission-sdk-23\n    android:maxSdkVersion=\"32\"\n    android:name=\"android.permission.INSTALL_PACKAGES\" />\n</manifest>"
        assertEquals(2, installPermissionFindings("planted", asks).size, "the manifest rule finds both install permissions, on one line or over several")
        val quiet = "<manifest>\n  <!-- <uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\" /> -->\n" +
            "  <uses-permission android:name=\"android.permission.REQUEST_INSTALL_PACKAGES\" tools:node=\"remove\" />\n" +
            "  <uses-permission android:name=\"android.permission.INTERNET\" />\n</manifest>"
        assertEquals(emptyList(), installPermissionFindings("planted", quiet), "a comment, and an element that removes the permission from the merge, ask for nothing")
        val code = "fun install(c: Context) {\n  val i = Intent(Intent.ACTION_INSTALL_PACKAGE)\n  i.setDataAndType(uri, \"application/vnd.android.package-archive\")\n" +
            "  c.packageManager.packageInstaller.createSession(p)\n}\n// PackageInstaller and DownloadManager are named here only in a comment\n"
        assertEquals(3, installPathFindings("planted", withoutComments(code)).size, "the code rule finds the install intent, the package type and the installer, and reads no comment")
        assertEquals(1, installPathFindings("planted", "val d = getSystemService(DownloadManager::class.java)").size, "the code rule finds the download manager")

        // The rules read the real files: the app's own permissions are seen.
        val manifests = sourceManifests()
        val main = manifests.firstOrNull { it.first.replace('\\', '/').endsWith("src/main/AndroidManifest.xml") }
        assertTrue(main != null && "android.permission.INTERNET" in permissions(main.second), "the scan reads the app's main manifest and its permissions")

        updateCode()

        val findings = (manifests + mergedManifest()).flatMap { (name, xml) -> installPermissionFindings(name, xml) } +
            appCode().flatMap { (name, code) -> installPathFindings(name, code) }
        assertEquals(emptyList(), findings, "the app asks for no install permission and holds no way to download or install a package")
    }

    @Test
    fun theOnlyVerifyIsCoresAndTheAppHoldsNoUpdateKeyOfItsOwn() {
        // The pinned keys as text: as pinned, in standard base64 with and without padding, and in hex.
        val forms = (
            UpdateVerify.PINNED.flatMap { k ->
                val raw = Bytes.fromB64(k)
                val std = Base64.getEncoder().encodeToString(raw)
                listOf(k, std, std.trimEnd('='), Bytes.toHexLower(raw), Bytes.toHexLower(raw).uppercase())
            } + UpdateVerify.TEST_PUBKEY
            ).distinct()
        assertTrue(UpdateVerify.PINNED.isNotEmpty() && forms.containsAll(UpdateVerify.PINNED) && UpdateVerify.TEST_PUBKEY in forms, "rig: every pinned key, and the test key, have their written forms")

        // The rules, on planted text.
        val planted = withoutComments(
            "val ok = crypto.signVerifyDetached(pk, sig, raw)\n// crypto.signVerifyDetached in a comment is not a call\n" +
                "val v = Signature.getInstance(\"Ed25519\")\n",
        )
        assertEquals(2, secondVerifierFindings("planted", planted).size, "the verifier rule finds the provider's own verify and the platform's Ed25519, and reads no comment")
        val calls = withoutComments(
            "a(UpdateVerify.verify(crypto, raw, sig))\nb(UpdateVerify.updatesEnabled())\nc(UpdateVerify.verify(crypto, raw, sig, pinned))\n" +
                "d(UpdateVerify.verify(crypto, raw, sig, listOf(\"key\")))\ne(UpdateVerify.updatesEnabled(listOf(myKey)))\n" +
                "f(UpdateVerify.verify(crypto, raw,\n    sig, setOf(KEY)))\n",
        )
        assertEquals(6, CORE_UPDATE_CALL.findAll(calls).count(), "the call rule sees every call of core's verifier and its on/off")
        assertEquals(3, ownKeyListFindings("planted", calls).size, "a key list written in the call is found; core's own set, or a set passed in, is not")
        val key = ByteArray(32) { (it * 13 + 5).toByte() }
        val shaped = "val a = \"${Bytes.toB64(key)}\"\nval b = \"${Base64.getEncoder().encodeToString(key)}\"\n" +
            "val c = \"${Bytes.toHexLower(key)}\"\nval d = \"${"x".repeat(43)}\"\n"
        assertEquals(3, keyShapedFindings("planted", withoutComments(shaped)).size, "the key rule finds a key in base64url, base64 and hex, and not a run of one letter")
        assertTrue(keyCopyFindings("planted", "const val K = \"${UpdateVerify.PINNED.first()}\"", forms).isNotEmpty(), "a copy of the pinned key is found")

        // The update notice's own code reaches core's verifier and core's on/off.
        val update = updateCode()
        val updateText = update.joinToString("\n") { it.second }
        assertTrue(Regex("\\bUpdateVerify\\s*\\.\\s*verify\\s*\\(").containsMatchIn(updateText), "the update notice verifies with core's UpdateVerify.verify")
        assertTrue(Regex("\\bUpdateVerify\\s*\\.\\s*updatesEnabled\\s*\\(").containsMatchIn(updateText), "the update notice is switched by core's UpdateVerify.updatesEnabled")

        val findings = appCode().flatMap { (name, code) -> secondVerifierFindings(name, code) + ownKeyListFindings(name, code) } +
            appFiles().flatMap { (name, text) -> keyCopyFindings(name, text, forms) } +
            update.flatMap { (name, code) -> keyShapedFindings(name, code) }
        assertEquals(emptyList(), findings, "one verifier, core's, over core's pinned keys: no second verify, no copy of a key, no key list of the app's own")
    }
}
