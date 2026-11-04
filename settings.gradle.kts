// Public repositories by default, so the build works anywhere, GitHub's mirror included. With the
// Gradle property `caplinProxy` (GitLab CI sets it) every plugin and dependency comes through
// Caplin's
// Artifactory instead, so the build works on CI runners that can reach only Caplin's hosts.
pluginManagement {
  repositories {
    if (providers.gradleProperty("caplinProxy").isPresent) {
      // Mirror for the Gradle Plugin Portal
      maven { url = uri("https://artifactory.caplin.com/artifactory/gradle-plugins") }
      // Mirror for Maven Central
      maven { url = uri("https://artifactory.caplin.com/artifactory/repo1") }
    } else {
      gradlePluginPortal()
    }
  }
}

dependencyResolutionManagement {
  repositories {
    if (providers.gradleProperty("caplinProxy").isPresent) {
      // Mirror for Maven Central
      maven { url = uri("https://artifactory.caplin.com/artifactory/repo1") }
    } else {
      mavenCentral()
    }
    maven {
      url = uri("https://artifactory.caplin.com/artifactory/caplin-release")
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
