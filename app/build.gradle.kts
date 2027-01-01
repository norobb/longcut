import java.security.MessageDigest
import java.util.Properties

plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
    alias(libs.plugins.serialization)
}

// Der Schlüssel liegt außerhalb des Repos. Ohne ihn entsteht ein unsigniertes Release.
val signing = File(System.getProperty("user.home"), ".config/longcut/signing.properties").takeIf { it.isFile }
    ?.let { f -> Properties().apply { f.inputStream().use(::load) } }

// `-Pplay`: the build for Google Play, which only there shows up in real cars and may not update itself.
val play = providers.gradleProperty("play").isPresent
// `-PciRun=<number>`: a build of main from CI, which the updater tells apart from a release.
val ciRun = providers.gradleProperty("ciRun").orNull?.toInt() ?: 0

android {
    namespace = "io.github.norobb.longcut"
    compileSdk { version = release(37) { minorApiLevel = 2 } }

    defaultConfig {
        applicationId = "io.github.norobb.longcut"
        minSdk = 29
        targetSdk = 37
        versionCode = 11
        versionName = "1.5.3" + if (ciRun > 0) "-ci.$ciRun" else ""
        ndk { abiFilters += "arm64-v8a" }
        buildConfigField("boolean", "PLAY", "$play")
        buildConfigField("int", "CI_RUN", "$ciRun")
    }
    signing?.let { s ->
        signingConfigs.create("release") {
            storeFile = File(s.getProperty("storeFile"))
            storePassword = s.getProperty("password")
            keyAlias = s.getProperty("alias")
            keyPassword = s.getProperty("password")
        }
    }
    buildTypes {
        debug { ndk { abiFilters += "x86_64" } }
        release {
            signingConfig = signingConfigs.findByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { generateLocaleConfig = true }
    // Keep every language in a bundle: the per-app language setting must work for Play installs.
    bundle { language { enableSplit = false } }
    // Die Auto-Tests laufen unter Robolectric und brauchen Texte und Manifest.
    testOptions { unitTests { isIncludeAndroidResources = true } }
    // Ohne Kompression, damit MapLibre die Schriften direkt lesen kann.
    androidResources { noCompress += "pbf" }
}

if (play) androidComponents.onVariants { it.sources.manifests.addStaticManifestFile("src/play/AndroidManifest.xml") }

kotlin {
    compilerOptions {
        optIn.addAll(
            "androidx.compose.material3.ExperimentalMaterial3Api",
            "androidx.compose.material3.ExperimentalMaterial3ExpressiveApi",
        )
    }
}

// sherpa-onnx liegt in keinem Maven-Repository: einmal vom Release holen und prüfen.
val sherpa = File(gradle.gradleUserHomeDir, "longcut/sherpa-onnx-static-link-onnxruntime-2.0.4.aar").also { aar ->
    if (aar.exists()) return@also
    aar.parentFile.mkdirs()
    val part = File(aar.path + ".part")
    uri("https://github.com/k2-fsa/sherpa-onnx/releases/download/v2.0.4/${aar.name}").toURL().openStream()
        .use { from -> part.outputStream().use { from.copyTo(it) } }
    val sha = MessageDigest.getInstance("SHA-256").digest(part.readBytes()).joinToString("") { "%02x".format(it) }
    check(sha == "0a8a733aeec4da28f0a22375606ee1c7d8b9c7125babd707a9a0d4e3a3975087") { "Prüfsumme von ${aar.name} stimmt nicht" }
    check(part.renameTo(aar))
}

dependencies {
    implementation(files(sherpa))
    // Android bringt kein bzip2 mit, das Sprachmodell kommt als tar.bz2.
    implementation("org.apache.commons:commons-compress:1.28.0")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.preview)
    implementation(libs.activity)
    implementation(libs.core)
    implementation(libs.lifecycle)
    implementation(libs.nav3)
    implementation(libs.serialization)
    implementation(libs.coroutines)
    implementation(libs.graphics.shapes)
    implementation(libs.maplibre)
    implementation(libs.car)
    // Google sign-in: only the authorization client, matched by package name and signing key.
    implementation(libs.play.auth)
    // Installs through the system installer as the shell user, which is what Android Auto asks of us (CarInstall).
    implementation(libs.shizuku.api)
    implementation(libs.shizuku.provider)
    testImplementation(libs.car.testing)
    testImplementation(libs.robolectric)
    debugImplementation(libs.compose.tooling)
    testImplementation(libs.junit)
}
