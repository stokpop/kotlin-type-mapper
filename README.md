# Kotlin TypeMapper

Scans Kotlin source files in a Gradle or Maven project and extracts a semantic AST — all declarations (functions, classes, properties, etc.), resolved call sites with full type information, and unresolved references (names the compiler could not bind, typically due to missing classpath dependencies) — serialised to JSON.

Analysis uses the Kotlin **K1 analysis API** (embedded compiler internals: `KotlinCoreEnvironment`, `TopDownAnalyzerFacadeForJVM`) so types are fully resolved, including generics and nullability. A reflection-based type hierarchy is built at analysis time so polymorphic queries work correctly.

> **K1 vs K2 note:** The project compiles with Kotlin 2.x (K2 compiler) but the *analysis pipeline* used internally is the K1 API, which is deprecated in 2.x in favour of the [K2 Analysis API](https://kotlin.github.io/analysis-api/) (`KaSession`/`analyze{}`). The K1 API still ships in `kotlin-compiler-embeddable` 2.x and is intentionally kept until a dedicated migration is done. The Kotlin version is pinned to 2.4.10: from 2.4.20 the K1 API is an opt-in error.

> **Engine note:** the analysis engine is an implementation detail behind the public API (`KotlinTypeMapper`, the `analyzeKotlin*` functions and the model). The `kotlin-type-mapper-analyzer` library has no compiler dependency. The engine is embedded in it as one self-contained jar and runs in a private classloader, so it cannot clash with classes of the application that uses the library. See [Engine packaging](#engine-packaging) and [DESIGN.md](DESIGN.md) section 4.

## Subprojects

| Module | Artifact | Purpose |
|---|---|---|
| `:model` | `kotlin-type-mapper-model` | Data model, JSON I/O, query extensions, signature matcher |
| `:engine` | *(not published on its own)* | The analysis engine: compiler integration, PSI visitors, reflection type hierarchy. Built as one shaded jar that is embedded in `:analyzer` |
| `:analyzer` | `kotlin-type-mapper-analyzer` | Public library: `KotlinTypeMapper`, `analyzeKotlin*`, classpath resolution. Loads the embedded engine |
| `:cli` | *(shadow jar)* | Command-line tool (`analyze`, `load`, `query`). Uses the engine in-process |

## Build

```bash
./gradlew build
```

The memory-check demo project is downloaded automatically into `cli/build/memory-check/` from [github.com/stokpop/memory-check](https://github.com/stokpop/memory-check) on first run and cleaned by `./gradlew clean`.

## Requirements

- **Java 8 or later** runs the command-line tool and the library. Building this project needs a newer JDK (CI uses 21).
- Automatic classpath resolution runs your Gradle or Maven build, which needs a Java version that the build tool itself supports. Gradle 9, for example, needs Java 17 or later. Without one, pass the jars with `--classpath`.
- **Kotlin language support** is limited to what the K1 frontend of the bundled compiler understands. Some newer features, such as context parameters and explicit backing fields, give unresolved references and missing types. Run `ktm query <file> unresolved-references` to check.

## CLI usage

> **Experimental.** The command-line tool is experimental. Its commands, options, output formats and exit codes can change in a new release, also in a minor one. For stable use, call the library (see "Library usage") and its API. The JSON output format has its own `schemaVersion`.

The shadow jar is built to `cli/build/libs/kotlin-type-mapper-cli-<version>-all.jar`,
or download it from the [GitHub releases page](https://github.com/stokpop/kotlin-type-mapper/releases).

### Set up `ktm` alias

Add an alias so you can type `ktm` instead of the full `java -jar ...` invocation.

**bash / zsh** — add to `~/.bashrc` or `~/.zshrc`:

```bash
alias ktm='java -jar /path/to/kotlin-type-mapper-cli-<version>-all.jar'
```

**fish** — add to `~/.config/fish/config.fish`:

```fish
alias ktm='java -jar /path/to/kotlin-type-mapper-cli-<version>-all.jar'
```

Replace `/path/to/` with the actual path, e.g.:

```bash
alias ktm='java -jar ~/tools/kotlin-type-mapper-cli-0.3.0-all.jar'
```

After adding, reload your shell (`source ~/.bashrc`) or open a new terminal.

### Analyze a project

```bash
ktm analyze --output result.json /path/to/src/main/kotlin
```

Classpath jars are resolved automatically from the Gradle or Maven build around the sources, see [Classpath resolution](#classpath-resolution).

### Classpath resolution

The CLI (`ktm analyze`) and the library with `autoResolveClasspath = true` resolve the classpath of the analysed project. PMD does not use this: `pmd-kotlin` analyses with the aux classpath that PMD is given.

- **Project root:** the outermost parent directory with a `settings.gradle(.kts)` or `build.gradle(.kts)`, else the outermost one with a `pom.xml`. No build file means no dependency classpath.
- **Gradle:** runs `./gradlew` when the project root has a `gradlew`, else `gradle` from the `PATH`. It reads `compileClasspath` and `runtimeClasspath` of every project and merges them into one list, so `compileOnly` dependencies are found too.
- **Maven:** runs `mvn` from the `PATH` (a `mvnw` is not used) for the scopes `runtime` and `compile`, so `provided` dependencies are found too.
- **Compiled classes:** `build/classes/{kotlin,java,groovy}/main` and `target/classes` are added.
- **Tests:** test dependencies are left out by default. Add `--include-test-classpath` (library: `includeTestClasspath = true`) to also resolve `testCompileClasspath` and `testRuntimeClasspath` (Maven: scope `test`) and the compiled test classes. Pass the test sources too, for example `-s src/test/kotlin`. Other source sets, such as `integrationTest`, are not included. Analyse main and test sources in separate runs: the main one without `--include-test-classpath`, the test one with it. In one run, main sources also see the test versions of dependencies.
- **One list:** in a multi-module build the classpaths of all modules are merged. A module sees the dependencies of the others.
- **Explicit classpath:** in the CLI, `--classpath` or `--classpath-file` replaces the resolution. In the library, `autoResolveClasspath = true` wins: `classpathJars` is ignored then, so leave it `false` to pass your own jars.
- Not tested on Windows: the wrapper is started as `./gradlew`.

### Passing the classpath yourself

```bash
ktm analyze -cp a.jar -cp b.jar -o result.json src/main/kotlin
ktm analyze -cp a.jar:b.jar -o result.json src/main/kotlin    # ; instead of : on Windows
ktm analyze --classpath-file target/ktm-classpath.txt -o result.json src/main/kotlin
```

A classpath file holds one entry per line, or entries joined with the path separator. `ktm analyze` fails when the classpath is incomplete, because types would be silently missing:

- an entry that is not an existing jar file or directory, or classpath files without any entry (one empty file next to other entries is fine: Maven writes one for a module without dependencies);
- a Gradle or Maven resolution that fails, or a resolved jar that does not exist. Build the project first; a Maven project with several modules needs `mvn install`.

With `--lenient-classpath` these are warnings and the analysis continues. The library is lenient by default; set `strictClasspath = true` on a `KotlinTypeMapper`, or call `requireUsableClasspath`, to get a `ClasspathException` instead.

With Maven, write the file like this:

```bash
mvn dependency:build-classpath -Dmdep.outputFile=target/ktm-classpath.txt
```

With Gradle (Kotlin DSL), add a task and run `./gradlew ktmClasspath`, which writes `build/ktm-classpath.txt`:

```kotlin
tasks.register("ktmClasspath") {
    val classpath = sourceSets.main.get().compileClasspath
    val output = layout.buildDirectory.file("ktm-classpath.txt")
    outputs.upToDateWhen { false }
    doLast {
        output.get().asFile.apply { parentFile.mkdirs() }.writeText(classpath.asPath)
    }
}
```

### Arguments from a file

`@args.txt` reads arguments from the file `args.txt`, for any command and option:

```bash
ktm analyze @args.txt -o result.json src/main/kotlin
```

```text
# comment lines are allowed
-cp a.jar
-cp "libs with space/b.jar"
```

Put a value with spaces in quotes. A backslash is an escape character in this file, so write Windows paths with `/` or `\\`. A `--classpath-file` has neither rule: its paths are read as they are.

### Step-by-step walkthrough

**Step 1 — run analysis**

Point the tool at your main Kotlin sources. The classpath is auto-resolved from the Gradle or Maven build in an ancestor directory:

```bash
ktm analyze --output result.json /path/to/myproject/src/main/kotlin
```

Output shows how many files were found and how many declarations and call sites were extracted:

```
Analyzing 413 Kotlin file(s) across 1 source root(s)
Written 16538 declarations, 34793 call sites → result.json
```

**Step 2 — check for unresolved references**

```bash
ktm query result.json unresolved-references
```

If types from external libraries could not be resolved (missing from the auto-detected classpath), they appear here.

**Step 3 — add missing jars**

Re-run analysis with `-cp` for each missing jar. The flag is repeatable:

```bash
ktm analyze --output result.json \
  -cp ~/.m2/repository/javax/persistence/javax.persistence-api/2.2/javax.persistence-api-2.2.jar \
  -cp ~/.m2/repository/org/springframework/spring-context/6.2.10/spring-context-6.2.10.jar \
  /path/to/myproject/src/main/kotlin
```

Repeat until `unresolved-references` is empty (or only shows references that are intentionally absent).

**Step 4 — run queries**

```bash
ktm query result.json calls "kotlin.String#trim()"
ktm query result.json calls-polymorphic "kotlin.collections.Collection#size()"
ktm query result.json implementors "java.io.Closeable"
ktm query result.json annotated-with "org.springframework.stereotype.Service"
```



```bash
ktm query result.json calls "kotlin.String#trim()"
ktm query result.json calls-polymorphic "kotlin.collections.Collection#size()"
ktm query result.json implementors "java.io.Closeable"
ktm query result.json annotated-with "org.springframework.stereotype.Service"
ktm query result.json unresolved-references
ktm query result.json unresolved-types
ktm query result.json type-arg-uses "com.example.MyEntity"
ktm query result.json type-annotations "com.example.Parser"
ktm query result.json has-annotation "com.example.Parser" "net.jcip.annotations.ThreadSafe"
ktm query result.json has-annotation --include-supertypes "com.example.Parser" "net.jcip.annotations.ThreadSafe" "net.jcip.annotations.Immutable"
ktm query result.json is-supertype-of "java.io.Closeable" "java.io.FileInputStream"
ktm query result.json types-annotated-with --immutable
ktm query result.json types-annotated-with --thread-safe --include-subtypes --scope sources
ktm query result.json supertypes-of "com.example.Child"
ktm query result.json subtypes-of "com.example.Parser"
ktm query result.json annotated-types
```

`type-annotations` lists the annotations on the class itself, one per line. `has-annotation` takes a class and one or more annotations: it prints `true` and exits 0 when the class carries one of them, otherwise it prints `false` and exits 1, so it can be used in a shell script. With `--include-supertypes` it also looks at all supertypes, as `typeOrSupertypeHasAnnotation` does in the library (see "Annotations of classes"). `is-supertype-of EXPECTED ACTUAL` prints `true` and exits 0 when `EXPECTED` is `ACTUAL` or a supertype of it, otherwise `false` and exit 1.

Use case commands that list classes, one per line:

- `types-annotated-with [--immutable] [--thread-safe] [--include-subtypes] [--scope all|sources] [ANNOTATION_FQN...]` lists the classes that carry one of the annotations, for example all immutable classes. `--immutable` adds the `Immutable` annotations of Error Prone, JSR-305 and JCIP. `--thread-safe` adds those and the `ThreadSafe` annotations. Names and presets can be combined, and at least one of them is required. `--include-subtypes` also lists the classes that have an annotated supertype, as `typeOrSupertypeHasAnnotation` does in the library. The output is sorted.
- `supertypes-of TYPE_FQN` lists all supertypes (superclasses and interfaces, transitively), nearest first. It shows why `has-annotation --include-supertypes` says yes or no.
- `subtypes-of [--scope all|sources] TYPE_FQN` lists all known subtypes, sorted, also classes from jars. `implementors` lists the class declarations in the analysed sources only.
- `annotated-types [--scope all|sources]` lists every class that has annotations, as `class: annotation, annotation`, sorted.

`--scope all` (the default) covers every class the analysis knows: the analysed sources, the referenced classes from jars and their supertypes. `--scope sources` covers only the classes declared in the analysed sources. These commands answer simple questions. Checks with several steps, like a thread safety rule, are not in the CLI.

All query commands accept `--context/-C <N>` to show ±N source lines around each match (default 3, pass `0` to suppress). `unresolved-references`, `unresolved-types`, and `type-arg-uses` default to `0`.

### Unresolved types

When a dependency jar is missing, K1 cannot resolve the type. The `TypeAst` still carries a best-effort name reconstructed from file imports:

```bash
# List declarations with unresolved types
ktm query result.json unresolved-types
# Client.kt:3:13  property  com.example.client  [HttpClient (fqName: org.apache.http.client.HttpClient)]
```

### Type argument queries

Find all declarations and call sites where a specific type appears as a generic type argument:

```bash
# Find all uses of MyEntity in generics (List<MyEntity>, Map<String, MyEntity>, etc.)
ktm query result.json type-arg-uses "com.example.MyEntity"
```

### Generic type matching in signatures

Signature patterns support generics with two modes:
- **Exact**: include type arguments for exact matching  
  `calls "java.util.stream.Stream<com.example.Foo>#filter(*)"` — only matches `Stream<Foo>`
- **Erasure**: omit type arguments to match any generic instantiation  
  `calls "java.util.stream.Stream#filter(*)"` — matches `Stream<Foo>`, `Stream<Bar>`, etc.

### Nullable types

K1 preserves the nullable marker (`?`) in stored receiver and return types. The standard query functions strip it before comparison, so `callsOnReceiver("com.example.Dog")` matches both `Dog` and `Dog?` receivers.

Use `--nullable-receiver` / `--non-null-receiver` to distinguish them:

```bash
# only calls where the receiver was nullable (safe-call sites: dog?.bark())
ktm query result.json calls "com.example.Dog#bark()" --nullable-receiver

# only calls where the receiver was non-null
ktm query result.json calls "com.example.Dog#bark()" --non-null-receiver
```

Both flags are also available on `calls-polymorphic`.

### Type aliases

K1 always expands type aliases when recording call site receiver and return types. If your codebase defines `typealias MyDog = Dog`, call sites with a `MyDog` receiver are stored with `dispatchReceiverType = "com.example.Dog"` — not `"com.example.MyDog"`.

Use `resolve-alias` to find the concrete type, then query by it:

```bash
ktm query result.json resolve-alias com.example.MyDog
# com.example.MyDog -> com.example.Dog
# Expanded: com.example.Dog

ktm query result.json calls "com.example.Dog#bark()"
```

`unresolved-references` lists all names the Kotlin compiler could not resolve, including wildcard imports from packages absent on the classpath (e.g. `import com.example.*` when `com.example` is not on the classpath).

```
nl/stokpop/memory/HistoReader.kt:86:21  kotlin.collections.List<kotlin.String> → kotlin.collections.List.size(): kotlin.Int
      83:         // 5 elements can be found in java 9+ dumps, example:
      84:         //    4:         88508        2124192  java.lang.String
      85:         // the module is ignored
  >   86:         if (!(split.size == 4 || split.size == 5)) {
      87:             throw InvalidHistoLineException("Cannot read histo line ...")
      88:         }
      89:         val lineNumber = skipLastCharacter(split[0])
```

### Or run analysis via Gradle (uses memory-check as demo target)

```bash
./gradlew run
```

## Signature patterns

Queries use PMD-style patterns:

```
receiverType#methodName(paramType, ...)
```

| Wildcard | Meaning |
|---|---|
| `_` | any single type or name |
| `*` or `_*` | any parameter list (`_*` is the Java spelling) |

```
kotlin.String#trim()       exact match
_#trim()                   any receiver
kotlin.String#_()          any method on String
kotlin.String#_(*)         any method, any params
```

Signatures written for PMD's Java `matchesSig` also work in the Equivalent variants (`matchesSigEquivalent`, `matchesSigPolymorphic`): `_*` for any parameters, and Java array types, `int[]` for `kotlin.IntArray` and `java.lang.String[]` for `kotlin.Array<kotlin.String>` (the element type has to match, so `java.lang.Object[]` does not match an `Array<String>`). A Kotlin Mutable type (`kotlin.collections.MutableCollection`) matches the same receivers as the Java type it maps to (`java.util.Collection`), including `ArrayList` and `MutableList`, but not a read-only Kotlin type: `isSupertypeOf("kotlin.collections.MutableList", "kotlin.collections.List")` is false, while `java.util.List` still accepts `kotlin.collections.List`. To match a method on both read-only and mutable collections, write the Java type: `java.util.Collection#isEmpty()` matches a `List`, a `MutableList`, an `ArrayList`, a `Collection` and a `MutableCollection`.

Extension functions are matched by their **extension receiver type**, not by a type-prefixed name. For `fun Dog.fetch()` called as `dog.fetch()`:

- `calleeFqName` = `"com.example.fetch"` (package + function name, no `Dog` in it)
- `extensionReceiverType` = `"com.example.Dog"`

Use the receiver-prefixed signature form — it matches against the extension receiver:

```
com.example.Dog#fetch()    ✓ matches extension fn via extensionReceiverType
com.example.Dog.fetch()    ✗ no match — calleeFqName is com.example.fetch
```

`callsOnReceiver("com.example.Dog")` also finds extension calls since it checks both dispatch and extension receiver fields.

## Library usage

Publish to local Maven and add `:model` + `:analyzer` as dependencies:

```bash
./gradlew publishToMavenLocal
```

```kotlin
// build.gradle.kts
implementation("nl.stokpop.typemapper:kotlin-type-mapper-analyzer:0.1.0")
```

```kotlin
import nl.stokpop.typemapper.analyzer.analyzeKotlinProject
import nl.stokpop.typemapper.model.*

// Run analysis (simple: discovers all .kt files under sourceRoot automatically)
val ast: TypedAst = analyzeKotlinProject(
    sourceRoot = File("/path/to/src/main/kotlin"),
    extraClasspath = listOf(File("mylib.jar"), File("build/classes/kotlin/main"))
)

// Or load from JSON
val ast: TypedAst = TypedAstJson.load(File("result.json"))

// Query
ast.callsMatching("_#size()").forEach { println(it) }
ast.callsMatchingPolymorphic("kotlin.collections.Collection#size()").forEach { println(it) }
ast.implementorsOf("java.io.Closeable").forEach { println(it) }
ast.declarationsAnnotatedWith("kotlin.Deprecated").forEach { println(it) }

// Receiver types explained:
//   dispatchReceiverType  — the object a *member* method is called on (TypeAst?)
//                           dog.bark()        → dispatchReceiverType.fqName = "com.example.Dog"
//                           dog?.bark()       → dispatchReceiverType.isNullable = true
//   extensionReceiverType — the object an *extension* function is called on (TypeAst?)
//                           dog.ext()         → extensionReceiverType.fqName = "com.example.Dog"
//                                               dispatchReceiverType  = null
//   returnType            — what the callee declares as its return type (TypeAst)
//                           fun bark(): Dog?  → returnType.fqName = "com.example.Dog", isNullable = true
//
// TypeAst fields: fqName, simpleName, isNullable, isUnresolved, typeArguments
// TypeAst.toFqString() renders back to the legacy string format (e.g. "kotlin.collections.List<kotlin.String>?")
//
// Standard queries strip ? before comparison (match both nullable and non-null).
// Use predicates to filter by nullability:
ast.callsOnReceiver("com.example.Dog")
    .filter { it.dispatchReceiverIsNullable() }   // only dog?.bark() safe-call sites
    .filter { it.returnTypeIsNullable() }          // only calls that may return null

// Type-argument queries: find all uses of a type as a generic argument
ast.declarationsWithTypeArgument("com.example.MyEntity")  // properties like List<MyEntity>
ast.callsWithTypeArgument("com.example.MyEntity")         // calls returning/receiving List<MyEntity>

// Unresolved types: access best-effort name for types the compiler couldn't resolve
val unresolved = ast.declarations().filter { it.type?.isUnresolved == true }
unresolved.forEach { println("${it.fqName}: ${it.type?.simpleName} (fqn: ${it.type?.fqName})") }

// Type aliases — K1 expands aliases in call site types; use alias-aware variants or expandAlias()
// typealias MyDog = Dog  →  dispatchReceiverType is "com.example.Dog", not "com.example.MyDog"
ast.callsOnReceiverAlias("com.example.MyDog")          // expands alias, then matches receiver
ast.callsReturningAlias("com.example.MyDog")           // expands alias, then matches return type
ast.constructorCallsOfAlias("com.example.MyDog")       // expands alias, then matches constructor
ast.callsOnReceiverSubtype(ast.expandAlias("com.example.MyDog"))  // compose for subtype variant
ast.resolveTypeAlias("com.example.MyDog")              // -> "com.example.Dog" (or null if not an alias)
ast.typeAliasChainOf("com.example.A")                  // -> ["com.example.A", "com.example.B", "kotlin.String"]
```

### Engine packaging

`kotlin-type-mapper-analyzer` depends only on the model, the Kotlin standard library and kotlinx.serialization. The analysis engine (`kotlin-compiler-embeddable`, the scripting jar and their libraries, about 42 MB after leaving out the parts K1 never uses) is not a dependency: its files are stored under the `ktm-engine/` prefix inside the analyzer jar, which makes the analyzer jar about 44 MB. Their paths do not match their packages there, so the engine's classes are never on the classpath of your application, and cannot shadow classes of a host such as an IDE platform that has its own Kotlin plugin and coroutines (for example `KotlinFileType`, `kotlinx.coroutines` or the scripting classes). The jar therefore holds about 34,000 class entries that tools see as classes at unusual paths; the JetBrains Plugin Verifier ignores bundled library jars, and the engine's `META-INF/maven` metadata is left out.

How an analysis runs:

- **Engine classes already on the classpath** (the command-line tool, engine tests): the analysis runs in-process.
- **Otherwise** (the normal case for the library): the engine is loaded in place from the entries of the analyzer jar, in a private classloader whose only parent is the JDK (the platform loader, or the extension loader on Java 8). Nothing is extracted. The result crosses the boundary as JSON and is parsed with your copy of the model classes.
- One file must exist on disk, because the compiler reads it by path: the plain Kotlin standard library that the analysed code sees (about 2 MB; the analysed code never sees the classes that are bundled in the engine). It is written on the first analysis to a new directory `ktm-engine-<random>` in `java.io.tmpdir`, which only the current user can use, and deleted when the engine is closed. Nothing from it is executed. A process that dies before it closes the engine leaves about 2 MB behind, and on Windows a file the compiler still has open cannot be deleted.
- If the temp directory is not writable, the analysis fails with a message that names `java.io.tmpdir` and `typemapper.engine.classpath`. Pointing `typemapper.engine.classpath` at a plain engine jar needs no files at all.

System properties:

| Property | Effect |
|---|---|
| `typemapper.isolated=true` | Always use the private classloader, even if the engine classes are visible |
| `typemapper.engine.classpath=<path>` | Use these jars or directories as the engine instead of the embedded one (path-separated) |

`IsolatedEngine` is a public class for callers that want to control the engine's lifecycle (`close()` releases the classloader). The functions `KotlinTypeMapper.fromSources` and `fromPaths`, and `analyzeKotlin*`, choose the mode as described above and keep their signatures.

The helpers `extractDeclarations`, `extractCallSites`, `extractUnresolvedReferences`, `toTypeAst` and `toFqString` exposed compiler types and are no longer part of the public API.

Not yet verified: running inside a real IDE or application server. A host that provides its own `org.jetbrains.kotlin.idea.KotlinFileType` is covered by a simulated host in the tests.

## Output format

```json
{
  "schemaVersion": "2.0",
  "generatedBy": "kotlin-type-mapper",
  "sourceRoot": "/absolute/path/to/src/main/kotlin",
  "typeHierarchy": { "kotlin.collections.List": ["kotlin.collections.Collection", "kotlin.Any"] },
  "typeAnnotations": { "com.example.Parser": ["net.jcip.annotations.ThreadSafe"] },
  "files": [
    {
      "relativePath": "Example.kt",
      "packageFqName": "com.example",
      "declarations": [
        {
          "kind": "function",
          "name": "greet",
          "fqName": "com.example.greet",
          "returnType": {
            "fqName": "kotlin.String",
            "simpleName": "String",
            "isNullable": false,
            "isUnresolved": false,
            "typeArguments": []
          },
          "annotations": [],
          "line": 5, "column": 1
        },
        {
          "kind": "property",
          "name": "items",
          "fqName": "com.example.items",
          "type": {
            "fqName": "kotlin.collections.List",
            "simpleName": "List",
            "isNullable": false,
            "isUnresolved": false,
            "typeArguments": [
              { "variance": "invariant", "type": { "fqName": "kotlin.String", "simpleName": "String", "isNullable": false, "isUnresolved": false, "typeArguments": [] } }
            ]
          },
          "line": 7, "column": 1
        }
      ],
      "calls": [
        {
          "calleeFqName": "kotlin.text.trim",
          "dispatchReceiverType": null,
          "extensionReceiverType": { "fqName": "kotlin.String", "simpleName": "String", "isNullable": false, "isUnresolved": false, "typeArguments": [] },
          "returnType": { "fqName": "kotlin.String", "simpleName": "String", "isNullable": false, "isUnresolved": false, "typeArguments": [] },
          "argumentTypes": [],
          "line": 8, "column": 12
        }
      ],
      "unresolvedReferences": [
        {
          "name": "MissingType",
          "line": 3, "column": 8
        }
      ]
    }
  ]
}
```

### Annotations of classes

`typeAnnotations` maps a class to the annotations on that class, for the referenced classes and their supertypes, and for the classes in the analysed sources. For classes from jars it is read from the class file, so `CLASS` retention is included (for example JSR-305 `@ThreadSafe`).

`typeHasAnnotation(typeFqn, annotationFqn)` and `typeHasAnyAnnotation(typeFqn, vararg annotationFqns)` ask whether the class behind a type carries an annotation itself:

```kotlin
ast.typeHasAnnotation("com.example.Parser", "net.jcip.annotations.ThreadSafe")
ast.typeHasAnyAnnotation("com.example.Parser", "net.jcip.annotations.ThreadSafe", "net.jcip.annotations.Immutable")
```

Only the annotations of the class itself count. A subclass does not carry the annotations of its superclass or its interfaces, which is how Java works too: a class-level annotation is not inherited, unless the annotation type is marked `@Inherited`, which ktm does not model.

`typeOrSupertypeHasAnnotation` and `typeOrSupertypeHasAnyAnnotation` also look at all supertypes (superclasses and interfaces, transitively). This is meant for rules that skip a check when a class is declared safe, for example `@ThreadSafe` or `@Immutable`, so that a subclass or an implementation of an annotated class is not reported:

```kotlin
if (ast.typeOrSupertypeHasAnyAnnotation(fieldType, "net.jcip.annotations.ThreadSafe", "net.jcip.annotations.Immutable")) {
    // declared safe: do not report
}
```

The list queries behind the CLI commands are in the library too: `typesWithAnyAnnotation(annotationFqns, includeSubtypes = false, sourcesOnly = false)`, `typeAnnotationsOf(typeFqn)`, `supertypesOf(typeFqn)` and `knownSubtypesOf(typeFqn, sourcesOnly = false)`.

### TypeAst structure

All type fields (`returnType`, `type`, `dispatchReceiverType`, `extensionReceiverType`, `argumentTypes`, parameter types) use the structured `TypeAst` format:

| Field | Type | Description |
|---|---|---|
| `fqName` | String | Fully-qualified name; best-effort from imports when unresolved |
| `simpleName` | String | Short class name as written in source |
| `isNullable` | Boolean | True when marked with `?` |
| `isUnresolved` | Boolean | True when the type could not be resolved (missing jar) |
| `typeArguments` | List | Generic type arguments with variance |

Each type argument has:
| Field | Type | Description |
|---|---|---|
| `variance` | Enum | `invariant`, `out`, `in`, or `star` |
| `type` | TypeAst? | The projected type (null for star projections) |

## Architecture

| File | Module | Role |
|---|---|---|
| `AstModel.kt` | `:model` | Data model (`TypedAst`, `FileAst`, `DeclarationAst`, `CallSiteAst`, `TypeAst`, ...) |
| `TypedAstJson.kt` | `:model` | JSON serialisation / deserialisation |
| `TypedAstAccessors.kt`, `TypedAstCallQueries.kt`, `TypedAstHierarchyQueries.kt`, `TypedAstTypeAliasQueries.kt` | `:model` | Query extensions (`callsMatching`, `implementorsOf`, `expandAlias`, ...) |
| `SignatureMatcher.kt`, `TypeNameUtils.kt` | `:model` | Pattern-based call-site matching, Java/Kotlin name mapping |
| `KotlinTypeMapper.kt`, `AnalyzerApi.kt` | `:analyzer` | Public facade (`fromPaths`, `fromSources`, `analyzeKotlin*`) |
| `EngineAccess.kt` | `:analyzer` | Chooses in-process or isolated execution |
| `IsolatedEngine.kt`, `EmbeddedEngine.kt` | `:analyzer` | Private classloader, in-place loading of the embedded engine, its support file |
| `ClasspathResolver.kt` | `:analyzer` | Resolves the Gradle/Maven compile and runtime classpath |
| `EngineEntry.kt` | `:engine` | Entry point called by the analyzer; returns the result as JSON |
| `KotlinAnalyzer.kt` | `:engine` | Compiler setup, semantic analysis, entry points |
| `DeclarationExtractor.kt` | `:engine` | PSI visitor for declarations and annotations |
| `CallSiteExtractor.kt` | `:engine` | PSI visitor for call sites and property reads |
| `TypeRenderer.kt` | `:engine` | Converts compiler types to `TypeAst` |
| `ReflectionTypeHierarchy.kt` | `:engine` | Reflection-based type hierarchy builder |
| `TypeMapper.kt` | `:cli` | Clikt 5 CLI (`analyze`, `load`, `query`) |

## Tests

```bash
./gradlew test
```

`./gradlew check` fails when a distributed jar contains a class newer than Java 8. To run the built command-line tool and library on real JDKs (8, 11, 17 and 25 must be installed):

```bash
./gradlew compatibilityTest
```

Use `-PcompatibilityJavaVersions=8,21` to choose other versions.

## Releasing

See [RELEASE.md](RELEASE.md) for full release instructions.

## License

Apache 2.0 — see [LICENSE](LICENSE) and [NOTICE](NOTICE).

Every distributed jar (`model`, `analyzer`, the shaded `engine` and the command-line tool) carries `META-INF/LICENSE` and `META-INF/NOTICE`. The jars that contain third-party code also carry a licence report, `META-INF/licenses/index.html`, with a copy of each licence file the libraries ship:

- The command-line tool jar bundles its dependencies.
- The analyzer jar contains the analysis engine's files under `ktm-engine/`; the engine bundles the Kotlin compiler and its libraries. The report is generated for the engine's declared dependencies. The libraries that the Kotlin compiler jars bundle inside themselves (often relocated, without version information) are inventoried by hand in [`licenses/third-party.json`](licenses/third-party.json), with their licence texts in `licenses/third-party/`. The build turns that into `META-INF/THIRD-PARTY-NOTICES.txt` in the analyzer, engine and command-line tool jars.
- The engine and command-line tool jars also carry a CycloneDX SBOM, `META-INF/sbom/application.cdx.json`, and the analyzer jar carries the engine's as `META-INF/sbom/engine.cdx.json`. It lists the declared runtime dependencies plus the inventoried libraries, marked as bundled in `kotlin-compiler-embeddable` with the version "not determined". Tools that read only the analyzer's POM (for example a Maven CycloneDX run) do not see these components; use the embedded SBOM for them.
- Java Native Access (JNA) in the command-line tool jar is dual licensed (Apache 2.0 or LGPL 2.1 or later). It is used under Apache 2.0.

`./gradlew check` runs `verifyLicenseFiles`, which fails when a distributed jar lacks the project `LICENSE` (a dependency's `LICENSE` must not replace it), the `NOTICE` with the project copyright, or the licence report, when `META-INF/THIRD-PARTY-NOTICES.txt` is missing or out of date, when the SBOM is missing or does not list the inventoried libraries, when the bundled compiler version differs from the one the inventory was reviewed against, and when the engine bundles a relocated library that is not in the inventory. It also fails the other way round: when the inventory lists a library that the jar no longer bundles (for example after a part of the compiler was left out) or a licence text that no component uses. The engine's entries in the analyzer jar are checked under their `ktm-engine/` prefix. It also fails when a licence text of a non-Apache component is shorter than 800 bytes (a pointer, not the licence), and when a dependency of the engine or the CLI ships a `NOTICE` file: Shadow drops duplicate entries before the merging transformer sees them, so such a notice would be lost, or would replace the project's own, and has to be carried in `licenses/third-party/` on purpose. No dependency ships one today. After a Kotlin upgrade, review what the new compiler jars bundle and update `licenses/third-party.json`, including `reviewedAgainstKotlin`.
