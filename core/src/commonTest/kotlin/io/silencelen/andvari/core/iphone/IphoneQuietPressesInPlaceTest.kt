package io.silencelen.andvari.core.iphone

import io.silencelen.andvari.core.app.QuickUnlockState
import io.silencelen.andvari.core.app.content.FakeVaultContent
import io.silencelen.andvari.core.app.fake.FakeAppApi
import io.silencelen.andvari.core.app.fake.FakeScene
import io.silencelen.andvari.core.client.ItemDoc
import io.silencelen.andvari.core.client.LoginData
import kotlinx.coroutines.launch
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Which quiet presses act in place, and which open another page. On each page whose rows hold quiet presses, every quiet
 * press Swift draws as a row (in the page's rows, in a question's body or answers, or as a notice's control) is pressed
 * once on a fresh model, and the list's page mark ([IphoneRowList.pageMark]) is read before and after: where the same
 * page stands after the press, the press acts in place; where another page stands, it opens a page. Where a press acted
 * in place and new quiet presses came with it (a card that opened, a question that came), each of those is pressed the
 * same way, one step further. Both are this test's own lists, each press with the page it was found on, and each list is
 * kept both ways: a press found that is not listed fails here until it is, and so does a listed press not found doing
 * what its list says. Swift draws a chevron on a quiet row press only where it opens a page, so the list of pages is the
 * one it draws by; a press that opens a page and is drawn as a link is named apart and is on neither list. A press that
 * is not enabled where it is reached, or that hands a file, a clip or a page to print, asks for a file or opens an
 * address, is not pressed.
 */
class IphoneQuietPressesInPlaceTest {
    /** The fake at [scene], the model over it and its screens, and the logins a way seeded, in their order. */
    private class Bed(scene: FakeScene) {
        val crashes = Crashes()
        val api: FakeAppApi = fake(scene)
        val m = model(api, crashes)
        val screens = IphoneScreens(m, crashes.scope, {})
        val items = ArrayList<String>()
        val item: String? get() = items.firstOrNull()

        init {
            seen()
        }

        fun seen() = m.onSnapshot(api.snapshot)
        fun list(): IphoneRowList = screens.rows
        fun all(): List<IphoneRow> = ArrayList<IphoneRow>().also { out -> IphoneForm.walk(list().rows) { out += it } }
        fun tap(id: String) {
            assertIs<IphoneRow.Press>(all().single { it.id == id }, id).tap.press(emptyMap())
            seen()
        }

        fun content(): FakeVaultContent = assertNotNull(api.fakeContent, "the bed: the vault is open")

        fun seedLogin(name: String = "Bank", password: String = "stored-Word") {
            items += content().seed(
                FakeVaultContent.PERSONAL_VAULT_ID,
                ItemDoc(type = "login", name = name, login = LoginData("user", password, listOf("https://bank.example"))),
            )
            seen()
        }

        fun openItem() {
            val id = assertNotNull(item, "the bed: a seeded login")
            assertIs<IphoneRow.Many>(all().single { it.id == IphoneVaultRows.ITEMS }).entries.single { it.id == id }.tap.press(emptyMap())
            seen()
        }

        fun openMembers() {
            val family = assertNotNull(api.snapshot.account, "the bed: signed in").vaults.first { it.name == "Family" }
            screens.actions.openMembers(family.vaultId) {}
            seen()
        }

        fun trashOne() {
            seedLogin()
            val id = items.last()
            crashes.scope.launch { content().deleteItem(id) }
            seen()
        }

        /** Settings, then the press [press] of its first section: that press's page stands inside Settings' sheet. */
        fun settingsPage(press: String) {
            tap(IphoneVaultRows.SETTINGS)
            tap(press)
        }

        fun health(tab: IphoneHealthTab) {
            settingsPage(IphoneVaultRows.SETTINGS_PAGES_HEALTH)
            screens.actions.chooseHealthTab(tab)
            seen()
            assertTrue(m.healthOnShow(), "the bed: Password health")
        }

        /** Quick unlock can be had on this phone and is [on]; while it is off, the engine offers it now. */
        fun quick(on: Boolean) {
            api.script.biometricAvailable = true
            api.script.quickUnlock = on
            assertNotNull(api.sessionServer, "the bed: a session").offlineCacheAllowed = true
            api.publish()
            seen()
            val setting = assertNotNull(api.snapshot.account, "the bed: signed in").quickUnlock
            assertTrue(if (on) setting.state == QuickUnlockState.ON else setting.offerNow, "the bed: quick unlock as asked")
        }
    }

    /** A way to a page: where the fake starts and what a person does from there; [holdsQuiet] false where it may hold none. */
    private class Way(val page: String, val scene: FakeScene, val holdsQuiet: Boolean = true, val steps: (Bed) -> Unit = {})

    /** What the sweep found: each press by its id made plain ([plain]), with its page or why it was not pressed. */
    private class Tally {
        val inPlace = LinkedHashMap<String, String>()
        val moves = LinkedHashMap<String, String>()
        val notPressed = LinkedHashMap<String, String>()
        val problems = ArrayList<String>()

        fun seen(key: String): Boolean = key in inPlace || key in moves || key in notPressed
    }

    private val ways = listOf(
        Way("first screen", FakeScene.FIRST_RUN),
        Way("first screen, help waiting", FakeScene.FIRST_RUN_HELP_WAITING),
        Way("sign-in choice", FakeScene.SIGN_IN_CHOICE, holdsQuiet = false),
        Way("sign-in", FakeScene.SIGN_IN, holdsQuiet = false),
        Way("lock screen", FakeScene.LOCKED),
        Way("vault list", FakeScene.VAULTS, holdsQuiet = false) { it.seedLogin() },
        Way("item page", FakeScene.VAULTS) {
            it.seedLogin()
            it.openItem()
        },
        Way("item editor", FakeScene.VAULTS) {
            it.seedLogin()
            it.openItem()
            it.tap(IphoneItemEditRows.ROOT + "." + it.item)
        },
        Way("new item", FakeScene.VAULTS) { it.tap(IphoneVaultRows.NEW + ".login") },
        Way("Settings", FakeScene.VAULTS) {
            it.quick(on = true)
            it.tap(IphoneVaultRows.SETTINGS)
        },
        Way("Settings, quick unlock offered", FakeScene.VAULTS) {
            it.quick(on = false)
            it.tap(IphoneVaultRows.SETTINGS)
        },
        Way("Settings, AutoFill off", FakeScene.VAULTS) {
            it.quick(on = true)
            it.m.autofillProviderIs(false)
            it.tap(IphoneVaultRows.SETTINGS)
        },
        Way("Sharing", FakeScene.VAULTS) { it.settingsPage(IphoneVaultRows.SETTINGS_PAGES_SHARING) },
        Way("a shared vault's members", FakeScene.VAULTS) {
            it.settingsPage(IphoneVaultRows.SETTINGS_PAGES_SHARING)
            it.openMembers()
        },
        Way("Password health", FakeScene.VAULTS, holdsQuiet = false) {
            it.seedLogin()
            it.health(IphoneHealthTab.PASSWORDS)
        },
        Way("Password health, Duplicates", FakeScene.VAULTS) {
            it.seedLogin()
            it.seedLogin(name = "Bank again", password = "otherPw")
            it.health(IphoneHealthTab.DUPLICATES)
        },
        Way("Password health, Last checked", FakeScene.VAULTS) {
            it.seedLogin()
            it.health(IphoneHealthTab.CHECKED)
        },
        Way("Trash", FakeScene.VAULTS, holdsQuiet = false) {
            it.trashOne()
            it.settingsPage(IphoneVaultRows.SETTINGS_PAGES_TRASH)
        },
        Way("Trash, Delete forever asked", FakeScene.VAULTS) {
            it.trashOne()
            it.settingsPage(IphoneVaultRows.SETTINGS_PAGES_TRASH)
            it.tap(IphoneVaultRows.TRASH + "." + it.item + ".purge")
        },
        Way("Import", FakeScene.VAULTS) { it.settingsPage(IphoneVaultRows.SETTINGS_PAGES_IMPORT) },
    )

    /**
     * The quiet presses that act in place, each with the page it was found on. A seeded login's id reads `<item>` (the
     * second one's `<item 2>`), an editor's number `<n>`, a shared vault's part of a row id its name.
     */
    private val inPlace: Map<String, String> = mapOf(
        "lock.signOut" to "lock screen",
        "vault.health.checked.<item>.check" to "Password health, Last checked",
        "vault.health.checked.runAll" to "Password health, Last checked",
        "vault.health.checked.runNever" to "Password health, Last checked",
        "vault.health.duplicate.<item>|<item 2>.back" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item 2>.back" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item 2>.keep" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item 2>.keep.1" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item>.back" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item>.keep" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.member.<item>.keep.1" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.merge" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.merge.1" to "Password health, Duplicates",
        "vault.health.duplicate.<item>|<item 2>.notDuplicates" to "Password health, Duplicates",
        "vault.health.marked.<item>|<item 2>.putBack" to "Password health, Duplicates",
        "vault.health.message.close" to "Password health, Duplicates",
        "vault.health.refresh" to "Password health",
        "vault.health.run.1.<item>.answer.bad" to "Password health, Last checked",
        "vault.health.run.1.<item>.answer.blocked" to "Password health, Last checked",
        "vault.health.run.1.<item>.answer.gone" to "Password health, Last checked",
        "vault.health.run.1.<item>.answer.ok" to "Password health, Last checked",
        "vault.health.run.1.<item>.copy" to "Password health, Last checked",
        "vault.health.run.1.<item>.skip" to "Password health, Last checked",
        "vault.health.run.1.<item>.stop" to "Password health, Last checked",
        "vault.import.source.help" to "Import",
        "vault.item.edit.<n>.generate" to "item editor",
        "vault.item.edit.<n>.password.show" to "item editor",
        "vault.item.history.hide" to "item page",
        "vault.item.history.open.<item>" to "item page",
        "vault.item.move.<item>" to "item page",
        "vault.item.move.back" to "item page",
        "vault.item.new.<n>.generate" to "new item",
        "vault.settings.autofill.open" to "Settings, AutoFill off",
        "vault.settings.deletion.close" to "Settings",
        "vault.settings.deletion.open" to "Settings",
        "vault.settings.devices.close" to "Settings",
        "vault.settings.devices.open" to "Settings",
        "vault.settings.passChange.close" to "Settings",
        "vault.settings.passChange.open" to "Settings",
        "vault.settings.quick.notNow" to "Settings",
        "vault.settings.quick.turnOff" to "Settings",
        "vault.settings.quick.turnOn" to "Settings",
        "vault.settings.recovery.close" to "Settings",
        "vault.settings.recovery.open" to "Settings",
        "vault.settings.server.forget.forget" to "Settings",
        "vault.settings.signOut" to "Settings",
        "vault.settings.twoStep.close" to "Settings",
        "vault.settings.twoStep.open" to "Settings",
        "vault.sharing.deleted.back" to "Sharing",
        "vault.sharing.deleted.open" to "Sharing",
        "vault.sharing.members.add" to "Sharing",
        "vault.sharing.members.close" to "Sharing",
        "vault.sharing.vault.<Family>.copyItems" to "Sharing",
        "vault.sharing.vault.<Family>.delete" to "Sharing",
        "vault.sharing.vault.<Family>.members" to "Sharing",
        "vault.sharing.vault.<Family>.rename" to "Sharing",
        "vault.sharing.vault.<Family>.rename.cancel" to "Sharing",
        "vault.sharing.vault.<Family>.rename.save" to "Sharing",
        "vault.sharing.vault.<Family>.restore" to "Sharing",
        "vault.sharing.vault.<Work>.copyItems" to "Sharing",
        "vault.sharing.vault.<Work>.leave" to "Sharing",
        "vault.sharing.vault.<Work>.leaveAsk.cancel" to "Sharing",
        "vault.sharing.vault.<Work>.members" to "Sharing",
        "vault.trash.<item>.purge.back" to "Trash, Delete forever asked",
    )

    /** The quiet presses that open another page, each with the page it was found on, named as [inPlace] names them. */
    private val pages: Map<String, String> = mapOf(
        "firstRun.resumeHelp" to "first screen, help waiting",
        "vault.settings.backup.backup" to "Settings",
        "vault.settings.backup.csv" to "Settings",
        "vault.settings.pages.health" to "Settings",
        "vault.settings.pages.import" to "Settings",
        "vault.settings.pages.sharing" to "Settings",
        "vault.settings.pages.trash" to "Settings",
        "vault.sharing.links" to "Sharing",
        "vault.sharing.people" to "Sharing",
        "vault.sharing.vault.<Family>.moveEverything" to "Sharing",
    )

    /** The quiet presses that open another page but are drawn as a link, not as a row: on neither list. */
    private val links: Set<String> = setOf("firstRun.signIn")

    /** The quiet presses Swift draws as rows of [rows]: in the rows, in a question's body and answers, a notice's controls. */
    private fun quiet(rows: List<IphoneRow>): List<IphoneRow.Press> {
        val out = ArrayList<IphoneRow.Press>()
        fun add(p: IphoneRow.Press) {
            if (p.style == IphonePressStyle.QUIET && p.place == IphonePressPlace.LIST && p.barRole == null && p.menu.isEmpty()) out += p
        }
        fun visit(level: List<IphoneRow>) {
            for (r in level) {
                when (r) {
                    is IphoneRow.Press -> add(r)
                    is IphoneRow.Ask -> {
                        visit(r.body)
                        add(r.yes)
                        add(r.no)
                    }
                    is IphoneRow.Notice -> {
                        r.dismiss?.let { add(it) }
                        r.action?.let { add(it) }
                    }
                    else -> Unit
                }
            }
        }
        visit(rows)
        return out
    }

    /** [id] made plain: a seeded login's id, an editor's number and a shared vault's part of a row id stand as words. */
    private fun plain(b: Bed, id: String): String {
        var out = id
        for ((i, item) in b.items.withIndex()) out = out.replace(item, if (i == 0) "<item>" else "<item ${i + 1}>")
        for (v in b.api.snapshot.account?.vaults.orEmpty()) {
            out = out.replace(IphoneSharingRows.vaultRowId(v.vaultId, ""), "vault.sharing.vault.<" + (v.name ?: "vault") + ">.")
        }
        return NUMBERED.replace(out) { it.groupValues[1] + "<n>" + it.groupValues[2] }
    }

    private val NUMBERED = Regex("""^(vault\.item\.(?:edit|new)\.|vault\.editor\.)\d+(\.|$)""")

    /** [p] pressed as Swift presses it, every input it sends holding a text and every input it may leave empty empty. */
    private fun press(b: Bed, p: IphoneRow.Press) {
        val typed = HashMap<String, String>()
        for (id in p.sends) typed[id] = "x"
        for (id in p.mayBeEmpty) typed[id] = ""
        p.tap.press(typed)
        b.seen()
    }

    /** A fresh bed on [way]'s page, with each press of [path] pressed there first, in order; null where that fails. */
    private fun reach(way: Way, path: List<String>, t: Tally): Bed? {
        val b = try {
            Bed(way.scene).also { way.steps(it) }
        } catch (e: Throwable) {
            t.problems += "${way.page}: not reached (${e::class.simpleName}: ${e.message})"
            return null
        }
        for (id in path) {
            val p = quiet(b.list().rows).firstOrNull { it.id == id }
            if (p == null) {
                t.problems += "${way.page}: $id not drawn again on a fresh model"
                return null
            }
            try {
                press(b, p)
            } catch (e: Throwable) {
                t.problems += "${way.page}: $id threw on the way (${e::class.simpleName}: ${e.message})"
                return null
            }
        }
        return b
    }

    /** [id] pressed on a fresh model on [way]'s page after [path]; one step further where it acted in place. */
    private fun sweep(way: Way, path: List<String>, id: String, t: Tally) {
        val b = reach(way, path, t) ?: return
        val before = b.list()
        val p = quiet(before.rows).firstOrNull { it.id == id }
        if (p == null) {
            t.problems += "${way.page}: $id not drawn on a fresh model"
            return
        }
        val key = plain(b, id)
        val special = when {
            !p.enabled || p.busy -> "not enabled"
            p.returnsFile -> "hands a file"
            p.givesClip -> "gives a clip"
            p.printsPage -> "hands a page to print"
            p.asksFile -> "asks for a file"
            p.opensAddress -> "opens an address"
            else -> null
        }
        if (special != null) {
            t.notPressed.getOrPut(key) { "${way.page}: $special" }
            return
        }
        val had = quiet(before.rows).map { it.id }.toSet()
        try {
            press(b, p)
        } catch (e: Throwable) {
            t.problems += "${way.page}: $id threw (${e::class.simpleName}: ${e.message})"
            return
        }
        if (b.crashes.seen.isNotEmpty()) t.problems += "${way.page}: $id let escape ${b.crashes.seen.map { "${it::class.simpleName}: ${it.message}" }}"
        val after = b.list()
        if (after.pageMark != before.pageMark) {
            t.moves.getOrPut(key) { way.page }
            return
        }
        t.inPlace.getOrPut(key) { way.page }
        if (path.isNotEmpty()) return
        for (q in quiet(after.rows)) {
            if (q.id in had || t.seen(plain(b, q.id))) continue
            sweep(way, path + id, q.id, t)
        }
    }

    /**
     * Attack: a quiet press that now acts in place or opens a page, or no longer does, a link taken for a page, or a page
     * of the sweep no longer reached.
     */
    @Test
    fun theQuietPressesThatActInPlaceOrOpenAPageAreTheListedOnes() {
        val t = Tally()
        for (way in ways) {
            val b = reach(way, emptyList(), t) ?: continue
            val presses = quiet(b.list().rows)
            if (presses.isEmpty() && way.holdsQuiet) t.problems += "${way.page}: no quiet press drawn"
            for (p in presses) {
                if (t.seen(plain(b, p.id))) continue
                sweep(way, emptyList(), p.id, t)
            }
        }
        val found = t.inPlace.toList().sortedBy { it.first }
        val opened = t.moves.filterKeys { it !in links }.toList().sortedBy { it.first }
        val report = buildString {
            appendLine("in place (${found.size}):")
            for ((id, page) in found) appendLine("        \"$id\" to \"$page\",")
            appendLine("listed, not found: ${(inPlace.keys - t.inPlace.keys).sorted()}")
            appendLine("found, not listed: ${(t.inPlace.keys - inPlace.keys).sorted()}")
            appendLine("another page after the press, links left out (${opened.size}):")
            for ((id, page) in opened) appendLine("        \"$id\" to \"$page\",")
            appendLine("pages listed, not found: ${(pages.keys - opened.map { it.first }.toSet()).sorted()}")
            appendLine("pages found, not listed: ${(opened.map { it.first }.toSet() - pages.keys).sorted()}")
            appendLine("links found: ${t.moves.keys.filter { it in links }.sorted()}")
            appendLine("not pressed (${t.notPressed.size}):")
            for ((id, why) in t.notPressed.toList().sortedBy { it.first }) appendLine("  $id ($why)")
            appendLine("problems (${t.problems.size}):")
            for (line in t.problems) appendLine("  $line")
        }
        assertTrue(t.problems.isEmpty() && found.toMap() == inPlace && opened.toMap() == pages && links.none { it in inPlace || it in pages }, report)
    }
}
