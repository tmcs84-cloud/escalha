plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "pt.tiago.horas"
    compileSdk = 35

    defaultConfig {
        applicationId = "pt.tiago.horas"
        minSdk = 26
        targetSdk = 35
        versionCode = 15
        versionName = "1.14"
    }

    // Duas versões: a do Tiago (com os muros e a folha) e a dos colegas (só GNR e notas, tudo no telemóvel).
    flavorDimensions += "quem"
    productFlavors {
        create("tiago") {
            dimension = "quem"
            buildConfigField("boolean", "COLEGAS", "false")
            resValue("string", "app_name", "Controlo de Horas")
        }
        create("colegas") {
            dimension = "quem"
            applicationIdSuffix = ".colegas"
            buildConfigField("boolean", "COLEGAS", "true")
            resValue("string", "app_name", "Escalha")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Assina com a chave de debug para poderes instalar diretamente no telemóvel.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // Para ler o texto da escala em PDF.
    implementation("com.tom-roush:pdfbox-android:2.0.27.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    // Previsão do tempo: espera pela internet (Wi-Fi ou dados móveis) mesmo com a app fechada.
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Ler o texto das fotos (faturas, recibos…) no próprio telemóvel, sem internet.
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
