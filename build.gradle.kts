import org.gradle.api.attributes.java.TargetJvmVersion
import groovy.json.JsonSlurper
import java.time.Year
import java.util.zip.ZipFile

plugins {
    kotlin("jvm") version "2.4.21" apply false
    kotlin("plugin.serialization") version "2.4.21" apply false
    id("com.github.hierynomus.license") version "0.16.1" apply false
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
    id("org.cyclonedx.bom") version "3.6.1" apply false
}

// Parts of the Kotlin compiler that the K1 analysis never loads: code generation, the K2 frontend and the
// JS, Wasm and Native backends. The shaded engine and CLI jars leave them out. The list is deliberate:
// pruning by what one run happened to load silently changed results on other inputs.
// The last two entries are bundled libraries, not compiler parts: the IntelliJ platform's tracing API (OpenTelemetry),
// which no class of the compiler jar references, and lz4-java (with its native libraries), which only IntelliJ's
// persistent map classes use. Leaving them out also leaves their advisories out of what we ship.
extra["k1UnusedCompilerParts"] = listOf(
    "org/jetbrains/kotlin/fir/**",
    "org/jetbrains/kotlin/backend/**",
    "org/jetbrains/kotlin/ir/**",
    "org/jetbrains/kotlin/psi2ir/**",
    "org/jetbrains/kotlin/js/**",
    "org/jetbrains/kotlin/wasm/**",
    "org/jetbrains/kotlin/konan/**",
    "org/jetbrains/kotlin/io/opentelemetry/**",
    "org/jetbrains/kotlin/net/jpountz/**",
)

allprojects {
    group = property("group").toString()
    version = property("version").toString()

    tasks.withType<Jar>().configureEach {
        from(rootProject.file("LICENSE")) { into("META-INF") }
        from(rootProject.file("NOTICE")) { into("META-INF") }
    }

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "com.github.hierynomus.license")

    // Maven publishing (publishToMavenLocal)
    plugins.withType<JavaPlugin> {
        apply(plugin = "maven-publish")
    }

    plugins.withId("maven-publish") {
        extensions.configure<org.gradle.api.publish.PublishingExtension>("publishing") {
            publications {
                // analyzer/ and model/ already declare their own publications.
                // cli/ needs one so it can be published to Maven Local.
                if (project.name == "cli" && findByName("maven") == null && findByName("mavenJava") == null) {
                    create<org.gradle.api.publish.maven.MavenPublication>("mavenJava") {
                        from(components["java"])
                        artifactId = "kotlin-type-mapper-cli"
                    }
                }
            }
        }
    }

    configure<nl.javadude.gradle.plugins.license.LicenseExtension> {
        header = rootProject.file("HEADER")
        ext.set("year", Year.now().value)
        ext.set("name", "Peter Paul Bakker, Stokpop Software Solutions")
        skipExistingHeaders = true
    }

    // Compile targeting Java 17 bytecode so the artifact runs on Java 17+
    // (use compiler flags rather than toolchain to avoid requiring a JDK 17 installation)
    plugins.withType<org.jetbrains.kotlin.gradle.plugin.KotlinBasePlugin> {
        tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
            val isTest = name.contains("Test")
            compilerOptions {
                jvmTarget.set(
                    if (isTest) org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17
                    else org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_1_8
                )
                freeCompilerArgs.add(if (isTest) "-Xjdk-release=17" else "-Xjdk-release=1.8")
            }
        }
    }
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension>("java") {
            sourceCompatibility = JavaVersion.VERSION_1_8
            targetCompatibility = JavaVersion.VERSION_1_8
        }
        // The test libraries (JUnit 6) need Java 17, so test classpaths ask for it
        configurations.matching { it.name.contains("test", ignoreCase = true) && it.isCanBeResolved }.configureEach {
            attributes.attribute(TargetJvmVersion.TARGET_JVM_VERSION_ATTRIBUTE, 17)
        }
        tasks.withType<JavaCompile>().matching { it.name.contains("Test") }.configureEach {
            sourceCompatibility = "17"
            targetCompatibility = "17"
        }
    }
}

