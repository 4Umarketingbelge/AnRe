import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

android {
    namespace = "app.anre"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.anre.reader"
        minSdk = 26
        targetSdk = 36
        // GitHub передаёт номер своей сборки, поэтому каждая следующая новее предыдущей.
        versionCode = (project.findProperty("buildNumber") as String?)?.toInt() ?: 30100
        versionName = "3.0.0-alpha10"
    }
    // Ключ подписи в репозитории не хранится: путь и пароль приходят из окружения.
    val keystore = System.getenv("ANRE_KEYSTORE")?.takeIf { file(it).exists() }
    signingConfigs {
        if (keystore != null) create("anre") {
            storeFile = file(keystore)
            storePassword = System.getenv("ANRE_KEYSTORE_PASSWORD")
            keyAlias = "anre"
            keyPassword = System.getenv("ANRE_KEYSTORE_PASSWORD")
        }
    }
    buildTypes {
        debug { applicationIdSuffix = ".debug" }
        release {
            // Без сжатия: выпускаем ровно тот код, который прошёл тесты.
            isMinifyEnabled = false
            signingConfig = signingConfigs.findByName("anre")
        }
    }
    // github — APK со страницы проекта, обновляется сам. play — для Google Play: без самообновления и без словаря под GPL.
    flavorDimensions += "store"
    productFlavors {
        create("github") { dimension = "store"; isDefault = true; buildConfigField("boolean", "PLAY", "false") }
        create("play") { dimension = "store"; buildConfigField("boolean", "PLAY", "true") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        localeFilters += listOf("en", "ru")
        // Словари читаются прямо из пакета, поэтому лежат в нём без сжатия.
        noCompress += "adx"
    }
    // Язык меняется в настройках Android уже после установки, поэтому Google Play не должен отрезать второй перевод.
    bundle { language { enableSplit = false } }
    testOptions.unitTests {
        isIncludeAndroidResources = true
        all {
            it.maxParallelForks = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
            // Без этого русские имена файлов в тестах зависят от настроек компьютера.
            it.environment("LC_ALL", "C.UTF-8")
            // Проверка на тесной памяти: -PtestHeap=400m
            it.maxHeapSize = (project.findProperty("testHeap") as String?) ?: "1536m"
            // Полный стек нужен в журнале GitHub: отчёт оттуда скачать удаётся не всегда.
            it.testLogging { exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
            // Снимки экранов: ./gradlew :app:testGithubDebugUnitTest -Pscreenshots
            it.systemProperty("anre.screenshots", if (project.hasProperty("screenshots")) layout.buildDirectory.dir("screenshots").get().asFile.path else "")
        }
    }
    lint { abortOnError = true }
    // По номеру в имени файла приложение узнаёт на Диске новую версию.
    applicationVariants.all {
        if (buildType.name == "release" && flavorName == "github") outputs.all {
            (this as com.android.build.gradle.internal.api.BaseVariantOutputImpl).outputFileName = "AnRe-$versionName-$versionCode.apk"
        }
    }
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
    testImplementation(libs.work.testing)
    debugImplementation(libs.compose.test.manifest)
}
