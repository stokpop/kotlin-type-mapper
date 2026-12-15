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
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Assumptions.assumeFalse
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.attribute.PosixFilePermissions
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

/**
 * Runs the extraction in a real child JVM whose temp directory is read-only, as on a locked-down host.
 * The temp directory cannot be changed inside the test JVM: it is read once at startup.
 */
class EngineExtractionProcessTest {

    private class Result(val exitCode: Int, val output: String)

    private fun readOnlyTemp(parent: File): File {
        assumeTrue("posix" in FileSystems.getDefault().supportedFileAttributeViews())
        val directory = File(parent, "read-only-tmp").also { it.mkdirs() }
        Files.setPosixFilePermissions(directory.toPath(), PosixFilePermissions.fromString("r-x------"))
        assumeFalse(Files.isWritable(directory.toPath()), "the test needs a directory this user cannot write to (running as root?)")
        return directory
    }

    private fun runExtraction(parent: File, temp: File, vararg options: String): Result {
        val log = File(parent, "child.log")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val command = listOf(java, "-Djava.io.tmpdir=${temp.path}") + options +
            listOf("-cp", System.getProperty("java.class.path"), "ExtractMain")
        val process = ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log).start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail<Unit>("the child JVM did not finish within 120 seconds; output so far:\n${log.readText()}")
        }
        return Result(process.exitValue(), log.readText())
    }

    @Test
    fun `a configured cache works when the temp directory is read-only`(@TempDir parent: File) {
        val temp = readOnlyTemp(parent)
        val cache = File(parent, "cache").also { it.mkdirs() }
        Files.setPosixFilePermissions(cache.toPath(), PosixFilePermissions.fromString("rwx------"))

        val result = runExtraction(parent, temp, "-Dtypemapper.engine.cache=${cache.path}")

        assertEquals(0, result.exitCode, "the child JVM failed:\n${result.output}")
        val engine = File(result.output.lines().first { it.startsWith("ENGINE=") }.removePrefix("ENGINE="))
        assertTrue(engine.toPath().startsWith(cache.toPath()), "the engine must come from the configured cache, but is $engine")
        ZipFile(engine).use { zip -> assertTrue(zip.getEntry("nl/stokpop/typemapper/engine/EngineEntry.class") != null) }
    }

    @Test
    fun `without any writable directory the error names the properties that fix it`(@TempDir parent: File) {
        val temp = readOnlyTemp(parent)

        val result = runExtraction(parent, temp)

        assertTrue(result.exitCode != 0, "extraction cannot succeed without a writable directory")
        assertTrue("typemapper.engine.cache" in result.output, "the error must name typemapper.engine.cache:\n${result.output}")
        assertTrue("typemapper.engine.classpath" in result.output, "the error must name typemapper.engine.classpath:\n${result.output}")
    }
}
