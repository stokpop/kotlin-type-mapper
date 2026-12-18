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
import nl.stokpop.typemapper.model.typeAnnotationsOf
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TypeAnnotationsOfTest {

    private val ast = TypedAst(
        sourceRoot = "",
        files = emptyList(),
        typeAnnotations = mapOf(
            "p.Outer.Inner" to listOf("p.A", "p.B"),
            "kotlin.collections.MutableList" to listOf("p.ListMarker"),
        ),
    )

    @Test
    fun `the annotations of a class in declaration order`() {
        assertEquals(listOf("p.A", "p.B"), ast.typeAnnotationsOf("p.Outer.Inner"))
    }

    @Test
    fun `a class is found under another spelling, with generics and the nullable marker stripped`() {
        assertEquals(listOf("p.A", "p.B"), ast.typeAnnotationsOf("p.Outer${'$'}Inner"))
        assertEquals(listOf("p.ListMarker"), ast.typeAnnotationsOf("java.util.List<kotlin.String>?"))
    }

    @Test
    fun `an unknown class has no annotations`() {
        assertEquals(emptyList<String>(), ast.typeAnnotationsOf("p.Unknown"))
    }
}
