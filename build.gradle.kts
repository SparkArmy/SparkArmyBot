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

tasks.withType<org.gradle.api.tasks.testing.Test> {
    useJUnitPlatform()
    // Added: the Byte Buddy version of MockK does not officially know Java 25; without this, final
    // classes of the bot cannot be mocked and their real code runs instead.
    systemProperty("net.bytebuddy.experimental", "true")
}


