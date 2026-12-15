plugins {
    id("org.jetbrains.kotlin.jvm")
}

// Pure Kotlin/JVM: domain models, classifier, limit policy, wire crypto and sync. No Android
// APIs here, so everything is unit-testable on the JVM and mirrors SafeFrameKit (Swift).
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    jvmToolchain(17)
    sourceSets {
        val main by getting {
            kotlin.setSrcDirs(
                listOf(
                    "ai-grid",
                    "crypto-and-sync",
                    "family-rules",
                    "native-bridge",
                    "text-safety",
                    "watch-contract"
                )
            )
        }
        val test by getting {
            kotlin.setSrcDirs(listOf("tests"))
        }
    }
}

tasks.withType<Test>().configureEach {
    val rustReleaseDir = rootProject.file("rust-core/target/release")
    if (rustReleaseDir.isDirectory) {
        systemProperty("java.library.path", rustReleaseDir.absolutePath)
    }
    // 3.6.0: CI passes -PrequireNative=true so the native/BouncyCastle differential tests fail
    // (instead of skipping) when the host library was not built.
    systemProperty("safeframe.requireNative", (findProperty("requireNative") ?: "false").toString())
}

dependencies {
    // Lightweight API only (X25519, Ed25519, ChaCha20-Poly1305, HKDF): identical behaviour on
    // every Android version from minSdk 29, unlike the platform providers.
    implementation("org.bouncycastle:bcprov-jdk18on:1.78.1")
    // The only network client in the app (INTERNET is used by nothing else).
    api("com.squareup.okhttp3:okhttp:4.12.0")
    // Android ships org.json in the framework; the JVM tests need the real thing.
    compileOnly("org.json:json:20231013")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20231013")
}
