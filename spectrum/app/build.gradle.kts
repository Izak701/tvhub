import java.util.Properties

plugins {
    id("com.android.application")
}

// Один ключ подписи для телефона и GitHub (иначе обновление не встанет поверх): keystore.properties рядом с settings.gradle.kts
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
    namespace = "com.example.spectrum"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.example.spectrum"
        minSdk = 21
        targetSdk = 34
        versionCode = 12
        versionName = "1.11"
    }

    signingConfigs {
        if (keyProps != null) create("main") {
            storeFile = rootProject.file(keyProps.getProperty("storeFile"))
            storePassword = keyProps.getProperty("storePassword")
            keyAlias = keyProps.getProperty("keyAlias")
            keyPassword = keyProps.getProperty("keyPassword")
        }
    }

    buildTypes {
        val sign = if (keyProps != null) signingConfigs.getByName("main") else signingConfigs.getByName("debug")
        debug { signingConfig = sign }
        release {
            isMinifyEnabled = false
            signingConfig = sign
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Без сторонних библиотек — маленький APK, работает и на 1 ГБ ОЗУ.
