import java.net.URI

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.roborazzi)
}

/** Validates a backend origin at configuration time so a bad value never ships. */
fun apiOrigin(property: String, allowCleartext: Boolean): String? {
    val value = providers.gradleProperty(property).orNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val uri = URI(value)
    val schemeOk = uri.scheme == "https" || (allowCleartext && uri.scheme == "http")
    require(schemeOk && uri.host != null && (uri.path.isNullOrEmpty())) {
        "$property must be a bare ${if (allowCleartext) "http(s)" else "https"} origin such as " +
            "https://preview.example, but was '$value'."
    }
    return value
}

// Push needs Firebase (google-services.json, from the Firebase console for this
// package) and the EAS project the server's Expo push credentials belong to.
// Without either, the app builds and runs with push turned off.
val firebaseConfigured = file("google-services.json").exists()
if (firebaseConfigured) apply(plugin = "com.google.gms.google-services")
val easProjectId = providers.gradleProperty("whisp.easProjectId").orNull?.trim().orEmpty()

val debugApiBaseUrl = apiOrigin("whisp.debug.apiBaseUrl", allowCleartext = true)
    ?: "http://10.0.2.2:3000"
val releaseApiBaseUrl = apiOrigin("whisp.release.apiBaseUrl", allowCleartext = false)

android {
    namespace = "whisp.chat"
    // Android 17 (API 37.2): Compose UI 1.13 requires compileSdk 37.1 or later.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "whisp.chat"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.3.0"

        // Must be a scheme the server trusts (packages/auth trustedOrigins).
        val authScheme = "whisp"
        buildConfigField("String", "AUTH_CALLBACK_SCHEME", "\"$authScheme\"")
        buildConfigField("String", "EAS_PROJECT_ID", "\"$easProjectId\"")
        manifestPlaceholders["authCallbackScheme"] = authScheme
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".dev"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_API", "true")
            resValue("string", "app_name", "whisp dev")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            buildConfigField("String", "API_BASE_URL", "\"${releaseApiBaseUrl.orEmpty()}\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_API", "false")
            resValue("string", "app_name", "whisp")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
        resValues = true
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
            all { it.systemProperty("robolectric.pixelCopyRenderMode", "hardware") }
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

// A release build without an explicit backend would ship an app that cannot start.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val missing = releaseApiBaseUrl == null
    doFirst {
        check(!missing) {
            "Release builds need -Pwhisp.release.apiBaseUrl=https://<backend origin>. " +
                "Nothing was built; pass the origin of the backend this build should talk to."
        }
    }
}

dependencies {
    implementation(project(":whisp-core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.browser)
    implementation(libs.androidx.exifinterface)
    implementation(libs.androidx.graphics.shapes)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons.extended)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    implementation(libs.camera.core)
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)
    implementation(libs.camera.compose)
    implementation(libs.camera.video)

    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)

    implementation(libs.firebase.messaging)

    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.test.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.work.testing)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.roborazzi.junit.rule)
}
