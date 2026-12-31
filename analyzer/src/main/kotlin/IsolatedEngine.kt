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

import net.jcip.annotations.GuardedBy
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.TypedAstJson
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.net.URL
import java.net.URLClassLoader
import java.nio.file.Path

/**
 * Runs the analysis engine in a private classloader whose only parent is the JDK.
 *
 * A host that provides its own copy of the engine's libraries, such as an IDE with its own
 * `com.intellij.*`, would otherwise be delegated to first and break the engine. Here the engine
 * (and its copies of the model, the Kotlin standard library and the IntelliJ classes) is loaded
 * from its own entries only. Results cross the boundary as JSON and are parsed with the
 * caller's own model classes.
 *
 * The engine is loaded from the entries embedded in this library, or from the jars of
 * [ENGINE_CLASSPATH_PROPERTY], or from an explicit list of jars. The embedded engine needs one small file on
 * disk, the standard library (see [EmbeddedEngine]); it is written on first use and deleted by [close]. The engine classloader
 * is created on first use and reused; an engine can be used again after [close].
 */
class IsolatedEngine private constructor(private val source: Source) : AutoCloseable {

    private sealed interface Source {
        class Jars(val classpath: List<File>) : Source
        class Embedded(val url: URL) : Source
    }

    /** The default engine: the one named by [ENGINE_CLASSPATH_PROPERTY], else the embedded one. */
    constructor() : this(defaultSource())

    /** An engine loaded from the given jars and directories, which must contain the whole engine. */
    constructor(engineClasspath: List<File>) : this(Source.Jars(engineClasspath))

    @GuardedBy("this")
    private var engineLoader: URLClassLoader? = null

    @GuardedBy("this")
    private var support: EmbeddedEngine.Support? = null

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
        val urls = when (source) {
            is Source.Jars -> {
                require(source.classpath.isNotEmpty()) { "No engine found: embed it or set -D$ENGINE_CLASSPATH_PROPERTY" }
                source.classpath.map { it.toURI().toURL() }
            }
            is Source.Embedded -> {
                support = EmbeddedEngine.createSupport()
                retainEmbedded(source.url)
                listOf(source.url)
            }
        }
        val created = URLClassLoader(urls.toTypedArray(), jdkClassLoader())
        engineLoader = created
        return created
    }

    /**
     * The loader that sees the JDK classes and nothing of the application: the platform loader on Java 9 and later.
     * Java 8 has none, there the extension loader holds the JDK classes. It is looked up by name, because with
     * java.system.class.loader set it is not the direct parent of the system loader.
     */
    private fun jdkClassLoader(): ClassLoader? =
        ClassLoader::class.java.methods.firstOrNull { it.name == "getPlatformClassLoader" }?.invoke(null) as ClassLoader?
            ?: generateSequence(ClassLoader.getSystemClassLoader()) { it.parent }
                .firstOrNull { it.javaClass.name == "sun.misc.Launcher\$ExtClassLoader" }

    /** The URLs the engine classes are loaded from; the engine is created if it does not exist yet. */
    internal fun engineUrls(): List<URL> = (engineClassLoader() as URLClassLoader).urLs.toList()

    /** The directory with the files this engine wrote to disk, or null if it wrote none. */
    @Synchronized
    internal fun supportDirectory(): Path? = support?.directory

    /** Releases the classloader and deletes the files this engine wrote to disk. The engine can be used again afterwards. */
    @Synchronized
    override fun close() {
        try {
            val loader = engineLoader
            if (loader != null && isLastUser()) {
                loader.close()
            }
        } finally {
            engineLoader = null
            support?.close()
            support = null
        }
    }

    /**
     * The loaders of all embedded engines on one jar read through the JDK's shared, cached JarFile, and closing a loader
     * closes that JarFile for all of them and cuts the streams they hold. So an embedded engine's loader is closed only
     * when no other engine uses the jar any more, which also releases the jar: a jar that stays cached is read stale
     * when it is replaced at the same path, and Windows cannot delete it. The loaders of other engines are dropped.
     * A loader over explicit jars has a JarFile of its own and is always closed.
     */
    private fun isLastUser(): Boolean = when (source) {
        is Source.Jars -> true
        is Source.Embedded -> releaseEmbedded(source.url)
    }

    private fun invokeEntry(method: String, parameterTypes: List<Class<*>>, vararg arguments: Any): String {
        val loader = engineClassLoader()
        val previous = Thread.currentThread().contextClassLoader
        Thread.currentThread().contextClassLoader = loader
        try {
            val files = synchronized(this) { support }
            return invokeEngineEntry(loader, method, parameterTypes, arguments.toList(), files?.stdlib?.toString() ?: "")
        } finally {
            Thread.currentThread().contextClassLoader = previous
        }
    }

    companion object {
        private val embeddedUsersLock = Any()

        @GuardedBy("embeddedUsersLock")
        private val embeddedUsers = HashMap<String, Int>()

        private fun retainEmbedded(url: URL) {
            synchronized(embeddedUsersLock) { embeddedUsers.merge(url.toExternalForm(), 1, Int::plus) }
        }

        /** Returns whether no other engine uses the embedded jar at [url] any more. */
        private fun releaseEmbedded(url: URL): Boolean =
            synchronized(embeddedUsersLock) {
                val key = url.toExternalForm()
                val remaining = (embeddedUsers[key] ?: 1) - 1
                if (remaining <= 0) {
                    embeddedUsers.remove(key)
                    true
                } else {
                    embeddedUsers[key] = remaining
                    false
                }
            }

        /** Path-separated engine jars and directories, overriding the embedded engine. */
        const val ENGINE_CLASSPATH_PROPERTY = "typemapper.engine.classpath"

        /**
         * Where the engine's classes come from: an explicit property, else the embedded engine, else the URLs of
         * the loader that loaded this library, else the JVM classpath when running on the application classloader,
         * else the jars next to this library's own jar.
         */
        private fun defaultSource(): Source {
            System.getProperty(ENGINE_CLASSPATH_PROPERTY)?.let { property ->
                return Source.Jars(property.split(File.pathSeparator).filter { it.isNotEmpty() }.map { File(it) })
            }
            EmbeddedEngine.engineUrl()?.let { return Source.Embedded(it) }
            val ownLoader = IsolatedEngine::class.java.classLoader
            if (ownLoader is URLClassLoader && ownLoader.urLs.isNotEmpty()) {
                return Source.Jars(ownLoader.urLs.map { File(it.toURI()) })
            }
            if (ownLoader === ClassLoader.getSystemClassLoader()) {
                return Source.Jars(System.getProperty("java.class.path").split(File.pathSeparator).filter { it.isNotEmpty() }.map { File(it) })
            }
            val ownLocation = IsolatedEngine::class.java.protectionDomain?.codeSource?.location?.let { File(it.toURI()) }
            val siblings = ownLocation?.parentFile?.listFiles { file -> file.extension == "jar" }?.sortedBy { it.name }
            return Source.Jars(siblings ?: emptyList())
        }
    }
}

internal const val ENGINE_ENTRY_CLASS = "nl.stokpop.typemapper.engine.EngineEntry"

/**
 * Calls a static method of the engine entry that is loaded by [loader]. [stdlib] is the Kotlin standard library jar that
 * the analysed code sees; an empty string means the jar the engine runs from. JDK exceptions of the analysis (for example an invalid argument) are rethrown as they are; any
 * other failure is wrapped.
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
