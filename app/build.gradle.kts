import java.util.Properties
import java.net.URI

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}
val localProperties = providers.fileContents(rootProject.layout.projectDirectory.file("local.properties"))
    .asText.map { contents -> Properties().apply { load(contents.reader()) } }
    .orElse(Properties())

fun buildSetting(name: String) = providers.gradleProperty(name)
    .orElse(providers.environmentVariable(name))
    .orElse(localProperties.map { it.getProperty(name, "") })

val tmdbFallbackUrl = buildSetting("TMDB_FALLBACK_URL").map { value ->
    val address = value.trim().trimEnd('/')
    val uri = runCatching { URI(address) }.getOrNull()
    address.takeIf {
        uri != null && uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.query == null &&
            uri.fragment == null && address.none { char -> char == '\\' || char == '"' }
    }.orEmpty()
}

fun diagnosticFlag(name: String) = providers.gradleProperty(name)
    .map { it.trim().lowercase() in setOf("1", "true", "yes", "on") }
    .orElse(false)

val catalogPreview = providers.gradleProperty("NUVORA_CATALOG_PREVIEW").orElse("")
    .get().also { require(it in setOf("", "picker", "header", "shelf", "tabs", "search")) }
val debugColors = diagnosticFlag("NUVORA_PLAYER_DEBUG_COLORS")
val debugUpdateVersion = providers.gradleProperty("NUVORA_DEBUG_UPDATE_VERSION")
    .map { value -> value.trim().also { require(it.matches(Regex("[0-9]+\\.[0-9]+\\.[0-9]+"))) } }
val signedUpdateTest = diagnosticFlag("NUVORA_SIGNED_UPDATE_TEST").get()
if (signedUpdateTest) {
    require(debugUpdateVersion.orNull == "1.0.0") { "Set NUVORA_DEBUG_UPDATE_VERSION=1.0.0 for a signed update test." }
}
val vlcVerbose = diagnosticFlag("NUVORA_VLC_VERBOSE")
val liveDelay = providers.gradleProperty("NUVORA_LIVE_DELAY_MS")
    .map { it.toLongOrNull()?.takeIf { delay -> delay in 1L..120_000L } ?: 0L }
    .orElse(0L)

val releaseRepository = providers.gradleProperty("NUVORA_RELEASE_REPOSITORY")
    .map { value -> value.trim().takeIf { it.matches(Regex("[A-Za-z0-9][A-Za-z0-9-]{0,38}/[A-Za-z0-9_.-]{1,100}")) }.orEmpty() }
    .orElse("chitnadu-web/Vinodham")

val publicFields = listOf("TRAKT_CLIENT_ID", "SIMKL_CLIENT_ID", "ANIMESKIP_CLIENT_ID",
    "ANILIST_CLIENT_ID", "MAL_CLIENT_ID", "OPENSUBTITLES_API_KEY")
val publicDefaults = publicFields.associateWith { field ->
    buildSetting(field)
        .map { value -> value.trim().takeIf { it.matches(Regex("[A-Za-z0-9._~-]{1,256}")) }.orEmpty() }
        .orElse("")
}

