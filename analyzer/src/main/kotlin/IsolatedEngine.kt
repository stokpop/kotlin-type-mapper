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
import java.lang.reflect.InvocationTargetException
import java.net.URLClassLoader

/**
 * Runs the analysis engine in a private classloader whose only parent is the JDK.
 *
 * A host that provides its own copy of the engine's libraries, such as an IDE with its own
 * `com.intellij.*`, would otherwise be delegated to first and break the engine. Here the engine
 * (and its copies of the model, the Kotlin standard library and the IntelliJ classes) is loaded
 * from [engineClasspath] only. Results cross the boundary as JSON and are parsed with the
 * caller's own model classes.
 *
 * The engine classloader is created on first use and reused; call [close] to release it. [close] also
 * deletes the private copy of the engine jar that this engine extracted, so an engine is not reusable after it.
 */
class IsolatedEngine(private val engineClasspath: List<File> = defaultEngineClasspath()) : AutoCloseable {

    private var engineLoader: URLClassLoader? = null

    /**
     * The standard library jar extracted next to a single engine jar. It is what the analysed code sees, so that
     * the bundled compiler classes of the shaded engine jar are not part of the analysed project's classpath.
     */
    private val stdlibRoot: String =
        engineClasspath.singleOrNull()?.let { EmbeddedEngine.stdlibNextTo(it) }?.path ?: ""

    fun analyzeSources(sources: Map<String, String>, classpath: List<File> = emptyList()): TypedAst =
        TypedAstJson.fromString(analyzeSourcesToJson(sources, classpath))

    fun analyzeFileList(files: List<File>, classpath: List<File> = emptyList()): TypedAst =
        TypedAstJson.fromString(analyzeFileListToJson(files, classpath))

    fun analyzeProject(sourceRoot: File, classpath: List<File> = emptyList()): TypedAst =
        TypedAstJson.fromString(
            invokeEntry("analyzeProjectDirectory", listOf(String::class.java, List::class.java), sourceRoot.path, classpath.map { it.path })
        )

    fun analyzeProjectFiles(files: List<File>, sourceRoot: File, classpath: List<File> = emptyList()): TypedAst =
        TypedAstJson.fromString(
            invokeEntry(
                "analyzeProjectFiles",
                listOf(List::class.java, String::class.java, List::class.java),
                files.map { it.path }, sourceRoot.path, classpath.map { it.path },
            )
        )

    fun analyzeSourcesToJson(sources: Map<String, String>, classpath: List<File> = emptyList()): String =
        invokeEntry("analyzeSources", listOf(Map::class.java, List::class.java), LinkedHashMap(sources), classpath.map { it.path })

    fun analyzeFileListToJson(files: List<File>, classpath: List<File> = emptyList()): String =
        invokeEntry("analyzeFileList", listOf(List::class.java, List::class.java), files.map { it.path }, classpath.map { it.path })

    /** The private classloader the engine runs in, created on first use. */
    @Synchronized
    internal fun engineClassLoader(): ClassLoader {
        val existing = engineLoader
        if (existing != null) {
            return existing
        }
        require(engineClasspath.isNotEmpty()) { "No engine found: embed it or set -D$ENGINE_CLASSPATH_PROPERTY" }
        val created = URLClassLoader(
            engineClasspath.map { it.toURI().toURL() }.toTypedArray(),
            ClassLoader.getPlatformClassLoader(),
        )
        engineLoader = created
        return created
    }

    /** Closes the classloader and deletes the private copies of the engine jar that this engine owns. */
    @Synchronized
    override fun close() {
        try {
            engineLoader?.close()
        } finally {
            engineLoader = null
            EmbeddedEngine.release(engineClasspath)
        }
    }

    private fun invokeEntry(method: String, parameterTypes: List<Class<*>>, vararg arguments: Any): String {
        val loader = engineClassLoader()
        val previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        try {
            return invokeEngineEntry(loader, method, parameterTypes, arguments.toList(), stdlibRoot)
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    companion object {
        /** Path-separated engine jars and directories, overriding the embedded engine. */
        const val ENGINE_CLASSPATH_PROPERTY = "typemapper.engine.classpath"
    }
}

internal const val ENGINE_ENTRY_CLASS = "nl.stokpop.typemapper.engine.EngineEntry"

/**
 * Calls a static method of the engine entry that is loaded by [loader]; [stdlib] is the Kotlin standard library jar that
 * the analysed code sees, or an empty string for the one the engine runs from. JDK exceptions of the
 * analysis (for example an invalid argument) are rethrown as they are; any other failure is wrapped.
 */
internal fun invokeEngineEntry(
    loader: ClassLoader,
    method: String,
    parameterTypes: List<Class<*>>,
    arguments: List<Any>,
    stdlib: String,
): String {
    val entry = loader.loadClass(ENGINE_ENTRY_CLASS)
    val target = entry.getMethod(method, String::class.java, *parameterTypes.toTypedArray())
    try {
        return target.invoke(null, stdlib, *arguments.toTypedArray()) as String
    } catch (e: InvocationTargetException) {
        val cause = e.targetException
        if (cause.javaClass.classLoader == null) {
            throw cause
        }
        throw IllegalStateException("Analysis failed: $cause", cause)
    }
}

/**
 * Where the engine's classes come from: an explicit property, else the embedded engine, else the
 * URLs of the loader that loaded this library, else the JVM classpath when running on the
 * application classloader, else the jars next to this library's own jar.
 */
internal fun defaultEngineClasspath(): List<File> {
    System.getProperty(IsolatedEngine.ENGINE_CLASSPATH_PROPERTY)?.let { property ->
        return property.split(File.pathSeparator).filter { it.isNotEmpty() }.map { File(it) }
    }
    EmbeddedEngine.extract()?.let { return listOf(it) }
    val ownLoader = IsolatedEngine::class.java.classLoader
    if (ownLoader is URLClassLoader && ownLoader.urLs.isNotEmpty()) {
        return ownLoader.urLs.map { File(it.toURI()) }
    }
    if (ownLoader === ClassLoader.getSystemClassLoader()) {
        return System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }.map { File(it) }
    }
    val ownLocation = IsolatedEngine::class.java.protectionDomain?.codeSource?.location?.let { File(it.toURI()) }
    val siblings = ownLocation?.parentFile?.listFiles { file -> file.extension == "jar" }?.sortedBy { it.name }
    return siblings ?: emptyList()
}
