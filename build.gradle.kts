import java.time.Year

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

