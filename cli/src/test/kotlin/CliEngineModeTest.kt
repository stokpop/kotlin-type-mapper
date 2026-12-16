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
import org.junit.jupiter.api.Test
import java.io.File

class CliEngineModeTest {

    private fun supportDirectories(): Set<String> =
        File(System.getProperty("java.io.tmpdir")).list { _, name -> name.startsWith("ktm-engine-") }.orEmpty().toSet()

    @Test
    fun `the command-line tool runs the engine in process and writes no support files`() {
        val before = supportDirectories()

        val ast = KotlinTypeMapper.fromSources(mapOf("Cli.kt" to "package com.example\n\nclass Cli"))

        assertEquals(listOf("com.example.Cli"), ast.files.single().declarations.map { it.fqName })
        assertEquals(before, supportDirectories(), "the engine runs in the CLI's own classloader and needs no support files")
    }
}
