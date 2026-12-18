import com.github.jengelman.gradle.plugins.shadow.transformers.ApacheNoticeResourceTransformer

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-library`
    id("com.gradleup.shadow") version "9.6.1"
    id("com.github.jk1.dependency-license-report") version "3.1.6"
}

dependencies {
    implementation(kotlin("stdlib"))
    api(project(":model"))
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.21")
    implementation("org.jetbrains.kotlin:kotlin-scripting-compiler-embeddable:2.4.21")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.4.21")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("org.junit.jupiter:junit-jupiter:6.1.3")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    compilerOptions {
        // The K1 analysis API is opt-in since Kotlin 2.4.20.
        optIn.addAll(
            "org.jetbrains.kotlin.K1Deprecation",
            "org.jetbrains.kotlin.CoreEnvironmentDeprecation",
            "org.jetbrains.kotlin.config.MessageCollectorAccess",
            "org.jetbrains.kotlin.compiler.plugin.ExperimentalCompilerApi",
        )
    }
}

tasks.test {
    useJUnitPlatform()
}

// The engine is not published on its own: it is embedded as one self-contained jar in the
// :analyzer artifact and loaded there in a private classloader.
// The report plugin does not remove files of earlier runs; stale per-jar licence folders would end up in the jar.
tasks.named("generateLicenseReport") {
    doFirst { delete(layout.buildDirectory.dir("reports/dependency-license")) }
}

tasks.shadowJar {
    archiveBaseName.set("kotlin-type-mapper-engine")
    archiveClassifier.set("all")
    mergeServiceFiles()
    // Keep only the project's own LICENSE: a dependency's LICENSE must not replace it.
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
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    // The K1 analysis never loads these parts of the compiler (list and reason in the root build file).
    // Keep EngineJarContentTest in step with it.
    @Suppress("UNCHECKED_CAST")
    exclude(rootProject.extra["k1UnusedCompilerParts"] as List<String>)
}
