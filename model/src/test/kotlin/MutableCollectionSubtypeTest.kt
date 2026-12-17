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
import nl.stokpop.typemapper.model.FileAst
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.callsMatchingPolymorphic
import nl.stokpop.typemapper.model.callsOnReceiverSubtype
import nl.stokpop.typemapper.model.callsReturningSubtype
import nl.stokpop.typemapper.model.isSubtypeOf
import nl.stokpop.typemapper.model.isSubtypeOfUpward
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * A signature with a Kotlin Mutable collection type must match the same receivers as the signature with the Java type
 * (`kotlin.collections.MutableCollection#add(_)` as `java.util.Collection#add(_)`). Issue 44, part 4.
 */
class MutableCollectionSubtypeTest {

    // Shaped like the reflection output of the engine: the read-only Kotlin names stand for the Java collection types.
    private val hierarchy = mapOf(
        "java.util.ArrayList" to listOf("java.util.AbstractList", "kotlin.collections.List", "java.util.RandomAccess"),
        "java.util.AbstractList" to listOf("kotlin.collections.List"),
        "kotlin.collections.List" to listOf("kotlin.collections.Collection"),
        "kotlin.collections.MutableList" to listOf("kotlin.collections.Collection"),
        "kotlin.collections.Collection" to listOf("kotlin.collections.Iterable"),
        "kotlin.collections.MutableCollection" to listOf("kotlin.collections.Iterable"),
        "kotlin.collections.MutableSet" to listOf("kotlin.collections.Collection"),
        "kotlin.collections.Set" to listOf("kotlin.collections.Collection"),
        "kotlin.collections.MutableMap" to emptyList(),
        "kotlin.collections.MutableIterator" to emptyList(),
    )

    private val pairs = listOf(
        "kotlin.collections.MutableCollection" to "java.util.Collection",
        "kotlin.collections.MutableList" to "java.util.List",
        "kotlin.collections.MutableSet" to "java.util.Set",
        "kotlin.collections.MutableMap" to "java.util.Map",
        "kotlin.collections.MutableIterator" to "java.util.Iterator",
        "kotlin.collections.MutableIterable" to "java.lang.Iterable",
    )

    private val receivers = listOf(
        "java.util.ArrayList",
        "kotlin.collections.MutableList",
        "kotlin.collections.List",
        "kotlin.collections.MutableCollection",
        "kotlin.collections.MutableSet",
        "kotlin.collections.MutableMap",
        "kotlin.collections.MutableIterator",
        "com.example.Unrelated",
    )

    private fun typeOf(fqn: String) = TypeAst(fqName = fqn, simpleName = fqn.substringAfterLast('.'))

    private fun call(callee: String, receiver: String, vararg arguments: String) = CallSiteAst(
        calleeFqName = callee,
        dispatchReceiverType = typeOf(receiver),
        returnType = typeOf("kotlin.Unit"),
        argumentTypes = arguments.map { typeOf(it) },
        line = 1,
        column = 1,
    )

    private val ast = TypedAst(
        sourceRoot = "",
        files = listOf(
            FileAst(
                relativePath = "Use.kt",
                packageFqName = "com.example",
                declarations = emptyList(),
                calls = listOf(
                    call("java.util.ArrayList.add", "java.util.ArrayList", "kotlin.String"),
                    call("kotlin.collections.MutableList.add", "kotlin.collections.MutableList", "kotlin.String"),
                    call("kotlin.collections.MutableCollection.add", "kotlin.collections.MutableCollection", "kotlin.String"),
                    call("kotlin.collections.MutableSet.add", "kotlin.collections.MutableSet", "kotlin.String"),
                    call("kotlin.collections.MutableMap.put", "kotlin.collections.MutableMap", "kotlin.String", "kotlin.Int"),
                ),
            ),
        ),
        typeHierarchy = hierarchy,
    )

    @Test
    fun `a Kotlin Mutable type accepts the same subtypes as the Java type`() {
        pairs.forEach { (mutable, java) ->
            receivers.forEach { receiver ->
                assertEquals(ast.isSubtypeOf(java, receiver), ast.isSubtypeOf(mutable, receiver), "isSubtypeOf $mutable / $java for $receiver")
                assertEquals(ast.isSubtypeOfUpward(java, receiver), ast.isSubtypeOfUpward(mutable, receiver), "isSubtypeOfUpward $mutable / $java for $receiver")
            }
        }
    }

    @Test
    fun `the Mutable types match what the issue asks for`() {
        assertTrue(ast.isSubtypeOf("kotlin.collections.MutableCollection", "java.util.ArrayList"))
        assertTrue(ast.isSubtypeOf("kotlin.collections.MutableCollection", "kotlin.collections.MutableList"))
        assertTrue(ast.isSubtypeOf("kotlin.collections.MutableCollection", "kotlin.collections.MutableSet"))
        assertTrue(ast.isSubtypeOf("kotlin.collections.MutableList", "java.util.ArrayList"))
        assertTrue(ast.isSubtypeOfUpward("kotlin.collections.MutableCollection", "java.util.ArrayList"))
        assertTrue(ast.isSubtypeOfUpward("kotlin.collections.MutableList", "java.util.ArrayList"))
    }

