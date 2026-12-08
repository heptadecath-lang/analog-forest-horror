plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "dev.analogforest"
    compileSdk = 34
    defaultConfig {
        applicationId = "dev.analogforest"
        minSdk = 26
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    androidResources { noCompress += listOf("jpg", "png") }
    // assets/effects at the repo root (CC0 blood, plaster, dust, muzzle flash) is packed into the APK as "effects/..."
    sourceSets.getByName("main").assets.srcDirs("src/main/assets", "../assets")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
