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
package nl.stokpop.typemapper.cli

import com.github.ajalt.clikt.core.CliktCommand
import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.ProgramResult
import com.github.ajalt.clikt.core.UsageError
import com.github.ajalt.clikt.core.obj
import com.github.ajalt.clikt.core.requireObject
import com.github.ajalt.clikt.parameters.arguments.argument
import com.github.ajalt.clikt.parameters.arguments.multiple
import com.github.ajalt.clikt.parameters.options.default
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.types.enum
import com.github.ajalt.clikt.parameters.types.int
import nl.stokpop.typemapper.model.TypeResolutionMode
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.TypedAstJson
import nl.stokpop.typemapper.model.callsMatchingLocated
import nl.stokpop.typemapper.model.callsMatchingPolymorphicLocated
import nl.stokpop.typemapper.model.callsWithTypeArgument
import nl.stokpop.typemapper.model.classes
import nl.stokpop.typemapper.model.declarationsAnnotatedWith
import nl.stokpop.typemapper.model.declarationsWithTypeArgument
import nl.stokpop.typemapper.model.dispatchReceiverIsNullable
import nl.stokpop.typemapper.model.expandAlias
import nl.stokpop.typemapper.model.extensionReceiverIsNullable
import nl.stokpop.typemapper.model.implementorsOf
import nl.stokpop.typemapper.model.isSupertypeOf
import nl.stokpop.typemapper.model.knownSubtypesOf
import nl.stokpop.typemapper.model.supertypesOf
import nl.stokpop.typemapper.model.resolveTypeAlias
import nl.stokpop.typemapper.model.returnTypeIsNullable
import nl.stokpop.typemapper.model.typeAliasChainOf
import nl.stokpop.typemapper.model.typeAnnotationsOf
import nl.stokpop.typemapper.model.typeHasAnyAnnotation
import nl.stokpop.typemapper.model.typeOrSupertypeHasAnyAnnotation
import nl.stokpop.typemapper.model.typesWithAnyAnnotation
import java.io.File

class QueryCommand : CliktCommand("query") {
    override fun help(context: Context) =
        "Query a saved JSON AST file. FILE is the path to the JSON output of 'analyze'."

    val file by argument("FILE", help = "Path to JSON AST file")

    override fun run() {
        currentContext.obj = TypedAstJson.load(File(file))
    }
}

class CallsCommand : CliktCommand("calls") {
    override fun help(context: Context) = "Find call sites matching SIG (static-type exact match)."

    val ast by requireObject<TypedAst>()
    val sig by argument("SIG", help = "Signature pattern, e.g. 'kotlin.String#trim()'")
    val ctx by option("--context", "-C", help = "Source lines of context (default: 3, 0 = off)").int()
    val nullableReceiver by option("--nullable-receiver",
        help = "Only show calls where the dispatch or extension receiver is nullable").flag()
    val nonNullReceiver by option("--non-null-receiver",
        help = "Only show calls where the dispatch or extension receiver is non-null").flag()

    override fun run() {
        var results = ast.callsMatchingLocated(sig)
        if (nullableReceiver) {
            results = results.filter { (_, c) -> c.dispatchReceiverIsNullable() || c.extensionReceiverIsNullable() }
        }
        if (nonNullReceiver) {
            results = results.filter { (_, c) -> !c.dispatchReceiverIsNullable() && !c.extensionReceiverIsNullable() }
        }
        results.forEach { (path, call) ->
            echo(call.format(path))
            echoContext(ast.sourceRoot, path, call.line, ctx ?: 3)
        }
    }
}

class CallsPolymorphicCommand : CliktCommand("calls-polymorphic") {
    override fun help(context: Context) =
        "Find call sites where the receiver is a subtype of the type in SIG."

