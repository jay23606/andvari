package io.silencelen.andvari.core.app

import java.lang.reflect.Modifier
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Only the engine marks a field of an editor's input kept: a screen sees [LoginInput.keptFields],
 * [CardInput.keptFields] and [NoteInput.keptFields] read only. Outside the module the inputs offer their one constructor, which keeps nothing,
 * and getters; no setter and no other member that could hand in a kept set, a revision or an item.
 */
class KeptFieldsReadOnlyTest {
    /** The members a caller outside the module can reach: an internal member's name carries a `$` on the JVM. */
    private fun reachable(c: Class<*>): Set<String> =
        c.declaredMethods.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic && '$' !in it.name }.map { it.name }.toSet()

    private fun constructors(c: Class<*>): List<Int> =
        c.declaredConstructors.filter { Modifier.isPublic(it.modifiers) && !it.isSynthetic }.map { it.parameterCount }

    @Test
    fun theLoginInputHasOnlyItsConstructorAndGetters() {
        val c = LoginInput::class.java
        assertEquals(listOf(7), constructors(c))
        assertEquals(
            setOf("getName", "getUsername", "getPassword", "getUris", "getNotes", "getTotp", "getFavorite", "getKeptFields"),
            reachable(c),
        )
    }

    @Test
    fun theCardInputHasOnlyItsConstructorAndGetters() {
        val c = CardInput::class.java
        assertEquals(listOf(9), constructors(c))
        assertEquals(
            setOf(
                "getName", "getCardholder", "getNumber", "getExpMonth", "getExpYear", "getSecurityCode", "getPostalCode",
                "getNotes", "getFavorite", "getKeptFields",
            ),
            reachable(c),
        )
    }

    @Test
    fun theNoteInputHasOnlyItsConstructorAndGetters() {
        val c = NoteInput::class.java
        assertEquals(listOf(3), constructors(c))
        assertEquals(setOf("getName", "getText", "getFavorite", "getKeptFields"), reachable(c))
    }
}
