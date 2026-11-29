import java.util.Properties

plugins {
    id("com.android.application")
}

// Версия: один источник для Gradle и tools/build_apk.sh.
val versionProps = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}

// Подпись релиза: только из переменных окружения или ~/.gradle/gradle.properties.
// В репозитории нет ни ключа, ни паролей.
fun secret(name: String): String? =
    (System.getenv(name) ?: providers.gradleProperty(name).orNull)?.takeIf { it.isNotBlank() }

val releaseStoreFile = secret("DEEPDIM_KEYSTORE_FILE")
val releaseStorePassword = secret("DEEPDIM_KEYSTORE_PASSWORD")
val releaseKeyAlias = secret("DEEPDIM_KEY_ALIAS") ?: "deepdim"
val releaseKeyPassword = secret("DEEPDIM_KEY_PASSWORD") ?: releaseStorePassword
val releaseSigningReady = releaseStoreFile != null && releaseStorePassword != null &&
    file(releaseStoreFile).isFile

android {
    namespace = "com.deepdim"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.deepdim"
        minSdk = 26
        targetSdk = 37
        versionCode = versionProps.getProperty("VERSION_CODE").trim().toInt()
        versionName = versionProps.getProperty("VERSION_NAME").trim()
    }

    signingConfigs {
        create("release") {
            if (releaseSigningReady) {
                storeFile = file(releaseStoreFile!!)
                storePassword = releaseStorePassword
                keyAlias = releaseKeyAlias
                keyPassword = releaseKeyPassword
            }
        }
    }

    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".debug"
        }
        getByName("release") {
            isMinifyEnabled = false
            isShrinkResources = false
            if (releaseSigningReady) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = false
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}

// Релиз без ключа не собираем молча: падаем с понятной ошибкой.
gradle.taskGraph.whenReady {
    val wantsRelease = allTasks.any {
        it.project == project && (it.name == "assembleRelease" || it.name == "bundleRelease" ||
            it.name == "packageRelease" || it.name == "packageReleaseBundle")
    }
    if (wantsRelease && !releaseSigningReady) {
        throw GradleException(
            "Release-подпись не настроена. Задайте DEEPDIM_KEYSTORE_FILE (путь к существующему " +
                "keystore), DEEPDIM_KEYSTORE_PASSWORD, при необходимости DEEPDIM_KEY_ALIAS и " +
                "DEEPDIM_KEY_PASSWORD — в переменных окружения или в ~/.gradle/gradle.properties. " +
                "Новый ключ не создаётся: APK с другим ключом не встанет поверх установленного."
        )
    }
}
