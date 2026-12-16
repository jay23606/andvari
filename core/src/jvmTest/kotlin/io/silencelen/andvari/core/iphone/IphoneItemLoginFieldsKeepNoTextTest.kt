package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import java.util.IdentityHashMap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** After a login field's start was asked in the item editor, neither the editor's hold nor any row holds its text. */
class IphoneItemLoginFieldsKeepNoTextTest {
    /** Where [root] reaches one of [words], walked by reflection with bounds; the model itself is not walked. */
    private fun keeps(root: Any?, words: Set<String>): String? {
        val seen = IdentityHashMap<Any, Boolean>()
        fun walk(o: Any?, depth: Int, path: String): String? {
            if (o == null || depth > 10 || seen.size > 5_000) return null
            if (o is String) return if (o in words) "$path (a text)" else null
            if (o is IphoneTrustModel || o is Number || o is Boolean || o is Enum<*>) return null
            if (seen.put(o, true) != null) return null
            if (o is Map<*, *>) {
                for ((k, v) in o) {
                    walk(k, depth + 1, "$path[k]")?.let { return it }
                    walk(v, depth + 1, "$path[v]")?.let { return it }
                }
                return null
            }
            if (o is Collection<*>) {
                for (e in o) walk(e, depth + 1, "$path[e]")?.let { return it }
                return null
            }
            if (o.javaClass.name.startsWith("java.")) return null
            var c: Class<*>? = o.javaClass
            while (c != null && c != Any::class.java) {
                for (fl in c.declaredFields) {
                    if (java.lang.reflect.Modifier.isStatic(fl.modifiers) || !fl.trySetAccessible()) continue
                    walk(fl.get(o), depth + 1, "$path.${fl.name}")?.let { return it }
                }
                c = c.superclass
            }
            return null
        }
        return walk(root, 0, "root")
    }

    /**
     * Attack: the editor's hold or a row keeping the answer of a field's start after the ask; for a kept secret, the
     * editor's hold of what its Show brought kept after the start handed it out.
     */
    @Test
    fun afterTheAsksTheEditorAndTheRowsHoldNoText() {
        val crashes = Crashes()
        val api = fake(FakeScene.VAULTS)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val f = assertNotNull(api.fakeContent)
        val login = f.seed(
            FakeVaultContent.PERSONAL_VAULT_ID,
            ItemDoc(type = "login", name = "Bank", login = LoginData("rowan-k9", "k9-held-word", listOf("https://k9.example", "https://k9-two.example"), totp = "otpauth://totp/andvari?secret=JBSWY3DPEHPK3PXP")),
        )
        // This case is of what the editor holds, not of the ask (IphoneOneRoadTest has those): it is off.
        api.askOff()
        m.onSnapshot(api.snapshot)
        fun rows(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(screens.rows.rows) { out += it } }
        assertIs<IphoneRow.Many>(rows().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == login }.tap.press(emptyMap())
        assertIs<IphoneRow.Press>(rows().single { it.id == "vault.item.edit.$login" }).tap.press(emptyMap())
        val n = assertNotNull(m.itemOnShow.value?.editor).number
        val answered = HashSet<String>()
        for (field in listOf("username", "password", "address", "totp")) {
            // A kept secret starts empty: its Show brings the stored text, which its start then hands out once.
            if (field == "password" || field == "totp") {
                assertIs<IphoneRow.Press>(rows().single { it.id == "vault.item.edit.$n.$field.show" }).tap.press(emptyMap())
            }
            val input = assertIs<IphoneRow.Input>(rows().single { it.id == "vault.item.edit.$n.$field" })
            answered += assertNotNull(assertNotNull(input.start).start(), field)
        }
        assertEquals(4, answered.size, "the bed: four texts answered")
        assertNull(keeps(m.itemOnShow.value?.editor, answered), "the editor's hold")
        // The editor's own rows: the vault's list may show a login's user name as its line, as it did before the ask.
        assertNull(keeps(rows().filter { it.id.startsWith("vault.item.edit.$n.") }, answered), "the editor's rows")
        crashes.none()
    }
}
