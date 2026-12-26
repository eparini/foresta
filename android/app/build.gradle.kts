import com.android.build.api.variant.BuildConfigField

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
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
        testInstrumentationRunner = "app.foresta.famiglia.Corridore"
    }
    buildFeatures {
        compose = true
        buildConfig = true
        aidl = true
    }
    testOptions { unitTests.isIncludeAndroidResources = true }
    // Il server finto e il percorso completo girano sia con Robolectric sia sull'emulatore.
    sourceSets {
        named("test") { kotlin.directories += "src/provaCondivisa/kotlin" }
        named("androidTest") { kotlin.directories += "src/provaCondivisa/kotlin" }
    }
    // VectorPath: l'icona è definitiva e i suoi tracciati lunghi non si semplificano.
    lint { warningsAsErrors = true; informational += "VectorPath"; disable += listOf("GradleDependency", "NewerVersionAvailable", "AndroidGradlePluginVersion") }
}

// Indirizzo dell'API, con o senza barra finale. Il traffico in chiaro è ammesso solo in debug e solo
// verso il computer che ospita l'emulatore (src/debug/res/xml/rete.xml).
androidComponents.onVariants { variante ->
    val proprieta = providers.gradleProperty("foresta.indirizzoApi")
    val indirizzo = if (variante.buildType == "debug") {
        proprieta.orElse("http://10.0.2.2:8080/v1/")
    } else {
        proprieta.orElse("").map {
            require(it.startsWith("https://")) { "Per il rilascio serve -Pforesta.indirizzoApi=https://…/v1/" }
            it
        }
    }
    variante.buildConfigFields?.put("INDIRIZZO_API", indirizzo.map { BuildConfigField("String", "\"${it.trimEnd('/')}/\"", null) })
}

dependencies {
    implementation(project(":core:design"))
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.core.splashscreen)
    implementation(project(":core:dati"))
    implementation(libs.coroutines.android)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.navigation.compose)
    implementation(libs.credentials)
    implementation(libs.credentials.play.services)
    implementation(libs.googleid)
    implementation(libs.scanner.documenti)
    implementation(libs.work.runtime)
    implementation(libs.firebase.messaging)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.compose.ui.test)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.work.testing)
    testImplementation(libs.okhttp.mockwebserver)
    debugImplementation(libs.compose.ui.test.manifest)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.okhttp.mockwebserver)
}
