description = "Skorm JDBC connector"

plugins {
    `java-library`
    alias(libs.plugins.jvm) // for Kotlin tests
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

dependencies {
    api(project(":skorm-core"))
    implementation(libs.slf4j.api)
    implementation(libs.commons.lang3)
    implementation(libs.kotlinx.datetime)
    implementation(libs.commons.collections4)

    testImplementation(libs.junit.jupiter.api)
    testImplementation(libs.mockito.junit.jupiter)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.junit.jupiter)

    testRuntimeOnly(libs.slf4j.simple)
    testRuntimeOnly(libs.h2)
    testRuntimeOnly(libs.postgresql)
    testRuntimeOnly(libs.junit.jupiter.engine)
    testRuntimeOnly(libs.junit.platform.launcher)
}

tasks.test {
    useJUnitPlatform()
    // a skipped run is no result for the next one
    inputs.property("SKORM_SKIP_PG_TESTS", providers.environmentVariable("SKORM_SKIP_PG_TESTS").orElse(""))
}

