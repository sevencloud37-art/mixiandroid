plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// The whole app is ios/Michi/Web/index.html (the same file the iPhone uses).
// Its version ("const VERSION='1.34'") becomes the Android version: 1.34 → versionCode 1034.
val webDir = rootProject.file("../ios/Michi/Web")
val webVersion: String = Regex("const VERSION='([0-9.]+)'")
    .find(webDir.resolve("index.html").readText())?.groupValues?.get(1) ?: "1.0"
val webVersionCode: Int = webVersion.split(".").let { p ->
    (p.getOrNull(0)?.toIntOrNull() ?: 1) * 1000 + (p.getOrNull(1)?.toIntOrNull() ?: 0)
}

// Release key: comes from GitHub secrets (or keystore.properties when building on a computer).
val ksFile = System.getenv("MICHI_KEYSTORE_FILE")
val hasReleaseKey = !ksFile.isNullOrBlank() && file(ksFile).exists()

android {
    namespace = "com.luisc.michi"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.luisc.michi"
        minSdk = 24
        targetSdk = 36
        versionCode = webVersionCode
        versionName = webVersion
    }

    signingConfigs {
        if (hasReleaseKey) {
            create("release") {
                storeFile = file(ksFile!!)
                storePassword = System.getenv("MICHI_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MICHI_KEY_ALIAS")
                keyPassword = System.getenv("MICHI_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = if (hasReleaseKey) signingConfigs.getByName("release")
                            else signingConfigs.getByName("debug")
        }
    }

    sourceSets {
        getByName("main") { assets.srcDirs(webDir) }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("com.android.billingclient:billing:8.0.0")
}