android {
    namespace = "com.devxrohan.nuvora"
    compileSdk = 37
    sourceSets["main"].kotlin.directories.add(rootProject.file("shared/catalog").absolutePath)
    sourceSets["main"].kotlin.directories.add(rootProject.file("shared/integrations").absolutePath)
    defaultConfig {
        applicationId = "com.vinodham.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 100 + (System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0)
        versionName = "1.0.3"
        buildConfigField("boolean", "PLAYER_DEBUG_COLORS", debugColors.get().toString())
        buildConfigField("boolean", "UPDATE_PREVIEW", "false")
        buildConfigField("boolean", "UPDATE_INSTALL_ENABLED", "true")
        buildConfigField("boolean", "VLC_VERBOSE", vlcVerbose.get().toString())
        buildConfigField("long", "PLAYER_LIVE_DELAY_MS", "${liveDelay.get()}L")
        buildConfigField("String", "RELEASE_REPOSITORY", "\"${releaseRepository.get()}\"")
        publicDefaults.forEach { (name, value) ->
            buildConfigField("String", name, "\"" + value.get() + "\"")
        }
        buildConfigField("String", "TMDB_FALLBACK_URL", "\"${tmdbFallbackUrl.get()}\"")
        buildConfigField("String", "SUPABASE_URL", "\"https://nwktssfkyqtxgqmthpwe.supabase.co\"")
        buildConfigField("String", "SUPABASE_PUBLISHABLE_KEY", "\"sb_publishable_5N8VegFrTnU5_BHBWXt7bQ_9EhIWvd9\"")
    }
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }
    packaging {
        jniLibs.useLegacyPackaging = true
    }
    signingConfigs {
        val keystorePath = System.getenv("VINODHAM_KEYSTORE_PATH")
        if (!keystorePath.isNullOrBlank() && file(keystorePath).isFile) {
            create("release") {
                storeFile = file(keystorePath)
                storePassword = System.getenv("VINODHAM_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("VINODHAM_KEY_ALIAS")
                keyPassword = System.getenv("VINODHAM_KEY_PASSWORD")
            }
        }
    }
    buildTypes {
        debug {
            buildConfigField("String", "CATALOG_PREVIEW", "\"$catalogPreview\"")
            if (catalogPreview.isNotEmpty()) versionNameSuffix = "-$catalogPreview"
            if (!signedUpdateTest) applicationIdSuffix = ".kotlin"
            buildConfigField("boolean", "UPDATE_PREVIEW", debugUpdateVersion.isPresent.toString())
            buildConfigField("boolean", "UPDATE_INSTALL_ENABLED", signedUpdateTest.toString())
            isMinifyEnabled = diagnosticFlag("NUVORA_MINIFIED_DEBUG").get()
            isShrinkResources = isMinifyEnabled
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (!diagnosticFlag("NUVORA_OPTIMIZED_DEBUG").get()) proguardFiles("proguard-debug.pro")
        }
        release {
            signingConfig = signingConfigs.findByName("release")
            buildConfigField("String", "CATALOG_PREVIEW", "\"picker\"")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
androidComponents {
    onVariants(selector().withBuildType("debug")) { variant ->
        if (debugUpdateVersion.isPresent) {
            variant.outputs.forEach { it.versionName.set(debugUpdateVersion) }
        }
        if (signedUpdateTest) variant.outputs.forEach { it.versionCode.set(1) }
    }
}
dependencies {
    implementation("io.noties.markwon:core:4.6.2")
    implementation("io.noties.markwon:ext-strikethrough:4.6.2")
    implementation("io.noties.markwon:ext-tables:4.6.2")
    implementation("io.noties.markwon:ext-tasklist:4.6.2")
    implementation(project(":provider-engine"))
    implementation(project(":native-player"))
    implementation(files("libs/nuvora-torrent.aar"))
    implementation(project(":javascript-runtime"))
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.1")
    implementation("androidx.compose.foundation:foundation:1.12.0")
    implementation("androidx.compose.animation:animation:1.12.0")
    implementation("androidx.compose.material3:material3:1.5.0")
    implementation("com.squareup.okhttp3:okhttp:5.3.2")
    implementation("com.squareup.okhttp3:okhttp-dnsoverhttps:5.3.2")
    implementation("org.jsoup:jsoup:1.22.2")
    implementation("com.caverock:androidsvg-aar:1.4")
    implementation("androidx.media3:media3-exoplayer:1.9.3")
    implementation("androidx.media3:media3-datasource-okhttp:1.9.3")
    implementation("androidx.media3:media3-exoplayer-hls:1.9.3")
    implementation("androidx.media3:media3-exoplayer-dash:1.9.3")
    implementation("androidx.media3:media3-ui:1.9.3")
    testImplementation("junit:junit:4.13.2")
}
