plugins {
    // Kotlin support is built into AGP 9+ (see app/build.gradle.kts) — no
    // separate org.jetbrains.kotlin.android plugin needed or allowed.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
}
