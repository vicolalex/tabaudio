plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "io.github.vicolalex.tabaudio.receiver"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.vicolalex.tabaudio.receiver"
        minSdk = 33
        targetSdk = 35
        // Pe GitHub Actions versiunea creste la fiecare build (necesar pentru update-uri in Obtainium)
        versionCode = 100 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "dev")
    }

    // Cheia de semnare NU e în repo. Pe GitHub Actions vine din Secrets (vezi README);
    // local, fără variabilele TA_*, se folosește cheia debug a Android Studio.
    val taKeystore = System.getenv("TA_KEYSTORE")?.let { file(it) }?.takeIf { it.exists() }
    signingConfigs {
        if (taKeystore != null) create("ta") {
            storeFile = taKeystore
            storePassword = System.getenv("TA_KEYSTORE_PASS")
            keyAlias = System.getenv("TA_KEY_ALIAS")
            keyPassword = System.getenv("TA_KEY_PASS")?.takeIf { it.isNotEmpty() } ?: System.getenv("TA_KEYSTORE_PASS")
        }
    }
    buildTypes {
        if (taKeystore != null) {
            getByName("debug") { signingConfig = signingConfigs.getByName("ta") }
        }
        release {
            isMinifyEnabled = false
            signingConfig = if (taKeystore != null) signingConfigs.getByName("ta") else signingConfigs.getByName("debug")
        }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}
