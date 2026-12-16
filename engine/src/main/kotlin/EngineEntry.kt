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
package nl.stokpop.typemapper.engine

import nl.stokpop.typemapper.model.TypedAstJson
import java.io.File

/**
 * Entry point that [IsolatedEngine] invokes reflectively inside its private classloader.
 *
 * Only JDK types appear in the signatures, so nothing from the engine's classes has to be shared
 * with the caller: the result crosses the loader boundary as a JSON string.
 *
 * [stdlib] is the path of the Kotlin standard library jar that the analysed code sees, or an empty
 * string for the library this engine runs from. [pluginRoot] is a jar or directory with the compiler's
 * `META-INF/extensions` descriptors, or an empty string for the jar this engine runs from.
 */
object EngineEntry {

    @JvmStatic
    fun analyzeFileList(stdlib: String, pluginRoot: String, files: List<String>, classpath: List<String>): String =
        TypedAstJson.toJsonString(analyzeKotlinFileList(files.map { File(it) }, classpath.map { File(it) }, fileOrNull(stdlib), fileOrNull(pluginRoot)))

    @JvmStatic
    fun analyzeProjectDirectory(stdlib: String, pluginRoot: String, sourceRoot: String, classpath: List<String>): String =
        TypedAstJson.toJsonString(analyzeKotlinProject(File(sourceRoot), classpath.map { File(it) }, fileOrNull(stdlib), fileOrNull(pluginRoot)))

    @JvmStatic
    fun analyzeProjectFiles(stdlib: String, pluginRoot: String, files: List<String>, sourceRoot: String, classpath: List<String>): String =
        TypedAstJson.toJsonString(
            analyzeKotlinProject(files.map { File(it) }, File(sourceRoot), classpath.map { File(it) }, fileOrNull(stdlib), fileOrNull(pluginRoot))
        )

    @JvmStatic
    fun analyzeSources(stdlib: String, pluginRoot: String, sources: Map<String, String>, classpath: List<String>): String =
        TypedAstJson.toJsonString(analyzeKotlinSources(sources, classpath.map { File(it) }, fileOrNull(stdlib), fileOrNull(pluginRoot)))

    private fun fileOrNull(path: String): File? = path.takeIf { it.isNotEmpty() }?.let { File(it) }
}
