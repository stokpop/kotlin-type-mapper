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

## 4. Analysis engine

### K1 analysis API

The engine uses the **K1 analysis API** (`KotlinCoreEnvironment`, `TopDownAnalyzerFacadeForJVM`,
`CliBindingTrace`), the programmatic compiler internals from `kotlin-compiler-embeddable`. The project
itself compiles with Kotlin 2.x (K2 compiler), but the analysis pipeline invoked at runtime is K1.

The K1 API is marked `@K1Deprecation` in `kotlin-compiler-embeddable` 2.x. Kotlin 2.4.20 already turns
its use into an opt-in error, so the Kotlin version is pinned to 2.4.10. The K2 Analysis API
(`KaSession` / `analyze {}`) is a different programming model; it can replace this engine because the
public API does not expose it (see below). The model (`TypedAst`, `TypeHierarchy`, `SignatureMatcher`,
the queries) is independent of the engine, and a replacement engine must produce the same `TypedAst`
for the same input: the tests and a reference corpus act as the conformance suite.

### Embedded engine

The engine lives in its own module, `:engine` (package `nl.stokpop.typemapper.engine`), which is built
as one shaded jar (engine, model, Kotlin standard library, compiler and its libraries, about 67 MB).
The published `:analyzer` artifact does not depend on any of it. It embeds the shaded jar as the resource
`ktm-engine/engine.jar` and depends only on the model, the Kotlin standard library and
kotlinx.serialization. The helpers that expose compiler types (`extractDeclarations`,
`extractCallSites`, `extractUnresolvedReferences`, `toTypeAst`, `toFqString`) belong to the engine and are
not public API of the analyzer.

Reason: a consumer that has the compiler, scripting and coroutines jars on one flat classpath next to a
host platform gets the host's classes shadowed (PMD-Intellij issue 346: `limitedParallelism`,
`KotlinFileType`, `isNonScript`). The compiler relocates `com.intellij`, but not `org.jetbrains.kotlin.idea`,
the scripting classes or coroutines. A nested jar is only bytes to the host's classloader, so nothing of
the engine is visible to the consumer.

Execution (`EngineAccess`):

1. If `typemapper.isolated=true`, or the engine entry class is not visible to the analyzer's own
   classloader, the analysis is isolated (`IsolatedEngine`).
2. Otherwise it runs in-process (the command-line tool, engine tests).

Isolated execution:

- `EmbeddedEngine` computes the SHA-256 of the embedded resource and uses
  `<cache>/<first 16 hex>/engine.jar`, next to the plain Kotlin standard library as `stdlib.jar` (a second embedded
  resource, verified by its own SHA-256). The cache is `<java.io.tmpdir>/kotlin-type-mapper-engine-<user>` or
  `-Dtypemapper.engine.cache`. Extraction removes cached engines of other versions older than 7 days (only directories named like an engine hash that pass the safety checks) and orphaned private directories older than a day, but never a directory that is in use: every engine holds a shared lock on `in-use.lock` in its directory while it exists, and a sweep must take that lock exclusively first. The operating system releases the lock when a process dies. Not covered: a lock that cannot be taken falls back to a private copy, and the window between a sweep's check and its delete is tiny but not closed. A different engine location can be given with
  `-Dtypemapper.engine.classpath`.
- The extracted jar is executed with the caller's privileges, so a shared, predictable cache must not be
  trusted (review of PR 40). Where the file system has POSIX permissions both cache directories must be
  owned by the current user (compared with the owner of a file the process just created, not by name),
  must not be writable by group or others and must not be symbolic links; new directories are created
  `rwx------`. Elsewhere (Windows) ownership of a shared directory cannot be checked, so there is no shared cache by default: each process extracts a private copy. A cached jar is used only
  when its full SHA-256 equals the embedded one, which also rejects a partial or foreign file. A jar is
  written to a temporary file in its own directory and renamed into place (`ATOMIC_MOVE`; a plain rename
  in the same directory if that is unsupported), so a partial jar never has the final name, and an
  existing jar is never overwritten. If the cache is unsafe or its jar is invalid, the engine is extracted
  to a fresh private temp directory (`ktm-engine-private-<random>`). The owner probe is created inside the directory
  being checked, so a configured cache works even when the temp directory is read-only. If nothing is
  writable the analysis fails with an `IllegalStateException` that names `typemapper.engine.cache` and
  `typemapper.engine.classpath` (the latter needs no extraction at all).
- Engine lifecycle: one isolated engine per process, created by the first analysis and shared by all callers.
  Analyses run concurrently under a read lock. `KotlinTypeMapper.shutdown()` takes the write lock, so it waits
  for running analyses, closes the engine classloader (this releases the jar and the compiler's memory) and
  then deletes the private copy that engine owns (an `IsolatedEngine` you created yourself releases only its own copy, in `close()`, and is not reusable afterwards); a later analysis creates a new engine. Closing the classloader does not close every handle on the engine jar (an open file descriptor remains, measured on Linux; the holder is not identified), which blocks deleting it on Windows. Deletion is attempted once, without forcing a garbage collection; a jar that is still locked is left for the orphan sweep after a day. A shared cache jar is
  never deleted by a running process. A JVM shutdown hook does the same on exit; `shutdown()` removes the
  hook again so that it does not keep a host's classloader alive, which is why an IDE plugin should call
  `shutdown()` when it unloads. A failed extraction or load is not remembered; the next call retries.
  `shutdown()` must not be called from inside an analysis (the lock is not upgradable). Not done: closing
  an idle engine after a timeout, and loading the jar from verified bytes instead of a file.
- Not covered by tests: the owner check (it needs a second user), and file systems without atomic rename.
  The digest check is what keeps a partial or replaced file from being loaded there. A hostile process
  running as the same user, or as root, is out of scope.
- The analysed code sees `stdlib.jar` as its standard library, not the engine jar (review of PR 40). Without it the
  shaded engine jar would be the analysis classpath, and a project could resolve the bundled compiler, coroutines and
  serialization classes, ahead of its own versions. The engine takes the root as an explicit `stdlib` argument of
  `EngineEntry`; an empty string keeps the old rule (the jar the engine runs from: in-process, tests, the CLI). An
  `IsolatedEngine` over a single engine jar uses a `stdlib.jar` next to it if there is one; a custom
  `typemapper.engine.classpath` without one keeps the engine jar as the root. Measured on five source trees: the output
  differs from the old behaviour only where the project referenced classes bundled in the engine that are not on its own
  classpath (they are now unresolved, as in 0.8.0).
- `IsolatedEngine` loads the jar with a `URLClassLoader` whose only parent is
  `ClassLoader.getPlatformClassLoader()`, so a host's classes are never delegated to.
- Both modes call `EngineEntry` reflectively; its signatures use JDK types only. The result crosses the
  boundary as a JSON string (`TypedAstJson`) and is parsed with the caller's model classes. JDK
  exceptions of the analysis are rethrown as they are, other failures are wrapped.

How it is tested:

- The normal `:analyzer` tests run like a consumer, without the engine on the classpath, and assert that
  no compiler, scripting, coroutines or `com.intellij` class is visible (`ConsumerClasspathTest`).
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
- The analyzer jar is about 61 MB: this packaging does not make the engine smaller.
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
