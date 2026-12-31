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
import nl.stokpop.typemapper.analyzer.IsolatedEngine;

import java.lang.reflect.Method;
import java.util.Arrays;

/** Fails when the loader of the isolated engine can see a class of the application. Compiled for Java 8. */
public final class EngineIsolationSmoke {

    private EngineIsolationSmoke() {
    }

    public static void main(String[] args) throws Exception {
        try (IsolatedEngine engine = new IsolatedEngine()) {
            // internal in Kotlin, so its Java name carries the module name
            Method method = Arrays.stream(IsolatedEngine.class.getMethods())
                    .filter(candidate -> candidate.getName().startsWith("engineClassLoader"))
                    .findFirst()
                    .orElseThrow(IllegalStateException::new);
            ClassLoader loader = (ClassLoader) method.invoke(engine);
            try {
                loader.loadClass(EngineIsolationSmoke.class.getName());
                throw new AssertionError("the engine loader sees the application, its parent is " + loader.getParent());
            } catch (ClassNotFoundException expected) {
                System.out.println("isolated, parent " + loader.getParent());
            }
        }
    }
}
