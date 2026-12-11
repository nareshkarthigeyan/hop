import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.roborazzi)
}

// The Rust core ships as a uniffi-generated Kotlin file plus libhop_core.so.
// core/scripts/build-android.sh drops the bindings into src/main/java/uniffi
// (or put them in src/uniffi/kotlin) and the libraries into src/main/jniLibs.
// When the bindings are present the real backend is compiled in; otherwise a
// stub reports that the core is missing.
//
// The check runs in a ValueSource so the configuration cache notices when the
// bindings appear or disappear.
abstract class HasUniffiBindings : ValueSource<Boolean, HasUniffiBindings.Params> {
    interface Params : ValueSourceParameters {
        val dirs: ConfigurableFileCollection
    }

    override fun obtain(): Boolean = parameters.dirs.files.any { dir ->
        dir.walkTopDown().any { it.extension == "kt" }
    }
}

/** True when the bindings already carry the 0.2 API (images, groups, calls). */
abstract class HasV02Bindings : ValueSource<Boolean, HasUniffiBindings.Params> {
    override fun obtain(): Boolean = parameters.dirs.files.any { dir ->
        dir.walkTopDown().any { it.extension == "kt" && it.readText().contains("fun `postWithImages`") }
    }
}

val uniffiDirs = listOf("src/uniffi/kotlin", "src/main/java/uniffi")
val hopCorePresent: Boolean =
    providers.of(HasUniffiBindings::class) { parameters.dirs.from(uniffiDirs.map { file(it) }) }.get() ||
        providers.gradleProperty("hop.core").orNull == "true"
val hopCoreV02: Boolean =
    providers.of(HasV02Bindings::class) { parameters.dirs.from(uniffiDirs.map { file(it) }) }.get()

// Release signing: a keystore.properties file OUTSIDE the repo (storeFile,
// storePassword, keyAlias, keyPassword). Its path comes from the env var or
// Gradle property HOP_KEYSTORE_PROPERTIES, defaulting to the maintainer's
// machine. If the file is missing the release build is produced unsigned.
val keystorePropsPath: String = providers.environmentVariable("HOP_KEYSTORE_PROPERTIES")
    .orElse(providers.gradleProperty("HOP_KEYSTORE_PROPERTIES"))
    .orElse("/Users/nareshkarthigeyan/hop-setup/keystore.properties")
    .get()
val keystoreProps: Properties? = run {
    val f = file(keystorePropsPath)
    val text = providers.fileContents(objects.fileProperty().fileValue(f)).asText.orNull ?: return@run null
    Properties().apply { load(text.reader()) }
}

/** MAJOR*10000 + MINOR*100 + PATCH for "MAJOR.MINOR.PATCH[-suffix]"; minor and patch stay below 100. */
fun hopVersionCode(name: String): Int {
    val m = Regex("""^(\d+)\.(\d+)\.(\d+)""").find(name) ?: error("versionName '$name' is not MAJOR.MINOR.PATCH")
    val (major, minor, patch) = m.destructured.toList().map { it.toInt() }
    require(minor < 100 && patch < 100) { "versionName '$name': minor and patch must be below 100" }
    return major * 10000 + minor * 100 + patch
}

// F-Droid builds (fdroid/social.hop.yml): -Phop.fdroid=true leaves out the
// in-app updater and its install permission (src/fdroid/AndroidManifest.xml).
// -Phop.abi=<abi> builds one ABI only, with F-Droid's per-ABI version code
// 10 * code + digit (arm64-v8a 1, x86_64 2). Without them nothing changes.
val hopFdroid: Boolean = providers.gradleProperty("hop.fdroid").orNull == "true"
val hopAllAbis = listOf("arm64-v8a", "x86_64")
val hopAbi: String? = providers.gradleProperty("hop.abi").orNull?.also {
    require(it in hopAllAbis) { "hop.abi '$it' is not one of $hopAllAbis" }
}
val hopAbis: List<String> = hopAbi?.let { listOf(it) } ?: hopAllAbis
// -Phop.split=true (scripts/build-release.sh): one APK per ABI instead of one
// holding both cores, so phones don't download the x86_64 core they never
// use. Same version code for both; a device only ever installs one.
val hopSplit: Boolean = providers.gradleProperty("hop.split").orNull == "true" && hopAbi == null

