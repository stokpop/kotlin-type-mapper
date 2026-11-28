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
import nl.stokpop.typemapper.model.TypedAstJson
import java.io.File

/**
 * Runs an analysis either in this classloader or in an [IsolatedEngine].
 *
 * In-process is used when the engine classes are already visible to this library (the command-line
 * tool, engine tests) and isolation was not requested. Otherwise the embedded engine runs in a
 * private classloader, so a host application never sees the engine's libraries.
 */
internal object EngineAccess {

    private val isolatedEngine: IsolatedEngine by lazy { IsolatedEngine() }

    private val ownLoader: ClassLoader = EngineAccess::class.java.classLoader

    fun analyzeSources(sources: Map<String, String>, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeSources", listOf(Map::class.java, List::class.java), LinkedHashMap(sources), paths(classpath)))
        } else {
            isolatedEngine.analyzeSources(sources, classpath)
        }

    fun analyzeFileList(files: List<File>, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeFileList", listOf(List::class.java, List::class.java), paths(files), paths(classpath)))
        } else {
            isolatedEngine.analyzeFileList(files, classpath)
        }

    fun analyzeProject(sourceRoot: File, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeProjectDirectory", listOf(String::class.java, List::class.java), sourceRoot.path, paths(classpath)))
        } else {
            isolatedEngine.analyzeProject(sourceRoot, classpath)
        }

    fun analyzeProjectFiles(files: List<File>, sourceRoot: File, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(
                call(
                    "analyzeProjectFiles",
                    listOf(List::class.java, String::class.java, List::class.java),
                    paths(files), sourceRoot.path, paths(classpath),
                )
            )
        } else {
            isolatedEngine.analyzeProjectFiles(files, sourceRoot, classpath)
        }

    private fun inProcess(): Boolean =
        !System.getProperty(KotlinTypeMapper.ISOLATED_PROPERTY).toBoolean() && engineVisible()

    private fun engineVisible(): Boolean =
        try {
            Class.forName(ENGINE_ENTRY_CLASS, false, ownLoader)
            true
        } catch (e: ClassNotFoundException) {
            false
        }

    private fun call(method: String, parameterTypes: List<Class<*>>, vararg arguments: Any): String =
        invokeEngineEntry(ownLoader, method, parameterTypes, arguments.toList())

    private fun parse(json: String): TypedAst = TypedAstJson.fromString(json)

    private fun paths(files: List<File>): List<String> = files.map { it.path }
}
