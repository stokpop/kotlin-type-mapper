/**
 * Copyright (C) 2026 Peter Paul Bakker, Stokpop Software Solutions
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
import nl.stokpop.typemapper.model.CallSiteAst
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.isTypeEquivalent
import nl.stokpop.typemapper.model.matchesSigEquivalent
import nl.stokpop.typemapper.model.typeNamesEquivalent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A signature written like in Java (`int`) must match the Kotlin type of the call site (`kotlin.Int`). Issue 43. */
class PrimitiveTypeEquivalenceTest {

    private val primitives = mapOf(
        "int" to "kotlin.Int",
        "long" to "kotlin.Long",
        "short" to "kotlin.Short",
        "byte" to "kotlin.Byte",
        "char" to "kotlin.Char",
        "boolean" to "kotlin.Boolean",
        "float" to "kotlin.Float",
        "double" to "kotlin.Double",
    )

    private fun typeOf(fqn: String) = TypeAst(fqName = fqn.trimEnd('?'), simpleName = fqn.trimEnd('?').substringAfterLast('.'), isNullable = fqn.endsWith('?'))

    private fun call(callee: String, receiver: String?, vararg arguments: String) = CallSiteAst(
        calleeFqName = callee,
        dispatchReceiverType = receiver?.let { typeOf(it) },
        returnType = typeOf("kotlin.String"),
        argumentTypes = arguments.map { typeOf(it) },
        line = 1,
        column = 1,
    )

    @Test
    fun `a Java primitive is equivalent to its Kotlin type, in both directions`() {
        primitives.forEach { (java, kotlin) ->
            assertTrue(typeNamesEquivalent(java, kotlin), "$java and $kotlin")
            assertTrue(typeNamesEquivalent(kotlin, java), "$kotlin and $java")
            assertTrue(isTypeEquivalent(java, kotlin), "isTypeEquivalent $java and $kotlin")
        }
    }

    @Test
    fun `the nullable marker does not matter, as for the other types`() {
        assertTrue(typeNamesEquivalent("int", "kotlin.Int?"))
        assertTrue(typeNamesEquivalent("kotlin.Boolean?", "boolean"))
    }

    @Test
    fun `different primitives are not equivalent`() {
        primitives.forEach { (java, _) ->
            primitives.forEach { (_, otherKotlin) ->
                if (primitives[java] != otherKotlin) {
                    assertFalse(typeNamesEquivalent(java, otherKotlin), "$java and $otherKotlin")
                }
            }
        }
        assertFalse(typeNamesEquivalent("int", "long"))
        assertFalse(typeNamesEquivalent("int", "java.lang.String"))
    }

    @Test
    fun `boxed types are not made equivalent to primitives`() {
        // A Java Integer parameter is recorded as kotlin.Int; java.lang.Integer is not mapped, so a signature has to say kotlin.Int.
        assertFalse(typeNamesEquivalent("java.lang.Integer", "int"))
        assertFalse(typeNamesEquivalent("java.lang.Integer", "kotlin.Int"))
    }

    @Test
    fun `the existing equivalences stay the same`() {
        assertTrue(typeNamesEquivalent("java.lang.String", "kotlin.String"))
        assertTrue(typeNamesEquivalent("java.util.List", "kotlin.collections.List<kotlin.String>"))
        assertTrue(typeNamesEquivalent("java.lang.Object", "kotlin.Any"))
        assertFalse(typeNamesEquivalent("java.util.List", "java.util.Set"))
    }

    @Test
    fun `a signature written like in Java matches a Kotlin call`() {
        val toString = call("java.lang.Integer.toString", "java.lang.Integer", "kotlin.Int")

        assertTrue(toString.matchesSigEquivalent("java.lang.Integer#toString(int)"))
        assertTrue(toString.matchesSigEquivalent("java.lang.Integer#toString(kotlin.Int)"), "the Kotlin spelling keeps working")
        assertFalse(toString.matchesSigEquivalent("java.lang.Integer#toString(long)"))
    }

    @Test
    fun `every primitive works as a parameter of a signature`() {
        primitives.forEach { (java, kotlin) ->
            val site = call("com.example.Foo.bar", "com.example.Foo", kotlin)
            assertTrue(site.matchesSigEquivalent("com.example.Foo#bar($java)"), java)
            assertEquals(false, site.matchesSigEquivalent("com.example.Foo#bar(kotlin.String)"))
        }
    }
}
