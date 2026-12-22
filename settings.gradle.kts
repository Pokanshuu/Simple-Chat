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

include(":app")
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
include(":simple-ui-android")
project(":simple-ui-android").projectDir = simpleUiAndroid
