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
import nl.stokpop.typemapper.model.DeclarationAst
import nl.stokpop.typemapper.model.DeclarationKind
import nl.stokpop.typemapper.model.FileAst
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.knownSubtypesOf
import nl.stokpop.typemapper.model.supertypesOf
import nl.stokpop.typemapper.model.typesWithAnyAnnotation
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The list queries behind the CLI commands: all classes with an annotation, and the supertypes and subtypes of a type. */
class TypeListQueriesTest {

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
        files = listOf(
            FileAst("Own.kt", "com.example", declarations = listOf("com.example.Parser", "com.example.Child", "com.example.Plain").map { declaration(it) }, calls = emptyList()),
        ),
        typeHierarchy = mapOf(
            "com.example.Child" to listOf("com.example.Parser"),
            "com.example.Parser" to listOf("kotlin.Any", "com.example.Contract"),
            "com.example.Plain" to listOf("kotlin.Any"),
            "lib.Cache" to listOf("kotlin.Any"),
            "lib.SafeCache" to listOf("lib.Cache"),
        ),
        typeAnnotations = mapOf(
            "com.example.Parser" to listOf("net.jcip.annotations.ThreadSafe"),
            "com.example.Contract" to listOf("com.google.errorprone.annotations.Immutable"),
            "lib.Cache" to listOf("net.jcip.annotations.ThreadSafe"),
        ),
    )

    @Test
    fun `the classes that carry any of the annotations themselves`() {
        assertEquals(
            listOf("com.example.Parser", "lib.Cache"),
            ast.typesWithAnyAnnotation(listOf("net.jcip.annotations.ThreadSafe")),
        )
        assertEquals(
            listOf("com.example.Contract", "com.example.Parser", "lib.Cache"),
            ast.typesWithAnyAnnotation(listOf("net.jcip.annotations.ThreadSafe", "com.google.errorprone.annotations.Immutable")),
        )
        assertEquals(emptyList<String>(), ast.typesWithAnyAnnotation(listOf("com.example.Other")))
        assertEquals(emptyList<String>(), ast.typesWithAnyAnnotation(emptyList()))
    }

    @Test
    fun `with subtypes the classes that have an annotated supertype are listed too`() {
        assertEquals(
            listOf("com.example.Child", "com.example.Parser", "lib.Cache", "lib.SafeCache"),
            ast.typesWithAnyAnnotation(listOf("net.jcip.annotations.ThreadSafe"), includeSubtypes = true),
        )
    }

    @Test
    fun `only the analysed sources can be asked for`() {
        assertEquals(
            listOf("com.example.Parser"),
            ast.typesWithAnyAnnotation(listOf("net.jcip.annotations.ThreadSafe"), sourcesOnly = true),
        )
        assertEquals(
            listOf("com.example.Child", "com.example.Parser"),
            ast.typesWithAnyAnnotation(listOf("net.jcip.annotations.ThreadSafe"), includeSubtypes = true, sourcesOnly = true),
        )
    }

    @Test
    fun `the supertypes of a type, nearest first`() {
        assertEquals(listOf("com.example.Parser", "kotlin.Any", "com.example.Contract"), ast.supertypesOf("com.example.Child"))
        assertEquals(emptyList<String>(), ast.supertypesOf("com.example.Unknown"))
    }

    @Test
    fun `the known subtypes of a type, from the hierarchy and sorted, without the type itself`() {
        assertEquals(
            listOf("com.example.Child", "com.example.Contract", "com.example.Parser", "com.example.Plain", "lib.Cache", "lib.SafeCache"),
            ast.knownSubtypesOf("kotlin.Any"),
            "Contract has no hierarchy key because it has no supertypes, it is only a supertype of Parser",
        )
        assertEquals(listOf("lib.SafeCache"), ast.knownSubtypesOf("lib.Cache"))
        assertEquals(listOf("com.example.Child"), ast.knownSubtypesOf("com.example.Parser"))
        assertEquals(listOf("com.example.Child"), ast.knownSubtypesOf("com.example.Parser", sourcesOnly = true))
        assertEquals(emptyList<String>(), ast.knownSubtypesOf("lib.SafeCache"))
    }

    @Test
    fun `a type that is only a supertype or only annotated is a candidate too`() {
        val sparse = TypedAst(
            sourceRoot = "",
            files = emptyList(),
            typeHierarchy = mapOf("p.Impl" to listOf("p.OnlySuper")),
            typeAnnotations = mapOf("p.OnlyAnnotated" to listOf("p.Marker")),
        )

        assertEquals(listOf("p.Impl", "p.OnlyAnnotated", "p.OnlySuper"), sparse.knownSubtypesOf("kotlin.Any"))
        assertEquals(listOf("p.OnlyAnnotated"), sparse.typesWithAnyAnnotation(listOf("p.Marker")))
    }
}
