package io.silencelen.andvari.app.passkey

import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Resources
import android.content.pm.Signature
import android.content.pm.SigningInfo
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OutcomeReceiver
import androidx.biometric.BiometricManager
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.domerrors.NotAllowedError
import androidx.credentials.exceptions.domerrors.SecurityError
import androidx.credentials.exceptions.publickeycredential.GetPublicKeyCredentialDomException
import androidx.credentials.provider.BeginGetCredentialRequest
import androidx.credentials.provider.BeginGetCredentialResponse
import androidx.credentials.provider.BeginGetPublicKeyCredentialOption
import androidx.credentials.provider.CallingAppInfo
import androidx.credentials.provider.ProviderGetCredentialRequest
import androidx.credentials.provider.PublicKeyCredentialEntry
import androidx.fragment.app.FragmentActivity
import io.silencelen.andvari.app.autofill.ContentFillSession
import io.silencelen.andvari.app.autofill.OneUseTokens
import io.silencelen.andvari.app.store.ROBOLECTRIC_SDK
import io.silencelen.andvari.core.app.PasskeyOffer
import io.silencelen.andvari.core.app.content.VaultContent
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.passkey.PasskeyKeyRecord
import io.silencelen.andvari.core.client.passkey.toKeyRecord
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSigningInfo
import java.lang.reflect.Proxy
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.Provider
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Signing in with a passkey through Android's Credential Manager: what the first query answers (an unlock row while
 * locked, one entry per offerable passkey while open, nothing for a malformed request, never a network call), and what
 * the press on an entry does (the one-use value spent first, the caller checked only after the pick, the key used once
 * and wiped, nothing written to the vault). Runs on the real androidx provider classes (Robolectric at
 * [ROBOLECTRIC_SDK]); the system's own sheet and a real phone's biometric prompt are not reached here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [ROBOLECTRIC_SDK])
class PasskeySignInTest {

    @After
    fun reset() = PasskeySeams.reset()

    // ---- fakes ----

    /** Counts every question to the site; answers [answer]. */
    private class CountingSite(private val answer: Boolean) : SiteVouching {
        val calls = AtomicInteger()
        override fun vouches(rpId: String, packageName: String, certFingerprint: String): Boolean {
            calls.incrementAndGet()
            return answer
        }
    }

    /**
     * The vault as the sign-in sees it: the two reads answer from [offers] and [records]; every other member (each one
     * that writes among them) is counted in [otherCalls] and refused.
     */
    private class CountingVault(val offers: List<PasskeyOffer>, val records: Map<Pair<String, String>, PasskeyRecord>) {
        val otherCalls = mutableListOf<String>()
        val askedRpIds = mutableListOf<String?>()
        val content: VaultContent = Proxy.newProxyInstance(
            VaultContent::class.java.classLoader,
            arrayOf(VaultContent::class.java),
        ) { _, method, args ->
            when (method.name) {
                "offerablePasskeys" -> {
                    val rpId = args?.get(0) as String?
                    askedRpIds += rpId
                    offers.filter { rpId == null || it.rpId == rpId }
                }
                "passkeyForSigning" -> records[(args!![0] as String) to (args[1] as String)]
                "toString" -> "CountingVault"
                "hashCode" -> 7
                "equals" -> false
                else -> {
                    otherCalls += method.name
                    throw UnsupportedOperationException(method.name)
                }
            }
        } as VaultContent
    }

    private class Answer<R, E : Throwable> : OutcomeReceiver<R, E> {
        val results = mutableListOf<R>()
        val errors = mutableListOf<E>()
        override fun onResult(result: R) { results += result }
        override fun onError(error: E) { errors += error }
    }

    // ---- data ----

    private val b64 = Base64.getUrlEncoder().withoutPadding()
    private val challenge = ByteArray(16) { it.toByte() }
    private val credA = ByteArray(16) { 1 }
    private val credB = ByteArray(16) { 2 }
    private val handle = byteArrayOf(9, 8, 7)

    // The key is made as Android makes it: by Conscrypt, Android's own provider, whose PKCS#8 form is the one the vault
    // keeps and reads. Conscrypt is named for this one call and never installed, so the JVM's own providers stay first
    // for every other test (app-android/build.gradle.kts, robolectric.conscryptMode).
    private val conscrypt = Class.forName("org.conscrypt.OpenSSLProvider").getDeclaredConstructor().newInstance() as Provider

