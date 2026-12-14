import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Empty for public builds: each user deploys their own relay from the app.
val relayUrl: String = (providers.gradleProperty("vayu.relayUrl").orNull ?: "").trim()
val deployRepo: String = (providers.gradleProperty("vayu.deployRepo").orNull
    ?: "https://github.com/entropyyt014-ops/V.A.Y.U-Agent").trim()

android {
    namespace = "com.vayu.agent"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.vayu.agent"
        minSdk = 28
        targetSdk = 35
        versionCode = 240
        versionName = "2.4.0"
        buildConfigField("String", "DEFAULT_RELAY_URL", "\"$relayUrl\"")
        buildConfigField("String", "DEPLOY_URL", "\"https://render.com/deploy?repo=$deployRepo\"")
        // Real phones (64/32-bit ARM) and the x86_64 emulator; drops the OCR library's other ABIs.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
    }

    signingConfigs {
        // One committed key so every CI build installs over the previous one (adb install -r).
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        // The APK to install on the phone: not debuggable (ART compiles it ahead of time, Compose
        // runs several times faster than in debug) and shrunk by R8.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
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
    }

    lint {
        abortOnError = false
    }

    // Compress the OCR engine's native libraries inside the APK (half the download size).
    packaging {
        jniLibs { useLegacyPackaging = true }
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Installs the Compose libraries' baseline profiles on sideloaded APKs too (Play does this by
    // itself): the UI code is compiled ahead of time instead of JIT-warmed while it stutters.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.10.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // On-device OCR with the model inside the APK: works offline, on phones without Play services
    // and from the first call (no model download).
    implementation("com.google.mlkit:text-recognition:16.0.1")

    testImplementation("junit:junit:4.13.2")
}
