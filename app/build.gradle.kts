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
        versionCode = 21
        versionName = "0.4.4"
    }

    // Signature STABLE via les secrets GitHub (VINYLIA_KEYSTORE_B64 + VINYLIA_KEYSTORE_PASS),
    // decodes par le workflow dans app/vinylia-release.jks. Sans secrets (ou en local),
    // repli sur la cle debug : l APK s installe mais pas par-dessus une autre signature.
    val ks = file("vinylia-release.jks")
    val ksPass = System.getenv("VINYLIA_KEYSTORE_PASS") ?: ""
    if (ks.exists() && ksPass.isNotEmpty()) {
        signingConfigs.create("vinylia") {
            storeFile = ks; storePassword = ksPass; keyAlias = "vinylia"; keyPassword = ksPass
        }
    }

    buildTypes {
        release {
            // Pas d'obfuscation : appli minuscule, et un crash lisible vaut mieux.
            isMinifyEnabled = false
            // Signature stable (voir signingConfigs).
            signingConfig = signingConfigs.findByName("vinylia") ?: signingConfigs.getByName("debug")
        }
    }

    // BuildConfig.VERSION_NAME est lu par UpdateChecker
    buildFeatures { buildConfig = true }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

// Aucune dependance : HttpURLConnection + org.json du SDK suffisent, et
// l'APK reste a ~1 Mo pour une TV a 2 Go de RAM.
dependencies {}
