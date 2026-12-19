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
import nl.stokpop.typemapper.analyzer.analyzeKotlinSources
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipFile

/** The engine is the compiler without the parts that only code generation and K2 use. */
class EngineJarContentTest {

    private val unusedByK1 = listOf(
        "org/jetbrains/kotlin/fir/",
        "org/jetbrains/kotlin/backend/",
        "org/jetbrains/kotlin/ir/",
        "org/jetbrains/kotlin/psi2ir/",
        "org/jetbrains/kotlin/js/",
        "org/jetbrains/kotlin/wasm/",
        "org/jetbrains/kotlin/konan/",
    )

    // Libraries that the IntelliJ platform code in the compiler jar bundles and that the analysis never reaches:
    // OpenTelemetry (tracing) and lz4-java with its native libraries (the compression of IntelliJ's persistent maps).
    private val unusedLibraries = listOf(
        "org/jetbrains/kotlin/io/opentelemetry/",
        "org/jetbrains/kotlin/net/jpountz/",
    )

    // A class directly in org/jetbrains/kotlin/io is the compiler's own; a relocated library sits in a package below it (io/vavr).
    private val compilerOwnIoClass = Regex("org/jetbrains/kotlin/io/[^/]+\\.class")

    // The shaded engine jar that the build embeds; PackagedJarTest checks the packaged analyzer jar the same way.
    private fun engineEntries(): List<String> =
        ZipFile(File(System.getProperty("ktm.engine.jar"))).use { zip -> zip.entries().asSequence().map { it.name }.toList() }

    @Test
    fun `the engine leaves out the compiler parts the K1 analysis never uses`() {
        val entries = engineEntries()

        val leftovers = unusedByK1.filter { prefix -> entries.any { it.startsWith(prefix) } }

        assertTrue(leftovers.isEmpty(), "still in the engine: $leftovers")
        assertTrue(entries.any { it.startsWith("org/jetbrains/kotlin/resolve/") }, "the resolver must stay")
    }

    @Test
    fun `the engine leaves out the bundled libraries that no class of the compiler uses`() {
        val entries = engineEntries()

        val leftovers = unusedLibraries.filter { prefix -> entries.any { it.startsWith(prefix) } }

        assertEquals(emptyList<String>(), leftovers)
        assertTrue(entries.any { compilerOwnIoClass.matches(it) }, "the compiler's own classes directly in the io package must stay")
    }

    // The analysed code sees the plain stdlib.jar of the support files, so this guards the embedded analysis.
    // The in-process mode (the CLI) still resolves against the jar the engine runs from.
    @Test
    fun `constructors of typealiased exceptions keep their Kotlin names`() {
        val sources = mapOf(
            "Alias.kt" to """
                package com.example

                fun f(): Nothing { throw IllegalArgumentException("x") }
                fun g() { RuntimeException("y") }
            """.trimIndent()
        )

        val callees = analyzeKotlinSources(sources).files.single().calls.map { it.calleeFqName }

        assertEquals(
            listOf("kotlin.IllegalArgumentException.<init>", "kotlin.RuntimeException.<init>"),
            callees,
        )
    }
}
