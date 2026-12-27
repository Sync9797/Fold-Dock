plugins { id("com.android.application") }

android {
    namespace = "app.folddock"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.folddock"
        minSdk = 33
        targetSdk = 36
        versionCode = 24
        versionName = "0.24"
    }
    // The same key everywhere, so a build from GitHub installs over one from this PC.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    // What people install. Android runs a debug build without its usual speed-ups.
    buildTypes {
        getByName("release") {
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = true; isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
