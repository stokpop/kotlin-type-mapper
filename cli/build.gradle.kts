import com.github.jengelman.gradle.plugins.shadow.transformers.ApacheNoticeResourceTransformer
import java.net.URI
import org.gradle.api.file.RelativePath

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
    id("com.gradleup.shadow") version "9.6.1"
    id("com.github.jk1.dependency-license-report") version "3.1.6"
}

dependencies {
    implementation(kotlin("stdlib"))
    implementation(project(":analyzer"))
    // The command-line tool runs the engine in-process, so the engine is a normal dependency here.
    implementation(project(":engine"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("com.github.ajalt.clikt:clikt:5.2.1")

    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// Runs the built artifacts on real JDKs. Not part of check, because it needs all of them installed.
val compatibility: SourceSet by sourceSets.creating

dependencies {
    "compatibilityImplementation"(project(":analyzer"))
}

val compatibilityTest = tasks.register<Test>("compatibilityTest") {
    group = "verification"
    description = "Runs the CLI jar and the library on each Java version in -PcompatibilityJavaVersions."
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    useJUnitPlatform { includeTags("compatibility") }

    val versions = providers.gradleProperty("compatibilityJavaVersions").getOrElse("8,11,17,25")
        .split(",").map { it.trim().toInt() }
    val launchers = versions.associateWith { version ->
        javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(version)) }
    }
    // It tests the installed JDKs, which Gradle does not track, so earlier results are never reused
    outputs.upToDateWhen { false }
    // The test compiles a library with --release 21, which needs a JDK of at least that version
    javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(25)) })
    val cliJar = tasks.shadowJar.flatMap { it.archiveFile }
    val libraryClasspath = compatibility.runtimeClasspath
    dependsOn(tasks.shadowJar, compatibility.classesTaskName)
    doFirst {
        systemProperty("ktm.cli.jar", cliJar.get().asFile.path)
        systemProperty("ktm.library.classpath", libraryClasspath.asPath)
        systemProperty(
            "ktm.java.executables",
            launchers.entries.joinToString(File.pathSeparator) { it.value.get().executablePath.asFile.path }
        )
    }
}

tasks.test {
    useJUnitPlatform { excludeTags("compatibility") }
    // An own temp directory for the test JVM, set before it starts, so a test that checks for files in it sees only its
    // own files and not those of other processes, for example the analyzer tests of a parallel build.
    val testTemp = layout.buildDirectory.dir("test-tmp")
    doFirst { testTemp.get().asFile.mkdirs() }
    jvmArgs("-Djava.io.tmpdir=${testTemp.get().asFile.path}")
    // The built shaded jar, which PackagedCliTest runs: it is what a user downloads.
    val cliJar = tasks.shadowJar.flatMap { it.archiveFile }
    dependsOn(tasks.shadowJar)
    doFirst { systemProperty("ktm.cli.jar", cliJar.get().asFile.path) }
}

// One check over all distributed jars; it builds them, so it is attached to this module only.
tasks.check {
    dependsOn(":verifyLicenseFiles", ":verifyJavaVersion")
}

application {
    mainClass.set("nl.stokpop.typemapper.cli.TypeMapperKt")
}

// The report plugin does not remove files of earlier runs; stale per-jar licence folders would end up in the jar.
tasks.named("generateLicenseReport") {
    doFirst { delete(layout.buildDirectory.dir("reports/dependency-license")) }
}

tasks.shadowJar {
    archiveBaseName.set("kotlin-type-mapper-cli")
    archiveClassifier.set("all")
    mergeServiceFiles()
    // The engine's classes are bundled directly; the copy embedded in :analyzer would ship it twice.
    exclude("ktm-engine/**", "ktm-support/**")
    // The engine is bundled directly, so its SBOM is the one in the analyzer jar's copy of the same document.
    exclude("META-INF/sbom/engine.cdx.json")
    // Same compiler parts as the engine jar leaves out (list in the root build file).
    @Suppress("UNCHECKED_CAST")
    exclude(rootProject.extra["k1UnusedCompilerParts"] as List<String>)
    // Keep only the project's own LICENSE: a dependency's LICENSE (for example JNA's) must not replace it.
    // Dependency NOTICE files are merged into one NOTICE; their licences are in the report below.
    val projectLicense = rootProject.file("LICENSE").absoluteFile
    exclude { it.path == "META-INF/LICENSE" && it.file.absoluteFile != projectLicense }
    transform(ApacheNoticeResourceTransformer::class.java) {
        addHeader.set(false)
        organizationName.set("Stokpop Software Solutions")
        organizationURL.set("https://github.com/stokpop/kotlin-type-mapper")
    }
    dependsOn("generateLicenseReport")
    dependsOn(":generateThirdPartyNotices")
    from(rootProject.layout.buildDirectory.file("third-party/THIRD-PARTY-NOTICES.txt")) { into("META-INF") }
    from(layout.buildDirectory.dir("reports/dependency-license")) { into("META-INF/licenses") }
}

tasks.jar {
    archiveBaseName.set("kotlin-type-mapper-cli")
}

tasks.register("downloadMemoryCheck") {
    description = "Downloads the memory-check test project source if it does not exist yet."
    val targetDir = layout.buildDirectory.dir("memory-check").get().asFile
    val archiveFile = layout.buildDirectory.file("tmp/memory-check-main.tar.gz").get().asFile
    onlyIf { !targetDir.resolve("src/main/kotlin").exists() }
    doLast {
        targetDir.mkdirs()
        archiveFile.parentFile.mkdirs()

        URI.create("https://github.com/stokpop/memory-check/archive/refs/heads/master.tar.gz")
            .toURL()
            .openStream().use { input ->
                archiveFile.outputStream().use { output -> input.copyTo(output) }
            }

        copy {
            from(tarTree(resources.gzip(archiveFile)))
            into(targetDir)
            includeEmptyDirs = false
            eachFile {
                val segments = relativePath.segments
                if (segments.size <= 1) {
                    exclude()
                } else {
                    relativePath = RelativePath(true, *segments.drop(1).toTypedArray())
                }
            }
        }
    }
}

tasks.named<JavaExec>("run") {
    dependsOn("downloadMemoryCheck")
    // Default: analyze memory-check and write to typemapper-output.json
    val memoryCheck = file("${layout.buildDirectory.get()}/memory-check/src/main/kotlin")
    args = listOf("analyze", "--output", "typemapper-output.json", memoryCheck.absolutePath)
}
