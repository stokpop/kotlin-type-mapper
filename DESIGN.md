# kotlin-type-mapper design notes

## 1. Type hierarchy: seeds and BFS traversal

### What "seeding" means

The type hierarchy cannot be pre-built for the entire JVM - there are thousands of classes.
Instead, it is built lazily from **seed types**: the set of raw type FQNs that appear in the
source code being analysed. The hierarchy builder then follows superclasses and interfaces
transitively from those seeds via reflection, recording each `type -> direct-supertypes` pair
in a map.

A type that is never seeded has **no entry** in the hierarchy map. BFS traversal from that
type finds nothing, so `typeIs('java.util.Collection')` on an unseeded `List` return type
would silently return `false` even though `List` is a subtype of `Collection`.

### What gets seeded (`KotlinAnalyzer.kt`)

Every distinct raw type FQN found in the following positions is added to `seedTypes`:

| Source | Field |
|--------|-------|
| Call site | `dispatchReceiverType` - the object a method is called on |
| Call site | `extensionReceiverType` - the receiver of an extension function call |
| Declaration (class-like) | `fqName` - the declared class/interface/object itself |
| Declaration (function) | `returnType` - the function's return type |
| Declaration (property/variable) | `type` - the declared property type |
| Declaration (parameter) | `parameters[].type` - each parameter type |

"Raw" means: nullable marker (`?`) and generic arguments (`<...>`) are stripped first via
`rawTypeName()` before adding to the seed set.

### BFS traversal (`ReflectionTypeHierarchy.kt -> buildTypeHierarchy`)

Starting from the seed set, each type is loaded via `ClassLoader.loadClass()` using the
Java class name (resolved via `kotlinFqnToJavaName`). The direct superclass and all
implemented interfaces are recorded as direct supertypes for that type (mapped back to Kotlin
FQNs via `javaNameToKotlinFqn`), and then themselves queued for processing. Types that
cannot be loaded (missing deps) are silently skipped.

```
seed: kotlin.collections.List
  -> load java.util.List
  -> supertype: java.util.Collection  -> javaNameToKotlinFqn -> kotlin.collections.Collection
  -> supertype: java.lang.Iterable    -> javaNameToKotlinFqn -> kotlin.collections.Iterable
  -> supertype: java.util.RandomAccess (no Kotlin equivalent -> kept as-is)
  -> queue kotlin.collections.Collection, kotlin.collections.Iterable, ...
```

### Java<->Kotlin name equivalence

Kotlin maps several Java standard-library types to its own aliases (e.g. `java.util.List` <->
`kotlin.collections.List`). Both names refer to the same class at runtime. The
`javaToKotlinName` / `kotlinToJavaName` maps handle these equivalences in:

- `javaNameToKotlinFqn`: converts reflection-produced Java names to Kotlin FQNs when storing
  supertypes in the hierarchy map.
- `kotlinFqnToJavaName`: converts Kotlin FQNs back to Java binary names before loading via
  `ClassLoader`.
- `isTypeEquivalent` (in `pmd-kotlin`): checks whether two FQNs refer to the same type,
  accepting both Java and Kotlin names for the expected type.

The eight Java primitives are in the map too (`int` <-> `kotlin.Int`, `long`, `short`, `byte`, `char`,
`boolean`, `float`, `double`), so a signature written like in Java, `java.lang.Integer#toString(int)`, matches a call
that the AST records as `toString(kotlin.Int)`; `kotlin.Int` keeps working. The boxed types are deliberately not
mapped: a Java `Integer` parameter is recorded as `kotlin.Int` as well, so `java.lang.Integer` would be equivalent
to `int`, which is wider than in Java, and `Int?` is already treated like `Int` because the nullable marker is
stripped. To match a boxed type, write `kotlin.Int`. Not mapped: `void` (`kotlin.Unit`) and primitive arrays
(`int[]` and `kotlin.IntArray`).

### Nested class names: dotted and `$`

A nested class has two spellings. The canonical name uses a dot (`java.util.Map.Entry`), as in source code and in the AST.
The binary name, the one in the class file and from reflection (`Class.getName()`), uses a `$` (`java.util.Map$Entry`).
The hierarchy data comes from reflection, so it can hold the `$` form. `typeEquivalents` returns both spellings of a name,
so a class is found under either.

