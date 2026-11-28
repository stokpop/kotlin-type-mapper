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

import nl.stokpop.typemapper.model.TypedAst
import java.io.File

/**
 * Convenience overload: discovers all `.kt` files under [sourceRoot] and analyses them.
 * Use the other overload to analyse a specific subset of files.
 */
fun analyzeKotlinProject(sourceRoot: File, extraClasspath: List<File> = emptyList()): TypedAst =
    EngineAccess.analyzeProject(sourceRoot, extraClasspath)

/** Runs semantic analysis on all [files] under [sourceRoot], returning a [TypedAst]. */
fun analyzeKotlinProject(files: List<File>, sourceRoot: File, extraClasspath: List<File> = emptyList()): TypedAst =
    EngineAccess.analyzeProjectFiles(files, sourceRoot, extraClasspath)

/**
 * Analyses an explicit list of Kotlin source [files] on disk without requiring a common source root.
 * `FileAst.relativePath` holds each file's absolute path minus the filesystem root prefix; use
 * `TypedAst.resolveAbsolutePath` to reconstruct the full path.
 */
fun analyzeKotlinFileList(files: List<File>, extraClasspath: List<File> = emptyList()): TypedAst =
    EngineAccess.analyzeFileList(files, extraClasspath)

/**
 * Analyses Kotlin source code provided entirely in memory as a map of file name to source content
 * (e.g. `mapOf("Foo.kt" to "class Foo")`).
 */
fun analyzeKotlinSources(sources: Map<String, String>, extraClasspath: List<File> = emptyList()): TypedAst =
    EngineAccess.analyzeSources(sources, extraClasspath)
