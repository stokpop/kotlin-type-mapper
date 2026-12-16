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
import nl.stokpop.typemapper.analyzer.EmbeddedEngine
import nl.stokpop.typemapper.analyzer.IsolatedEngine
import nl.stokpop.typemapper.analyzer.KotlinTypeMapper
import nl.stokpop.typemapper.analyzer.analyzeKotlinSources
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class EngineLifecycleTest {

    private val sources = mapOf("Life.kt" to "package com.example\n\nclass Life")

    private fun analyzeOnce(): List<String> =
        analyzeKotlinSources(sources).files.single().declarations.map { it.fqName }

    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    @AfterEach
    fun reset() {
        System.clearProperty(EmbeddedEngine.CACHE_PROPERTY)
        EmbeddedEngine.sharedCacheByDefault = posix
        KotlinTypeMapper.shutdown()
        EmbeddedEngine.releaseAll()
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
    fun `without a shared cache each process extracts a private copy that shutdown deletes`() {
        KotlinTypeMapper.shutdown()
        EmbeddedEngine.sharedCacheByDefault = false

        analyzeOnce()
        val copies = EmbeddedEngine.privateCopies()

        assertEquals(1, copies.size)
        assertTrue(copies.single().isFile, "the private copy must exist while the engine is in use")
        KotlinTypeMapper.shutdown()
        assertTrue(EmbeddedEngine.privateCopies().isEmpty(), "shutdown must forget the private copies")
        // Windows cannot delete a jar that is still open; there it is left for the orphan sweep.
        if (posix) {
            assertFalse(copies.single().exists(), "shutdown must delete the private copy")
            assertFalse(copies.single().parentFile.exists(), "shutdown must delete the private directory")
        }
    }

    @Test
    fun `shutdown does not release the private copy of an independently created engine`() {
        KotlinTypeMapper.shutdown()
        EmbeddedEngine.sharedCacheByDefault = false
        analyzeOnce()
        val shared = EmbeddedEngine.privateCopies().single()

        IsolatedEngine().use { own ->
            val copy = (EmbeddedEngine.privateCopies() - shared).single()
            KotlinTypeMapper.shutdown()

            assertTrue(copy.isFile, "shutdown must leave the copy of an engine it does not own")
            assertEquals(listOf("com.example.Life"), own.analyzeSources(sources).files.single().declarations.map { it.fqName })
            if (posix) {
                assertFalse(shared.exists(), "shutdown releases the copy of the engine it closed")
            }
        }
        assertTrue(EmbeddedEngine.privateCopies().isEmpty(), "closing the engine releases its own copy")
    }

    @Test
    fun `shutdown leaves the shared cache in place for other processes`() {
        // Not @TempDir: the engine jar can stay open, which blocks deleting it on Windows and would fail the test.
        val cache = Files.createTempDirectory("ktm-lifecycle-cache-").toFile()
        try {
            KotlinTypeMapper.shutdown()
            System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)

            analyzeOnce()
            KotlinTypeMapper.shutdown()

            val jars = cache.walkTopDown().filter { it.name == "engine.jar" }.toList()
            assertEquals(1, jars.size, "the cached engine must survive shutdown")
            assertTrue(EmbeddedEngine.privateCopies().isEmpty())
        } finally {
            System.clearProperty(EmbeddedEngine.CACHE_PROPERTY)
            cache.deleteRecursively()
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
            // Creating the engine takes a while, so shutdowns every 100 ms overlap the analyses. Bounded, because
            // on a slow file system every new engine is extracted again.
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

    /** Taking the lock creates the lock file, which refreshes the directory's time; the tests must keep it old. */
    private fun acquireAndAge(directory: File, daysOld: Long) {
        EmbeddedEngine.acquireUse(directory.toPath())
        assertTrue(directory.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(daysOld)))
    }

    private fun staleDirectory(cache: File, name: String, daysOld: Long): File {
        val directory = File(cache, name).also { it.mkdirs() }
        if (posix) {
            Files.setPosixFilePermissions(directory.toPath(), PosixFilePermissions.fromString("rwx------"))
        }
        File(directory, "engine.jar").writeText("an older engine")
        assertTrue(directory.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(daysOld)))
        return directory
    }

    @Test
    fun `extraction removes old engines of other versions and keeps recent and unrelated directories`(@TempDir cache: File) {
        val old = staleDirectory(cache, "0000000000000001", 30)
        val recent = staleDirectory(cache, "0000000000000002", 1)
        val unrelated = staleDirectory(cache, "keep-me", 30)
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)

        val current = EmbeddedEngine.extract()!!

        assertFalse(old.exists(), "an old engine of another version must be removed")
        assertTrue(recent.exists(), "a recent engine may still be in use")
        assertTrue(unrelated.exists(), "only directories named like an engine hash are ever removed")
        assertTrue(current.isFile)
    }

    @Test
    fun `an old engine directory that others can write to is not removed`(@TempDir cache: File) {
        assumeTrue(posix)
        val old = staleDirectory(cache, "0000000000000003", 30)
        Files.setPosixFilePermissions(old.toPath(), PosixFilePermissions.fromString("rwxrwxrwx"))
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)

        EmbeddedEngine.extract()

        assertTrue(old.exists(), "a directory that fails the safety checks is left alone")
    }

    @Test
    fun `an old engine directory that is in use is not removed until it is released`(@TempDir cache: File) {
        val old = staleDirectory(cache, "0000000000000004", 30)
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        acquireAndAge(old, 30)

        EmbeddedEngine.extract()
        assertTrue(old.exists(), "an engine that a running JVM uses must not be removed, however old")

        EmbeddedEngine.releaseUse(old.toPath())
        EmbeddedEngine.extract()
        assertFalse(old.exists(), "once nobody uses it, the old engine is removed")
    }

    @Test
    fun `an old engine directory used by another process is kept until that process ends`(@TempDir cache: File) {
        val old = staleDirectory(cache, "0000000000000006", 30)
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        val java = File(System.getProperty("java.home"), "bin/java").path
        val child = ProcessBuilder(java, "-cp", System.getProperty("java.class.path"), "HoldMain", old.path)
            .redirectErrorStream(true).start()
        try {
            assertEquals("HELD", child.inputStream.bufferedReader().readLine(), "the child must hold the directory")
            assertTrue(old.setLastModified(System.currentTimeMillis() - TimeUnit.DAYS.toMillis(30)))

            EmbeddedEngine.extract()
            assertTrue(old.exists(), "an engine that another process uses must not be removed")

            child.outputStream.close()
            assertTrue(child.waitFor(60, TimeUnit.SECONDS), "the child must end")
            EmbeddedEngine.extract()
            assertFalse(old.exists(), "once the other process has ended, the old engine is removed")
        } finally {
            child.destroyForcibly()
        }
    }

    @Test
    fun `an engine directory used twice stays protected until both uses are released`(@TempDir cache: File) {
        val old = staleDirectory(cache, "0000000000000005", 30)
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        acquireAndAge(old, 30)
        EmbeddedEngine.acquireUse(old.toPath())

        EmbeddedEngine.releaseUse(old.toPath())
        EmbeddedEngine.extract()
        assertTrue(old.exists(), "one user is left")

        EmbeddedEngine.releaseUse(old.toPath())
        EmbeddedEngine.extract()
        assertFalse(old.exists())
    }

    @Test
    fun `an orphan directory that is in use is not swept`(@TempDir tmp: File) {
        val busy = staleDirectory(tmp, "ktm-engine-private-busy", 3)
        acquireAndAge(busy, 3)

        EmbeddedEngine.sweepOrphans(tmp.toPath())
        assertTrue(busy.exists(), "a private copy in use must not be swept")

        EmbeddedEngine.releaseUse(busy.toPath())
        EmbeddedEngine.sweepOrphans(tmp.toPath())
        assertFalse(busy.exists())
    }

    @Test
    fun `an engine from the shared cache holds its cache directory until it is closed`(@TempDir cache: File) {
        KotlinTypeMapper.shutdown()
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        IsolatedEngine().use {
            val directory = cache.walkTopDown().single { it.name == "engine.jar" }.parentFile.toPath().toAbsolutePath().normalize()
            assertTrue(EmbeddedEngine.inUse().contains(directory), "the engine must hold its cache directory")
        }
        assertTrue(EmbeddedEngine.inUse().isEmpty(), "closing the engine releases the hold")
    }

    @Test
    fun `a running engine holds its directory until it is closed`() {
        KotlinTypeMapper.shutdown()
        EmbeddedEngine.sharedCacheByDefault = false
        IsolatedEngine().use {
            val jar = EmbeddedEngine.privateCopies().single()
            assertTrue(EmbeddedEngine.inUse().contains(jar.parentFile.toPath()), "the engine must hold its directory")
        }
        assertTrue(EmbeddedEngine.inUse().isEmpty(), "closing the engine releases the hold")
    }

    @Test
    fun `orphaned private copies of dead processes are swept after a day`(@TempDir tmp: File) {
        val orphan = staleDirectory(tmp, "ktm-engine-private-abc", 3)
        val fresh = staleDirectory(tmp, "ktm-engine-private-def", 0)
        val other = staleDirectory(tmp, "something-else", 3)

        EmbeddedEngine.sweepOrphans(tmp.toPath())

        assertFalse(orphan.exists(), "an orphaned private copy must be removed")
        assertTrue(fresh.exists(), "a recent private copy may belong to a running process")
        assertTrue(other.exists(), "directories without the private prefix are never removed")
    }
}
