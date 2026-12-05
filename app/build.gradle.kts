plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "fr.vinylia.tv"
    compileSdk = 34

    defaultConfig {
        applicationId = "fr.vinylia.tv"
        minSdk = 26
        targetSdk = 34
        versionCode = 3
        versionName = "0.2.1"
    }

    buildTypes {
        release {
            // Pas d'obfuscation : appli minuscule, et un crash lisible vaut mieux.
            isMinifyEnabled = false
            // Signature debug = suffisant pour sideloader sur sa propre TV.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Aucune dependance : HttpURLConnection + org.json du SDK suffisent, et
// l'APK reste a ~1 Mo pour une TV a 2 Go de RAM.
dependencies {}
