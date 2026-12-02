// Security bumps for vulnerable transitives on the BUILD classpath (AGP /
// google-services / crashlytics plugin dependencies — none of this ships in
// the APK). Explicit classpath entries win Gradle's conflict resolution over
// the plugins' older requests. Keep versions at or above the Dependabot
// "first patched" versions; prune entries when plugin upgrades obsolete them.
buildscript {
    dependencies {
        classpath("org.bouncycastle:bcprov-jdk18on:1.87")
        classpath("org.bouncycastle:bcpkix-jdk18on:1.86")
        classpath("org.bitbucket.b_c:jose4j:0.9.7")
        classpath("org.jdom:jdom2:2.0.6.1")
        classpath("org.apache.commons:commons-lang3:3.21.0")
        classpath("org.apache.httpcomponents:httpclient:4.5.14")
        classpath("com.google.guava:guava:33.8.0-jre")
    }
}

plugins {
    // Kotlin support is built into AGP 9+ (see app/build.gradle.kts) — no
    // separate org.jetbrains.kotlin.android plugin needed or allowed.
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.google.services) apply false
    alias(libs.plugins.firebase.crashlytics) apply false
}
