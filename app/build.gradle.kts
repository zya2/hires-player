plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.zya2.hiresplayer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.zya2.hiresplayer"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "0.7.6"
        ndk {
            // Galaxy S25 and virtually all modern devices are arm64.
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                cppFlags += "-std=c++17"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

// Deliberately ZERO third-party dependencies.
// Decoding uses the platform MediaExtractor/MediaCodec, output uses AudioTrack,
// so the prototype builds and runs on any Android 10+ device without native
// libraries. See SPEC.md for what this can and cannot do (notably: 24-bit
// sources may be truncated to 16-bit by some platform decoders, and DSD is
// not supported until the planned FFmpeg/NDK core lands).
dependencies {
}