    @Test
    fun `unrelated types are still not matched`() {
        assertFalse(ast.isSubtypeOf("kotlin.collections.MutableList", "kotlin.collections.MutableSet"))
        assertFalse(ast.isSubtypeOf("kotlin.collections.MutableSet", "java.util.ArrayList"))
        assertFalse(ast.isSubtypeOf("kotlin.collections.MutableMap", "java.util.ArrayList"))
        assertFalse(ast.isSubtypeOf("kotlin.collections.MutableCollection", "com.example.Unrelated"))
        assertFalse(ast.isSubtypeOfUpward("kotlin.collections.MutableSet", "java.util.ArrayList"))
    }

    @Test
    fun `the read-only types keep their documented behaviour`() {
        assertFalse(ast.isSubtypeOf("kotlin.collections.List", "kotlin.collections.MutableList"), "pairwise, as documented")
        assertTrue(ast.isSubtypeOf("kotlin.collections.List", "java.util.ArrayList"))
        assertTrue(ast.isSubtypeOf("java.util.List", "kotlin.collections.MutableList"))
    }

    @Test
    fun `receiver queries accept the Mutable spelling`() {
        val callees = ast.callsOnReceiverSubtype("kotlin.collections.MutableCollection").map { it.calleeFqName }.sorted()

        assertEquals(
            listOf("java.util.ArrayList.add", "kotlin.collections.MutableCollection.add", "kotlin.collections.MutableList.add", "kotlin.collections.MutableSet.add"),
            callees,
        )
        assertEquals(callees, ast.callsOnReceiverSubtype("java.util.Collection").map { it.calleeFqName }.sorted())
    }

    @Test
    fun `a polymorphic signature with a Mutable type matches the same calls as the Java signature`() {
        val kotlin = ast.callsMatchingPolymorphic("kotlin.collections.MutableCollection#add(_)").map { it.calleeFqName }.sorted()

        assertEquals(
            listOf("java.util.ArrayList.add", "kotlin.collections.MutableCollection.add", "kotlin.collections.MutableList.add", "kotlin.collections.MutableSet.add"),
            kotlin,
        )
        assertEquals(kotlin, ast.callsMatchingPolymorphic("java.util.Collection#add(_)").map { it.calleeFqName }.sorted())
        assertEquals(
            listOf("java.util.ArrayList.add", "kotlin.collections.MutableList.add"),
            ast.callsMatchingPolymorphic("kotlin.collections.MutableList#add(_)").map { it.calleeFqName }.sorted(),
        )
    }

    // ── the read-only types keep their contract in every query ────────────────

    private fun returning(callee: String, receiver: String, returnType: String) = call(callee, receiver).copy(returnType = typeOf(returnType))

    private val readOnlyAst = TypedAst(
        sourceRoot = "",
        files = listOf(
            FileAst(
                relativePath = "Use.kt",
                packageFqName = "com.example",
                declarations = emptyList(),
                calls = listOf(
                    returning("kotlin.collections.Collection.size", "kotlin.collections.Collection", "kotlin.collections.Collection"),
                    returning("kotlin.collections.MutableList.size", "kotlin.collections.MutableList", "kotlin.collections.MutableList"),
                ),
            ),
        ),
        typeHierarchy = hierarchy + mapOf("com.example.Foo" to listOf("kotlin.collections.MutableList")),
    )

    @Test
    fun `a read-only signature does not match a Mutable receiver in the polymorphic query`() {
        assertEquals(emptyList<String>(), readOnlyAst.callsMatchingPolymorphic("kotlin.collections.List#size()").map { it.calleeFqName })
        assertEquals(
            listOf("kotlin.collections.MutableList.size"),
            readOnlyAst.callsMatchingPolymorphic("java.util.List#size()").map { it.calleeFqName },
        )
    }

    @Test
    fun `the upward and the downward check agree through a source class`() {
        listOf("kotlin.collections.List", "kotlin.collections.Collection", "kotlin.collections.MutableCollection").forEach { expected ->
            assertEquals(
                readOnlyAst.isSubtypeOf(expected, "com.example.Foo"),
                readOnlyAst.isSubtypeOfUpward(expected, "com.example.Foo"),
                "$expected for com.example.Foo",
            )
        }
        assertFalse(readOnlyAst.isSubtypeOfUpward("kotlin.collections.List", "com.example.Foo"))
    }

    @Test
    fun `the receiver and return type queries follow isSubtypeOf for a Mutable target`() {
        val mutable = "kotlin.collections.MutableCollection"
        val java = "java.util.Collection"

        assertTrue(readOnlyAst.isSubtypeOf(mutable, "kotlin.collections.Collection"))
        assertEquals(readOnlyAst.callsOnReceiverSubtype(java), readOnlyAst.callsOnReceiverSubtype(mutable))
        assertEquals(readOnlyAst.callsReturningSubtype(java), readOnlyAst.callsReturningSubtype(mutable))
        assertEquals(2, readOnlyAst.callsOnReceiverSubtype(mutable).size)
        assertEquals(
            listOf("kotlin.collections.MutableList.size"),
            readOnlyAst.callsOnReceiverSubtype("kotlin.collections.MutableList").map { it.calleeFqName },
            "a Mutable target still does not match a different read-only receiver",
        )
    }
}