    val ast by requireObject<TypedAst>()
    val sig by argument("SIG")
    val ctx by option("--context", "-C", help = "Source lines of context (default: 3, 0 = off)").int()
    val nullableReceiver by option("--nullable-receiver",
        help = "Only show calls where the dispatch or extension receiver is nullable").flag()
    val nonNullReceiver by option("--non-null-receiver",
        help = "Only show calls where the dispatch or extension receiver is non-null").flag()

    override fun run() {
        var results = ast.callsMatchingPolymorphicLocated(sig)
        if (nullableReceiver) {
            results = results.filter { (_, c) -> c.dispatchReceiverIsNullable() || c.extensionReceiverIsNullable() }
        }
        if (nonNullReceiver) {
            results = results.filter { (_, c) -> !c.dispatchReceiverIsNullable() && !c.extensionReceiverIsNullable() }
        }
        results.forEach { (path, call) ->
            echo(call.format(path))
            echoContext(ast.sourceRoot, path, call.line, ctx ?: 3)
        }
    }
}

class ImplementorsCommand : CliktCommand("implementors") {
    override fun help(context: Context) =
        "Find class declarations that extend or implement INTERFACE_FQN."

    val ast by requireObject<TypedAst>()
    val fqn by argument("INTERFACE_FQN")
    val ctx by option("--context", "-C", help = "Source lines of context (default: 3, 0 = off)").int()
    val resolutionMode by option(
        "--type-resolution-mode", "-m",
        help = "How to handle types whose jar is absent: strict (default), lenient-warn, lenient-quiet"
    ).enum<TypeResolutionMode>(ignoreCase = true).default(TypeResolutionMode.STRICT)

    override fun run() {
        val results = if (resolutionMode == TypeResolutionMode.STRICT) {
            ast.implementorsOf(fqn)
        } else {
            ast.implementorsOf(fqn, resolutionMode) { warning -> echo("Warning: $warning", err = true) }
        }
        results.forEach { decl ->
            val path = ast.files.firstOrNull { f -> f.declarations.any { it.fqName == decl.fqName } }?.relativePath ?: ""
            echo(decl.format(path))
            echoContext(ast.sourceRoot, path, decl.line, ctx ?: 3)
        }
    }
}

class AnnotatedWithCommand : CliktCommand("annotated-with") {
    override fun help(context: Context) = "Find declarations carrying ANNOTATION_FQN."

    val ast by requireObject<TypedAst>()
    val fqn by argument("ANNOTATION_FQN")
    val ctx by option("--context", "-C", help = "Source lines of context (default: 3, 0 = off)").int()
    override fun run() = ast.declarationsAnnotatedWith(fqn).forEach { decl ->
        val path = ast.files.firstOrNull { f -> f.declarations.any { it.fqName == decl.fqName } }?.relativePath ?: ""
        echo(decl.format(path))
        echoContext(ast.sourceRoot, path, decl.line, ctx ?: 3)
    }
}

class ResolveAliasCommand : CliktCommand("resolve-alias") {
    override fun help(context: Context) =
        "Show the concrete type that TYPE_ALIAS_FQN expands to, or report if it is not a known alias."

    val ast by requireObject<TypedAst>()
    val fqn by argument("TYPE_ALIAS_FQN", help = "Fully-qualified typealias name, e.g. 'com.example.MyDog'")

    override fun run() {
        val chain = ast.typeAliasChainOf(fqn)
        if (chain.isEmpty()) {
            echo("$fqn is not a known typealias in this AST.")
            return
        }
        echo(chain.joinToString(" -> "))
        echo("Expanded: ${ast.expandAlias(fqn)}")
    }
}

class UnresolvedReferencesCommand : CliktCommand("unresolved-references") {
    override fun help(context: Context) =
        "List unresolved references found during analysis (named types and wildcard imports from unknown packages)."

    val ast by requireObject<TypedAst>()
    val ctx by option("--context", "-C", help = "Source lines of context (default: 0, off)").int()

