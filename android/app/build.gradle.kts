import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore/keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

android {
    namespace = "cn.freeplayer.mini"
    compileSdk = 36

    defaultConfig {
        applicationId = "cn.freeplayer.mini"
        minSdk = 24
        targetSdk = 36
        versionCode = 34
        versionName = "0.3.4"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        resourceConfigurations += listOf("zh", "en")
        vectorDrawables.useSupportLibrary = false

        ndk {
            // Software H.264 fallback is prebuilt for the two device ABIs we
            // ship; keeping the list explicit avoids accidental x86 bloat.
            abiFilters += listOf("arm64-v8a", "armeabi-v7a")
        }

        buildConfigField("String", "RECOMMENDED_SOURCES_URL", "\"https://freeplayer.8a5.cn/api/sources?featured=1\"")
        buildConfigField("String", "APP_UPDATE_URL", "\"https://v4.gh-proxy.org/https://api.github.com/repos/net900/freeplayer/releases/latest\"")
        buildConfigField("String", "GITHUB_API_DIRECT", "\"https://api.github.com/repos/net900/freeplayer/releases/latest\"")
        buildConfigField("String", "RELEASE_MIRROR_BASE", "\"https://v4.gh-proxy.org/https://github.com/net900/freeplayer/releases/latest/download/\"")
        buildConfigField("String", "RELEASE_DIRECT_BASE", "\"https://github.com/net900/freeplayer/releases/latest/download/\"")
        buildConfigField("String", "DECODER_MANIFEST_URL", "\"https://freeplayer.8a5.cn/api/decoder/mini\"")
        // Public EMQX broker so "watch together" works across networks with no
        // deployment. Point at a self-hosted Mosquitto/EMQX for production;
        // see tools/together-server/README.md.
        buildConfigField("String", "TOGETHER_RELAY_URL", "\"wss://broker.emqx.io:8084/mqtt\"")
        buildConfigField("String", "PROJECT_URL", "\"https://github.com/net900/freeplayer\"")
        buildConfigField("boolean", "TV_EDITION", "false")
    }

    signingConfigs {
        if (keystoreProps.isNotEmpty()) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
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
            isDebuggable = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
        // Separate Android TV edition: its own package/label, always 10-foot TV UI,
        // installable alongside the phone APK (`cn.freeplayer.mini.tv`).
        create("tv") {
            initWith(getByName("release"))
            applicationIdSuffix = ".tv"
            versionNameSuffix = "-tv"
            buildConfigField("boolean", "TV_EDITION", "true")
            matchingFallbacks += listOf("release")
            if (keystoreProps.isNotEmpty()) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
        freeCompilerArgs += listOf("-Xjvm-default=all", "-opt-in=kotlin.RequiresOptIn")
    }

    buildFeatures {
        buildConfig = true
        viewBinding = true
    }

    sourceSets {
        getByName("test").resources.srcDir("src/main/assets")
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }

    tasks.withType<org.gradle.api.tasks.testing.Test>().configureEach {
        if (name == "testTvUnitTest") {
            filter {
                includeTestsMatching("cn.freeplayer.mini.TvEditionTest")
                includeTestsMatching("cn.freeplayer.mini.TvShellSmokeTest")
            }
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
        disable += listOf(
            "MissingTranslation",
            "UnusedResources",
            "SuspiciousIndentation",
            "PropertyEscape",
        )
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/AL2.0",
            "META-INF/LGPL2.1",
            "META-INF/*.kotlin_module",
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "DebugProbesKt.bin",
        )
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-ktx:1.9.3")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil:2.7.0")
    implementation("org.mozilla:rhino:1.7.15")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.yinnho:UPnPCast:v1.3.0")

    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    implementation("androidx.media3:media3-datasource:1.11.1")
    implementation("androidx.media3:media3-database:1.11.1")
    implementation("androidx.webkit:webkit:1.12.1")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.9.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.6.1")
    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")

    // On-device smoke tests. `assembleDebugAndroidTest` compiles them in CI;
    // running them needs adb with a device/emulator.
    androidTestImplementation("androidx.test:core-ktx:1.6.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:rules:1.6.1")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
}
