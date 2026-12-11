plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "whisp.bench.camera"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }
    defaultConfig {
        applicationId = "whisp.bench.camera"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "1"
    }
    buildTypes {
        // Measured as shipped: not debuggable, debug key so it installs without a release keystore.
        release {
            signingConfig = signingConfigs.getByName("debug")
            isProfileable = true
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.video)
    implementation("androidx.camera:camera-view:${libs.versions.camera.get()}")
    implementation(libs.androidx.activity.compose)
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:${libs.versions.lifecycle.get()}")
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.mlkit.barcode)
    implementation(libs.zxing.core)
}
