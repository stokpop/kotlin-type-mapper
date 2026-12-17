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
import nl.stokpop.typemapper.model.TypeArgumentAst
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.TypeVariance
import nl.stokpop.typemapper.model.matchesSig
import nl.stokpop.typemapper.model.matchesSigEquivalent
import nl.stokpop.typemapper.model.parseSig
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Signatures written for PMD's Java `matchesSig` must work in Kotlin too. Issue 44, parts 1 and 3. */
class JavaStyleSignatureTest {

    private fun typeOf(fqn: String, vararg arguments: TypeAst) = TypeAst(
        fqName = fqn,
        simpleName = fqn.substringAfterLast('.'),
        typeArguments = arguments.map { TypeArgumentAst(TypeVariance.INVARIANT, it) },
    )

    private fun call(callee: String, receiver: String?, vararg arguments: TypeAst) = CallSiteAst(
        calleeFqName = callee,
        dispatchReceiverType = receiver?.let { typeOf(it) },
        returnType = typeOf("kotlin.Unit"),
        argumentTypes = arguments.toList(),
        line = 1,
        column = 1,
    )

    private fun arrayOf(element: TypeAst) = typeOf("kotlin.Array", element)

    // ── 1: _* as any number of parameters ─────────────────────────────────────

    @Test
    fun `_* means any parameters, like *`() {
        assertNull(parseSig("java.util.regex.Pattern#compile(_*)").paramTypes)
        assertNull(parseSig("java.util.regex.Pattern#compile(*)").paramTypes)
    }

    @Test
    fun `a signature with _* matches calls with any number of arguments`() {
        val none = call("java.util.regex.Pattern.compile", "java.util.regex.Pattern")
        val one = call("java.util.regex.Pattern.compile", "java.util.regex.Pattern", typeOf("kotlin.String"))
        val two = call("java.util.regex.Pattern.compile", "java.util.regex.Pattern", typeOf("kotlin.String"), typeOf("kotlin.Int"))

        listOf(none, one, two).forEach { site ->
            assertTrue(site.matchesSig("java.util.regex.Pattern#compile(_*)"))
            assertTrue(site.matchesSigEquivalent("java.util.regex.Pattern#compile(_*)"))
        }
        assertFalse(one.matchesSig("java.util.regex.Pattern#matches(_*)"), "the method name still has to match")
    }

    // ── 2: arrays ─────────────────────────────────────────────────────────────

    private val primitiveArrays = mapOf(
        "int[]" to "kotlin.IntArray",
        "long[]" to "kotlin.LongArray",
        "short[]" to "kotlin.ShortArray",
        "byte[]" to "kotlin.ByteArray",
        "char[]" to "kotlin.CharArray",
        "boolean[]" to "kotlin.BooleanArray",
        "float[]" to "kotlin.FloatArray",
        "double[]" to "kotlin.DoubleArray",
    )

    @Test
    fun `a Java primitive array matches the Kotlin array class`() {
        primitiveArrays.forEach { (java, kotlin) ->
            val site = call("com.example.Foo.bar", "com.example.Foo", typeOf(kotlin))
            assertTrue(site.matchesSigEquivalent("com.example.Foo#bar($java)"), java)
            assertTrue(site.matchesSigEquivalent("com.example.Foo#bar($kotlin)"), "the Kotlin spelling keeps working: $kotlin")
        }
        val ints = call("com.example.Foo.bar", "com.example.Foo", typeOf("kotlin.IntArray"))
        assertFalse(ints.matchesSigEquivalent("com.example.Foo#bar(long[])"))
        assertFalse(ints.matchesSigEquivalent("com.example.Foo#bar(java.lang.Object[])"))
    }

