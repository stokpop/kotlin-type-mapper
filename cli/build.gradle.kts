import com.github.jengelman.gradle.plugins.shadow.transformers.ApacheNoticeResourceTransformer
import java.net.URI
import org.gradle.api.file.RelativePath

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    application
    id("com.gradleup.shadow") version "9.4.2"
    id("com.github.jk1.dependency-license-report") version "3.1.2"
}

dependencies {
    implementation(kotlin("stdlib"))
    implementation(project(":analyzer"))
    // The command-line tool runs the engine in-process, so the engine is a normal dependency here.
    implementation(project(":engine"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
    implementation("com.github.ajalt.clikt:clikt:5.1.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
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
    dependsOn(":verifyLicenseFiles")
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
