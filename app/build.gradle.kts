plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.dungjax.ccc"
    compileSdk = 34

    defaultConfig {
        applicationId = "dev.dungjax.ccc"
        minSdk = 26
        // targetSdk 28: Android 10+ blocks exec() of files in the app data dir
        // for apps targeting 29+. Targeting 28 lets the IDE run clang and the
        // programs it builds (same approach as Termux). Not Play Store eligible.
        targetSdk = 28
        versionCode = 1
        versionName = "0.2.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    packaging {
        // Extract .so files to nativeLibraryDir so the IDE can link user code against libSDL3.so.
        jniLibs { useLegacyPackaging = true }
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    signingConfigs {
        // Fixed debug key committed to the repo so every CI build has the same
        // signature and installs as an update over the previous one.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}
