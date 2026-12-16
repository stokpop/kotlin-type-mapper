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
import nl.stokpop.typemapper.analyzer.IsolatedEngine
import nl.stokpop.typemapper.analyzer.KotlinTypeMapper
import nl.stokpop.typemapper.analyzer.analyzeKotlinFileList
import nl.stokpop.typemapper.analyzer.analyzeKotlinProject
import nl.stokpop.typemapper.analyzer.analyzeKotlinSources
import nl.stokpop.typemapper.model.DeclarationKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

/** Runs like a real consumer: the engine is not on the classpath, only embedded in the library. */
class IsolatedEngineTest {

    private val sources = mapOf(
        "Isolated.kt" to """
            package com.example

            class Service(val name: String) {
                fun greet(items: List<String>): Int {
                    val (a, b) = Pair(1, "x")
                    return items.size + a
                }
            }
        """.trimIndent()
    )

    @Test
    fun `the default is isolated and uses the embedded engine`() {
        assertNull(System.getProperty(KotlinTypeMapper.ISOLATED_PROPERTY), "isolation must not depend on a property")

        val declarations = analyzeKotlinSources(sources).files.single().declarations

        assertTrue(declarations.any { it.fqName == "com.example.Service" })
        assertTrue(declarations.any { it.kind == DeclarationKind.DESTRUCTURING_DECLARATION })
    }

    @Test
    fun `isolated engine is reusable for several analyses`() {
        IsolatedEngine().use { engine ->
            val first = engine.analyzeSources(sources)
            val second = engine.analyzeSources(mapOf("Other.kt" to "package com.example\n\nclass Other"))

            assertEquals(listOf("Isolated.kt"), first.files.map { it.relativePath })
            assertEquals(listOf("Other.kt"), second.files.map { it.relativePath })
        }
    }

    @Test
    fun `engine classes are not visible to the caller classloader`() {
        assertThrows(ClassNotFoundException::class.java) {
            Class.forName("nl.stokpop.typemapper.engine.EngineEntry")
        }
        IsolatedEngine().use { engine ->
            val entry = engine.engineClassLoader().loadClass("nl.stokpop.typemapper.engine.EngineEntry")
            assertTrue(entry.classLoader === engine.engineClassLoader(), "the engine must live in its own classloader")
        }
    }

    @Test
    fun `a source directory is analysed relative to its root`(@TempDir tempDir: File) {
        File(tempDir, "nested").mkdirs()
        File(tempDir, "nested/Foo.kt").writeText("package com.example\n\nclass Foo")

        val ast = analyzeKotlinProject(tempDir)

        assertEquals(listOf("nested/Foo.kt"), ast.files.map { it.relativePath.replace('\\', '/') })
        assertEquals(tempDir.canonicalPath, File(ast.sourceRoot).canonicalPath)
    }

    @Test
    fun `an explicit file list is analysed`(@TempDir tempDir: File) {
        val file = File(tempDir, "Bar.kt").also { it.writeText("package com.example\n\nclass Bar") }

        val ast = analyzeKotlinFileList(listOf(file))

        assertEquals(listOf("com.example.Bar"), ast.files.single().declarations.map { it.fqName })
    }

    // Without a standard library root of its own, the shaded engine jar itself becomes the analysis classpath.
    @Test
    fun `an analysed project cannot see the classes that are bundled in the engine`() {
        val bundled = mapOf(
            "Bundled.kt" to """
                package com.example

                import org.jetbrains.kotlin.com.intellij.openapi.util.Disposer

                fun f() = Disposer.newDisposable()
            """.trimIndent()
        )

        val file = analyzeKotlinSources(bundled).files.single()

        assertTrue(file.calls.none { "Disposer" in it.calleeFqName }, "a bundled compiler class must not resolve: ${file.calls}")
        assertTrue(file.unresolvedReferences.any { it.name == "Disposer" }, "the reference must be unresolved: ${file.unresolvedReferences}")
    }
}
