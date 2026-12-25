import java.net.URI
import java.util.Properties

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
// Without either, debug builds run with push turned off; release builds fail
// (see preReleaseBuild) unless -Pwhisp.release.allowNoPush=true says that is intended.
val firebaseConfigured = file("google-services.json").exists()
if (firebaseConfigured) apply(plugin = "com.google.gms.google-services")
// A config without a client for the dev package (whisp.chat.dev, see
// applicationIdSuffix) leaves debug and perf builds without push instead of failing them.
val firebasePackages: List<String> =
    if (!firebaseConfigured) emptyList()
    else Regex("\"package_name\"\\s*:\\s*\"([^\"]+)\"").findAll(file("google-services.json").readText())
        .map { it.groupValues[1] }.toList()
if (firebaseConfigured && "whisp.chat.dev" !in firebasePackages) {
    tasks.matching { it.name == "processDebugGoogleServices" || it.name == "processPerfGoogleServices" }
        .configureEach { enabled = false }
}
val easProjectId = providers.gradleProperty("whisp.easProjectId").orNull?.trim().orEmpty()
val allowReleaseWithoutPush = providers.gradleProperty("whisp.release.allowNoPush").orNull?.trim() == "true"

// Crash reporting (Sentry) and analytics (PostHog). No defaults: pass them as
// Gradle properties (e.g. in ~/.gradle/gradle.properties). Unset leaves the SDK off.
fun buildConfigString(property: String): String {
    val value = providers.gradleProperty(property).orNull?.trim().orEmpty()
    require(value.none { it == '"' || it == '\\' || it.isISOControl() }) {
        "$property must not contain quotes, backslashes or control characters."
    }
    return "\"$value\""
}
val sentryDsn = buildConfigString("whisp.sentryDsn")
val posthogApiKey = buildConfigString("whisp.posthogApiKey")
val posthogHost = buildConfigString("whisp.posthogHost")
val posthogSessionReplay = providers.gradleProperty("whisp.posthogSessionReplay").orNull?.trim() == "true"

val debugApiBaseUrl = apiOrigin("whisp.debug.apiBaseUrl", allowCleartext = true)
    ?: "http://10.0.2.2:3000"
val releaseApiBaseUrl = apiOrigin("whisp.release.apiBaseUrl", allowCleartext = false)

// Both apps use the release series base locally. CI overrides it for each run.
val appVersionName = providers.gradleProperty("whisp.versionName").orNull ?: run {
    val versions = Properties()
    rootProject.file("../Version.xcconfig").inputStream().use { versions.load(it) }
    requireNotNull(versions.getProperty("MARKETING_VERSION")) { "Missing MARKETING_VERSION in apps/Version.xcconfig" }
}

// Play requires a strictly increasing versionCode per upload; CI passes
// -Pwhisp.versionCode=<n>. Local builds default to 1.
val appVersionCode = providers.gradleProperty("whisp.versionCode").orNull?.trim().let { raw ->
    if (raw.isNullOrEmpty()) return@let 1
    val parsed = raw.toIntOrNull()
    require(parsed != null && parsed in 1..2_100_000_000) {
        "whisp.versionCode must be an integer from 1 to 2100000000, but was '$raw'."
    }
    parsed
}

/**
 * Upload-key signing for release builds, read from Gradle properties (for example
 * ~/.gradle/gradle.properties or -P flags), never from the repo. With none set,
 * release outputs are unsigned; a partial set fails the build. See docs/native/release.md.
 */
data class ReleaseSigning(val storeFile: File, val storePassword: String, val keyAlias: String, val keyPassword: String)

val releaseSigning: ReleaseSigning? = run {
    val names = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
    val values = names.associateWith { name ->
        providers.gradleProperty("whisp.release.$name").orNull?.trim()?.takeIf { it.isNotEmpty() }
    }
    val missing = values.filterValues { it == null }.keys
    if (missing.size == names.size) return@run null
    require(missing.isEmpty()) {
        "Release signing is partly configured: set " +
            missing.joinToString { "whisp.release.$it" } +
            " as well, or remove every whisp.release.* signing property to build unsigned."
    }
    val storeFile = file(values.getValue("storeFile").orEmpty())
    require(storeFile.isFile) {
        "whisp.release.storeFile points to '${storeFile.path}', which is not a file. " +
            "Use an absolute path to the upload keystore."
    }
    ReleaseSigning(
        storeFile = storeFile,
        storePassword = values.getValue("storePassword").orEmpty(),
        keyAlias = values.getValue("keyAlias").orEmpty(),
        keyPassword = values.getValue("keyPassword").orEmpty(),
    )
}

