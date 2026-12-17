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
import nl.stokpop.typemapper.model.DeclarationAst
import nl.stokpop.typemapper.model.DeclarationKind
import nl.stokpop.typemapper.model.FileAst
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.callsMatchingPolymorphic
import nl.stokpop.typemapper.model.callsOnReceiverSubtype
import nl.stokpop.typemapper.model.callsReturningSubtype
import nl.stokpop.typemapper.model.constructorCallsOfSubtype
import nl.stokpop.typemapper.model.implementorsOf
import nl.stokpop.typemapper.model.isSupertypeOf
import nl.stokpop.typemapper.model.typeNamesEquivalent
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * The type check and the queries that use it must give the same answer for every pair of names, so a rule gets the same
 * result from `isSupertypeOf` as from `callsOnReceiverSubtype` and the other queries.
 */
class SupertypeAgreementTest {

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
        "com.example.Foo" to listOf("kotlin.collections.MutableList"),
        "com.example.Bar" to listOf("com.example.Foo"),
        "com.example.Animal" to emptyList(),
        "com.example.Dog" to listOf("com.example.Animal"),
    )

    private val names = listOf(
        "java.util.ArrayList", "java.util.AbstractList", "java.util.List", "java.util.Collection", "java.util.Set", "java.util.Map",
        "kotlin.collections.List", "kotlin.collections.MutableList", "kotlin.collections.Collection",
        "kotlin.collections.MutableCollection", "kotlin.collections.Set", "kotlin.collections.MutableSet",
        "kotlin.collections.MutableMap", "kotlin.collections.Iterable", "java.lang.Iterable", "kotlin.collections.MutableIterable",
        "com.example.Foo", "com.example.Bar", "com.example.Animal", "com.example.Dog", "com.example.Unrelated",
        "java.lang.Object", "kotlin.Any",
    )

    private fun typeOf(fqn: String) = TypeAst(fqName = fqn, simpleName = fqn.substringAfterLast('.'))

    private fun call(receiver: String) = CallSiteAst(
        calleeFqName = "$receiver.size",
        dispatchReceiverType = typeOf(receiver),
        returnType = typeOf(receiver),
        argumentTypes = emptyList(),
        line = 1,
        column = 1,
    )

    private fun constructorCall(type: String) = call(type).copy(calleeFqName = "$type.<init>")

    private fun declaration(fqn: String) = DeclarationAst(
        kind = DeclarationKind.CLASS,
        name = fqn.substringAfterLast('.'),
        fqName = fqn,
        containingDeclaration = fqn.substringBeforeLast('.'),
        line = 1,
        column = 1,
    )

    private val ast = TypedAst(
        sourceRoot = "",
        files = listOf(FileAst("Use.kt", "com.example", declarations = names.map { declaration(it) }, calls = names.map { call(it) } + names.map { constructorCall(it) })),
        typeHierarchy = hierarchy,
    )

    private fun expectedReceivers(expected: String) = names.filter { ast.isSupertypeOf(expected, it) }

    @Test
    fun `callsOnReceiverSubtype finds the receivers that the type check accepts`() {
        names.forEach { expected ->
            assertEquals(
                expectedReceivers(expected),
                ast.callsOnReceiverSubtype(expected).filter { it.calleeFqName.endsWith(".size") }.map { it.dispatchReceiverType!!.fqName },
                "receivers of $expected",
            )
        }
    }

    @Test
    fun `callsReturningSubtype finds the return types that the type check accepts`() {
        names.forEach { expected ->
            assertEquals(
                expectedReceivers(expected),
                ast.callsReturningSubtype(expected).filter { it.calleeFqName.endsWith(".size") }.map { it.returnType.fqName },
                "return types of $expected",
            )
        }
    }

    @Test
    fun `a polymorphic signature finds the receivers that the type check accepts`() {
        names.forEach { expected ->
            assertEquals(
                expectedReceivers(expected),
                ast.callsMatchingPolymorphic("$expected#size()").filter { it.calleeFqName.endsWith(".size") }.map { it.dispatchReceiverType!!.fqName },
                "polymorphic $expected#size()",
            )
        }
    }

    @Test
    fun `constructorCallsOfSubtype finds the constructed classes that the type check accepts`() {
        names.forEach { expected ->
            assertEquals(
                expectedReceivers(expected),
                ast.constructorCallsOfSubtype(expected).map { it.calleeFqName.removeSuffix(".<init>") },
                "constructed classes of $expected",
            )
        }
    }

    @Test
    fun `implementorsOf finds the proper subtypes that the type check accepts, not the queried type itself`() {
        names.forEach { expected ->
            assertEquals(
                names.filter { ast.isSupertypeOf(expected, it) && !typeNamesEquivalent(expected, it) },
                ast.implementorsOf(expected).map { it.fqName },
                "implementors of $expected",
            )
        }
        assertEquals(listOf("com.example.Dog"), ast.implementorsOf("com.example.Animal").map { it.fqName })
        assertTrue(ast.implementorsOf("java.util.List").any { it.fqName == "com.example.Bar" })
    }

    @Test
    fun `a Java collection name accepts a class that extends the Mutable type`() {
        assertTrue(ast.isSupertypeOf("java.util.List", "com.example.Bar"))
        assertTrue(ast.callsOnReceiverSubtype("java.util.List").filter { it.calleeFqName.endsWith(".size") }.any { it.dispatchReceiverType!!.fqName == "com.example.Bar" })
    }
}
