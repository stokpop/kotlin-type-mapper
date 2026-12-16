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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.zip.ZipFile

/**
 * The engine is not extracted: its classes are loaded in place from the entries under `ktm-engine/` of this
 * library. Only two small files must exist on disk, because the compiler reads them by path: the standard
 * library the analysed code sees and the compiler's extension descriptors.
 */
class EmbeddedEngineTest {

    private val sources = mapOf("Embedded.kt" to "package com.example\n\nclass Embedded")

    private val posix = "posix" in FileSystems.getDefault().supportedFileAttributeViews()

    private fun fqNames(engine: IsolatedEngine) = engine.analyzeSources(sources).files.single().declarations.map { it.fqName }

    @Test
    fun `the engine is loaded in place and no engine jar is extracted`() {
        IsolatedEngine().use { engine ->
            assertEquals(listOf("com.example.Embedded"), fqNames(engine))

            val urls = engine.engineUrls()
            assertEquals(1, urls.size)
            assertTrue(urls.single().path.endsWith("/ktm-engine/"), "the engine must load from the embedded entries: ${urls.single()}")
            val names = engine.supportDirectory()!!.toFile().list()!!.sorted()
            assertEquals(listOf("plugin-root.jar", "stdlib.jar"), names, "only the two support files are written to disk")
        }
    }

    @Test
    fun `the support files are the plain standard library and the compiler descriptors`() {
        IsolatedEngine().use { engine ->
            fqNames(engine)
            val directory = engine.supportDirectory()!!.toFile()

            ZipFile(File(directory, "stdlib.jar")).use { zip ->
                assertNotNull(zip.getEntry("kotlin/Unit.class"))
                assertNull(zip.getEntry("nl/stokpop/typemapper/engine/EngineEntry.class"), "the standard library must not contain the engine")
                assertNull(zip.getEntry("org/jetbrains/kotlin/psi/KtFile.class"), "nor the compiler")
            }
            ZipFile(File(directory, "plugin-root.jar")).use { zip ->
                assertNotNull(zip.getEntry("META-INF/extensions/compiler.xml"))
            }
        }
    }

    @Test
    fun `each engine has its own private support directory that close deletes`() {
        val first = IsolatedEngine()
        val second = IsolatedEngine()
        try {
            fqNames(first)
            fqNames(second)
            val firstDirectory = first.supportDirectory()!!
            val secondDirectory = second.supportDirectory()!!
            assertNotEquals(firstDirectory, secondDirectory, "engines must not share a directory")
            if (posix) {
                assertEquals(PosixFilePermissions.fromString("rwx------"), Files.getPosixFilePermissions(firstDirectory))
            }

            first.close()

            if (posix) {
                assertFalse(Files.exists(firstDirectory), "close must delete the directory of its own engine")
            }
            assertTrue(Files.isDirectory(secondDirectory), "and leave the directory of another engine")
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `nothing is written before the engine is first used`() {
        IsolatedEngine().use { engine ->
            assertNull(engine.supportDirectory(), "creating the engine must not touch the disk")
        }
    }

    @Test
    fun `an explicit engine jar is loaded as it is and needs no support files`() {
        val engineJar = File(System.getProperty("ktm.engine.jar"))
        assumeTrue(engineJar.isFile, "the engine jar is built by the build")

        IsolatedEngine(listOf(engineJar)).use { engine ->
            assertEquals(listOf("com.example.Embedded"), fqNames(engine))
            assertNull(engine.supportDirectory(), "an explicit engine jar needs no support files")
        }
    }

    @Test
    fun `the embedded engine can be found`() {
        assertNotNull(EmbeddedEngine.engineUrl(), "the library embeds its engine")
    }
}
