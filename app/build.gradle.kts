import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing. AI_LAUNCHER_SIGNING names a properties file, kept outside this project, with
// storeFile (relative to that file), storePassword, keyAlias and keyPassword.
// Without it, a release build is signed with your own debug key.
val signing = System.getenv("AI_LAUNCHER_SIGNING")?.let { File(it) }?.takeIf { it.exists() }
val keys = Properties().apply { signing?.inputStream()?.use { load(it) } }

android {
    namespace = "app.tiffin.launcher"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.tiffin.launcher2"
        minSdk = 34
        targetSdk = 35
        versionCode = 25
        versionName = "5.1.1"
    }
    signingConfigs {
        if (signing != null) create("release") {
            storeFile = File(signing.parentFile, keys.getProperty("storeFile"))
            storePassword = keys.getProperty("storePassword")
            keyAlias = keys.getProperty("keyAlias")
            keyPassword = keys.getProperty("keyPassword")
        }
    }
    buildTypes {
        release {
            // The library for Claude is large, and little of it is used
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        // The one to download. Without the accessibility service and the notification listener, which Google Play Protect
        // blocks in apps from outside a store, so without double tap to sleep, dots and Now playing. See src/sideload.
        create("sideload") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
        }
    }
    // Google's encrypted list of libraries has no use outside the Play Store.
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { aidl = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
}

dependencies {
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.core:core-ktx:1.13.1")
    // Shows a page of the user's own browser over the launcher
    implementation("androidx.browser:browser:1.8.0")
    // Tells how a folding phone is held, and where its crease is
    implementation("androidx.window:window:1.3.0")
    implementation("androidx.window:window-java:1.3.0")
    // Answers on the AI page, with the user's own Claude API key
    implementation("com.anthropic:anthropic-java:3.24.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
