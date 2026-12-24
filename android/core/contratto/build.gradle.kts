plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.openapi.generator)
}

// Solo codice generato da contracts/openapi.yaml, a ogni build: qui non si scrive a mano.
val generato = layout.buildDirectory.dir("generato/contratto")

openApiGenerate {
    generatorName = "kotlin"
    library.set("jvm-retrofit2")
    inputSpec = rootDir.resolve("../contracts/openapi.yaml").canonicalFile.path
    outputDir = generato.map { it.asFile.path }
    packageName = "app.foresta.contratto"
    cleanupOutput = true
    // Il campo di una domanda può essere uno che questa app non conosce ancora: un'enumerazione generata
    // non lo saprebbe dire, e un valore di ripiego indicherebbe il campo sbagliato.
    schemaMappings = mapOf("CampoVerifica" to "kotlin.String")
    configOptions = mapOf(
        "serializationLibrary" to "kotlinx_serialization",
        "useCoroutines" to "true",
        "omitGradleWrapper" to "true",
    )
    // Niente ApiClient generato: registra le richieste nei log e gestisce i token a modo suo.
    globalProperties = mapOf(
        "apis" to "",
        "models" to "",
        "supportingFiles" to "CollectionFormats.kt",
        "apiDocs" to "false",
        "modelDocs" to "false",
        "apiTests" to "false",
        "modelTests" to "false",
    )
}

kotlin {
    jvmToolchain(17)
    sourceSets.main { kotlin.srcDir(tasks.openApiGenerate.map { generato.get().dir("src/main/kotlin") }) }
}

dependencies {
    api(libs.retrofit)
    api(libs.okhttp)
    api(libs.serialization.json)
}
