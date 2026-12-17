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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.InputStream
import java.net.JarURLConnection
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.util.concurrent.atomic.AtomicInteger
import java.util.jar.JarFile

/**
 * IntelliJ's plugin classloader hands out `jar:` URLs with a connection class of its own
 * (`ZipResourceFile$MyJarUrlConnection`). It is a JarURLConnection that must not be asked for its JarFile: every time
 * it prints "Do not use URL connection as JarURLConnection" to the IDE log and opens the jar again. The JDK asks for the
 * JarFile of every class and resource when the URLs of the engine are derived from such a URL. The engine must build
 * its URLs with the JDK's own handler.
 */
class PackagedJarHostUrlTest {

    private val getJarFileCalls = AtomicInteger()

    private inner class IdeLikeHandler : URLStreamHandler() {
        @Suppress("DEPRECATION")
        override fun openConnection(url: URL): URLConnection = object : JarURLConnection(url) {
            // As IntelliJ's connection does: report the access, then open the jar again.
            override fun getJarFile(): JarFile {
                getJarFileCalls.incrementAndGet()
                return JarFile(File(java.net.URI(url.toExternalForm().removePrefix("jar:").substringBefore("!/"))))
            }

            override fun connect() {}

            override fun getInputStream(): InputStream = URL(url.toExternalForm()).openStream()
        }
    }

    private inner class IdeLikeLoader(urls: Array<URL>) : PluginLikeLoader(urls) {
        @Suppress("DEPRECATION")
        override fun getResource(name: String): URL? = super.getResource(name)?.let { URL(null, it.toExternalForm(), IdeLikeHandler()) }
    }

    @Test
    fun `the engine does not ask the jar connections of the host for their JarFile`(@TempDir directory: File) {
        val live = File(directory, "live.jar").also { analyzerJar().copyTo(it) }

        IdeLikeLoader(hostUrls(live)).use { host ->
            val engine = HostedEngine(host)
            assertTrue("Release" in engine.analyze(), "the analysis must work")
            engine.close()
        }

        assertEquals(0, getJarFileCalls.get(), "the engine read through the host's own URL connections, which an IDE logs for every access")
    }
}
