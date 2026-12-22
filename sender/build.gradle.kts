import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val scrcpyVersion = "3.3.1"

// scrcpy-server (Apache 2.0) e descarcat la build in assets; nu e pus in git.
val scrcpyJar = file("src/main/assets/scrcpy-server.jar")
val scrcpyStamp = file("src/main/assets/scrcpy-server.version")
val downloadScrcpy by tasks.registering {
    outputs.files(scrcpyJar, scrcpyStamp)
    doLast {
        if (!scrcpyJar.exists() || !scrcpyStamp.exists() || scrcpyStamp.readText().trim() != scrcpyVersion) {
            scrcpyJar.parentFile.mkdirs()
            val url = "https://github.com/Genymobile/scrcpy/releases/download/v$scrcpyVersion/scrcpy-server-v$scrcpyVersion"
            URI(url).toURL().openStream().use { i -> scrcpyJar.outputStream().use { o -> i.copyTo(o) } }
            require(scrcpyJar.length() > 10_000) { "scrcpy-server descarcat gresit" }
            scrcpyStamp.writeText(scrcpyVersion)
        }
    }
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(downloadScrcpy) }

android {
    namespace = "io.github.vicolalex.tabaudio.sender"
    compileSdk = 35

    defaultConfig {
        applicationId = "io.github.vicolalex.tabaudio.sender"
        minSdk = 29
        targetSdk = 35
        // Pe GitHub Actions versiunea creste la fiecare build (necesar pentru update-uri in Obtainium)
        versionCode = 100 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1." + (System.getenv("GITHUB_RUN_NUMBER") ?: "dev")
        buildConfigField("String", "SCRCPY_VERSION", "\"$scrcpyVersion\"")
    }
    buildFeatures { buildConfig = true }
    packaging {
        resources {
            excludes += setOf("META-INF/*.kotlin_module", "META-INF/versions/**", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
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

dependencies {
    // client ADB in Kotlin (conexiune la adbd-ul local prin TCP), ca in Wifi Country
    implementation("dev.mobile:dadb:2.0.0")
}
