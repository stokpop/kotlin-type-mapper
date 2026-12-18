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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** The list commands: all classes with an annotation, the supertypes and subtypes of a type, and a summary. Issue 56. */
class ClassListQueryTest {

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
            "lib.Frozen" to listOf("kotlin.Any"),
        ),
        typeAnnotations = mapOf(
            "com.example.Parser" to listOf("net.jcip.annotations.ThreadSafe", "com.example.Marker"),
            "com.example.Contract" to listOf("com.google.errorprone.annotations.Immutable"),
            "lib.Cache" to listOf("net.jcip.annotations.ThreadSafe"),
            "lib.Frozen" to listOf("javax.annotation.concurrent.Immutable"),
        ),
    )

    private fun query(directory: File, vararg arguments: String) = runQuery(directory, ast, *arguments)

    @Test
    fun `types-annotated-with lists the classes that carry one of the annotations`(@TempDir directory: File) {
        val result = query(directory, "types-annotated-with", "net.jcip.annotations.ThreadSafe", "com.example.Marker")

        assertEquals(0, result.exitCode)
        assertEquals(listOf("com.example.Parser", "lib.Cache"), result.output)
    }

    @Test
    fun `types-annotated-with with include-subtypes also lists the subtypes`(@TempDir directory: File) {
        val result = query(directory, "types-annotated-with", "--include-subtypes", "net.jcip.annotations.ThreadSafe")

        assertEquals(listOf("com.example.Child", "com.example.Parser", "lib.Cache", "lib.SafeCache"), result.output)
    }

    @Test
    fun `types-annotated-with can be limited to the analysed sources`(@TempDir directory: File) {
        val sources = query(directory, "types-annotated-with", "--scope", "sources", "--include-subtypes", "net.jcip.annotations.ThreadSafe")
        val all = query(directory, "types-annotated-with", "--scope", "all", "net.jcip.annotations.ThreadSafe")

        assertEquals(listOf("com.example.Child", "com.example.Parser"), sources.output)
        assertEquals(listOf("com.example.Parser", "lib.Cache"), all.output)
    }

    @Test
    fun `the immutable preset stands for the Immutable annotations of Error Prone, JSR-305 and JCIP`(@TempDir directory: File) {
        val result = query(directory, "types-annotated-with", "--immutable")

        assertEquals(listOf("com.example.Contract", "lib.Frozen"), result.output)
    }

    @Test
    fun `the thread-safe preset also includes the immutable annotations, and can be combined with names`(@TempDir directory: File) {
        val preset = query(directory, "types-annotated-with", "--thread-safe")
        val combined = query(directory, "types-annotated-with", "--immutable", "com.example.Marker")

        assertEquals(listOf("com.example.Contract", "com.example.Parser", "lib.Cache", "lib.Frozen"), preset.output)
        assertEquals(listOf("com.example.Contract", "com.example.Parser", "lib.Frozen"), combined.output)
    }

    @Test
    fun `types-annotated-with without an annotation or a preset is a usage error`(@TempDir directory: File) {
        val result = query(directory, "types-annotated-with")

        assertEquals(1, result.exitCode)
        assertTrue(result.output.any { "give at least one ANNOTATION_FQN, --immutable or --thread-safe" in it }, "got ${result.output}")
    }

    @Test
    fun `supertypes-of lists the supertypes, nearest first`(@TempDir directory: File) {
        val result = query(directory, "supertypes-of", "com.example.Child")

        assertEquals(0, result.exitCode)
        assertEquals(listOf("com.example.Parser", "kotlin.Any", "com.example.Contract"), result.output)
        assertEquals(emptyList<String>(), query(directory, "supertypes-of", "com.example.Unknown").output)
    }

    @Test
    fun `subtypes-of lists the known subtypes, sorted, and can be limited to the sources`(@TempDir directory: File) {
        val all = query(directory, "subtypes-of", "lib.Cache")
        val any = query(directory, "subtypes-of", "kotlin.Any", "--scope", "sources")

        assertEquals(listOf("lib.SafeCache"), all.output)
        assertEquals(listOf("com.example.Child", "com.example.Parser", "com.example.Plain"), any.output)
    }

    @Test
    fun `annotated-types lists every class with its annotations`(@TempDir directory: File) {
        val all = query(directory, "annotated-types")
        val sources = query(directory, "annotated-types", "--scope", "sources")

        assertEquals(
            listOf(
                "com.example.Contract: com.google.errorprone.annotations.Immutable",
                "com.example.Parser: net.jcip.annotations.ThreadSafe, com.example.Marker",
                "lib.Cache: net.jcip.annotations.ThreadSafe",
                "lib.Frozen: javax.annotation.concurrent.Immutable",
            ),
            all.output,
        )
        assertEquals(listOf("com.example.Parser: net.jcip.annotations.ThreadSafe, com.example.Marker"), sources.output)
    }

    @Test
    fun `the help of the tool says that it is experimental`(@TempDir directory: File) {
        val result = runCli(directory, "--help")

        assertEquals(0, result.exitCode)
        assertTrue(result.output.any { "Experimental" in it }, "got ${result.output}")
    }

    @Test
    fun `the help of the new commands lists their options`(@TempDir directory: File) {
        val result = query(directory, "types-annotated-with", "--help")

        assertEquals(0, result.exitCode)
        listOf("--immutable", "--thread-safe", "--include-subtypes", "--scope").forEach { option ->
            assertTrue(result.output.any { option in it }, "$option is not in the help: ${result.output}")
        }
    }

    @Test
    fun `each preset stands for exactly its annotations`(@TempDir directory: File) {
        val presets = TypedAst(
            sourceRoot = "",
            files = emptyList(),
            typeAnnotations = mapOf(
                "p.JcipImmutable" to listOf("net.jcip.annotations.Immutable"),
                "p.Jsr305Immutable" to listOf("javax.annotation.concurrent.Immutable"),
                "p.ErrorProneImmutable" to listOf("com.google.errorprone.annotations.Immutable"),
                "p.JcipThreadSafe" to listOf("net.jcip.annotations.ThreadSafe"),
                "p.Jsr305ThreadSafe" to listOf("javax.annotation.concurrent.ThreadSafe"),
                "p.ErrorProneThreadSafe" to listOf("com.google.errorprone.annotations.ThreadSafe"),
                "p.NotThreadSafe" to listOf("javax.annotation.concurrent.NotThreadSafe"),
            ),
        )

        assertEquals(
            listOf("p.ErrorProneImmutable", "p.JcipImmutable", "p.Jsr305Immutable"),
            runQuery(directory, presets, "types-annotated-with", "--immutable").output,
        )
        assertEquals(
            listOf("p.ErrorProneImmutable", "p.ErrorProneThreadSafe", "p.JcipImmutable", "p.JcipThreadSafe", "p.Jsr305Immutable", "p.Jsr305ThreadSafe"),
            runQuery(directory, presets, "types-annotated-with", "--thread-safe").output,
            "NotThreadSafe is not in the preset",
        )
    }
}
