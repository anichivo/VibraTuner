plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.personal.vibratuner.youtube"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.personal.vibratuner.youtube"
        minSdk = 28
        targetSdk = 36
        ndk.abiFilters += setOf("armeabi-v7a", "arm64-v8a")
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
        // Локальная установка поверх debug с тем же ключом. У release своя подпись.
        create("compact") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
      aidl = true
      buildConfig = false
      shaders = false
    }

    sourceSets["main"].aidl.srcDir(rootProject.file("youtube-ipc/aidl"))

    packaging {
      jniLibs.useLegacyPackaging = true
      resources {
        excludes += "/META-INF/{AL2.0,LGPL2.1}"
      }
    }
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    implementation(libs.youtubedl.library)
    implementation(libs.youtubedl.ffmpeg)
    testImplementation(libs.junit)
    testImplementation("org.json:json:20250517")
}

// AGP 9.0 exposes outputFileName only on the implementation.
androidComponents.onVariants(androidComponents.selector().withBuildType("compact")) { variant ->
    variant.outputs.forEach {
        (it as com.android.build.api.variant.impl.VariantOutputImpl).outputFileName.set("VibraTuner-YouTube.apk")
    }
}
