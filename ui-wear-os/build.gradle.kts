// SPDX-FileCopyrightText: 2026 The TotalDrop Contributors
// SPDX-License-Identifier: GPL-3.0-or-later

import java.util.Properties

plugins {
    id("com.android.application") version "8.9.1"
    id("org.jetbrains.kotlin.android") version "2.1.20"
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.20"
}

// Release signing mirrors totaldrop-android: CI supplies the upload key via
// environment variables inside the approval-gated play-release environment so
// passwords never touch disk.
val keyProperties = Properties().apply {
    val f = rootProject.file("key.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
val envStoreFile: String? = System.getenv("ANDROID_UPLOAD_STORE_FILE")
val signingFromEnv = !envStoreFile.isNullOrEmpty()
val hasReleaseKey = signingFromEnv || keyProperties.getProperty("storeFile") != null
if (!hasReleaseKey && !System.getenv("TOTALDROP_REQUIRE_RELEASE_KEY").isNullOrEmpty()) {
    throw GradleException("No upload key: set ANDROID_UPLOAD_STORE_FILE or ui-wear-os/key.properties")
}

// Optional single-ABI filter passed by target-*/build-*.sh (-PtargetAbi=arm64-v8a).
val requestedAbi: String? = (findProperty("targetAbi") as? String)?.takeIf { it.isNotBlank() }

// Non-overlapping Wear OS versionCode space (ADR 0029):
//   Play Wear OS AAB:  30_000_000 + wearBuild
//   Split Wear APKs:   30_000_000 + abiMultiplier * 100_000 + wearBuild
val wearVersionCodeBase = 30_000_000
val wearBuildNumber = 1
val abiVersionMultipliers = mapOf(
    "armeabi-v7a" to 1,
    "arm64-v8a" to 2,
    "x86_64" to 4,
)

android {
    namespace = "app.totaldrop.wear"
    compileSdk = 36
    ndkVersion = "28.0.13004108"

    defaultConfig {
        // Shared Google Play Store listing with totaldrop-android (ADR 0029):
        // uploaded exclusively to the Wear OS form-factor track, inheriting
        // verified App Links from https://totaldrop.app/.well-known/assetlinks.json.
        applicationId = "app.totaldrop"
        minSdk = 34
        targetSdk = 36
        versionCode = 30000001
        versionName = "0.1.0-beta.1"
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                if (signingFromEnv) {
                    val password = System.getenv("ANDROID_UPLOAD_PASSWORD")
                    storeFile = file(envStoreFile!!)
                    storePassword = password
                    keyAlias = System.getenv("ANDROID_UPLOAD_ALIAS") ?: "upload"
                    keyPassword = password
                } else {
                    storeFile = file(keyProperties.getProperty("storeFile"))
                    storePassword = keyProperties.getProperty("storePassword")
                    keyAlias = keyProperties.getProperty("keyAlias")
                    keyPassword = keyProperties.getProperty("keyPassword")
                }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.getByName(if (hasReleaseKey) "release" else "debug")
        }
    }

    splits {
        abi {
            isEnable = requestedAbi != null
            reset()
            if (requestedAbi != null) {
                include(requestedAbi)
            } else {
                include("arm64-v8a", "armeabi-v7a", "x86_64")
            }
            isUniversalApk = false
        }
    }

    // Store native Rust JNI .so libraries uncompressed and 16 KB page-aligned.
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val abi = output.filters
                .firstOrNull { it.filterType == com.android.build.api.variant.FilterConfiguration.FilterType.ABI }
                ?.identifier
            val multiplier = abiVersionMultipliers[abi] ?: 0
            if (multiplier > 0) {
                output.versionCode.set(wearVersionCodeBase + multiplier * 100_000 + wearBuildNumber)
            }
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

// Enforce zero proprietary Google Play Services dependencies at configuration time (ADR 0029).
configurations.configureEach {
    exclude(group = "com.google.android.gms")
    exclude(group = "com.google.firebase")
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)

    // Official Jetpack Compose for Wear OS Material 3 Expressive (stable 1.5.x / 1.6.x / 1.7.x)
    implementation("androidx.wear.compose:compose-foundation:1.5.6")
    implementation("androidx.wear.compose:compose-material3:1.5.6")
    implementation("androidx.wear.compose:compose-navigation:1.5.6")
    implementation("androidx.wear.compose:compose-ui-tooling:1.5.6")

    // Compose core
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material:material-icons-core")

    // Wear OS Tiles (Material 3) & ProtoLayout
    implementation("androidx.wear.tiles:tiles:1.5.0")
    implementation("androidx.wear.protolayout:protolayout:1.3.0")
    implementation("androidx.wear.protolayout:protolayout-material3:1.3.0")
    implementation("androidx.wear.protolayout:protolayout-expression:1.3.0")

    // Watch Face shortcut complication, AmbientLifecycleObserver, Ongoing Activity & Apache-2.0 phone handoff (zero GMS)
    implementation("androidx.wear:wear:1.3.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    implementation("androidx.wear:wear-ongoing:1.1.0")
    implementation("androidx.wear:wear-remote-interactions:1.1.0")
    implementation("androidx.wear:wear-input:1.2.0")

    // Activity, lifecycle, Guava listenable future for TileService, and structured concurrency
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.0")
    implementation("androidx.concurrent:concurrent-futures-ktx:1.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    // Pure-Java offline QR matrix encoder (Apache-2.0, zero Android permissions)
    implementation("com.google.zxing:core:3.5.3")

    // JVM unit tests
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.10.2")
}
