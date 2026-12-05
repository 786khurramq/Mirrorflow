import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.plugin.serialization")
}

val keystoreProps = Properties().apply {
    rootProject.file("keystore.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "com.mirrorflow.receiver"
    compileSdk = 35
    ndkVersion = "27.2.12479018" // used to strip debug symbols from the AirPlay native libraries

    defaultConfig {
        applicationId = "com.mirrorflow.tv"
        minSdk = 26          // Android 8.0+: covers NVIDIA Shield (Android 11) and MINIX U8K Ultra (Android 11)
        targetSdk = 35
        versionCode = 4
        versionName = "1.1.2"
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) create("release") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    // "standard": the original MirrorFlow receiver. "airplay": adds the optional AirPlay receiver mode
    // (GPL-3.0 module, see android/airplay/THIRD_PARTY.md). Both install as the same app (update in place).
    flavorDimensions += "modes"
    productFlavors {
        create("standard") { dimension = "modes" }
        create("airplay") {
            dimension = "modes"
            ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
        }
    }

    buildTypes {
        debug { applicationIdSuffix = ".debug"; versionNameSuffix = "-debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true; buildConfig = true }
    testOptions { unitTests { isIncludeAndroidResources = true } }
    packaging { resources.excludes += setOf("META-INF/versions/9/OSGI-INF/MANIFEST.MF", "META-INF/DEPENDENCIES") }
}

dependencies {
    implementation(project(":protocol"))
    implementation(project(":design"))
    implementation("org.bouncycastle:bcpkix-jdk18on:1.79")
    implementation("org.nanohttpd:nanohttpd:2.3.1")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-service:2.8.7")
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")
    implementation("io.coil-kt:coil-compose:2.7.0")
    "airplayImplementation"(project(":airplay"))

    // JVM UI tests for TV remote (D-pad) navigation: Robolectric + Compose UI test. Test-only, not in the APK.
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("androidx.test.ext:junit:1.2.1")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// The TV-remote UI tests exercise main-source-set screens, identical in both flavours. They run on the
// "standardDebug" variant only: Robolectric has no EGL (the AirPlay flavour's renderer reads EGL constants at
// startup), and the Compose test activity manifest is debug-only.
tasks.configureEach { if (name.endsWith("UnitTest") && name.startsWith("test") && name != "testStandardDebugUnitTest") enabled = false }
