plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

kotlin {
    jvmToolchain(25)
    compilerOptions {
    }
}

repositories {
    mavenCentral()
}

dependencies {
    implementation(libs.bundles.jda)
    runtimeOnly(libs.jda.bc.typesafe.runtime)
    implementation(libs.bundles.data)
    implementation(libs.bundles.logging)

    implementation(platform(libs.data.exposed.bom))
    implementation(libs.bundles.data.exposed)
    // Added: only the module for the Twitch API, not the whole library
    implementation(libs.twitch4j.helix)

    testImplementation(libs.test.junit.jupiter)
    testImplementation(libs.test.mockk)
    testImplementation(libs.test.h2)
    testRuntimeOnly(libs.test.junit.platform.launcher)
}

// Added: fixed versions of all libraries in gradle.lockfile. twitch4j only asks for a range of Jackson versions,
// so every build had to ask Maven Central which ones exist, and failed if that was refused.
// After changing a library: ./gradlew dependencies --write-locks
// Without that, a newer version fails the build, but an older one is silently ignored.
dependencyLocking {
    lockMode = LockMode.STRICT
}
configurations.matching {
    it.name in setOf("compileClasspath", "runtimeClasspath", "testCompileClasspath", "testRuntimeClasspath")
}.configureEach {
    resolutionStrategy.activateDependencyLocking()
}

tasks.withType<org.gradle.api.tasks.testing.Test> {
    useJUnitPlatform()
    // Added: the Byte Buddy version of MockK does not officially know Java 25; without this, final
    // classes of the bot cannot be mocked and their real code runs instead.
    systemProperty("net.bytebuddy.experimental", "true")
}

// Added: makes the jar startable with `java -jar`. The libraries stay separate files in libs/ next to it,
// because merging them into one jar would break files several of them contain (e.g. of Flyway).
tasks.jar {
    val libraries = configurations.runtimeClasspath.map { files -> files.joinToString(" ") { "libs/${it.name}" } }
    inputs.property("libraries", libraries)
    manifest { attributes("Main-Class" to "de.sparkarmy.Main") }
    doFirst { manifest.attributes("Class-Path" to libraries.get()) }
}

// Added: everything a server needs, used for the zip and the Docker image.
// Contains no config.json, only an example, so an update never overwrites the real one.
val serverFiles = copySpec {
    from(tasks.jar)
    from(configurations.runtimeClasspath) { into("libs") }
    from("deploy/pterodactyl/logback.xml") { into("configs/config") }
    from("src/main/resources/config.json") {
        into("configs/config")
        rename { "config.example.json" }
    }
}

// Added: the files the Dockerfile copies into the image.
tasks.register<Sync>("dockerFiles") {
    group = "distribution"
    description = "Collects the files for the Docker image."
    // Two libraries with the same file name would silently replace each other.
    duplicatesStrategy = DuplicatesStrategy.FAIL
    with(serverFiles)
    into(layout.buildDirectory.dir("docker"))
}

// Added: the alternative without a Docker image, to be uploaded and unpacked in Pterodactyl.
tasks.register<Zip>("pterodactylZip") {
    group = "distribution"
    description = "Packs the bot, its libraries and example settings for Pterodactyl."
    archiveFileName = "SparkArmyBot-pterodactyl.zip"
    destinationDirectory = layout.buildDirectory.dir("distributions")
    duplicatesStrategy = DuplicatesStrategy.FAIL
    with(serverFiles)
}
