plugins {
    kotlin("jvm") version "2.5.0"
    kotlin("plugin.serialization") version "2.5.0"
    id("com.gradleup.shadow") version "9.6.1"
    application
}

group = "bayern.kickner"
version = "0.3.0"

repositories {
    mavenCentral()
    maven {
        name = "nexus421MavenReleases"
        url = uri("https://maven.kickner.bayern/releases")
    }
}

val ktorVersion = "3.6.3"

// Exact versions of every dependency, transitive ones included, are pinned in gradle.lockfile.
// After a version change run `./gradlew dependencies --write-locks`.
dependencyLocking {
    lockAllConfigurations()
}

dependencies {
    implementation("bayern.kickner:Klogger:0.5.0")

    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-cio:$ktorVersion")
    implementation("io.ktor:ktor-server-html-builder:$ktorVersion")
    implementation("io.ktor:ktor-client-core:$ktorVersion")
    implementation("io.ktor:ktor-client-cio:$ktorVersion")
    implementation("org.jetbrains.kotlinx:kotlinx-html-jvm:0.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")

    testImplementation("io.kotest:kotest-runner-junit5:5.9.1")
    testImplementation("io.kotest:kotest-assertions-core:5.9.1")
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testImplementation("io.ktor:ktor-client-mock:$ktorVersion")
}

kotlin {
    // The vendor is pinned as well, so toolchain resolution cannot substitute another distribution
    jvmToolchain {
        languageVersion.set(JavaLanguageVersion.of(25))
        vendor.set(JvmVendorSpec.AMAZON)
    }
}

application {
    mainClass.set("bayern.kickner.argos.MainKt")
}

tasks.shadowJar {
    archiveFileName.set("argos.jar")
    // Shadow's default EXCLUDE drops duplicate service files before mergeServiceFiles() sees them
    duplicatesStrategy = DuplicatesStrategy.INCLUDE
    mergeServiceFiles()
    filesNotMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    }
    manifest {
        // Main.kt reads the version from here
        attributes("Main-Class" to "bayern.kickner.argos.MainKt", "Implementation-Version" to project.version)
    }
}

tasks.test {
    useJUnitPlatform()
}
