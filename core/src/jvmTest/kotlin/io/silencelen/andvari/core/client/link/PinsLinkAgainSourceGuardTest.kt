package io.silencelen.andvari.core.client.link

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import io.silencelen.andvari.core.client.link.PinsLinkAgainSeam as Seam

/**
 * Source guards for contact pins, over the main sources of core (every source set that ships), the Android and desktop
 * apps, the iPhone app's Swift targets, the command-line tool and the server, over spec 03 and over the account-state
 * vectors' generators:
 *
 * 1. Every vault-log host answers `currentContact` through the one shared reader ([Seam.SHARED_READER_CALL]) and computes
 *    no key, hash or anchor of its own, so no host can hand the engine a key the shared reader did not check.
 * 2. A contact record is constructed only at [Seam.CONTACT_RECORD_SITES]: no new place pins a contact without the checks
 *    the engine tests hold.
 * 3. The account's own ML-KEM public key is handed to a new identity and to a renamed link account as a copy, or the link
 *    account's key field says in its KDoc that it may be a shared view of public bytes.
 * 4. No source names a sealer of link answers without the key (`LinkAnswer.seal`): there is none, and a KDoc that names
 *    one misleads the next change.
 * 5. Spec 03's creator order spells out the frame magic first and the split second, before the parse verdicts.
 * 6. `next/accountstate.json` is made by the independent oracle, which knows a contact's `kemKey` and `pqSig`, and never by
 *    the engine's own generator.
 *
 * A net for the commonest slips, read from source with patterns, not a proof. Each scanner is first run on planted text,
 * so a scanner that finds nothing because it is broken goes red. Change a list, pattern or assertion only with a written
 * security review.
 */
class PinsLinkAgainSourceGuardTest {
    private val repo = File(System.getProperty("andvari.vectors.dir") ?: error("andvari.vectors.dir not set")).resolve("../..").canonicalFile

    private val core = "core/src/commonMain/kotlin/io/silencelen/andvari/core/"

    private val roots = listOf(
        "core/src/commonMain", "core/src/jvmMain", "core/src/jvmShared", "core/src/androidMain", "core/src/iosMain",
        "app-android/src/main", "app-desktop/src/main", "tools/andvari-cli/src/main", "server/src/main",
        "app-ios/Andvari", "app-ios/AndvariAutoFill", "app-ios/AndvariSafari",
    )
    private val optionalRoots = listOf("core/src/iosArm64Main", "core/src/iosSimulatorArm64Main")
    private val skipDirs = setOf(".git", "build", "node_modules", ".gradle", ".idea", "out", "dist", "Pods", "DerivedData", ".kotlin")

    private fun isTestPath(rel: String): Boolean =
        Regex("""(^|/)src/[^/]*([Tt]est)[^/]*/""").containsMatchIn(rel) || Regex("""(^|/)[^/]*Tests/""").containsMatchIn(rel)

    private fun mainSources(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (r in roots + optionalRoots) {
            val dir = repo.resolve(r)
            if (r in roots) assertTrue(dir.isDirectory, "the scan found $r")
            if (!dir.isDirectory) continue
            dir.walkTopDown().onEnter { it.name !in skipDirs }.filter { it.isFile && (it.extension == "kt" || it.extension == "swift") }.forEach { f ->
                val rel = f.relativeTo(repo).invariantSeparatorsPath
                if (!isTestPath(rel)) out[rel] = f.readText()
            }
        }
        assertTrue(out.size > 300, "the walk found the main sources (${out.size} files)")
        for (must in Seam.HOST_FILES + Seam.CONTACT_RECORD_SITES + listOf(Seam.ONBOARDING_SOURCE, Seam.ENGINE_VAULT_SOURCE, Seam.LINK_STORES_SOURCE)) {
            assertTrue(must in out, "the walk reached $must (a listed file that is gone is a list change)")
        }
        return out
    }

    private fun read(rel: String): String {
        val f = repo.resolve(rel)
        assertTrue(f.isFile, "found $rel")
        return f.readText()
    }

