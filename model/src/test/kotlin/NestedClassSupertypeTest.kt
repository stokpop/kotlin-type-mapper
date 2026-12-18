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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A nested class is `p.Outer.Inner` in the AST and `p.Outer$Inner` for reflection; the hierarchy can have either. */
class NestedClassSupertypeTest {

    private fun astWith(vararg hierarchy: Pair<String, List<String>>) =
        TypedAst(sourceRoot = "", files = emptyList(), typeHierarchy = hierarchy.toMap())

    @Test
    fun `a nested class is a subtype under its dotted and its binary name`() {
        val dotted = astWith("p.Outer.Child" to listOf("p.Base"))
        val binary = astWith("p.Outer${'$'}Child" to listOf("p.Base"))

        listOf(dotted, binary).forEach { ast ->
            assertTrue(ast.isSupertypeOf("p.Base", "p.Outer.Child"))
            assertTrue(ast.isSupertypeOf("p.Base", "p.Outer${'$'}Child"))
        }
    }

    @Test
    fun `a nested class is found as a supertype under its dotted and its binary name`() {
        val ast = astWith("p.Leaf" to listOf("p.Outer.Inner"), "p.Outer${'$'}Inner" to listOf("p.Root"))

        assertTrue(ast.isSupertypeOf("p.Outer.Inner", "p.Leaf"))
        assertTrue(ast.isSupertypeOf("p.Outer${'$'}Inner", "p.Leaf"))
        assertTrue(ast.isSupertypeOf("p.Root", "p.Leaf"), "the walk continues from the nested class under the other spelling")
    }

    @Test
    fun `an unrelated nested class is still not a subtype`() {
        val ast = astWith("p.Outer.Child" to listOf("p.Base"))

        assertFalse(ast.isSupertypeOf("p.Other", "p.Outer${'$'}Child"))
        assertEquals(false, ast.isSupertypeOf("p.Base", "p.Outer${'$'}Missing"))
    }
}
