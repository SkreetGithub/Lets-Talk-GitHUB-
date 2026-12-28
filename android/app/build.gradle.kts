import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Public client values only (same as the iPhone app's Secrets.xcconfig). Never a service-role key.
// The anon key is read from (first match wins):
//   1. android/local.properties          LETTALK_SUPABASE_ANON_KEY=...
//   2. a Gradle property                 -PLETTALK_SUPABASE_ANON_KEY=... or ~/.gradle/gradle.properties
//   3. an environment variable           LETTALK_SUPABASE_ANON_KEY (GitHub Actions repo secret)
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun clientValue(name: String, default: String = ""): String =
    (localProps.getProperty(name) ?: (project.findProperty(name) as String?) ?: System.getenv(name) ?: default).trim()

// Google push (FCM) is OPTIONAL and only a wake-up signal: it is switched on only when
// android/app/google-services.json exists (see android/server-NOT-APPLIED/SETUP_FCM.md).
// Without the file the app builds normally and relies on the "Always ready for calls" service.
val fcmEnabled = file("google-services.json").exists()
if (fcmEnabled) apply(plugin = "com.google.gms.google-services")

val supabaseUrl = clientValue("LETTALK_SUPABASE_URL", "https://tbjsaubpwyloyjpiibbr.supabase.co")
val supabaseAnonKey = clientValue("LETTALK_SUPABASE_ANON_KEY")

android {
    namespace = "com.upappllc.lettalk"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.upappllc.lettalk"
        minSdk = 26
        targetSdk = 36        // Google Play: new apps must target Android 16
        versionCode = 3
        versionName = "1.0"
        buildConfigField("String", "SUPABASE_URL", "\"$supabaseUrl\"")
        buildConfigField("String", "SUPABASE_ANON_KEY", "\"$supabaseAnonKey\"")
        buildConfigField("boolean", "FCM_ENABLED", fcmEnabled.toString())
        // Group calls (up to 4) need docs/NOT_APPLIED_09_group_calls.sql on the server: off by default.
        buildConfigField("boolean", "GROUP_CALLS", clientValue("LETTALK_GROUP_CALLS", "false").equals("true", true).toString())
        // The sample-data mode can only be opened in test builds. The store version ignores it unless
        // CI builds a throwaway copy with LETTALK_DEMO_ALLOWED=true to check that it opens.
        buildConfigField("boolean", "DEMO_ALLOWED", clientValue("LETTALK_DEMO_ALLOWED", "false").equals("true", true).toString())
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    // The upload key belongs to the owner and never lives in this repo (android/SIGNING.md).
    // With no key set, the store bundle stays unsigned.
    val uploadKey = System.getenv("LETTALK_UPLOAD_KEYSTORE").orEmpty()
    signingConfigs {
        if (uploadKey.isNotEmpty()) create("upload") {
            storeFile = file(uploadKey)
            storePassword = System.getenv("LETTALK_UPLOAD_STORE_PASSWORD")
            keyAlias = System.getenv("LETTALK_UPLOAD_KEY_ALIAS") ?: "upload"
            keyPassword = System.getenv("LETTALK_UPLOAD_KEY_PASSWORD") ?: System.getenv("LETTALK_UPLOAD_STORE_PASSWORD")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("upload")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        debug {
            buildConfigField("boolean", "DEMO_ALLOWED", "true")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    lint {
        // Strings without a translation fall back to English, like the iPhone app.
        disable += setOf("MissingTranslation", "ExtraTranslation")
    }
    packaging {
        resources.excludes += setOf("META-INF/AL2.0", "META-INF/LGPL2.1")
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.12.01")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.navigation:navigation-compose:2.8.5")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Backend: plain HTTPS to Supabase (Auth, PostgREST, Storage, Edge Functions).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Sign in with Google (Supabase OAuth in a Custom Tab).
    implementation("androidx.browser:browser:1.8.0")
    // Photos (avatars, chat images through signed URLs).
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // QR codes: make mine, scan theirs.
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.journeyapps:zxing-android-embedded:4.3.0")
    // Text in a picture for the translator (ML Kit, read on the phone; the files are in the app, no Google Play services needed).
    implementation("com.google.mlkit:text-recognition:16.0.1")
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    implementation("com.google.mlkit:text-recognition-devanagari:16.0.1")
    implementation("com.google.mlkit:text-recognition-japanese:16.0.1")
    implementation("com.google.mlkit:text-recognition-korean:16.0.1")
    // Calls (same WebRTC as the iPhone app, Google's libwebrtc).
    implementation("io.getstream:stream-webrtc-android:1.3.10")
    // Optional Google push wake-up (inactive unless google-services.json is added). Nothing is stored in Firebase.
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")

    // Emulator UI tests (demo mode, no server).
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}
