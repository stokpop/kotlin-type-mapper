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
package nl.stokpop.typemapper.engine

import java.io.File
import java.net.URLClassLoader
import nl.stokpop.typemapper.model.DeclarationAst
import nl.stokpop.typemapper.model.javaToKotlinName
import nl.stokpop.typemapper.model.kotlinToJavaName
import org.jetbrains.org.objectweb.asm.AnnotationVisitor
import org.jetbrains.org.objectweb.asm.ClassReader
import org.jetbrains.org.objectweb.asm.ClassVisitor
import org.jetbrains.org.objectweb.asm.Opcodes

/** Strips trailing nullable marker and generic parameters, returning the raw type FQN. */
internal fun rawTypeName(fqn: String): String {
    val nonNullable = if (fqn.endsWith('?')) fqn.dropLast(1) else fqn
    val angleIdx = nonNullable.indexOf('<')
    return if (angleIdx >= 0) nonNullable.substring(0, angleIdx) else nonNullable
}

/** Converts a Java binary class name (from reflection) to the Kotlin FQN used in the AST. */
internal fun javaNameToKotlinFqn(javaName: String): String =
    javaToKotlinName(javaName).let { if (it == javaName) javaName.replace('$', '.') else it }

/** Resolves the Java binary class name for a (raw, generic-free) Kotlin FQN. */
internal fun kotlinFqnToJavaName(kotlinFqn: String): String =
    kotlinToJavaName(kotlinFqn)

/** Attempts to load the class for [kotlinFqn] (raw, no generics) from [classLoader]. */
internal fun loadClass(kotlinFqn: String, classLoader: ClassLoader): Class<*>? {
    val javaName = kotlinFqnToJavaName(kotlinFqn)
    return try {
        classLoader.loadClass(javaName)
    } catch (_: ClassNotFoundException) {
        null
    } catch (_: LinkageError) {
        // The class is found but cannot be defined: a supertype or dependency is missing
        // (NoClassDefFoundError) or it was built for a newer Java (UnsupportedClassVersionError).
        null
    } catch (_: Exception) {
        null
    }
}

/**
 * Builds a type hierarchy map by reflecting on [seedTypes] and their transitive supertypes.
 *
 * Starting from [seedTypes] (Kotlin FQNs, generics stripped), each class is loaded via
 * [classLoader], its superclass and interfaces are recorded, and those are queued for
 * processing too. The result maps each reachable type FQN to its list of direct supertypes.
 *
 * Types that cannot be loaded or linked (e.g. missing deps, newer class file version) are silently skipped.
 * `kotlin.Any` is included as a supertype but itself has no entry (it is the root).
 */
fun buildTypeHierarchy(seedTypes: Set<String>, classLoader: ClassLoader): Map<String, List<String>> {
    val result = mutableMapOf<String, MutableList<String>>()
    forEachReachableClass(seedTypes, classLoader) { kotlinFqn, clazz ->
        val supertypes = supertypeNames(clazz)
        if (supertypes.isNotEmpty()) {
            result[kotlinFqn] = supertypes.toMutableList()
        }
    }
    return result
}

private fun supertypeNames(clazz: Class<*>): List<String> =
    listOfNotNull(clazz.superclass).plus(clazz.interfaces).map { javaNameToKotlinFqn(it.name) }

/**
 * Walks [seedTypes] and their transitive supertypes through [classLoader], calling [visit] once per class that
 * could be loaded. Classes that cannot be loaded or linked are skipped.
 */
private fun forEachReachableClass(seedTypes: Set<String>, classLoader: ClassLoader, visit: (String, Class<*>) -> Unit) {
    val queue = ArrayDeque(seedTypes.map { rawTypeName(it) }.distinct())
    val visited = mutableSetOf<String>()

    while (queue.isNotEmpty()) {
        val kotlinFqn = queue.removeFirst()
        if (!visited.add(kotlinFqn)) {
            continue
        }

        val clazz = loadClass(kotlinFqn, classLoader) ?: continue
        visit(kotlinFqn, clazz)
        supertypeNames(clazz).filter { it !in visited }.forEach { queue.add(it) }
    }
}

