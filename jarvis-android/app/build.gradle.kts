plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.wxzbuenoo.jarvis"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.wxzbuenoo.jarvis"
        minSdk = 26
        targetSdk = 35
        versionCode = 18
        versionName = "18.0"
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
    kotlinOptions {
        jvmTarget = "17"
    }
}