android {
    namespace = "social.hop"
    compileSdk = 35

    splits {
        abi {
            isEnable = hopSplit
            reset()
            include(*hopAllAbis.toTypedArray())
            isUniversalApk = false
        }
    }

    defaultConfig {
        applicationId = "social.hop"
        minSdk = 26
        targetSdk = 35
        // Releases are versioned by git tag, not by this file: CI passes
        // -Phop.versionName=X.Y.Z -Phop.versionCode=MAJOR*10000+MINOR*100+PATCH
        // (see scripts/next-version.sh). Local builds use the fallback name, and
        // the code always follows the name by the same formula unless
        // -Phop.versionCode is given (update-test APKs, scripts/e2e/v02.py).
        versionName = providers.gradleProperty("hop.versionName").orNull ?: "0.2.1"
        versionCode = (providers.gradleProperty("hop.versionCode").orNull?.toInt() ?: hopVersionCode(versionName!!))
            .let { code -> hopAbi?.let { code * 10 + hopAllAbis.indexOf(it) + 1 } ?: code }
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // With splits on, the splits block picks the ABIs (AGP rejects both).
        if (!hopSplit) ndk { abiFilters += hopAbis }
        buildConfigField("boolean", "HOP_CORE", hopCorePresent.toString())
        buildConfigField("boolean", "HOP_CORE_V02", hopCoreV02.toString())
        // Empty = GitHub Releases. Only the updateTest build type points elsewhere.
        buildConfigField("String", "UPDATE_FEED_URL", "\"\"")
        buildConfigField("boolean", "UPDATER", (!hopFdroid).toString())
        // Where this build is installed from: "github" (in-app updater), "fdroid" or "play".
        buildConfigField("String", "STORE", if (hopFdroid) "\"fdroid\"" else "\"github\"")
    }

    signingConfigs {
        if (keystoreProps != null) {
            create("release") {
                val store = keystoreProps.getProperty("storeFile")
                storeFile = file(store).let { if (it.isAbsolute) it else file(keystorePropsPath).parentFile.resolve(store) }
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        debug {
            // Demo mode (in-memory FakeBackend) is only reachable in debug builds.
            buildConfigField("boolean", "DEMO_AVAILABLE", "true")
            // Debug builds stay off the real default pubs, so test accounts don't
            // become members there. Pass -Phop.joinDefaultPubs=true to opt in.
            val joinDefaults = providers.gradleProperty("hop.joinDefaultPubs").orNull == "true"
            buildConfigField("boolean", "JOIN_DEFAULT_PUBS", joinDefaults.toString())
        }
        release {
            buildConfigField("boolean", "DEMO_AVAILABLE", "false")
            buildConfigField("boolean", "JOIN_DEFAULT_PUBS", "true")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
            ndk { debugSymbolLevel = "NONE" }
        }
        // End-to-end tests of the in-app updater only: a release build (same key) that
        // reads its "latest release" JSON from a local server instead of GitHub, and
        // allows cleartext to the emulator host (src/updateTest). Never published.
        create("updateTest") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            val feed = providers.gradleProperty("hop.updateFeed").orNull ?: "http://10.0.2.2:8765/latest.json"
            buildConfigField("String", "UPDATE_FEED_URL", "\"$feed\"")
            buildConfigField("boolean", "JOIN_DEFAULT_PUBS", "false")
        }
        // Google Play (docs/PLAY_STORE.md): a release build without the in-app updater, its
        // install permission or its receiver (src/playRelease/AndroidManifest.xml), built as
        // an app bundle: ./gradlew :app:bundlePlayRelease (scripts/build-play.sh). Play
        // installs the updates. GitHub (assembleRelease) and F-Droid builds are unchanged.
        create("playRelease") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            buildConfigField("boolean", "UPDATER", "false")
            buildConfigField("String", "STORE", "\"play\"")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric (the screenshot tests) reads the merged resources and manifest.
        unitTests.isIncludeAndroidResources = true
        animationsDisabled = true
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

androidComponents {
    onVariants { variant ->
        val dirs = if (hopCorePresent) {
            // The 0.2 mappings only compile against 0.2 bindings; older bindings get a stub that reports it.
            listOf("src/rust/kotlin", "src/uniffi/kotlin", if (hopCoreV02) "src/rust02/kotlin" else "src/rust01/kotlin")
        } else {
            listOf("src/rustStub/kotlin")
        }
        dirs.forEach { variant.sources.kotlin?.addStaticSourceDirectory(it) }
        if (hopFdroid) variant.sources.manifests.addStaticManifestFile("src/fdroid/AndroidManifest.xml")
        // Instrumented tests over two real nodes need the core too.
        if (hopCorePresent) variant.androidTest?.sources?.kotlin?.addStaticSourceDirectory("src/androidTestRust/kotlin")
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose-stability.conf"))
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.animation.ExperimentalSharedTransitionApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.ui.ExperimentalComposeUiApi",
        )
    }
}

dependencies {
    implementation(project(":shared"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    // Saving and reading the backup words through the system password manager (Android 14+, no Play services).
    implementation(libs.androidx.credentials)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.service)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime)
    implementation(libs.androidx.datastore.preferences)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.foundation)
    implementation(libs.compose.animation)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.camerax.core)
    implementation(libs.camerax.camera2)
    implementation(libs.camerax.lifecycle)
    implementation(libs.camerax.view)
    implementation(libs.zxing.core)
    implementation(libs.zxing.android.embedded)
    if (hopCorePresent) {
        implementation("net.java.dev.jna:jna:5.17.0@aar")
    }
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.kotlinx.coroutines.test)
    // Screenshot tests on the JVM (src/test/java/social/hop/screenshots, docs/E2E.md).
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.robolectric)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.core)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}

