package io.silencelen.andvari.app.trust

import io.silencelen.andvari.core.app.AppApi
import io.silencelen.andvari.core.app.AppPhase
import io.silencelen.andvari.core.app.AppPlatform
import io.silencelen.andvari.core.app.AskAgainApi
import io.silencelen.andvari.core.app.AskKeyApi
import io.silencelen.andvari.core.app.AskKeyTurnOn
import io.silencelen.andvari.core.app.AskState
import io.silencelen.andvari.core.app.SecretUse
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.app.fake.FakeScenes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull

/**
 * The fake app interface with the ask key's calls beside it: the engine's side as far as these screens see it. It keeps
 * a public key only while the vault is open, as the engine does, and records every call.
 */
internal class KeyedFake(val fake: FakeAppApi) : AppApi by fake, AskAgainApi by fake, AskKeyApi {
    var kept: ByteArray? = null
    val calls = ArrayList<String>()

    /** The thread the last public key was handed over on. */
    @Volatile var keptOn: Thread? = null

    override fun keepAskPublicKey(spki: ByteArray): Boolean {
        calls += "keepAskPublicKey"
        keptOn = Thread.currentThread()
        if (fake.snapshot.phase != AppPhase.UNLOCKED) return false
        kept = spki
        return true
    }

    override fun askKeyGoneForGood() {
        calls += "askKeyGoneForGood"
        kept = null
    }

    /** The screens never ask this themselves: the switch's stand-in answers its own ask. */
    override fun askToTurnOn(accountId: String, onAnswer: (AskKeyTurnOn?) -> Unit) {
        calls += "askToTurnOn"
        onAnswer(null)
    }

    override fun keepTurnedOnKey(pass: AskKeyTurnOn, spki: ByteArray): Boolean {
        calls += "keepTurnedOnKey"
        return false
    }

    /** As the engine reads it: false while the vault is not open. */
    override fun askPublicKeyKept(accountId: String): Boolean = kept != null && fake.snapshot.phase == AppPhase.UNLOCKED
}

/** The phone's key store as a stand-in: software EC P-256 keys, one per alias, failing as told. */
internal class StandInAskSigner : AskSigner {
    val keys = HashMap<String, KeyPair>()
    val made = ArrayList<String>()
    val deleted = ArrayList<String>()
    var failDelete: Exception? = null

    override fun makeKey(alias: String): ByteArray {
        val pair = KeyPairGenerator.getInstance("EC").run {
            initialize(ECGenParameterSpec("secp256r1"))
            generateKeyPair()
        }
        keys[alias] = pair
        made += alias
        return pair.public.encoded
    }

    /** A key that was there before the test: not counted as made. */
    fun place(alias: String) {
        makeKey(alias)
        made.removeAt(made.size - 1)
    }

    override fun readySignature(alias: String): Signature {
        val pair = keys[alias] ?: throw AskKeyMissingException(alias)
        return Signature.getInstance(AskKey.SIGNATURE_ALGORITHM).apply { initSign(pair.private) }
    }

    override fun deleteKey(alias: String) {
        failDelete?.let { throw it }
        deleted += alias
        keys.remove(alias)
    }

    override fun hasKey(alias: String): Boolean = keys.containsKey(alias)
}

/** The system prompt as a stand-in: answers as told, and counts its showings. */
internal class StandInAskPrompt(var outcome: (Signature) -> AskPromptOutcome) {
    var shown = 0
    val show: suspend (Signature, AskPromptWords) -> AskPromptOutcome = { s, _ ->
        shown++
        outcome(s)
    }
}

/** The Settings calls as a stand-in, with the shapes the app interface gives them; records every call. */
internal class StandInSwitch(private val keys: KeyedFake, private val signer: StandInAskSigner) : FingerprintSwitch {
    val calls = ArrayList<String>()

    /** What the ask of [askThenTurnOn] comes to: true for its yes. */
    var askAnswers: () -> Boolean = { true }

    override fun kept(keys: AskKeyApi, accountId: String): Boolean =
        this.keys.kept != null && signer.keys.containsKey(AskKey.alias(accountId))

    override suspend fun askThenTurnOn(keys: AskKeyApi, accountId: String): Boolean {
        calls += "askThenTurnOn"
        if (!askAnswers()) return false
        val spki = signer.makeKey(AskKey.alias(accountId))
        if (keys.keepAskPublicKey(spki)) return true
        signer.deleteKey(AskKey.alias(accountId))
        return false
    }

    override fun turnOff(keys: AskKeyApi, accountId: String) {
        calls += "turnOff"
        keys.askKeyGoneForGood()
        signer.deleteKey(AskKey.alias(accountId))
    }
}

