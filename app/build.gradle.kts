plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.sakixi"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.tozen.launcher"
        minSdk = 34          // Android 14 et plus
        targetSdk = 36
        versionCode = 4
        versionName = "0.2.1"
    }

    buildFeatures { aidl = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":commun"))
    // Shizuku (open source, Apache 2.0) : pouvoirs "shell" en local pour le panneau de contrôle.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
}