    private fun keyPair(): KeyPair = KeyPairGenerator.getInstance("EC", conscrypt).apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private fun record(cred: ByteArray, kp: KeyPair, rpId: String = "example.com") = PasskeyRecord(
        credentialId = b64.encodeToString(cred), rpId = rpId, userHandle = b64.encodeToString(handle),
        userName = "pat", alg = -7, privateKey = b64.encodeToString(kp.private.encoded), createdAt = 1,
    )

    private fun offer(item: String, cred: ByteArray, user: String = "pat", rpId: String = "example.com") =
        PasskeyOffer(item, b64.encodeToString(cred), rpId, b64.encodeToString(handle), user, null, 1)

    private fun getJson(rpId: String = "example.com", allow: List<ByteArray> = emptyList(), uv: String? = null): String {
        val allowJson = allow.joinToString(",") { """{"type":"public-key","id":"${b64.encodeToString(it)}"}""" }
        val uvJson = if (uv == null) "" else ""","userVerification":"$uv""""
        return """{"challenge":"${b64.encodeToString(challenge)}","rpId":"$rpId","allowCredentials":[$allowJson]$uvJson}"""
    }

    private val appCaller = CallingAppInfo("com.example.app", SigningInfo())

    private fun beginRequest(vararg json: String, caller: CallingAppInfo = appCaller) = BeginGetCredentialRequest(
        json.mapIndexed { i, j -> BeginGetPublicKeyCredentialOption(Bundle(), "opt-$i", j) }, caller,
    )

    private fun begin(request: BeginGetCredentialRequest): BeginGetCredentialResponse {
        val service = Robolectric.buildService(AndvariPasskeyService::class.java).create().get()
        val answer = Answer<BeginGetCredentialResponse, GetCredentialException>()
        service.onBeginGetCredentialRequest(request, CancellationSignal(), answer)
        assertEquals(emptyList(), answer.errors, "the first query is never answered with an error")
        val response = answer.results.single()
        // The rule itself, with the library's own label for an entry (Robolectric here has no library resources, so
        // an entry built on the service's context fails and the service's guard answers with nothing).
        val direct = PasskeyEntries.answer(withEntryLabel(service), request, PasskeySeams.access(service))
        assertEquals(direct.authenticationActions.size, response.authenticationActions.size, "the service answers as the rule does")
        return direct
    }

    /** [base], with a stand-in for any string resource this test run lacks (the entry's type label). */
    private fun withEntryLabel(base: Context): Context = object : ContextWrapper(base) {
        private val res = object : Resources(base.resources.assets, base.resources.displayMetrics, base.resources.configuration) {
            override fun getString(id: Int): String = runCatching { base.resources.getString(id) }.getOrDefault("label")
            override fun getText(id: Int): CharSequence = runCatching { base.resources.getText(id) }.getOrDefault("label")
        }

        override fun getResources(): Resources = res
    }

    private fun entries(r: BeginGetCredentialResponse) = r.credentialEntries.map { assertIs<PublicKeyCredentialEntry>(it) }

    // ---- the first query ----

