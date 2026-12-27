// Dokka without the network, so the docs build on runners without internet access.
// The links to the JDK, the Kotlin standard library and kotlinx.coroutines stay: Dokka reads their
// package-lists from gradle/dokka, copies of what those sites serve, instead of fetching them.
// Refresh a copy from its site when its library's API changes in a way the docs should link to:
// - jdk/element-list: https://docs.oracle.com/en/java/javase/17/docs/api/element-list
// - kotlin-stdlib/package-list: https://kotlinlang.org/api/core/package-list
// - kotlinx-coroutines/package-list: https://kotlinlang.org/api/kotlinx.coroutines/package-list

plugins { id("org.jetbrains.dokka") }

val packageLists = isolated.rootProject.projectDirectory.dir("gradle/dokka")

dokka {
    // Fetch nothing: a link whose package-list is not local is dropped rather than downloaded.
    dokkaPublications.configureEach { offlineMode.set(true) }

    dokkaSourceSets.configureEach {
        jdkVersion.set(17)
        // Dokka's own links, registered under these names.
        externalDocumentationLinks.named("jdk") {
            packageListUrl.set(packageLists.file("jdk/element-list").asFile.toURI())
        }
        externalDocumentationLinks.named("kotlinStdlib") {
            packageListUrl.set(packageLists.file("kotlin-stdlib/package-list").asFile.toURI())
        }
        externalDocumentationLinks.register("coroutines") {
            url = uri("https://kotlinlang.org/api/kotlinx.coroutines/")
            packageListUrl.set(packageLists.file("kotlinx-coroutines/package-list").asFile.toURI())
        }
    }
}
