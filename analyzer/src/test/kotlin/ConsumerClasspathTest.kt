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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.util.zip.ZipFile

/**
 * The reason the engine is embedded: an application that uses the library must not get the compiler, the
 * Analysis API or any `com.intellij` class on its classpath (they would shadow the host's own).
 */
class ConsumerClasspathTest {

    @Test
    fun `no compiler or Analysis API class is visible to the consumer`() {
        val engineOnlyClasses = listOf(
            "com.intellij.openapi.fileTypes.FileType",
            "org.jetbrains.kotlin.analysis.api.KaSession",
            "org.jetbrains.kotlin.psi.KtFile",
            "org.jetbrains.kotlin.cli.jvm.compiler.KotlinCoreEnvironment",
            "kotlinx.coroutines.CoroutineDispatcher",
        )
        engineOnlyClasses.forEach { name ->
            assertThrows(ClassNotFoundException::class.java, { Class.forName(name) }, "$name must not be on the classpath")
        }
    }

    @Test
    fun `the classpath carries no engine jar`() {
        val entries = System.getProperty("java.class.path").split(File.pathSeparator).map { File(it).name }
        val offenders = entries.filter { it.contains("analysis-api") || it.contains("kotlin-compiler") || it.contains("kotlin-scripting") || it.contains("coroutines") }

        assertEquals(emptyList<String>(), offenders)
    }
}
