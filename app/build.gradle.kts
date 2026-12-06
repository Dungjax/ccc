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
        versionName = "0.1.0"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }
}
