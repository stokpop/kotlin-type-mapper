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
package nl.stokpop.typemapper.model

/**
 * Returns all class-like declarations whose type (or a transitive supertype) is [fqName].
 * Uses [TypedAst.typeHierarchy] built by reflection at analysis time.
 *
 * Example: `implementorsOf("java.io.Closeable")` finds every class that closes resources.
 */
fun TypedAst.implementorsOf(fqName: String): List<DeclarationAst> {
    val accepts = supertypeTest(fqName)
    return classes().filter { decl -> accepts(decl.fqName) && !typeNamesEquivalent(fqName, decl.fqName) }
}

/** Alias for [implementorsOf] — finds class declarations whose type is a subtype of [fqName]. */
fun TypedAst.subtypesOf(fqName: String): List<DeclarationAst> = implementorsOf(fqName)

/**
 * Returns true if [fqn] (raw, no generics) has an entry in [TypedAst.typeHierarchy], meaning
 * compiled class information is available and full subtype checks will work.
 * Returns false when the jar was absent at analysis time — in that case only exact-match
 * checks via import fallback (lenient mode) can help.
 */
fun TypedAst.isTypeKnown(fqn: String): Boolean {
    val raw = fqn.substringBefore('<')
    val equivalents = typeEquivalents(raw)

    if (equivalents.any { it in typeHierarchy }) {
        return true
    }

    // Some types (e.g. marker interfaces, kotlin.Any) may only appear as supertypes.
    return typeHierarchy.values.any { supers -> supers.any { it in equivalents } }
}

/**
 * Lenient-mode variant of [implementorsOf].  Behaviour is identical to [implementorsOf] for
 * types that are present in the hierarchy.  When [fqName] is **not** known (jar missing), the
 * function also searches [TypedAst.files] for class declarations whose *source-declared*
 * supertype list contains a simple name that resolves to [fqName] via the file's import
 * statements, covering the case where K1 could not fully qualify the supertype.
 *
 * When [mode] is [TypeResolutionMode.LENIENT_WARN] and the type is unknown, [onWarning]
 * is called with a diagnostic message before returning.
 */
fun TypedAst.implementorsOf(
    fqName: String,
    mode: TypeResolutionMode,
    onWarning: (String) -> Unit = {},
): List<DeclarationAst> {
    val rawFqn = fqName.substringBefore('<')
    val knownInHierarchy = isTypeKnown(rawFqn)

    if (!knownInHierarchy && mode == TypeResolutionMode.LENIENT_WARN) {
        onWarning(
            "Type '$rawFqn' not found in type hierarchy — its jar may be missing. " +
            "Subtype checks will not match; only source-declared supertypes resolved via imports are checked. " +
            "Add the jar to the classpath for full hierarchy support."
        )
    }

    val strict = implementorsOf(fqName)

    if (knownInHierarchy || mode == TypeResolutionMode.STRICT) {
        return strict
    }

    val strictFqns = strict.map { it.fqName }.toSet()
    val fromImports = files.flatMap { file ->
        file.declarations.filter { decl ->
            decl.isClassLike() && decl.fqName !in strictFqns &&
            decl.textualSuperTypes.any { textual ->
                val rawTextual = textual.substringBefore('<').trim()
                typeNamesEquivalent(rawTextual, rawFqn) ||
                (isSimpleName(rawTextual) && resolveSimpleName(rawTextual, file.imports)
                    ?.let { typeNamesEquivalent(it, rawFqn) } == true)
            }
        }
    }

    return strict + fromImports
}

