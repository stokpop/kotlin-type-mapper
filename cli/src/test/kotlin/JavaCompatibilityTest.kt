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

import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.TypedAstJson
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.io.TempDir
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.MethodSource
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/** Runs the built artifacts on real JDKs, with a classpath library that is built for a newer Java than most of them. */
@Tag("compatibility")
class JavaCompatibilityTest {

    @TempDir
    lateinit var directory: File

    @ParameterizedTest
    @MethodSource("javaExecutables")
    fun `the CLI jar resolves a type from a library built for Java 21`(java: String) {
        val output = File(directory, "cli.json")

        run(java, "-jar", System.getProperty("ktm.cli.jar"), "analyze", "--output", output.path,
            "--classpath", libraryForJava21().path, source().parent)

        assertLibraryTypeResolved(TypedAstJson.load(output))
    }

    @ParameterizedTest
    @MethodSource("javaExecutables")
    fun `the library resolves a type from a library built for Java 21`(java: String) {
        val output = File(directory, "library.json")

        run(java, "-cp", System.getProperty("ktm.library.classpath"), "LibrarySmoke",
            source().path, libraryForJava21().path, output.path)

        assertLibraryTypeResolved(TypedAstJson.load(output))
    }

    @ParameterizedTest
    @MethodSource("javaExecutables")
    fun `the engine stays isolated under a custom system class loader`(java: String) {
        run(java, "-Djava.system.class.loader=CustomSystemLoader", "-cp", System.getProperty("ktm.library.classpath"),
            "EngineIsolationSmoke")
    }

    private fun source(): File {
        val sources = File(directory, "src").apply { mkdirs() }
        return File(sources, "Sample.kt").apply {
            writeText("fun widget() = lib.Widget()\n")
        }
    }

    private fun libraryForJava21(): File {
        val source = File(directory, "lib/Widget.java").apply {
            parentFile.mkdirs()
            writeText("package lib; public class Widget {}")
        }
        val classes = File(directory, "classes")
        val result = ToolProvider.getSystemJavaCompiler()
            .run(null, null, null, "--release", "21", "-d", classes.path, source.path)
        assertEquals(0, result, "compiling the library failed")
        val jar = File(directory, "widget.jar")
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("lib/Widget.class"))
            out.write(File(classes, "lib/Widget.class").readBytes())
        }
        return jar
    }

    private fun run(vararg command: String) {
        val log = File(directory, "process.log")
        val process = ProcessBuilder(*command).redirectErrorStream(true).redirectOutput(log).start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        if (!finished) {
            process.destroyForcibly()
        }
        assertEquals(true, finished, "timed out: ${log.readText()}")
        assertEquals(0, process.exitValue(), log.readText())
    }

    private fun assertLibraryTypeResolved(ast: TypedAst) {
        val file = ast.files.single()
        assertEquals(listOf("lib.Widget"), file.declarations.mapNotNull { it.returnType?.fqName })
        assertEquals(emptyList<String>(), file.unresolvedReferences.map { it.name })
    }

    companion object {
        @JvmStatic
        fun javaExecutables(): List<String> = System.getProperty("ktm.java.executables").split(File.pathSeparator)
    }
}