    /** [text] without comments: a name in a comment is not a use. Strings stay. */
    private fun code(text: String): String =
        text.replace(Regex("""/\*.*?\*/""", RegexOption.DOT_MATCHES_ALL), " ").lines().joinToString("\n") { line ->
            val i = line.indexOf("//")
            if (i >= 0 && line.lastIndexOf('"', i) < 0) line.substring(0, i) else line
        }

    // ------------------------------------------------------------------ 1. one shared reader of a pin

    /** The body of a host's `currentContact`, from its signature up to the next member of the host (or the end). */
    private fun currentContactBody(text: String): String? {
        val c = code(text)
        val at = Regex("""override\s+fun\s+currentContact\s*\(""").find(c) ?: return null
        val next = Regex("""\n\s*override\s+fun\s""").find(c, at.range.last + 1)
        return c.substring(at.range.first, next?.range?.first ?: c.length)
    }

    /** Why a host's `currentContact` is not the shared reader alone, or null when it is. */
    private fun hostFault(text: String): String? {
        val body = currentContactBody(text) ?: return "no currentContact"
        if (Seam.SHARED_READER_CALL !in body) return "does not call the shared reader"
        for (own in listOf("sha256", "kemKey", "ekPasses", "identityPub", "store.local", "currentFor")) {
            if (own in body) return "computes $own itself"
        }
        return null
    }

    @Test fun theHostScannerFindsPlantedOnes() {
        val shared = "override fun currentContact(userId: String) = ${Seam.SHARED_READER_CALL}userId)\n    override fun labelFor(u: String) = null\n"
        val own = "override fun currentContact(userId: String): Pair<String, Boolean>? {\n val r = store.local().contacts[userId] ?: return null\n" +
            " return if (contacts.currentFor(userId, r.identityPub) != null) r.identityPub to r.compared else null\n }\n override fun labelFor(u: String) = null\n"
        val mixed = "override fun currentContact(userId: String) = ${Seam.SHARED_READER_CALL}userId)?.takeIf { crypto.sha256(it.ek!!).size == 32 }\n"
        assertEquals(null, hostFault(shared))
        assertEquals("does not call the shared reader", hostFault(own))
        assertEquals("computes sha256 itself", hostFault(mixed))
        assertEquals("no currentContact", hostFault("val x = 1\n"))
        assertEquals(null, hostFault("// override fun currentContact(u: String) = store.local()\n$shared"), "a comment is not a use")
    }

    @Test fun everyHostAnswersThroughTheOneSharedReader() {
        val files = mainSources()
        val faults = Seam.HOST_FILES.mapNotNull { f -> hostFault(files.getValue(f))?.let { "$f: $it" } }
        assertEquals(emptyList(), faults)
    }

    // ------------------------------------------------------------------ 2. contact records made only at the listed sites

    private val contactRecordMade = Regex("""\bContactRecord\s*\(""")

    private fun recordHits(files: Map<String, String>): List<String> =
        files.filter { (rel, text) -> rel !in Seam.CONTACT_RECORD_SITES && contactRecordMade.containsMatchIn(code(text)) }.keys.toList()

    @Test fun theRecordScannerFindsPlantedOnes() {
        val planted = mapOf(
            core + "app/engine/Planted.kt" to "val r = ContactRecord(id, key, label, verifiedAt = 1, compared = false, madeOn = d)\n",
            core + "client/link/Planted.kt" to "val r = io.silencelen.andvari.core.client.state.ContactRecord (id, key)\n",
            core + "client/link/Fine.kt" to "val r: ContactRecord? = null\nval s = r?.copy(compared = true)\n",
            core + "client/link/Comment.kt" to "// ContactRecord(id, key)\nval x = 1\n",
            Seam.CONTACT_RECORD_SITES.last() to "val r = ContactRecord(id, key)\n",
        )
        assertEquals(listOf(core + "app/engine/Planted.kt", core + "client/link/Planted.kt"), recordHits(planted))
    }

