import java.io.File
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Wear OS app (Wear OS 3+). Same applicationId and signing key as the phone app, which the Data
// Layer requires. It has no INTERNET permission: everything comes through the paired phone.
android {
    namespace = "com.childsafety.engine.watch"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.childsafety.engine"
        minSdk = 30
        targetSdk = 34
        // Wear builds of the same app need their own version codes on Play.
        versionCode = 1000 + 67
        versionName = "2.15.0"
        resourceConfigurations += listOf("hu", "en")
    }

    signingConfigs {
        create("release") {
            val localProps = Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            fun secret(name: String): String? =
                System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name)

            val keyStoreFile = secret("SAFEFRAME_KEYSTORE_PATH")?.let { file(it) }
                ?: file(System.getProperty("user.home") + "/.safeframe/keys/safeframe-release.jks")
            val storePass = secret("SAFEFRAME_KEYSTORE_PASSWORD")
            if (keyStoreFile.exists() && storePass != null) {
                storeFile = keyStoreFile
                storePassword = storePass
                keyAlias = secret("SAFEFRAME_KEY_ALIAS") ?: "safeframe"
                keyPassword = secret("SAFEFRAME_KEY_PASSWORD") ?: storePass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        val releaseSigning = signingConfigs.findByName("release")?.takeIf { it.storeFile?.exists() == true }
        debug { if (releaseSigning != null) signingConfig = releaseSigning }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            if (releaseSigning != null) signingConfig = releaseSigning
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildFeatures { compose = true }
    composeOptions { kotlinCompilerExtensionVersion = "1.5.11" }

    sourceSets {
        getByName("main") {
            manifest.srcFile("android-resources/AndroidManifest.xml")
            java.setSrcDirs(listOf("code"))
            res.setSrcDirs(listOf("android-resources/res"))
        }
    }

    applicationVariants.all {
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            output?.outputFileName = "SafeFrame-Wear-v${versionName}.apk"
        }
    }
}

dependencies {
    implementation(project(":core")) // WatchContract only; the relay client is never used here
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.activity:activity-compose:1.8.2")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.7.0")
    implementation(platform("androidx.compose:compose-bom:2024.04.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.wear.compose:compose-material:1.3.1")
    implementation("androidx.wear.compose:compose-foundation:1.3.1")
    implementation("androidx.wear:wear-input:1.1.0")
    implementation("androidx.wear.tiles:tiles:1.3.0")
    implementation("androidx.wear.protolayout:protolayout:1.1.0")
    implementation("androidx.wear.protolayout:protolayout-material:1.1.0")
    implementation("androidx.wear.watchface:watchface-complications-data-source-ktx:1.2.1")
    implementation("com.google.android.gms:play-services-wearable:18.1.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.7.3")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-play-services:1.7.3")
    implementation("com.google.guava:guava:33.0.0-android") // ListenableFuture for the tile service
}

// Debug and release APKs also go to the repository root and Z:\APKs, like the phone app.
afterEvaluate {
    listOf("debug", "release").forEach { variant ->
        tasks.named("assemble${variant.replaceFirstChar { it.uppercase() }}") {
            doLast {
                val outputs = layout.buildDirectory.dir("outputs/apk/$variant")
                copy {
                    from(outputs)
                    include("SafeFrame-Wear-*.apk")
                    into(rootDir.parentFile)
                }
                val zApksDir = File("Z:/APKs") // not file(): "Z:" is a URL scheme off Windows
                if (zApksDir.exists() && zApksDir.isDirectory) {
                    copy {
                        from(outputs)
                        include("SafeFrame-Wear-*.apk")
                        into(zApksDir)
                    }
                }
            }
        }
    }
}

// Key rotation (2.6.0): the watch app keeps the phone app's signer (Data Layer), so it is rotated
// the same way. See gradle/rotate-signing.gradle.
extra["rotatedApkName"] = KotlinClosure0({ "SafeFrame-Wear-v${android.defaultConfig.versionName}.apk" })
apply(from = rootProject.file("gradle/rotate-signing.gradle"))
