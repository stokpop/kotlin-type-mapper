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
import nl.stokpop.typemapper.analyzer.classpathEntries
import nl.stokpop.typemapper.analyzer.resolveProjectClasspath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import org.junit.jupiter.api.io.TempDir
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.PrintStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The classpath that is resolved for a Gradle project must hold the types the compiler sees: the compile classpath
 * (compileOnly dependencies too) and the runtime classpath, not the test dependencies. Runs a real Gradle build in a
 * temporary project, with the wrapper of this repository, and local jars as dependencies so that nothing is downloaded.
 */
@DisabledOnOs(OS.WINDOWS, disabledReason = "the resolver starts ./gradlew, which Windows cannot run without the .bat")
class ClasspathResolverTest {

    @TempDir
    lateinit var project: File

    private fun repositoryRoot(): File =
        generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }.first { File(it, "gradlew").exists() }

    private fun emptyJar(file: File) {
        ZipOutputStream(file.outputStream()).use { it.putNextEntry(ZipEntry("empty.txt")); it.closeEntry() }
    }

    private fun createProject() {
        val libs = File(project, "libs").apply { mkdirs() }
        listOf("compile-only", "implementation-dep", "runtime-only", "test-only").forEach { emptyJar(File(libs, "$it-1.0.jar")) }
        listOf("file-compile-only", "file-implementation").forEach { emptyJar(File(libs, "$it.jar")) }
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        File(project, "build.gradle.kts").writeText(
            """
            plugins { java }
            repositories { flatDir { dirs("libs") } }
            dependencies {
                compileOnly("local:compile-only:1.0")
                implementation("local:implementation-dep:1.0")
                runtimeOnly("local:runtime-only:1.0")
                testImplementation("local:test-only:1.0")
                compileOnly(files("libs/file-compile-only.jar"))
                implementation(files("libs/file-implementation.jar"))
            }
            """.trimIndent()
        )
        copyWrapper()
    }

    private fun copyWrapper() {
        val root = repositoryRoot()
        File(root, "gradlew").copyTo(File(project, "gradlew")).setExecutable(true)
        File(project, "gradle/wrapper").mkdirs()
        listOf("gradle-wrapper.jar", "gradle-wrapper.properties").forEach {
            File(root, "gradle/wrapper/$it").copyTo(File(project, "gradle/wrapper/$it"))
        }
    }

    @Test
    fun `the resolved classpath holds the compile and the runtime dependencies but not the test ones`() {
        createProject()

        val names = resolveProjectClasspath(project).map { it.name }

        assertTrue("compile-only-1.0.jar" in names, "compileOnly dependency missing from $names")
        assertTrue("implementation-dep-1.0.jar" in names, "implementation dependency missing from $names")
        assertTrue("runtime-only-1.0.jar" in names, "runtimeOnly dependency missing from $names")
        assertTrue("file-compile-only.jar" in names, "compileOnly file dependency missing from $names")
        assertTrue("file-implementation.jar" in names, "implementation file dependency missing from $names")
        assertEquals(emptyList<String>(), names.filter { it.startsWith("test-only") }, "test dependency must not be on the classpath")
        assertEquals(names.distinct(), names, "a jar must be listed once")
    }

    @Test
    fun `the test dependencies and the compiled test classes are added on request`() {
        createProject()
        File(project, "build/classes/java/test").mkdirs()

        val without = resolveProjectClasspath(project).map { it.name }
        val classpath = resolveProjectClasspath(project, strict = true, includeTests = true)

        val names = classpath.map { it.name }
        assertTrue("test-only-1.0.jar" in names, "testImplementation dependency missing from $names")
        assertTrue("implementation-dep-1.0.jar" in names, "implementation dependency missing from $names")
        assertTrue(classpath.any { it.endsWith("build/classes/java/test") }, "compiled test classes missing from $classpath")
        assertTrue("test" !in without, "compiled test classes must not be on the classpath by default: $without")
    }

    @Test
    fun `the compiled classes of a module that another module depends on are listed once`() {
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"multi\"\ninclude(\"a\", \"b\")\n")
        File(project, "build.gradle.kts").writeText("")
        listOf("a", "b").forEach { File(project, it).mkdirs() }
        File(project, "a/build.gradle.kts").writeText("plugins { `java-library` }\ndependencies { implementation(project(\":b\")) }\n")
        File(project, "b/build.gradle.kts").writeText("plugins { `java-library` }\n")
        File(project, "b/build/classes/java/main").mkdirs()
        copyWrapper()

        val classpath = resolveProjectClasspath(project).map { it.relativeTo(project).path }

        assertTrue("b/build/classes/java/main" in classpath, "the compiled classes of b are missing from $classpath")
        assertEquals(classpath.distinct(), classpath, "an entry must be listed once")
    }

    @Test
    fun `an empty classpath has no entries, and an empty piece is skipped`() {
        val separator = File.pathSeparator

        assertEquals(emptyList<File>(), classpathEntries(""), "an empty classpath, such as the one of a parent POM")
        assertEquals(emptyList<File>(), classpathEntries("  \n"), "a blank classpath")
        assertEquals(listOf(File("a.jar"), File("b.jar")), classpathEntries("a.jar$separator$separator" + "b.jar\n"), "an empty piece in the middle")
    }

    @Test
    fun `a failing build tool is reported with its exit code and output`() {
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        File(project, "build.gradle.kts").writeText("throw GradleException(\"broken on purpose\")\n")
        copyWrapper()
        val original = System.err
        val errors = ByteArrayOutputStream()
        val classpath = try {
            System.setErr(PrintStream(errors))
            resolveProjectClasspath(project)
        } finally {
            System.setErr(original)
        }

        assertEquals(emptyList<File>(), classpath)
        val warning = errors.toString()
        assertTrue(warning.startsWith("WARNING: classpath resolution failed"), warning)
        assertTrue(warning.contains("./gradlew") && warning.contains("exited with 1"), warning)
        assertTrue(warning.contains("broken on purpose"), warning)
    }

    @Test
    fun `a strict resolution fails on the jar of a module that is not built`() {
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\ninclude(\"lib\", \"app\")\n")
        File(project, "lib").mkdirs()
        File(project, "lib/build.gradle.kts").writeText("plugins { `java-library` }\n")
        File(project, "app").mkdirs()
        File(project, "app/build.gradle.kts").writeText("plugins { java }\ndependencies { implementation(project(\":lib\")) }\n")
        copyWrapper()

        val failure = assertThrows(ClasspathException::class.java) { resolveProjectClasspath(project, strict = true) }

        val jar = File(project.canonicalFile, "lib/build/libs/lib.jar")
        assertEquals(listOf("missing jar, build the project first: $jar"), failure.problems)
    }

    @Test
    @DisabledOnOs(OS.WINDOWS, disabledReason = "Windows has no executable permission")
    fun `a strict resolution fails when the build tool cannot be started`() {
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        File(project, "gradlew").writeText("#!/bin/sh\n")

        val failure = assertThrows(ClasspathException::class.java) { resolveProjectClasspath(project, strict = true) }

        val problem = failure.problems.single()
        assertTrue(problem.startsWith("classpath resolution failed"), problem)
        assertTrue(problem.contains("could not be started"), problem)
    }
}
