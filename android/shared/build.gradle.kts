// The code the Android app and the desktop app share (docs/DESKTOP.md).
// commonMain: platform-neutral UI and logic. androidMain: Android code and the Android side of
// each seam. desktopMain: the desktop side.
plugins {
    // On the classpath through AGP's built-in Kotlin, so without a version here.
    id("org.jetbrains.kotlin.multiplatform")
    alias(libs.plugins.android.kmp.library)
    alias(libs.plugins.kotlin.compose)
}

kotlin {
    android {
        namespace = "social.hop.shared"
        compileSdk = 35
        minSdk = 26
        androidResources { enable = true }
    }
    jvm("desktop")
    jvmToolchain(17)

    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.animation.ExperimentalSharedTransitionApi",
            "androidx.compose.foundation.ExperimentalFoundationApi",
            "androidx.compose.ui.ExperimentalComposeUiApi",
        )
    }

    sourceSets {
        commonMain.dependencies {
            api(libs.cmp.runtime)
            api(libs.cmp.foundation)
            api(libs.cmp.animation)
            api(libs.cmp.ui)
            api(libs.cmp.ui.backhandler)
            api(libs.cmp.material3)
            api(libs.jb.lifecycle.viewmodel.compose)
            api(libs.jb.lifecycle.runtime.compose)
            api(libs.jb.navigation.compose)
            api(libs.datastore.preferences.core)
            api(libs.kotlinx.coroutines.core)
            // The uniffi bindings (uniffi/hop/hop.kt) use JNA: the aar on Android, the jar on
            // the desktop (below).
            compileOnly(libs.jna)
        }
        androidMain.dependencies {
            api(libs.androidx.core.ktx)
            api(libs.androidx.activity.compose)
            api(libs.androidx.credentials)
            api(libs.androidx.lifecycle.runtime.compose)
            api(libs.androidx.lifecycle.viewmodel.compose)
            api(libs.androidx.lifecycle.process)
            api(libs.androidx.lifecycle.service)
            api(libs.androidx.navigation.compose)
            api(libs.androidx.work.runtime)
            api(libs.androidx.datastore.preferences)
            api(project.dependencies.platform(libs.compose.bom))
            api(libs.compose.ui)
            api(libs.compose.ui.graphics)
            api(libs.compose.foundation)
            api(libs.compose.animation)
            api(libs.compose.material3)
            api(libs.compose.ui.tooling.preview)
            api(libs.kotlinx.coroutines.android)
            api(libs.camerax.core)
            api(libs.camerax.camera2)
            api(libs.camerax.lifecycle)
            api(libs.camerax.view)
            api(libs.zxing.core)
            api(libs.zxing.android.embedded)
            api("net.java.dev.jna:jna:${libs.versions.jna.get()}@aar")
        }
        val desktopMain by getting {
            dependencies {
                api(libs.jna)
                api(libs.kotlinx.coroutines.swing)
                // org.json is part of Android; the desktop needs the jar.
                api(libs.org.json)
            }
        }
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("app/compose-stability.conf"))
}