`typeNamesEquivalent` does not normalize the `$` of a Kotlin name: `kotlin.collections.Map$Entry` is not a real binary
name (at runtime it is `java.util.Map$Entry`), and the dotted form is the one that is used. The check for read-only types
below does treat `$` as a dot, so the `$` form cannot slip past it.

### Mutable and read-only collection types

A Kotlin Mutable type (`kotlin.collections.MutableList`) maps to the same Java type as the read-only one (`java.util.List`).
For a signature such as `kotlin.collections.MutableCollection#add(_)` this is wanted: it must match an `ArrayList`
receiver, like the Java signature does. `typeAccepts` therefore lets a Mutable expected type accept every type that shares
a Java or Kotlin equivalent name with it.

That also made a read-only type match, because `kotlin.collections.List` and `kotlin.collections.MutableList` share
`java.util.List`. `isSupertypeOf` therefore returns false when the expected type is a Mutable type and the actual type
itself is a read-only Kotlin collection type (`List`, `Set`, `Map`, `Map.Entry`, `Collection`, `Iterable`, `Iterator`,
`ListIterator`). Only the type itself is checked, not its supertypes: the hierarchy data names the supertypes of
`ArrayList` with the read-only Kotlin names (`kotlin.collections.List`), and those must keep matching. The limit: a class
that implements a read-only type has the same supertype name and still matches a Mutable type.

To match a method on both read-only and mutable collections, write the Java type: `java.util.Collection#isEmpty()` matches
a `List`, a `MutableList`, an `ArrayList`, a `Collection` and a `MutableCollection`.

### `rawTypeName` helper

Strips trailing `?` (nullable marker) and generic parameters before `<`, giving the raw FQN
used as a map key:

| Input | Output |
|-------|--------|
| `kotlin.collections.List<String>?` | `kotlin.collections.List` |
| `kotlin.collections.List?` | `kotlin.collections.List` |
| `kotlin.collections.List<String>` | `kotlin.collections.List` |
| `kotlin.String` | `kotlin.String` |

Without stripping `?`, `typeHierarchy["kotlin.collections.List?"]` would be `null` and BFS
would find no supertypes for nullable types.

### Annotations of referenced classes (`typeAnnotations`)

The same seeds and the same walk over superclasses and interfaces also produce `typeAnnotations`: class FQN to
the FQNs of its annotations, so a rule can ask whether the class behind a type is annotated, for example with
`@ThreadSafe`. Only classes with an annotation get an entry. `kotlin.Metadata` and meta-annotations
(`java.lang.annotation.*`, `kotlin.annotation.*`) and `jdk.internal.*` are left out, because they say nothing about a class.

For classes from jars the annotations are read from the class files with the ASM reader that the Kotlin compiler bundles
(`org.jetbrains.org.objectweb.asm`), not by reflection, because reflection does not see `CLASS` retention, for example
`javax.annotation.concurrent.ThreadSafe` of JSR-305. The annotation classes are not loaded, so an annotation whose class is
missing is listed by name. The order is the visible annotations first, then the invisible ones.

Classes in the analysed sources get the annotations the source declares on them (`mergeSourceAnnotations`), because
those classes are often not compiled yet. For such a class the source decides: an older compiled copy on the classpath
does not add annotations that the source no longer has. An annotation whose class is not on the classpath is dropped by the compiler and
is not listed there.

### List queries and the scope

`typesWithAnyAnnotation`, `supertypesOf` and `knownSubtypesOf` list classes, for the CLI and for rules that need a list and
not a yes or no. The candidates are the classes that `typeAnnotations` and `typeHierarchy` know and the classes declared in
the analysed sources (`sourcesOnly` limits them to the last). Each candidate is checked with the lookups below, so the lists
and the lookups cannot disagree. `knownSubtypesOf` covers every type in the hierarchy, also from jars, where `implementorsOf`
returns the declarations in the sources. The CLI is experimental: its commands and output can change in a new release,
the library API is the stable surface.

### Decision: two lookups, the class itself and the class with its supertypes

