plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val buildNumber = (findProperty("buildNumber") as String?)?.toInt() ?: 1

android {
    namespace = "de.lyricsdrive"
    compileSdk = 36

    defaultConfig {
        applicationId = "de.lyricsdrive"
        minSdk = 26
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.0.$buildNumber"
    }

    // Fester Schlüssel im Repo, damit sich neue Versionen über alte installieren lassen.
    // Nur für die private Verteilung, nicht für den Play Store.
    signingConfigs {
        create("privat") {
            storeFile = file("../privat.keystore")
            storePassword = "lyricsdrive"
            keyAlias = "lyricsdrive"
            keyPassword = "lyricsdrive"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs["privat"]
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        // Robolectric lädt sein Android selbst nach, ebenfalls über den Spiegel
        all { it.systemProperty("robolectric.dependency.repo.url", "https://maven-central.storage-download.googleapis.com/maven2") }
    }
}

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16")
}
