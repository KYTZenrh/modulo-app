import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    // Kotlin is built into AGP 9 for Android modules; no separate kotlin-android plugin.
}

// The release key lives outside the project: Modulo-signing in the user's home folder. Without it a release build is unsigned.
val signingDir = File(System.getProperty("user.home"), "Modulo-signing")
val signingFile = File(signingDir, "signing.properties")

android {
    namespace = "dev.modulo.app"
    // InnerTubeX 0.11.6, QuackJS and OkHttp 5.5 require compileSdk >= 37. targetSdk stays 35.
    compileSdk { version = release(37) }

    defaultConfig {
        applicationId = "dev.modulo.app"
        minSdk = 26
        targetSdk = 35
        versionCode = (findProperty("testVersionCode") as String?)?.toInt() ?: 5
        versionName = (findProperty("testVersionName") as String?) ?: "0.9.1"
        buildConfigField("String", "UPDATE_URL", "\"https://api.github.com/repos/KYTZenrh/modulo-app/releases/latest\"")
    }

    buildFeatures { buildConfig = true }

    signingConfigs {
        if (signingFile.exists()) create("release") {
            val p = Properties().apply { signingFile.inputStream().use { load(it) } }
            storeFile = File(signingDir, p.getProperty("storeFile"))
            storePassword = p.getProperty("password"); keyPassword = p.getProperty("password")
            keyAlias = p.getProperty("keyAlias")
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
            (findProperty("testUpdateUrl") as String?)?.let { buildConfigField("String", "UPDATE_URL", "\"$it\"") }
        }
        release {
            isMinifyEnabled = false   // Rhino, QuackJS and NewPipe rely on reflection/JNI; the APK is small enough without shrinking
            signingConfig = signingConfigs.findByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true // NewPipeExtractor uses java.time etc.
    }

    packaging {
        resources {
            excludes += setOf(
                "META-INF/{AL2.0,LGPL2.1}",
                "META-INF/INDEX.LIST",
                "META-INF/DEPENDENCIES",
                "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
                "META-INF/*.kotlin_module",
            )
        }
    }
}

dependencies {
    implementation(project(":source-youtube"))
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.media3.okhttp)
    implementation(libs.okhttp)
    implementation(libs.coroutines.android)
    implementation(libs.serialization.json)
    implementation(libs.webkit)
    implementation(libs.core.ktx)
    implementation(libs.palette)
    testImplementation(libs.junit)
    testImplementation(libs.mockwebserver)
    testImplementation(libs.coroutines.test)
    coreLibraryDesugaring(libs.desugar)
}