`typeHasAnnotation` and `typeHasAnyAnnotation` look at the annotations of the class itself. This is how the class file
and Java work: a class-level annotation is not inherited, so a subclass of a `@ThreadSafe` class does not carry
`@ThreadSafe`, and an annotation on an interface is never inherited by an implementing class. Only an annotation type that
is meta-annotated `@Inherited` shows up on subclasses, and only from superclasses; the class file of the subclass does not
store it, the runtime adds it. JSR-305 `ThreadSafe` and `Immutable` are not `@Inherited` and have `CLASS` retention
(checked in jsr305 3.0.2). The Error Prone `@Immutable` and `@ThreadSafe` are `@Inherited` with `RUNTIME` retention
(checked in error_prone_annotations 2.48.0). ktm does not model `@Inherited`, because that needs the meta-annotations of
every annotation class.

`typeOrSupertypeHasAnnotation` and `typeOrSupertypeHasAnyAnnotation` also look at all supertypes, superclasses and
interfaces, transitively. This is deliberately broader than `@Inherited`. The use is a rule that skips a check when a
class is declared safe (`@ThreadSafe`, `@Immutable`): a subclass or an implementation of an annotated class is then not
reported, which avoids false positives. A rule that must know whether the annotation is on exactly this class uses
`typeHasAnnotation`.

## 4. Analysis engine

### K1 analysis API

The engine uses the **K1 analysis API** (`KotlinCoreEnvironment`, `TopDownAnalyzerFacadeForJVM`,
`CliBindingTrace`), the programmatic compiler internals from `kotlin-compiler-embeddable`. The project
itself compiles with Kotlin 2.x (K2 compiler), but the analysis pipeline invoked at runtime is K1.

The K1 API is marked `@K1Deprecation` in `kotlin-compiler-embeddable` 2.x. Since Kotlin 2.4.20 its use is an
opt-in error, so the `:engine` module opts in to `K1Deprecation`, `CoreEnvironmentDeprecation`, `MessageCollectorAccess`
and `ExperimentalCompilerApi` (`engine/build.gradle.kts`). The engine is built and tested against Kotlin 2.4.21 (PMD's
`pmd-kotlin` tests, a `pmd check` run and the IntelliJ platform smoke test gave the same results as on 2.4.10). Later
Kotlin versions can remove more of the K1 API, so each Kotlin update has to be tried against the engine tests and the
licence inventory. The K2 Analysis API
(`KaSession` / `analyze {}`) is a different programming model; it can replace this engine because the
public API does not expose it (see below). The model (`TypedAst`, `TypeHierarchy`, `SignatureMatcher`,
the queries) is independent of the engine, and a replacement engine must produce the same `TypedAst`
for the same input: the tests and a reference corpus act as the conformance suite.

### Embedded engine

The engine lives in its own module, `:engine` (package `nl.stokpop.typemapper.engine`), which is built
as one shaded jar (engine, model, Kotlin standard library, compiler and its libraries, about 42 MB after leaving out the parts K1 never uses).
The published `:analyzer` artifact does not depend on any of it. It stores the entries of the shaded jar under the
prefix `ktm-engine/` and depends only on the model, the Kotlin standard library and
kotlinx.serialization. The helpers that expose compiler types (`extractDeclarations`,
`extractCallSites`, `extractUnresolvedReferences`, `toTypeAst`, `toFqString`) belong to the engine and are
not public API of the analyzer.

Reason: a consumer that has the compiler, scripting and coroutines jars on one flat classpath next to a
host platform gets the host's classes shadowed (PMD-Intellij issue 346: `limitedParallelism`,
`KotlinFileType`, `isNonScript`). The compiler relocates `com.intellij`, but not `org.jetbrains.kotlin.idea`,
the scripting classes or coroutines. The engine's entries sit under `ktm-engine/` in the analyzer jar, where their paths do not match their packages, so
nothing of the engine is visible to the consumer. (An earlier design embedded the shaded engine as a nested jar and
extracted it to a cache directory; that needed owner checks, digests, locks and sweeps, and each review found
another flaw in them. Loading in place needs none of it.)

Execution (`EngineAccess`):

1. If `typemapper.isolated=true`, or the engine entry class is not visible to the analyzer's own
   classloader, the analysis is isolated (`IsolatedEngine`).
2. Otherwise it runs in-process (the command-line tool, engine tests).

Isolated execution:

- `EmbeddedEngine.engineUrl()` finds the directory URL of the entries through the marker resource
  `ktm-engine/engine.marker`, so it works for a jar (`jar:file:...!/ktm-engine/`) and for a directory of build output.
  `IsolatedEngine` loads the engine with a `URLClassLoader` on that URL. Measured with the same engine: output
  byte-identical to loading a plain jar file, and no measurable difference in time.
