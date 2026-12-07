plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
}

android {
    namespace = "com.jacob.echolingo"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.jacob.echolingo"
        // 29: AudioPlaybackCapture (capturing other apps' audio) requires Android 10.
        minSdk = 29
        targetSdk = 36
        versionCode = 16
        versionName = "0.6.1"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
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
        jniLibs {
            useLegacyPackaging = true
        }
        dex {
            useLegacyPackaging = true
        }
    }
}

dependencies {
    // k2-fsa sherpa-onnx v2.0.1: on-device VAD, ASR (Zipformer / SenseVoice) and speaker embeddings.
    implementation(files("libs/sherpa-onnx-2.0.1.aar"))
    // Google LiteRT-LM: on-device LLM inference (Gemma 4 / Qwen3 .litertlm models).
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")

    implementation(platform("androidx.compose:compose-bom:2026.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.core:core-ktx:1.19.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.0")
    implementation("androidx.lifecycle:lifecycle-service:2.11.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")

    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
}

val copyNamedApk = tasks.register<Copy>("copyNamedApk") {
    val ver = android.defaultConfig.versionName ?: "0.0.0"
    from(layout.buildDirectory.dir("outputs/apk/debug"))
    include("*.apk")
    into(rootProject.layout.projectDirectory.dir("dist"))
    rename { "EchoLingo-v$ver.apk" }
}

tasks.configureEach {
    if (name == "assembleDebug") {
        finalizedBy(copyNamedApk)
    }
}
