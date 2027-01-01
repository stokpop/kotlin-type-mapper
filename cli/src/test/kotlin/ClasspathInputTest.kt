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

import nl.stokpop.typemapper.analyzer.ClasspathException
import nl.stokpop.typemapper.analyzer.KotlinTypeMapper
import nl.stokpop.typemapper.model.TypedAstJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/** The ways to hand a classpath to `ktm analyze`, run against the built jar. */
class ClasspathInputTest {

    @TempDir
    lateinit var directory: File

    @Test
    fun `one -cp value can hold several entries joined with the path separator`() {
        val joined = library("First").path + File.pathSeparator + library("Second").path

        val run = analyze("-cp", joined)

        assertEquals(0, run.exitCode, run.log)
        assertEquals(listOf("lib.First", "lib.Second"), returnTypes())
    }

    @Test
    fun `a classpath file holds entries on separate lines or joined with the path separator`() {
        val classpathFile = File(directory, "classpath.txt")
        classpathFile.writeText("\n" + library("First").path + File.pathSeparator + "\n" + library("Second").path + "\n")

        val run = analyze("--classpath-file", classpathFile.path)

        assertEquals(0, run.exitCode, run.log)
        assertEquals(listOf("lib.First", "lib.Second"), returnTypes())
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no file names that end in a space")
    fun `paths are read as they are, also with a space at the end`() {
        library("First")
        library("Second")
        val first = File(directory, "classes-First").copyRecursivelyTo("first ")
        val second = File(directory, "classes-Second").copyRecursivelyTo("second ")
        val classpathFile = File(directory, "classpath.txt").apply { writeText(first.path + "\n") }

        val run = analyze("--classpath-file", classpathFile.path, "-cp", second.path)

        assertEquals(0, run.exitCode, run.log)
        assertEquals(listOf("lib.First", "lib.Second"), returnTypes())
    }

    @Test
    fun `missing entries fail the run and are all named`() {
        val first = File(directory, "missing-1.jar").path
        val second = File(directory, "missing-2.jar").path

        val run = analyze("-cp", first, "-cp", library("First").path, "-cp", second)

        assertEquals(1, run.exitCode, run.log)
        assertTrue(run.log.contains("not a jar file or directory: $first"), run.log)
        assertTrue(run.log.contains("not a jar file or directory: $second"), run.log)
        assertTrue(run.log.contains("--lenient-classpath"), run.log)
        assertTrue(!File(directory, "out.json").exists(), "no output must be written")
    }

    @Test
    fun `with --lenient-classpath a missing entry is a warning and the other entries are used`() {
        val missing = File(directory, "missing.jar").path

        val run = analyze("--lenient-classpath", "-cp", missing, "-cp", library("First").path, "-cp", library("Second").path)

        assertEquals(0, run.exitCode, run.log)
        assertTrue(run.log.contains("WARNING: skipping classpath entry that is not a jar file or directory: $missing"), run.log)
        assertEquals(listOf("lib.First", "lib.Second"), returnTypes())
    }

    @Test
    fun `an empty classpath file fails the run`() {
        val empty = File(directory, "empty.txt").apply { writeText("\n") }

        val run = analyze("--classpath-file", empty.path)

        assertEquals(1, run.exitCode, run.log)
        assertTrue(run.log.contains("no classpath entries"), run.log)
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "the resolver starts mvn, which Windows cannot run without the .cmd")
    fun `a failed classpath resolution fails the run unless it is lenient`() {
        // Outside the repository: the tool takes the outermost build file above the sources as the project
        val repository = directory
        directory = Files.createTempDirectory(Paths.get("/tmp"), "ktm-broken-build").toFile()
        try {
            File(directory, "pom.xml").writeText("<project>broken")

            val strict = analyze()
            val lenient = analyze("--lenient-classpath")

            assertEquals(1, strict.exitCode, strict.log)
            assertTrue(strict.log.contains("classpath resolution failed"), strict.log)
            assertEquals(0, lenient.exitCode, lenient.log)
            assertTrue(lenient.log.contains("WARNING: classpath resolution failed"), lenient.log)
        } finally {
            directory.deleteRecursively()
            directory = repository
        }
    }

    @Test
    fun `a missing classpath file is an error that names it`() {
        val missing = File(directory, "no-such.txt").path

        val run = analyze("--classpath-file", missing)

        assertNotEquals(0, run.exitCode, run.log)
        assertTrue(run.log.contains("no-such.txt"), run.log)
    }

    @Test
    fun `the library skips a missing entry with a warning`() {
        val missing = File(directory, "missing.jar")
        val original = System.err
        val errors = ByteArrayOutputStream()
        val ast = try {
            System.setErr(PrintStream(errors))
            KotlinTypeMapper.fromSources(mapOf("Sample.kt" to "fun one() = 1"), listOf(missing))
        } finally {
            System.setErr(original)
        }

        assertEquals(listOf("kotlin.Int"), ast.files.single().declarations.mapNotNull { it.returnType?.fqName })
        assertTrue(errors.toString().contains(missing.path), errors.toString())
    }

    @Test
    fun `a strict library analysis fails on a missing entry`() {
        val missing = File(directory, "missing.jar")
        val sources = File(directory, "src").apply { mkdirs() }
        File(sources, "Sample.kt").writeText("fun one() = 1\n")
        val mapper = KotlinTypeMapper(sources, listOf(missing))
        mapper.strictClasspath = true

        val failure = assertThrows(ClasspathException::class.java) { mapper.analyze() }

        assertEquals(listOf("not a jar file or directory: $missing"), failure.problems)
    }

    private class Run(val exitCode: Int, val log: String)

    private fun analyze(vararg classpathArguments: String): Run {
        val sources = File(directory, "src").apply { mkdirs() }
        File(sources, "Sample.kt").writeText("fun first() = lib.First()\nfun second() = lib.Second()\n")
        val log = File(directory, "cli.log")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(
            java, "-jar", System.getProperty("ktm.cli.jar"), "analyze", *classpathArguments,
            "-o", File(directory, "out.json").path, sources.path,
        ).redirectErrorStream(true).redirectOutput(log).start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        if (!finished) {
            process.destroyForcibly()
        }
        assertTrue(finished, "timed out: ${log.readText()}")
        return Run(process.exitValue(), log.readText())
    }

    private fun File.copyRecursivelyTo(name: String): File {
        val target = File(directory, name)
        copyRecursively(target)
        return target
    }

    private fun returnTypes(): List<String> =
        TypedAstJson.load(File(directory, "out.json")).files.single().declarations.mapNotNull { it.returnType?.fqName }

    private fun library(className: String): File {
        val source = File(directory, "java/lib/$className.java").apply {
            parentFile.mkdirs()
            writeText("package lib; public class $className {}")
        }
        val classes = File(directory, "classes-$className")
        val result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.path, source.path)
        assertEquals(0, result, "compiling the library failed")
        val jar = File(directory, "$className.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("lib/$className.class"))
            out.write(File(classes, "lib/$className.class").readBytes())
        }
        return jar
    }
}