- One thing on disk remains, because the compiler reads it by path: the plain Kotlin standard library
  (`ktm-support/stdlib.jar`) that the analysed code sees. (Kotlin 2.4.10 also needed a small jar with the compiler's
  `META-INF/extensions/*.xml` descriptors, because it looked for them in the jar its classes come from, which is not a
  jar root when they are loaded in place. Kotlin 2.4.20 and later read their extensions from
  `FrontendConfigurationKeys.EXTENSIONS_STORAGE`, which the engine sets to an empty storage because no compiler plugins
  are used, so that jar and the `pluginRoot` arguments were removed.) The file is copied to a directory from
  `Files.createTempDirectory` (random name, `rwx------` on POSIX) when the engine is first used and deleted by
  `IsolatedEngine.close()`. It is data for the compiler, not code that runs, and the directory is private to one
  engine, so there is no shared cache and no need for ownership checks, digests, locks or sweeps. If the temp
  directory is not writable the analysis fails with an `IllegalStateException` that names `java.io.tmpdir` and
  `typemapper.engine.classpath`; an explicit engine jar needs no files.
- Known leftovers: a process that dies before it closes its engine leaves about 2 MB in the temp directory, and on
  Windows a file the compiler still has open cannot be deleted by `close()` (an open file descriptor remains after the
  classloader is closed, measured on Linux; the holder is not identified). There is no sweep for either.
- Engine lifecycle: one isolated engine per process, created by the first analysis and shared by all callers.
  Analyses run concurrently under a read lock. `KotlinTypeMapper.shutdown()` takes the write lock, so it waits
  for running analyses, releases the engine classloader and deletes the support files of the shared engine. The loaders of all embedded engines on one jar read through the JDK's shared, cached `JarFile` of the analyzer jar, and closing one loader closes that file for all of them and cuts the streams they hold (reproduced on JDK 25, Copilot review of PR 45). So the loader of an embedded engine is closed only when it is the last engine on that jar (a count per jar URL); the others are dropped. That also releases the jar at the end: a jar that stays cached is read stale when it is replaced at the same path, and Windows cannot delete it. `PackagedJarReleaseTest` checks the open handles of a hosted copy of the jar (Linux only, through `/proc`). An engine that is never closed keeps the jar cached. A loader over explicit jars has its own `JarFile` and is always closed. An
  `IsolatedEngine` you created yourself is not affected and releases its own files in `close()`; it can be used
  again afterwards. A later analysis after `shutdown()` creates a new engine. A JVM shutdown hook closes the shared
  engine on exit; `shutdown()` removes the hook again so that it does not keep a host's classloader alive, which is
  why an IDE plugin should call `shutdown()` when it unloads. `shutdown()` must not be called from inside an
  analysis (the lock is not upgradable). Not done: closing an idle engine after a timeout.
- The analysed code sees `stdlib.jar` as its standard library, not the engine (review of PR 40). Otherwise the
  engine would be the analysis classpath, and a project could resolve the bundled compiler, coroutines and
  serialization classes, ahead of its own versions. The engine takes the path as an explicit `stdlib`
  argument of `EngineEntry`; an empty string keeps the old rule (the jar the engine runs from:
  in-process, tests, the CLI, an explicit `typemapper.engine.classpath`).
- Tools see the jar: it holds about 34,000 class entries at paths that do not match their packages. The JetBrains
  Plugin Verifier walks every `.class` entry of every jar but verifies only the jars that contain classes referenced
  from `plugin.xml` and ignores bundled library jars (checked in its source, not run). The engine's
  `META-INF/maven` metadata is left out of the jar so that scanners do not attribute the bundled annotations library to
  the analyzer; the embedded entries stay visible to scanners that look for known classes. Not tested: the Plugin
  Verifier, SCA tools, and a host that loads the analyzer through a nested or shaded loader whose URLs `URLClassLoader`
  cannot resolve (use `typemapper.engine.classpath` there).
- Both modes call `EngineEntry` reflectively; its signatures use JDK types only. The result crosses the
  boundary as a JSON string (`TypedAstJson`) and is parsed with the caller's model classes. JDK
  exceptions of the analysis are rethrown as they are, other failures are wrapped.

How it is tested:

- The normal `:analyzer` tests run like a consumer, without the engine on the classpath, and assert that
  no compiler, scripting, coroutines or `com.intellij` class is visible (`ConsumerClasspathTest`).
