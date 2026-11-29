import groovy.json.JsonSlurper
import java.time.Year
import java.util.zip.ZipFile

plugins {
    kotlin("jvm") version "2.4.10" apply false
    kotlin("plugin.serialization") version "2.4.10" apply false
    id("com.github.hierynomus.license") version "0.16.1" apply false
    id("com.vanniktech.maven.publish") version "0.37.0" apply false
}

// Parts of the Kotlin compiler that the K1 analysis never loads: code generation, the K2 frontend and the
// JS, Wasm and Native backends. The shaded engine and CLI jars leave them out. The list is deliberate:
// pruning by what one run happened to load silently changed results on other inputs.
extra["k1UnusedCompilerParts"] = listOf(
    "org/jetbrains/kotlin/fir/**",
    "org/jetbrains/kotlin/backend/**",
    "org/jetbrains/kotlin/ir/**",
    "org/jetbrains/kotlin/psi2ir/**",
    "org/jetbrains/kotlin/js/**",
    "org/jetbrains/kotlin/wasm/**",
    "org/jetbrains/kotlin/konan/**",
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
            compilerOptions {
                jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
            }
        }
    }
    plugins.withType<JavaPlugin> {
        extensions.configure<JavaPluginExtension>("java") {
            sourceCompatibility = JavaVersion.VERSION_17
            targetCompatibility = JavaVersion.VERSION_17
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

tasks.register("verifyLicenseFiles") {
    group = "verification"
    description = "Checks that the distributed jars carry LICENSE, NOTICE and the third-party licence report."
    licenseCarryingJars.forEach { (path, task) -> dependsOn("$path:$task") }
    inputs.files(thirdPartyInventory)
    doLast {
        val inventory = thirdPartyComponents()
        val reviewedAgainst = (JsonSlurper().parse(thirdPartyInventory) as Map<*, *>)["reviewedAgainstKotlin"]
        val inventoried = inventory.flatMap { (it["packages"] as List<*>).map { p -> p as String } }
        // Roots under which the compiler jars relocate the libraries they bundle.
        val relocatedRoot = Regex("^org/jetbrains/kotlin/(com|org|it|net|io|javax|one|gnu|fi|jakarta|sun|dev|okio)/.*")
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
                if (path in setOf(":engine", ":cli")) {
                    val compilerVersion = text("META-INF/compiler.version")?.trim()
                    if (compilerVersion != reviewedAgainst) {
                        problems.add("${jar.name}: bundles Kotlin compiler $compilerVersion, but licenses/third-party.json was reviewed against $reviewedAgainst; review the bundled libraries and update the file")
                    }
                    zip.entries().asSequence().map { it.name }.filter { !it.endsWith("/") && relocatedRoot.matches(it) }
                        .filter { name -> inventoried.none { name.startsWith(it) } }
                        .map { it.split('/').take(6).joinToString("/") }.distinct().sorted().take(20).forEach {
                            problems.add("${jar.name}: bundled library $it is not in licenses/third-party.json")
                        }
                }
            }
        }
        check(problems.isEmpty()) { "Licence files are incomplete:\n" + problems.joinToString("\n") { "  - $it" } }
    }
}
