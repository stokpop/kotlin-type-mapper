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
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.TypedAstJson
import org.junit.jupiter.api.Assertions.fail
import java.io.File
import java.util.concurrent.TimeUnit

class QueryRun(val exitCode: Int, val output: List<String>)

/** Runs `ktm <arguments>` with the built shaded jar, as a user does. */
fun runCli(directory: File, vararg arguments: String): QueryRun {
    val java = File(System.getProperty("java.home"), "bin/java").path
    val log = File(directory, "child-${arguments.joinToString("-").hashCode()}.log")
    val process = ProcessBuilder(java, "-jar", File(System.getProperty("ktm.cli.jar")).path, *arguments)
        .redirectErrorStream(true).redirectOutput(log).start()
    if (!process.waitFor(120, TimeUnit.SECONDS)) {
        process.destroyForcibly()
        fail<Unit>("the tool did not finish within 120 seconds; output so far:\n${log.readText()}")
    }
    return QueryRun(process.exitValue(), log.readLines().filter { it.isNotBlank() && !it.startsWith("WARNING") })
}

/** Runs `ktm query <ast file> <arguments>` on the JSON of [ast]. */
fun runQuery(directory: File, ast: TypedAst, vararg arguments: String): QueryRun {
    val astFile = File(directory, "ast.json").also { TypedAstJson.save(ast, it) }
    return runCli(directory, "query", astFile.path, *arguments)
}
