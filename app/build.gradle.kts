plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.example.mykeyboard"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.mykeyboard"
        minSdk = 21
        targetSdk = 34
        versionCode = 18
        versionName = "18"
    }

    // توقيع ثابت: كل نسخة جديدة تتحدّث فوق القديمة بدون حذف التطبيق
    signingConfigs {
        create("fixed") {
            storeFile = file("mykeyboard.keystore")
            storePassword = "mykeyboard123"
            keyAlias = "mykeyboard"
            keyPassword = "mykeyboard123"
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("fixed")
        }
        release {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_1_8
        targetCompatibility = JavaVersion.VERSION_1_8
    }
    kotlinOptions {
        jvmTarget = "1.8"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
}