/**
 * Returns true if [expectedFqn] is the same type as [actualFqn], or a (transitive) supertype of it: an instance of
 * [actualFqn] can be used where [expectedFqn] is expected. It walks the supertypes of [actualFqn] upward through
 * [TypedAst.typeHierarchy], so the cost depends on the number of ancestors of [actualFqn] (typically 3-10), not on the
 * number of types in the hierarchy.
 *
 * Generics and nullability are stripped before lookup -- this function checks structural
 * inheritance only, not generic instantiation. `List<String>` and `List<Integer>` are treated
 * as the same type. `String?` is treated the same as `String`.
 *
 * Handles Kotlin/Java mapped type equivalence so that e.g. `kotlin.String` and `java.lang.String`
 * are treated as equivalent. The equivalence check is pairwise: `java.util.List` == `kotlin.collections.MutableList`
 * because MutableList maps directly to java.util.List. However, `kotlin.collections.List` is NOT
 * treated as equivalent to `kotlin.collections.MutableList` even though both map to java.util.List --
 * the check is a direct pair lookup, not transitive through a shared Java name. A Kotlin Mutable type as
 * [expectedFqn] accepts the same types as the Java type it maps to (`kotlin.collections.MutableCollection` accepts
 * what `java.util.Collection` accepts).
 *
 * Transitive lookups use [TypedAst.typeHierarchy]. If the hierarchy is empty or the type is not
 * present, only direct name/equivalence matching is performed and unrelated unknown types return false.
 *
 * `java.lang.Object` / `kotlin.Any` as [expectedFqn] are short-circuited: every type is accepted, no traversal needed.
 * The type itself counts, as in Java's `expected.isAssignableFrom(actual)`.
 *
 * Examples:
 * ```
 * ast.isSupertypeOf("java.io.Closeable", "java.io.FileInputStream") // true - FileInputStream implements Closeable
 * ast.isSupertypeOf("java.lang.String",  "kotlin.String")           // true - equivalent names
 * ast.isSupertypeOf("java.util.List",    "kotlin.collections.MutableList") // true - direct java.util.List mapping
 * ast.isSupertypeOf("java.util.List<kotlin.String>", "java.util.List<kotlin.Int>") // true - generics erased
 * ast.isSupertypeOf("com.example.Animal", "com.example.Dog?")       // true - nullable marker stripped
 * ast.isSupertypeOf("java.lang.Object",  "com.example.Anything")    // true - short-circuit
 * ast.isSupertypeOf("java.util.List",    "java.util.Set")           // false - unrelated
 * ast.isSupertypeOf("kotlin.collections.List", "kotlin.collections.MutableList") // false - pairwise only
 * ast.isSupertypeOf("kotlin.collections.MutableList", "kotlin.collections.List") // false - a read-only type is not Mutable
 * ast.isSupertypeOf("com.example.Foo",   "com.example.Bar")         // false - unknown with no hierarchy
 * ```
 */
fun TypedAst.isSupertypeOf(expectedFqn: String, actualFqn: String): Boolean {
    val rawExpected = expectedFqn.rawTypeName()
    // typeNamesEquivalent covers kotlin.Any via KOTLIN_TO_JAVA mapping, so one check suffices.
    if (typeNamesEquivalent(rawExpected, "java.lang.Object")) {
        return true
    }
    val rawActual = actualFqn.rawTypeName()
    if (isMutableTypeName(rawExpected) && rawActual.replace('$', '.') in READ_ONLY_COLLECTION_TYPES) {
        return false
    }
    if (typeAccepts(rawExpected, rawActual)) {
        return true
    }
    val visited = mutableSetOf<String>()
    val queue = ArrayDeque(typeEquivalents(rawActual).toList())
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        if (!visited.add(current)) {
            continue
        }
        for (sup in typeHierarchy[current] ?: emptyList()) {
            val rawSup = sup.rawTypeName()
            if (typeAccepts(rawExpected, rawSup)) {
                return true
            }
            queue.addAll(typeEquivalents(rawSup).filter { it !in visited })
        }
    }
    return false
}

/**
 * [isSupertypeOf] with a fixed [expectedFqn], remembering the answer per actual type. The queries over many call
 * sites use it: they ask once per distinct type, not once per call.
 */
internal fun TypedAst.supertypeTest(expectedFqn: String): (String) -> Boolean {
    val answers = HashMap<String, Boolean>()
    return { actualFqn -> answers.getOrPut(actualFqn.rawTypeName()) { isSupertypeOf(expectedFqn, actualFqn) } }
}

/**
 * Returns all supertypes of [typeFqn] (superclasses and interfaces, transitively) from [TypedAst.typeHierarchy], nearest
 * first, each once, without [typeFqn] itself. The names are as the hierarchy spells them. Empty when the type is not in the
 * hierarchy. A class is found under any spelling of its name, as in [isSupertypeOf].
 */
