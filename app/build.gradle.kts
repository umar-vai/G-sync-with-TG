import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Telegram API credentials live outside the source code.
val secrets = Properties().apply {
    val f = rootProject.file("secrets.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Phone CPUs by default; pass -Pabi=x86_64 to build for the emulator.
val abis = (findProperty("abi") as String?)?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")

android {
    namespace = "app.gallerysync"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.gallerysync"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "2.3"
        ndk { abiFilters += abis }
        buildConfigField("int", "TG_API_ID", (secrets.getProperty("TG_API_ID") ?: "0"))
        // false for the Play Store build: Play doesn't allow apps to update themselves.
        buildConfigField("boolean", "SELF_UPDATE", (findProperty("selfUpdate") as String? ?: "true"))
        buildConfigField("String", "TG_API_HASH", "\"${secrets.getProperty("TG_API_HASH") ?: ""}\"")
    }

    signingConfigs {
        create("release") {
            storeFile = rootProject.file("keystore/gallerysync.jks")
            storePassword = secrets.getProperty("SIGN_STORE_PASSWORD")
            keyAlias = secrets.getProperty("SIGN_KEY_ALIAS")
            keyPassword = secrets.getProperty("SIGN_KEY_PASSWORD")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("release")
        }
    }

    packaging {
        jniLibs { useLegacyPackaging = true } // compress TDLib inside the APK
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("io.coil-kt:coil-video:2.7.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("dev.g000sha256:tdl-coroutines:19.0.0")
}
