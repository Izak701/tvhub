import java.util.Properties

plugins {
    id("com.android.application")
}

// Один ключ подписи для телефона (Code on the Go) и GitHub — иначе обновление не установится поверх.
// keystore.properties (рядом с settings.gradle.kts): storeFile, storePassword, keyAlias, keyPassword.
val keyProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

android {
    // CI: «Проверка совместимости» — сборка падает, если код зовёт то, чего нет на minSdk (как вылет на Android 11)
    lint {
        checkOnly.add("NewApi")
        abortOnError = true
        ignoreWarnings = true
    }
    namespace = "com.kino.app"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.kino.app"
        minSdk = 21
        targetSdk = 34
        versionCode = 183
        versionName = "4.80"
        // адрес для «Сообщить об ошибке» — из секрета GitHub KINO_BUG_EMAIL (в коде репозитория его нет)
        buildConfigField("String", "BUG_EMAIL", "\"" + (System.getenv("KINO_BUG_EMAIL") ?: "").replace("\"", "") + "\"")
    }

    buildFeatures { buildConfig = true }

    // x86 (эмуляторы) не нужен — общий APK остаётся ~50 МБ, а не 95
    packaging { jniLibs { excludes += listOf("lib/x86/**", "lib/x86_64/**") } }

    // Отдельные APK для телефонов (64-бит) и ТВ-приставок (32-бит) — каждый вдвое меньше; плюс общий
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = true
        }
    }

    signingConfigs {
        if (keyProps != null) create("kino") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        val sign = if (keyProps != null) signingConfigs.getByName("kino") else signingConfigs.getByName("debug")
        debug { signingConfig = sign }
        release {
            isMinifyEnabled = false
            signingConfig = sign
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true // NewPipe Extractor (YouTube) на старых Android
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.12.0")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("androidx.fragment:fragment-ktx:1.6.2")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.webkit:webkit:1.12.1")
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0") // «потянуть, чтобы обновить» в YouTube // скрипт во все окна страницы — ловить видео плееров сайтов
    implementation("com.google.android.material:material:1.11.0")
    implementation("androidx.leanback:leanback:1.0.0") // интерфейс Android TV
    implementation("androidx.media:media:1.7.0") // MediaSession + уведомление-плеер
    // VLC: почти все форматы видео/аудио/субтитров и сетевые протоколы
    implementation("org.videolan.android:libvlc-all:3.7.6")
    // HLS-потоки YouTube: VLC на них падает (1.6 — последние с Android 5)
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-exoplayer-hls:1.6.1")
    implementation("com.github.teamnewpipe:NewPipeExtractor:v0.27.1") // YouTube → наш плеер
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
}
