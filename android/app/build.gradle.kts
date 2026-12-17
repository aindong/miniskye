plugins { id("com.android.application") }

android {
    namespace = "dev.miniskye"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.miniskye"
        minSdk = 33 // typing through an accessibility service needs Android 13
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
    }
    sourceSets["main"].assets.srcDir("../../shared")
}

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
