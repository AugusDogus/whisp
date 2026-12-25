// Android library wrapping whisp-core. Run packages/whisp-core/scripts/build-android.sh
// first: it produces src/main/jniLibs/<abi>/libwhisp_core.so and the generated
// Kotlin API in src/main/kotlin (package whisp.chat.core).
//
// The including build supplies the plugin version: declare `com.android.library`
// (AGP 9+, which compiles Kotlin itself) with `apply false` in its root
// build.gradle.kts.
plugins {
    id("com.android.library")
}

android {
    namespace = "whisp.chat.core"
    // Android 17 (API 37.2): Compose UI 1.13 requires compileSdk 37.1 or later.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // The module holds only UniFFI's generated Kotlin. Its cleaner touches
        // java.lang.ref.Cleaner (API 33) only after Class.forName finds it at
        // runtime, and falls back to JNA's cleaner below that, which NewApi
        // cannot see.
        disable += "NewApi"
    }
}

dependencies {
    // UniFFI's generated Kotlin loads libwhisp_core.so through JNA and
    // implements `suspend` functions with kotlinx.coroutines.
    implementation("net.java.dev.jna:jna:5.17.0@aar")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
}
