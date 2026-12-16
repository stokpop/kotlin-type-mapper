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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.FileSystems
import java.nio.file.Files
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class EngineLifecycleTest {

    private val sources = mapOf("Life.kt" to "package com.example\n\nclass Life")

    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    private fun analyzeOnce(): List<String> =
        analyzeKotlinSources(sources).files.single().declarations.map { it.fqName }

    @AfterEach
    fun reset() {
        KotlinTypeMapper.shutdown()
    }

    @Test
    fun `an analysis after shutdown recreates the engine`() {
        assertEquals(listOf("com.example.Life"), analyzeOnce())

        KotlinTypeMapper.shutdown()

        assertEquals(listOf("com.example.Life"), analyzeOnce())
    }

    @Test
    fun `shutdown without an engine and shutdown twice are harmless`() {
        KotlinTypeMapper.shutdown()
        KotlinTypeMapper.shutdown()
        analyzeOnce()
        KotlinTypeMapper.shutdown()
        KotlinTypeMapper.shutdown()
    }

    @Test
    fun `shutdown does not touch the files of an independently created engine`() {
        analyzeOnce()
        IsolatedEngine().use { own ->
            own.analyzeSources(sources)
            val directory = own.supportDirectory()!!

            KotlinTypeMapper.shutdown()

            assertTrue(Files.isDirectory(directory), "shutdown must leave the files of an engine it does not own")
            assertEquals(listOf("com.example.Life"), own.analyzeSources(sources).files.single().declarations.map { it.fqName })
        }
    }

    @Test
    fun `close deletes the files of the engine it closes`() {
        val engine = IsolatedEngine()
        engine.analyzeSources(sources)
        val directory = engine.supportDirectory()!!

        engine.close()

        if (posix) {
            assertFalse(Files.exists(directory), "close must delete the support directory")
        }
    }

    @Test
    fun `analyses running during shutdowns finish and the engine comes back`() {
        KotlinTypeMapper.shutdown()
        val done = AtomicBoolean(false)
        val shutdowns = AtomicInteger()
        val pool = Executors.newFixedThreadPool(5)
        try {
            val analyses = (1..4).map { pool.submit(Callable { analyzeOnce() }) }
            // Creating the engine takes a while, so shutdowns every 100 ms overlap the analyses. Bounded.
            val shutdownLoop = pool.submit {
                while (!done.get() && shutdowns.get() < 8) {
                    Thread.sleep(100)
                    KotlinTypeMapper.shutdown()
                    shutdowns.incrementAndGet()
                }
            }

            analyses.forEach { assertEquals(listOf("com.example.Life"), it.get(180, TimeUnit.SECONDS)) }
            done.set(true)
            shutdownLoop.get(180, TimeUnit.SECONDS)
        } finally {
            pool.shutdownNow()
        }
        assertTrue(shutdowns.get() >= 1, "shutdown must have run while the analyses were running")
        assertEquals(listOf("com.example.Life"), analyzeOnce())
    }
}
