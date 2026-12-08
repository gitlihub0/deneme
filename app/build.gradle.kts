plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// CI sürüm etiketinden (v1.2.3) bu değerleri verir; yerelde varsayılanlar kullanılır.
val appVersionName = (project.findProperty("appVersionName") as String?) ?: "2.0.0"
val appVersionCode = ((project.findProperty("appVersionCode") as String?) ?: "20000").toInt()
// Uygulama içi güncelleme bu depodaki GitHub sürümlerine bakar (CI otomatik doldurur).
val githubRepo = (project.findProperty("githubRepo") as String?) ?: "KULLANICI_ADIN/webtoon-ceviri"

// Sabit imza: güncellemelerin eski sürümün üstüne kurulabilmesi için her sürüm aynı anahtarla imzalanmalı.
val ksPath: String? = System.getenv("KEYSTORE_PATH")

android {
    namespace = "com.webtoon.ceviri"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.webtoon.ceviri"
        minSdk = 24
        targetSdk = 34
        versionCode = appVersionCode
        versionName = appVersionName
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }
    buildFeatures { buildConfig = true }
    signingConfigs {
        if (ksPath != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.8.1")
    implementation("com.google.mlkit:text-recognition:16.0.1")
}
