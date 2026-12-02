import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/** Secrets come from local.properties, environment (CI) or the git-ignored curse_api.txt. Never commit them. */
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun secret(prop: String, env: String): String =
    localProps.getProperty(prop) ?: System.getenv(env) ?: ""

val curseForgeKey: String = secret("curseforge.apiKey", "CURSEFORGE_API_KEY").ifBlank {
    rootProject.file("curse_api.txt").takeIf { it.exists() }?.readText()?.trim() ?: ""
}
val githubRepo: String = secret("atrixx.githubRepo", "ATRIXX_GITHUB_REPO").ifBlank { "LukasJef/AtrixxNode" }

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "org.atrixx.node"
    compileSdk = 37

    defaultConfig {
        applicationId = "org.atrixx.node"
        minSdk = 26
        // Deliberately 28: lets us exec downloaded binaries (JRE, playit, frp) from app storage.
        // AtrixxNode is distributed via GitHub, not Google Play, so the Play target-SDK rule does not apply.
        //noinspection ExpiredTargetSdkVersion
        targetSdk = 28
        versionCode = 4
        versionName = "0.2.1"

        buildConfigField("String", "CURSEFORGE_API_KEY", "\"$curseForgeKey\"")
        buildConfigField("String", "GITHUB_REPO", "\"$githubRepo\"")
    }

    signingConfigs {
        create("release") {
            val storeFilePath = keystoreProps.getProperty("storeFile") ?: System.getenv("ATRIXX_KEYSTORE")
            val ks = storeFilePath?.let { file(it) }
            // Only sign with the release key when it is really there; otherwise fall back to the debug key.
            if (ks != null && ks.isFile && ks.length() > 0) {
                storeFile = file(storeFilePath)
                storePassword = keystoreProps.getProperty("storePassword") ?: System.getenv("ATRIXX_KEYSTORE_PASSWORD")
                keyAlias = keystoreProps.getProperty("keyAlias") ?: System.getenv("ATRIXX_KEY_ALIAS")
                // Our keystore uses the same password for store and key, so an empty key password falls back to it.
                keyPassword = (keystoreProps.getProperty("keyPassword") ?: System.getenv("ATRIXX_KEY_PASSWORD"))
                    ?.ifBlank { null } ?: storePassword
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            val rel = signingConfigs.getByName("release")
            signingConfig = if (rel.storeFile != null) rel else signingConfigs.getByName("debug")
        }
        debug {
            applicationIdSuffix = ".debug"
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

    lint {
        disable += setOf("ExpiredTargetSdkVersion", "OldTargetApi")
        abortOnError = false
    }

    packaging {
        resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}", "META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    implementation(libs.compose.material.icons)
    debugImplementation(libs.compose.ui.tooling)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.commons.compress)
    implementation(libs.xz)
    implementation(libs.nanohttpd)

    testImplementation(libs.junit)
}

tasks.withType<Test>().configureEach {
    systemProperty("liveapi", if (project.hasProperty("liveapi")) "true" else "false")
    testLogging { showStandardStreams = true; events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
