rootProject.name = "Simple Chat Rust"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

include(":android-app")
project(":android-app").projectDir = file("android-app")

// Source dependency until Simple UI publishes an Android artifact. Both app
// variants use the same module; no renderer copy is kept in this repository.
val simpleUiRoot = providers.gradleProperty("simpleUiRoot")
    .orElse(providers.environmentVariable("SIMPLE_UI_ROOT"))
    .map { file(it) }
    .getOrElse(file("../Simple_UI"))
val simpleUiAndroid = simpleUiRoot.resolve("oc-ui-android")
check(simpleUiAndroid.resolve("build.gradle.kts").isFile) {
    "Simple UI Android library not found at $simpleUiAndroid; set -PsimpleUiRoot or SIMPLE_UI_ROOT."
}
// The shared Android library is part of this product's UI surface. Pin its
// expected commit when a git checkout is present so an unrelated local edit or
// a stale sibling checkout cannot silently change the application build.
val expectedSimpleUiCommit = "962b6912b71796b79cb4d7f11b9294a537287c42"
if (simpleUiRoot.resolve(".git").exists()) {
    val head = providers.exec {
        commandLine("git", "-C", simpleUiRoot.absolutePath, "rev-parse", "HEAD")
    }.standardOutput.asText.get().trim()
    check(head == expectedSimpleUiCommit) {
        "Simple UI checkout is $head, expected $expectedSimpleUiCommit. Update the pin after committing shared UI changes."
    }
}
include(":simple-ui-android")
project(":simple-ui-android").projectDir = simpleUiAndroid
