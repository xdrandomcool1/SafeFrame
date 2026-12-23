import java.io.File
import java.security.MessageDigest
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.childsafety.engine"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.childsafety.engine"
        minSdk = 29 // Android 10+
        targetSdk = 34
        versionCode = 120
        versionName = "4.3.2"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Relay base URL (docs/OPERATIONS_AND_DEPLOY_GUIDE.md); defaults to the production relay
        // so local builds connect out of the box. Override via env or local.properties.
        val apiBase = (System.getenv("SAFEFRAME_API_BASE_URL")
            ?: Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }.getProperty("SAFEFRAME_API_BASE_URL"))
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: "https://safeframe-api.csg.technology"
        buildConfigField("String", "SAFEFRAME_API_BASE_URL", "\"$apiBase\"")
        // Optional FCM (instant notifications). Firebase project values, not secrets; empty = polling only.
        val localProps = Properties().apply {
            val f = rootProject.file("local.properties")
            if (f.exists()) f.inputStream().use { load(it) }
        }
        // Parent-only Google sign-in (mandatory) and optional family restore. Empty = the parent
        // gate shows an honest configuration error; the child role never uses this client id.
        listOf("FCM_PROJECT_ID", "FCM_APP_ID", "FCM_API_KEY", "FCM_SENDER_ID", "GOOGLE_WEB_CLIENT_ID").forEach { key ->
            val value = System.getenv(key) ?: localProps.getProperty(key, "")
            buildConfigField("String", key, "\"$value\"")
        }
        // 4.3.0 (docs/PAIRING_PROTOCOL.md §12): the dispatcher this app was built for. Public values, but
        // they decide who can read an SOS case, so they are built in and never taken from the network.
        // They belong to the production relay; a build for another relay sets its own in the environment.
        mapOf(
            "DISPATCHER_DEVICE_ID" to "SckNml8Tx_pa_CKPrgGW8Q",
            "DISPATCHER_X25519" to "M01388L3UYOD4hO5s1-iKmYUtzsSza7rOdnnS1bK2XU"
        ).forEach { (key, production) ->
            buildConfigField("String", key, "\"${System.getenv(key) ?: production}\"")
        }
        // 2.11.0: one detector model on every phone (ModelRuntime.MODEL_ASSET), pinned by SHA-256
        // at build time; ModelRuntime refuses a session whose bytes do not match. With a single
        // model a missing file would be a silent loss of protection, so the build stops instead.
        val modelFile = file("ai/model/safeframe_vision_320.onnx")
        if (!modelFile.isFile || modelFile.length() == 0L) {
            throw GradleException("Detector model missing: ${modelFile.path} (GEMINI.md §3A)")
        }
        val modelSha = MessageDigest.getInstance("SHA-256").digest(modelFile.readBytes())
            .joinToString("") { "%02x".format(it) }
        buildConfigField("String", "MODEL_SHA256", "\"$modelSha\"")
        // 3.4.0 (#5): the XNNPACK execution provider stays OFF in every shipped build. Only an A/B
        // test build turns it on: ./gradlew assembleRelease -Pxnnpack=true (GEMINI.md §3A).
        val xnnpack = (project.findProperty("xnnpack") as String?)?.toBoolean() == true
        buildConfigField("boolean", "XNNPACK", xnnpack.toString())
        // Hungarian first, English second; drops library translations we never show.
        resourceConfigurations += listOf("hu", "en")
        vectorDrawables {
            useSupportLibrary = true
        }
        // ABI filters are set per build type below, not here: a buildType's ndk.abiFilters is
        // MERGED into defaultConfig's rather than replacing it, so setting them here would make
        // the release filter (arm only, 2.8.0) silently ineffective.
    }

    signingConfigs {
        create("release") {
            // Secrets never live in this file: CI passes environment variables, this PC keeps
            // them in the gitignored SafeFrame-Android/local.properties.
            val localProps = Properties().apply {
                val f = rootProject.file("local.properties")
                if (f.exists()) f.inputStream().use { load(it) }
            }
            fun secret(name: String): String? =
                System.getenv(name)?.takeIf { it.isNotBlank() } ?: localProps.getProperty(name)

            // The keystore lives outside the repo from 2.6.0 (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Signing keys").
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
        debug {
            // arm64 (A33, Poco), armeabi-v7a for older phones, x86_64 for the emulator.
            ndk {
                abiFilters.clear()
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
            }
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null && releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            // 2.8.0: no x86_64 in the release APK. It existed for the emulator only, and every
            // ABI ships its own copy of the ~15 MB ONNX Runtime library. Debug keeps all three.
            ndk {
                abiFilters.clear()
                abiFilters += listOf("arm64-v8a", "armeabi-v7a")
            }
            val releaseSigning = signingConfigs.findByName("release")
            if (releaseSigning != null && releaseSigning.storeFile?.exists() == true) {
                signingConfig = releaseSigning
            }
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // 2.9.0: the one APK that installs everywhere (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Universal APK"). The
        // download page hands out this build, so a parent (and the emulator) needs no ABI guess;
        // the phones' own self-update keeps getting the smaller arm-only `release` build above.
        // Same signing key and same R8 rules as release: it must be installable over it.
        create("universal") {
            initWith(getByName("release"))
            ndk {
                abiFilters.clear()
                abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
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

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    androidResources {
        noCompress += listOf("onnx", "wav")
    }

    sourceSets {
        getByName("main") {
            manifest.srcFile("android-resources/AndroidManifest.xml")
            java.setSrcDirs(
                listOf(
                    "ai/detector",
                    "ai/screen-capture",
                    "ai/black-overlay",
                    "ai/safety-rules",
                    "ai/performance",
                    "keyboard",
                    "screens",
                    "widgets",
                    "family-and-protection"
                )
            )
            resources.setSrcDirs(emptyList<String>())
            res.setSrcDirs(listOf("android-resources/res"))
            assets.setSrcDirs(
                listOf(
                    "ai/model",
                    "keyboard/dictionaries",
                    "android-resources/assets"
                )
            )
            baselineProfiles.setSrcDirs(listOf("android-resources/baseline-profile"))
        }
        getByName("debug") {
            res.setSrcDirs(listOf("android-resources/debug-res"))
        }
        getByName("test") {
            java.setSrcDirs(listOf("tests/unit"))
        }
        getByName("androidTest") {
            java.setSrcDirs(listOf("tests/device-benchmarks"))
        }
    }

    applicationVariants.all {
        outputs.all {
            val output = this as? com.android.build.gradle.internal.api.BaseVariantOutputImpl
            // Every build type gets its own file name: all three land in the repository root and on
            // Z:\APKs, and one must never overwrite another. The debug build is the one that would
            // do it — it is signed with the release key too, so a plain name made it look like the
            // release APK while carrying every ABI and no R8 shrinking.
            val suffix = when (buildType.name) {
                "universal" -> "-universal"
                "debug" -> "-debug"
                else -> ""
            }
            output?.outputFileName = "SafeFrame-v${versionName}$suffix.apk"
        }
    }
}

dependencies {
    implementation(project(":core"))
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    // Installs the bundled baseline profile (android-resources/baseline-profile/baseline-prof.txt) for faster cold start
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    // Home-screen widgets (Glance, Figma 13:3)
    implementation("androidx.glance:glance-appwidget:1.1.1")
    // Wear OS watch app: state to the watch and actions back (Data Layer, no network on the watch)
    implementation("com.google.android.gms:play-services-wearable:18.2.0")
    // In-app map for "Hol van?" (OpenStreetMap tiles, no API key)
    implementation("org.osmdroid:osmdroid-android:6.1.20")
    // Optional instant push (data-only wake-ups); initialised only when configured, see sync/Push.kt
    implementation(platform("com.google.firebase:firebase-bom:33.7.0"))
    implementation("com.google.firebase:firebase-messaging")
    // Optional Google sign-in for restoring a family on a new parent phone (sync/ParentAccount.kt)
    implementation("androidx.credentials:credentials:1.3.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.3.0")
    implementation("com.google.android.libraries.identity.googleid:googleid:1.1.1")

    // Jetpack Compose
    val composeBom = platform("androidx.compose:compose-bom:2024.04.01")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    debugImplementation("androidx.compose.ui:ui-tooling")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")

    // Pairing: QR generation (ZXing core) and scanning (CameraX + ML Kit, on-device model)
    implementation("com.google.zxing:core:3.5.3")
    implementation("androidx.camera:camera-camera2:1.4.1")
    implementation("androidx.camera:camera-lifecycle:1.4.1")
    implementation("androidx.camera:camera-view:1.4.1")
    implementation("com.google.mlkit:barcode-scanning:17.3.0")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // ONNX Runtime Mobile for Real-World AI Models (NudeNet, YOLOv8)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")

    // Unit Testing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013") // the framework org.json is only a stub in JVM tests
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.6.1")

}

// Debug builds are also copied to the repository root and Z:\APKs (AGENTS.md), straight from the
// build output: they are not signed with the release key, so there is nothing to wait for.
// Release and universal APKs are copied by gradle/rotate-signing.gradle instead, after signing:
// a copy taken here would be the pre-rotation APK, which a 2.6.0+ phone refuses to install.
afterEvaluate {
    tasks.named("assembleDebug") {
        doLast {
            val outputs = layout.buildDirectory.dir("outputs/apk/debug")
            copy {
                from(outputs)
                include("SafeFrame-*.apk")
                // Repository root (one level above this Gradle project)
                into(rootDir.parentFile)
            }
            val zApksDir = File("Z:/APKs") // not file(): "Z:" is a URL scheme off Windows
            if (zApksDir.exists() && zApksDir.isDirectory) {
                copy {
                    from(outputs)
                    include("SafeFrame-*.apk")
                    into(zApksDir)
                }
            }
        }
    }
}

// Key rotation (2.6.0): shared with :wear, see gradle/rotate-signing.gradle.
extra["rotatedApkName"] = KotlinClosure0({ "SafeFrame-v${android.defaultConfig.versionName}.apk" })
// 2.9.0: the universal build is signed the same way and copied out by the same script.
extra["rotatedUniversalApkName"] =
    KotlinClosure0({ "SafeFrame-v${android.defaultConfig.versionName}-universal.apk" })
// File, not file(): Gradle's file() reads "Z:/..." as a URL and fails on Linux/macOS
// (CI, cloud agents). Off Windows the path is not absolute, so the Z: copy is simply skipped.
extra["apkCopyDirs"] = listOfNotNull(rootDir.parentFile, File("Z:/APKs").takeIf { it.isAbsolute })
apply(from = rootProject.file("gradle/rotate-signing.gradle"))
apply(from = rootProject.file("gradle/rust-build.gradle"))

// Self-update (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "App updates"): `gradlew publishUpdate [-PupdateNotes="..."]` builds
// the signed release APK and writes it with latest.json to <repo>/dist/update/, ready to copy into
// the relay's releases/ directory. A stable publish replaces latest.json (and ends any canary).
// Canary (docs/OPERATIONS_AND_DEPLOY_GUIDE.md "Canary release"): `-Pcanary=true -PcanaryDevices=id1,id2` reads the
// current dist/update/latest.json, keeps its stable part byte-for-byte in meaning, and writes only
// the `canary` block; the stable APK is not touched.
tasks.register("publishUpdate") {
    dependsOn("assembleRelease", "rotateReleaseSigning")
    doLast {
        val name = "SafeFrame-v${android.defaultConfig.versionName}.apk"
        val apk = layout.buildDirectory.file("outputs/apk/release/$name").get().asFile
        check(apk.exists()) { "missing $apk" }
        val canary = (findProperty("canary") as String?)?.toBoolean() == true
        val outDir = rootDir.parentFile.resolve("dist/update")
        val manifestFile = outDir.resolve("latest.json")
        // Canary: keep the stable part of the existing latest.json (and its APK) untouched.
        val existing: Map<*, *>? = if (manifestFile.exists()) {
            groovy.json.JsonSlurper().parse(manifestFile) as? Map<*, *>
        } else null
        if (canary) {
            check(existing != null && existing["versionCode"] != null) {
                "canary needs the current stable $manifestFile (copy it from the relay's releases/ first)"
            }
            outDir.mkdirs()
        } else {
            outDir.deleteRecursively()
            outDir.mkdirs()
        }
        val copy = apk.copyTo(outDir.resolve(name), overwrite = true)
        val digest = MessageDigest.getInstance("SHA-256")
        copy.inputStream().use { input ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = input.read(buf); if (n < 0) break; digest.update(buf, 0, n) }
        }
        val sha = digest.digest().joinToString("") { "%02x".format(it) }
        val release = linkedMapOf<String, Any?>(
            "versionCode" to android.defaultConfig.versionCode,
            "versionName" to android.defaultConfig.versionName,
            "file" to name,
            "sha256" to sha,
            "size" to copy.length(),
            "notes" to (findProperty("updateNotes") as String?).orEmpty().take(500)
        )
        val manifest: Map<String, Any?> = if (canary) {
            val devices = (findProperty("canaryDevices") as String?).orEmpty()
                .split(',').map { it.trim() }.filter { it.isNotEmpty() }
            check(devices.isNotEmpty()) { "-PcanaryDevices=id1,id2 is required with -Pcanary=true" }
            devices.forEach { id ->
                check(Regex("^[A-Za-z0-9_-]{22}$").matches(id)) { "not a device id: $id (Settings → Adatvédelem shows it)" }
            }
            val stableVersion = (existing!!["versionCode"] as Number).toInt()
            check(android.defaultConfig.versionCode!! > stableVersion) {
                "canary versionCode ${android.defaultConfig.versionCode} must be above stable $stableVersion"
            }
            // Stable fields exactly as they were; only the canary block is (re)written.
            val stable = LinkedHashMap<String, Any?>()
            existing.forEach { (k, v) -> if (k != "canary") stable[k.toString()] = v }
            stable + ("canary" to (release + ("devices" to devices)))
        } else {
            // A stable release ends any canary.
            release
        }
        manifestFile.writeText(groovy.json.JsonOutput.toJson(manifest) + System.lineSeparator())
        println(if (canary) "Canary update ready in $outDir (stable part unchanged)" else "Update ready in $outDir")
    }
}