    @Test fun contactRecordsAreMadeOnlyAtTheListedSites() {
        assertEquals(emptyList(), recordHits(mainSources()), "a new pin site needs a written security review")
    }

    // ------------------------------------------------------------------ 3. the account's own key handed out as a copy

    /** A new identity built with the KEM pair's public key itself, not a copy. */
    private val onboardingView = Regex("""\bNewIdentity\s*\([^)]*\b\w+\.publicKey\s*\)""")

    /** A link account built from another link account's key itself, not a copy. */
    private val engineView = Regex("""\bLinkAccount\s*\([^)]*\b\w+\.ek\s*,""")

    /** The key field's KDoc in the link account says the bytes may be a shared view. */
    private val sharedViewKdoc = Regex("""/\*\*(?:(?!\*/).)*shared view(?:(?!\*/).)*\*/\s*internal\s+val\s+ek\b""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    private fun handOutFault(onboarding: String, engineVault: String, linkStores: String): String? {
        if (sharedViewKdoc.containsMatchIn(linkStores)) return null
        val views = listOfNotNull(
            "a new identity".takeIf { onboardingView.containsMatchIn(code(onboarding)) },
            "a renamed link account".takeIf { engineView.containsMatchIn(code(engineVault)) },
        )
        return if (views.isEmpty()) null else "the key itself, not a copy, goes to " + views.joinToString(" and ")
    }

    @Test fun theHandOutScannerFindsPlantedOnes() {
        val viewOnboarding = "val auth = target.auth(NewIdentity(userId, identity.publicKey, signing, form.displayName, kem.publicKey))\n"
        val copyOnboarding = "val auth = target.auth(NewIdentity(userId, identity.publicKey, signing, form.displayName, kem.publicKey.copyOf()))\n"
        val viewEngine = "link = LinkAccount(l.origin, l.emailNorm, l.userId, l.deviceId, name, l.uvk, l.identity, l.signing, l.ek, l.store, l.personalVaultId)\n"
        val copyEngine = "link = LinkAccount(l.origin, l.emailNorm, l.userId, l.deviceId, name, l.uvk, l.identity, l.signing, l.ek.copyOf(), l.store, l.personalVaultId)\n"
        val plainKdoc = "    /** The account's key. */\n    internal val ek: ByteArray,\n"
        val viewKdoc = "    /**\n     * The account's key; may be a shared view of public bytes.\n     */\n    internal val ek: ByteArray,\n"
        assertEquals("the key itself, not a copy, goes to a new identity and a renamed link account", handOutFault(viewOnboarding, viewEngine, plainKdoc))
        assertEquals("the key itself, not a copy, goes to a renamed link account", handOutFault(copyOnboarding, viewEngine, plainKdoc))
        assertEquals(null, handOutFault(copyOnboarding, copyEngine, plainKdoc))
        assertEquals(null, handOutFault(viewOnboarding, viewEngine, viewKdoc))
    }

    @Test fun theAccountsOwnKeyIsHandedOutAsACopy() {
        val files = mainSources()
        assertEquals(null, handOutFault(files.getValue(Seam.ONBOARDING_SOURCE), files.getValue(Seam.ENGINE_VAULT_SOURCE), files.getValue(Seam.LINK_STORES_SOURCE)))
    }

    // ------------------------------------------------------------------ 4. no keyless answer sealer named anywhere

    /** `LinkAnswer.seal` not followed by more of a name (the keyed sealer is `sealKeyed`); comments included. */
    private val keylessAnswerSeal = Regex("""\bLinkAnswer\s*\.\s*seal\b""")

    private fun keylessHits(files: Map<String, String>): List<String> = files.filter { (_, text) -> keylessAnswerSeal.containsMatchIn(text) }.keys.toList()

    @Test fun theKeylessSealerScannerFindsPlantedOnes() {
        val planted = mapOf(
            core + "client/link/A.kt" to "// Only the answer key (LinkAnswer.seal reads that): no offer key.\n",
            core + "client/link/B.kt" to "val e = LinkAnswer.seal(crypto, keys, frame)\n",
            core + "client/link/C.kt" to "val e = LinkAnswer.sealKeyed(crypto, keys, frame, ek)\n/** [LinkAnswer.sealKeyed] */\n",
        )
        assertEquals(listOf(core + "client/link/A.kt", core + "client/link/B.kt"), keylessHits(planted))
    }

    @Test fun noSourceNamesAKeylessAnswerSealer() {
        assertEquals(emptyList(), keylessHits(mainSources()), "comments included: the only answer sealer carries the key")
    }

    // ------------------------------------------------------------------ 5. spec 03's creator order

    /** The creator paragraph of spec 03's link checks, up to the next blank line. */
    private fun creatorParagraph(spec: String): String? {
        val at = spec.indexOf("**Creator**, processing `GET /links/answers`")
        if (at < 0) return null
        val end = spec.indexOf("\n\n", at)
        return spec.substring(at, if (end < 0) spec.length else end)
    }

    /** Why the paragraph does not name magic first and the split second, before the parse verdicts; null when it does. */
    private fun orderFault(paragraph: String?): String? {
        if (paragraph == null) return "no creator paragraph"
        val order = listOf("`unopenable`", "`unknown_format`", "`bad_frame`", "`needs_newer_andvari`", "`kem_mismatch`")
        val at = order.map { paragraph.indexOf(it) }
        order.forEachIndexed { i, v -> if (at[i] < 0) return "does not name $v" }
        for (i in 1 until order.size) if (at[i - 1] >= at[i]) return "${order[i - 1]} is not before ${order[i]}"
        return null
    }

    @Test fun theOrderScannerFindsPlantedOnes() {
        val good = "**Creator**, processing `GET /links/answers`, in order: `unknown_link`; `unopenable`; `unknown_format` (no frame magic); " +
            "`bad_frame` (too short for frame and key); the parse verdicts (a filled place is `needs_newer_andvari`); `kem_mismatch`.\n\nNext."
        val stale = "**Creator**, processing `GET /links/answers`, in order: `unknown_link`; `unopenable`; the parse verdicts (a filled place is " +
            "`needs_newer_andvari`); `kem_mismatch`.\n\n`unknown_format` and `bad_frame` elsewhere."
        val swapped = good.replace("`unknown_format` (no frame magic); `bad_frame` (too short for frame and key)", "`bad_frame` (too short); `unknown_format` (no magic)")
        assertEquals(null, orderFault(creatorParagraph(good)))
        assertEquals("does not name `unknown_format`", orderFault(creatorParagraph(stale)))
        assertEquals("`unknown_format` is not before `bad_frame`", orderFault(creatorParagraph(swapped)))
        assertEquals("no creator paragraph", orderFault(creatorParagraph("nothing")))
    }

    @Test fun specThreeNamesTheCreatorsMagicFirstAndTheSplitSecond() {
        assertEquals(null, orderFault(creatorParagraph(read("spec/03-wire-protocol.md"))))
    }

    // ------------------------------------------------------------------ 6. the account-state vectors' maker

    @Test fun theOracleWritesContactKeysAndTheEnginesGeneratorDoesNot() {
        val oracle = read(Seam.ORACLE_ACCOUNT_STATE)
        assertTrue(read(Seam.ORACLE_ACCOUNT_STATE_FILE).contains("next/accountstate.json"), "the oracle writes the file")
        assertTrue("kemKey" in oracle, "the oracle knows a contact's full ML-KEM key")
        assertTrue("pqSig" in oracle, "and its post-quantum signature place")
        val generator = repo.resolve("tools/vector-gen/src")
        assertTrue(generator.isDirectory)
        val writers = generator.walkTopDown().filter { it.isFile && it.extension == "kt" && "accountstate.json" in it.readText() }.map { it.name }.toList()
        assertEquals(emptyList(), writers, "the engine's own generator never writes the account-state vectors")
    }
}