// Every distributed jar carries the licence and notice files. The embedded engine and the libraries
// bundled in the shaded jars are third-party code, so the jars that contain them also carry a
// licence report.
val licenseCarryingJars = mapOf(":model" to "jar", ":analyzer" to "jar", ":engine" to "shadowJar", ":cli" to "shadowJar")
val jarsWithThirdPartyReport = setOf(":analyzer", ":engine", ":cli")

// Third-party code that the Kotlin compiler jars bundle without metadata cannot be found by the licence
// report, so it is inventoried by hand in licenses/third-party.json and checked against the engine jar.
val thirdPartyInventory = rootProject.file("licenses/third-party.json")
val thirdPartyTexts = rootProject.file("licenses/third-party")
val thirdPartyNotices = layout.buildDirectory.file("third-party/THIRD-PARTY-NOTICES.txt")

@Suppress("UNCHECKED_CAST")
fun thirdPartyComponents(): List<Map<String, Any>> =
    (JsonSlurper().parse(thirdPartyInventory) as Map<String, Any>)["components"] as List<Map<String, Any>>

val generateThirdPartyNotices = tasks.register("generateThirdPartyNotices") {
    group = "build"
    description = "Writes THIRD-PARTY-NOTICES.txt from licenses/third-party.json and the licence texts next to it."
    inputs.files(thirdPartyInventory, thirdPartyTexts)
    outputs.file(thirdPartyNotices)
    doLast {
        val components = thirdPartyComponents()
        fun textOf(file: String) = File(thirdPartyTexts, file).readText().trim()
        val out = StringBuilder()
        out.appendLine("Third-party code in the Kotlin compiler jars bundled in this product")
        out.appendLine()
        out.appendLine("The analysis engine embeds the Kotlin compiler, which bundles the components below, often under")
        out.appendLine("relocated package names. The jars carry no version information for them. Components under the")
        out.appendLine("Apache License 2.0 are covered by META-INF/LICENSE. Other dependencies are listed in")
        out.appendLine("META-INF/licenses/index.html.")
        out.appendLine()
        components.forEach { c ->
            out.appendLine("* ${c["name"]}")
            out.appendLine("    License:  ${c["license"]}")
            out.appendLine("    Source:   ${c["url"]}")
            out.appendLine("    Packages: ${(c["packages"] as List<*>).joinToString(", ")}")
            (c["note"] as String?)?.let { out.appendLine("    Note:     $it") }
        }
        val notices = components.mapNotNull { c -> (c["noticeText"] as String?)?.let { c["name"] to textOf(it) } }
        notices.forEach { (name, text) ->
            out.appendLine().appendLine("=".repeat(78)).appendLine("NOTICE of $name").appendLine("=".repeat(78)).appendLine(text)
        }
        components.filter { it["licenseText"] != null }.forEach { c ->
            out.appendLine().appendLine("=".repeat(78)).appendLine("Licence of ${c["name"]} (${c["license"]})").appendLine("=".repeat(78))
            out.appendLine(textOf(c["licenseText"] as String))
        }
        thirdPartyNotices.get().asFile.apply { parentFile.mkdirs() }.writeText(out.toString())
    }
}

