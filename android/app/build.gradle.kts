import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

// UniFFI-generated Kotlin lives under build/, never in git.
val uniffiOutDir = layout.buildDirectory.dir("generated/uniffi/kotlin").get().asFile

android {
    namespace = "io.github.serabin1.rssreader"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.serabin1.rssreader"
        minSdk = 26
        targetSdk = 36
        // CI derives both from the android-v* release tag (major*10000 + minor*100 + patch),
        // so every published APK installs as an update over the previous one.
        versionCode = providers.gradleProperty("versionCode").map(String::toInt).getOrElse(1)
        versionName = providers.gradleProperty("versionName").getOrElse("1.0.0-dev")
        // The web app's origin: home of the sync endpoints and the live curated
        // feed list. Feeds themselves are fetched directly — Android has no
        // CORS, so /api/feed is a web-only concern.
        buildConfigField("String", "WEB_ORIGIN", "\"https://my-rss-reader.serabin1.workers.dev\"")
    }

    // The release key exists only in CI secrets. Every published APK must carry
    // the same signature or Android refuses to install it as an update, so it
    // can't be the debug key, which is generated per machine.
    val releaseKeystore = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").get()
                keyPassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            // Locally, without the release key, signed with the debug key so an
            // optimised build can still be installed — debug builds run Compose
            // unoptimised and scroll noticeably worse.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    sourceSets["main"].kotlin.srcDir(uniffiOutDir)

    // cargo-ndk copies every cdylib it builds, including the core crate's
    // (kept as a cdylib for the WASM target). Only the mobile crate is loaded.
    packaging {
        jniLibs.excludes += "**/librss_reader_core.so"
    }
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    dependsOn(generateUniffiKotlin)
}

// The curated list ships as a snapshot of the web app's own file, used only
// until the first successful fetch of the live one — see CuratedFeeds.
abstract class CopyCuratedFeeds : DefaultTask() {
    @get:InputFile abstract val source: RegularFileProperty
    @get:OutputDirectory abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val target = outputDir.get().file("curated-feeds.opml").asFile
        source.get().asFile.copyTo(target, overwrite = true)
    }
}

val copyCuratedFeeds = tasks.register<CopyCuratedFeeds>("copyCuratedFeeds") {
    source.set(rootProject.layout.projectDirectory.file("../public/curated-feeds.opml"))
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyCuratedFeeds, CopyCuratedFeeds::outputDir)
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The shared Rust crate ships inside the APK. cargo-ndk finds the NDK itself
// (ANDROID_NDK_HOME, ANDROID_HOME, or the conventional per-OS SDK location),
// so no hand-written linker config is needed anywhere. Outputs the standard
// app/src/main/jniLibs/<abi>/ layout, which AGP packages automatically.
// Not wired into preBuild on purpose: unit tests don't need the .so and
// shouldn't require a Rust toolchain.
//
// Spike: the cdylib is now the UniFFI crate (rust/mobile), mirroring Proton's
// separate mobile crate, so the library name is rss_reader_mobile.
val rustMobileDir = rootProject.file("../rust/mobile")
val cargoBuildRust = tasks.register<Exec>("cargoBuildRssReaderMobile") {
    workingDir = rustMobileDir
    commandLine(
        "cargo", "ndk",
        "-t", "aarch64-linux-android",
        "-o", file("src/main/jniLibs").absolutePath,
        "build", "--release",
    )
}

// Generate the Kotlin bindings from the host build of the same crate. The
// generated sources live under build/, not in git — Proton generates them in
// its Makefile; Gradle does the same here so a clean checkout builds itself.
val cargoBuildRustHost = tasks.register<Exec>("cargoBuildRustMobileHost") {
    workingDir = rustMobileDir
    commandLine("cargo", "build")
}
val generateUniffiKotlin = tasks.register<Exec>("generateUniffiKotlin") {
    dependsOn(cargoBuildRustHost)
    workingDir = rustMobileDir
    commandLine(
        "cargo", "run", "--features", "cli", "--bin", "uniffi-bindgen", "--",
        "generate", "--library", "target/debug/librss_reader_mobile.so",
        "--language", "kotlin", "--out-dir", uniffiOutDir.absolutePath,
    )
}
// APK packaging needs the .so. Host unit tests that call Rust-backed core
// code do too, so the test tasks build the host crate and put its output
// dir on JNA's library path (the compile tasks already build it via
// generateUniffiKotlin, but say so where it's loaded). Wire the packaging
// tasks (soft hook — exact names vary across AGP versions), never preBuild.
val cargoBuildRustTask = cargoBuildRust
afterEvaluate {
    tasks.matching {
        (it.name.startsWith("mergeDebug") && (it.name.contains("JniLibFolders") || it.name.contains("NativeLibs")))
            || (it.name.startsWith("mergeRelease") && (it.name.contains("JniLibFolders") || it.name.contains("NativeLibs")))
    }.configureEach { dependsOn(cargoBuildRustTask) }
}
// Test logging configuration: run every test each time and show each one.
tasks.withType<Test>().configureEach {
    dependsOn(cargoBuildRustHost)
    systemProperty("jna.library.path", rustMobileDir.resolve("target/debug").absolutePath)

    outputs.upToDateWhen { false }
    val failedTests = mutableListOf<Pair<String, Throwable?>>()
    addTestListener(object : org.gradle.api.tasks.testing.TestListener {
        override fun beforeSuite(suite: org.gradle.api.tasks.testing.TestDescriptor) {
            if (suite.parent == null) failedTests.clear()
        }
        override fun afterSuite(suite: org.gradle.api.tasks.testing.TestDescriptor, result: org.gradle.api.tasks.testing.TestResult) {
            if (suite.parent == null && failedTests.isNotEmpty()) {
                logger.lifecycle("FAILED TESTS (${failedTests.size}):")
                failedTests.forEach { (name, error) ->
                    logger.lifecycle("  $name")
                    if (error != null) {
                        logger.lifecycle("    ${error.javaClass.name}: ${error.message}")
                        error.stackTrace.take(6).forEach { frame ->
                            logger.lifecycle("      at $frame")
                        }
                    }
                }
            }
        }
        override fun beforeTest(testDescriptor: org.gradle.api.tasks.testing.TestDescriptor) = Unit
        override fun afterTest(desc: org.gradle.api.tasks.testing.TestDescriptor, result: org.gradle.api.tasks.testing.TestResult) {
            if (result.resultType == org.gradle.api.tasks.testing.TestResult.ResultType.FAILURE) {
                failedTests += "${desc.className} > ${desc.displayName}" to result.exception
            }
        }
    })
    testLogging {
        events("passed", "skipped", "failed", "standardOut", "standardError")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showExceptions = true
        showCauses = true
        showStackTraces = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.browser)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.core)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.okhttp)
    // UniFFI's Kotlin bindings call through JNA (same AAR Proton ships).
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.zxing.core)
    // Firefox's reader-view extraction, for feeds that only carry a link:
    // fetches the article page and keeps just its body for offline reading.
    implementation(libs.readability4j)

    testImplementation(libs.junit)
    // The @aar above carries no desktop natives; host unit tests calling
    // Rust-backed code need JNA's own dispatch library from the plain jar.
    testImplementation("net.java.dev.jna:jna:5.17.0")
}
