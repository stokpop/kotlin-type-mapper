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
import nl.stokpop.typemapper.model.isSupertypeOf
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

    private val readOnlyTypes = listOf(
        "kotlin.collections.Collection",
        "kotlin.collections.List",
        "kotlin.collections.Set",
        "kotlin.collections.Map",
        "kotlin.collections.Iterable",
        "kotlin.collections.Iterator",
        "kotlin.collections.Map.Entry",
    )

    @Test
    fun `a Kotlin Mutable type accepts the same subtypes as the Java type`() {
        pairs.forEach { (mutable, java) ->
            receivers.filterNot { it in readOnlyTypes }.forEach { receiver ->
                assertEquals(ast.isSupertypeOf(java, receiver), ast.isSupertypeOf(mutable, receiver), "isSupertypeOf $mutable / $java for $receiver")
            }
        }
    }

    @Test
    fun `the Mutable types match what the issue asks for`() {
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableCollection", "java.util.ArrayList"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableCollection", "kotlin.collections.MutableList"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableCollection", "kotlin.collections.MutableSet"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableList", "java.util.ArrayList"))
    }

    @Test
    fun `unrelated types are still not matched`() {
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableList", "kotlin.collections.MutableSet"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableSet", "java.util.ArrayList"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableMap", "java.util.ArrayList"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableCollection", "com.example.Unrelated"))
    }

    @Test
    fun `the read-only types keep their documented behaviour`() {
        assertFalse(ast.isSupertypeOf("kotlin.collections.List", "kotlin.collections.MutableList"), "pairwise, as documented")
        assertTrue(ast.isSupertypeOf("kotlin.collections.List", "java.util.ArrayList"))
        assertTrue(ast.isSupertypeOf("java.util.List", "kotlin.collections.MutableList"))
    }

    @Test
    fun `a read-only Kotlin collection type is not a Mutable type`() {
        val mutableTypes = pairs.map { it.first } + "kotlin.collections.MutableMap.MutableEntry"
        readOnlyTypes.forEach { readOnly ->
            mutableTypes.forEach { mutable ->
                assertFalse(ast.isSupertypeOf(mutable, readOnly), "isSupertypeOf $mutable, $readOnly")
                assertFalse(ast.isSupertypeOf(mutable, "$readOnly?"), "isSupertypeOf $mutable, $readOnly?")
                assertFalse(ast.isSupertypeOf(mutable, "$readOnly<kotlin.String>"), "isSupertypeOf $mutable, $readOnly<kotlin.String>")
            }
        }
    }

    @Test
    fun `a read-only Kotlin type is not a Mutable type under any spelling of the names`() {
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableMap.MutableEntry", "kotlin.collections.Map\$Entry"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableMap\$MutableEntry", "kotlin.collections.Map.Entry"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableMap\$MutableEntry", "kotlin.collections.Map\$Entry"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableMap.MutableEntry", "kotlin.collections.Map.Entry<kotlin.String, kotlin.Int>?"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableList<kotlin.String>?", "kotlin.collections.List<kotlin.String>?"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableCollection<*>", "kotlin.collections.List<*>"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableListIterator", "kotlin.collections.ListIterator"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.MutableIterator", "kotlin.collections.ListIterator"))
    }

    @Test
    fun `a Mutable entry type still accepts the Java entry type under both spellings`() {
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableMap.MutableEntry", "java.util.Map\$Entry"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableMap\$MutableEntry", "java.util.Map\$Entry"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableMap.MutableEntry", "kotlin.collections.MutableMap.MutableEntry"))
    }

    @Test
    fun `a read-only Kotlin type still matches the Java type and its own name`() {
        assertTrue(ast.isSupertypeOf("java.util.List", "kotlin.collections.List"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.List", "kotlin.collections.List"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.Collection", "kotlin.collections.List"))
    }

    @Test
    fun `a Mutable type still accepts the Java and the Mutable types, and the classes that implement them`() {
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableList", "java.util.List"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableList", "kotlin.collections.MutableList"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableCollection", "kotlin.collections.MutableList"))
        assertTrue(ast.isSupertypeOf("kotlin.collections.MutableList", "java.util.ArrayList"))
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
    fun `the receiver and return type queries follow isSupertypeOf for a Mutable target`() {
        val mutable = "kotlin.collections.MutableCollection"
        val java = "java.util.Collection"

        assertFalse(readOnlyAst.isSupertypeOf(mutable, "kotlin.collections.Collection"), "a read-only receiver is not a Mutable type")
        assertTrue(readOnlyAst.isSupertypeOf(java, "kotlin.collections.Collection"))
        assertEquals(2, readOnlyAst.callsOnReceiverSubtype(java).size)
        assertEquals(2, readOnlyAst.callsReturningSubtype(java).size)
        assertEquals(
            listOf("kotlin.collections.MutableList.size"),
            readOnlyAst.callsOnReceiverSubtype(mutable).map { it.calleeFqName },
        )
        assertEquals(
            listOf("kotlin.collections.MutableList.size"),
            readOnlyAst.callsReturningSubtype(mutable).map { it.calleeFqName },
        )
        assertEquals(
            listOf("kotlin.collections.MutableList.size"),
            readOnlyAst.callsOnReceiverSubtype("kotlin.collections.MutableList").map { it.calleeFqName },
            "a Mutable target still does not match a different read-only receiver",
        )
    }
}
