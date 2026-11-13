plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.childsafety.engine"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.childsafety.engine"
        minSdk = 29 // Android 10+
        targetSdk = 34
        versionCode = 31
        versionName = "0.2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // Default parent server (can be changed on the pairing screen).
        buildConfigField("String", "PARENT_SERVER_URL", "\"https://szulo.xdrandom.me\"")
        vectorDrawables {
            useSupportLibrary = true
        }
    }

    signingConfigs {
        create("release") {
            val keyStoreFile = rootProject.file("keystore/safeframe-release.jks")
            if (keyStoreFile.exists()) {
                storeFile = keyStoreFile
                storePassword = "safeframe2026"
                keyAlias = "safeframe"
                keyPassword = "safeframe2026"
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        debug {
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null && releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null && releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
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

    kotlinOptions {
        jvmTarget = "17"
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.11"
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            // Optional live contract test against a running parent server (see server/README.md).
            System.getenv("SF_CONTRACT_SERVER")?.let { url -> test.systemProperty("sf.contract.server", url) }
        }
    }

    sourceSets["main"].assets.srcDir(layout.buildDirectory.dir("generated/lexiconAssets"))

    androidResources {
        noCompress += "tflite"
        noCompress += "onnx"
    }

    applicationVariants.all {
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output?.outputFileName = "SafeFrame-v${versionName}.apk"
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.7.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.work:work-runtime-ktx:2.9.0")

    // Jetpack Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.04.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")

    // ONNX Runtime Mobile for Real-World AI Models (NudeNet, YOLOv8)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.17.0")

    // LiteRT / TensorFlow Lite Runtime + GPU Delegate
    implementation("org.tensorflow:tensorflow-lite:2.14.0")
    implementation("org.tensorflow:tensorflow-lite-support:0.4.4")
    implementation("org.tensorflow:tensorflow-lite-gpu:2.14.0")
    implementation("org.tensorflow:tensorflow-lite-gpu-api:2.14.0")

    // Unit Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    androidTestImplementation("androidx.test.ext:junit:1.1.5")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.5.1")
    
    // Networking
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}

// The Hungarian lexicon lives in shared/lexicon so the iOS keyboard and the tests use the same file.
val copyLexicon by tasks.registering(Copy::class) {
    from(rootProject.file("shared/lexicon")) { include("flagwords_*.json") }
    into(layout.buildDirectory.dir("generated/lexiconAssets"))
}
tasks.named("preBuild") { dependsOn(copyLexicon) }

afterEvaluate {
    tasks.named("assembleDebug") {
        doLast {
            copy {
                from(layout.buildDirectory.dir("outputs/apk/debug"))
                include("SafeFrame-*.apk")
                into(rootDir)
            }
            // Z:\APKs is the project's Windows drop folder; skipped on Linux/macOS build hosts.
            val isWindows = System.getProperty("os.name").lowercase().contains("windows")
            val zApksDir = File("Z:/APKs")
            if (isWindows && zApksDir.exists() && zApksDir.isDirectory) {
                copy {
                    from(layout.buildDirectory.dir("outputs/apk/debug"))
                    include("SafeFrame-*.apk")
                    into(zApksDir)
                }
            }
        }
    }
}
