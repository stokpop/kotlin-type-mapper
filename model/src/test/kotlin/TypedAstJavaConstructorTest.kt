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
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Java callers (PMD) build a TypedAst with the constructors of earlier versions; a new field must not remove them. */
class TypedAstJavaConstructorTest {

    @Test
    fun `the constructor of 0_8_0 with five parameters is still there for Java`() {
        val constructor = TypedAst::class.java.getConstructor(
            String::class.java, String::class.java, String::class.java, List::class.java, Map::class.java,
        )

        val ast = constructor.newInstance("2.0", "test", "/src", emptyList<Any>(), emptyMap<String, List<String>>())

        assertEquals("/src", ast.sourceRoot)
        assertEquals(emptyMap<String, List<String>>(), ast.typeAnnotations)
    }
}
