import java.util.Properties

plugins {
    // Kotlin support is built into AGP 9+; no separate kotlin-android plugin.
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.google.services)
    // DESIGN.md §11.6 — crash visibility, required before unsupervised
    // (crowd-run) games; see OPERATIONS.md §2.
    alias(libs.plugins.firebase.crashlytics)
}

// Release signing lives outside the repo (see keystore.properties.example);
// keystore.properties itself is gitignored. Falls back to unsigned release
// builds on a machine that doesn't have it, rather than failing the build.
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}

android {
    namespace = "com.outcoached.app"
    // Compose 1.13 (BOM 2026.11+) requires compiling against 37.1; compileSdk
    // is independent of targetSdk, so this opts into no new runtime behavior.
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.outcoached.app"
        minSdk = 26
        targetSdk = 37
        // Release builds must bump versionCode for every Play upload; pass it
        // in (e.g. -PversionCode=$GITHUB_RUN_NUMBER) rather than hand-editing.
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull() ?: 1
        versionName = (project.findProperty("versionName") as String?) ?: "0.1.0"
    }

    signingConfigs {
        if (keystorePropertiesFile.exists()) {
            create("release") {
                storeFile = file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            // R8 shrinking + obfuscation. Firestore deserializes the
            // data.model classes reflectively; proguard-rules.pro keeps them.
            // Smoke-test a release build against Firestore after changing
            // anything in data/model.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            if (keystorePropertiesFile.exists()) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    // Built-in Kotlin (AGP 9+) derives its jvmTarget from targetCompatibility
    // below — no separate kotlin.compilerOptions.jvmTarget needed.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        // local.properties is gitignored and machine-generated (by Android
        // Studio / the SDK manager), never committed or present on CI — this
        // check only exists to flag a Windows dev machine's own SDK path,
        // with zero bearing on code quality. Without this, `./gradlew lint`
        // fails on every Windows contributor's machine for a file lint
        // shouldn't be looking at in the first place.
        disable += "PropertyEscape"
    }

    // Plain JVM unit tests (no Robolectric) hit unmocked android.jar stubs
    // like android.util.Log — without this, Log.e()/Log.d() throw instead of
    // no-op'ing, silently swallowing whatever ran after them (e.g. an
    // onFailure block that logs before setting error state).
    testOptions {
        unitTests.isReturnDefaultValues = true
        // Robolectric-backed Compose UI tests (ui/**/*ScreenTest) need the
        // merged resources and manifest.
        unitTests.isIncludeAndroidResources = true
    }

    // TODO: srcDirs() is deprecated in favor of the new `directories` set API
    // (incompatible with Gradle 10), but the replacement's exact shape isn't
    // settled in AGP 9.2's DSL yet — revisit when Gradle 10 support lands.
    sourceSets["main"].kotlin.srcDirs("src/main/kotlin")
    sourceSets["test"].kotlin.srcDirs("src/test/kotlin")
}

// AGP's internal test-platform tooling resolves netty 4.1.93/4.1.110 in
// project configurations (build/test-time only — netty never ships in the
// APK), tripping Dependabot CVE alerts. Rewrite every 4.1.x-line netty
// request to a patched release; the version guard leaves differently
// versioned netty artifacts (e.g. netty-tcnative 2.0.x) alone. Prune when an
// AGP upgrade catches up.
configurations.all {
    resolutionStrategy.eachDependency {
        if (requested.group == "io.netty" && requested.version?.startsWith("4.1.") == true) {
            useVersion("4.1.137.Final")
            because("Dependabot: netty CVEs patched by 4.1.137 (GHSA-gcjf-9mgh-3p7g, " +
                "GHSA-558v-64gr-wgg4, GHSA-c69g-56f8-xwqj, GHSA-q4f6-jm68-57ww, " +
                "GHSA-4mp9-239f-g9hg, GHSA-6cqp-g7gg-8hr5, GHSA-jppx-w49h-x2qq, " +
                "GHSA-mvh2-crg5-v77c, GHSA-6jqx-86gh-f27w, GHSA-8c42-7qj2-3j46)")
        }
        // Unlike netty, Guava DOES ship in the APK: Firestore's gRPC stack
        // pulls 33.6.0-android onto the runtime classpath (lint/test tooling
        // separately resolves 33.4.0-jre). Keep each request's flavor. Prune
        // once Firestore/gRPC and AGP depend on >= 33.7.2 themselves.
        if (requested.group == "com.google.guava" && requested.name == "guava") {
            val flavor = if (requested.version?.endsWith("-android") == true) "android" else "jre"
            useVersion("33.7.2-$flavor")
            because("Dependabot: GHSA-xxph-c9ww-hj94 (CVE-2026-102554) patched in 33.7.2")
        }
        // AGP's lint tooling (androidLintTool) resolves Bouncy Castle 1.80.2,
        // out of reach of the root build.gradle.kts buildscript pins. Tooling
        // only; never in the APK. Raises just pre-1.85 requests, and moves
        // bcprov/bcpkix/bcutil together because they must match. Prune once
        // AGP depends on >= 1.85 itself.
        if (requested.group == "org.bouncycastle" && requested.name.endsWith("-jdk18on")) {
            val minor = requested.version?.removePrefix("1.")?.substringBefore('.')?.toIntOrNull()
            if (minor != null && minor < 85) {
                useVersion("1.87")
                because("Dependabot: GHSA-cggx-vw4r-j93f patched in 1.85")
            }
        }
    }
}

// Robolectric (Compose UI tests) can't load its native runtime from a Maven
// repository whose path contains a space: the path reaches it URL-encoded
// (%20) and the file lookup fails. On such machines (e.g. a Windows home
// folder named "First Last"), keep Robolectric's SDK jars in a space-free
// cache under the temp dir instead. No effect on CI or space-free paths.
tasks.withType<Test>().configureEach {
    val m2 = File(System.getProperty("user.home"), ".m2/repository").path
    val tmp = System.getProperty("java.io.tmpdir")
    if (' ' in m2 && ' ' !in tmp) {
        systemProperty("maven.repo.local", File(tmp, "robolectric-m2").path)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    debugImplementation(libs.androidx.ui.tooling)

    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.firestore)
    implementation(libs.firebase.auth)
    implementation(libs.firebase.functions)
    implementation(libs.firebase.messaging)
    implementation(libs.firebase.crashlytics)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.kotlinx.coroutines.play.services)

    implementation(libs.androidx.credentials)
    implementation(libs.androidx.credentials.play.services.auth)
    implementation(libs.googleid)

    implementation(libs.play.services.ads)
    implementation(libs.billing.ktx)

    testImplementation(libs.junit)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
    testImplementation(libs.kotlinx.coroutines.test)

    // Compose UI smoke tests on the JVM, via Robolectric (no emulator needed in CI).
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.androidx.ui.test.junit4)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.ui.test.manifest)
}
