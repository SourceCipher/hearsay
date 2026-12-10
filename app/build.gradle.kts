import java.util.Properties

plugins {
    id("com.android.application")
}

// Release builds are signed with a key kept outside the repository. keystore.properties in the
// project folder says where it is (storeFile, storePassword, keyAlias, keyPassword). Without that
// file, release builds come out unsigned.
val signing = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { file ->
    Properties().apply { file.inputStream().use { load(it) } }
}

android {
    namespace = "app.simplecallrecorder"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.simplecallrecorder"
        minSdk = 31          // Android 12
        targetSdk = 35
        versionCode = 7
        versionName = "1.6"
    }

    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// No dependencies on purpose: the app only uses what is built into Android.
