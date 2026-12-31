plugins { `common-reactive-library` }

description = "Kotlin based Reactive DataSource extensions"

dependencies {
    api(project(":reactive:datasourcex-reactive-api"))
    api("org.jetbrains.kotlinx:kotlinx-coroutines-core")

    implementation(project(":reactive:datasourcex-reactive-core"))
    implementation("org.jetbrains.kotlin:kotlin-stdlib-jdk8")

    testRuntimeOnly("org.slf4j:slf4j-simple")
    testImplementation(libs.mockk)
    testImplementation(libs.kotest.assertions)
    testImplementation(libs.kotest.runner)
    testImplementation(libs.turbine)
}

// This suite runs against two real Liberators in containers. It is separate from `check`, because
// CI lacks a container runtime. AGENTS.md says when to run it.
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
                runtimeOnly("org.slf4j:slf4j-simple")
            }
            // The Cached Container of FetchedMeasurement does not fit in the default heap of 512
            // MB.
            targets.configureEach { testTask.configure { maxHeapSize = "2g" } }
        }
    }
}

// By default, the Kover report runs every Test task, and `check` depends on that report. This
// setting keeps the container suite out of `check`.
kover { currentProject { instrumentation { disabledForTestTasks.add("integrationTest") } } }

tasks.generateApi { publisherType = "kotlin" }

dokka {
    dokkaSourceSets.configureEach {
        includes.from("README.md")
        samples.from(layout.projectDirectory.dir("src/samples/kotlin"))
    }
}
