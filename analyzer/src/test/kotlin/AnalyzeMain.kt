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
import nl.stokpop.typemapper.analyzer.analyzeKotlinSources

/** Entry point of the child JVM started by EngineTempDirectoryProcessTest. */
object AnalyzeMain {
    @JvmStatic
    fun main(args: Array<String>) {
        val ast = analyzeKotlinSources(mapOf("Child.kt" to "package com.example\n\nclass Child"))
        println("DECLARED=" + ast.files.single().declarations.joinToString(",") { it.fqName })
        System.exit(0)
    }
}
