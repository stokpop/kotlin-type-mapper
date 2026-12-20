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
import nl.stokpop.typemapper.model.TypeAst
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.callsMatching
import nl.stokpop.typemapper.model.callsMatchingPolymorphic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * The polymorphic query accepts a receiver that is a subtype of the signature's receiver, and then checks the method name
 * and the parameters like the plain query. One test per way a call can be accepted or rejected.
 */
class PolymorphicSignatureTest {

    private fun typeOf(fqn: String) = TypeAst(fqName = fqn, simpleName = fqn.substringAfterLast('.'))

    private var nextLine = 1

    private fun call(callee: String, receiver: String? = null, extension: String? = null, arguments: List<String> = emptyList()): CallSiteAst = CallSiteAst(
        calleeFqName = callee,
        dispatchReceiverType = receiver?.let { typeOf(it) },
        extensionReceiverType = extension?.let { typeOf(it) },
        returnType = typeOf("kotlin.Unit"),
        argumentTypes = arguments.map { typeOf(it) },
        line = nextLine++,
        column = 1,
    )

    private val ast = TypedAst(
        sourceRoot = "",
        files = listOf(
            FileAst(
                relativePath = "Use.kt",
                packageFqName = "com.example",
                declarations = emptyList(),
                calls = listOf(
                    call("com.example.Dog.bark", receiver = "com.example.Dog"),
                    call("com.example.Dog.eat", receiver = "com.example.Dog"),
                    call("com.example.Dog.eat", receiver = "com.example.Dog", arguments = listOf("kotlin.String")),
                    call("com.example.Dog.eat", receiver = "com.example.Dog", arguments = listOf("kotlin.Int")),
                    call("com.example.Dog.eat", receiver = "com.example.Dog", arguments = listOf("kotlin.String", "kotlin.Int")),
                    call("com.example.Animal.sleep", receiver = "com.example.Animal"),
                    call("com.example.Cat.eat", receiver = "com.example.Cat", arguments = listOf("kotlin.String")),
                    call("com.example.shout", extension = "com.example.Dog"),
                ),
            ),
        ),
        typeHierarchy = mapOf(
            "com.example.Dog" to listOf("com.example.Animal"),
            "com.example.Cat" to listOf("com.example.Animal"),
        ),
    )

    private fun matches(sig: String) = ast.callsMatchingPolymorphic(sig).map { "${it.calleeFqName}/${it.argumentTypes.size}" }.sorted()

    @Test
    fun `the receiver itself matches`() {
        assertEquals(listOf("com.example.Animal.sleep/0"), matches("com.example.Animal#sleep()"))
    }

    @Test
    fun `only the calls with the named method match`() {
        assertEquals(listOf("com.example.Dog.bark/0"), matches("com.example.Animal#bark()"))
    }

    @Test
    fun `any method name matches with an underscore`() {
        assertEquals(
            listOf(
                "com.example.Animal.sleep/0",
                "com.example.Cat.eat/1",
                "com.example.Dog.bark/0",
                "com.example.Dog.eat/0",
                "com.example.Dog.eat/1",
                "com.example.Dog.eat/1",
                "com.example.Dog.eat/2",
                "com.example.shout/0",
            ),
            matches("com.example.Animal#_(*)"),
        )
    }

    @Test
    fun `only the calls with the same number of parameters match`() {
        assertEquals(listOf("com.example.Cat.eat/1", "com.example.Dog.eat/1", "com.example.Dog.eat/1"), matches("com.example.Animal#eat(_)"))
        assertEquals(listOf("com.example.Dog.eat/0"), matches("com.example.Animal#eat()"))
        assertEquals(listOf("com.example.Dog.eat/2"), matches("com.example.Animal#eat(_, _)"))
    }

    @Test
    fun `only the calls with the same parameter types match`() {
        assertEquals(listOf("com.example.Cat.eat/1", "com.example.Dog.eat/1"), matches("com.example.Animal#eat(kotlin.String)"))
        assertEquals(listOf("com.example.Dog.eat/1"), matches("com.example.Animal#eat(kotlin.Int)"))
    }

    @Test
    fun `any parameters match with a star`() {
        assertEquals(
            listOf("com.example.Cat.eat/1", "com.example.Dog.eat/0", "com.example.Dog.eat/1", "com.example.Dog.eat/1", "com.example.Dog.eat/2"),
            matches("com.example.Animal#eat(*)"),
        )
    }

    @Test
    fun `a signature for one receiver does not match the calls on a sibling receiver`() {
        assertEquals(listOf("com.example.Cat.eat/1"), matches("com.example.Cat#eat(kotlin.String)"))
        assertEquals(listOf("com.example.Dog.bark/0"), matches("com.example.Dog#bark()"))
    }

    @Test
    fun `an extension receiver that is a subtype matches`() {
        assertEquals(listOf("com.example.shout/0"), matches("com.example.Animal#shout()"))
    }

    @Test
    fun `a signature without a receiver matches like the plain query`() {
        assertEquals(listOf("com.example.Dog.bark/0"), matches("bark()"))
        assertEquals(matches("bark()"), ast.callsMatching("bark()").map { "${it.calleeFqName}/${it.argumentTypes.size}" }.sorted())
    }
}
