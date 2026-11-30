plugins {
    id("com.android.application")
    id("com.android.legacy-kapt")
    id("org.jetbrains.kotlin.plugin.compose")
    id("io.objectbox")
}

if (file("google-services.json").isFile) {
    apply(plugin = "com.google.gms.google-services")
}

val liveTokenUrl = providers.gradleProperty("genieLiveTokenUrl").getOrElse("")
require(liveTokenUrl.isEmpty() || Regex("https://[A-Za-z0-9.-]+(?::[0-9]+)?(/[A-Za-z0-9_./%-]*)?").matches(liveTokenUrl)) {
    "genieLiveTokenUrl must be an HTTPS callable function URL"
}

android {
    namespace = "com.akimy.geniev2"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.akimy.geniev2"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.1"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "LIVE_TOKEN_URL", "\"$liveTokenUrl\"")
    }
    buildFeatures { compose = true; buildConfig = true }
    androidResources { noCompress += listOf("tflite", "zip") }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
kotlin { jvmToolchain(17) }

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("com.google.mediapipe:tasks-text:1.2.3")
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.alphacephei:vosk-android:0.3.47")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("com.google.firebase:firebase-ai:18.2.0")
    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1")
    implementation("com.google.firebase:firebase-ai-ondevice:16.0.0-beta08")
    debugImplementation("com.google.firebase:firebase-appcheck-debug:20.1.0")
    releaseImplementation("com.google.firebase:firebase-appcheck-playintegrity:20.1.0")
    testImplementation("junit:junit:4.13.2")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
