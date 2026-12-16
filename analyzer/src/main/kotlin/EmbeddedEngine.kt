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
package nl.stokpop.typemapper.analyzer

import java.io.IOException
import java.net.URL
import java.nio.file.Files
import java.nio.file.Path

/**
 * The analysis engine as entries of this library, loaded in place.
 *
 * The engine's classes are stored under `ktm-engine/` in this library's jar, so they are not on the classpath
 * of a host application (their paths do not match their packages) and cannot shadow the host's own classes.
 * [IsolatedEngine] loads them from there with a classloader of its own, so nothing is extracted.
 *
 * Two small files must exist on disk, because the compiler reads them by path: the standard library that the
 * analysed code sees, and the compiler's extension descriptors. They are written to a directory that only the
 * current user can use ([Support]) and deleted when the engine is closed. Nothing from them is executed.
 */
internal object EmbeddedEngine {

    private const val MARKER_NAME = "engine.marker"
    private const val MARKER = "/ktm-engine/$MARKER_NAME"
    private const val STDLIB = "/ktm-support/stdlib.jar"
    private const val PLUGIN_ROOT = "/ktm-support/plugin-root.jar"

    /**
     * The directory URL of the engine's entries inside this library, or null when none is embedded.
     *
     * The loader of a host can hand out URLs with a stream handler of its own: the plugin loader of IntelliJ does, and
     * its connection logs "Do not use URL connection as JarURLConnection" and opens the jar again whenever the JDK asks
     * it for the JarFile, which is for every class and resource. A URL derived from such a URL inherits the handler, so
     * the URL of a `jar:` entry is built from its text, which gets the JDK's own handler.
     */
    @Suppress("DEPRECATION")
    fun engineUrl(): URL? {
        val marker = EmbeddedEngine::class.java.getResource(MARKER) ?: return null
        val text = marker.toExternalForm()
        return if (text.startsWith("jar:file:") && text.endsWith(MARKER_NAME)) URL(text.removeSuffix(MARKER_NAME)) else URL(marker, ".")
    }

    /** The files of one engine: a private directory with the standard library and the compiler descriptors. */
    class Support internal constructor(val directory: Path) : AutoCloseable {
        val stdlib: Path = directory.resolve("stdlib.jar")
        val pluginRoot: Path = directory.resolve("plugin-root.jar")

        /** Deletes the files. A file that cannot be deleted, for example because it is open on Windows, is left behind. */
        override fun close() {
            try {
                Files.newDirectoryStream(directory).use { files -> files.forEach { Files.deleteIfExists(it) } }
                Files.deleteIfExists(directory)
            } catch (e: IOException) {
                directory.toFile().deleteOnExit()
            }
        }
    }

    fun createSupport(): Support {
        try {
            val directory = Files.createTempDirectory("ktm-engine-")
            val support = Support(directory)
            try {
                copy(STDLIB, support.stdlib)
                copy(PLUGIN_ROOT, support.pluginRoot)
            } catch (e: IOException) {
                support.close()
                throw e
            }
            return support
        } catch (e: IOException) {
            throw IllegalStateException(
                "Cannot write the files the analysis engine needs to ${System.getProperty("java.io.tmpdir")}. Set " +
                    "-Djava.io.tmpdir=<a directory that you can write to>, or ship the engine as a jar file and set " +
                    "-D${IsolatedEngine.ENGINE_CLASSPATH_PROPERTY}=<that jar>, which needs no files.",
                e,
            )
        }
    }

    private fun copy(resource: String, target: Path) {
        val stream = EmbeddedEngine::class.java.getResourceAsStream(resource) ?: throw IOException("The embedded $resource is missing")
        stream.use { Files.copy(it, target) }
    }
}