/** Annotations that every class carries or that only describe annotations, so they say nothing about a class. */
private val NOISE_ANNOTATION_PREFIXES = listOf("kotlin.Metadata", "kotlin.annotation.", "java.lang.annotation.", "jdk.internal.")

/** The default filter of [buildTypeAnnotations]: everything except the noise annotations. */
fun isInterestingAnnotation(annotationFqn: String): Boolean =
    NOISE_ANNOTATION_PREFIXES.none { annotationFqn.startsWith(it) }

/**
 * Builds a map from class FQN to the FQNs of its annotations, for [seedTypes] and their transitive supertypes
 * (the same classes as [buildTypeHierarchy]). Only classes with at least one annotation that passes [include]
 * get an entry.
 *
 * The annotations are read from the class files with the ASM reader that the Kotlin compiler bundles, not by
 * reflection, because reflection does not see `CLASS` retention (for example `javax.annotation.concurrent.ThreadSafe`
 * of JSR-305). The annotation classes are not loaded, so an annotation whose class is missing is listed by name.
 * The order is the visible annotations first, then the invisible ones, each in declaration order.
 *
 * A class whose class file cannot be read is skipped, like a class that cannot be loaded.
 */
fun buildTypeAnnotations(
    seedTypes: Set<String>,
    classLoader: ClassLoader,
    include: (String) -> Boolean = ::isInterestingAnnotation,
): Map<String, List<String>> {
    val result = mutableMapOf<String, List<String>>()
    forEachReachableClass(seedTypes, classLoader) { kotlinFqn, clazz ->
        val annotations = readClassAnnotations(clazz, classLoader).filter(include)
        if (annotations.isNotEmpty()) {
            result[kotlinFqn] = annotations
        }
    }
    return result
}

/** The annotation FQNs on the class itself, both `RUNTIME` and `CLASS` retention, read from its class file. */
private fun readClassAnnotations(clazz: Class<*>, classLoader: ClassLoader): List<String> {
    val resource = clazz.name.replace('.', '/') + ".class"
    return try {
        val bytes = (classLoader.getResourceAsStream(resource) ?: return emptyList()).use { it.readBytes() }
        val found = mutableListOf<String>()
        ClassReader(bytes).accept(
            object : ClassVisitor(Opcodes.API_VERSION) {
                override fun visitAnnotation(descriptor: String, visible: Boolean): AnnotationVisitor? {
                    found.add(javaNameToKotlinFqn(descriptor.removePrefix("L").removeSuffix(";").replace('/', '.')))
                    return null
                }
            },
            ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES,
        )
        found
    } catch (_: Exception) {
        emptyList()
    }
}

/**
 * Puts the annotations that the analysed sources declare on their own classes in [reflected]. The source decides for a
 * class it declares: the compiler sees every annotation in the source, `CLASS` retention included, and an older
 * compiled copy of the class on the classpath must not add annotations the source no longer has. The same filter
 * [include] applies; a class whose source has no annotation that passes it loses its reflected entry.
 */
fun mergeSourceAnnotations(
    reflected: Map<String, List<String>>,
    sourceDeclarations: List<DeclarationAst>,
    include: (String) -> Boolean = ::isInterestingAnnotation,
): Map<String, List<String>> {
    val result = reflected.toMutableMap()
    for (decl in sourceDeclarations) {
        if (!decl.isClassLike()) {
            continue
        }
        val key = rawTypeName(decl.fqName)
        val fromSource = decl.annotations.map { it.fqName }.filter(include).distinct()
        if (fromSource.isEmpty()) {
            result.remove(key)
        } else {
            result[key] = fromSource
        }
    }
    return result
}

/** Creates a [URLClassLoader] over the given classpath entries (jars or directories), with the current JVM as parent. */
fun buildClassLoader(classpath: List<File>): URLClassLoader =
    URLClassLoader(classpath.map { it.toURI().toURL() }.toTypedArray(), ClassLoader.getSystemClassLoader())
