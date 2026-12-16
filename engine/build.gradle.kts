plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    `java-library`
    id("com.gradleup.shadow") version "9.4.2"
}

dependencies {
    implementation(kotlin("stdlib"))
    api(project(":model"))
    implementation("org.jetbrains.kotlin:kotlin-compiler-embeddable:2.4.10")
    implementation("org.jetbrains.kotlin:kotlin-scripting-compiler-embeddable:2.4.10")
    implementation("org.jetbrains.kotlin:kotlin-reflect:2.4.10")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.12.0")

    testImplementation("org.junit.jupiter:junit-jupiter:5.14.4")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
}

// The engine is not published on its own: it is embedded as one self-contained jar in the
// :analyzer artifact and loaded there in a private classloader.
tasks.shadowJar {
    archiveBaseName.set("kotlin-type-mapper-engine")
    archiveClassifier.set("all")
    mergeServiceFiles()
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
    // The K1 analysis never loads these parts of the compiler (list and reason in the root build file).
    // Keep EngineJarContentTest in step with it.
    @Suppress("UNCHECKED_CAST")
    exclude(rootProject.extra["k1UnusedCompilerParts"] as List<String>)
}
