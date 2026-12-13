plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

val nativeBuildEnabled = providers.gradleProperty("smoothrec.nativeBuild").orElse("true").get().toBoolean()
val nativeMixerEnabled = nativeBuildEnabled &&
    providers.gradleProperty("smoothrec.nativeMixer").orElse("false").get().toBoolean()

android {
    namespace = "com.smoothrec.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.smoothrec.next"
        minSdk = 23
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        buildConfigField(
            "boolean",
            "NATIVE_AUDIO_MIXER_ENABLED",
            nativeMixerEnabled.toString(),
        )
    }

    buildFeatures {
        buildConfig = true
    }

    ndkVersion = "27.2.12479018"

    if (nativeBuildEnabled) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}
