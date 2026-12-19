// No AndroidX, no Compose: plain framework Views keep the APK about 1 MB and start instantly on a TV box.
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "bg.autoos"
    compileSdk = 35

    defaultConfig {
        applicationId = "bg.autoos"
        minSdk = 28
        // shortcut: target 28 keeps WifiManager.addNetwork/enableNetwork and BluetoothAdapter.enable working,
        // so Wi-Fi and Bluetooth are managed inside the launcher. Raise it only if a box refuses old targets.
        targetSdk = 28
        versionCode = 2
        versionName = "0.2"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug") // sideloaded only
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
