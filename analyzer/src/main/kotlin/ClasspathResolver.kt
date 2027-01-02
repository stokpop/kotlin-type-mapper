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
import java.nio.file.Files

/** The classpath is incomplete, so types from dependencies would be unresolved. [problems] lists every reason. */
class ClasspathException(val problems: List<String>) :
    RuntimeException("Incomplete classpath:\n" + problems.joinToString("\n") { "- $it" })

/** Throws a [ClasspathException] that lists every entry that is not an existing jar file or directory. */
fun requireUsableClasspath(entries: List<File>) {
    val problems = entries
        .filterNot { it.isDirectory || (it.isFile && it.extension == "jar") }
        .map { "not a jar file or directory: $it" }
    if (problems.isNotEmpty()) {
        throw ClasspathException(problems)
    }
}

/** Resolves the compile and runtime classpath for a Gradle or Maven project rooted at [projectRoot].
 *  Returns both dependency jars and the project's own compiled class directories. */
fun resolveProjectClasspath(projectRoot: File): List<File> = resolveProjectClasspath(projectRoot, strict = false)

/**
 * Like [resolveProjectClasspath]. When [strict], a failing build tool or a missing jar throws a
 * [ClasspathException]; otherwise each is printed as a warning and the rest of the classpath is returned.
 */
fun resolveProjectClasspath(projectRoot: File, strict: Boolean): List<File> =
    resolveProjectClasspath(projectRoot, strict, includeTests = false)

/** Like [resolveProjectClasspath]. With [includeTests], the test dependencies and compiled test classes are added. */
fun resolveProjectClasspath(projectRoot: File, strict: Boolean, includeTests: Boolean): List<File> {
    val problems = mutableListOf<String>()
    val classpath = resolveProjectClasspath(projectRoot, includeTests, problems)
    if (strict && problems.isNotEmpty()) {
        throw ClasspathException(problems.distinct())
    }
    problems.distinct().forEach { System.err.println("WARNING: $it") }
    return classpath
}

private fun resolveProjectClasspath(
    projectRoot: File,
    includeTests: Boolean,
    problems: MutableList<String>,
): List<File> = when {
    File(projectRoot, "settings.gradle.kts").exists() || File(projectRoot, "settings.gradle").exists()
        || File(projectRoot, "build.gradle.kts").exists() || File(projectRoot, "build.gradle").exists() ->
        (resolveGradleClasspath(projectRoot, includeTests, problems) + resolveGradleClassDirs(projectRoot, includeTests)).distinct()
    File(projectRoot, "pom.xml").exists() ->
        (resolveMavenClasspath(projectRoot, includeTests, problems) + resolveMavenClassDirs(projectRoot, includeTests)).distinct()
    else -> emptyList()
}

private fun resolveGradleClasspath(projectRoot: File, includeTests: Boolean, problems: MutableList<String>): List<File> {
    val testConfigurations = if (includeTests) listOf("testCompileClasspath", "testRuntimeClasspath") else emptyList()
    // The test ones first: they can hold a newer version of a main dependency, and the first jar with a class wins
    val configurationNames = (testConfigurations + listOf("compileClasspath", "runtimeClasspath"))
        .joinToString { "\"$it\"" }
    val initScript = File.createTempFile("typemapper-init", ".gradle.kts").apply {
        deleteOnExit()
        writeText("""
            allprojects {
                afterEvaluate {
                    tasks.register("typeMapperPrintClasspath") {
                        doLast {
                            // The compile classpath holds compileOnly dependencies, the runtime classpath runtimeOnly ones. The files of the
                            // configuration also hold file dependencies, which resolvedArtifacts leaves out.
                            val files = listOf($configurationNames)
                                .mapNotNull { configurations.findByName(it) }
                                .flatMap { cp -> cp.files.map { it.absolutePath } }
                                .distinct()
                            if (files.isNotEmpty()) {
                                println("TYPEMAPPER_CP:" + files.joinToString(File.pathSeparator))
                            }
                        }
                    }
                }
            }
        """.trimIndent())
    }
    val gradlew = if (File(projectRoot, "gradlew").exists()) "./gradlew" else "gradle"
    val output = runCommand(projectRoot, problems, gradlew, "-q", "typeMapperPrintClasspath",
        "--init-script", initScript.absolutePath)
    // Collect ALL TYPEMAPPER_CP: lines — allprojects emits one per subproject.
    return existingEntries(parseAllClasspathOutput(output, "TYPEMAPPER_CP:"), problems)
}

private fun resolveMavenClasspath(projectRoot: File, includeTests: Boolean, problems: MutableList<String>): List<File> {
    // Scope test holds the dependencies of all scopes
    if (includeTests) {
        return resolveMavenScope(projectRoot, "test", problems)
    }
    // Scope runtime holds the compile and runtime dependencies, scope compile the compile, provided and system ones.
    // Both are needed: provided dependencies are only on the compile classpath, runtime ones only on the runtime one.
    return (resolveMavenScope(projectRoot, "runtime", problems) + resolveMavenScope(projectRoot, "compile", problems))
        .distinct()
}

