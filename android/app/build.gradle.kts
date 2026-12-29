plugins {
    id("com.android.application")
    kotlin("android")
}

android {
    namespace = "com.voiceinput"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.voiceinput"
        minSdk = 35  // Android 15+ required by Moonshine Voice
        targetSdk = 36
        versionCode = 5
        versionName = "1.3.1"

        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            // Sideloaded app: the installed build is signed with the local debug key,
            // so releases must use it too or Android refuses the in-place update.
            signingConfig = signingConfigs.getByName("debug")
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // Don't abort build on lint errors - we have suppressions in place
        abortOnError = false

        // Disable specific checks that are already handled
        disable += setOf(
            "MissingPermission",     // Handled with @SuppressLint where needed
            "Deprecation",           // Handled with @Suppress("DEPRECATION")
            "ProtectedPermissions"   // Expected for IME service
        )

        // Show all warnings but don't fail build
        checkAllWarnings = true
    }

    androidResources {
        // TinyASR packs are copied out of the APK by size; the weights barely compress anyway.
        noCompress += "tzf"
        noCompress += "tinyasr/silero_vad.onnx"
    }

    packaging {
        jniLibs {
            // Moonshine bundles a custom ONNX Runtime 1.23.0 build used by libmoonshine-jni.
            // Keep that native runtime and use the explicit ONNX dependency for Java/Kotlin APIs.
            // Except on x86_64 and armeabi-v7a: see extractOnnxRuntime.
            pickFirsts += setOf(
                "lib/arm64-v8a/libonnxruntime.so",
                "lib/armeabi-v7a/libonnxruntime.so",
                "lib/x86_64/libonnxruntime.so"
            )
        }
    }
}

// Moonshine's x86_64 and armeabi-v7a runtimes export 1.23.2 symbols, its arm64 one 1.23.0. The Java API links
// against 1.23.0, so on the first two Whisper and Silero could not load at all. The app's own jniLibs win over
// both AARs: put the matching runtime there (Moonshine then falls back to Whisper on those two).
val onnxRuntimeNative: Configuration by configurations.creating { isTransitive = false }
val extractOnnxRuntime = tasks.register<Sync>("extractOnnxRuntime") {
    from({ zipTree(onnxRuntimeNative.singleFile) }) {
        include("jni/x86_64/libonnxruntime.so", "jni/armeabi-v7a/libonnxruntime.so")
        eachFile { path = path.removePrefix("jni/") }
    }
    includeEmptyDirs = false
    into(layout.buildDirectory.dir("onnxruntime-native"))
}
android.sourceSets["main"].jniLibs.srcDir(layout.buildDirectory.dir("onnxruntime-native"))
tasks.named("preBuild") { dependsOn(extractOnnxRuntime) }

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // Core Android (aligned versions)
    implementation("androidx.core:core-ktx:1.18.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")

    // Lifecycle for proper activity/fragment handling
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.0")

    // Coroutines (aligned versions)
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")

    // Permissions (for audio recording)
    implementation("androidx.activity:activity-ktx:1.13.0")

    // Preferences
    implementation("androidx.preference:preference-ktx:1.2.1")

    // Moonshine Voice (second on-device ASR engine; Android 15+)
    implementation("ai.moonshine:moonshine-voice:0.0.68")

    // ONNX Runtime (Java/Kotlin APIs for Silero VAD and Whisper; native runtime supplied by Moonshine)
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.0")
    implementation("com.microsoft.onnxruntime:onnxruntime-extensions-android:0.13.0")
    onnxRuntimeNative("com.microsoft.onnxruntime:onnxruntime-android:1.23.0@aar")

    // JSON (for config) - updated version
    implementation("com.google.code.gson:gson:2.14.0")

    // Testing (updated versions)
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test")
    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test:rules:1.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
}