android {
    namespace = "whisp.chat"
    // Android 17 (API 37.2): Compose UI 1.13 requires compileSdk 37.1 or later.
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // Gradle strips native libraries only when it finds this exact NDK; without it
    // libwhisp_core.so ships its symbol table. The same version builds the core.
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "whisp.chat"
        minSdk = 29
        targetSdk = 37
        versionCode = appVersionCode
        // Only the ABIs libwhisp_core.so is built for. JNA also bundles
        // libjnidispatch for x86, armeabi and mips; a device picking one of those
        // would install without the core and crash at launch.
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64") }
        versionName = appVersionName

        // Must be a scheme the server trusts (packages/auth trustedOrigins).
        val authScheme = "whisp"
        buildConfigField("String", "AUTH_CALLBACK_SCHEME", "\"$authScheme\"")
        buildConfigField("String", "EAS_PROJECT_ID", "\"$easProjectId\"")
        buildConfigField("String", "SENTRY_DSN", sentryDsn)
        buildConfigField("String", "POSTHOG_API_KEY", posthogApiKey)
        buildConfigField("String", "POSTHOG_HOST", posthogHost)
        buildConfigField("boolean", "POSTHOG_SESSION_REPLAY", posthogSessionReplay.toString())
        manifestPlaceholders["authCallbackScheme"] = authScheme
    }

    signingConfigs {
        releaseSigning?.let { signing ->
            create("release") {
                storeFile = signing.storeFile
                storePassword = signing.storePassword
                keyAlias = signing.keyAlias
                keyPassword = signing.keyPassword
            }
        }
    }

    val previewReceipts = providers.gradleProperty("whisp.debug.receipts").orNull == "true"
    if (previewReceipts) {
        sourceSets.getByName("debug").assets.srcDirs("src/test/resources/avatars", "src/test/resources/receiptMedia")
    }

    buildTypes {
        debug {
            buildConfigField("boolean", "PREVIEW_RECEIPTS", previewReceipts.toString())
            applicationIdSuffix = ".dev"
            // Discord must return to whisp dev even when the store app owns whisp://.
            val authScheme = "whisp-preview"
            buildConfigField("String", "AUTH_CALLBACK_SCHEME", "\"$authScheme\"")
            manifestPlaceholders["authCallbackScheme"] = authScheme
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_API", "true")
            resValue("string", "app_name", "whisp dev")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
            // Play keeps the symbols from the bundle for crash reports; phones never download them.
            ndk { debugSymbolLevel = "SYMBOL_TABLE" }
            buildConfigField("String", "API_BASE_URL", "\"${releaseApiBaseUrl.orEmpty()}\"")
            buildConfigField("boolean", "ALLOW_CLEARTEXT_API", "false")
            resValue("string", "app_name", "whisp")
        }
        // The dev app as it runs for real: R8 and not debuggable (debug Compose is several
        // times slower, so it is the build to judge smoothness on), but profileable,
        // signed with the debug key and against the debug backend. It installs as "whisp
        // dev" over a debug build (same package and key), keeping its sign-in.
        create("perf") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isProfileable = true
            matchingFallbacks += "release"
            buildConfigField("String", "API_BASE_URL", "\"$debugApiBaseUrl\"")
            resValue("string", "app_name", "whisp dev")
        }
    }

    // Perf builds take release's sources: no demo mode, no developer sign-in.
    sourceSets.getByName("perf").kotlin.srcDir("src/release/kotlin")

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
            all {
                it.systemProperty("robolectric.pixelCopyRenderMode", "hardware")
                // Test classes share no state, so spread them over the cores (CI has 4).
                it.maxParallelForks = Runtime.getRuntime().availableProcessors().coerceAtMost(4)
            }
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
            "androidx.compose.material3.adaptive.ExperimentalMaterial3AdaptiveApi",
        )
    }
}

// sentry-android initializes itself at process start from manifest metadata and
// throws when no DSN is there. Turn that off: Observability.start initializes it
// from BuildConfig, and only when a DSN is configured.
abstract class SentryManualInitManifest : DefaultTask() {
    @get:OutputFile
    abstract val manifest: RegularFileProperty

