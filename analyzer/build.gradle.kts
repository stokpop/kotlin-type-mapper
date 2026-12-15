plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-library`
    id("com.vanniktech.maven.publish")
}

// The engine (Analysis API and its libraries) is embedded as a resource, not a dependency: it must
// never appear on the classpath of the application that uses this library.
val engineJar: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

// The plain Kotlin standard library, embedded next to the engine: it is what the analysed code sees. The shaded
// engine jar bundles the whole compiler and must not be the analysed project's classpath.
val stdlibJar: Configuration by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
    isTransitive = false
}

dependencies {
    engineJar(project(path = ":engine", configuration = "shadowRuntimeElements"))
    stdlibJar(kotlin("stdlib"))
    implementation(kotlin("stdlib"))
    api(project(":model"))
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

// The compiler's extension descriptors as a small jar: the compiler reads them by path, so they are written to disk
// when the engine starts (see EmbeddedEngine).
val pluginRootJar by tasks.registering(Zip::class) {
    dependsOn(engineJar)
    from({ engineJar.files.map { zipTree(it) } }) {
        include("META-INF/extensions/*.xml")
    }
    archiveFileName.set("plugin-root.jar")
    destinationDirectory.set(layout.buildDirectory.dir("ktm-support"))
}

tasks.processResources {
    dependsOn(engineJar)
    // The engine's entries are stored as they are under ktm-engine/, so IsolatedEngine can load them in place.
    // Their paths do not match their packages there, so they are not visible on a consumer's classpath.
    from({ engineJar.files.map { zipTree(it) } }) {
        into("ktm-engine")
        exclude("META-INF/MANIFEST.MF", "META-INF/maven/**", "META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    }
    from(stdlibJar) {
        into("ktm-support")
        rename { "stdlib.jar" }
    }
    from(pluginRootJar) {
        into("ktm-support")
    }
    // The embedded engine is third-party code: carry its licence report in the analyzer jar too.
    dependsOn(":engine:generateLicenseReport")
    from(project(":engine").layout.buildDirectory.dir("reports/dependency-license")) { into("META-INF/licenses") }
    dependsOn(":generateThirdPartyNotices")
    dependsOn(":engine:generateSbom")
    from(project(":engine").layout.buildDirectory.file("sbom/application.cdx.json")) {
        into("META-INF/sbom")
        rename { "engine.cdx.json" }
    }
    from(rootProject.layout.buildDirectory.file("third-party/THIRD-PARTY-NOTICES.txt")) { into("META-INF") }
}

tasks.test {
    useJUnitPlatform()
    // The engine as a plain jar, for the tests of an explicitly given engine classpath.
    dependsOn(engineJar)
    systemProperty("ktm.engine.jar", engineJar.singleFile.path)
}

// Tests that need the engine on the classpath, which the normal tests deliberately do not have.
testing {
    suites {
        register<JvmTestSuite>("engineOnClasspathTest") {
            useJUnitJupiter("5.14.4")
            dependencies {
                implementation(project())
                implementation(project(":engine"))
            }
        }
    }
}

// Tests against the packaged jar, as a consumer has it: the build output directories are not on this classpath.
testing {
    suites {
        register<JvmTestSuite>("packagedJarTest") {
            useJUnitJupiter("5.14.4")
            dependencies {
                implementation(files(tasks.jar))
                implementation(project(":model"))
                implementation("org.jetbrains.kotlin:kotlin-stdlib:2.4.10")
                implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")
            }
        }
    }
}

kotlin {
    target {
        compilations.getByName("engineOnClasspathTest").associateWith(compilations.getByName("main"))
    }
}

tasks.check {
    dependsOn(testing.suites.named("engineOnClasspathTest"), testing.suites.named("packagedJarTest"))
}

mavenPublishing {
    publishToMavenCentral()
    signAllPublications()

    coordinates(
        groupId = project.group.toString(),
        artifactId = "kotlin-type-mapper-analyzer",
        version = project.version.toString()
    )

    pom {
        name.set("kotlin-type-mapper-analyzer")
        description.set("Kotlin compiler-based call-site and type-hierarchy extractor for PMD Kotlin rule analysis.")
        url.set("https://github.com/stokpop/kotlin-type-mapper")
        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
                distribution.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("stokpop")
                name.set("Peter Paul Bakker")
                url.set("https://github.com/stokpop")
            }
        }
        scm {
            url.set("https://github.com/stokpop/kotlin-type-mapper")
            connection.set("scm:git:git://github.com/stokpop/kotlin-type-mapper.git")
            developerConnection.set("scm:git:ssh://git@github.com/stokpop/kotlin-type-mapper.git")
        }
    }
}
