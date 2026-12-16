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
import nl.stokpop.typemapper.analyzer.defaultCacheName
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.InputStream
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermission
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.zip.ZipFile

class EmbeddedEngineTest {

    // These tests extract engines without an IsolatedEngine, so nothing else releases their private copies.
    @AfterEach
    fun releasePrivateCopies() {
        EmbeddedEngine.releaseAll()
    }

    private fun <T> withCache(cache: File, action: () -> T): T {
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        try {
            return action()
        } finally {
            System.clearProperty(EmbeddedEngine.CACHE_PROPERTY)
        }
    }

    private fun sha256(stream: InputStream): String =
        stream.use { input ->
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) {
                    break
                }
                digest.update(buffer, 0, read)
            }
            digest.digest().joinToString("") { "%02x".format(it) }
        }

    private val embeddedDigest: String by lazy {
        sha256(EmbeddedEngine::class.java.getResourceAsStream("/ktm-engine/engine.jar")!!)
    }

    private fun hasEmbeddedContent(file: File): Boolean = file.isFile && sha256(file.inputStream()) == embeddedDigest

    private fun isPosix(): Boolean = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    private fun ownerOnly() = PosixFilePermissions.fromString("rwx------")

    private fun discard(used: File, cache: File) {
        if (!used.toPath().startsWith(cache.toPath())) {
            used.parentFile.deleteRecursively()
        }
    }

    @Test
    fun `extraction yields a jar with the engine entry and is idempotent`(@TempDir cache: File) {
        val (first, second) = withCache(cache) { EmbeddedEngine.extract() to EmbeddedEngine.extract() }

        assertNotNull(first, "the engine must be embedded in the library")
        assertEquals(first, second, "the same content must land in the same place")
        ZipFile(first!!).use { zip ->
            assertNotNull(zip.getEntry("nl/stokpop/typemapper/engine/EngineEntry.class"))
        }
        assertEquals(1, cache.listFiles { file -> file.isDirectory }!!.size, "one content directory only")
        assertEquals(0, first.parentFile.listFiles { file -> file.name.endsWith(".tmp") }!!.size, "no temporary files left")
    }

    @Test
    fun `extraction into two caches gives the same content name`(@TempDir first: File, @TempDir second: File) {
        val a = withCache(first) { EmbeddedEngine.extract()!! }
        val b = withCache(second) { EmbeddedEngine.extract()!! }

        assertEquals(a.parentFile.name, b.parentFile.name)
        assertEquals(a.length(), b.length())
    }

    private val embeddedStdlibDigest: String by lazy {
        sha256(EmbeddedEngine::class.java.getResourceAsStream("/ktm-engine/stdlib.jar")!!)
    }

    @Test
    fun `the standard library is extracted next to the engine`(@TempDir cache: File) {
        val engine = withCache(cache) { EmbeddedEngine.extract()!! }

        val stdlib = EmbeddedEngine.stdlibNextTo(engine)

        assertNotNull(stdlib, "a standard library jar must sit next to the engine")
        assertEquals(embeddedStdlibDigest, sha256(stdlib!!.inputStream()))
        ZipFile(stdlib).use { zip ->
            assertNotNull(zip.getEntry("kotlin/Unit.class"))
            assertTrue(zip.getEntry("nl/stokpop/typemapper/engine/EngineEntry.class") == null, "it must not contain the engine")
        }
    }

    @Test
    fun `a cached standard library with other content is neither used nor overwritten`(@TempDir cache: File) {
        val engine = withCache(cache) { EmbeddedEngine.extract()!! }
        val planted = EmbeddedEngine.stdlibNextTo(engine)!!
        val foreign = "not the standard library".toByteArray()
        planted.writeBytes(foreign)

        val used = withCache(cache) { EmbeddedEngine.extract()!! }
        try {
            assertNotEquals(engine, used, "a cache with a foreign standard library must not be used")
            assertEquals(embeddedStdlibDigest, sha256(EmbeddedEngine.stdlibNextTo(used)!!.inputStream()))
            assertArrayEquals(foreign, planted.readBytes(), "a file in the cache must not be overwritten")
        } finally {
            discard(used, cache)
        }
    }

    @Test
    fun `a cached jar with other content is neither loaded nor overwritten`(@TempDir cache: File) {
        val planted = withCache(cache) { EmbeddedEngine.extract()!! }
        val foreign = "not the engine".toByteArray()
        planted.writeBytes(foreign)

        val used = withCache(cache) { EmbeddedEngine.extract()!! }
        try {
            assertTrue(hasEmbeddedContent(used), "the returned engine must have the embedded content")
            assertNotEquals(planted, used, "the foreign file must not be used")
            assertArrayEquals(foreign, planted.readBytes(), "a file in the cache must not be overwritten")
        } finally {
            discard(used, cache)
        }
    }

    @Test
    fun `a partially written cached jar is neither loaded nor overwritten`(@TempDir cache: File) {
        val partial = withCache(cache) { EmbeddedEngine.extract()!! }
        val half = partial.readBytes().copyOf((partial.length() / 2).toInt())
        partial.writeBytes(half)

        val used = withCache(cache) { EmbeddedEngine.extract()!! }
        try {
            assertTrue(hasEmbeddedContent(used), "the returned engine must have the embedded content")
            assertNotEquals(partial, used, "the partial file must not be used")
            assertArrayEquals(half, partial.readBytes(), "a file in the cache must not be overwritten")
        } finally {
            discard(used, cache)
        }
    }

    @Test
    fun `concurrent extractions all get a complete engine and leave one clean cache entry`(@TempDir cache: File) {
        val results = withCache(cache) {
            val pool = Executors.newFixedThreadPool(6)
            try {
                pool.invokeAll(List(6) { Callable { EmbeddedEngine.extract()!! } }).map { it.get() }
            } finally {
                pool.shutdown()
            }
        }
        try {
            assertTrue(results.all { hasEmbeddedContent(it) }, "every caller must get a complete engine")
            val cacheEntries = cache.listFiles { file -> file.isDirectory }!!
            assertEquals(1, cacheEntries.size)
            assertEquals(
                listOf("engine.jar", "stdlib.jar"),
                cacheEntries.single().list()!!.filter { it != "in-use.lock" }.sorted(),
                "no temporary files may be left",
            )
        } finally {
            results.forEach { discard(it, cache) }
        }
    }

    @Test
    fun `a new cache is readable by its owner only`(@TempDir parent: File) {
        assumeTrue(isPosix())
        val cache = File(parent, "new-cache")

        val used = withCache(cache) { EmbeddedEngine.extract()!! }

        listOf(cache, used.parentFile, used).forEach { path ->
            val permissions = Files.getPosixFilePermissions(path.toPath())
            assertEquals(
                emptySet<PosixFilePermission>(),
                permissions.filter { it.name.startsWith("GROUP") || it.name.startsWith("OTHERS") }.toSet(),
                "$path must not be accessible to group or others",
            )
        }
    }

    @Test
    fun `a cache directory that others can write to is not used`(@TempDir parent: File) {
        assumeTrue(isPosix())
        val shared = File(parent, "shared").also { it.mkdirs() }
        Files.setPosixFilePermissions(shared.toPath(), PosixFilePermissions.fromString("rwxrwxrwx"))

        val used = withCache(shared) { EmbeddedEngine.extract()!! }
        try {
            assertTrue(hasEmbeddedContent(used))
            assertFalse(used.toPath().startsWith(shared.toPath()), "an unsafe cache must not be used")
            assertEquals(emptyList<String>(), shared.list()!!.toList(), "nothing may be written to an unsafe cache")
        } finally {
            discard(used, shared)
        }
    }

    @Test
    fun `a cache directory that is a symbolic link is not used`(@TempDir parent: File) {
        assumeTrue(isPosix())
        val real = File(parent, "real").also { Files.createDirectory(it.toPath(), ownerOnly().let { p -> PosixFilePermissions.asFileAttribute(p) }) }
        val link = File(parent, "link")
        Files.createSymbolicLink(link.toPath(), real.toPath())

        val used = withCache(link) { EmbeddedEngine.extract()!! }
        try {
            assertTrue(hasEmbeddedContent(used))
            assertFalse(used.toPath().startsWith(real.toPath()) || used.toPath().startsWith(link.toPath()), "a linked cache must not be used")
            assertEquals(emptyList<String>(), real.list()!!.toList(), "nothing may be written through the link")
        } finally {
            discard(used, parent)
        }
    }

    @Test
    fun `the default cache name is private to the user and safe as a file name`() {
        assertEquals("kotlin-type-mapper-engine-pp", defaultCacheName("pp"))
        assertEquals("kotlin-type-mapper-engine-a_b_c", defaultCacheName("a b/c"))
        assertEquals("kotlin-type-mapper-engine-user", defaultCacheName(""))
        assertEquals("kotlin-type-mapper-engine-user", defaultCacheName(null))
    }
}
