// Public repositories by default; Caplin's Artifactory with the Gradle property `caplinProxy`, as in
// the root build's settings.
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
      maven { url = uri("https://artifactory.caplin.com/artifactory/gradle-plugins") }
      maven { url = uri("https://artifactory.caplin.com/artifactory/repo1") }
    } else {
      mavenCentral()
      gradlePluginPortal()
    }
  }
  versionCatalogs {
    create("libs") {
      from(files("../gradle/libs.versions.toml"))
    }
  }
}
