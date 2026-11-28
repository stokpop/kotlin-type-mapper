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
import nl.stokpop.typemapper.analyzer.EmbeddedEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

class EmbeddedEngineTest {

    private fun <T> withCache(cache: File, action: () -> T): T {
        System.setProperty(EmbeddedEngine.CACHE_PROPERTY, cache.path)
        try {
            return action()
        } finally {
            System.clearProperty(EmbeddedEngine.CACHE_PROPERTY)
        }
    }

    @Test
    fun `extraction yields a jar with the engine entry and is idempotent`(@TempDir cache: File) {
        val (first, second) = withCache(cache) { EmbeddedEngine.extract() to EmbeddedEngine.extract() }

        assertNotNull(first, "the engine must be embedded in the library")
        assertEquals(first, second, "the same content must land in the same place")
        ZipFile(first!!).use { zip ->
            assertNotNull(zip.getEntry("nl/stokpop/typemapper/engine/EngineEntry.class"))
        }
        assertEquals(1, cache.listFiles { file -> file.isDirectory }!!.size, "one content directory only")
        assertEquals(0, cache.listFiles { file -> file.name.endsWith(".tmp") }!!.size, "no temporary files left")
    }

    @Test
    fun `extraction into two caches gives the same content name`(@TempDir first: File, @TempDir second: File) {
        val a = withCache(first) { EmbeddedEngine.extract()!! }
        val b = withCache(second) { EmbeddedEngine.extract()!! }

        assertEquals(a.parentFile.name, b.parentFile.name)
        assertEquals(a.length(), b.length())
    }
}
