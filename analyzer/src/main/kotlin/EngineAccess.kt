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
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantReadWriteLock

/**
 * Runs an analysis either in this classloader or in an [IsolatedEngine].
 *
 * In-process is used when the engine classes are already visible to this library (the command-line
 * tool, engine tests) and isolation was not requested. Otherwise the embedded engine runs in a
 * private classloader, so a host application never sees the engine's libraries.
 *
 * Lifecycle of the isolated engine: one per process, created by the first analysis and shared by all
 * callers. Analyses run concurrently under a read lock; [shutdown] takes the write lock, so it waits
 * for running analyses, then closes the engine classloader and deletes this process's private engine
 * copies. A later analysis creates a new engine. A shutdown hook does the same when the JVM exits,
 * and is removed again by [shutdown] so that it does not keep a host's classloader alive.
 */
internal object EngineAccess {

    private val lock = ReentrantReadWriteLock()
    private var isolatedEngine: IsolatedEngine? = null
    private var exitHook: Thread? = null

    /** Runs [action] with the isolated engine, creating it if needed. Many actions run at the same time. */
    private fun <T> withEngine(action: (IsolatedEngine) -> T): T {
        while (true) {
            lock.readLock().lock()
            try {
                val engine = isolatedEngine
                if (engine != null) {
                    return action(engine)
                }
            } finally {
                lock.readLock().unlock()
            }
            lock.writeLock().lock()
            try {
                if (isolatedEngine == null) {
                    isolatedEngine = IsolatedEngine().also { registerExitHook() }
                }
            } finally {
                lock.writeLock().unlock()
            }
        }
    }

    /**
     * Closes the isolated engine and deletes this process's private engine copies. Safe to call at any time
     * and more than once; the next analysis creates a new engine. Must not be called from inside an analysis.
     */
    fun shutdown() {
        lock.writeLock().lock()
        try {
            closeEngine()
            removeExitHook()
        } finally {
            lock.writeLock().unlock()
        }
    }

    private fun closeEngine() {
        try {
            isolatedEngine?.close()
        } finally {
            isolatedEngine = null
            EmbeddedEngine.release()
        }
    }

    private fun registerExitHook() {
        val hook = Thread({
            if (lock.writeLock().tryLock(HOOK_WAIT_SECONDS, TimeUnit.SECONDS)) {
                try {
                    closeEngine()
                } finally {
                    lock.writeLock().unlock()
                }
            }
        }, "ktm-engine-exit")
        Runtime.getRuntime().addShutdownHook(hook)
        exitHook = hook
    }

    private fun removeExitHook() {
        val hook = exitHook ?: return
        exitHook = null
        try {
            Runtime.getRuntime().removeShutdownHook(hook)
        } catch (e: IllegalStateException) {
            // The JVM is already shutting down; the hook is running or about to.
        }
    }

    private const val HOOK_WAIT_SECONDS = 5L

    private val ownLoader: ClassLoader = EngineAccess::class.java.classLoader

    fun analyzeSources(sources: Map<String, String>, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeSources", listOf(Map::class.java, List::class.java), LinkedHashMap(sources), paths(classpath)))
        } else {
            withEngine { it.analyzeSources(sources, classpath) }
        }

    fun analyzeFileList(files: List<File>, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeFileList", listOf(List::class.java, List::class.java), paths(files), paths(classpath)))
        } else {
            withEngine { it.analyzeFileList(files, classpath) }
        }

    fun analyzeProject(sourceRoot: File, classpath: List<File>): TypedAst =
        if (inProcess()) {
            parse(call("analyzeProjectDirectory", listOf(String::class.java, List::class.java), sourceRoot.path, paths(classpath)))
        } else {
            withEngine { it.analyzeProject(sourceRoot, classpath) }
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
            withEngine { it.analyzeProjectFiles(files, sourceRoot, classpath) }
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
