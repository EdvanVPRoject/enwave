import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.enwave.music.wear"
    compileSdk = 36

    defaultConfig {
        // MUST match phone app's applicationId so Google Play Services Wearable Data Layer syncs over Bluetooth!
        applicationId = "com.enwave.music"
        minSdk = 30
        targetSdk = 34
        versionCode = 12
        versionName = "4.3.0-wear"
    }

    val keystorePath = System.getenv("ENWAVE_KEYSTORE_PATH")
    val keystoreFile = keystorePath?.let { File(it) }?.takeIf { it.exists() }

    signingConfigs {
        create("enwaveRelease") {
            if (keystoreFile != null) {
                storeFile = keystoreFile
                storePassword = System.getenv("ENWAVE_KEYSTORE_PASSWORD") ?: ""
                keyAlias = System.getenv("ENWAVE_KEY_ALIAS") ?: ""
                keyPassword = System.getenv("ENWAVE_KEY_PASSWORD") ?: ""
            }
        }
    }

    buildTypes {
        debug {
            isDebuggable = true
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (keystoreFile != null) {
                signingConfig = signingConfigs.getByName("enwaveRelease")
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.16.0")
    implementation("androidx.activity:activity-compose:1.10.1")

    val composeBom = platform("androidx.compose:compose-bom:2025.05.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-extended")

    // Wear OS Compose (optimized for circular AMOLED watches like Xiaomi Watch 2)
    implementation("androidx.wear.compose:compose-material:1.4.1")
    implementation("androidx.wear.compose:compose-foundation:1.4.1")

    // Bluetooth Wearable Data Layer sync with ENWave phone app
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
