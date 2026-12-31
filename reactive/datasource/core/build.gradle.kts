plugins {
    `common-library`
    alias(libs.plugins.jmh)
}

description = "Common private implementation for Reactive DataSource extensions"

dependencies {
    api(project(":datasourcex-util"))
    api(project(":reactive:datasourcex-reactive-api"))
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    implementation(libs.kotlin.logging)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-slf4j")
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")
    implementation(libs.kotlin.collections.immutable)
    implementation("org.slf4j:slf4j-api")

    testRuntimeOnly("org.slf4j:slf4j-simple")
    testImplementation(libs.mockk)
    testImplementation(libs.kotest.assertions)
    testImplementation(libs.kotest.runner)
    testImplementation(libs.turbine)

    jmh(libs.jmh.core)
    jmh(libs.jmh.generator)
}

jmh {
    duplicateClassesStrategy.set(DuplicatesStrategy.EXCLUDE)
    includes.addAll(providers.gradleProperty("jmhIncludes").map { listOf(it) }.orElse(emptyList()))
}

// The benchmarks use the internal classes of the module.
kotlin.target.compilations {
    named("jmh") { associateWith(getByName("main")) }
}

apiValidation { ignoredPackages.add("com.caplin.integration.datasourcex.reactive.core") }
