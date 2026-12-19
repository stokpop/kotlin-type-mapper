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
import nl.stokpop.typemapper.model.TypedAstJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Runs the built shaded jar, which is what a user downloads. The other tests of this module use the unshaded
 * classpath, so the shaded jar's contents and its way of resolving the standard library are only checked here.
 */
class PackagedCliTest {

    private fun cliJar(): File = File(System.getProperty("ktm.cli.jar"))

    // A class directly in org/jetbrains/kotlin/io is the compiler's own; a relocated library sits in a package below it (io/vavr).
    private val compilerOwnIoClass = Regex("org/jetbrains/kotlin/io/[^/]+\\.class")

    private val prunedPrefixes = listOf("fir", "backend", "ir", "psi2ir", "js", "wasm", "konan").map { "org/jetbrains/kotlin/$it/" }

    @Test
    fun `the jar leaves out the compiler parts K1 never uses and the embedded copy of the engine`() {
        ZipFile(cliJar()).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()

            assertEquals(emptyList<String>(), prunedPrefixes.filter { prefix -> names.any { it.startsWith(prefix) } })
            assertTrue(names.none { it.startsWith("ktm-engine/") || it.startsWith("ktm-support/") }, "the engine must not be shipped twice")
            assertTrue(names.contains("nl/stokpop/typemapper/engine/EngineEntry.class"), "the engine itself must be in the jar")
            assertTrue(names.contains("org/jetbrains/kotlin/resolve/BindingContext.class"), "the resolver must stay")
        }
    }

    @Test
    fun `the jar leaves out the bundled libraries that no class of the compiler uses`() {
        ZipFile(cliJar()).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()

            val leftovers = listOf("org/jetbrains/kotlin/io/opentelemetry/", "org/jetbrains/kotlin/net/jpountz/").filter { prefix -> names.any { it.startsWith(prefix) } }
            assertEquals(emptyList<String>(), leftovers)
            assertTrue(names.any { compilerOwnIoClass.matches(it) }, "only the libraries are left out, not the compiler's own classes directly in the io package")
        }
    }

    @Test
    fun `the tool resolves typealiased exception constructors against its own standard library`(@TempDir directory: File) {
        val sources = File(directory, "src").also { it.mkdirs() }
        File(sources, "Alias.kt").writeText(
            """
            package com.example

            fun f(): Nothing { throw IllegalArgumentException("x") }
            fun g() { RuntimeException("y") }
            """.trimIndent()
        )
        // An explicit classpath: otherwise the tool resolves the classpath of the nearest Gradle project above the sources,
        // which here is this module, and finds a real standard library, so the test would not see the tool's own.
        val emptyClasspath = File(directory, "no-classpath").also { it.mkdirs() }
        val output = File(directory, "out.json")
        val log = File(directory, "child.log")
        val java = File(System.getProperty("java.home"), "bin/java").path

        val process = ProcessBuilder(java, "-jar", cliJar().path, "analyze", "-cp", emptyClasspath.path, "-o", output.path, sources.path)
            .redirectErrorStream(true).redirectOutput(log).start()
        if (!process.waitFor(240, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail<Unit>("the tool did not finish within 240 seconds; output so far:\n${log.readText()}")
        }
        assertEquals(0, process.exitValue(), "the tool failed:\n${log.readText()}")

        val callees = TypedAstJson.fromString(output.readText()).files.single().calls.map { it.calleeFqName }
        assertEquals(listOf("kotlin.IllegalArgumentException.<init>", "kotlin.RuntimeException.<init>"), callees)
    }
}
