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
package nl.stokpop.typemapper.cli

/** The classes that a list command covers: everything the analysis knows, or only the classes of the analysed sources. */
enum class Scope {
    ALL,
    SOURCES,
}

/**
 * Sets of annotations that mark a class as safe to share between threads, for the list commands. They are in the CLI and not
 * in the model, which stays neutral. The names are those of Error Prone, JSR-305 and JCIP.
 */
object AnnotationPresets {
    val IMMUTABLE = listOf(
        "net.jcip.annotations.Immutable",
        "javax.annotation.concurrent.Immutable",
        "com.google.errorprone.annotations.Immutable",
    )

    /** Includes the immutable annotations: an immutable class is thread safe by definition. */
    val THREAD_SAFE = IMMUTABLE + listOf(
        "net.jcip.annotations.ThreadSafe",
        "javax.annotation.concurrent.ThreadSafe",
        "com.google.errorprone.annotations.ThreadSafe",
    )
}