    override fun run() {
        var count = 0
        for (file in ast.files) {
            for (ref in file.unresolvedReferences) {
                val loc = "${file.relativePath}:${ref.line}:${ref.column}"
                echo("$loc  ${ref.name}")
                echoContext(ast.sourceRoot, file.relativePath, ref.line, ctx ?: 0)
                count++
            }
        }
        if (count == 0) {
            echo("No unresolved references found.")
        }
    }
}

class UnresolvedTypesCommand : CliktCommand("unresolved-types") {
    override fun help(context: Context) =
        "List declarations whose type, return type, or parameter types could not be resolved (missing jar)."

    val ast by requireObject<TypedAst>()
    val ctx by option("--context", "-C", help = "Source lines of context (default: 0, off)").int()

    override fun run() {
        var count = 0
        for (file in ast.files) {
            for (decl in file.declarations) {
                val unresolvedTypes = buildList {
                    decl.type?.takeIf { it.isUnresolved }?.let { add(it) }
                    decl.returnType?.takeIf { it.isUnresolved }?.let { add(it) }
                    decl.parameters.filter { it.type.isUnresolved }.forEach { add(it.type) }
                }
                if (unresolvedTypes.isNotEmpty()) {
                    val loc = "${file.relativePath}:${decl.line}:${decl.column}"
                    val types = unresolvedTypes.joinToString(", ") { "${it.simpleName} (fqName: ${it.fqName})" }
                    echo("$loc  ${decl.kind}  ${decl.fqName}  [$types]")
                    echoContext(ast.sourceRoot, file.relativePath, decl.line, ctx ?: 0)
                    count++
                }
            }
        }
        if (count == 0) {
            echo("No unresolved types found.")
        }
    }
}

class TypeArgUsesCommand : CliktCommand("type-arg-uses") {
    override fun help(context: Context) =
        "Find declarations and call sites where FQN appears as a type argument (e.g. List<FQN>, Map<_, FQN>)."

    val ast by requireObject<TypedAst>()
    val fqn by argument("FQN", help = "Fully-qualified type name to search for in type arguments")
    val ctx by option("--context", "-C", help = "Source lines of context (default: 0, off)").int()

    override fun run() {
        val matchedDecls = ast.declarationsWithTypeArgument(fqn)
        val matchedCalls = ast.callsWithTypeArgument(fqn)
        var count = 0
        for (file in ast.files) {
            for (decl in matchedDecls.filter { d ->
                file.declarations.any { it.fqName == d.fqName }
            }) {
                echo(decl.format(file.relativePath))
                echoContext(ast.sourceRoot, file.relativePath, decl.line, ctx ?: 0)
                count++
            }
            for (call in matchedCalls.filter { c -> c in file.calls }) {
                echo(call.format(file.relativePath))
                echoContext(ast.sourceRoot, file.relativePath, call.line, ctx ?: 0)
                count++
            }
        }
        if (count == 0) {
            echo("No uses of '$fqn' as a type argument found.")
        }
    }
}

class TypeAnnotationsCommand : CliktCommand("type-annotations") {
    override fun help(context: Context) =
        "List the annotations on the class TYPE_FQN itself, one per line. The supertypes are not included."

    val ast by requireObject<TypedAst>()
    val fqn by argument("TYPE_FQN")

    override fun run() = ast.typeAnnotationsOf(fqn).forEach { echo(it) }
}

class HasAnnotationCommand : CliktCommand("has-annotation") {
    override fun help(context: Context) =
        "Print true and exit 0 when the class TYPE_FQN carries one of the ANNOTATION_FQNs, else print false and exit 1."

    val ast by requireObject<TypedAst>()
    val fqn by argument("TYPE_FQN")
    val annotations by argument("ANNOTATION_FQN").multiple(required = true)
    val includeSupertypes by option(
        "--include-supertypes",
        help = "Also look at all supertypes (superclasses and interfaces), for rules that skip a check for a class declared safe",
    ).flag()

