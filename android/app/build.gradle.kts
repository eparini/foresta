plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// google-services.json non è nel repository: senza, l'app compila ma non riceve notifiche.
if (file("google-services.json").exists()) {
    apply(plugin = libs.plugins.google.services.get().pluginId)
}

android {
    namespace = "app.foresta.famiglia"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "app.foresta.famiglia"
        minSdk = 30
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        val clientId = providers.gradleProperty("foresta.googleServerClientId").get()
        buildConfigField("String", "GOOGLE_SERVER_CLIENT_ID", "\"$clientId\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint { warningsAsErrors = true; disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion") }
}

dependencies {
    implementation(project(":core:design"))
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
}
