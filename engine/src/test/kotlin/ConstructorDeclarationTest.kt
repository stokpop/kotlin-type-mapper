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
import nl.stokpop.typemapper.engine.analyzeKotlinSources
import nl.stokpop.typemapper.model.DeclarationAst
import nl.stokpop.typemapper.model.DeclarationKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Every constructor with parameters is a CONSTRUCTOR declaration: the secondary ones and the primary one, whether or not
 * the primary constructor parameters are also properties. Issue 74.
 */
class ConstructorDeclarationTest {

    private fun declarations(source: String): List<DeclarationAst> =
        analyzeKotlinSources(mapOf("Foo.kt" to source.trimIndent())).files.flatMap { it.declarations }

    private fun constructors(source: String): List<DeclarationAst> =
        declarations(source).filter { it.kind == DeclarationKind.CONSTRUCTOR }

    private fun DeclarationAst.parameterTypes(): List<String> = parameters.map { "${it.name}:${it.type.fqName}" }

    @Test
    fun `a secondary constructor is a CONSTRUCTOR with its parameters`() {
        val found = constructors(
            """
            package com.example

            class Foo(val id: Int) {
                constructor(a: Int, b: String) : this(a)
            }
            """
        ).filter { it.parameters.size == 2 }

        assertEquals(1, found.size)
        assertEquals("com.example.Foo.<init>", found.single().fqName)
        assertEquals("com.example.Foo", found.single().containingDeclaration)
        assertEquals("com.example.Foo", found.single().returnType?.fqName)
        assertEquals(listOf("a:kotlin.Int", "b:kotlin.String"), found.single().parameterTypes())
        assertEquals(4, found.single().line)
    }

    @Test
    fun `a primary constructor is a CONSTRUCTOR with all its parameters, also those that are no property`() {
        val found = constructors(
            """
            package com.example

            class Foo(name: String, val id: Int)
            """
        )

        assertEquals(1, found.size)
        assertEquals("Foo", found.single().name)
        assertEquals("com.example.Foo.<init>", found.single().fqName)
        assertEquals("com.example.Foo", found.single().containingDeclaration)
        assertEquals("com.example.Foo", found.single().returnType?.fqName)
        assertEquals(listOf("name:kotlin.String", "id:kotlin.Int"), found.single().parameterTypes())
        assertEquals(3, found.single().line)
        assertEquals(10, found.single().column, "the primary constructor starts at its opening parenthesis")
    }

    @Test
    fun `a primary constructor parameter that is a property stays a PROPERTY`() {
        val properties = declarations(
            """
            package com.example

            class Foo(name: String, val id: Int)
            """
        ).filter { it.kind == DeclarationKind.PROPERTY }

        assertEquals(listOf("id"), properties.map { it.name })
    }

    @Test
    fun `the type of a primary constructor parameter is resolved`() {
        val found = constructors(
            """
            package com.example

            class Foo(d: java.util.Date, names: List<String>)
            """
        ).single()

        assertEquals(listOf("d:java.util.Date", "names:kotlin.collections.List"), found.parameterTypes())
    }

    @Test
    fun `a primary constructor with modifiers and annotations starts at its first token and keeps the annotations`() {
        val found = constructors(
            """
            package com.example

            class Bar @Deprecated("x") private constructor(x: Int = 1)
            """
        ).single()

        assertEquals(listOf("x:kotlin.Int"), found.parameterTypes())
        assertEquals(3, found.line)
        assertEquals(11, found.column, "the primary constructor starts at its annotation")
        assertTrue(found.annotations.any { it.fqName == "kotlin.Deprecated" }, "annotations: ${found.annotations.map { it.fqName }}")
    }

    @Test
    fun `an enum class has its primary constructor`() {
        val found = constructors(
            """
            package com.example

            enum class Color(val rgb: Int) { RED(1) }
            """
        ).single()

        assertEquals("com.example.Color", found.containingDeclaration)
        assertEquals(listOf("rgb:kotlin.Int"), found.parameterTypes())
    }

    @Test
    fun `a class with a primary and a secondary constructor has both`() {
        val found = constructors(
            """
            package com.example

            class Foo(name: String) {
                constructor(a: Int) : this("x")
            }
            """
        )

        assertEquals(listOf(listOf("name:kotlin.String"), listOf("a:kotlin.Int")), found.sortedBy { it.line }.map { it.parameterTypes() })
    }

    @Test
    fun `an interface and an object have no constructor`() {
        val found = constructors(
            """
            package com.example

            interface Shape
            object Single
            """
        )

        assertEquals(emptyList<DeclarationAst>(), found)
    }

    @Test
    fun `an explicit empty primary constructor is a CONSTRUCTOR, the implicit default constructor is not`() {
        val found = constructors(
            """
            package com.example

            class Plain
            class Explicit()
            """
        )

        assertEquals(listOf("com.example.Explicit"), found.map { it.containingDeclaration })
        assertEquals(emptyList<String>(), found.single().parameterTypes())
        assertEquals(4, found.single().line)
    }

    @Test
    fun `a primary constructor starts at its keyword or its modifier when it has no annotation`() {
        val found = constructors(
            """
            package com.example

            class Keyword constructor(x: Int)
            class Modifier private constructor(x: Int)
            """
        ).sortedBy { it.line }

        assertEquals(listOf(3 to 15, 4 to 16), found.map { it.line to it.column })
    }

    @Test
    fun `the range of a primary constructor ends at its closing parenthesis, not at the end of the class`() {
        val found = constructors(
            """
            package com.example

            class Foo(
                name: String,
            ) {
                val upper = name.uppercase()
            }
            """
        ).single()

        assertEquals(3 to 10, found.line to found.column)
        assertEquals(5 to 1, found.endLine to found.endColumn)
    }
}
