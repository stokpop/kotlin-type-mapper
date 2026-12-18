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
import nl.stokpop.typemapper.model.typeHasAnnotation
import nl.stokpop.typemapper.model.typeHasAnyAnnotation
import nl.stokpop.typemapper.model.typeOrSupertypeHasAnnotation
import nl.stokpop.typemapper.model.typeOrSupertypeHasAnyAnnotation
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * Whether the class behind a type carries an annotation. Issue 42. `typeHasAnnotation` counts the annotations of the class
 * itself, `typeOrSupertypeHasAnnotation` also those of its supertypes.
 */
class TypeHasAnnotationTest {

    private val ast = TypedAst(
        sourceRoot = "",
        files = emptyList(),
        typeHierarchy = mapOf(
            "com.example.Child" to listOf("com.example.Parser"),
            "com.example.Grandchild" to listOf("com.example.Child"),
            "com.example.Worker" to listOf("kotlin.Any", "com.example.SafeContract"),
            "com.example.Parser" to listOf("kotlin.Any"),
            "com.example.Unrelated" to listOf("kotlin.Any"),
        ),
        typeAnnotations = mapOf(
            "com.example.SafeContract" to listOf("com.google.errorprone.annotations.Immutable"),
            "com.example.Parser" to listOf("net.jcip.annotations.ThreadSafe", "javax.annotation.concurrent.Immutable"),
            "java.lang.String" to listOf("com.example.Marker"),
        ),
    )

    @Test
    fun `a type has the annotations of its own class`() {
        assertTrue(ast.typeHasAnnotation("com.example.Parser", "net.jcip.annotations.ThreadSafe"))
        assertTrue(ast.typeHasAnnotation("com.example.Parser", "javax.annotation.concurrent.Immutable"))
    }

    @Test
    fun `a type does not have an annotation that its class lacks`() {
        assertFalse(ast.typeHasAnnotation("com.example.Parser", "com.example.Other"))
        assertFalse(ast.typeHasAnnotation("com.example.Unknown", "net.jcip.annotations.ThreadSafe"))
    }

    @Test
    fun `a subclass does not inherit the annotation of its superclass`() {
        assertFalse(ast.typeHasAnnotation("com.example.Child", "net.jcip.annotations.ThreadSafe"))
    }

    @Test
    fun `generics and the nullable marker of the type are ignored`() {
        assertTrue(ast.typeHasAnnotation("com.example.Parser<kotlin.String>?", "net.jcip.annotations.ThreadSafe"))
    }

    @Test
    fun `Java and Kotlin names are equivalent`() {
        assertTrue(ast.typeHasAnnotation("kotlin.String", "com.example.Marker"))
        assertTrue(ast.typeHasAnnotation("java.lang.String", "com.example.Marker"))
    }

    @Test
    fun `any of several annotations is enough`() {
        assertTrue(ast.typeHasAnyAnnotation("com.example.Parser", "net.jcip.annotations.Immutable", "javax.annotation.concurrent.Immutable"))
        assertFalse(ast.typeHasAnyAnnotation("com.example.Parser", "com.example.Other", "com.example.Another"))
        assertFalse(ast.typeHasAnyAnnotation("com.example.Parser"), "no annotation asked for")
    }

    @Test
    fun `a class or a supertype with the annotation counts for the supertype lookup`() {
        assertTrue(ast.typeOrSupertypeHasAnnotation("com.example.Parser", "net.jcip.annotations.ThreadSafe"), "the class itself")
        assertTrue(ast.typeOrSupertypeHasAnnotation("com.example.Child", "net.jcip.annotations.ThreadSafe"), "a superclass")
        assertTrue(ast.typeOrSupertypeHasAnnotation("com.example.Grandchild", "net.jcip.annotations.ThreadSafe"), "a superclass of a superclass")
        assertTrue(ast.typeOrSupertypeHasAnnotation("com.example.Worker", "com.google.errorprone.annotations.Immutable"), "an interface")
    }

