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
import nl.stokpop.typemapper.model.TypeArgumentAst
import nl.stokpop.typemapper.model.TypeVariance
import nl.stokpop.typemapper.model.TypedAst
import nl.stokpop.typemapper.model.isSupertypeOf
import nl.stokpop.typemapper.model.matchesSig
import nl.stokpop.typemapper.model.matchesSigEquivalent
import nl.stokpop.typemapper.model.matchesSigPolymorphic
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.function.BiPredicate

/**
 * The three signature matchers (plain, equivalent and polymorphic) share their rules for the method name, the receiver and
 * the parameters. This pins the result of each matcher for a matrix of call sites and signatures, so that the shared code
 * cannot change what one of them accepts. Each row is a signature, each digit a call site: 1 matches, 0 does not.
 */
class SignatureMatcherEquivalenceTest {

    private fun typeOf(fqn: String, vararg arguments: String): TypeAst = TypeAst(
        fqName = fqn,
        simpleName = fqn.substringAfterLast('.'),
        typeArguments = arguments.map { TypeArgumentAst(TypeVariance.INVARIANT, typeOf(it)) },
    )

    private var nextLine = 1

    private fun call(callee: String, dispatch: TypeAst? = null, extension: TypeAst? = null, arguments: List<TypeAst> = emptyList()): CallSiteAst = CallSiteAst(
        calleeFqName = callee,
        dispatchReceiverType = dispatch,
        extensionReceiverType = extension,
        returnType = typeOf("kotlin.Unit"),
        argumentTypes = arguments,
        line = nextLine++,
        column = 1,
    )

    private val string: TypeAst = typeOf("kotlin.String")
    private val int: TypeAst = typeOf("kotlin.Int")

    /** In this order: the digits of every row. */
    private val calls: List<CallSiteAst> = listOf(
        call("kotlin.text.trim", extension = string),
        call("kotlin.collections.List.get", dispatch = typeOf("kotlin.collections.List", "kotlin.String"), arguments = listOf(int)),
        call("java.util.ArrayList.add", dispatch = typeOf("java.util.ArrayList", "kotlin.String"), arguments = listOf(string)),
        call("com.example.Dog.<init>", arguments = listOf(string)),
        call("java.lang.Integer.parseInt", arguments = listOf(string)),
        call("java.lang.String.valueOf", arguments = listOf(int)),
        call("com.example.Dog.eat", dispatch = typeOf("com.example.Dog")),
        call("com.example.Animal.sleep", dispatch = typeOf("com.example.Animal")),
        call("kotlin.text.format", extension = string, arguments = listOf(typeOf("kotlin.Array", "kotlin.String"))),
        call("java.io.PrintStream.println", dispatch = typeOf("java.io.PrintStream"), arguments = listOf(string)),
        call("com.example.Box.put", dispatch = typeOf("com.example.Box", "kotlin.String"), arguments = listOf(int, string)),
        call("kotlin.Int.plus", dispatch = int, arguments = listOf(int)),
    )

    private val signatures = listOf(
        "kotlin.String#trim()",
        "kotlin.String#_()",
        "kotlin.String#_(*)",
        "java.lang.String#trim()",
        "trim()",
        "_#_(*)",
        "java.util.Collection#add(_)",
        "java.util.ArrayList#add(kotlin.String)",
        "java.util.ArrayList#add(java.lang.String)",
        "java.util.List#get(int)",
        "kotlin.collections.List#get(kotlin.Int)",
        "com.example.Dog#<init>(kotlin.String)",
        "com.example.Dog#<init>(*)",
        "com.example.Dog#<init>()",
        "java.lang.Integer#parseInt(java.lang.String)",
        "java.lang.Integer#parseInt(kotlin.String)",
        "java.lang.String#valueOf(int)",
        "kotlin.String#format(java.lang.String[])",
        "com.example.Animal#eat()",
        "com.example.Animal#_(*)",
        "com.example.Dog#eat()",
        "com.example.Box#put(*)",
        "com.example.Box<kotlin.String>#put(kotlin.Int, kotlin.String)",
        "kotlin.Int#plus(kotlin.Int)",
        "java.lang.Object#toString()",
        "kotlin.Any#_(*)",
        "java.util.Collection#add(java.lang.String)",
        "java.util.Collection#_(*)",
        "com.example.Animal#_(kotlin.String)",
        "com.example.Animal#_(java.lang.String)",
    )

    private val ast = TypedAst(
        sourceRoot = "",
        files = listOf(FileAst(relativePath = "Use.kt", packageFqName = "com.example", declarations = emptyList(), calls = calls)),
        typeHierarchy = mapOf(
            "com.example.Dog" to listOf("com.example.Animal"),
            "java.util.ArrayList" to listOf("java.util.AbstractList", "kotlin.collections.List"),
            "kotlin.collections.List" to listOf("kotlin.collections.Collection"),
        ),
    )

    private val isSubtype = BiPredicate<String, String> { expected, actual -> ast.isSupertypeOf(expected, actual) }

    private fun matrix(matcher: (CallSiteAst, String) -> Boolean): List<String> =
        signatures.map { sig -> "$sig ${calls.joinToString("") { if (matcher(it, sig)) "1" else "0" }}" }

    @Test
    fun `matchesSig matches the pinned call sites`() {
        assertEquals(EXPECTED_PLAIN, matrix { call, sig -> call.matchesSig(sig) })
    }

    @Test
    fun `matchesSigEquivalent matches the pinned call sites`() {
        assertEquals(EXPECTED_EQUIVALENT, matrix { call, sig -> call.matchesSigEquivalent(sig) })
    }

