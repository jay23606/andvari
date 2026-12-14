package io.silencelen.andvari.core.client

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import java.io.File
import java.util.jar.JarFile
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The type net read from the serializers themselves, beside the source scan. Every serializable type compiled into the
 * shared code is loaded and its descriptor read: the element names are the names on the wire, so a field renamed by
 * an annotation and a serializable class that is not a data class are both seen. The types with an element of the old
 * sign-in key family must be exactly the omitted-fields list.
 */
class OldSignInFieldsByDescriptorTest {

    @Test
    fun theTypesWithAnOldSignInElementAreExactlyTheOmittedFieldsList() {
        val serializers = compiledSerializers(AndvariApi::class.java)
        assertTrue(serializers.size > 100, "the net read the serializers of the shared code (${serializers.size})")
        val found = familyTypes(serializers)
        assertEquals(OldSignInFieldsOmittedTest.LISTED_NAMES.sorted(), found.sorted(),
            "a serializable type with an old sign-in element is missing from the omitted-fields list, or the list names one that is gone")
    }

    @Test
    fun theNetCatchesAPlainClassAndARenamedField() {
        val found = familyTypes(listOf(PlainHolder.serializer(), RenamedHolder.serializer(), NestedHolder.serializer(), CleanHolder.serializer()))
        assertEquals(
            setOf(PlainHolder.serializer().descriptor.serialName, RenamedHolder.serializer().descriptor.serialName),
            found,
            "a class that is not a data class and a field renamed onto the family are caught; a field renamed away is not",
        )
    }

    @Test
    fun theNetReadsTheFixturesFromTheirCompiledClasses() {
        val serializers = compiledSerializers(OldSignInFieldsByDescriptorTest::class.java)
        val names = familyTypes(serializers)
        assertTrue(PlainHolder.serializer().descriptor.serialName in names, "the plain class is found among the compiled classes: $names")
        assertTrue(RenamedHolder.serializer().descriptor.serialName in names, "the renamed field is found among the compiled classes: $names")
        assertTrue(CleanHolder.serializer().descriptor.serialName !in names, "the field renamed away passes")
    }

    /** A serializable class that is not a data class, with a field of the family. */
    @Serializable
    class PlainHolder(val email: String, val authKey: String? = null)

    /** A data class whose field is renamed onto the family on the wire. */
    @Serializable
    data class RenamedHolder(val email: String, @SerialName("currentAuthKey") val proofKey: String? = null)

    /** A holder of a holder: the outer type has no family element of its own. */
    @Serializable
    data class NestedHolder(val inner: RenamedHolder? = null)

    /** A field named like the family in the code, renamed away from it on the wire. */
    @Serializable
    data class CleanHolder(val email: String, @SerialName("proof") val authKey: String? = null)

    companion object {
        /** The wire names of the old family: each carried a password-derived or kit-derived key that proved by itself. */
        val FAMILY = setOf("authKey", "currentAuthKey", "newAuthKey", "recoveryAuthKey", "tempAuthKey")

        /** The serial names of the types in [serializers] with an element of the family. */
        fun familyTypes(serializers: List<KSerializer<*>>): Set<String> = serializers.map { it.descriptor }
            .filter { d -> (0 until d.elementsCount).any { d.getElementName(it) in FAMILY } }
            .map { it.serialName }
            .toSet()

        /** Every generated serializer in the class folder or archive that holds [anchor]. */
        fun compiledSerializers(anchor: Class<*>): List<KSerializer<*>> {
            val root = File(anchor.protectionDomain.codeSource.location.toURI())
            val names = if (root.isDirectory) {
                root.walkTopDown().filter { it.isFile }.map { it.relativeTo(root).invariantSeparatorsPath }.toList()
            } else {
                JarFile(root).use { jar -> jar.entries().toList().map { it.name } }
            }
            val loader = anchor.classLoader
            return names.filter { it.endsWith("\$\$serializer.class") }.map { path ->
                val cls = Class.forName(path.removeSuffix(".class").replace('/', '.'), true, loader)
                val instance = cls.declaredFields.firstOrNull { it.name == "INSTANCE" }
                if (instance != null) {
                    instance.isAccessible = true
                    instance.get(null) as KSerializer<*>
                } else {
                    // A generic type: its element names do not depend on the type arguments, so any will do.
                    val ctor = cls.declaredConstructors.single()
                    ctor.isAccessible = true
                    ctor.newInstance(*Array<Any>(ctor.parameterCount) { String.serializer() }) as KSerializer<*>
                }
            }
        }
    }
}