private fun resolveMavenScope(projectRoot: File, includeScope: String, problems: MutableList<String>): List<File> {
    // Write a separate .classpath file per module using Maven's ${project.artifactId} property,
    // then collect and merge them. This handles multi-module builds correctly.
    val outputDir = Files.createTempDirectory("typemapper-cp-").toFile().apply { deleteOnExit() }
    runCommand(projectRoot, problems, "mvn", "-q", "dependency:build-classpath",
        "-Dmdep.outputFile=${outputDir.absolutePath}/\${project.artifactId}.classpath",
        "-DincludeScope=$includeScope")
    val entries = outputDir.listFiles()?.flatMap { f -> classpathEntries(f.readText()) }?.distinct() ?: emptyList()
    return existingEntries(entries, problems)
}

/** The entries of a path-separated classpath. An empty piece is skipped: it would be the working directory, and a module without dependencies, such as a parent POM, has an empty classpath file. */
internal fun classpathEntries(text: String): List<File> = text.trim().split(File.pathSeparator).filter { it.isNotBlank() }.map(::File)

private const val FAILURE_OUTPUT_LINES = 20

/** A missing directory is normal, a source set without sources has none. A missing jar means lost types. */
private fun existingEntries(entries: List<File>, problems: MutableList<String>): List<File> {
    val (existing, missing) = entries.partition { it.exists() }
    missing.filter { it.extension == "jar" }.forEach { problems.add("missing jar, build the project first: $it") }
    return existing
}

private fun runCommand(workDir: File, problems: MutableList<String>, vararg command: String): String {
    val failure = "classpath resolution failed, types from dependencies can be unresolved. '${command.joinToString(" ")}'"
    val process = try {
        ProcessBuilder(*command).directory(workDir).redirectErrorStream(true).start()
    } catch (e: IOException) {
        problems.add("$failure could not be started: ${e.message}")
        return ""
    }
    val output = process.inputStream.bufferedReader().readText()
    val exitCode = process.waitFor()
    if (exitCode != 0) {
        val lastLines = output.trimEnd().lines().takeLast(FAILURE_OUTPUT_LINES).joinToString("\n")
        problems.add("$failure exited with $exitCode:\n$lastLines")
    }
    return output
}

private fun parseClasspathOutput(output: String, marker: String): List<File> =
    output.lines()
        .firstOrNull { it.startsWith(marker) }
        ?.removePrefix(marker)
        ?.split(File.pathSeparator)
        ?.map(::File)
        ?.filter { it.exists() }
        ?: emptyList()

/** Like [parseClasspathOutput] but collects ALL matching lines (for multi-module Gradle). */
private fun parseAllClasspathOutput(output: String, marker: String): List<File> =
    output.lines()
        .filter { it.startsWith(marker) }
        .flatMap { classpathEntries(it.removePrefix(marker)) }
        .distinct()

/**
 * Walks up the directory tree from [sourceDir] to find the **root** project.
 *
 * For Gradle, keeps walking up as long as parent directories also contain a build file
 * or settings file, landing at the root where `gradlew` and `settings.gradle[.kts]` live.
 * For Maven, keeps walking up as long as parent directories also contain a `pom.xml`,
 * so that multi-module projects are always resolved from the aggregate root.
 */
fun findProjectRoot(sourceDir: File): File? {
    var dir: File? = sourceDir
    var gradleRoot: File? = null
    var mavenRoot: File? = null
    while (dir != null) {
        when {
            File(dir, "settings.gradle.kts").exists() || File(dir, "settings.gradle").exists()
                || File(dir, "build.gradle.kts").exists() || File(dir, "build.gradle").exists() ->
                gradleRoot = dir   // Gradle: keep going up to find the outermost settings/build file
            File(dir, "pom.xml").exists() ->
                mavenRoot = dir    // Maven: keep going up to find the true aggregate root
        }
        dir = dir.parentFile
    }
    return gradleRoot ?: mavenRoot
}

/**
 * Returns existing Gradle compiled class directories across all modules under [projectRoot].
 * Matches paths of the form: <anything>/build/classes/{kotlin,java,groovy}/main, and /test with [includeTests].
 */
private fun resolveGradleClassDirs(projectRoot: File, includeTests: Boolean): List<File> {
    val sourceSets = if (includeTests) setOf("main", "test") else setOf("main")
    return projectRoot.walkTopDown()
        .onEnter { it.name != ".gradle" && it.name != "src" }
        .filter { dir ->
            dir.isDirectory
                && dir.name in sourceSets
                && dir.parentFile?.name in setOf("kotlin", "java", "groovy")
                && dir.parentFile?.parentFile?.name == "classes"
                && dir.parentFile?.parentFile?.parentFile?.name == "build"
        }
        .toList()
}

/**
 * Returns existing Maven compiled class directories for all modules under [projectRoot].
 * Walks the directory tree to find every `target/classes` directory, and `target/test-classes`
 * with [includeTests], covering single-module and multi-module projects alike.
 */
private fun resolveMavenClassDirs(projectRoot: File, includeTests: Boolean): List<File> {
    val names = if (includeTests) setOf("classes", "test-classes") else setOf("classes")
    return projectRoot.walkTopDown()
        .filter { it.isDirectory && it.name in names && it.parentFile?.name == "target" }
        .toList()
}
