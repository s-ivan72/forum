plugins {
    id("com.android.application")
}

android {
    namespace = "ru.ivan.forum"
    compileSdk = 36

    defaultConfig {
        applicationId = "ru.ivan.forum"
        minSdk = 21          // Android 5.0+, в т.ч. BlueStacks Nougat (7.x, API 24/25)
        targetSdk = 34
        versionCode = 1
        versionName = "0.1"
    }

    // Веб-приложение берём прямо из ../../docs/index.html (один источник для APK и сайта)
    sourceSets {
        getByName("main") {
            assets.directories.add("../../docs")
        }
    }

    buildTypes {
        getByName("release") {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}