/**
 * One phone with the fake behind it, the model on [scope], and the fingerprint ask over stand-ins. Its key is made in
 * line here, so each step is done when it returns; a test of the thread a key is made on builds its own ask.
 */
internal class FingerprintAskRig(
    scene: FakeScene = FakeScene.VAULTS,
    scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
) {
    val fake: FakeAppApi = FakeScenes.onPlatform(AppPlatform.ANDROID, scene)
    val api = KeyedFake(fake)
    val model = TrustModel(api, scope, BuildConstants.JOIN_BASE, { 0L })
    val signer = StandInAskSigner()
    val prompt = StandInAskPrompt { AskPromptOutcome.Signed(it) }
    val ask = FingerprintAsk(signer, prompt.show, keyWork = Dispatchers.Unconfined)
    val switch = StandInSwitch(api, signer)
    val owner = Any()
    var shown = 0

    init {
        model.fingerprint.attach(owner, ask, switch)
        model.onSnapshot(api.snapshot)
    }

    val road: FingerprintAskRoad get() = model.fingerprint
    val accountId: String get() = assertNotNull(api.snapshot.account).accountId
    val alias: String get() = AskKey.alias(accountId)

    fun see() = model.onSnapshot(api.snapshot)

    fun asking(): AskState.Asking = assertIs<AskState.Asking>(api.snapshot.ask, "an ask is on show")

    /** A show of a secret is asked for: the ask comes on show and the model sees it. */
    fun showSecret() {
        fake.useSecret("item-1", SecretUse.SHOW) { shown++ }
        see()
    }

    /** The account's fingerprint key went (a new enrolment): the phone holds none, the engine still keeps one. */
    fun keyWentSinceItWasKept() {
        api.kept = ByteArray(1)
        signer.keys.clear()
    }

    /** An ask whose fingerprint key is gone: the prompt finds no key, and the master password ask takes its place. */
    fun askWithTheKeyGone() {
        keyWentSinceItWasKept()
        showSecret()
    }

    fun answer(typed: String) {
        model.answerAsk(typed.toCharArray())
        see()
    }

    fun lock() {
        fake.lock()
        see()
    }

    fun unlock() {
        runBlocking { fake.unlock(assertNotNull(fake.snapshot.locked), FakeScenes.PASSWORD) }
        see()
    }

    fun signOut() {
        runBlocking { fake.signOut() }
        see()
    }

    /** How many keys were made on the phone, on any road. */
    val keysMade: Int get() = signer.made.size

    fun assertNothingMade(why: String) {
        assertEquals(0, keysMade, "$why: no key is made on the phone")
        assertEquals(emptyList(), api.calls.filter { it == "keepAskPublicKey" }, "$why: no public key is handed to the app interface")
    }

    companion object {
        fun main(name: String): String = File("src/main/kotlin/io/silencelen/andvari/app/trust/$name").readText()

        /** Every main source of the Android app, by its path under the module. */
        fun mainSources(): List<File> = File("src/main").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()

        /**
         * [text] with its comments and the insides of its string and character literals blanked out, so only code is
         * searched. Lines stay where they were.
         */
        fun codeOnly(text: String): String {
            val out = StringBuilder(text.length)
            var i = 0
            fun keep(c: Char) = out.append(if (c == '\n') '\n' else ' ')
            while (i < text.length) {
                val c = text[i]
                val next = text.getOrNull(i + 1)
                when {
                    c == '/' && next == '/' -> while (i < text.length && text[i] != '\n') keep(text[i++])
                    c == '/' && next == '*' -> {
                        var depth = 0
                        while (i < text.length) {
                            if (text.startsWith("/*", i)) { depth++; keep(text[i++]); keep(text[i++]); continue }
                            if (text.startsWith("*/", i)) { depth--; keep(text[i++]); keep(text[i++]); if (depth == 0) break; continue }
                            keep(text[i++])
                        }
                    }
                    text.startsWith("\"\"\"", i) -> {
                        out.append("\"\"\""); i += 3
                        while (i < text.length && !text.startsWith("\"\"\"", i)) keep(text[i++])
                        if (i < text.length) { out.append("\"\"\""); i += 3 }
                    }
                    c == '"' || c == '\'' -> {
                        out.append(c); i++
                        while (i < text.length && text[i] != c && text[i] != '\n') {
                            if (text[i] == '\\') keep(text[i++])
                            if (i < text.length) keep(text[i++])
                        }
                        if (i < text.length && text[i] == c) { out.append(c); i++ }
                    }
                    else -> { out.append(c); i++ }
                }
            }
            return out.toString()
        }
    }
}
