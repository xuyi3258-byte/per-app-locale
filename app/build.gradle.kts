plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.local.applocale"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.local.applocale"
        // Per-app locales (cmd locale) exist from Android 13 / API 33.
        minSdk = 33
        targetSdk = 35
        versionCode = 6
        versionName = "1.2.0"
    }

    buildTypes {
        release {
            isDebuggable = false
            // Minification stays off on purpose: the Shizuku UserService class is
            // loaded reflectively by name, and this app is tiny. Shrinking would
            // add a whole class of "works in debug, dies in release" failures
            // for no security gain. See docs/AUDIT.md.
            isMinifyEnabled = false
            isShrinkResources = false
            // No private key is stored anywhere. The build machine's debug
            // key signs the APK so it can be installed. Consequence: every
            // fresh cloud runner produces a different signature, so a rebuilt
            // APK cannot upgrade the old one in place -- uninstall first.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        aidl = true
        buildConfig = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // The only third-party code in the APK. Pinned to an exact version.
    // (Transitively this pulls in androidx.annotation only -- no AppCompat,
    // no Material, no networking stack.)
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
