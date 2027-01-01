plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.chaquo.python")
}

android {
    namespace = "com.gnet.app"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.sitra.app"
        minSdk = 26
        targetSdk = 34
        versionCode = 62
        versionName = "0.22.0"
        // Chaquopy CPython native lib; ship arm64 only (a71).
        ndk { abiFilters += "arm64-v8a" }
    }

    // Signed release: CI decodes the keystore from repo secrets
    // and passes these env vars (see build-android.yml
    // signed_release input). Absent env = unsigned release build,
    // debug builds unaffected. Never commit a keystore.
    signingConfigs {
        create("release") {
            val ks = System.getenv("KEYSTORE_PATH")
            if (!ks.isNullOrBlank()) {
                storeFile = file(ks)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // Actions ships the debug APK, so R8 runs there too: the
        // extended-icons + BouncyCastle dex is the main cold-start cost.
        debug {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        release {
            if (!System.getenv("KEYSTORE_PATH").isNullOrBlank()) {
                signingConfig = signingConfigs.getByName("release")
            }
            isMinifyEnabled = true
            isShrinkResources = true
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
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
            // BouncyCastle multi-release jars collide on these.
            excludes += "META-INF/versions/**"
            excludes += "META-INF/*.SF"
            excludes += "META-INF/*.DSA"
            excludes += "META-INF/*.RSA"
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2024.09.03")
    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.core:core-splashscreen:1.0.1")
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.4")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    // WebView proxy override for the Browser utility (Use G-net).
    implementation("androidx.webkit:webkit:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // BouncyCastle: per-user CA + on-the-fly leaf certificate generation.
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    implementation("org.bouncycastle:bcpkix-jdk18on:1.78.1")
    // Animated .tgs stickers (gzipped Lottie JSON). 6.6.2 is the
    // release contemporaneous with compose-bom 2024.09.03 /
    // Kotlin 2.0.20 / compileSdk 34; later 6.6.x raise compileSdk.
    implementation("com.airbnb.android:lottie-compose:6.6.2")
    // App lock: BiometricManager availability (prompt is the
    // platform BiometricPrompt; androidx prompt needs a
    // FragmentActivity, MainActivity is ComponentActivity).
    implementation("androidx.biometric:biometric:1.1.0")
    // QR share: ZXing core encode/decode + CameraX analysis.
    // CameraX 1.3.4 is the last line on compileSdk 34.
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-core:1.3.4")
    implementation("androidx.camera:camera-camera2:1.3.4")
    implementation("androidx.camera:camera-lifecycle:1.3.4")
    implementation("androidx.camera:camera-view:1.3.4")
}

chaquopy {
    defaultConfig {
        version = "3.12"
        pip {
            install("telethon==1.46.0")
            install("pyaes==1.6.1")
        }
        // Bytecode precompilation OFF (v0.11.2): .pyc compilation runs
        // the host buildPython, which must match the target CPython
        // 3.12 exactly — GitHub runners default to Python 3.14 and
        // generateDebugPythonRequirements failed with "buildPython
        // version 3.14.4 is incompatible". Disabling pyc makes the
        // build independent of the host Python version everywhere
        // (Actions, local). Cost: .py sources compile in memory on
        // first Telegram open, which is already lazy/off-startup.
        // The workflow also pins Python 3.12 (setup-python) so pip
        // resolution stays deterministic.
        pyc {
            src = false
            pip = false
            stdlib = false
        }
    }
}
