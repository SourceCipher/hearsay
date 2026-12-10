plugins {
    id("com.android.application")
}

android {
    namespace = "app.simplecallrecorder"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.simplecallrecorder"
        minSdk = 31          // Android 12
        targetSdk = 35
        versionCode = 6
        versionName = "1.5"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// No dependencies on purpose: the app only uses what is built into Android.
