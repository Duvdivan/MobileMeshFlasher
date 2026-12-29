import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A release is signed with a key kept outside this repository. The properties file names the keystore and
// its passwords; without it a release build is left unsigned, so anyone can still build the app.
val signing = Properties().apply {
    val path = System.getenv("MOBILEMESHFLASHER_KEYSTORE_PROPERTIES")
        ?: (System.getProperty("user.home") + "/.mobilemeshflasher/keystore.properties")
    val file = File(path)
    if (file.exists()) file.inputStream().use { load(it) }
}

android {
    namespace = "org.mobilemeshflasher.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.mobilemeshflasher.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 241
        versionName = "2.4.1"
        // How the app introduces itself to web servers. Empty means by its own name and version; a test build can say otherwise.
        buildConfigField("String", "WEB_AGENT", "\"${findProperty("webAgent") ?: ""}\"")
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    signingConfigs {
        if (signing.containsKey("storeFile")) create("release") {
            storeFile = File(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            // Unused library code is left out, which more than halves the download. Names are kept (see
            // proguard-rules.pro), so a crash report from a release still reads as the source does.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (signing.containsKey("storeFile")) signingConfig = signingConfigs.getByName("release")
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation(platform("androidx.compose:compose-bom:2025.01.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    implementation("com.github.mik3y:usb-serial-for-android:3.9.0")
}