    @Test
    fun `matchesSigPolymorphic matches the pinned call sites`() {
        assertEquals(EXPECTED_POLYMORPHIC, matrix { call, sig -> call.matchesSigPolymorphic(sig, isSubtype) })
    }

    private companion object {
        val EXPECTED_PLAIN = listOf(
            "kotlin.String#trim() 100000000000",
            "kotlin.String#_() 100000000000",
            "kotlin.String#_(*) 100000001000",
            "java.lang.String#trim() 000000000000",
            "trim() 100000000000",
            "_#_(*) 111111111111",
            "java.util.Collection#add(_) 000000000000",
            "java.util.ArrayList#add(kotlin.String) 001000000000",
            "java.util.ArrayList#add(java.lang.String) 000000000000",
            "java.util.List#get(int) 000000000000",
            "kotlin.collections.List#get(kotlin.Int) 010000000000",
            "com.example.Dog#<init>(kotlin.String) 000100000000",
            "com.example.Dog#<init>(*) 000100000000",
            "com.example.Dog#<init>() 000000000000",
            "java.lang.Integer#parseInt(java.lang.String) 000000000000",
            "java.lang.Integer#parseInt(kotlin.String) 000010000000",
            "java.lang.String#valueOf(int) 000000000000",
            "kotlin.String#format(java.lang.String[]) 000000000000",
            "com.example.Animal#eat() 000000000000",
            "com.example.Animal#_(*) 000000010000",
            "com.example.Dog#eat() 000000100000",
            "com.example.Box#put(*) 000000000010",
            "com.example.Box<kotlin.String>#put(kotlin.Int, kotlin.String) 000000000010",
            "kotlin.Int#plus(kotlin.Int) 000000000001",
            "java.lang.Object#toString() 000000000000",
            "kotlin.Any#_(*) 000000000000",
            "java.util.Collection#add(java.lang.String) 000000000000",
            "java.util.Collection#_(*) 000000000000",
            "com.example.Animal#_(kotlin.String) 000000000000",
            "com.example.Animal#_(java.lang.String) 000000000000",
        )

        val EXPECTED_EQUIVALENT = listOf(
            "kotlin.String#trim() 100000000000",
            "kotlin.String#_() 100000000000",
            "kotlin.String#_(*) 100001001000",
            "java.lang.String#trim() 100000000000",
            "trim() 100000000000",
            "_#_(*) 111111111111",
            "java.util.Collection#add(_) 000000000000",
            "java.util.ArrayList#add(kotlin.String) 001000000000",
            "java.util.ArrayList#add(java.lang.String) 001000000000",
            "java.util.List#get(int) 010000000000",
            "kotlin.collections.List#get(kotlin.Int) 010000000000",
            "com.example.Dog#<init>(kotlin.String) 000100000000",
            "com.example.Dog#<init>(*) 000100000000",
            "com.example.Dog#<init>() 000000000000",
            "java.lang.Integer#parseInt(java.lang.String) 000010000000",
            "java.lang.Integer#parseInt(kotlin.String) 000010000000",
            "java.lang.String#valueOf(int) 000001000000",
            "kotlin.String#format(java.lang.String[]) 000000001000",
            "com.example.Animal#eat() 000000000000",
            "com.example.Animal#_(*) 000000010000",
            "com.example.Dog#eat() 000000100000",
            "com.example.Box#put(*) 000000000010",
            "com.example.Box<kotlin.String>#put(kotlin.Int, kotlin.String) 000000000010",
            "kotlin.Int#plus(kotlin.Int) 000000000001",
            "java.lang.Object#toString() 000000000000",
            "kotlin.Any#_(*) 000000000000",
            "java.util.Collection#add(java.lang.String) 000000000000",
            "java.util.Collection#_(*) 000000000000",
            "com.example.Animal#_(kotlin.String) 000000000000",
            "com.example.Animal#_(java.lang.String) 000000000000",
        )

        val EXPECTED_POLYMORPHIC = listOf(
            "kotlin.String#trim() 100000000000",
            "kotlin.String#_() 100000000000",
            "kotlin.String#_(*) 100001001000",
            "java.lang.String#trim() 100000000000",
            "trim() 100000000000",
            "_#_(*) 111111111111",
            "java.util.Collection#add(_) 001000000000",
            "java.util.ArrayList#add(kotlin.String) 001000000000",
            "java.util.ArrayList#add(java.lang.String) 001000000000",
            "java.util.List#get(int) 010000000000",
            "kotlin.collections.List#get(kotlin.Int) 010000000000",
            "com.example.Dog#<init>(kotlin.String) 000100000000",
            "com.example.Dog#<init>(*) 000100000000",
            "com.example.Dog#<init>() 000000000000",
            "java.lang.Integer#parseInt(java.lang.String) 000010000000",
            "java.lang.Integer#parseInt(kotlin.String) 000010000000",
            "java.lang.String#valueOf(int) 000001000000",
            "kotlin.String#format(java.lang.String[]) 000000001000",
            "com.example.Animal#eat() 000000100000",
            "com.example.Animal#_(*) 000100110000",
            "com.example.Dog#eat() 000000100000",
            "com.example.Box#put(*) 000000000010",
            "com.example.Box<kotlin.String>#put(kotlin.Int, kotlin.String) 000000000010",
            "kotlin.Int#plus(kotlin.Int) 000000000001",
            "java.lang.Object#toString() 000000000000",
            "kotlin.Any#_(*) 111111111111",
            "java.util.Collection#add(java.lang.String) 001000000000",
            "java.util.Collection#_(*) 011000000000",
            "com.example.Animal#_(kotlin.String) 000100000000",
            "com.example.Animal#_(java.lang.String) 000100000000",
        )
    }
}
