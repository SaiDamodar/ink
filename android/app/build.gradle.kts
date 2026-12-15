plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "home.sai.ink"
    compileSdk = 37
    defaultConfig {
        applicationId = "home.sai.ink"
        minSdk = 29          // Xiaomi Pad 7 runs far newer; 29 keeps PdfRenderer + UsageStats APIs simple
        targetSdk = 36
        versionCode = 86
        versionName = "2.0.7"
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }   // the Pad + Waydroid; drops 2 unused copies of every native lib
    }
    androidResources { noCompress += "tflite" }   // the shape model is memory-mapped straight from the APK
    buildTypes {
        release {
            isMinifyEnabled = true        // R8: debug Compose is several times slower and 5x bigger
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName("debug")   // personal sideload only
        }
    }
    buildFeatures { compose = true }
}

dependencies {
    val bom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(bom)
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.ink:ink-authoring:1.0.0")
    implementation("androidx.ink:ink-brush:1.0.0")
    implementation("androidx.ink:ink-geometry:1.0.0")
    implementation("androidx.ink:ink-rendering:1.0.0")
    implementation("androidx.ink:ink-strokes:1.0.0")
    implementation("androidx.input:input-motionprediction:1.0.0")
    implementation("androidx.work:work-runtime-ktx:2.12.0")
    implementation("com.google.ai.edge.litert:litert:1.4.2")   // Notewise's shape classifier (assets/shapes.tflite)
    implementation("com.google.android.gms:play-services-mlkit-subject-segmentation:16.0.0-beta1")   // image Remove background (BgRemove.kt)
    implementation("com.google.android.gms:play-services-mlkit-document-scanner:16.0.0")   // Scan document (Scan.kt)
    implementation("com.google.mlkit:digital-ink-recognition:19.0.0")   // selectable/searchable handwriting (Handwriting.kt)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")   // installs baseline profiles from deps (Compose ships one) at first run: less first-scroll JIT jank
}
