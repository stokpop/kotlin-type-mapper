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
import nl.stokpop.typemapper.model.isSupertypeOf
import nl.stokpop.typemapper.model.isSupertypeOf
import nl.stokpop.typemapper.model.isTypeEquivalent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class IsSupertypeOfTest {

    private fun astWithHierarchy(vararg pairs: Pair<String, List<String>>): TypedAst =
        TypedAst(
            sourceRoot = "",
            files = emptyList(),
            typeHierarchy = mapOf(*pairs),
        )

    @Test
    fun `isSupertypeOf same type returns true`() {
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("java.util.List", "java.util.List"))
    }

    @Test
    fun `isSupertypeOf kotlin-java equivalent returns true`() {
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("java.lang.String", "kotlin.String"))
        assertTrue(ast.isSupertypeOf("kotlin.String", "java.lang.String"))
        assertTrue(ast.isSupertypeOf("java.util.List", "kotlin.collections.List"))
    }

    @Test
    fun `isSupertypeOf direct parent returns true`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("com.example.Animal"),
        )
        assertTrue(ast.isSupertypeOf("com.example.Animal", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf transitive parent returns true`() {
        val ast = astWithHierarchy(
            "com.example.Poodle" to listOf("com.example.Dog"),
            "com.example.Dog"    to listOf("com.example.Animal"),
        )
        assertTrue(ast.isSupertypeOf("com.example.Animal", "com.example.Poodle"))
    }

    @Test
    fun `isSupertypeOf unrelated type returns false`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("com.example.Animal"),
        )
        assertFalse(ast.isSupertypeOf("com.example.Dog", "com.example.Animal"))
        assertFalse(ast.isSupertypeOf("com.example.Cat", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf strips generics before lookup`() {
        val ast = astWithHierarchy(
            "com.example.MyList" to listOf("java.util.List"),
        )
        assertTrue(ast.isSupertypeOf("java.util.List<kotlin.String>", "com.example.MyList<kotlin.Int>"))
    }

    @Test
    fun `isSupertypeOf hierarchy value with generics still matches raw target`() {
        // typeHierarchy stores supertype with type param (source-derived); must still match raw lookup
        val ast = astWithHierarchy(
            "com.example.MyList" to listOf("java.util.List<kotlin.String>"),
        )
        assertTrue(ast.isSupertypeOf("java.util.List", "com.example.MyList"))
    }

    @Test
    fun `isSupertypeOf strips nullable marker from inputs`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("com.example.Animal"),
        )
        assertTrue(ast.isSupertypeOf("com.example.Animal", "com.example.Dog?"))
        assertTrue(ast.isSupertypeOf("com.example.Animal?", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf different generic params treated equal - generics erased for structural checks`() {
        // List<String> and List<Integer> are the same raw type; generics erased at JVM level.
        // isSupertypeOf checks structural inheritance only, not generic instantiation.
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("java.util.List<kotlin.String>", "java.util.List<kotlin.Int>"))
    }

    @Test
    fun `isSupertypeOf MutableList equivalent to java List via direct KOTLIN-TO-JAVA mapping`() {
        // kotlin.collections.MutableList maps to java.util.List, so isSupertypeOf("java.util.List", ...) is true.
        // kotlin.collections.List vs kotlin.collections.MutableList are NOT treated as equivalent:
        // both happen to map to java.util.List, but the check is pairwise, not transitive-via-java.
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("java.util.List", "kotlin.collections.MutableList"))
        assertFalse(ast.isSupertypeOf("kotlin.collections.List", "kotlin.collections.MutableList"))
    }

    @Test
    fun `isSupertypeOf unknown types with empty hierarchy returns false`() {
        val ast = astWithHierarchy()
        assertFalse(ast.isSupertypeOf("com.example.Foo", "com.example.Bar"))
    }

    @Test
    fun `isTypeEquivalent kotlin-java pairs`() {
        assertTrue(isTypeEquivalent("java.lang.String", "kotlin.String"))
        assertTrue(isTypeEquivalent("kotlin.String", "java.lang.String"))
        assertTrue(isTypeEquivalent("java.util.List", "kotlin.collections.List"))
        assertFalse(isTypeEquivalent("java.util.List", "java.util.Set"))
    }

    @Test
    fun `isTypeEquivalent same name is true`() {
        assertTrue(isTypeEquivalent("com.example.Foo", "com.example.Foo"))
    }

    @Test
    fun `isTypeEquivalent ignores nullable marker`() {
        assertTrue(isTypeEquivalent("kotlin.String", "kotlin.String?"))
        assertTrue(isTypeEquivalent("kotlin.String?", "kotlin.String"))
        assertTrue(isTypeEquivalent("kotlin.String?", "kotlin.String?"))
    }

    @Test
    fun `isTypeEquivalent ignores nullable marker across kotlin-java pairs`() {
        assertTrue(isTypeEquivalent("java.lang.String", "kotlin.String?"))
        assertTrue(isTypeEquivalent("kotlin.String?", "java.lang.String"))
    }

    // --- isSupertypeOf Object/Any short-circuit ---

    @Test
    fun `isSupertypeOf short-circuits for java lang Object with empty hierarchy`() {
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("java.lang.Object", "com.example.Anything"))
    }

    @Test
    fun `isSupertypeOf short-circuits for kotlin Any with empty hierarchy`() {
        val ast = astWithHierarchy()
        assertTrue(ast.isSupertypeOf("kotlin.Any", "com.example.Anything"))
    }
    @Test
    fun `isSupertypeOf returns true for direct subtype`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("com.example.Animal"),
        )
        assertTrue(ast.isSupertypeOf("com.example.Animal", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf returns true for transitive subtype`() {
        val ast = astWithHierarchy(
            "com.example.Poodle" to listOf("com.example.Dog"),
            "com.example.Dog"    to listOf("com.example.Animal"),
        )
        assertTrue(ast.isSupertypeOf("com.example.Animal", "com.example.Poodle"))
    }

    @Test
    fun `isSupertypeOf returns false for unrelated type`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("com.example.Animal"),
        )
        assertFalse(ast.isSupertypeOf("com.example.Dog", "com.example.Animal"))
        assertFalse(ast.isSupertypeOf("com.example.Cat", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf handles kotlin-java equivalence on expected`() {
        val ast = astWithHierarchy(
            "com.example.Dog" to listOf("java.lang.Object"),
        )
        // kotlin.Any == java.lang.Object via short-circuit
        assertTrue(ast.isSupertypeOf("kotlin.Any", "com.example.Dog"))
    }

    @Test
    fun `isSupertypeOf returns false when hierarchy empty and types differ`() {
        val ast = astWithHierarchy()
        assertFalse(ast.isSupertypeOf("com.example.Foo", "com.example.Bar"))
    }

    @Test
    fun `isSupertypeOf handles kotlin-java equivalent actual`() {
        val ast = astWithHierarchy(
            "java.lang.String" to listOf("java.io.Serializable"),
        )
        // kotlin.String == java.lang.String, so upward walk finds java.io.Serializable
        assertTrue(ast.isSupertypeOf("java.io.Serializable", "kotlin.String"))
    }
}