    override fun run() {
        val wanted = annotations.toTypedArray()
        val found = if (includeSupertypes) {
            ast.typeOrSupertypeHasAnyAnnotation(fqn, *wanted)
        } else {
            ast.typeHasAnyAnnotation(fqn, *wanted)
        }
        echo(found.toString())
        if (!found) {
            throw ProgramResult(1)
        }
    }
}

class IsSupertypeOfCommand : CliktCommand("is-supertype-of") {
    override fun help(context: Context) =
        "Print true and exit 0 when EXPECTED_FQN is ACTUAL_FQN or a supertype of it, else print false and exit 1."

    val ast by requireObject<TypedAst>()
    val expected by argument("EXPECTED_FQN")
    val actual by argument("ACTUAL_FQN")

    override fun run() {
        val found = ast.isSupertypeOf(expected, actual)
        echo(found.toString())
        if (!found) {
            throw ProgramResult(1)
        }
    }
}

private fun CliktCommand.scopeOption() = option(
    "--scope",
    help = "Which classes to cover: all (default) the classes the analysis knows, or sources, only the classes of the analysed sources",
).enum<Scope>(ignoreCase = true).default(Scope.ALL)

class TypesAnnotatedWithCommand : CliktCommand("types-annotated-with") {
    override fun help(context: Context) =
        "List the classes that carry one of the ANNOTATION_FQNs or presets, one per line, sorted."

    val ast by requireObject<TypedAst>()
    val annotations by argument("ANNOTATION_FQN").multiple()
    val immutable by option("--immutable", help = "Add the Immutable annotations of Error Prone, JSR-305 and JCIP").flag()
    val threadSafe by option("--thread-safe", help = "Add the ThreadSafe and Immutable annotations of Error Prone, JSR-305 and JCIP").flag()
    val includeSubtypes by option(
        "--include-subtypes",
        help = "Also list the classes that have an annotated supertype (subclasses and implementations)",
    ).flag()
    val scope by scopeOption()

    override fun run() {
        val wanted = annotations.toMutableList()
        if (immutable) {
            wanted.addAll(AnnotationPresets.IMMUTABLE)
        }
        if (threadSafe) {
            wanted.addAll(AnnotationPresets.THREAD_SAFE)
        }
        if (wanted.isEmpty()) {
            throw UsageError("give at least one ANNOTATION_FQN, --immutable or --thread-safe")
        }
        ast.typesWithAnyAnnotation(wanted.distinct(), includeSubtypes, scope == Scope.SOURCES).forEach { echo(it) }
    }
}

class SupertypesOfCommand : CliktCommand("supertypes-of") {
    override fun help(context: Context) =
        "List all supertypes of TYPE_FQN (superclasses and interfaces, transitively), nearest first, one per line."

    val ast by requireObject<TypedAst>()
    val fqn by argument("TYPE_FQN")

    override fun run() = ast.supertypesOf(fqn).forEach { echo(it) }
}

class SubtypesOfCommand : CliktCommand("subtypes-of") {
    override fun help(context: Context) =
        "List all known subtypes of TYPE_FQN, also classes from jars, one per line, sorted. 'implementors' lists declarations in the sources."

    val ast by requireObject<TypedAst>()
    val fqn by argument("TYPE_FQN")
    val scope by scopeOption()

    override fun run() = ast.knownSubtypesOf(fqn, scope == Scope.SOURCES).forEach { echo(it) }
}

class AnnotatedTypesCommand : CliktCommand("annotated-types") {
    override fun help(context: Context) =
        "List every class that has annotations, with its annotations, one class per line, sorted."

    val ast by requireObject<TypedAst>()
    val scope by scopeOption()

    override fun run() {
        val sourceClasses = ast.classes().map { it.fqName }.toSet()
        ast.typeAnnotations.toSortedMap()
            .filter { (type, _) -> scope == Scope.ALL || type in sourceClasses }
            .forEach { (type, annotations) -> echo("$type: ${annotations.joinToString(", ")}") }
    }
}
