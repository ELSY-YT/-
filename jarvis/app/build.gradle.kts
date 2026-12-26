plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.jarvis.app"
    compileSdk = 35
    ndkVersion = "29.0.13113456"

    defaultConfig {
        applicationId = "com.jarvis.app"
        minSdk = 26
        targetSdk = 34          // 34, not 35: keeps the classic status bar instead of forced edge-to-edge
        versionCode = 55
        versionName = "7.2"
        ndk { abiFilters += listOf("arm64-v8a") }   // llama.cpp needs a 64-bit phone
        externalNativeBuild {
            cmake {
                arguments += listOf("-DCMAKE_BUILD_TYPE=Release", "-DANDROID_STL=c++_shared")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.31.6"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // signed with the debug key so the release APK installs without extra setup
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions { unitTests.isReturnDefaultValues = true }
    packaging {
        jniLibs { useLegacyPackaging = true }   // real .so files on disk: ggml loads CPU variants from nativeLibraryDir
        resources { excludes += "/META-INF/{AL2.0,LGPL2.1}" }
    }
}

// the instant-command tests run before every release build, so a broken rule never ships
afterEvaluate { tasks.named("assembleRelease") { dependsOn("testReleaseUnitTest") } }

kotlin {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // ReconAI tools inside Jarvis
    implementation("org.jsoup:jsoup:1.21.2")
    implementation("androidx.exifinterface:exifinterface:1.4.1")
    implementation("com.googlecode.libphonenumber:libphonenumber:9.0.44")
    implementation("com.googlecode.libphonenumber:geocoder:3.44")
    implementation("com.googlecode.libphonenumber:carrier:2.44")
    // 6.3: hand gestures (the model itself is downloaded on first use, not packed)
    implementation("com.google.mediapipe:tasks-vision:0.10.26.1")
    implementation("androidx.camera:camera-camera2:1.4.2")
    implementation("androidx.camera:camera-lifecycle:1.4.2")
    implementation("androidx.lifecycle:lifecycle-runtime:2.8.7")
    // JVM tests of the instant commands (not packed into the APK)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
