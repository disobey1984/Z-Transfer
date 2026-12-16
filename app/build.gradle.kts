// Standard Android Studio / Gradle build. The published APKs are built with ../build.sh
// (kotlinc + aapt + dx, no Gradle); this file lets you open and build the project in Android Studio.
// Note: this Gradle setup has not been run in CI yet.
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "app.ztransfer"
    compileSdk = 34

    defaultConfig {
        applicationId = "app.ztransfer"
        minSdk = 29
        targetSdk = 34
        versionCode = 13
        versionName = "1.8.3"
    }

    // The release key is NOT part of the repository. If signing/keystore.properties exists
    // (maintainer machine), release builds are signed with it; otherwise they stay unsigned.
    val keyProps = rootProject.file("signing/keystore.properties")
    if (keyProps.exists()) {
        val p = Properties()
        keyProps.inputStream().use { p.load(it) }
        signingConfigs {
            create("release") {
                storeFile = rootProject.file("signing/" + p.getProperty("storeFile"))
                storePassword = p.getProperty("storePassword")
                keyAlias = p.getProperty("keyAlias")
                keyPassword = p.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            if (keyProps.exists()) signingConfig = signingConfigs.getByName("release")
        }
    }

    // No Google dependency-metadata block in the APK (F-Droid / IzzyOnDroid scanners flag it).
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}
