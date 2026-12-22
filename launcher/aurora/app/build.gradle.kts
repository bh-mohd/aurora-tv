plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.aurora.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.aurora.launcher"
        minSdk = 26
        targetSdk = 30          // the TV runs Android 11
        versionCode = 4
        versionName = "0.3.1"
        ndk { abiFilters += "armeabi-v7a" }   // the TV is 32-bit ARM; keeps the FFmpeg decoder small
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("androidx.media3:media3-exoplayer:1.5.0")
    implementation("androidx.media3:media3-ui:1.5.0")
    // software decoding for audio the TV can't decode itself (DTS, DTS-HD, TrueHD); built by the Jellyfin project
    implementation("org.jellyfin.media3:media3-ffmpeg-decoder:1.5.0+1")
    // libass, the subtitle engine VLC uses, for .ass subtitles in their own style (MIT wrapper by peerless2012)
    implementation("io.github.peerless2012:ass-kt:0.5.1")
}
