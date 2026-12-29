import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.noel.ocamino"
    compileSdk {
        version = release(36)
    }

    defaultConfig {
        applicationId = "com.noel.ocamino"
        minSdk = 30
        targetSdk = 36
        versionCode = 2
        versionName = "1.0.0"
    }

    // The release key stays out of the repo: signing.properties (storeFile, storePassword, keyAlias,
    // keyPassword). Without it, release builds come out unsigned.
    val signing = rootProject.file("signing.properties").takeIf { it.exists() }
        ?.let { f -> Properties().apply { f.inputStream().use { s -> load(s) } } }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = file(signing.getProperty("storeFile"))
            storePassword = signing.getProperty("storePassword")
            keyAlias = signing.getProperty("keyAlias")
            keyPassword = signing.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.osmdroid)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250517")
}
