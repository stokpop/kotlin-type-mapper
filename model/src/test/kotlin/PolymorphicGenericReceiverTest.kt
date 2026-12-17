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
import nl.stokpop.typemapper.model.CallSiteAst
import nl.stokpop.typemapper.model.FileAst
import nl.stokpop.typemapper.model.TypeArgumentAst
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.TypeVariance
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.callsMatchingPolymorphic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PolymorphicGenericReceiverTest {

    private fun box(argument: String) = TypeAst(
        fqName = "com.example.Box",
        simpleName = "Box",
        typeArguments = listOf(TypeArgumentAst(TypeVariance.INVARIANT, TypeAst(fqName = argument, simpleName = argument.substringAfterLast('.')))),
    )

    private fun sizeOn(receiver: TypeAst) = CallSiteAst(
        calleeFqName = "com.example.Box.size",
        dispatchReceiverType = receiver,
        returnType = TypeAst(fqName = "kotlin.Int", simpleName = "Int"),
        argumentTypes = emptyList(),
        line = 1,
        column = 1,
    )

    private val ast = TypedAst(
        sourceRoot = "",
        files = listOf(
            FileAst(
                relativePath = "Use.kt",
                packageFqName = "com.example",
                declarations = emptyList(),
                calls = listOf(sizeOn(box("kotlin.String")), sizeOn(box("kotlin.Int"))),
            ),
        ),
    )

    @Test
    fun `a receiver with type arguments in the signature only matches those type arguments`() {
        val matches = ast.callsMatchingPolymorphic("com.example.Box<kotlin.String>#size()")

        assertEquals(listOf("kotlin.String"), matches.map { it.dispatchReceiverType!!.typeArguments.single().type!!.fqName })
    }

    @Test
    fun `a receiver without type arguments in the signature still matches all of them`() {
        assertEquals(2, ast.callsMatchingPolymorphic("com.example.Box#size()").size)
    }
}
