import java.time.Duration

// Hop for desktop (docs/DESKTOP.md): the shared Compose UI in a desktop window.
plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":shared"))
    testImplementation(libs.kotlinx.coroutines.swing)
    implementation(compose.desktop.currentOs)
    testImplementation(libs.junit)
    // The player engine's live check drives Chromium directly.
    testImplementation(libs.kcef.get().toString()) {
        exclude(group = "org.jogamp.jogl")
        exclude(group = "org.jogamp.gluegen")
    }
    // Headless UI tests (clicks and typing on an offscreen scene) for the device-link shots.
    testImplementation(compose.desktop.uiTestJUnit4)
}

compose.desktop {
    application {
        mainClass = "social.hop.desktop.MainKt"
        // KCEF (Chromium for the Jam) reaches into AWT's peers.
        jvmArgs += listOf(
            "--add-opens", "java.desktop/sun.awt=ALL-UNNAMED",
            "--add-opens", "java.desktop/java.awt.peer=ALL-UNNAMED",
            "--add-opens", "java.desktop/sun.lwawt=ALL-UNNAMED",
            "--add-opens", "java.desktop/sun.lwawt.macosx=ALL-UNNAMED",
        )
        nativeDistributions {
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
            )
            packageName = "Hop"
            packageVersion = providers.gradleProperty("hop.desktopVersion").orElse("1.0.0").get()
            vendor = "Hop"
            description = "Hop: a social network that runs on your friends' devices"
            // hop-core (libhop_core) goes in resources/<os>-<arch>/ (CI copies it there; see
            // .github/workflows/desktop.yml); main() points JNA at it.
            appResourcesRootDir.set(project.layout.projectDirectory.dir("resources"))
            modules("java.instrument", "java.management", "jdk.unsupported", "java.naming", "jdk.crypto.ec")
            // Made from brand/icon by brand/tools/desktop_icons.py.
            macOS {
                iconFile.set(project.file("icons/hop.icns"))
                bundleID = "social.hop.desktop"
                // Calls (phase 2) use the microphone; macOS asks once with this text (from #18).
                infoPlist {
                    extraKeysRawXml = """
                        <key>NSMicrophoneUsageDescription</key>
                        <string>Hop uses the microphone for calls and voice notes.</string>
                        <key>NSCameraUsageDescription</key>
                        <string>Hop uses the camera for video calls and photos.</string>
                    """.trimIndent()
                }
            }
            windows {
                iconFile.set(project.file("icons/hop.ico"))
                menuGroup = "Hop"
                upgradeUuid = "6f1f6f3c-3a59-4b0e-9a55-1d2f8f5b8a10"
            }
            linux {
                iconFile.set(project.file("icons/hop.png"))
                packageName = "hop"
            }
        }
    }
}

// Development runs load hop-core from the Rust build (cargo build -p hop-core --release).
val coreLibDir = providers.environmentVariable("CARGO_TARGET_DIR")
    .orElse(rootProject.layout.projectDirectory.dir("../target").asFile.path)
    .map { "$it/release" }

tasks.withType<JavaExec>().configureEach {
    systemProperty("jna.library.path", coreLibDir.get())
}

tasks.test {
    // CI only shows the log: print a failure's message and stack, not just its line.
    testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL; events("failed") }
    // Headless: screenshots render offscreen (ImageComposeScene), no window ever opens.
    // The engine's live check needs a real (non-headless) AWT, as Chromium does in the app.
    val engineLive = providers.gradleProperty("hop.engineLive").orElse("").get()
    systemProperty("java.awt.headless", if (engineLive.isEmpty()) "true" else "false")
    systemProperty("hop.engineLive", engineLive)
    jvmArgs(
        "--add-opens", "java.desktop/sun.awt=ALL-UNNAMED",
        "--add-opens", "java.desktop/java.awt.peer=ALL-UNNAMED",
        "--add-opens", "java.desktop/sun.lwawt=ALL-UNNAMED",
        "--add-opens", "java.desktop/sun.lwawt.macosx=ALL-UNNAMED",
    )
    systemProperty("hop.shots", providers.gradleProperty("hop.shots").orElse(layout.buildDirectory.dir("shots").get().asFile.path).get())
    systemProperty("jna.library.path", coreLibDir.get())
    systemProperty("hop.shots.run", providers.gradleProperty("hop.shotsRun").orElse("false").get())
    // The live link test (scripts/e2e/desktop_link.py): its exchange folder.
    systemProperty("hop.live", providers.gradleProperty("hop.live").orElse("").get())
    if (providers.gradleProperty("hop.live").isPresent) timeout.set(Duration.ofMinutes(40))
    outputs.upToDateWhen { false }
    maxHeapSize = "2g"
}

// The mascot avatar known-answer tests run here too, unchanged: the desktop must draw every
// default avatar exactly as the phone does (docs/avatar-test-vectors.json).
val avatarTests by tasks.registering(Sync::class) {
    from(rootProject.file("app/src/test/java/social/hop/ui")) {
        include("MascotAvatarSpecTest.kt", "AvatarSpecTest.kt", "MascotColorsTest.kt", "TestData.kt")
        into("social/hop/ui")
    }
    into(layout.buildDirectory.dir("generated/avatarTests"))
}
kotlin.sourceSets.named("test") { kotlin.srcDir(avatarTests) }