// A release build must carry the real core (no demo mode, no stub backend).
val checkReleaseCore by tasks.registering {
    val present = hopCorePresent
    val libs = hopAbis.map { file("src/main/jniLibs/$it/libhop_core.so") }
    doLast {
        if (!present) throw GradleException("Release builds need the Hop core bindings: run scripts/build-android.sh")
        libs.filterNot { it.isFile }.takeIf { it.isNotEmpty() }?.let {
            throw GradleException("Missing native core: ${it.joinToString()} (run scripts/build-android.sh)")
        }
    }
}
tasks.matching { it.name == "preReleaseBuild" || it.name == "prePlayReleaseBuild" }.configureEach { dependsOn(checkReleaseCore) }

// ---- Screenshots without an emulator (docs/E2E.md) ----
// Roborazzi renders composables on the JVM through Robolectric:
//   ./gradlew :app:recordRoborazziDebug     writes PNGs to android/app/screenshots/
//   ./gradlew :app:verifyRoborazziDebug     compares against them
// The screenshot tests (package social.hop.screenshots) only run for a Roborazzi
// task or with -Phop.screenshots=true, so :app:testDebugUnitTest stays fast.
roborazzi {
    outputDir.set(layout.projectDirectory.dir("screenshots"))
}
val hopScreenshots: Boolean = providers.gradleProperty("hop.screenshots").orNull == "true" ||
    gradle.startParameter.taskNames.any { it.contains("Roborazzi", ignoreCase = true) }
tasks.withType<Test>().configureEach {
    if (!hopScreenshots) exclude("social/hop/screenshots/**")
    // Robolectric's native graphics, so Compose draws real pixels.
    systemProperty("robolectric.graphicsMode", "NATIVE")
    systemProperty("robolectric.pixelCopyRenderMode", "hardware")
    if (hopScreenshots) {
        // Shots render in parallel; two forks is plenty on a shared machine.
        maxParallelForks = 2
        maxHeapSize = "2g"
    }
}
