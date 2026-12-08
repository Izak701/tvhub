import java.util.Properties

// Подпись: keystore.properties рядом с settings.gradle.kts (storeFile, storePassword, keyAlias, keyPassword).
// Нет файла — как раньше, отладочный ключ этого устройства. GitHub Actions создаёт файл из Secrets.
val keyProps = rootProject.file("keystore.properties").takeIf { it.exists() }?.let { f ->
    Properties().apply { f.inputStream().use { load(it) } }
}

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    // CI: «Проверка совместимости» — сборка падает, если код зовёт то, чего нет на minSdk (как вылет на Android 11)
    lint {
        checkOnly.add("NewApi")
        abortOnError = true
        ignoreWarnings = true
    }
    namespace = "com.example.peredacha"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.example.peredacha"
        minSdk = 23
        targetSdk = 34
        versionCode = 26
        versionName = "3.12"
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
        release {
            signingConfig = if (keyProps != null) signingConfigs.getByName("main") else signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
}
