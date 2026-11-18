// MirrorFlow AirPlay receiver module.
//
// LICENCE: this module contains GPL-3.0 code (UxPlay, android-airplay-server). Any APK that includes it is a
// combined work that must be distributed under GPL-3.0 with its complete corresponding source.
// The receiver's "standard" flavour does not include this module. See THIRD_PARTY.md.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mirrorflow.airplay"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26
        consumerProguardFiles("consumer-rules.pro")
        // MINIX U8K Ultra runs a 32-bit userspace (armeabi-v7a); NVIDIA Shield TV is arm64.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildFeatures { prefab = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Fail early with a clear message if the pinned third-party sources were not fetched.
tasks.configureEach {
    if (name.startsWith("configureCMake")) doFirst {
        check(file("src/main/cpp/third_party/UxPlay/lib/raop.c").exists()) {
            "AirPlay third-party sources missing. Run ./airplay/fetch-third-party.sh from the android/ folder."
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.google.oboe:oboe:1.9.3")
}
