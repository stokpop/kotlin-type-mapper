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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * A host hosts the analyzer from a copy of the packaged jar in a classloader of its own, as an IDE does with a plugin.
 * When the engines are closed and the host is gone, nothing may hold the jar any more: the JDK keeps the JarFile that
 * the engine loader reads through cached, so it has to be released when the last engine closes, or a jar that is
 * replaced at the same path is read stale, and Windows cannot delete it.
 */
class PackagedJarReleaseTest {

    private val sources = mapOf("Release.kt" to "package com.example\n\nclass Release")

    private fun openHandles(jar: File): Int {
        val target = jar.toPath().toRealPath().toString()
        return Files.list(Path.of("/proc/self/fd")).use { links ->
            links.filter { link -> runCatching { Files.readSymbolicLink(link).toString() == target }.getOrDefault(false) }.count().toInt()
        }
    }

    private fun replaceMarker(jar: File, content: String) {
        val original = File(jar.parentFile, "original.jar")
        jar.copyTo(original, overwrite = true)
        ZipFile(original).use { zip ->
            ZipOutputStream(jar.outputStream().buffered()).use { out ->
                out.setLevel(Deflater.BEST_SPEED)
                for (entry in zip.entries()) {
                    out.putNextEntry(ZipEntry(entry.name))
                    if (entry.name == "ktm-engine/engine.marker") {
                        out.write(content.toByteArray())
                    } else {
                        zip.getInputStream(entry).use { it.copyTo(out) }
                    }
                    out.closeEntry()
                }
            }
        }
        original.delete()
    }

    private fun linuxOnly() = assumeTrue(Files.isDirectory(Path.of("/proc/self/fd")), "counts the open handles of this process through /proc")

    @Test
    fun `closing the last engine releases the jar and a jar replaced at the same path is read fresh`(@TempDir directory: File) {
        linuxOnly()
        val live = File(directory, "live.jar").also { analyzerJar().copyTo(it) }

        PluginLikeLoader(hostUrls(live)).use { host ->
            val engine = HostedEngine(host)
            assertTrue("Release" in engine.analyze())
            assertTrue(engine.marker().startsWith("The analysis engine"))
            engine.close()
        }
        assertEquals(0, openHandles(live), "nothing may hold the jar after the engine and the host are closed")

        replaceMarker(live, "REPLACED VERSION\n")
        PluginLikeLoader(hostUrls(live)).use { host ->
            val engine = HostedEngine(host)
            assertEquals("REPLACED VERSION", engine.marker().trim(), "a replaced jar must not be read stale")
            engine.close()
        }
        assertEquals(0, openHandles(live))
    }

    @Test
    fun `the jar is released only when the last of several engines closes`(@TempDir directory: File) {
        linuxOnly()
        val live = File(directory, "live.jar").also { analyzerJar().copyTo(it) }

        PluginLikeLoader(hostUrls(live)).use { host ->
            val first = HostedEngine(host)
            val second = HostedEngine(host)
            first.analyze()
            second.analyze()

            first.close()
            assertTrue("Release" in second.analyze(), "the other engine must keep working")
            assertTrue(second.marker().startsWith("The analysis engine"))
            second.close()
        }
        assertEquals(0, openHandles(live), "nothing may hold the jar after the last engine and the host are closed")
    }
}