// A CycloneDX SBOM per jar that bundles dependencies: the declared runtime dependencies from the
// CycloneDX plugin, plus the hand-made inventory of what the Kotlin compiler jars bundle inside themselves.
// Tools that read only POMs cannot see those libraries.
subprojects {
    if (path in setOf(":engine", ":cli")) {
        apply(plugin = "org.cyclonedx.bom")
        tasks.named<org.cyclonedx.gradle.CyclonedxDirectTask>("cyclonedxDirectBom") {
            includeConfigs.set(listOf("runtimeClasspath"))
        }
        val sbomFile = layout.buildDirectory.file("sbom/application.cdx.json")
        val pluginBom = tasks.named<org.cyclonedx.gradle.CyclonedxDirectTask>("cyclonedxDirectBom").flatMap { it.jsonOutput }
        val generateSbom = tasks.register("generateSbom") {
            group = "build"
            description = "Writes the CycloneDX SBOM, including the libraries bundled inside the Kotlin compiler jars."
            dependsOn("cyclonedxDirectBom")
            inputs.files(thirdPartyInventory)
            inputs.file(pluginBom)
            outputs.file(sbomFile)
            doLast {
                @Suppress("UNCHECKED_CAST")
                val bom = JsonSlurper().parse(pluginBom.get().asFile) as MutableMap<String, Any?>
                @Suppress("UNCHECKED_CAST")
                val components = (bom["components"] as MutableList<Any?>)
                val bundledRefs = mutableListOf<String>()
                thirdPartyComponents().forEach { c ->
                    val name = c["name"] as String
                    val ref = "ktm-bundled:" + name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                    bundledRefs.add(ref)
                    val license = c["license"] as String
                    val spdx = Regex("^[A-Za-z0-9.+-]+$").matches(license)
                    components.add(
                        linkedMapOf(
                            "type" to "library",
                            "bom-ref" to ref,
                            "name" to name,
                            "licenses" to listOf(
                                mapOf("license" to if (spdx) mapOf("id" to license) else mapOf("name" to license))
                            ),
                            "externalReferences" to listOf(mapOf("type" to "website", "url" to c["url"])),
                            "properties" to listOf(
                                mapOf("name" to "ktm:bundled-in", "value" to "kotlin-compiler-embeddable"),
                                mapOf("name" to "ktm:version", "value" to "not determined"),
                                mapOf("name" to "ktm:packages", "value" to (c["packages"] as List<*>).joinToString(","))
                            )
                        )
                    )
                }
                @Suppress("UNCHECKED_CAST")
                val dependencies = bom["dependencies"] as MutableList<MutableMap<String, Any?>>
                val compiler = components.filterIsInstance<Map<*, *>>().first { it["name"] == "kotlin-compiler-embeddable" }
                dependencies.first { it["ref"] == compiler["bom-ref"] }.let {
                    @Suppress("UNCHECKED_CAST")
                    val dependsOn = ((it["dependsOn"] as List<Any?>?) ?: emptyList()) + bundledRefs
                    it["dependsOn"] = dependsOn
                }
                sbomFile.get().asFile.apply { parentFile.mkdirs() }
                    .writeText(groovy.json.JsonOutput.prettyPrint(groovy.json.JsonOutput.toJson(bom)) + "\n")
            }
        }
        tasks.matching { it.name == "shadowJar" }.configureEach {
            dependsOn(generateSbom)
            (this as Jar).from(sbomFile) { into("META-INF/sbom") }
        }
    }
}

// The published artifacts must run on Java 8. Looks at every class in the distributed jars, including the
// bundled libraries, so a dependency update that needs a newer Java fails here too.
tasks.register("verifyJavaVersion") {
    group = "verification"
    description = "Checks that the distributed jars contain no class files newer than Java 8."
    licenseCarryingJars.forEach { (path, task) -> dependsOn("$path:$task") }
    doLast {
        val java8 = 52
        val problems = licenseCarryingJars.flatMap { (path, task) ->
            val jar = (project(path).tasks.getByName(task) as AbstractArchiveTask).archiveFile.get().asFile
            ZipFile(jar).use { zip ->
                val tooNew = zip.entries().asSequence()
                    .filter { it.name.endsWith(".class") && !it.name.contains("META-INF/") && !it.name.endsWith("module-info.class") }
                    .filter { entry -> zip.getInputStream(entry).use { it.readNBytes(8)[7].toInt() > java8 } }
                    .map { it.name }
                    .toList()
                if (tooNew.isEmpty()) emptyList() else listOf("${jar.name}: ${tooNew.size} classes newer than Java 8, for example ${tooNew.first()}")
            }
        }
        if (problems.isNotEmpty()) {
            throw GradleException(problems.joinToString("\n"))
        }
    }
}

