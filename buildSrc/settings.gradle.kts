// Only Caplin's Artifactory: do not add Maven Central or the Gradle Plugin Portal, so the build
// works on CI runners that can reach only Caplin's hosts.
pluginManagement {
  repositories {
    // Mirror for the Gradle Plugin Portal
    maven { url = uri("https://artifactory.caplin.com/artifactory/gradle-plugins") }
    // Mirror for Maven Central
    maven { url = uri("https://artifactory.caplin.com/artifactory/repo1") }
  }
}

dependencyResolutionManagement {
  repositories {
    maven { url = uri("https://artifactory.caplin.com/artifactory/gradle-plugins") }
    maven { url = uri("https://artifactory.caplin.com/artifactory/repo1") }
  }
  versionCatalogs {
    create("libs") {
      from(files("../gradle/libs.versions.toml"))
    }
  }
}
