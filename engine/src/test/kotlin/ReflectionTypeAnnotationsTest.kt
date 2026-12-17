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
import nl.stokpop.typemapper.engine.analyzeKotlinSources
import nl.stokpop.typemapper.engine.buildTypeAnnotations
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import javax.tools.ToolProvider

/** Annotations of referenced classes, for rules that ask whether a class is @ThreadSafe. Issue 42. */
class ReflectionTypeAnnotationsTest {

    private fun compile(tempDir: File, vararg sources: Pair<String, String>): File {
        val sourceDir = File(tempDir, "src").also { it.mkdirs() }
        val classesDir = File(tempDir, "classes").also { it.mkdirs() }
        val files = sources.map { (name, text) ->
            File(sourceDir, name).also { it.parentFile.mkdirs() }.also { file -> file.writeText(text) }
        }
        val compiler = ToolProvider.getSystemJavaCompiler() ?: fail("a JDK is required to compile the test classes")
        val exit = compiler.run(null, null, null, "-d", classesDir.path, *files.map { it.path }.toTypedArray())
        assertEquals(0, exit, "compiling the test classes failed")
        return classesDir
    }

    private fun loaderOver(classesDir: File) =
        URLClassLoader(arrayOf(classesDir.toURI().toURL()), ClassLoader.getPlatformClassLoader())

    private val runtimeAnnotation = "p/ThreadSafe.java" to
        "package p;\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.RUNTIME)\npublic @interface ThreadSafe {}\n"
    private val classRetentionAnnotation = "p/ClassOnly.java" to
        "package p;\nimport java.lang.annotation.*;\n@Retention(RetentionPolicy.CLASS)\npublic @interface ClassOnly {}\n"

