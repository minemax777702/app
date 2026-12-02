plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

/*
 * Release credentials come from CI environment variables or the developer's
 * private ~/.gradle/gradle.properties. Never use the generated debug key.
 */
fun signingValue(name: String) =
    providers.environmentVariable(name).orElse(providers.gradleProperty(name))

val releaseStoreFile = signingValue("BUYLIST_STORE_FILE")
val releaseStorePassword = signingValue("BUYLIST_STORE_PASSWORD")
val releaseKeyAlias = signingValue("BUYLIST_KEY_ALIAS")
val releaseKeyPassword = signingValue("BUYLIST_KEY_PASSWORD")

val appVersion = providers.gradleProperty("buylist.version").get()
val appVersionCode = providers.environmentVariable("BUYLIST_VERSION_CODE").orElse("3").map { it.toInt() }
val appVersionName = providers.environmentVariable("BUYLIST_VERSION_NAME").orElse("$appVersion-beta.local")

android {
    namespace = "com.mok.buylist"
    // The release gate runs migration tests on the isolated capture APK.
    testBuildType = if (providers.gradleProperty("buylist.roomMigrationCheck").orNull == "true") "uiCapture" else "debug"
    sourceSets.getByName("androidTest").assets.srcDir("schemas")
    compileSdk {
        version = release(37)
    }

    defaultConfig {
        applicationId = "com.mok.buylist"
        minSdk = 29
        targetSdk = 37
        // Stable inputs for debug, JVM tests and isolated UI captures.
        versionCode = 3
        versionName = "$appVersion-beta.local"

        buildConfigField("boolean", "UI_CAPTURE", "false")
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        val url = providers.environmentVariable("SUPABASE_URL").filter { it.isNotBlank() }
            .orElse(providers.gradleProperty("SUPABASE_URL")).orElse("").get()
        val key = providers.environmentVariable("SUPABASE_PUBLISHABLE_KEY").filter { it.isNotBlank() }
            .orElse(providers.gradleProperty("SUPABASE_PUBLISHABLE_KEY")).orElse("").get()
        require(url.isEmpty() || url.matches(Regex("https://[a-zA-Z0-9.-]+")))
        require(key.isEmpty() || key.matches(Regex("sb_publishable_[A-Za-z0-9_-]+")))
        buildConfigField("String", "SUPABASE_URL", "\"$url\"")
        buildConfigField("String", "SUPABASE_KEY", "\"$key\"")
    }

    signingConfigs {
        create("release") {
            storeFile = releaseStoreFile.orNull?.let { rootProject.file(it) }
            storePassword = releaseStorePassword.orNull
            keyAlias = releaseKeyAlias.orNull
            keyPassword = releaseKeyPassword.orNull
        }
    }

    buildTypes {
        create("uiCapture") {
            initWith(getByName("debug"))
            matchingFallbacks += listOf("debug")
            applicationIdSuffix = ".capture"
            buildConfigField("String", "SUPABASE_URL", "\"http://10.0.2.2:54321\"")
            val captureKey = providers.environmentVariable("CAPTURE_SUPABASE_KEY").orElse("").get()
            require(captureKey.matches(Regex("[A-Za-z0-9_.-]*")))
            buildConfigField("String", "SUPABASE_KEY", "\"$captureKey\"")
            buildConfigField("boolean", "UI_CAPTURE", "true")
        }
        release {
            // Один постоянный ключ для всех обновлений приложения.
            signingConfig = signingConfigs.getByName("release")
            // Без packageScope: с ним R8 переименовывал классы Kotlin так, что приложение падало при запуске
            // (IllegalAccessError: kotlin.collections.h ... inaccessible).
            optimization {
                enable = true
                keepRules {
                    files.add(project.file("proguard-rules.pro"))
                }
            }
        }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    androidResources {
        // Интерфейс только русский; переводы системных библиотек на десятки других языков в приложение не берём.
        localeFilters += listOf("ru", "en")
    }
    packaging {
        resources {
            // Служебные файлы библиотек, которые во время работы не читаются.
            excludes += listOf(
                "/META-INF/androidx/**",
                "/META-INF/*.version",
                "/META-INF/**/LICENSE*",
                "/META-INF/AL2.0",
                "/META-INF/LGPL2.1",
                "/DebugProbesKt.bin",
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

// AGP Variant API: version providers belong to release outputs only. Do not
// resolve the per-run CI version during configuration of debug/capture tasks.
androidComponents {
    onVariants(selector().withBuildType("release")) { variant ->
        variant.outputs.forEach { output ->
            output.versionCode.set(appVersionCode)
            output.versionName.set(appVersionName)
        }
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.material3)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)

    implementation(libs.androidx.glance.appwidget)

    // CameraX и ZXing используются для сканирования штрихкодов товаров.
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.zxing.core)
    implementation(platform("io.github.jan-tennert.supabase:bom:3.5.0"))
    implementation("io.github.jan-tennert.supabase:auth-kt")
    implementation("io.github.jan-tennert.supabase:postgrest-kt")
    implementation("io.github.jan-tennert.supabase:realtime-kt")
    implementation("io.ktor:ktor-client-okhttp:3.3.0")
    implementation("androidx.credentials:credentials:1.5.0")
    implementation("androidx.credentials:credentials-play-services-auth:1.5.0")

    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(libs.androidx.junit)
}
