import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

val keystoreProps = Properties().apply {
    val kp = rootProject.file("keystore.properties")
    if (kp.isFile) kp.inputStream().use { load(it) }
}
val localProps = Properties().apply {
    val lp = rootProject.file("local.properties")
    if (lp.isFile) lp.inputStream().use { load(it) }
}
fun signingProp(envKey: String, propKey: String, localKey: String = "signing.$propKey"): String? =
    System.getenv(envKey)?.takeIf { it.isNotBlank() }
        ?: keystoreProps.getProperty(propKey)?.takeIf { it.isNotBlank() }
        ?: localProps.getProperty(localKey)?.takeIf { it.isNotBlank() }

android {
    namespace = "com.raceanime.dayplay"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "com.raceanime.dayplay"
        minSdk = 26
        targetSdk = 36
        versionCode = (System.getenv("VERSION_CODE")?.toIntOrNull()) ?: 110
        versionName = (System.getenv("VERSION_NAME")?.takeIf { it.isNotBlank() }) ?: "1.1.0"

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
        val storePath = signingProp("KEYSTORE_FILE", "storeFile")
        val storePwd = signingProp("KEYSTORE_PASSWORD", "storePassword")
        val alias = signingProp("KEY_ALIAS", "keyAlias")
        val keyPwd = signingProp("KEY_PASSWORD", "keyPassword")
        if (!storePath.isNullOrBlank() && file(storePath).isFile &&
            !storePwd.isNullOrBlank() && !alias.isNullOrBlank() && !keyPwd.isNullOrBlank()
        ) {
            create("release") {
                storeFile = file(storePath)
                storePassword = storePwd
                keyAlias = alias
                keyPassword = keyPwd
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        } else {
            logger.warn(
                "Day Play: No static signing keystore configured (set KEYSTORE_FILE/KEYSTORE_PASSWORD/" +
                    "KEY_ALIAS/KEY_PASSWORD env vars, keystore.properties, or local.properties). " +
                    "Falling back to debug signing — builds may NOT update in-place across machines or CI runs.",
            )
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
            signingConfigs.findByName("release")?.let { signingConfig = it }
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

    // NewPipeExtractor (GPL-3.0) for YouTube / YT Music signature deciphering, n-param decode & metadata
    // Exclude protobuf-javalite and unify on protobuf-java 4.37.1 (includes GeneratedMessageLite) to coexist cleanly with echo-common.
    implementation(libs.newpipe.extractor) {
        exclude(group = "com.google.protobuf", module = "protobuf-javalite")
    }
    implementation(libs.protobuf.java)

    testImplementation(libs.junit)
}
