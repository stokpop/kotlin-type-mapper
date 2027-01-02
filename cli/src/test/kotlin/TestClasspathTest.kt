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
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.DisabledOnOs
import org.junit.jupiter.api.condition.OS
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.util.concurrent.TimeUnit
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream
import javax.tools.ToolProvider

/** `ktm analyze --include-test-classpath` on the test sources of real Gradle and Maven projects. */
@DisabledOnOs(OS.WINDOWS, disabledReason = "the resolver starts ./gradlew and mvn, which Windows cannot run without the extension")
class TestClasspathTest {

    // Outside the repository: the tool takes the outermost build file above the sources as the project
    private val project: File = Files.createTempDirectory(Paths.get("/tmp"), "ktm-test-classpath").toFile()

    @AfterEach
    fun deleteProject() {
        project.deleteRecursively()
    }

    @Test
    fun `a Gradle test source that uses a test dependency and a compiled test class is resolved`() {
        compile("lib", "Helper", File(project, "build/classes/java/test"))
        jar("lib", "Testing", File(project, "libs/testing.jar"))
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        File(project, "build.gradle.kts").writeText(
            "plugins { java }\ndependencies { testImplementation(files(\"libs/testing.jar\")) }\n"
        )
        copyWrapper()

        assertResolvedOnRequest()
    }

    @Test
    fun `a Maven test source that uses a test dependency and a compiled test class is resolved`() {
        compile("lib", "Helper", File(project, "target/test-classes"))
        jar("lib", "Testing", File(project, "repo/lib/testing/1.0/testing-1.0.jar"))
        File(project, "repo/lib/testing/1.0/testing-1.0.pom").writeText(
            "<project><modelVersion>4.0.0</modelVersion><groupId>lib</groupId><artifactId>testing</artifactId><version>1.0</version></project>"
        )
        File(project, "pom.xml").writeText(
            """
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>sample</groupId>
              <artifactId>sample</artifactId>
              <version>1</version>
              <repositories><repository><id>local</id><url>${project.toURI()}repo</url></repository></repositories>
              <dependencies>
                <dependency><groupId>lib</groupId><artifactId>testing</artifactId><version>1.0</version><scope>test</scope></dependency>
              </dependencies>
            </project>
            """.trimIndent()
        )

        assertResolvedOnRequest()
    }

    @Test
    fun `the version of a dependency that the tests use wins over the older one of the main code`() {
        versionedJar("1.0", "")
        versionedJar("2.0", "public static int newer() { return 1; }")
        File(project, "settings.gradle.kts").writeText("rootProject.name = \"sample\"\n")
        File(project, "build.gradle.kts").writeText(
            "plugins { java }\nrepositories { flatDir { dirs(\"libs\") } }\n" +
                "dependencies {\n implementation(\"lib:versioned:1.0\")\n testImplementation(\"lib:versioned:2.0\")\n }\n"
        )
        copyWrapper()
        val sources = File(project, "src/test/kotlin").apply { mkdirs() }
        File(sources, "NewerTest.kt").writeText("fun newer() = lib.Versioned.newer()\n")

        val run = run(sources, "--include-test-classpath")

        assertEquals(0, run.exitCode, run.log)
        assertEquals(listOf("kotlin.Int"), returnTypes(output()))
    }

    @Test
    fun `--include-test-classpath with an explicit classpath is an error`() {
        val run = analyze("--include-test-classpath", "-cp", project.path)

        assertNotEquals(0, run.exitCode, run.log)
        assertTrue(run.log.contains("--include-test-classpath"), run.log)
    }

    private fun assertResolvedOnRequest() {
        val without = analyze()
        assertEquals(0, without.exitCode, without.log)
        assertNotEquals(listOf("lib.Testing", "lib.Helper"), returnTypes(output()))

        val run = analyze("--include-test-classpath")

        assertEquals(0, run.exitCode, run.log)
        val ast = output()
        assertEquals(listOf("lib.Testing", "lib.Helper"), returnTypes(ast))
        assertEquals(emptyList<Any>(), ast.files.flatMap { it.unresolvedReferences })
    }

    private class Run(val exitCode: Int, val log: String)

    private fun analyze(vararg arguments: String): Run {
        val sources = File(project, "src/test/kotlin").apply { mkdirs() }
        File(sources, "SampleTest.kt").writeText("fun testing() = lib.Testing()\nfun helper() = lib.Helper()\n")
        return run(sources, *arguments)
    }

    private fun run(sources: File, vararg arguments: String): Run {
        val log = File(project, "cli.log")
        val java = File(System.getProperty("java.home"), "bin/java").path
        val process = ProcessBuilder(
            java, "-jar", System.getProperty("ktm.cli.jar"), "analyze", *arguments,
            "-o", File(project, "out.json").path, sources.path,
        ).redirectErrorStream(true).redirectOutput(log).start()
        val finished = process.waitFor(5, TimeUnit.MINUTES)
        if (!finished) {
            process.destroyForcibly()
        }
        assertTrue(finished, "timed out: ${log.readText()}")
        return Run(process.exitValue(), log.readText())
    }

    private fun output(): TypedAst = TypedAstJson.load(File(project, "out.json"))

    private fun returnTypes(ast: TypedAst): List<String> =
        ast.files.single().declarations.mapNotNull { it.returnType?.fqName }

    private fun compile(packageName: String, className: String, classes: File) {
        val source = File(project, "java-sources/$packageName/$className.java").apply {
            parentFile.mkdirs()
            writeText("package $packageName; public class $className {}")
        }
        val result = ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.path, source.path)
        assertEquals(0, result, "compiling $className failed")
    }

    private fun jar(packageName: String, className: String, jar: File) {
        val classes = File(project, "classes-$className")
        compile(packageName, className, classes)
        jar.parentFile.mkdirs()
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("$packageName/$className.class"))
            out.write(File(classes, "$packageName/$className.class").readBytes())
        }
    }

    private fun versionedJar(version: String, body: String) {
        val source = File(project, "java-sources/$version/lib/Versioned.java").apply {
            parentFile.mkdirs()
            writeText("package lib; public class Versioned { $body }")
        }
        val classes = File(project, "classes-$version")
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, null, "-d", classes.path, source.path))
        val jar = File(project, "libs/versioned-$version.jar")
        jar.parentFile.mkdirs()
        JarOutputStream(jar.outputStream()).use { out ->
            out.putNextEntry(JarEntry("lib/Versioned.class"))
            out.write(File(classes, "lib/Versioned.class").readBytes())
        }
    }

    private fun copyWrapper() {
        val root = generateSequence(File(System.getProperty("user.dir")).absoluteFile) { it.parentFile }
            .first { File(it, "gradlew").exists() }
        File(root, "gradlew").copyTo(File(project, "gradlew")).setExecutable(true)
        File(project, "gradle/wrapper").mkdirs()
        listOf("gradle-wrapper.jar", "gradle-wrapper.properties").forEach {
            File(root, "gradle/wrapper/$it").copyTo(File(project, "gradle/wrapper/$it"))
        }
    }
}
