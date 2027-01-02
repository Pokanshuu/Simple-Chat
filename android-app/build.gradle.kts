import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // AGP 9 内置 Kotlin 支持，不需要 org.jetbrains.kotlin.android
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// The Rust application is the only product module. Legacy :app has been retired:
// one version source, one database. The shared Rust core is chat-core-ffi's
// cdylib (`libchat_core_ffi.so`), loaded through the generated UniFFI binding.
val appVersionCode = 83
val appVersionName = "1.3.0-beta.1"

val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) keystorePropertiesFile.inputStream().use { load(it) }
}
val hasReleaseSigning = keystorePropertiesFile.exists()
// `-PbenchmarkTest=true` makes the androidTest variant run against a
// release-configured, non-minified, debug-signed `benchmark` app. R8 keeps
// stripping runtime classes the DeviceRegression harness needs, so the
// benchmark build type is the practical way to measure release-style
// performance with the full device regression suite. Normal builds stay debug.
val benchmarkTestBuild = providers.gradleProperty("benchmarkTest").orNull == "true"

android {
    namespace = "com.simplechat.app"
    compileSdk = 37
    compileSdkMinor = 2
    buildToolsVersion = "37.0.0"

    defaultConfig {
        // Match the 1.2.x release channel so 1.3.0-beta.1 can replace an
        // installed 1.2.8 build and keep its data (the Rust migration branch
        // used com.simplechat.rust only as an internal preview package).
        applicationId = "com.simplechat.app"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "com.simplechat.app.DeviceRegression"
        testBuildType = if (benchmarkTestBuild) "benchmark" else "debug"
        // The Rust core only ships arm64-v8a and x86_64. Restrict JNA's AAR
        // transitive libjnidispatch.so ABIs to the same set so no 32-bit/legacy
        // ABI can install a JNA runtime without libchat_core_ffi.so.
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
        vectorDrawables { useSupportLibrary = true }
    }

    signingConfigs {
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    sourceSets {
        for (kind in listOf("main", "test", "androidTest")) {
            getByName(kind).kotlin.srcDir("../app/src/$kind/java")
        }
        getByName("main") {
            kotlin.srcDir("../bindings/kotlin")
            res.srcDir("../app/src/main/res")
            assets.srcDir("../app/src/main/assets")
            jniLibs.setSrcDirs(listOf(layout.buildDirectory.dir("generated/rustJni")))
        }
        getByName("androidTest").assets.srcDir("../app/src/androidTest/assets")
    }
    ndkVersion = "28.2.13676358"
    buildTypes {
        debug { isMinifyEnabled = false }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "../app/proguard-rules.pro")
            // Same explicit policy as the retired module: use the release key
            // when present, otherwise a debug-signed release for local installs.
            signingConfig = if (hasReleaseSigning) signingConfigs.getByName("release") else signingConfigs.getByName("debug")
        }
        create("benchmark") {
            // Release resources/config (non-debuggable) but no shrinking, so
            // DeviceRegression + its Kotlin/coroutines/DataStore/Room/Compose
            // dependencies stay available and the test APK can share the
            // debug certificate. This is a performance proxy, not the R8
            // minified shipping artifact.
            initWith(getByName("release"))
            isMinifyEnabled = false
            isShrinkResources = false
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += listOf("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        // 「关于」页直接读 BuildConfig.VERSION_NAME，避免手写版本号跟 build.gradle 漂移
        buildConfig = true
    }

    packaging {
        resources {
            excludes += setOf(
                "/META-INF/{AL2.0,LGPL2.1}",
                "/META-INF/DEPENDENCIES",
                "/META-INF/versions/9/OSGI-INF/MANIFEST.MF",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Rebuild the single UniFFI cdylib from the Cargo lockfile, not from checked-in
// .so files.
val sdkDir = androidComponents.sdkComponents.sdkDirectory
val rustOutput = layout.buildDirectory.dir("generated/rustJni")
val rustTargets = mapOf("aarch64-linux-android" to "arm64-v8a", "x86_64-linux-android" to "x86_64")
val nativeTasks = rustTargets.map { (triple, abi) ->
    tasks.register<Exec>("rustBuild" + abi.replace("-", "").replace("_", "")) {
        val targetDir = rootProject.file("target")
        val outputDir = rustOutput.get().dir(abi).asFile
        val windows = System.getProperty("os.name").startsWith("Windows")
        val host = when {
            windows -> "windows-x86_64"
            System.getProperty("os.name").startsWith("Mac") -> "darwin-x86_64"
            else -> "linux-x86_64"
        }
        val bin = sdkDir.get().asFile.resolve("ndk/${android.ndkVersion}/toolchains/llvm/prebuilt/$host/bin")
        val linker = bin.resolve("${triple}26-clang" + if (windows) ".cmd" else "")
        // Any file under crates/** (sources, manifests, uniffi.toml, README) can
        // change the cdylib or its generated bindings; track the whole tree.
        inputs.files(rootProject.fileTree("crates"))
        inputs.files(rootProject.files("Cargo.toml", "Cargo.lock", "rust-toolchain.toml"))
        inputs.property("linker", linker.absolutePath)
        outputs.file(outputDir.resolve("libchat_core_ffi.so"))
        workingDir(rootProject.projectDir)
        environment("CARGO_TARGET_${triple.uppercase().replace('-', '_')}_LINKER", linker.absolutePath)
        commandLine("cargo", "build", "--locked", "--release", "--target-dir", targetDir, "--target", triple, "-p", "chat-core-ffi")
        doFirst {
            // Drop anything left by earlier bridge builds so the packaged
            // jniLibs directory contains only libchat_core_ffi.so.
            outputDir.deleteRecursively()
            outputDir.mkdirs()
        }
        doLast {
            outputDir.mkdirs()
            targetDir.resolve("$triple/release/libchat_core_ffi.so")
                .copyTo(outputDir.resolve("libchat_core_ffi.so"), overwrite = true)
        }
    }
}
tasks.named("preBuild") { dependsOn(nativeTasks) }

ksp {
    // Schema history is a migration contract, not a build artifact. Keep the
    // single tracked app/schemas directory used by the old :app module.
    arg("room.schemaLocation", rootProject.file("app/schemas").absolutePath)
    arg("room.generateKotlin", "true")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui.tooling.preview)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.haze.blur.materials)

    implementation(libs.markdown.renderer)
    implementation(libs.markdown.renderer.m3)
    implementation(libs.markdown.renderer.code)
    implementation(libs.highlights)
    implementation(libs.latex.renderer)
    implementation(libs.latex.renderer.fonts)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.datastore.preferences)

    implementation(libs.okhttp)
    implementation(libs.kotlinx.serialization.json)
    // UniFFI Kotlin bindings load the shared Rust core through JNA. The AAR
    // contributes libjnidispatch.so for Android; unit tests use the desktop jar.
    implementation("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
    testImplementation(libs.jna)

    testImplementation(libs.junit)
}

// Run the very same native implementation under the JVM regression suite.
val nativeHostDir = rootProject.file("target/debug")
val hostBridge by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    inputs.files(rootProject.fileTree("crates"))
    inputs.files(rootProject.files("Cargo.toml", "Cargo.lock", "rust-toolchain.toml"))
    outputs.file(nativeHostDir.resolve(System.mapLibraryName("chat_core_ffi")))
    commandLine("cargo", "build", "--locked", "--target-dir", rootProject.file("target"), "-p", "chat-core-ffi")
}
tasks.withType<Test>().configureEach {
    dependsOn(hostBridge)
    systemProperty("java.library.path", nativeHostDir.absolutePath)
    // JNA (UniFFI Kotlin binding) uses its own lookup path before falling back
    // to java.library.path; both point at the single host `chat_core_ffi`
    // library in target/debug.
    systemProperty("jna.library.path", nativeHostDir.absolutePath)
}

// W7 reproducible UniFFI tooling. These are standalone tasks; the existing
// rustBuild* / hostBridge task layout stays untouched.
val windowsHost = System.getProperty("os.name").startsWith("Windows")
val uniffiStaticLib = rootProject.file(
    if (windowsHost) "target/release/chat_core_ffi.lib" else "target/release/libchat_core_ffi.a",
)

val buildCoreFfi by tasks.registering(Exec::class) {
    group = "rust"
    description = "Build the release static library for the UniFFI shared core"
    workingDir(rootProject.projectDir)
    inputs.files(
        rootProject.fileTree(rootProject.file("crates/chat-core-ffi")) {
            include("**/*.rs", "Cargo.toml", "uniffi.toml")
        },
        rootProject.files("Cargo.toml", "Cargo.lock", "rust-toolchain.toml"),
    )
    outputs.file(uniffiStaticLib)
    commandLine("cargo", "build", "--locked", "--release", "-p", "chat-core-ffi")
}

fun registerUniffiGenerate(
    taskName: String,
    language: String,
    outputFile: String,
) = tasks.register<Exec>(taskName) {
    group = "rust"
    description = "Regenerate UniFFI $language bindings from the release static library"
    dependsOn(buildCoreFfi)
    workingDir(rootProject.projectDir)
    inputs.file(uniffiStaticLib)
    outputs.file(rootProject.file(outputFile))
    commandLine(
        "cargo", "run", "--quiet", "--locked", "-p", "uniffi-bindgen", "--",
        "generate", "--library", rootProject.relativePath(uniffiStaticLib),
        "--language", language,
        "--out-dir", if (language == "kotlin") "bindings/kotlin" else "bindings/swift",
        "--no-format",
    )
}

val generateUniffiKotlin = registerUniffiGenerate(
    "generateUniffiKotlin",
    "kotlin",
    "bindings/kotlin/com/simplechat/core/chat_core_ffi.kt",
)
val generateUniffiSwift = registerUniffiGenerate(
    "generateUniffiSwift",
    "swift",
    "bindings/swift/ChatCoreFFI.swift",
)
val normalizeUniffiBindings by tasks.registering(Exec::class) {
    group = "rust"
    description = "Normalize generated UniFFI bindings for clean diffs"
    dependsOn(generateUniffiKotlin, generateUniffiSwift)
    workingDir(rootProject.projectDir)
    val python = if (windowsHost) "python" else "python3"
    commandLine(
        python, "scripts/clean_generated_bindings.py",
        "bindings/kotlin", "bindings/swift",
    )
}
tasks.register("generateUniffiBindings") {
    group = "rust"
    description = "Regenerate the checked-in UniFFI Kotlin and Swift bindings"
    dependsOn(normalizeUniffiBindings)
}
tasks.register<Exec>("checkCoreBoundaries") {
    group = "verification"
    description = "Verify the chat-core-ffi staticlib, dependency graph and pure-core boundaries"
    workingDir(rootProject.projectDir)
    val python = if (windowsHost) "python" else "python3"
    commandLine(python, "scripts/check_core_boundaries.py")
}
