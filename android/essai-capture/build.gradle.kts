// Application d'ESSAI du lot 0 (capture seulement). Kotlin est intégré au plugin Android 9.
plugins { id("com.android.application") }

android {
    namespace = "ci.optimum.transcribe.essai"
    compileSdk = 37
    defaultConfig {
        applicationId = "ci.optimum.transcribe.essai"
        minSdk = 29
        targetSdk = 36
        versionCode = 1
        versionName = "0.1-lot0"
    }
    sourceSets["main"].kotlin.directories.add("../noyau/src/main/kotlin")
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}

// Garde-fou : aucun APK sans accord, donné explicitement à la commande.
gradle.taskGraph.whenReady {
    val apk = allTasks.any { it.project == project && Regex("(package|assemble|install|bundle)(Debug|Release).*").matches(it.name) }
    if (apk && providers.gradleProperty("accordApk").orNull != "oui")
        throw GradleException("Génération d'APK non autorisée. Après accord : ajouter -PaccordApk=oui")
}
