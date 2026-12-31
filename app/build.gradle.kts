import java.util.Properties
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

// Release signing: CI passes the key through AETHER_* env vars; locally it comes
// from key.properties. Both stay out of Git (mirrors Nearvolt signing setup).
val keyProperties = Properties().apply {
    rootProject.file("key.properties").takeIf { it.exists() }?.inputStream()?.use(::load)
}
fun signingValue(property: String, variable: String): String? =
    System.getenv(variable)?.takeIf { it.isNotBlank() } ?: keyProperties.getProperty(property)

val releaseKeystore = signingValue("storeFile", "AETHER_KEYSTORE")

// Same numbering as release.yml (patch = commit count, code = 100 + count), so an APK built
// here is never mistaken for a newer release and never blocks one as a "downgrade".
val commitCount = providers.exec {
    commandLine("git", "rev-list", "--count", "HEAD")
    isIgnoreExitValue = true
}.standardOutput.asText.map { it.trim().toIntOrNull() ?: 0 }.orElse(0).get()
val versionBase = providers.gradleProperty("AETHER_VERSION_BASE").orElse("0.1").get()
val versionPatch = providers.gradleProperty("AETHER_VERSION_PATCH").orElse(commitCount.toString()).get()
val appVersionName = providers.gradleProperty("AETHER_VERSION_NAME")
    .orElse("$versionBase.$versionPatch")
    .get()
val appVersionCode = providers.gradleProperty("AETHER_VERSION_CODE")
    .map { it.toInt() }
    .orElse(100 + commitCount)
    .get()

android {
    namespace = "app.aetherfiles"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "app.aetherfiles"
        minSdk = 26
        targetSdk = 37
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // Same ABIs the Nearby engine is built for (core/nearby). Other libraries also ship x86 and
        // more; without this filter the APK installs where libaether_nearby.so is missing and
        // Nearby crashes on first use.
        ndk {
            abiFilters += providers.gradleProperty("aether.abis").orElse("arm64-v8a,armeabi-v7a,x86_64").get()
                .split(',').map(String::trim).filter(String::isNotEmpty)
        }
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = rootProject.file(releaseKeystore)
                storePassword = signingValue("storePassword", "AETHER_KEYSTORE_PASSWORD")
                keyAlias = signingValue("keyAlias", "AETHER_KEY_ALIAS")
                keyPassword = signingValue("keyPassword", "AETHER_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
            // Without the release key, local release builds use the debug key.
            signingConfig = signingConfigs.findByName("release") ?: signingConfigs.getByName("debug")
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }

    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkDependencies = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_21)
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:designsystem"))
    implementation(project(":core:database"))
    implementation(project(":core:storage"))
    implementation(project(":core:operations"))
    implementation(project(":core:indexing"))
    implementation(project(":core:archive"))
    implementation(project(":core:pdf"))
    implementation(project(":core:nearby"))
    implementation(project(":feature:home"))
    implementation(project(":feature:storage"))
    implementation(project(":feature:viewer"))
    implementation(project(":feature:browser"))
    implementation(project(":feature:transfers"))
    implementation(project(":feature:search"))
    implementation(project(":feature:settings"))
    implementation(project(":feature:applock"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.hilt.navigation.compose)
    implementation(libs.androidx.compose.material3.window.size)
    implementation(libs.androidx.compose.material3.adaptive.navigation.suite)
    implementation(libs.androidx.window)
    implementation(libs.google.material)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
