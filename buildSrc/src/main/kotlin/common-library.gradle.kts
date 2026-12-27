import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import org.gradle.api.file.DuplicatesStrategy.WARN

plugins {
    id("common-maven")
    kotlin("jvm")
    `java-library`
    idea
    id("org.jetbrains.kotlinx.kover")
    id("org.jetbrains.kotlinx.binary-compatibility-validator")
    id("com.diffplug.spotless")
    id("dokka-offline")
    id("io.spring.dependency-management")
}

val libs = extensions.getByType<VersionCatalogsExtension>().named("libs")
val ktfmtVersion = libs.findVersion("ktfmt").get().requiredVersion
val kotlinVersion = libs.findVersion("kotlin").get().requiredVersion
val springBootVersion = libs.findVersion("springBoot").get().requiredVersion

extra["kotlin.version"] = kotlinVersion

dependencyManagement {
    imports { mavenBom("org.springframework.boot:spring-boot-dependencies:$springBootVersion") }
}

spotless {
    kotlin {
        ktfmt(ktfmtVersion).kotlinlangStyle().configure {
            it.setTrailingCommaManagementStrategy(
                com.diffplug.spotless.kotlin.KtfmtStep.TrailingCommaManagementStrategy.COMPLETE,
            )
        }
        target("src/**/*.kt")
    }
    kotlinGradle {
        ktfmt(ktfmtVersion).kotlinlangStyle().configure {
            it.setTrailingCommaManagementStrategy(
                com.diffplug.spotless.kotlin.KtfmtStep.TrailingCommaManagementStrategy.COMPLETE,
            )
        }
        target("*.gradle.kts")
    }
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
    withSourcesJar()
}

kotlin {
    compilerOptions {
        freeCompilerArgs.addAll(
            "-opt-in=kotlin.RequiresOptIn",
            // Marks each published function as must-use. A consumer that runs the checker then sees
            // each ignored result. @IgnorableReturnValue exempts a function.
            "-Xreturn-value-checker=full",
            "-Xwarning-level=RETURN_VALUE_NOT_USED:error",
            "-Xwarning-level=RETURN_VALUE_NOT_USED_COERCION:error",
        )
    }
}

tasks.jar { duplicatesStrategy = WARN }

tasks.test {
    useJUnitPlatform()
    reports { junitXml.required.set(true) }
}

dokka {
    dokkaSourceSets {
        configureEach {
            sourceLink {
                localDirectory = rootDir
                remoteUrl.set(uri("https://github.com/caplin/DataSource-Extensions/tree/main"))
            }
        }
    }
}

mavenPublishing {
    configure(
        KotlinJvm(
            javadocJar = JavadocJar.Dokka("dokkaGeneratePublicationHtml"),
            sourcesJar = true,
        ),
    )
}

publishing {
    publications {
        withType<MavenPublication> {
            versionMapping { allVariants { fromResolutionResult() } }
        }
    }
}

sourceSets {
    create("samples") {
        compileClasspath += main.get().output
        runtimeClasspath += main.get().output
    }
}

val samplesImplementation: Configuration by configurations.getting {
    extendsFrom(configurations.implementation.get())
}