    @Test
    fun lockedTheFirstQueryAnswersOneUnlockActionNoEntriesAndAsksNoSite() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        PasskeySeams.access = { ContentFillSession.Access.Locked }
        val r = begin(beginRequest(getJson(), getJson("other.example.org")))
        assertEquals(1, r.authenticationActions.size, "one unlock row for the whole request")
        assertTrue(r.credentialEntries.isEmpty() && r.actions.isEmpty(), "no entry while locked")
        val pi = r.authenticationActions.single().pendingIntent
        val shadow = shadowOf(pi)
        assertEquals(PasskeyUnlockActivity::class.java.name, shadow.savedIntent.component?.className)
        assertTrue(shadow.flags and PendingIntent.FLAG_MUTABLE != 0, "the system fills the request into it")
        assertEquals(0, shadow.flags and PendingIntent.FLAG_ONE_SHOT, "never one-shot")
        assertTrue(PasskeyTokens.unlocks.isLive(PasskeyTokens.of(shadow.savedIntent)), "a live one-use value is baked in")
        assertEquals(0, site.calls.get(), "no site is asked while locked")
    }

    @Test
    fun openTheFirstQueryOffersTheRpIdsPasskeysOnlyAndAsksNoSite() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        val vault = CountingVault(
            listOf(offer("i1", credA, "pat"), offer("i2", credB, "sam"), offer("i3", ByteArray(16) { 3 }, "kim", rpId = "other.example.org")),
            emptyMap(),
        )
        PasskeySeams.access = { ContentFillSession.Access.Open(vault.content) }
        val r = begin(beginRequest(getJson()))
        val e = entries(r)
        assertEquals(listOf("pat", "sam"), e.map { it.username.toString() }, "the rpId's passkeys, usernames as titles")
        assertEquals(setOf<String?>("example.com"), vault.askedRpIds.toSet(), "only the request's rpId is asked for")
        assertTrue(r.authenticationActions.isEmpty())
        val shadows = e.map { shadowOf(it.pendingIntent) }
        shadows.forEach {
            assertTrue(it.flags and PendingIntent.FLAG_MUTABLE != 0)
            assertEquals(0, it.flags and PendingIntent.FLAG_ONE_SHOT)
            assertEquals(PasskeyGetActivity::class.java.name, it.savedIntent.component?.className)
            assertTrue(PasskeyTokens.picks.isLive(PasskeyTokens.of(it.savedIntent)))
        }
        assertNotEquals(shadows[0].requestCode, shadows[1].requestCode, "each entry its own request code")
        assertEquals(listOf("i1", "i2"), shadows.map { PasskeyEntries.itemOf(it.savedIntent) })
        assertEquals(listOf(b64.encodeToString(credA), b64.encodeToString(credB)), shadows.map { PasskeyEntries.credentialIdOf(it.savedIntent) })
        assertEquals(emptyList(), vault.otherCalls, "nothing but the offer list is read, nothing written")
        assertEquals(0, site.calls.get(), "no site is asked while open")
    }

    @Test
    fun openTheAllowListFiltersAndARepeatedOptionIsNotOfferedTwice() {
        val vault = CountingVault(listOf(offer("i1", credA), offer("i2", credB, "sam")), emptyMap())
        PasskeySeams.access = { ContentFillSession.Access.Open(vault.content) }
        PasskeySeams.site = CountingSite(true)
        val r = begin(beginRequest(getJson(allow = listOf(credB)), getJson(allow = listOf(credB))))
        assertEquals(listOf("sam"), entries(r).map { it.username.toString() })
    }

    @Test
    fun aMalformedRequestGetsNothingLockedOrOpen() {
        // Text that is no JSON object never reaches the provider (the option refuses it); the parser refuses it too.
        for (text in listOf(null, "", "not json", "[]", "\"x\"", """{"challenge":"AAEC","rpId":"example.com"""")) {
            assertEquals(null, PasskeyGetJson.parse(text), text)
        }
        val bad = listOf(
            """{"rpId":"example.com"}""", """{"challenge":"AAEC","rpId":7}""",
            """{"challenge":"AAEC","rpId":""}""", """{"challenge":"AAEC","rpId":"example.com","allowCredentials":{}}""",
            """{"challenge":"AAEC","rpId":"example.com","allowCredentials":[{"type":"public-key","id":"**"}]}""",
            """{"challenge":"AAEC","rpId":"example.com","allowCredentials":[{"type":"public-key"}]}""",
            """{"challenge":"A A","rpId":"example.com"}""", """{"challenge":"AAEC","rpId":"Example.com"}""",
        )
        val vault = CountingVault(listOf(offer("i1", credA)), emptyMap())
        for (access in listOf(ContentFillSession.Access.Locked, ContentFillSession.Access.Open(vault.content))) {
            PasskeySeams.access = { access }
            for (json in bad) {
                val r = begin(beginRequest(json))
                assertTrue(r.credentialEntries.isEmpty() && r.authenticationActions.isEmpty() && r.actions.isEmpty(), json)
            }
        }
        assertEquals(emptyList<String?>(), vault.askedRpIds, "a malformed request never reaches the vault")
    }

    @Test
    fun theFirstQueryForAnAppCallerAndAnyRpIdNeverAsksASite() {
        val site = CountingSite(true)
        PasskeySeams.site = site
        val signed = signing(listOf(Signature(byteArrayOf(1, 2, 3))))
        val caller = CallingAppInfo("com.example.anyapp", signed)
        val vault = CountingVault(listOf(offer("i1", credA, rpId = "victim.example.net")), emptyMap())
        for (access in listOf(ContentFillSession.Access.Locked, ContentFillSession.Access.Open(vault.content))) {
            PasskeySeams.access = { access }
            for (rpId in listOf("victim.example.net", "attacker.example.org", "example.com")) begin(beginRequest(getJson(rpId), caller = caller))
        }
        assertEquals(0, site.calls.get(), "the first query asks no site, locked or open")
    }

    // ---- the pick ----

    private fun signing(signers: List<Signature>): SigningInfo = SigningInfo().also {
        val shadow = Shadow.extract<ShadowSigningInfo>(it)
        shadow.setSignatures(signers.toTypedArray())
        shadow.setPastSigningCertificates(signers.toTypedArray())
    }

    private val appCert = Signature(byteArrayOf(5, 6, 7, 8))
    private val signedApp = CallingAppInfo("com.example.app", signing(listOf(appCert)))
    private val browserHash = ByteArray(32) { 0x42 }

    private fun provider(json: String, caller: CallingAppInfo = signedApp, hash: ByteArray? = null) =
        ProviderGetCredentialRequest(listOf(GetPublicKeyCredentialOption(json, hash)), caller)

    private class Picked(val step: PasskeyStep, val checks: Int)

    private fun pick(
        vault: CountingVault,
        request: ProviderGetCredentialRequest?,
        oneUse: String?,
        tokens: OneUseTokens,
        check: (CallingAppInfo, String) -> CallerVerdict,
        item: String = "i1",
        cred: ByteArray = credA,
    ): Picked {
        val n = AtomicInteger()
        val step = PasskeySignIn.pick(item, b64.encodeToString(cred), oneUse, tokens, request, vault.content) { c, rp -> n.incrementAndGet(); check(c, rp) }
        return Picked(step, n.get())
    }

    private fun tokens() = OneUseTokens(8) { "t" + System.nanoTime() }

    private val browser: (CallingAppInfo, String) -> CallerVerdict = { _, _ -> CallerVerdict.Browser("https://example.com", "com.android.chrome") }

    private fun signedVault(kp: KeyPair, rpId: String = "example.com") =
        CountingVault(listOf(offer("i1", credA)), mapOf(("i1" to b64.encodeToString(credA)) to record(credA, kp, rpId)))

    private fun verify(kp: KeyPair, authData: ByteArray, clientDataHash: ByteArray, sig: ByteArray): Boolean =
        java.security.Signature.getInstance("SHA256withECDSA").run {
            initVerify(kp.public)
            update(authData + clientDataHash)
            verify(sig)
        }

    private fun responseOf(step: PasskeyStep): JsonObject =
        Json.parseToJsonElement(assertIs<PasskeyStep.Answer>(step).responseJson).jsonObject["response"]!!.jsonObject

    private fun field(o: JsonObject, name: String): ByteArray = Base64.getUrlDecoder().decode(o[name]!!.jsonPrimitive.content)

    @Test
    fun aReusedOrForgedOneUseValueIsRefusedBeforeTheCallerIsCheckedAndNothingIsSigned() {
        val kp = keyPair()
        val vault = signedVault(kp)
        val t = tokens()
        val live = t.mint()
        val first = pick(vault, provider(getJson(), hash = browserHash), live, t, browser)
        assertIs<PasskeyStep.Ready>(first.step)
        for (value in listOf(live, "forged", null)) {
            val again = pick(vault, provider(getJson(), hash = browserHash), value, t, browser)
            assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(again.step).error)
            assertEquals(0, again.checks, "the caller is not checked for a spent or unknown value")
        }
        assertEquals(emptyList(), vault.otherCalls)
    }

    @Test
    fun theBrowsersClientDataHashIsSignedAndTheUvFlagOnlyWhenVerifiedNow() {
        val kp = keyPair()
        for (verified in listOf(false, true)) {
            val vault = signedVault(kp)
            val t = tokens()
            val p = pick(vault, provider(getJson(), hash = browserHash), t.mint(), t, browser)
            assertEquals(1, p.checks, "the caller is checked once for the pick")
            val signed = PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, verified)
            val r = responseOf(signed)
            val authData = field(r, "authenticatorData")
            assertTrue(verify(kp, authData, browserHash, field(r, "signature")), "the browser's own hash is what is signed")
            assertEquals(0x01, authData[32].toInt() and 0x01, "UP always")
            assertEquals(if (verified) 0x04 else 0, authData[32].toInt() and 0x04, "UV only when verified for this request")
            assertEquals(emptyList(), vault.otherCalls, "nothing written")
        }
    }

    @Test
    fun anAppIsSignedOverTheBuiltClientDataWithItsApkKeyHashOrigin() {
        val kp = keyPair()
        val vault = signedVault(kp)
        val site = CountingSite(true)
        val origin = CallerOrigin(null, site)
        val t = tokens()
        val p = pick(vault, provider(getJson()), t.mint(), t, origin::check)
        assertEquals(1, site.calls.get(), "the site is asked once for the pick")
        val r = responseOf(PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, false))
        val clientData = field(r, "clientDataJSON")
        val cd = Json.parseToJsonElement(clientData.decodeToString()).jsonObject
        assertEquals("webauthn.get", cd["type"]!!.jsonPrimitive.content)
        assertEquals(b64.encodeToString(challenge), cd["challenge"]!!.jsonPrimitive.content)
        assertEquals(CallerOrigin.appOrigin(appCert.toByteArray()), cd["origin"]!!.jsonPrimitive.content)
        val hash = MessageDigest.getInstance("SHA-256").digest(clientData)
        assertTrue(verify(kp, field(r, "authenticatorData"), hash, field(r, "signature")))
        assertEquals(b64.encodeToString(handle), r["userHandle"]!!.jsonPrimitive.content)
    }

    @Test
    fun withNoBrowserListABrowserIsRefusedAtThePickAndAnAppIsStillSigned() {
        val kp = keyPair()
        val site = CountingSite(true)
        val origin = CallerOrigin(null, site)
        val chrome = CallingAppInfo("com.android.chrome", signing(listOf(Signature(byteArrayOf(1)))), "https://example.com")
        val t = tokens()
        val refused = pick(signedVault(kp), provider(getJson(), chrome, browserHash), t.mint(), t, origin::check)
        assertEquals(PasskeyRefusal.SECURITY, assertIs<PasskeyStep.Refused>(refused.step).error)
        val vault = signedVault(kp)
        val app = pick(vault, provider(getJson()), t.mint(), t, origin::check)
        responseOf(PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(app.step), vault.content, false))
    }

    @Test
    fun anRpIdTheVaultHoldsNoPasskeyForIsRefusedWithoutAskingTheSite() {
        val kp = keyPair()
        val site = CountingSite(true)
        val origin = CallerOrigin(null, site)
        val t = tokens()
        val p = pick(signedVault(kp), provider(getJson("attacker.example.org")), t.mint(), t, origin::check)
        assertIs<PasskeyStep.Refused>(p.step)
        assertEquals(0, site.calls.get(), "never asked for an rpId the vault holds nothing for")
        val notVouched = CallerOrigin(null, CountingSite(false))
        val q = pick(signedVault(kp), provider(getJson()), t.mint(), t, notVouched::check)
        assertEquals(PasskeyRefusal.SECURITY, assertIs<PasskeyStep.Refused>(q.step).error)
    }

    @Test
    fun anEntryNotOnTheAllowListIsRefused() {
        val t = tokens()
        val p = pick(signedVault(keyPair()), provider(getJson(allow = listOf(credB)), hash = browserHash), t.mint(), t, browser)
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(p.step).error)
    }

    @Test
    fun aRecordForAnotherRpIdIsRefusedAndNothingIsSigned() {
        val kp = keyPair()
        val vault = signedVault(kp, rpId = "example.co")
        val t = tokens()
        val p = pick(vault, provider(getJson(), hash = browserHash), t.mint(), t, browser)
        val s = PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, true)
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(s).error)
    }

    @Test
    fun aRecordWhoseKeyCannotBeReadIsRefused() {
        val bad = record(credA, keyPair()).copy(privateKey = b64.encodeToString(ByteArray(40) { 3 }))
        val vault = CountingVault(listOf(offer("i1", credA)), mapOf(("i1" to b64.encodeToString(credA)) to bad))
        val t = tokens()
        val p = pick(vault, provider(getJson(), hash = browserHash), t.mint(), t, browser)
        val s = PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, true)
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(s).error)
        assertEquals(emptyList(), vault.otherCalls)
    }

    @Test
    fun aRequestThatRequiresVerificationIsRefusedWhenThePersonWasNotVerifiedNow() {
        val vault = signedVault(keyPair())
        val t = tokens()
        val p = pick(vault, provider(getJson(uv = "required"), hash = browserHash), t.mint(), t, browser)
        val s = PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, false)
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(s).error)
    }

    @Test
    fun theKeyIsWipedAfterUse() {
        val kp = keyPair()
        val vault = signedVault(kp)
        val t = tokens()
        val p = pick(vault, provider(getJson(), hash = browserHash), t.mint(), t, browser)
        val made = mutableListOf<PasskeyKeyRecord>()
        val s = PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, false) { r -> r.toKeyRecord()?.also { made += it } }
        assertIs<PasskeyStep.Answer>(s)
        assertTrue(made.single().privateKeyPkcs8().all { it == 0.toByte() }, "the key's bytes are zero after the signature")
    }

    private class Asked(val step: PasskeyStep, val asked: Int, val keysRead: Int)

    /**
     * Picks for a browser with [uv] as the request's userVerification, asks the person through [answer], then signs
     * or ends as the answer says; counts the prompts and the keys read for a signature.
     */
    private fun askThen(uv: String?, answer: () -> PersonCheck): Asked {
        val vault = signedVault(keyPair())
        val t = tokens()
        val p = pick(vault, provider(getJson(uv = uv), hash = browserHash), t.mint(), t, browser)
        val ready = assertIs<PasskeyStep.Ready>(p.step)
        val asked = AtomicInteger()
        val keys = AtomicInteger()
        val person = runBlocking { PasskeySignIn.askPerson(ready) { asked.incrementAndGet(); answer() } }
        val step = PasskeySignIn.signAfter(ready, vault.content, person) { r -> keys.incrementAndGet(); r.toKeyRecord() }
        assertEquals(emptyList(), vault.otherCalls, "nothing written")
        return Asked(step, asked.get(), keys.get())
    }

    private fun askThenSign(uv: String?, answer: () -> PersonCheck): Pair<PasskeyStep, Int> =
        askThen(uv, answer).let { it.step to it.asked }

    private fun uvFlag(step: PasskeyStep): Int = field(responseOf(step), "authenticatorData")[32].toInt() and 0x04

    @Test
    fun theSystemPromptsTitleIsTheApprovedLine() {
        assertEquals("Confirm it's you to sign in with your passkey", PasskeyPersonCheck.PROMPT_TITLE)
    }

    @Test
    fun aSignInAsksTheSignInCheckAndNeverTheCreateOne() {
        assertTrue(PasskeySeams.personCheck === PasskeyPersonCheck.forApp, "the sign-in seam starts at the sign-in prompt")
        val create = AtomicInteger()
        val signIn = AtomicInteger()
        PasskeySeams.createPersonCheck = PasskeyPersonCheck { create.incrementAndGet(); PersonCheck.VERIFIED }
        PasskeySeams.personCheck = PasskeyPersonCheck { signIn.incrementAndGet(); PersonCheck.VERIFIED }
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).get()
        val vault = signedVault(keyPair())
        val t = tokens()
        val p = pick(vault, provider(getJson(uv = "required"), hash = browserHash), t.mint(), t, browser)
        val ready = assertIs<PasskeyStep.Ready>(p.step)
        assertEquals(PersonCheck.VERIFIED, runBlocking { PasskeySignIn.askPerson(ready, activity) })
        assertEquals(1, signIn.get(), "the sign-in check is asked once")
        assertEquals(0, create.get(), "the create check is never asked")
    }

    @Test
    fun aRequestThatDiscouragesVerificationAsksNobodyAndIsSignedWithoutUv() {
        for (answer in PersonCheck.entries) {
            val (step, asked) = askThenSign("discouraged") { answer }
            assertEquals(0, asked, "no prompt for a request that discourages verification")
            assertEquals(0, uvFlag(step), "UV clear")
        }
    }

    @Test
    fun aRequestThatPrefersOrRequiresVerificationOrSaysNothingAsksThePersonOnce() {
        for (uv in listOf("preferred", null, "required", "sometimes")) {
            val (step, asked) = askThenSign(uv) { PersonCheck.VERIFIED }
            assertEquals(1, asked, "one prompt for userVerification $uv")
            assertIs<PasskeyStep.Answer>(step)
        }
    }

    @Test
    fun aVerifiedPersonSetsUvAndARequiredRequestIsSigned() {
        for (uv in listOf("required", "preferred", null, "sometimes")) {
            val (step, _) = askThenSign(uv) { PersonCheck.VERIFIED }
            assertEquals(0x04, uvFlag(step), "UV set for userVerification $uv")
        }
    }

    @Test
    fun aPersonWhoCancelsTheCheckEndsTheRequestAsCancelledAndNothingIsSigned() {
        val cancels: List<() -> PersonCheck> = listOf({ PersonCheck.CANCELLED }, { throw IllegalStateException("prompt failed") })
        for (cancel in cancels) {
            for (uv in listOf("preferred", null, "sometimes", "required")) {
                val r = askThen(uv, cancel)
                assertEquals(1, r.asked, "one prompt for userVerification $uv")
                assertEquals(PasskeyRefusal.CANCELLED, assertIs<PasskeyStep.Refused>(r.step).error, "cancelled for userVerification $uv")
                assertEquals(0, r.keysRead, "no key read, nothing signed for userVerification $uv")
            }
        }
    }

    @Test
    fun whenTheCheckCannotRunAPreferredRequestIsSignedWithPresenceOnlyAndARequiredOneIsRefused() {
        for (uv in listOf("preferred", null, "sometimes")) {
            val r = askThen(uv) { PersonCheck.UNAVAILABLE }
            assertEquals(1, r.asked)
            val authData = field(responseOf(r.step), "authenticatorData")
            assertEquals(0x01, authData[32].toInt() and 0x01, "UP for userVerification $uv")
            assertEquals(0, authData[32].toInt() and 0x04, "no UV for userVerification $uv")
        }
        val required = askThen("required") { PersonCheck.UNAVAILABLE }
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(required.step).error)
        assertEquals(0, required.keysRead, "nothing signed")
    }

    @Test
    fun theCheckIsUnavailableOnlyWhenTheDeviceSaysNeitherABiometricNorTheScreenLockCanRun() {
        assertTrue(PasskeyPersonCheck.canPrompt(BiometricManager.BIOMETRIC_SUCCESS))
        assertTrue(PasskeyPersonCheck.canPrompt(BiometricManager.BIOMETRIC_STATUS_UNKNOWN), "unknown: the prompt is tried")
        for (status in listOf(
            BiometricManager.BIOMETRIC_ERROR_NONE_ENROLLED,
            BiometricManager.BIOMETRIC_ERROR_NO_HARDWARE,
            BiometricManager.BIOMETRIC_ERROR_HW_UNAVAILABLE,
            BiometricManager.BIOMETRIC_ERROR_UNSUPPORTED,
            BiometricManager.BIOMETRIC_ERROR_SECURITY_UPDATE_REQUIRED,
        )) {
            assertEquals(false, PasskeyPersonCheck.canPrompt(status), "status $status")
        }
    }

    @Test
    fun eachEndIsAnsweredWithItsOwnPlatformError() {
        assertIs<GetCredentialCancellationException>(PasskeySignIn.errorFor(PasskeyRefusal.CANCELLED))
        val notAllowed = assertIs<GetPublicKeyCredentialDomException>(PasskeySignIn.errorFor(PasskeyRefusal.NOT_ALLOWED))
        assertIs<NotAllowedError>(notAllowed.domError)
        val security = assertIs<GetPublicKeyCredentialDomException>(PasskeySignIn.errorFor(PasskeyRefusal.SECURITY))
        assertIs<SecurityError>(security.domError)
        for (r in PasskeyRefusal.entries) assertEquals(null, PasskeySignIn.errorFor(r).errorMessage, "no text for $r")
    }

    // ---- the allow list ----

    private val unknownTypedJson =
        """{"challenge":"${b64.encodeToString(challenge)}","rpId":"example.com",""" +
            """"allowCredentials":[{"type":"future-key","id":"${b64.encodeToString(credA)}"},{"type":"other"}]}"""

    @Test
    fun anAllowListSentNonEmptyButOfUnknownTypesOnlyOffersNothingAndItsPickIsRefused() {
        val parsed = assertNotNull(PasskeyGetJson.parse(unknownTypedJson), "a well-formed request, not a malformed one")
        assertTrue(parsed.offersNothing)
        assertEquals(false, parsed.allows(b64.encodeToString(credA)))
        val vault = CountingVault(listOf(offer("i1", credA), offer("i2", credB, "sam")), emptyMap())
        PasskeySeams.site = CountingSite(true)
        for (access in listOf(ContentFillSession.Access.Locked, ContentFillSession.Access.Open(vault.content))) {
            PasskeySeams.access = { access }
            val r = begin(beginRequest(unknownTypedJson))
            assertTrue(r.credentialEntries.isEmpty() && r.authenticationActions.isEmpty() && r.actions.isEmpty(), "nothing offered, $access")
        }
        val kp = keyPair()
        val t = tokens()
        val p = pick(signedVault(kp), provider(unknownTypedJson, hash = browserHash), t.mint(), t, browser)
        assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(p.step).error)
        assertEquals(0, p.checks, "the caller is not checked")
    }

    @Test
    fun anAbsentOrEmptyAllowListIsTheDiscoverableCase() {
        val absent = """{"challenge":"${b64.encodeToString(challenge)}","rpId":"example.com"}"""
        for (json in listOf(absent, getJson())) {
            assertEquals(false, PasskeyGetJson.parse(json)!!.offersNothing, json)
            val vault = CountingVault(listOf(offer("i1", credA), offer("i2", credB, "sam")), emptyMap())
            PasskeySeams.access = { ContentFillSession.Access.Open(vault.content) }
            PasskeySeams.site = CountingSite(true)
            assertEquals(listOf("pat", "sam"), entries(begin(beginRequest(json))).map { it.username.toString() }, json)
            val t = tokens()
            assertIs<PasskeyStep.Ready>(pick(signedVault(keyPair()), provider(json, hash = browserHash), t.mint(), t, browser).step, json)
        }
    }

    // ---- the hash ----

    @Test
    fun aBrowserWithAnAbsentOrShortHashIsRefusedAtThePick() {
        for (hash in listOf(null, ByteArray(0), ByteArray(31) { 0x42 }, ByteArray(33) { 0x42 })) {
            val t = tokens()
            val p = pick(signedVault(keyPair()), provider(getJson(), hash = hash), t.mint(), t, browser)
            assertEquals(PasskeyRefusal.NOT_ALLOWED, assertIs<PasskeyStep.Refused>(p.step).error, "hash of ${hash?.size}")
        }
    }

    @Test
    fun anAppThatPassesItsOwnHashIsStillSignedOverAndvarisOwnClientData() {
        val kp = keyPair()
        val vault = signedVault(kp)
        val origin = CallerOrigin(null, CountingSite(true))
        val own = ByteArray(32) { 0x11 }
        val t = tokens()
        val p = pick(vault, provider(getJson(), hash = own), t.mint(), t, origin::check)
        val r = responseOf(PasskeySignIn.sign(assertIs<PasskeyStep.Ready>(p.step), vault.content, false))
        val clientData = field(r, "clientDataJSON")
        val cd = Json.parseToJsonElement(clientData.decodeToString()).jsonObject
        assertEquals("webauthn.get", cd["type"]!!.jsonPrimitive.content)
        assertEquals(CallerOrigin.appOrigin(appCert.toByteArray()), cd["origin"]!!.jsonPrimitive.content)
        val authData = field(r, "authenticatorData")
        val sig = field(r, "signature")
        assertTrue(verify(kp, authData, MessageDigest.getInstance("SHA-256").digest(clientData), sig), "signed over the built client data")
        assertEquals(false, verify(kp, authData, own, sig), "not over the app's own hash")
    }

    // ---- request codes ----

    @Test
    fun requestCodesStartFromARandomBaseThatDiffersPerProcess() {
        val one = RequestCodes(java.util.Random(1))
        val two = RequestCodes(java.util.Random(2))
        val a = one.next()
        assertNotEquals(a, two.next(), "another process, another base")
        assertEquals(a + 1, one.next(), "one process counts on from its base")
        assertNotEquals(0x5001, a, "not the fixed base")
    }
}