    @Test
    fun `a class with a runtime annotation is in the map, and an unannotated class is not`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Safe.java" to "package p;\n@ThreadSafe\npublic class Safe {}\n",
            "p/Plain.java" to "package p;\npublic class Plain {}\n",
        )

        val annotations = buildTypeAnnotations(setOf("p.Safe", "p.Plain"), loaderOver(classes))

        assertEquals(mapOf("p.Safe" to listOf("p.ThreadSafe")), annotations)
    }

    @Test
    fun `the supertypes of a seed type are covered too`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Marker.java" to "package p;\n@ThreadSafe\npublic interface Marker {}\n",
            "p/Base.java" to "package p;\n@ThreadSafe\npublic class Base {}\n",
            "p/Child.java" to "package p;\npublic class Child extends Base implements Marker {}\n",
        )

        val annotations = buildTypeAnnotations(setOf("p.Child"), loaderOver(classes))

        assertEquals(setOf("p.Base", "p.Marker"), annotations.keys, "the annotated interface without supertypes is found too")
    }

    @Test
    fun `an annotation with class retention is read from the class file`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, classRetentionAnnotation,
            "p/Hidden.java" to "package p;\n@ClassOnly\npublic class Hidden {}\n",
        )

        assertEquals(mapOf("p.Hidden" to listOf("p.ClassOnly")), buildTypeAnnotations(setOf("p.Hidden"), loaderOver(classes)))
    }

    @Test
    fun `meta-annotations are left out, other annotations of the JDK are kept`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Old.java" to "package p;\n@Deprecated\n@ThreadSafe\n@FunctionalInterface\npublic interface Old { void run(); }\n",
        )

        val annotations = buildTypeAnnotations(setOf("p.Old", "p.ThreadSafe"), loaderOver(classes))

        assertEquals(listOf("java.lang.Deprecated", "p.ThreadSafe", "java.lang.FunctionalInterface"), annotations["p.Old"])
        assertFalse("p.ThreadSafe" in annotations, "the @Retention of an annotation class says nothing about it")
    }

    @Test
    fun `the filter can be replaced`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Old.java" to "package p;\n@Deprecated\n@ThreadSafe\npublic class Old {}\n",
        )

        val annotations = buildTypeAnnotations(setOf("p.Old"), loaderOver(classes)) { it == "p.ThreadSafe" }

        assertEquals(mapOf("p.Old" to listOf("p.ThreadSafe")), annotations)
    }

    @Test
    fun `an annotation whose class is missing is still listed by name`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Gone.java" to "package p;\n@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)\n@interface Gone {}\n",
            "p/Broken.java" to "package p;\n@ThreadSafe\n@Gone\npublic class Broken {}\n",
            "p/Safe.java" to "package p;\n@ThreadSafe\npublic class Safe {}\n",
        )
        File(classes, "p/Gone.class").delete()

        val annotations = buildTypeAnnotations(setOf("p.Broken", "p.Safe"), loaderOver(classes))

        assertEquals(listOf("p.ThreadSafe"), annotations["p.Safe"])
        assertEquals(listOf("p.ThreadSafe", "p.Gone"), annotations["p.Broken"], "the class file names it, it is not loaded")
    }

    @Test
    fun `the analysis puts the annotations of a referenced class in the result`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "p/Parser.java" to "package p;\n@ThreadSafe\npublic class Parser { public void parse() {} }\n",
        )

        val ast = analyzeKotlinSources(
            mapOf("Use.kt" to "import p.Parser\n\nfun use(parser: Parser) {\n    parser.parse()\n}\n"),
            extraClasspath = listOf(classes),
        )

        assertEquals(listOf("p.ThreadSafe"), ast.typeAnnotations["p.Parser"])
        assertFalse("kotlin.Metadata" in ast.typeAnnotations.values.flatten())
    }

    // ── classes in the analysed sources: also CLASS retention ────────────────

    @Test
    fun `a class in the sources gets its annotations, also with class retention`(@TempDir tempDir: File) {
        val classes = compile(tempDir, classRetentionAnnotation)

        val ast = analyzeKotlinSources(
            mapOf(
                "Own.kt" to """
                    package com.example

                    @Retention(AnnotationRetention.BINARY)
                    annotation class Binary

                    @p.ClassOnly
                    @Binary
                    class Parser

                    class Plain
                """.trimIndent(),
            ),
            extraClasspath = listOf(classes),
        )

        assertEquals(listOf("p.ClassOnly", "com.example.Binary"), ast.typeAnnotations["com.example.Parser"])
        assertFalse("com.example.Plain" in ast.typeAnnotations)
        assertFalse("kotlin.Metadata" in ast.typeAnnotations.values.flatten())
    }

    @Test
    fun `a source annotation is listed once when the class is also compiled on the classpath`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "com/example/Parser.java" to "package com.example;\n@p.ThreadSafe\npublic class Parser {}\n",
        )

        val ast = analyzeKotlinSources(
            mapOf("Use.kt" to "package com.example\n\n@p.ThreadSafe\nclass Parser\n"),
            extraClasspath = listOf(classes),
        )

        assertEquals(listOf("p.ThreadSafe"), ast.typeAnnotations["com.example.Parser"])
    }

    @Test
    fun `the source decides for a class it declares, an older compiled copy does not add annotations`(@TempDir tempDir: File) {
        val classes = compile(
            tempDir, runtimeAnnotation,
            "com/example/Parser.java" to "package com.example;\n@p.ThreadSafe\npublic class Parser {}\n",
            "com/example/Reader.java" to "package com.example;\n@p.ThreadSafe\npublic class Reader {}\n",
        )

        val ast = analyzeKotlinSources(
            mapOf(
                "Own.kt" to """
                    package com.example

                    @Retention(AnnotationRetention.BINARY)
                    annotation class Marker

                    class Parser

                    @Marker
                    class Reader
                """.trimIndent(),
            ),
            extraClasspath = listOf(classes),
        )

        assertFalse("com.example.Parser" in ast.typeAnnotations, "the annotation was removed from the source")
        assertEquals(listOf("com.example.Marker"), ast.typeAnnotations["com.example.Reader"], "the source annotations replace the compiled ones")
    }

    @Test
    fun `an annotation whose class is missing from the classpath is not listed`() {
        val ast = analyzeKotlinSources(
            mapOf("Own.kt" to "package com.example\n\n@net.jcip.annotations.ThreadSafe\nclass Parser\n"),
        )

        assertEquals(emptyMap<String, List<String>>(), ast.typeAnnotations, "the compiler drops an annotation it cannot resolve")
    }
}
