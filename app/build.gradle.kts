import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val xferGoKeystorePath = System.getenv("XFERGO_KEYSTORE_PATH")
val xferGoKeystorePassword = System.getenv("XFERGO_KEYSTORE_PASSWORD")
val xferGoKeyAlias = System.getenv("XFERGO_KEY_ALIAS")
val xferGoKeyPassword = System.getenv("XFERGO_KEY_PASSWORD")

android {
    namespace = "com.xfergo.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.xfergo.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "0.1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    signingConfigs {
        create("release") {
            if (!xferGoKeystorePath.isNullOrBlank()) {
                storeFile = file(xferGoKeystorePath)
                storePassword = xferGoKeystorePassword
                keyAlias = xferGoKeyAlias
                keyPassword = xferGoKeyPassword
            }
        }
    }
    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { compose = true }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")
    // WebRTC carries file bytes peer-to-peer; Firebase is signaling-only.
    implementation("io.github.webrtc-sdk:android:150.7871.10")
    // Firebase SDKs are included; runtime initialization awaits the owner's project config.
    implementation(platform("com.google.firebase:firebase-bom:35.3.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-database")
    debugImplementation("androidx.compose.ui:ui-tooling")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
}
