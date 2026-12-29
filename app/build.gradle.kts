import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// La firma vive fuera del código: firma.properties y el .jks no se comparten.
val firma = Properties().apply {
    rootProject.file("firma.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}

android {
    namespace = "app.puente.avisos"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.puente.avisos"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "1.5.1"
    }
    signingConfigs {
        if (!firma.isEmpty) create("propia") {
            storeFile = rootProject.file(firma.getProperty("archivo"))
            storePassword = firma.getProperty("clave")
            keyAlias = firma.getProperty("alias")
            keyPassword = firma.getProperty("clave")
        }
    }
    buildTypes {
        release { signingConfig = signingConfigs.findByName("propia") }
    }
    buildFeatures { viewBinding = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.work:work-runtime:2.9.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("androidx.work:work-testing:2.9.1")
}
