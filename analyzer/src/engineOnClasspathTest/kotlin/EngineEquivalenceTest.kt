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
import nl.stokpop.typemapper.analyzer.analyzeKotlinSources
import nl.stokpop.typemapper.model.TypedAstJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.net.URLClassLoader
import javax.tools.ToolProvider

/**
 * Runs with the engine on the classpath (unlike the normal tests, which run like a real consumer
 * without it): compares the in-process analysis with the isolated one and simulates a host that
 * provides its own `org.jetbrains.kotlin.idea.KotlinFileType`.
 */
class EngineEquivalenceTest {

    private val sources = mapOf(
        "Isolated.kt" to """
            package com.example

            import java.util.Calendar

            class Service(val name: String) {
                fun greet(items: List<String>): Int {
                    val (a, b) = Pair(1, "x")
                    return items.size + a + Calendar.getInstance().hashCode()
                }
            }
        """.trimIndent()
    )

    @Test
    fun `isolated analysis equals in-process analysis`() {
        val inProcess = TypedAstJson.toJsonString(analyzeKotlinSources(sources))

        IsolatedEngine().use { engine ->
            assertEquals(inProcess, TypedAstJson.toJsonString(engine.analyzeSources(sources)))
        }
    }

    @Test
    fun `the facade runs isolated when the property is set and gives the same result`() {
        val inProcess = TypedAstJson.toJsonString(KotlinTypeMapper.fromSources(sources))

        System.setProperty(KotlinTypeMapper.ISOLATED_PROPERTY, "true")
        try {
            assertEquals(inProcess, TypedAstJson.toJsonString(KotlinTypeMapper.fromSources(sources)))
        } finally {
            System.clearProperty(KotlinTypeMapper.ISOLATED_PROPERTY)
        }
    }

    @Test
    fun `engine classes are loaded by the caller classloader in process and by a private one when isolated`() {
        val callerView = Class.forName("nl.stokpop.typemapper.engine.EngineEntry")

        IsolatedEngine().use { engine ->
            val isolated = engine.engineClassLoader().loadClass("nl.stokpop.typemapper.engine.EngineEntry")
            assertTrue(isolated !== callerView, "the isolated engine must not share classes with the caller")
        }
    }

    @Test
    fun `a host that provides its own KotlinFileType breaks the in-process engine but not the isolated one`(@TempDir tempDir: File) {
        val platformLoader = foreignIntellijPlatform(tempDir)
        val engineUrls = engineClasspathUrls()
        val expected = TypedAstJson.toJsonString(analyzeKotlinSources(sources))

        // Control: without isolation the host's KotlinFileType is bound and analysis fails, as in PMD-Intellij issue 346.
        val inProcessFailure = runCatching {
            IdeLikeLoader(engineUrls, platformLoader).use { host ->
                val entry = host.loadClass("nl.stokpop.typemapper.engine.EngineEntry")
                entry.getMethod("analyzeSources", String::class.java, String::class.java, Map::class.java, List::class.java)
                    .invoke(null, "", "", sources, emptyList<String>())
            }
        }
        if (inProcessFailure.isSuccess) {
            fail<Unit>("the simulated host did not break the in-process engine; the clash simulation is not valid")
        }
        val rootCause = generateSequence(inProcessFailure.exceptionOrNull()) { it.cause ?: (it as? InvocationTargetException)?.targetException }
            .last()
        assertTrue(
            rootCause is ClassCastException && rootCause.message.orEmpty().contains("org.jetbrains.kotlin.idea.KotlinFileType"),
            "expected the ClassCastException of PMD-Intellij issue 346, but got: $rootCause"
        )

        // Isolation: the same host, but the engine runs in its own classloader.
        IdeLikeLoader(engineUrls, platformLoader).use { host ->
            val engineClass = host.loadClass("nl.stokpop.typemapper.analyzer.IsolatedEngine")
            val engine = engineClass.getConstructor().newInstance()
            try {
                val json = engineClass.getMethod("analyzeSourcesToJson", Map::class.java, List::class.java)
                    .invoke(engine, sources, emptyList<File>())
                assertEquals(expected, json)
            } finally {
                (engine as AutoCloseable).close()
            }
        }
    }


    /** A "platform" with its own org.jetbrains.kotlin.idea.KotlinFileType, as the IDE's Kotlin plugin has. */
    private fun foreignIntellijPlatform(tempDir: File): ClassLoader {
        val sourceDir = File(tempDir, "src/org/jetbrains/kotlin/idea").also { it.mkdirs() }
        val source = File(sourceDir, "KotlinFileType.java")
        source.writeText("package org.jetbrains.kotlin.idea;\npublic class KotlinFileType { public static final KotlinFileType INSTANCE = new KotlinFileType(); }\n")
        val classesDir = File(tempDir, "classes").also { it.mkdirs() }
        val compiler = ToolProvider.getSystemJavaCompiler() ?: fail("a JDK is required to compile the platform stub")
        val exit = compiler.run(null, null, null, "-d", classesDir.absolutePath, source.absolutePath)
        assertEquals(0, exit, "compiling the platform stub failed")
        return URLClassLoader(arrayOf(classesDir.toURI().toURL()), ClassLoader.getPlatformClassLoader())
    }

    private fun engineClasspathUrls(): Array<URL> =
        System.getProperty("java.class.path").split(File.pathSeparator)
            .filter { it.isNotEmpty() }
            .map { File(it).toURI().toURL() }
            .toTypedArray()
}

/** Resolves org.jetbrains.kotlin.idea.* parent-first from the platform, everything else child-first, as an IDE plugin loader does. */
private class IdeLikeLoader(urls: Array<URL>, parent: ClassLoader) : URLClassLoader(urls, parent) {
    override fun loadClass(name: String, resolve: Boolean): Class<*> = synchronized(getClassLoadingLock(name)) {
        var loaded = findLoadedClass(name)
        if (loaded == null && name.startsWith("org.jetbrains.kotlin.idea.")) {
            loaded = try {
                parent.loadClass(name)
            } catch (e: ClassNotFoundException) {
                null
            }
        }
        if (loaded == null) {
            loaded = try {
                findClass(name)
            } catch (e: ClassNotFoundException) {
                parent.loadClass(name)
            }
        }
        if (resolve) {
            resolveClass(loaded)
        }
        loaded
    }
}
