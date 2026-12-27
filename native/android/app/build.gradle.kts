plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "com.alphaassets.wfa"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    defaultConfig {
        applicationId = "com.alphaassets.wfa"
        minSdk = 26
        targetSdk = 36
        versionCode = 108
        versionName = "2.6.1"
        manifestPlaceholders["name"] = "AlphaAssets"
    }
    buildFeatures { compose = true; buildConfig = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    buildTypes {
        // ".dev" sits next to the old app until this one replaces it.
        debug { applicationIdSuffix = ".dev"; manifestPlaceholders["name"] = "AlphaAssets new" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "keep.pro")
        }
        // As small and fast as a release, for trying it on a real phone before there is a release key.
        create("trial") {
            initWith(getByName("release"))
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-trial"
            manifestPlaceholders["name"] = "AlphaAssets new"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    packaging { resources.excludes += setOf("META-INF/*.version", "META-INF/**/LICENSE.txt", "DebugProbesKt.bin", "kotlin-tooling-metadata.json") }
}

dependencies {
    implementation(project(":data"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.foundation)
    implementation(libs.compose.material3)
    implementation(libs.androidx.core)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.navigation3.runtime)
    implementation(libs.navigation3.ui)
    implementation(libs.biometric)
    implementation(libs.coroutines.android)
}
