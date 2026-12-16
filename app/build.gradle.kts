plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Each automatic build on GitHub gets a higher version number, so the phone accepts it as an update.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 1

android {
    namespace = "lt.strikkz.evwidget"
    compileSdk = 35

    defaultConfig {
        applicationId = "lt.strikkz.evwidget"
        minSdk = 31
        targetSdk = 35
        versionCode = buildNumber
        versionName = "1.$buildNumber"
    }

    // A fixed signing key: every new build installs over the old one without deleting it.
    signingConfigs {
        create("release") {
            storeFile = file("evwidget.jks")
            storePassword = "ev-widget"
            keyAlias = "evwidget"
            keyPassword = "ev-widget"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
}
