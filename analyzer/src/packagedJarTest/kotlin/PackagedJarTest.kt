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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Runs against the packaged analyzer jar, as a consumer would, not against the build output directories: the engine
 * must load in place from the entries of that jar.
 */
class PackagedJarTest {

    private val sources = mapOf("Packaged.kt" to "package com.example\n\nclass Packaged")

    @AfterEach
    fun reset() {
        KotlinTypeMapper.shutdown()
    }

    // Internal members are not visible to this suite and are mangled in the bytecode.
    private fun IsolatedEngine.internal(name: String): Any? =
        IsolatedEngine::class.java.declaredMethods.single { it.name == name || it.name.startsWith("$name$") }.invoke(this)

    private fun analyzerJar(): File =
        System.getProperty("java.class.path").split(File.pathSeparator).map { File(it) }.single { it.name.startsWith("analyzer-") && it.extension == "jar" }

    @Test
    fun `the facade analyses with the engine embedded in the jar`() {
        val ast = KotlinTypeMapper.fromSources(sources)

        assertEquals(listOf("com.example.Packaged"), ast.files.single().declarations.map { it.fqName })
    }

    @Test
    fun `the annotations of a referenced class are read from its class file with the ASM of the engine`() {
        val ast = KotlinTypeMapper.fromSources(
            mapOf("Use.kt" to "package com.example\n\nfun use(function: java.util.function.Function<String, String>) = function.apply(\"a\")"),
        )

        assertTrue("java.lang.FunctionalInterface" in ast.typeAnnotations["java.util.function.Function"].orEmpty(), "got ${ast.typeAnnotations}")
    }

    @Test
    fun `the engine is loaded in place from the entries of the jar`() {
        IsolatedEngine().use { engine ->
            engine.analyzeSources(sources)

            @Suppress("UNCHECKED_CAST")
            val url = (engine.internal("engineUrls") as List<java.net.URL>).single()
            assertEquals("jar", url.protocol)
            assertTrue(url.toString().endsWith(".jar!/ktm-engine/"), "unexpected engine location: $url")
            assertEquals(listOf("stdlib.jar"), (engine.internal("supportDirectory") as java.nio.file.Path).toFile().list()!!.sorted())
        }
    }

    @Test
    fun `the engine classes are not visible on the consumer classpath`() {
        listOf(
            "org.jetbrains.kotlin.psi.KtFile",
            "org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment",
            "kotlinx.coroutines.CoroutineDispatcher",
            "nl.stokpop.typemapper.engine.EngineEntry",
        ).forEach { name ->
            assertThrows(ClassNotFoundException::class.java, { Class.forName(name) }, "$name must not be on the classpath")
        }
    }

    @Test
    fun `the engine entries leave out the bundled libraries that no class of the compiler uses`() {
        ZipFile(analyzerJar()).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()

            val leftovers = listOf("org/jetbrains/kotlin/io/opentelemetry/", "org/jetbrains/kotlin/net/jpountz/")
                .filter { prefix -> names.any { it.startsWith("ktm-engine/$prefix") } }
            assertEquals(emptyList<String>(), leftovers)
            assertTrue(names.any { it.startsWith("ktm-engine/org/jetbrains/kotlin/psi/") }, "the compiler itself is still there")
            assertTrue(
                names.any { Regex("ktm-engine/org/jetbrains/kotlin/io/[^/]+\\.class").matches(it) },
                "the compiler's own classes directly in the io package must stay; the relocated Vavr below it does not count",
            )
        }
    }

    @Test
    fun `the jar holds the engine entries under a prefix only`() {
        ZipFile(analyzerJar()).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.filter { !it.endsWith("/") }.toList()

            assertTrue(names.contains("ktm-engine/engine.marker"))
            assertTrue(names.contains("ktm-engine/nl/stokpop/typemapper/engine/EngineEntry.class"))
            assertTrue(names.contains("ktm-support/stdlib.jar"))
            assertTrue(names.none { it.startsWith("ktm-support/") && it != "ktm-support/stdlib.jar" }, "stdlib.jar is the only support file")
            val atRoot = names.filter { it.endsWith(".class") && !it.startsWith("ktm-engine/") && !it.startsWith("nl/stokpop/typemapper/analyzer/") }
            assertEquals(emptyList<String>(), atRoot, "no engine class may be at a normal package path")
            assertTrue(names.none { it.startsWith("ktm-engine/META-INF/maven/") }, "the bundled library metadata must not be in the jar")
            val pruned = listOf("fir", "backend", "ir", "psi2ir", "js", "wasm", "konan").map { "ktm-engine/org/jetbrains/kotlin/$it/" }
            assertEquals(emptyList<String>(), pruned.filter { prefix -> names.any { it.startsWith(prefix) } }, "the compiler parts that K1 never uses must be left out")
        }
    }

    // The engines share the analyzer jar. Closing one must not break the other, which loads classes and resources lazily.
    @Test
    fun `closing one engine does not break another engine that reads the same jar`() {
        val survivor = IsolatedEngine()
        val closed = IsolatedEngine()
        try {
            survivor.analyzeSources(sources)
            closed.analyzeSources(sources)

            closed.close()

            // Classes and resources the survivor has not read yet must still be readable.
            val loader = survivor.internal("engineClassLoader") as ClassLoader
            assertEquals("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler", loader.loadClass("org.jetbrains.kotlin.cli.jvm.K2JVMCompiler").name)
            assertTrue(loader.getResourceAsStream("META-INF/extensions/compiler.xml")!!.use { it.readBytes() }.isNotEmpty())
            assertEquals(listOf("com.example.Packaged"), survivor.analyzeSources(sources).files.single().declarations.map { it.fqName })
        } finally {
            survivor.close()
            closed.close()
        }
    }

    // The engines read the jar through the JDK's shared, cached JarFile; closing it would cut a stream another engine holds.
    @Test
    fun `a stream that another engine holds open survives the close of an engine`() {
        val survivor = IsolatedEngine()
        val closed = IsolatedEngine()
        try {
            val survivorLoader = survivor.internal("engineClassLoader") as ClassLoader
            val closedLoader = closed.internal("engineClassLoader") as ClassLoader
            closedLoader.getResourceAsStream("META-INF/extensions/compiler.xml")!!.use { it.readBytes() }
            val held = survivorLoader.getResourceAsStream("META-INF/extensions/compiler.xml")!!
            val expected = survivorLoader.getResourceAsStream("META-INF/extensions/compiler.xml")!!.use { it.readBytes() }
            assertTrue(held.read() >= 0)

            closed.close()

            val rest = held.use { it.readBytes() }
            assertEquals(expected.size - 1, rest.size, "the open stream must still deliver the rest of the resource")
        } finally {
            survivor.close()
            closed.close()
        }
    }

    @Test
    fun `an engine can be created again after the engine before it was closed`() {
        repeat(3) {
            IsolatedEngine().use { engine ->
                assertEquals(listOf("com.example.Packaged"), engine.analyzeSources(sources).files.single().declarations.map { it.fqName })
            }
        }
    }
}
