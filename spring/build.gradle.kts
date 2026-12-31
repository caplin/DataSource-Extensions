plugins {
    `common-library`
    id("org.jetbrains.kotlin.plugin.spring")
    id("org.jetbrains.kotlin.kapt")
}

description = "Spring Boot integration for DataSource"

dependencies {
    api(project(":reactive:datasourcex-kotlin"))
    implementation(project(":reactive:datasourcex-reactive-core"))
    api("org.springframework:spring-messaging")
    api("io.projectreactor:reactor-core")
    implementation(libs.kotlin.logging)
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    implementation("io.projectreactor.kotlin:reactor-kotlin-extensions")
    implementation("org.springframework.boot:spring-boot-starter")
    implementation("org.springframework.boot:spring-boot-starter-json")
    implementation("tools.jackson.module:jackson-module-kotlin")
    // Jackson 2 is only needed to compile the jackson2 fallback in DataSourceAutoConfiguration; it
    // is present at runtime only if the consumer adds spring-boot-jackson2.
    compileOnly("com.fasterxml.jackson.core:jackson-databind")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
    implementation("org.slf4j:slf4j-api")

    kapt(libs.spring.boot.configuration.processor)

    testImplementation(libs.mockk)
    testImplementation(libs.kotest.assertions)
    testImplementation(libs.kotest.runner)
    testImplementation(libs.turbine)
    // End-to-end SpringExtension test of the autoconfiguration + publish path.
    testImplementation(libs.kotest.extensions.spring)
    testImplementation("org.springframework.boot:spring-boot-test")
}

// This suite runs the starter against a real Liberator in a container. It is separate from `check`,
// because CI lacks a container runtime. AGENTS.md says when to run it.
testing {
    suites {
        register<JvmTestSuite>("integrationTest") {
            useJUnitJupiter()
            dependencies {
                implementation(project())
                implementation(project(":datasourcex-kotest"))
                implementation(libs.kotest.runner)
                implementation(libs.kotest.assertions)
                implementation(libs.turbine)
                implementation("org.springframework.boot:spring-boot-starter")
            }
        }
    }
}

// By default, the Kover report runs every Test task, and `check` depends on that report. This
// setting keeps the container suite out of `check`.
kover { currentProject { instrumentation { disabledForTestTasks.add("integrationTest") } } }

val prepareReadme =
    tasks.register<Copy>("prepareReadme") {
        from(layout.projectDirectory.file("README.md"))
        expand("springBootVersion" to libs.versions.springBoot.get())
        into(layout.buildDirectory.dir("readme"))
    }

dokka {
    dokkaSourceSets.configureEach {
        includes.from(prepareReadme.map { it.destinationDir.resolve("README.md") })
    }
}

apiValidation { ignoredPackages.add("com.caplin.integration.datasourcex.spring.internal") }