tasks.register("verifyLicenseFiles") {
    group = "verification"
    description = "Checks that the distributed jars carry LICENSE, NOTICE and the third-party licence report."
    licenseCarryingJars.forEach { (path, task) -> dependsOn("$path:$task") }
    inputs.files(thirdPartyInventory)
    doLast {
        val inventory = thirdPartyComponents()
        val reviewedAgainst = (JsonSlurper().parse(thirdPartyInventory) as Map<*, *>)["reviewedAgainstKotlin"]
        val inventoried = inventory.flatMap { (it["packages"] as List<*>).map { p -> p as String } }
        // Roots under which the compiler jars relocate the libraries they bundle. A library can have its own top-level
        // package equal to a root (okio becomes org/jetbrains/kotlin/okio/...), so under most roots every entry counts. Only
        // under io a class directly in the root package, such as org/jetbrains/kotlin/io/PathUtilsKt, is the compiler's
        // own code (the compiler has had its own io package since 2.4.20); there a relocated library sits in a package
        // below the root (org/jetbrains/kotlin/io/opentelemetry/...).
        val relocatedRoot = Regex("^org/jetbrains/kotlin/((com|org|it|net|javax|one|gnu|fi|jakarta|sun|dev|okio)/.*|io/[^/]+/.*)")
        val expectedLicense = rootProject.file("LICENSE").readText()
        val problems = mutableListOf<String>()
        licenseCarryingJars.forEach { (path, task) ->
            val jar = (project(path).tasks.getByName(task) as AbstractArchiveTask).archiveFile.get().asFile
            ZipFile(jar).use { zip ->
                fun text(name: String): String? = zip.getEntry(name)?.let { zip.getInputStream(it).bufferedReader().readText() }
                if (text("META-INF/LICENSE") != expectedLicense) {
                    problems.add("${jar.name}: META-INF/LICENSE is missing or is not the project licence")
                }
                if (text("META-INF/NOTICE")?.contains("Peter Paul Bakker, Stokpop Software Solutions") != true) {
                    problems.add("${jar.name}: META-INF/NOTICE is missing or lacks the project copyright")
                }
                if (path in jarsWithThirdPartyReport && zip.getEntry("META-INF/licenses/index.html") == null) {
                    problems.add("${jar.name}: META-INF/licenses/index.html (third-party licence report) is missing")
                }
                if (path in jarsWithThirdPartyReport) {
                    if (text("META-INF/THIRD-PARTY-NOTICES.txt") != thirdPartyNotices.get().asFile.readText()) {
                        problems.add("${jar.name}: META-INF/THIRD-PARTY-NOTICES.txt is missing or out of date")
                    }
                }
                val sbomName = when (path) {
                    ":engine", ":cli" -> "META-INF/sbom/application.cdx.json"
                    ":analyzer" -> "META-INF/sbom/engine.cdx.json"
                    else -> null
                }
                if (sbomName != null) {
                    val sbom = text(sbomName)
                    if (sbom == null) {
                        problems.add("${jar.name}: $sbomName (SBOM) is missing")
                    } else {
                        val bom = JsonSlurper().parseText(sbom) as Map<*, *>
                        val names = (bom["components"] as List<*>).map { (it as Map<*, *>)["name"] }
                        if (bom["bomFormat"] != "CycloneDX") problems.add("${jar.name}: $sbomName is not a CycloneDX document")
                        (inventory.map { it["name"] } + "kotlin-compiler-embeddable").filter { it !in names }.forEach {
                            problems.add("${jar.name}: $sbomName does not list $it")
                        }
                    }
                }
                if (path in setOf(":engine", ":cli", ":analyzer")) {
                    // The engine's entries: at the root of its own jar and of the CLI jar, under ktm-engine/ in the analyzer jar.
                    val enginePrefix = if (path == ":analyzer") "ktm-engine/" else ""
                    val compilerVersion = text("${enginePrefix}META-INF/compiler.version")?.trim()
                    if (compilerVersion != reviewedAgainst) {
                        problems.add("${jar.name}: bundles Kotlin compiler $compilerVersion, but licenses/third-party.json was reviewed against $reviewedAgainst; review the bundled libraries and update the file")
                    }
                    val engineEntries = zip.entries().asSequence().map { it.name }
                        .filter { !it.endsWith("/") && it.startsWith(enginePrefix) }.map { it.removePrefix(enginePrefix) }.toList()
                    engineEntries.filter { relocatedRoot.matches(it) }
                        .filter { name -> inventoried.none { name.startsWith(it) } }
                        .map { it.split('/').take(6).joinToString("/") }.distinct().sorted().take(20).forEach {
                            problems.add("${jar.name}: bundled library $it is not in licenses/third-party.json")
                        }
                    // The other way round: a component that is listed but no longer bundled would still be named in the
                    // notices and the SBOM, for example after a part of the compiler was left out of the jar.
                    inventory.filter { c -> (c["packages"] as List<*>).none { p -> engineEntries.any { it.startsWith(p as String) } } }.forEach {
                        problems.add("${jar.name}: licenses/third-party.json lists ${it["name"]}, but the jar bundles none of its packages; remove it")
                    }
                }
            }
        }
        // The shaded jars merge dependency NOTICE files with ApacheNoticeResourceTransformer, but Shadow drops duplicate
        // entries before a transformer sees them, so a second NOTICE would be lost silently. No dependency ships one today;
        // when one does, this fails and the merge has to be solved on purpose, for example by adding that dependency's
        // notice text to licenses/third-party/ and the inventory.
        listOf(":engine", ":cli").forEach { path ->
            project(path).configurations.getByName("runtimeClasspath").files
                .filter { it.name.endsWith(".jar") && !it.path.startsWith(rootProject.projectDir.path) }
                .forEach { dependency ->
                    ZipFile(dependency).use { zip ->
                        val notices = zip.entries().asSequence().map { it.name }.filter { Regex("(?i)^(META-INF/)?NOTICE(\\.(txt|md))?$").matches(it) }.toList()
                        if (notices.isNotEmpty()) {
                            problems.add("$path: ${dependency.name} ships $notices, which the shaded jar does not merge; carry its notice text in licenses/third-party/")
                        }
                    }
                }
        }
        // A licence text must be the licence, not a pointer to it: the notices promise the text of every licence that is not
        // the project's own Apache 2.0.
        inventory.filter { it["license"] != "Apache-2.0" }.forEach { c ->
            val file = (c["licenseText"] as String?)?.let { File(thirdPartyTexts, it) }
            if (file == null) {
                problems.add("licenses/third-party.json: ${c["name"]} is licensed under ${c["license"]} and has no licenseText")
            } else if (file.length() < 800) {
                problems.add("licenses/third-party/${file.name} is only ${file.length()} bytes, which is too short for the licence text of ${c["name"]}; it is probably a pointer")
            }
        }
        val referencedTexts = inventory.flatMap { listOfNotNull(it["licenseText"] as String?, it["noticeText"] as String?) }.toSet()
        thirdPartyTexts.list().orEmpty().filter { it !in referencedTexts }.sorted().forEach {
            problems.add("licenses/third-party/$it is not used by any component of licenses/third-party.json; remove it")
        }
        check(problems.isEmpty()) { "Licence files are incomplete:\n" + problems.joinToString("\n") { "  - $it" } }
    }
}
