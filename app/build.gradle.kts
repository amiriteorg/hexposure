import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// The signing key lives outside the repository. Android only installs an update over the app when it has the same key,
// and removing the app would also remove every downloaded model.
val signingFile = File(providers.environmentVariable("HEXPOSURE_SIGNING").orNull ?: "${System.getProperty("user.home")}/.config/hexposure/android/release.properties")
val signing = Properties().apply { if (signingFile.isFile) signingFile.inputStream().use { load(it) } }

android {
    namespace = "run.hexposure"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        applicationId = "run.hexposure"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 11
        versionName = "0.5.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The engine is built by tools/build-native.sh and copied here by tools/apk.sh. The phone build is
    // arm64 only; the emulator build is for testing the app on a computer.
    flavorDimensions += "device"
    productFlavors {
        create("phone") {
            dimension = "device"
            ndk { abiFilters += "arm64-v8a" }
        }
        create("emulator") {
            dimension = "device"
            applicationIdSuffix = ".emulator"
            ndk { abiFilters += "x86_64" }
        }
    }

    signingConfigs {
        if (signing.getProperty("storeFile") != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        // Its own name, so that a test never removes the real app and the models in its folder.
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release")
        }
    }

    buildFeatures {
        compose = true
        aidl = true
        buildConfig = true
    }

    // The NPU's loader opens its programs as plain files, so they must be unpacked when the app is installed.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libggml-htp-*.so"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