    @Test
    fun `a Java reference array matches kotlin Array with the same element type`() {
        val strings = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf("kotlin.String")))
        val objects = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf("kotlin.Any")))

        assertTrue(strings.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
        assertTrue(objects.matchesSigEquivalent("com.example.Foo#bar(java.lang.Object[])"))
        assertFalse(strings.matchesSigEquivalent("com.example.Foo#bar(java.lang.Object[])"), "Object[] is not String[] in a signature")
        assertFalse(objects.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
        assertTrue(strings.matchesSigEquivalent("com.example.Foo#bar(kotlin.Array)"), "the erased Kotlin spelling keeps working")
        assertTrue(strings.matchesSigEquivalent("com.example.Foo#bar(kotlin.Array<kotlin.String>)"))
    }

    @Test
    fun `projections and nullable elements of kotlin Array do not get in the way`() {
        val projected = call(
            "com.example.Foo.bar", "com.example.Foo",
            TypeAst("kotlin.Array", "Array", typeArguments = listOf(TypeArgumentAst(TypeVariance.OUT, typeOf("kotlin.String")))),
        )
        val nullable = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf("kotlin.String").copy(isNullable = true)))

        assertTrue(projected.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
        assertTrue(nullable.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
    }

    @Test
    fun `nested arrays and arrays of primitives work`() {
        val matrix = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf("kotlin.IntArray")))

        assertTrue(matrix.matchesSigEquivalent("com.example.Foo#bar(int[][])"))
        assertFalse(matrix.matchesSigEquivalent("com.example.Foo#bar(long[][])"))
    }

    @Test
    fun `an array is not a plain type`() {
        val plain = call("com.example.Foo.bar", "com.example.Foo", typeOf("kotlin.String"))

        assertFalse(plain.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
        assertEquals(false, plain.matchesSigEquivalent("com.example.Foo#bar(int[])"))
    }

    @Test
    fun `a Java boxed array matches the Kotlin array of that type, and stays apart from the primitive array`() {
        val boxed = mapOf(
            "java.lang.Integer" to "kotlin.Int",
            "java.lang.Long" to "kotlin.Long",
            "java.lang.Short" to "kotlin.Short",
            "java.lang.Byte" to "kotlin.Byte",
            "java.lang.Character" to "kotlin.Char",
            "java.lang.Boolean" to "kotlin.Boolean",
            "java.lang.Float" to "kotlin.Float",
            "java.lang.Double" to "kotlin.Double",
        )
        boxed.forEach { (java, kotlin) ->
            val site = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf(kotlin)))
            assertTrue(site.matchesSigEquivalent("com.example.Foo#bar($java[])"), "$java[] is Array<$kotlin>")
        }
        val integers = call("com.example.Foo.bar", "com.example.Foo", arrayOf(typeOf("kotlin.Int")))
        val ints = call("com.example.Foo.bar", "com.example.Foo", typeOf("kotlin.IntArray"))

        assertFalse(integers.matchesSigEquivalent("com.example.Foo#bar(int[])"))
        assertFalse(ints.matchesSigEquivalent("com.example.Foo#bar(java.lang.Integer[])"))
        assertFalse(integers.matchesSigEquivalent("com.example.Foo#bar(java.lang.Long[])"))
        assertTrue(call("com.example.Foo.bar", "com.example.Foo", arrayOf(arrayOf(typeOf("kotlin.Int"))))
            .matchesSigEquivalent("com.example.Foo#bar(java.lang.Integer[][])"))
    }

    @Test
    fun `an array of unknown element type only matches Object arrays`() {
        val star = call(
            "com.example.Foo.bar", "com.example.Foo",
            TypeAst("kotlin.Array", "Array", typeArguments = listOf(TypeArgumentAst(TypeVariance.STAR, null))),
        )
        val bare = call("com.example.Foo.bar", "com.example.Foo", typeOf("kotlin.Array"))

        listOf(star, bare).forEach { site ->
            assertFalse(site.matchesSigEquivalent("com.example.Foo#bar(java.lang.String[])"))
            assertFalse(site.matchesSigEquivalent("com.example.Foo#bar(java.lang.Integer[])"))
            assertTrue(site.matchesSigEquivalent("com.example.Foo#bar(java.lang.Object[])"), "Array<*> is an Object[]")
        }
    }
}
