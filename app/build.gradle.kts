plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.raceanime.dayplay"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.raceanime.dayplay"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("VERSION_CODE")?.toIntOrNull()) ?: 101
        versionName = (System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() }) ?: "1.0.1"

        val gitSha = System.getenv("GIT_SHA") ?: "dev"
        buildConfigField("String", "GIT_SHA", "\"$gitSha\"")
        buildConfigField("String", "ECHO_HOST_VERSION", "\"${libs.versions.echoHost.get()}\"")
        buildConfigField("String", "ECHO_COMMON_VERSION", "\"${libs.versions.echoCommon.get()}\"")
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    signingConfigs {
        val storePath = System.getenv("KEYSTORE_FILE")
        if (!storePath.isNullOrBlank() && file(storePath).isFile) {
            create("release") {
                storeFile = file(storePath)
                storePassword = System.getenv("KEYSTORE_PASSWORD")
                keyAlias = System.getenv("KEY_ALIAS")
                keyPassword = System.getenv("KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
        }
    }

    packaging {
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += setOf(
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
                "META-INF/INDEX.LIST",
                "META-INF/io.netty.versions.properties",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/*/OSGI-INF/MANIFEST.MF",
            )
        }
    }

    lint {
        disable += "InvalidPackage"
        abortOnError = false
    }
}

dependencies {
    implementation(project(":core-music"))

    // AndroidX & Lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.palette.ktx)
    implementation(libs.androidx.webkit)
    implementation(libs.androidx.documentfile)
    implementation(libs.androidx.security.crypto)

    // Compose + Material 3 Expressive
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.animation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    // Media3 (ExoPlayer, HLS/DASH, MediaSession, OkHttp DataSource)
    implementation(libs.androidx.media3.exoplayer)
    implementation(libs.androidx.media3.exoplayer.hls)
    implementation(libs.androidx.media3.exoplayer.dash)
    implementation(libs.androidx.media3.session)
    implementation(libs.androidx.media3.datasource)
    implementation(libs.androidx.media3.datasource.okhttp)
    implementation(libs.androidx.media3.common)
    implementation(libs.androidx.media3.ui)

    // Images
    implementation(libs.coil.compose)
    implementation(libs.coil.network.okhttp)

    // Networking & Parsing
    implementation(libs.okhttp)
    implementation(libs.okhttp.brotli)
    implementation(libs.jsoup)
    implementation(libs.ktor.client.core)
    implementation(libs.ktor.client.okhttp)
    implementation(libs.ktor.client.websockets)
    implementation(libs.ktor.http)

    // Coroutines & Serialization
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.coroutines.guava)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.serialization.cbor)
    implementation(libs.kotlinx.datetime)

    // QuickJS (.arch modules & generic JS music plugins)
    implementation(libs.quickjs.kt)

    // Echo 2027 (.ewasm NanoWasm host runtime — dev.brahmkshatriya.echo.{host,lib,models,manifest,protocol,sandbox}.*)
    implementation(libs.echo.host)
    implementation(libs.echo.lib)
    implementation(libs.nanowasm.lib)

    // Echo Legacy (.eapk DEX contracts — dev.brahmkshatriya.echo.common.*, zero package overlap with echo-host)
    implementation(libs.echo.common)

    testImplementation(libs.junit)
}
