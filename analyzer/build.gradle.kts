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

tasks.processResources {
    from(engineJar) {
        into("ktm-engine")
        rename { "engine.jar" }
    }
    from(stdlibJar) {
        into("ktm-engine")
        rename { "stdlib.jar" }
    }
}

tasks.test {
    useJUnitPlatform()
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

kotlin {
    target {
        compilations.getByName("engineOnClasspathTest").associateWith(compilations.getByName("main"))
    }
}

tasks.check {
    dependsOn(testing.suites.named("engineOnClasspathTest"))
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