    @TaskAction
    fun write() {
        manifest.get().asFile.writeText(
            """
            <?xml version="1.0" encoding="utf-8"?>
            <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                <application>
                    <meta-data android:name="io.sentry.auto-init" android:value="false" />
                </application>
            </manifest>
            """.trimIndent() + "\n",
        )
    }
}

androidComponents {
    onVariants { variant ->
        val task = tasks.register<SentryManualInitManifest>("${variant.name}SentryManualInitManifest") {
            manifest.set(layout.buildDirectory.file("generated/sentry/${variant.name}/AndroidManifest.xml"))
        }
        variant.sources.manifests.addGeneratedManifestFile(task, SentryManualInitManifest::manifest)
    }
}

// Demo mode (src/debug/.../DemoMode.kt) swaps the camera for files. Release builds
// must not contain it: after R8, fail if any of its classes made it into the release dex.
abstract class VerifyNoDemoMode : DefaultTask() {
    @get:InputFile
    abstract val mapping: RegularFileProperty

    @TaskAction
    fun verify() {
        val forbidden = listOf(
            "whisp.chat.dev.FolderDemoCamera",
            "whisp.chat.dev.DemoMedia",
            "whisp.chat.dev.DemoModeKt",
            "whisp.chat.dev.ReceiptCore",
        )
        val leaked = mapping.get().asFile.readLines()
            .filter { line -> !line.startsWith(" ") && !line.startsWith("#") }
            .map { it.substringBefore(" -> ") }
            .filter { name -> forbidden.any { name == it || name.startsWith("$it$") } }
        check(leaked.isEmpty()) {
            "The release build contains debug-only demo mode classes: ${leaked.joinToString()}. " +
                "Demo mode must live in src/debug only."
        }
    }
}

androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        val verify = tasks.register<VerifyNoDemoMode>("verifyReleaseHasNoDemoMode") {
            mapping.set(variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.OBFUSCATION_MAPPING_FILE))
        }
        // Every release artifact: APKs (assemble) and the Play AAB (bundle).
        tasks.matching { it.name == "assembleRelease" || it.name == "bundleRelease" }.configureEach { dependsOn(verify) }
    }
}

// A release build without an explicit backend would ship an app that cannot start,
// and one without push would silently drop notifications for every upgraded user.
tasks.matching { it.name == "preReleaseBuild" }.configureEach {
    val missing = releaseApiBaseUrl == null
    val missingPush = buildList {
        if (!firebaseConfigured) add("app/google-services.json (the Firebase config for whisp.chat)")
        if (easProjectId.isEmpty()) add("-Pwhisp.easProjectId=<EAS project uuid>")
    }.takeUnless { allowReleaseWithoutPush }.orEmpty()
    doFirst {
        check(!missing) {
            "Release builds need -Pwhisp.release.apiBaseUrl=https://<backend origin>. " +
                "Nothing was built; pass the origin of the backend this build should talk to."
        }
        check(missingPush.isEmpty()) {
            "Release builds need push configured, but ${missingPush.joinToString(" and ")} " +
                "${if (missingPush.size == 1) "is" else "are"} missing. Nothing was built; add " +
                "${if (missingPush.size == 1) "it" else "them"} (see docs/native/release.md), or pass " +
                "-Pwhisp.release.allowNoPush=true for an internal build that ships without notifications."
        }
    }
}

dependencies {
    implementation(project(":whisp-core"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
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
    implementation(libs.compose.material3.adaptive.navigation3)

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
    implementation(libs.camera.view)
    implementation(libs.camera.video)

    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui.compose)

    implementation(libs.firebase.messaging)
    implementation(libs.play.app.update.ktx)
    implementation(libs.code.scanner)
    implementation(libs.zxing.core)
    implementation(libs.mlkit.barcode)

    implementation(libs.work.runtime)
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.gif)
    implementation(libs.gifdecoder)
    implementation(libs.backdrop)
    implementation(libs.kyant.shapes)
    implementation(libs.material.color.utilities)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.core)

    implementation(libs.sentry.android)
    implementation(libs.posthog.android)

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
    testImplementation(libs.material.components)
    testImplementation(libs.coil.test)
}
