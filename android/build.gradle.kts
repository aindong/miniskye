buildscript {
    // LiteRT-LM in :gemma needs Kotlin 2.3 or newer, and the Android plugin brings 2.2.
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.0") }
}
plugins { id("com.android.application") version "9.5.2" apply false }
