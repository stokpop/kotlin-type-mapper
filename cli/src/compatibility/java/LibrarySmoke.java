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
import nl.stokpop.typemapper.analyzer.KotlinTypeMapper;
import nl.stokpop.typemapper.model.TypedAst;
import nl.stokpop.typemapper.model.TypedAstJson;

import java.io.File;
import java.nio.file.Paths;
import java.util.Collections;

/** Analyses one file through the library, the way an application such as PMD does. Compiled for Java 8. */
public final class LibrarySmoke {

    private LibrarySmoke() {
    }

    public static void main(String[] args) {
        TypedAst ast = KotlinTypeMapper.fromPaths(
                Collections.singletonList(Paths.get(args[0])), Collections.singletonList(Paths.get(args[1])));
        TypedAstJson.INSTANCE.save(ast, new File(args[2]));
    }
}
