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
 * Returns true if the class behind [typeFqn] carries the annotation [annotationFqn], according to
 * [TypedAst.typeAnnotations].
 *
 * Only the annotations of the class itself count. A subclass does not carry the annotations of its superclass or its
 * interfaces, as in Java: a class-level annotation is not inherited, unless the annotation type is meta-annotated
 * `@Inherited`, and that is not modelled. Use [typeOrSupertypeHasAnnotation] to include the supertypes.
 *
 * Generics and the nullable marker (`?`) of [typeFqn] are stripped, and Java and Kotlin names are equivalent, as in
 * [isSupertypeOf]. A type that is not in the map (no annotation, or its class was not found) returns false.
 *
 * Example: `ast.typeHasAnnotation("com.example.Parser", "net.jcip.annotations.ThreadSafe")`.
 */
fun TypedAst.typeHasAnnotation(typeFqn: String, annotationFqn: String): Boolean =
    typeHasAnyAnnotation(typeFqn, annotationFqn)

/** Like [typeHasAnnotation], true when the class carries at least one of [annotationFqns]. False when none are given. */
fun TypedAst.typeHasAnyAnnotation(typeFqn: String, vararg annotationFqns: String): Boolean =
    typeAnnotationsOf(typeFqn).any { present -> annotationFqns.any { wanted -> typeNamesEquivalent(wanted, present) } }

/**
 * Returns the FQNs of the annotations on the class behind [typeFqn] itself, in the order of [TypedAst.typeAnnotations].
 * The supertypes are not included. Empty when the class has no annotation or is not in the map. A class is found under
 * any spelling of its name, as in [typeHasAnnotation].
 */
fun TypedAst.typeAnnotationsOf(typeFqn: String): List<String> =
    sameClassNames(typeFqn).flatMap { typeAnnotations[it].orEmpty() }.distinct()

/**
 * Returns true if the class behind [typeFqn], or any of its supertypes (superclasses and interfaces, transitively, from
 * [TypedAst.typeHierarchy]), carries the annotation [annotationFqn].
 *
 * This is deliberately broader than Java's `@Inherited`, which applies to superclasses only and only to annotation types
 * that are marked `@Inherited`. It is meant for rules that skip a check when a class is declared safe, for example
 * `@ThreadSafe` or `@Immutable`, so that a subclass or an implementation of an annotated class is not reported.
 *
 * Generics and the nullable marker are stripped, and Java and Kotlin names are equivalent, as in [isSupertypeOf].
 * A nested class is found by its dotted (`p.Outer.Inner`) and its binary (`p.Outer$Inner`) name, whichever spelling the
 * map and the hierarchy use.
 */
fun TypedAst.typeOrSupertypeHasAnnotation(typeFqn: String, annotationFqn: String): Boolean =
    typeOrSupertypeHasAnyAnnotation(typeFqn, annotationFqn)

/** Like [typeOrSupertypeHasAnnotation], true when the class or a supertype carries at least one of [annotationFqns]. */
fun TypedAst.typeOrSupertypeHasAnyAnnotation(typeFqn: String, vararg annotationFqns: String): Boolean {
    if (annotationFqns.isEmpty()) {
        return false
    }
    val visited = mutableSetOf<Set<String>>()
    val queue = ArrayDeque(listOf(typeFqn))
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        val spellings = sameClassNames(current)
        if (!visited.add(spellings)) {
            continue
        }
        if (typeHasAnyAnnotation(current, *annotationFqns)) {
            return true
        }
        for (spelling in spellings) {
            queue.addAll(typeHierarchy[spelling].orEmpty())
        }
    }
    return false
}

/**
 * Returns the FQNs of all classes that carry at least one of [annotationFqns], sorted. The classes are those that
 * [TypedAst.typeAnnotations] and [TypedAst.typeHierarchy] know, and the classes declared in the analysed sources; with
 * [sourcesOnly] only the classes declared in the analysed sources. By default a class counts when it carries the
 * annotation itself ([typeHasAnyAnnotation]); with [includeSubtypes] it also counts when a supertype carries it
 * ([typeOrSupertypeHasAnyAnnotation]), so the subclasses and the implementations of an annotated class are listed too.
 * Empty when no annotation is given.
 */
fun TypedAst.typesWithAnyAnnotation(
    annotationFqns: Collection<String>,
    includeSubtypes: Boolean = false,
    sourcesOnly: Boolean = false,
): List<String> {
    if (annotationFqns.isEmpty()) {
        return emptyList()
    }
    val wanted = annotationFqns.toTypedArray()
    val candidates = if (sourcesOnly) {
        sourceClassNames()
    } else {
        typeAnnotations.keys + typeHierarchy.keys + sourceClassNames()
    }
    return candidates.filter { candidate ->
        if (includeSubtypes) {
            typeOrSupertypeHasAnyAnnotation(candidate, *wanted)
        } else {
            typeHasAnyAnnotation(candidate, *wanted)
        }
    }.distinct().sorted()
}
