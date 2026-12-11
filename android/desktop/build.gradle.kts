// Hop for desktop (docs/DESKTOP.md): the shared Compose UI in a desktop window.
plugins {
    id("org.jetbrains.kotlin.jvm")
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.compose.multiplatform)
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":shared"))
    implementation(compose.desktop.currentOs)
    testImplementation(libs.junit)
}

compose.desktop {
    application {
        mainClass = "social.hop.desktop.MainKt"
        nativeDistributions {
            targetFormats(
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Dmg,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Msi,
                org.jetbrains.compose.desktop.application.dsl.TargetFormat.Deb,
            )
            packageName = "Hop"
            packageVersion = providers.gradleProperty("hop.desktopVersion").orElse("1.0.0").get()
            vendor = "Hop"
        }
    }
}
