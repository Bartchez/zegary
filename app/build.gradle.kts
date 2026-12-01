plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
}

val ciVersionCode = (project.findProperty("ciVersionCode") as? String)?.toIntOrNull() ?: 1
val ciVersionName = (project.findProperty("ciVersionName") as? String)?.takeIf { it.isNotBlank() } ?: "1.0.0"

android {
    namespace = "pl.bartchez.jeepclusternavbridge"
    compileSdk = 34

    defaultConfig {
        applicationId = "pl.bartchez.jeepclusternavbridge"
        minSdk = 27
        targetSdk = 33
        versionCode = ciVersionCode
        versionName = ciVersionName

        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
        }
    }

    signingConfigs {
        create("release") {
            val envKeystorePath = System.getenv("KEYSTORE_PATH")
            if (!envKeystorePath.isNullOrBlank() && file(envKeystorePath).exists()) {
                storeFile = file(envKeystorePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD").takeIf { !it.isNullOrBlank() } ?: "android"
                keyAlias = System.getenv("KEY_ALIAS").takeIf { !it.isNullOrBlank() } ?: "androiddebugkey"
                keyPassword = System.getenv("KEY_PASSWORD").takeIf { !it.isNullOrBlank() } ?: "android"
            } else {
                storeFile = file("signing/debug-ci.p12")
                storeType = "PKCS12"
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.lifecycle.runtime.ktx)

    // Android Car App Library (app: minSdk 23, app-automotive: minSdk 29 overridden safely in manifest)
    implementation(libs.androidx.car.app)
    implementation(libs.androidx.car.app.automotive)

    // Networking & Coroutines
    implementation(libs.okhttp)
    implementation(libs.kotlinx.coroutines.android)
}
