import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

// Release signing comes from environment variables (GitHub Actions secrets) or, for local builds,
// from keystore.properties in the project root. Neither the key nor that file is ever committed.
val signingProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun signingValue(prop: String, env: String): String? = System.getenv(env) ?: signingProps.getProperty(prop)
val releaseStoreFile = signingValue("storeFile", "PROTECTTV_KEYSTORE")

android {
    namespace = "io.github.jezdd.protecttv"
    compileSdk = 34

    defaultConfig {
        applicationId = "io.github.jezdd.protecttv"
        minSdk = 26
        targetSdk = 34
        // CI passes versionName from the release tag (v1.2.3 -> "1.2.3"); local builds use the default.
        // versionCode is derived from it (1.2.3 -> 10203) so local test builds and releases agree.
        val appVersion = (project.findProperty("versionName") as String?) ?: "1.3.3"
        val (major, minor, patch) = (appVersion.split('.').mapNotNull { it.toIntOrNull() } + listOf(0, 0, 0))
        versionName = appVersion
        versionCode = major * 10_000 + minor * 100 + patch
    }

    signingConfigs {
        if (releaseStoreFile != null) {
            create("release") {
                storeFile = rootProject.file(releaseStoreFile)
                storePassword = signingValue("storePassword", "PROTECTTV_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "PROTECTTV_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "PROTECTTV_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            if (releaseStoreFile != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = false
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

    testOptions {
        // Unit tests run on the PC, where Android's own classes are only stubs.
        unitTests.isReturnDefaultValues = true
    }

    buildFeatures {
        compose = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.compose.ui:ui:1.7.2")
    implementation("androidx.compose.foundation:foundation:1.7.2")
    implementation("androidx.compose.animation:animation:1.7.2")
    implementation("androidx.compose.material3:material3:1.3.0")

    val media3Version = "1.4.1"
    implementation("androidx.media3:media3-exoplayer:$media3Version")
    // media3-exoplayer-rtsp is bundled as source (app/src/main/java/androidx/media3/exoplayer/rtsp)
    // with a fix for Opus audio from UniFi Protect. Keep media3Version in step with that copy (1.4.1).
    implementation("androidx.media3:media3-ui:$media3Version")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Annotations used by the bundled Media3 RTSP sources (compile-time only).
    compileOnly("org.checkerframework:checker-qual:3.42.0")
    compileOnly("com.google.errorprone:error_prone_annotations:2.26.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303") // the real org.json; Android's is only a stub on the PC
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
}
