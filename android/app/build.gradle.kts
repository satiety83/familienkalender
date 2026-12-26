plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Versionsnummer: setzt der Release-Workflow aus dem Tag (app-v1.2.3 → 1.2.3 / 10203).
val appVersionName = providers.gradleProperty("appVersionName").orElse("0.0.0-dev").get()
val appVersionCode = providers.gradleProperty("appVersionCode").orElse("1").get().toInt()

// Release-Signatur: kommt im Workflow aus GitHub Secrets. Ohne sie wird mit dem Debug-Schlüssel signiert
// (nur für Tests; solche APKs lassen sich nicht als Update über eine echte Version installieren).
val releaseKeystore = providers.environmentVariable("ANDROID_KEYSTORE_FILE").orNull

// Fest eingebaute Server-Adresse (GitHub-Variable APP_SERVER_URL). Leer: Adresse wird bei der Einrichtung abgefragt.
val defaultServerUrl = providers.gradleProperty("appServerUrl")
    .orElse(providers.environmentVariable("APP_SERVER_URL"))
    .orElse("").get().trim().trimEnd('/')

android {
    namespace = "io.github.satiety83.familienkalender"
    compileSdk = 37

    defaultConfig {
        applicationId = "io.github.satiety83.familienkalender"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "DEFAULT_SERVER_URL", "\"$defaultServerUrl\"")
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
                keyAlias = providers.environmentVariable("ANDROID_KEY_ALIAS").orElse("familienkalender").get()
                keyPassword = providers.environmentVariable("ANDROID_KEYSTORE_PASSWORD").get()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.remoteviews)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.zxing.core)
    implementation(libs.play.services.code.scanner)
    debugImplementation(libs.androidx.compose.ui.tooling)
}
