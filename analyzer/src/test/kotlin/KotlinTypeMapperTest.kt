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
import nl.stokpop.typemapper.analyzer.KotlinTypeMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class KotlinTypeMapperTest {

    @Test
    fun `fromPaths analyzes a source file and finds declarations`(@TempDir tempDir: File) {
        val src = File(tempDir, "Foo.kt").also { it.writeText("package com.example\nclass Foo") }
        val ast = KotlinTypeMapper.fromPaths(listOf(src.toPath()))
        val decls = ast.files.flatMap { it.declarations }
        assertTrue(
            decls.any { it.fqName == "com.example.Foo" },
            "Expected com.example.Foo in declarations, got: ${decls.map { it.fqName }}"
        )
    }

    @Test
    fun `fromPaths resolveAbsolutePath matches canonical path`(@TempDir tempDir: File) {
        val src = File(tempDir, "Bar.kt").also { it.writeText("package com.example\nclass Bar") }
        val ast = KotlinTypeMapper.fromPaths(listOf(src.toPath()))
        val file = ast.files.first()
        val resolved = ast.resolveAbsolutePath(file)
        assertNotNull(resolved, "resolveAbsolutePath must return non-null for file-list analysis")
        assertEquals(src.canonicalPath, File(resolved!!).canonicalPath)
    }
}
