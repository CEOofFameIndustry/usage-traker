import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

// Build-time secrets that must not live in git: secrets.properties (or environment variables).
val secrets = Properties().apply {
    rootProject.file("secrets.properties").takeIf { it.exists() }?.inputStream()?.use { load(it) }
}
fun secret(key: String, env: String) = (secrets.getProperty(key) ?: System.getenv(env) ?: "").trim()

android {
    namespace = "com.fameindustry.usagetracker"
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.fameindustry.usagetracker"
        minSdk = 26
        targetSdk = 37
        versionCode = 4
        versionName = "1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        buildConfigField("String", "GEMINI_OAUTH_CLIENT_ID", "\"${secret("geminiOAuthClientId", "GEMINI_OAUTH_CLIENT_ID")}\"")
        buildConfigField("String", "GEMINI_OAUTH_CLIENT_SECRET", "\"${secret("geminiOAuthClientSecret", "GEMINI_OAUTH_CLIENT_SECRET")}\"")
    }

    // Upload key for Google Play, kept out of the project tree's sources: keystore.properties next to
    // settings.gradle.kts (storeFile, storePassword, keyAlias, keyPassword). Without it, release builds
    // fall back to the debug key so they can still be sideloaded for testing.
    val keystoreProps = rootProject.file("keystore.properties").takeIf { it.exists() }
        ?.let { f -> Properties().apply { f.inputStream().use { load(it) } } }
    signingConfigs {
        if (keystoreProps != null) create("upload") {
            storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
            storePassword = keystoreProps.getProperty("storePassword")
            keyAlias = keystoreProps.getProperty("keyAlias")
            keyPassword = keystoreProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("upload") ?: signingConfigs.getByName("debug")
            // R8 on for the whole app (no packageScope: optimising only libraries broke class access).
            // Reflection-reached code (WorkManager's Room DB, Workers, serializers) is kept in
            // src/main/keepRules/rules.keep.
            optimization {
                enable = true
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        buildConfig = true
        compose = true
    }
    // Lists the app's languages for Android 13+'s per-app language setting.
    androidResources {
        generateLocaleConfig = true
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.reorderable)
    implementation(libs.play.services.code.scanner)
    implementation(libs.play.billing)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    testImplementation(libs.junit)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
    debugImplementation(libs.androidx.compose.ui.tooling)
}