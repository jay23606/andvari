package io.silencelen.andvari.core.app.fake

import io.silencelen.andvari.core.app.ActionResult
import io.silencelen.andvari.core.app.CardInput
import io.silencelen.andvari.core.app.NoteInput
import io.silencelen.andvari.core.app.RoleInVault
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.client.ItemCheck
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import io.silencelen.andvari.core.client.PasskeyRecord
import io.silencelen.andvari.core.client.items.VaultAccess
import io.silencelen.andvari.core.client.items.VaultStanding
import io.silencelen.andvari.core.crypto.Bytes
import io.silencelen.andvari.core.crypto.P256
import kotlinx.coroutines.runBlocking

/**
 * The demo vault, given to the fake app interface through what it offers: an account on its public server, two contacts,
 * a shared vault with its members, and the items seeded as the vault content stores them (so a login's "last checked"
 * and its one-time code are set as a saved item holds them). The desktop's pictures build the same vault.
 */
object DemoVault {
    const val EMAIL = "jordan@example.com"
    const val HOME = "Home"
    private const val MASTER_WORD = "a made-up master password for the demo"
    private const val DAY = 86_400_000L

    /** The password Amazon and Spotify share: password health shows them as one reused pair. */
    private const val SHARED = "Demo-Shared-Pinecone-Harbor-24"

    class Built(val api: FakeAppApi, val content: FakeVaultContent, val homeId: String) {
        fun itemId(name: String): String = content.state.items.first { it.name == name }.itemId
    }

    /**
     * [samShares]: Sam is a reader of Home, compared; false: Sam is a contact whose codes are ready to compare. [now]: the
     * demo's clock (unix milliseconds), set on [api] and on its vault content, so every date the demo draws (an item's
     * changed and checked days, a kit's made-on day, a device's last seen) stands on that one instant; the default is the
     * fixed instant the tests use.
     */
    fun build(api: FakeAppApi, samShares: Boolean = true, now: Long = 1_800_000_000_000L): Built {
        api.nowMs = now
        val me = api.script.publicInstance.addAccount(EMAIL, MASTER_WORD)
        me.nameHere = "Jordan"
        val alex = me.addContact("Alex", compared = true)
        val sam = me.addContact("Sam", compared = samShares)
        if (!samShares) {
            sam.codesReady = true
            sam.code = "305618"
        }
        val home = me.addVault(HOME, RoleInVault.OWNER)
        home.addMember("Alex", RoleInVault.WRITER, alex)
        if (samShares) home.addMember("Sam", RoleInVault.READER, sam)
        home.itemCount = 3
        api.script.signedInAs(me)
        val c = requireNotNull(api.fakeContent) { "the vault did not open" }
        // The vault content keeps a clock of its own (health's ages and one-time codes read it): the demo's instant too.
        c.nowMs = now
        c.addSharedVault(home.vaultId, HOME, VaultAccess.ROLE_OWNER, VaultStanding.VERIFIED, FakeVaultContent.Owner.Me)
        val personal = FakeVaultContent.PERSONAL_VAULT_ID

        fun login(vault: String, name: String, user: String, password: String, uri: String, changedDaysAgo: Int, checkedDaysAgo: Int?, totp: String? = null, favorite: Boolean = false, passkey: PasskeyRecord? = null) {
            val check = checkedDaysAgo?.let { ItemCheck(at = now - it * DAY, result = "ok", okAt = now - it * DAY) }
            val id = c.seed(vault, ItemDoc(type = "login", name = name, favorite = favorite, login = LoginData(username = user, password = password, uris = listOf(uri), totp = totp, passkey = passkey), check = check))
            c.setUpdatedAt(id, now - changedDaysAgo * DAY)
        }
        login(personal, "Google", EMAIL, "Demo-Google-Lantern-Quartz-58", "https://accounts.google.com", 210, 14, favorite = true, passkey = googlePasskey(now - 210 * DAY))
        login(personal, "Amazon", EMAIL, SHARED, "https://www.amazon.com", 720, 430)
        login(personal, "Spotify", EMAIL, SHARED, "https://accounts.spotify.com", 500, 250)
        login(personal, "GitHub", "jordan-example", "Demo-GitHub-Copper-Meadow-71", "https://github.com", 95, 21, totp = "DEMODEMODEMODEMO")
        login(personal, "PayPal", EMAIL, "paypal123", "https://www.paypal.com", 900, null)
        login(home.vaultId, "Netflix", "home@example.com", "Demo-Home-Movie-Night-33", "https://www.netflix.com", 300, 40)
        login(home.vaultId, "Disney+", "home@example.com", "Demo-Home-Castle-Rocket-19", "https://www.disneyplus.com", 160, 33)
        fun ok(r: ActionResult) = check(r == ActionResult.Ok) { "the fake refused a save: $r" }
        runBlocking {
            ok(c.saveCard(null, CardInput("Everyday Visa", "Jordan", "4242424242424242", "08", "29", "", "", "", false), personal))
            ok(c.saveNote(null, NoteInput("Home Wi-Fi", "Network: JordanHome-Demo\nPassword: Demo-Wifi-Maple-Otter-40", false), personal))
            ok(c.saveNote(null, NoteInput("Alarm code", "Demo code: 0000 (not a real code)", false), home.vaultId))
        }
        val built = Built(api, c, home.vaultId)
        c.setUpdatedAt(built.itemId("Everyday Visa"), now - 60 * DAY)
        c.setUpdatedAt(built.itemId("Home Wi-Fi"), now - 400 * DAY)
        c.setUpdatedAt(built.itemId("Alarm code"), now - 120 * DAY)
        // Synced once in the background, as the app does after the vault opens: no "not synced yet" line above the list.
        ok(runBlocking { c.syncQuietly() })
        return built
    }

    /**
     * The passkey of the demo's favourite login, made [createdAt]. Its credential id and user handle are fixed made-up
     * values (16 bytes each), so every build shows the same record; its key is a new P-256 key drawn at each build and
     * encoded as a passkey the app makes is, so the record is one the app can sign with and no key stands in the source.
     */
    private fun googlePasskey(createdAt: Long): PasskeyRecord {
        val key = P256.generate()
        val pkcs8 = try {
            key.pkcs8()
        } finally {
            key.wipe()
        }
        try {
            return PasskeyRecord(
                credentialId = "DemoPasskeyIdGoogleAAA", rpId = "google.com", rpName = "Google", userHandle = "DemoUserHandleJordanAA",
                userName = EMAIL, userDisplayName = "Jordan", alg = -7, privateKey = Bytes.toB64(pkcs8),
                createdAt = createdAt,
            )
        } finally {
            pkcs8.fill(0)
        }
    }
}
