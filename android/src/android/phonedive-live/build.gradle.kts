import java.util.Properties

// :phonedive-live — isolated Android Library carrying the complete Android
// Kotlin code of tamtom/phonedive v1.0.11 (GPL-3.0-only, Omar Altamimi),
// copied verbatim except for the minimal isolation edits documented in
// THIRD_PARTY_NOTICES.md (namespace, separate process, renamed strings).
// Its dependencies live ONLY here, never in :app's chat logic.
plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun localStr(key: String): String =
    (localProps.getProperty(key) ?: "").replace("\\", "\\\\").replace("\"", "\\\"")

android {
    namespace = "app.phonedive"
    // The host app compiles against SDK 36 (AGP 8.7.3); phonedive upstream
    // uses 37, but its code needs nothing above API 34, so 36 is safe.
    compileSdk = 36
    buildFeatures { buildConfig = true }
    defaultConfig {
        minSdk = 26
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        buildConfigField("String", "SEED_GEMINI_KEY", "\"${localStr("phonedive.gemini.key")}\"")
        buildConfigField("String", "SEED_DEEPSEEK_KEY", "\"${localStr("phonedive.deepseek.key")}\"")
        buildConfigField("String", "VERSION_NAME", "\"1.0.11\"")
    }
    buildTypes {
        release {
            // Never package developer credentials in a distributable build.
            buildConfigField("String", "SEED_GEMINI_KEY", "\"\"")
            buildConfigField("String", "SEED_DEEPSEEK_KEY", "\"\"")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    // Copied code uses break/continue in inline lambdas (Kotlin 2.2+ feature,
    // upstream builds with Kotlin 2.5.0; host pins 2.1.0).
    kotlinOptions { freeCompilerArgs += "-Xlanguage-version=2.2" }
    packaging {
        jniLibs.useLegacyPackaging = true
        dex.useLegacyPackaging = true
    }
    lint { checkReleaseBuilds = false }
}

dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    // Version pins lowered from upstream (okhttp 5.5.1 / core-ktx 1.20.0 /
    // browser 1.10.0) because those require AGP >= 8.9.1/9.1.0 and
    // compileSdk 37, while this host build is AGP 8.7.3 / compileSdk 36.
    // The copied code uses none of the newer APIs (verified by grep).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.browser:browser:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.32.0")
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