- A suite on the packaged jar (`packagedJarTest`) runs like a consumer with only `analyzer-<version>.jar` on the
  classpath: the engine loads from `jar:...!/ktm-engine/`, its classes are not visible, and the jar holds engine
  entries only under the prefix.
- A second suite (`engineOnClasspathTest`) has the engine on the classpath: it compares in-process and
  isolated JSON byte for byte, and simulates a host that provides its own
  `org.jetbrains.kotlin.idea.KotlinFileType` (a stub compiled in the test, resolved parent-first). The
  in-process engine fails there with the `ClassCastException` of issue 346; the isolated one produces
  identical output.
- The command-line tool's output equals the output of the previous single-module build, byte for byte, on
  three real code bases (ktm itself without the files added by the split, resilience4j, memory-check),
  in-process and isolated.

Limits and not verified:

- No test in a real IDE yet.
- The JSON hop and the second copy of the engine in memory cost time and heap; not measured on large
  projects.
- The analyzer jar is about 44 MB (the engine's entries stored under a prefix, plus the standard library for the
  analysed code). The engine leaves out the compiler's code generation, K2 frontend and JS, Wasm and Native backends
  (`fir`, `backend`, `ir`, `psi2ir`, `js`, `wasm`, `konan`), which saves about 25 MB. The list is explicit on purpose:
  pruning by the classes one run loaded broke other inputs. Measured while the engine jar itself was the analysed code's
  standard library: dropping even `kotlin/TypeAliasesKt` made `IllegalArgumentException(...)` resolve to `java.lang`
  instead of `kotlin`. The embedded engine now analyses against the plain `stdlib.jar`, but the in-process mode (the CLI,
  tests) still uses the jar the engine runs from: a CLI jar built without `kotlin/TypeAliasesKt` resolves the same
  fixture to `java.lang` (measured), so nothing outside the listed packages is pruned. `PackagedCliTest` runs the built
  CLI jar on that fixture, with an explicit empty classpath, and checks that the pruned packages are absent. `EngineJarContentTest`
  pins the list. A K2 engine needs `fir` again.
- The jars also leave out two bundled libraries that the IntelliJ platform code in the compiler jar carries and the analysis
  never reaches. They are libraries and not compiler parts, on the same explicit list:
  - The OpenTelemetry API (75 classes under `org/jetbrains/kotlin/io/opentelemetry/`, version 1.41.0, two advisories), the
    platform's tracing API. No class of `kotlin-compiler-embeddable` 2.4.21 references it (scanned).
  - lz4-java (57 classes under `org/jetbrains/kotlin/net/jpountz/`, version 1.7.1, eight advisories), with its native
    libraries for Linux and Windows. One class references it, IntelliJ's `CompressionUtil`, and only three platform classes
    use that one: `CompressedAppendableFile`, `PersistentMapWal` and `PersistentMapWalPlayer`, the compression of its persistent
    maps. No Kotlin compiler class outside `com/intellij/util/io` uses them. The K1 analysis keeps no persistent cache;
    Kotlin's incremental compilation caches are a different mechanism and not in this jar. Those four classes stay in the
    jar with a reference to a class that is not there; they are never loaded.
  An analysis of the engine's own sources through the CLI loaded 10,133 classes, none of them from these libraries or
  from the platform classes above. If a later Kotlin version uses one of them, the engine fails with a
  `NoClassDefFoundError` when the class is first used, and its entry and inventory entry come back.
- After an analysis the engine may leave non-daemon threads of the compiler's application layer alive;
  callers that rely on the JVM ending on its own must call `System.exit`. Not measured for the K1 engine.

## 5. TypeAst: structured type representation

### Motivation

Prior to schema v2.0, all type fields were plain `String` values (e.g. `"kotlin.collections.List<kotlin.String>?"`).
This made it impossible to programmatically distinguish:
- Resolved from unresolved types
- Nullable from non-nullable types (without string parsing)
- Individual type arguments

The `TypeAst` data class replaces all `String` type fields, carrying structured metadata alongside
the FQN.

### Error type detection and name extraction

When K1 cannot resolve a type reference (missing classpath dependency), it produces an
**error type** whose `declarationDescriptor` is a special error descriptor (`ErrorUtils.isError()`
returns `true`). The type constructor's `toString()` varies by Kotlin version:

