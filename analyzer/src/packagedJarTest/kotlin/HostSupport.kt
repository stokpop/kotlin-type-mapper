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
import java.io.File
import java.io.InputStream
import java.net.URL
import java.net.URLClassLoader

/** The packaged analyzer jar that this suite runs against. */
internal fun analyzerJar(): File =
    System.getProperty("java.class.path").split(File.pathSeparator).map { File(it) }.single { it.name.startsWith("analyzer-") && it.extension == "jar" }

/** The classpath of the test without the analyzer jar, plus a copy of that jar to host it from. */
internal fun hostUrls(copy: File): Array<URL> =
    (System.getProperty("java.class.path").split(File.pathSeparator).map { File(it) }.filter { it != analyzerJar() } + copy)
        .map { it.toURI().toURL() }.toTypedArray()

/**
 * The loader of a host. `URLClassLoader.getResourceAsStream` registers the JDK's shared JarFile of a `jar:` URL, and
 * closing the loader would then close it, which would hide a leak; the plugin loader of an IDE does not do that.
 */
internal open class PluginLikeLoader(urls: Array<URL>) : URLClassLoader(urls, ClassLoader.getPlatformClassLoader()) {
    override fun getResourceAsStream(name: String): InputStream? = getResource(name)?.openStream()
}

/** An engine created by the hosted copy of the analyzer. */
internal class HostedEngine(host: ClassLoader) {
    private val engineClass = host.loadClass("nl.stokpop.typemapper.analyzer.IsolatedEngine")
    private val engine = engineClass.getConstructor().newInstance()

    fun analyze(): String =
        engineClass.getMethod("analyzeSourcesToJson", Map::class.java, List::class.java)
            .invoke(engine, mapOf("Release.kt" to "package com.example\n\nclass Release"), emptyList<File>()) as String

    fun marker(): String {
        val loader = engineClass.declaredMethods.single { it.name.startsWith("engineClassLoader") }.also { it.isAccessible = true }.invoke(engine) as ClassLoader
        return loader.getResourceAsStream("engine.marker")!!.use { String(it.readBytes()) }
    }

    fun close() = (engine as AutoCloseable).close()
}
