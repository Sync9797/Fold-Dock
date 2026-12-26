plugins { id("com.android.application") }

android {
    namespace = "app.folddock"
    compileSdk = 36
    defaultConfig {
        applicationId = "app.folddock"
        minSdk = 33
        targetSdk = 36
        versionCode = 10
        versionName = "0.10"
    }
    // The same key everywhere, so a build from GitHub installs over one from this PC.
    signingConfigs {
        getByName("debug") {
            storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies { implementation("androidx.recyclerview:recyclerview:1.4.0") }
