plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "net.mediasniff.android"
    compileSdk = 35

    defaultConfig {
        applicationId = "net.mediasniff.android"
        minSdk = 29
        targetSdk = 35
        versionCode = 12
        versionName = "1.0.10"
    }

    buildTypes {
        release {
            val keystorePath = System.getenv("RELEASE_KEYSTORE_PATH")?.trim()
            signingConfig = if (!keystorePath.isNullOrBlank()) {
                signingConfigs.create("releaseCustom") {
                    storeFile = file(keystorePath)
                    storePassword = (System.getenv("RELEASE_KEYSTORE_PASSWORD") ?: "").trim()
                    keyAlias = (System.getenv("RELEASE_KEY_ALIAS") ?: "").trim()
                    keyPassword = (System.getenv("RELEASE_KEY_PASSWORD") ?: "").trim()
                }
            } else {
                signingConfigs.getByName("debug")
            }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a")
            isUniversalApk = false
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
        compose = true
        buildConfig = true
    }

    packaging {
        jniLibs {
            // Required so youtubedl-android extracts bundled Python & ffmpeg executables to nativeLibraryDir
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)

    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.webkit)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.androidx.media)

    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
}
