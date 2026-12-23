import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.anrune"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.anrune.reader"
        minSdk = 26
        targetSdk = 36
        versionCode = 30001
        versionName = "3.0.0-alpha01"
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources { localeFilters += listOf("en", "ru") }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxParallelForks = 2
            it.maxHeapSize = "1536m"
            // Снимки экранов: ./gradlew :app:testDebugUnitTest -Pscreenshots
            it.systemProperty("anrune.screenshots", if (project.hasProperty("screenshots")) layout.buildDirectory.dir("screenshots").get().asFile.path else "")
        }
    }
    lint { abortOnError = true }
}

kotlin { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
ksp { arg("room.schemaLocation", "$projectDir/schemas") }

dependencies {
    implementation(project(":core"))
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    implementation(libs.compose.icons)
    implementation(libs.activity.compose)
    implementation(libs.core.ktx)
    implementation(libs.lifecycle.compose)
    implementation(libs.coroutines.android)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)
    implementation(libs.datastore)
    implementation(libs.work)

    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.kotlin.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.compose.test)
    debugImplementation(libs.compose.test.manifest)
}
