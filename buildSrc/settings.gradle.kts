// The public repositories, or the mirrors that the Gradle properties mavenCentralMirror and
// pluginPortalMirror give, as in the root build's settings.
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
val pluginPortalMirror = providers.gradleProperty("pluginPortalMirror").orNull

dependencyResolutionManagement {
    repositories {
        if (mavenCentralMirror != null) maven { url = uri(mavenCentralMirror) } else mavenCentral()
        if (pluginPortalMirror != null) maven { url = uri(pluginPortalMirror) }
        else gradlePluginPortal()
    }
    versionCatalogs {
        create("libs") {
            from(files("../gradle/libs.versions.toml"))
        }
    }
}
