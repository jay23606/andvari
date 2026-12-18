package io.silencelen.andvari.desktop.trust

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Seen in ..." under a login whose password turned up in known breaches, on the vault list and on the Health page:
 * the line for one, with no count, where it turned up in one breach, the line for several otherwise, with the count.
 */
class BreachCountTest {
    @Test
    fun oneBreachSaysTheLineForOneAndThreeSayTheLineForSeveral() {
        val helper = assertNotNull(
            Class.forName("io.silencelen.andvari.desktop.trust.UiTextKt").declaredMethods
                .firstOrNull { it.name.startsWith("breachedLine") },
            "no breachedLine helper in UiText.kt",
        )
        val forOne = assertNotNull(
            Placeholder.entries.singleOrNull { it.name == "HEALTH_BREACHED_ONE" },
            "no HEALTH_BREACHED_ONE entry in Placeholder",
        )
        val one = helper.invoke(null, 1) as UiText.Ph
        assertEquals(forOne, one.placeholder)
        assertEquals(emptyList(), one.args)
        assertEquals("Seen in 1 breach", one.placeholder.words)
        val three = helper.invoke(null, 3) as UiText.Ph
        assertEquals(Placeholder.HEALTH_BREACHED, three.placeholder)
        assertEquals(listOf("3"), three.args)
        println("BREACHED|1|${one.shown()}|3|${three.shown()}")
    }

    @Test
    fun bothPlacesThatSayItChooseByTheCount() {
        val items = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultItemsScreens.kt").readText()
        val health = File("src/main/kotlin/io/silencelen/andvari/desktop/trust/VaultHealthScreens.kt").readText()
        val head = "internal fun HealthLine("
        assertTrue(items.contains(head), "no HealthLine in VaultItemsScreens.kt")
        val drawn = items.substringAfter(head).substringBefore("\n}")
        assertTrue(drawn.contains("Say(breachedLine(it)"), "HealthLine does not say breachedLine(it)")
        assertTrue(health.contains("breachedLine(it).shown()"), "the Health page does not show breachedLine(it)")
        for (src in listOf(items, health)) assertTrue(!src.contains("Placeholder.HEALTH_BREACHED,"), "no place forms the line for several by itself")
    }
}