fun TypedAst.supertypesOf(typeFqn: String): List<String> {
    val result = mutableListOf<String>()
    val visited = mutableSetOf(sameClassNames(typeFqn))
    val queue = ArrayDeque(listOf(typeFqn))
    while (queue.isNotEmpty()) {
        for (spelling in sameClassNames(queue.removeFirst())) {
            for (supertype in typeHierarchy[spelling].orEmpty()) {
                if (visited.add(sameClassNames(supertype))) {
                    result.add(supertype)
                    queue.add(supertype)
                }
            }
        }
    }
    return result
}

/**
 * Returns all types in [TypedAst.typeHierarchy] that are proper subtypes of [typeFqn] according to [isSupertypeOf], sorted:
 * classes from jars as well as the classes of the analysed sources. With [sourcesOnly] only the classes declared in the
 * analysed sources. Unlike [implementorsOf], which returns the declarations in the sources, this covers every type that
 * the hierarchy knows.
 */
fun TypedAst.knownSubtypesOf(typeFqn: String, sourcesOnly: Boolean = false): List<String> {
    val accepts = supertypeTest(typeFqn)
    val candidates = if (sourcesOnly) {
        sourceClassNames()
    } else {
        knownTypeNames()
    }
    return candidates.filter { accepts(it) && !typeNamesEquivalent(typeFqn, it) }.distinct().sorted()
}

/**
 * Every type name that the AST knows: the keys and the supertypes of [TypedAst.typeHierarchy], the keys of
 * [TypedAst.typeAnnotations] and the classes of the analysed sources. A type without supertypes, such as an interface, has
 * no hierarchy key and is only found as a supertype or through its annotations or its source.
 */
internal fun TypedAst.knownTypeNames(): Set<String> =
    typeHierarchy.keys + typeHierarchy.values.flatten().map { it.rawTypeName() } + typeAnnotations.keys + sourceClassNames()

/** The FQNs of the classes declared in the analysed sources. */
internal fun TypedAst.sourceClassNames(): Set<String> = classes().map { it.fqName.rawTypeName() }.toSet()

/**
 * Whether [rawActual] is [rawExpected] itself, after Java/Kotlin name mapping. A Kotlin Mutable type
 * (`kotlin.collections.MutableList`) also accepts every type that has a name in common with the Java type it maps to
 * (`java.util.List`, which the hierarchy data spells `kotlin.collections.List`), so it matches what the Java signature
 * matches. The read-only types keep the pairwise rule.
 */
internal fun typeAccepts(rawExpected: String, rawActual: String): Boolean =
    typeNamesEquivalent(rawExpected, rawActual) ||
        (isMutableTypeName(rawExpected) &&
            typeEquivalents(rawActual).any { it in typeEquivalents(rawExpected) })

private fun isMutableTypeName(rawName: String): Boolean = rawName.replace('$', '.').substringAfterLast('.').startsWith("Mutable")

/**
 * The read-only Kotlin collection types. A declared type with one of these names is not a Kotlin Mutable type, although
 * the hierarchy data also uses these names for the Java collection types (the supertypes of `java.util.ArrayList`).
 * [isSupertypeOf] therefore rejects a Mutable type as expected type when the actual type itself is one of these.
 * A class that implements one of them cannot be told from `ArrayList`, which has the same supertype name in the hierarchy data, so
 * such a class still matches a Mutable type.
 */
private val READ_ONLY_COLLECTION_TYPES = setOf(
    "kotlin.collections.Collection",
    "kotlin.collections.List",
    "kotlin.collections.Set",
    "kotlin.collections.Map",
    "kotlin.collections.Iterable",
    "kotlin.collections.Iterator",
    "kotlin.collections.ListIterator",
    "kotlin.collections.Map.Entry",
)

/**
 * Returns [fqn] plus its Java↔Kotlin equivalent name(s), if any. A Kotlin Mutable type (`MutableCollection`) gets
 * the same equivalents as the Java type it maps to (`java.util.Collection`), because the hierarchy data names
 * the Java collection types with the read-only Kotlin names. A nested class gets its dotted (`p.Outer.Inner`) and its
 * binary (`p.Outer$Inner`) name, because the AST uses the first and reflection the second, and a hierarchy can be keyed
 * by either.
 */
internal fun typeEquivalents(fqn: String): Set<String> {
    val java = KOTLIN_TO_JAVA[fqn]
    val dotted = fqn.replace('$', '.')
    return setOfNotNull(fqn, java, JAVA_TO_KOTLIN[fqn], java?.let { JAVA_TO_KOTLIN[it] }, dotted, kotlinToJavaName(dotted))
}