| Format | Example |
|--------|---------|
| `[Error type: Unresolved type for HttpClient` | K2 embeddable 2.x |
| `[ERROR : HttpClient]` | K1 classic |

`TypeRenderer.extractErrorTypeName()` parses both formats to extract the simple name.

### FQN reconstruction from imports

When only a simple name is available (e.g. `HttpClient`), the renderer attempts to reconstruct
the fully-qualified name by checking the file's import list. If `import org.apache.http.client.HttpClient`
is present, the `fqName` is set to `org.apache.http.client.HttpClient`. Otherwise, the simple name
is used as-is.

### Variance modelling

Kotlin type projections (`out T`, `in T`, `*`) are represented via `TypeArgumentAst.variance`:

| Kotlin syntax | TypeVariance | type |
|---|---|---|
| `List<String>` | `INVARIANT` | `TypeAst("kotlin.String", ...)` |
| `List<out Animal>` | `OUT` | `TypeAst("Animal", ...)` |
| `MutableList<in String>` | `IN` | `TypeAst("kotlin.String", ...)` |
| `List<*>` | `STAR` | `null` |

### Backwards compatibility

`TypeAst.toString()` is overridden to return `toFqString()`, which renders the same string
format as the pre-v2.0 `String` fields. This means string interpolation (`"$returnType"`) and
logging continue to work transparently. The query layer (`SignatureMatcher`, `CallQueries`)
internally calls `.toFqString()` or `.fqName` when comparing against pattern strings.

## 6. Declarations: what is written and what is implied

ktm delivers type information that the syntax tree does not have: resolved types, type hierarchies, the annotations of referenced classes, call sites and the types of what is declared. A declaration in the AST (`DeclarationAst`) stands for something that is written in the source and has a position, where a rule can report. What the compiler adds on its own is not a declaration, and facts that are not about types (default values, visibility, modality) are not delivered: the syntax tree of PMD has the ones that are written.

### Explicit declarations

These are emitted, with their types: functions, properties (also the `val` and `var` parameters of a primary constructor), classes of every kind, enum entries, companion objects, typealiases, variables, lambda parameters that are named in the source, and constructors. A `CONSTRUCTOR` is emitted for every constructor that is written, the primary one (`class Foo(name: String)`) and the secondary ones (`constructor(a: Int)`), with all its parameters. A primary constructor parameter that is no property is only visible there: it has no `PROPERTY` declaration.

### Implicit members are not declarations

Not emitted, because nothing in the source stands for them: the default constructor of a class without `(...)`, the members that the compiler generates for a data class (`copy`, `componentN`, `equals`, `hashCode`, `toString`), `values()` and `valueOf()` of an enum, property getters and setters that are not written, and the implicit lambda parameter `it`. They would need a made-up position, and a rule could report only at that position or at another declaration.

This is the same model as in PMD's Java AST: it has a node for a constructor that is written (`ASTConstructorDeclaration`, and the compact constructor of a record) and none for the default constructor. The Java rules that need to know whether a class has a default constructor look for the absence of a written one: `InvalidJavaBean` counts them, `AtLeastOneConstructor` flags a class that has none, `UnnecessaryConstructor` flags a sole constructor that does what the default one does. PMD's Java symbol layer does hold the default constructor, as a member inserted by the compiler (`ImplicitMemberSymbols.defaultCtor`), but for the type system: it resolves a constructor call, not a declaration rule.

### How to deal with an implicit member in a rule

1. **Syntax first.** Whether a class has a written primary constructor, secondary constructors or none is visible in the PMD Kotlin syntax tree. "No written constructor" means that the default one exists, except for an `expect class`: there the actual class decides which constructors exist. This needs no help from ktm.
2. **A call site, when the implicit member is used.** The constructor call `Plain()` is a call site with the callee `com.example.Plain.<init>`, and a call of a generated member such as `Point(1, 2).copy()` is a call site with `com.example.Point.copy`. The queries `constructorCallsOf` and `callsMatching` find them.
3. **A type, when a rule needs one.** If a rule needs a type that the source implies, ktm can deliver it as a type on an existing declaration. Facts that are not types, such as whether a parameter has a default, are not added: the syntax tree has the written ones.

A new declaration kind for an implicit member is only justified when it has a real position in the source and a rule can report there. Today no implicit member has one.
