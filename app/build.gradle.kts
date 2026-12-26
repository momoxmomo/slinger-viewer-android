plugins {
    id("com.android.application")
}

android {
    namespace = "com.example.slingerviewer"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.example.slingerviewer"
        minSdk = 24
        targetSdk = 34
        versionCode = 16
        versionName = "3.4"
        // -ParmOnly を付けると、スマホ・タブレット用の部品だけにして小さくする
        if (project.hasProperty("armOnly")) ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.1.4")
    implementation("androidx.recyclerview:recyclerview:1.3.2")

    // VLC engine: plays the Slinger HTTP stream.
    implementation("org.videolan.android:libvlc-all:3.7.6")
}
