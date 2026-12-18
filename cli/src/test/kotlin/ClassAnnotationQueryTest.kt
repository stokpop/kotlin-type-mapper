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
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.concurrent.TimeUnit

/** The queries on the annotations of a class and on the supertype check, run through the built shaded jar. Issue 56. */
class ClassAnnotationQueryTest {

    private class Result(val exitCode: Int, val output: List<String>)

    private fun astFile(directory: File): File {
        val ast = TypedAst(
            sourceRoot = "",
            files = emptyList(),
            typeHierarchy = mapOf(
                "com.example.Child" to listOf("com.example.Parser"),
                "com.example.Parser" to listOf("kotlin.Any", "com.example.Contract"),
            ),
            typeAnnotations = mapOf(
                "com.example.Parser" to listOf("net.jcip.annotations.ThreadSafe", "com.example.Marker"),
                "com.example.Contract" to listOf("com.google.errorprone.annotations.Immutable"),
            ),
        )
        return File(directory, "ast.json").also { TypedAstJson.save(ast, it) }
    }

    private fun query(directory: File, vararg arguments: String): Result {
        val java = File(System.getProperty("java.home"), "bin/java").path
        val log = File(directory, "child-${arguments.joinToString("-").hashCode()}.log")
        val process = ProcessBuilder(java, "-jar", File(System.getProperty("ktm.cli.jar")).path, "query", astFile(directory).path, *arguments)
            .redirectErrorStream(true).redirectOutput(log).start()
        if (!process.waitFor(120, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            fail<Unit>("the tool did not finish within 120 seconds; output so far:\n${log.readText()}")
        }
        return Result(process.exitValue(), log.readLines().filter { it.isNotBlank() && !it.startsWith("WARNING") })
    }

    @Test
    fun `type-annotations lists the annotations of the class itself`(@TempDir directory: File) {
        val parser = query(directory, "type-annotations", "com.example.Parser")
        val child = query(directory, "type-annotations", "com.example.Child")

        assertEquals(0, parser.exitCode)
        assertEquals(listOf("net.jcip.annotations.ThreadSafe", "com.example.Marker"), parser.output)
        assertEquals(0, child.exitCode, "no annotation is not an error")
        assertEquals(emptyList<String>(), child.output, "a subclass does not carry the annotations of its superclass")
    }

    @Test
    fun `has-annotation answers for the class itself and exits 1 for no`(@TempDir directory: File) {
        val yes = query(directory, "has-annotation", "com.example.Parser", "net.jcip.annotations.ThreadSafe")
        val no = query(directory, "has-annotation", "com.example.Child", "net.jcip.annotations.ThreadSafe")

        assertEquals(0, yes.exitCode)
        assertEquals(listOf("true"), yes.output)
        assertEquals(1, no.exitCode)
        assertEquals(listOf("false"), no.output)
    }

    @Test
    fun `has-annotation with include-supertypes also looks at the supertypes, and takes several annotations`(@TempDir directory: File) {
        val superclass = query(directory, "has-annotation", "--include-supertypes", "com.example.Child", "net.jcip.annotations.ThreadSafe")
        val anyOf = query(directory, "has-annotation", "--include-supertypes", "com.example.Child", "com.example.Other", "com.google.errorprone.annotations.Immutable")
        val none = query(directory, "has-annotation", "--include-supertypes", "com.example.Child", "com.example.Other")

        assertEquals(listOf(0, 0, 1), listOf(superclass.exitCode, anyOf.exitCode, none.exitCode))
        assertEquals(listOf("true"), superclass.output)
        assertEquals(listOf("true"), anyOf.output)
        assertEquals(listOf("false"), none.output)
    }

    @Test
    fun `is-supertype-of answers and exits 1 for no`(@TempDir directory: File) {
        val yes = query(directory, "is-supertype-of", "com.example.Parser", "com.example.Child")
        val no = query(directory, "is-supertype-of", "com.example.Child", "com.example.Parser")

        assertEquals(0, yes.exitCode)
        assertEquals(listOf("true"), yes.output)
        assertEquals(1, no.exitCode)
        assertEquals(listOf("false"), no.output)
    }
}
