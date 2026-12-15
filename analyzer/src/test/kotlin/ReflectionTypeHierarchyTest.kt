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
import nl.stokpop.typemapper.analyzer.buildTypeHierarchy
import nl.stokpop.typemapper.analyzer.loadClass
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.net.URLClassLoader
import javax.tools.ToolProvider

class ReflectionTypeHierarchyTest {

    private fun compile(tempDir: File, vararg sources: Pair<String, String>): File {
        val sourceDir = File(tempDir, "src").also { it.mkdirs() }
        val classesDir = File(tempDir, "classes").also { it.mkdirs() }
        val files = sources.map { (name, text) ->
            File(sourceDir, name).also { it.parentFile.mkdirs() }.also { file -> file.writeText(text) }
        }
        val compiler = ToolProvider.getSystemJavaCompiler() ?: fail("a JDK is required to compile the test classes")
        val exit = compiler.run(null, null, null, "-d", classesDir.path, *files.map { it.path }.toTypedArray())
        assertEquals(0, exit, "compiling the test classes failed")
        return classesDir
    }

    private fun loaderOver(classesDir: File) =
        URLClassLoader(arrayOf(classesDir.toURI().toURL()), ClassLoader.getPlatformClassLoader())

    private fun healthyClass() = "p/Healthy.java" to "package p;\npublic class Healthy implements java.io.Serializable {}\n"

    @Test
    fun `a class whose superclass cannot be found is skipped and the others are still analysed`(@TempDir tempDir: File) {
        val classesDir = compile(
            tempDir,
            "p/Base.java" to "package p;\npublic class Base {}\n",
            "p/Child.java" to "package p;\npublic class Child extends Base {}\n",
            healthyClass(),
        )
        File(classesDir, "p/Base.class").delete()

        val hierarchy = buildTypeHierarchy(setOf("p.Child", "p.Healthy"), loaderOver(classesDir))

        assertFalse("p.Child" in hierarchy, "the class that cannot be linked must be skipped")
        assertEquals(listOf("kotlin.Any", "kotlin.io.Serializable"), hierarchy["p.Healthy"])
    }

    @Test
    fun `a class built for a newer Java than the running one is skipped and the others are still analysed`(@TempDir tempDir: File) {
        val classesDir = compile(tempDir, "p/Newer.java" to "package p;\npublic class Newer {}\n", healthyClass())
        val newer = File(classesDir, "p/Newer.class")
        val bytes = newer.readBytes()
        bytes[6] = 0
        bytes[7] = 99 // class file major version 99, far above any running JVM
        newer.writeBytes(bytes)

        val hierarchy = buildTypeHierarchy(setOf("p.Newer", "p.Healthy"), loaderOver(classesDir))

        assertFalse("p.Newer" in hierarchy, "the class that cannot be linked must be skipped")
        assertEquals(listOf("kotlin.Any", "kotlin.io.Serializable"), hierarchy["p.Healthy"])
    }

    @Test
    fun `loadClass returns null when the class cannot be linked`(@TempDir tempDir: File) {
        val classesDir = compile(
            tempDir,
            "p/Base.java" to "package p;\npublic class Base {}\n",
            "p/Child.java" to "package p;\npublic class Child extends Base {}\n",
        )
        File(classesDir, "p/Base.class").delete()

        assertNull(loadClass("p.Child", loaderOver(classesDir)))
    }
}
