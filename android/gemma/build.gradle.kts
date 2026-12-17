plugins { id("com.android.application") }

android {
    namespace = "dev.miniskye.gemma"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.miniskye.gemma"
        minSdk = 33
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        ndk.abiFilters += "arm64-v8a"
    }
}

dependencies { implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.1") }
