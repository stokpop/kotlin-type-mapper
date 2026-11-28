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

import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/**
 * The analysis engine as one self-contained jar, embedded in this library as a resource.
 *
 * The jar is a plain byte resource, so its classes are never visible on the classpath of a host
 * application and cannot shadow the host's own classes. It is extracted once to a directory named
 * by its content hash and reused by later runs and other processes.
 */
internal object EmbeddedEngine {

    private const val RESOURCE = "/ktm-engine/engine.jar"

    /** Directory that holds the extracted engines. Defaults to a folder in the JVM's temp directory. */
    const val CACHE_PROPERTY = "typemapper.engine.cache"

    /** Extracts the embedded engine (if not extracted yet) and returns the jar file, or null when none is embedded. */
    fun extract(): File? {
        val input = EmbeddedEngine::class.java.getResourceAsStream(RESOURCE) ?: return null
        input.use { stream ->
            val cacheRoot = cacheRoot()
            cacheRoot.mkdirs()
            val temporary = Files.createTempFile(cacheRoot.toPath(), "engine-", ".tmp")
            try {
                val digest = MessageDigest.getInstance("SHA-256")
                Files.newOutputStream(temporary).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val read = stream.read(buffer)
                        if (read < 0) {
                            break
                        }
                        digest.update(buffer, 0, read)
                        output.write(buffer, 0, read)
                    }
                }
                val hash = digest.digest().joinToString("") { "%02x".format(it) }.take(HASH_LENGTH)
                val directory = File(cacheRoot, hash).also { it.mkdirs() }
                val target = File(directory, "engine.jar")
                if (!target.isFile) {
                    moveIntoPlace(temporary.toFile(), target)
                }
                return target
            } finally {
                Files.deleteIfExists(temporary)
            }
        }
    }

    private fun moveIntoPlace(source: File, target: File) {
        try {
            Files.move(source.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: AtomicMoveNotSupportedException) {
            Files.copy(source.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            // Another process placed the same content first: that file is just as good.
            if (!target.isFile) {
                throw e
            }
        }
    }

    private fun cacheRoot(): File =
        System.getProperty(CACHE_PROPERTY)?.let { File(it) }
            ?: File(File(System.getProperty("java.io.tmpdir")), "kotlin-type-mapper-engine")

    private const val BUFFER_SIZE = 64 * 1024
    private const val HASH_LENGTH = 16
}
