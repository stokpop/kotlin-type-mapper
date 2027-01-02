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

import nl.stokpop.typemapper.model.*

import java.io.File
import java.nio.file.Path

/**
 * Main entry point for programmatic use of the Kotlin type mapper.
 *
 * Example — in-memory:
 * ```kotlin
 * val ast = KotlinTypeMapper(File("src/main/kotlin")).analyze()
 * val calls = ast.callsMatching("kotlin.String#trim()")
 * ```
 *
 * Example — write JSON then reload later:
 * ```kotlin
 * KotlinTypeMapper(File("src/main/kotlin"), autoResolveClasspath = true)
 *     .analyzeToJson(File("ast.json"))
 *
 * val ast = TypedAstJson.load(File("ast.json"))
 * ```
 *
 * @param sourceDirs One or more directories containing Kotlin source files to analyse.
 * @param classpathJars Explicit dependency jars to pass to the compiler for type resolution.
 *   Ignored when [autoResolveClasspath] is true.
 * @param autoResolveClasspath When true, the classpath is resolved automatically by running
 *   Gradle or Maven in the project containing the source files. Overrides [classpathJars].
 */
class KotlinTypeMapper(
    val sourceDirs: List<File>,
    val classpathJars: List<File> = emptyList(),
    val autoResolveClasspath: Boolean = false,
) {
    constructor(
        sourceDir: File,
        classpathJars: List<File> = emptyList(),
        autoResolveClasspath: Boolean = false,
    ) : this(listOf(sourceDir), classpathJars, autoResolveClasspath)

    /**
     * When true, [analyze] throws a [ClasspathException] if the classpath is incomplete: an entry of
     * [classpathJars] that is not a jar file or directory, or, with [autoResolveClasspath], a failing build
     * tool or a missing jar. By default the analysis warns and continues with what it has.
     */
    var strictClasspath: Boolean = false

    /** With [autoResolveClasspath], also resolve the test dependencies and compiled test classes. */
    var includeTestClasspath: Boolean = false

    /**
     * Analyses all Kotlin files in [sourceDirs] and returns the result in memory.
     * Use [fromSources] to analyse source code that is already available as strings
     * without any disk I/O.
     */
    fun analyze(): TypedAst {
        val kotlinFiles = sourceDirs
            .flatMap { dir -> dir.walkTopDown().filter { it.extension == "kt" }.toList() }
            .sortedBy { it.name }

        val sourceRoot = commonAncestor(sourceDirs)

        val classpath = when {
            autoResolveClasspath -> {
                val projectRoot = sourceDirs.firstNotNullOfOrNull { findProjectRoot(it) }
                if (projectRoot != null) {
                    resolveProjectClasspath(projectRoot, strictClasspath, includeTestClasspath)
                } else {
                    emptyList()
                }
            }
            else -> classpathJars.also {
                if (strictClasspath) {
                    requireUsableClasspath(it)
                }
            }
        }

        return analyzeKotlinProject(kotlinFiles, sourceRoot, classpath)
    }

    /**
     * Analyses all Kotlin files in [sourceDirs], writes the result to [outputFile] as JSON,
     * and returns the [TypedAst].
     */
    fun analyzeToJson(outputFile: File): TypedAst {
        val ast = analyze()
        TypedAstJson.save(ast, outputFile)
        return ast
    }

    private fun commonAncestor(dirs: List<File>): File {
        if (dirs.size == 1) {
            return dirs.first().canonicalFile
        }
        val parts = dirs.map { it.canonicalFile.absolutePath.split(File.separator) }
        val common = parts.reduce { acc, path ->
            acc.zip(path).takeWhile { (a, b) -> a == b }.map { it.first }
        }
        return File(common.joinToString(File.separator))
    }

    companion object {
        /**
         * Analyses Kotlin source code provided entirely in memory as a map of relative file name
         * to source content (e.g. `mapOf("Foo.kt" to "class Foo")`). No files are written to or
         * read from disk. Content is LF-normalized automatically.
         *
         * This is particularly useful in test helpers and tooling where source is already in
         * memory and temporary disk files would be wasteful.
         */
        @JvmStatic
        @JvmOverloads
        fun fromSources(sources: Map<String, String>, classpathJars: List<File> = emptyList()): TypedAst =
            analyzeKotlinSources(sources, classpathJars)

        /**
         * Analyses the Kotlin source files at the given [sourceFiles] paths without requiring the
         * caller to pre-load file contents into memory. KTM reads each file itself, so source
         * strings are not duplicated between caller and analyser.
         *
         * `FileAst.relativePath` holds the absolute path minus the filesystem root prefix;
         * use `TypedAst.resolveAbsolutePath` to reconstruct the full absolute path. All files
         * must reside on the same filesystem root (same drive on Windows). Use [fromSources]
         * when source is already available as strings (e.g. in tests).
         *
         * @param sourceFiles Paths to the `.kt` source files to analyse.
         * @param classpathJars Dependency jars / class directories for type resolution.
         */
        @JvmStatic
        @JvmOverloads
        fun fromPaths(sourceFiles: List<Path>, classpathJars: List<Path> = emptyList()): TypedAst =
            analyzeKotlinFileList(
                sourceFiles.map { it.toFile() },
                classpathJars.map { it.toFile() },
            )

        /**
         * Releases the analysis engine: closes its private classloader and deletes the private copy of the
         * engine jar that engine owns. An [IsolatedEngine] you created yourself is not affected. Calling it is optional, because a JVM shutdown hook does the same on
         * exit, but a host that unloads this library, such as an IDE plugin, should call it so that the
         * compiler's classes and memory are freed. It waits for running analyses, is safe to call more than
         * once, and a later analysis simply creates a new engine. Do not call it from inside an analysis.
         */
        @JvmStatic
        fun shutdown() = EngineAccess.shutdown()

        /**
         * System property that forces the analysis to run in an [IsolatedEngine] (a private
         * classloader) even when the engine classes are visible to the caller. Without it the
         * engine runs in-process when it is on the classpath and isolated otherwise, which is the
         * normal case for the library.
         */
        const val ISOLATED_PROPERTY = "typemapper.isolated"
    }
}