    @Test
    fun `the supertype lookup is false when no supertype has the annotation`() {
        assertFalse(ast.typeOrSupertypeHasAnnotation("com.example.Unrelated", "net.jcip.annotations.ThreadSafe"))
        assertFalse(ast.typeOrSupertypeHasAnnotation("com.example.Parser", "com.google.errorprone.annotations.Immutable"))
        assertFalse(ast.typeOrSupertypeHasAnnotation("com.example.Unknown", "net.jcip.annotations.ThreadSafe"))
    }

    @Test
    fun `the supertype lookup strips generics and takes any of several annotations`() {
        assertTrue(ast.typeOrSupertypeHasAnnotation("com.example.Child<kotlin.String>?", "net.jcip.annotations.ThreadSafe"))
        assertTrue(ast.typeOrSupertypeHasAnyAnnotation("com.example.Grandchild", "com.example.Other", "javax.annotation.concurrent.Immutable"))
        assertFalse(ast.typeOrSupertypeHasAnyAnnotation("com.example.Grandchild", "com.example.Other"))
        assertFalse(ast.typeOrSupertypeHasAnyAnnotation("com.example.Grandchild"), "no annotation asked for")
    }

    @Test
    fun `a hierarchy with a cycle does not hang the supertype lookup`() {
        val cyclic = TypedAst(
            sourceRoot = "",
            files = emptyList(),
            typeHierarchy = mapOf("p.A" to listOf("p.B"), "p.B" to listOf("p.A")),
        )

        assertFalse(cyclic.typeOrSupertypeHasAnnotation("p.A", "p.Marker"))
    }

    // ── the same class under another spelling: nested classes and the mapped collection types ──

    private val spelled = TypedAst(
        sourceRoot = "",
        files = emptyList(),
        typeHierarchy = mapOf(
            "p.Outer.Child" to listOf("p.SafeBase"),
            "p.Outer${'$'}Other" to listOf("p.SafeBase"),
        ),
        typeAnnotations = mapOf(
            "p.Outer.Inner" to listOf("p.Marker"),
            "p.Outer${'$'}Binary" to listOf("p.Marker"),
            "p.SafeBase" to listOf("p.Marker"),
            "kotlin.collections.MutableList" to listOf("p.ListMarker"),
            "java.util.Set" to listOf("p.SetMarker"),
        ),
    )

    @Test
    fun `a nested class is found by its dotted and by its binary name`() {
        assertTrue(spelled.typeHasAnnotation("p.Outer.Inner", "p.Marker"))
        assertTrue(spelled.typeHasAnnotation("p.Outer${'$'}Inner", "p.Marker"), "the key is dotted, the query is binary")
        assertTrue(spelled.typeHasAnnotation("p.Outer${'$'}Binary", "p.Marker"))
        assertTrue(spelled.typeHasAnnotation("p.Outer.Binary", "p.Marker"), "the key is binary, the query is dotted")
        assertFalse(spelled.typeHasAnnotation("p.Outer.Missing", "p.Marker"))
    }

    @Test
    fun `a mapped collection type is found under any of its names`() {
        assertTrue(spelled.typeHasAnnotation("java.util.List", "p.ListMarker"), "the key is MutableList")
        assertTrue(spelled.typeHasAnnotation("kotlin.collections.List", "p.ListMarker"), "the same JVM class")
        assertTrue(spelled.typeHasAnnotation("kotlin.collections.MutableSet", "p.SetMarker"), "the key is java.util.Set")
        assertFalse(spelled.typeHasAnnotation("java.util.List", "p.SetMarker"))
    }

    @Test
    fun `the supertype walk starts from a nested class under any spelling`() {
        assertTrue(spelled.typeOrSupertypeHasAnnotation("p.Outer.Child", "p.Marker"))
        assertTrue(spelled.typeOrSupertypeHasAnnotation("p.Outer${'$'}Child", "p.Marker"), "the hierarchy key is dotted, the query is binary")
        assertTrue(spelled.typeOrSupertypeHasAnnotation("p.Outer.Other", "p.Marker"), "the hierarchy key is binary, the query is dotted")
        assertFalse(spelled.typeOrSupertypeHasAnnotation("p.Outer.Missing", "p.Other"))
    }
}
