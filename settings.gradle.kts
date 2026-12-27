// The default repositories. Each Gradle property below replaces one with a mirror at the
// URL it gives, for builds without internet access. buildSrc/settings.gradle.kts reads the first two.
// - mavenCentralMirror: Maven Central
// - pluginPortalMirror: the Gradle Plugin Portal
// - caplinReleaseMirror: the Caplin release repository in Artifactory, for builds outside Caplin
pluginManagement {
    repositories {
        val pluginPortalMirror = providers.gradleProperty("pluginPortalMirror").orNull
        val mavenCentralMirror = providers.gradleProperty("mavenCentralMirror").orNull
        if (pluginPortalMirror != null) maven { url = uri(pluginPortalMirror) }
        else gradlePluginPortal()
        if (mavenCentralMirror != null) maven { url = uri(mavenCentralMirror) }
    }
}

val mavenCentralMirror = providers.gradleProperty("mavenCentralMirror").orNull

dependencyResolutionManagement {
    repositories {
        if (mavenCentralMirror != null) maven { url = uri(mavenCentralMirror) } else mavenCentral()
        maven {
            url =
                uri(
                    providers.gradleProperty("caplinReleaseMirror").orNull
                        ?: "https://artifactory.caplin.com/artifactory/caplin-release",
                )
            val artifactoryUsername: String? by settings
            val artifactoryPassword: String? by settings
            val username = artifactoryUsername ?: System.getenv("ARTIFACTORY_USERNAME")
            val password = artifactoryPassword ?: System.getenv("ARTIFACTORY_PASSWORD")
            // The repository is readable anonymously; credentials are sent only when given.
            if (username != null && password != null) {
                credentials {
                    this.username = username
                    this.password = password
                }
            }
        }
    }
}

rootProject.name = "datasourcex"

include("util")

project(":util").name = "datasourcex-util"

include("reactive:core")

project(":reactive:core").projectDir = file("reactive/datasource/core")

project(":reactive:core").name = "datasourcex-reactive-core"

include("reactive:api")

project(":reactive:api").projectDir = file("reactive/datasource/api")

project(":reactive:api").name = "datasourcex-reactive-api"

include("reactive:java-flow")

project(":reactive:java-flow").projectDir = file("reactive/datasource/java-flow")

project(":reactive:java-flow").name = "datasourcex-java-flow"

include("reactive:kotlin")

project(":reactive:kotlin").projectDir = file("reactive/datasource/kotlin")

project(":reactive:kotlin").name = "datasourcex-kotlin"

include("reactive:reactivestreams")

project(":reactive:reactivestreams").projectDir = file("reactive/datasource/reactivestreams")

project(":reactive:reactivestreams").name = "datasourcex-reactivestreams"

include("reactive:streamlink")

project(":reactive:streamlink").projectDir = file("reactive/streamlink/kotlin")

project(":reactive:streamlink").name = "sl4jx-kotlin"

include("kotest")

project(":kotest").name = "datasourcex-kotest"

include("spring")

project(":spring").name = "spring-boot-starter-datasource"

include("version-catalog")

project(":version-catalog").name = "datasourcex-version-catalog"

include("api-docs")

include("examples:spring-java")

include("examples:spring-kotlin")

include("examples:spring-kotlin-chat")
