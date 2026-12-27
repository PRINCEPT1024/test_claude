plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.inknotes.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.inknotes.app"
        minSdk = 26
        targetSdk = 36
        // Raise versionCode for every upload to Google Play.
        versionCode = 1
        versionName = "1.0.0"
    }

    // Release signing with your upload key. Nothing secret is stored here: the four values come
    // from ~/.gradle/gradle.properties or from environment variables (as in the release workflow).
    // Without them, release builds are simply left unsigned.
    val signingValue = { name: String ->
        providers.gradleProperty(name).orElse(providers.environmentVariable(name)).orNull?.takeIf { it.isNotBlank() }
    }
    val storePath = signingValue("INKNOTES_STORE_FILE")
    signingConfigs {
        if (storePath != null) {
            create("release") {
                storeFile = file(storePath)
                storePassword = signingValue("INKNOTES_STORE_PASSWORD")
                keyAlias = signingValue("INKNOTES_KEY_ALIAS") ?: "upload"
                keyPassword = signingValue("INKNOTES_KEY_PASSWORD") ?: signingValue("INKNOTES_STORE_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            // R8 removes unused code and resources (a smaller download); names are kept, see the rules file.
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
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.17.0")
    implementation("androidx.appcompat:appcompat:1.7.1")
    implementation("androidx.activity:activity-ktx:1.11.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("com.google.android.material:material:1.13.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    // Fingerprint / face unlock of protected notebooks (keys sealed in the Android Keystore).
    implementation("androidx.biometric:biometric:1.4.0")
    // Lower-latency ink: front-buffered drawing of the stroke in progress, and pen motion prediction.
    implementation("androidx.graphics:graphics-core:1.0.4")
    implementation("androidx.input:input-motionprediction:1.0.1")
    // On-device handwriting recognition (handwriting to text, search, maths).
    implementation("com.google.mlkit:digital-ink-recognition:19.0.0")
    // On-device text recognition (words in pictures and PDF pages, for search), through Play services.
    implementation("com.google.android.gms:play-services-mlkit-text-recognition:19.0.2")

    testImplementation("junit:junit:4.13.2")
    // Real org.json for JVM unit tests (the Android stub throws).
    testImplementation("org.json:json:20240303")
}
