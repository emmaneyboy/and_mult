plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

val nativeOutput = layout.buildDirectory.dir("generated/native")

android {
    namespace = "org.example.dnstt"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "org.example.dnstt"
        minSdk = 26
        targetSdk = 35
        versionCode = 3
        versionName = "0.3.0"
        ndk { abiFilters += "arm64-v8a" }
    }

    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    sourceSets["main"].jniLibs.srcDir(nativeOutput.map { it.dir("jniLibs") })
    sourceSets["main"].assets.srcDir(nativeOutput.map { it.dir("assets") })
    packaging { jniLibs { useLegacyPackaging = false } }
}

tasks.named("preBuild").configure {
    doFirst {
        val libraries = nativeOutput.get().dir("jniLibs/arm64-v8a")
        for (name in listOf("libdnstt_core.so", "libhev-socks5-tunnel.so")) {
            check(libraries.file(name).asFile.isFile) {
                "Missing $name. The Android CI workflow builds the required native libraries before Gradle."
            }
        }
    }
}

dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.activity:activity-compose:1.10.0")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
