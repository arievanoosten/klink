import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Ondertekenen: zet storeFile, storePassword, keyAlias en keyPassword in ondertekening.properties. Zonder dat bestand blijft de release onondertekend.
val ondertekening = Properties().apply {
    val f = rootProject.file("ondertekening.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "nl.thuis.deurbel"
    compileSdk = 35
    defaultConfig {
        applicationId = "nl.thuis.deurbel"
        minSdk = 26
        targetSdk = 35
        versionCode = (project.findProperty("versieCode") as String? ?: "1").toInt()
        versionName = project.findProperty("versieNaam") as String? ?: "0.1"
    }
    signingConfigs {
        create("uitgave") {
            if (ondertekening.isNotEmpty()) {
                storeFile = file(ondertekening.getProperty("storeFile"))
                storePassword = ondertekening.getProperty("storePassword")
                keyAlias = ondertekening.getProperty("keyAlias")
                keyPassword = ondertekening.getProperty("keyPassword")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            if (ondertekening.isNotEmpty()) signingConfig = signingConfigs.getByName("uitgave")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    lint { checkReleaseBuilds = false }
    testOptions { unitTests.isIncludeAndroidResources = true }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation(platform("androidx.compose:compose-bom:2024.12.01"))
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("org.robolectric:robolectric:4.14.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}
