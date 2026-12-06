plugins {
    // AGP 9 compiles Kotlin built-in, as in :libwebm.
    alias(libs.plugins.android.library)
}

// The tinyasr static archive (scripts/build-tinyasr.sh, gitignored) needs a Rust Android
// toolchain. Without it the module builds as Kotlin only: no libhortayasr.so is packaged,
// AsrNative.isAvailable is false, and the app offers Telegram's transcription alone. The
// check is a plain file test, so the same checkout always produces the same artifact.
val tinyAsrArchive = file("src/main/cpp/lib-arm64-v8a/libtinyasr.a")
val hasTinyAsr = tinyAsrArchive.exists()

android {
    namespace = "dev.lyo.hortay.asr"
    compileSdk = 37
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26

        // Lets the app tell whether the engine is in this build without loading the library.
        buildConfigField("boolean", "HAS_ENGINE", hasTinyAsr.toString())

        ndk {
            // arm64-v8a only: scripts/build-tinyasr.sh builds the aarch64 archive alone. A device
            // without libhortayasr.so reports AsrNative.isAvailable == false and the app offers
            // Telegram's transcription only.
            abiFilters += listOf("arm64-v8a")
        }
        if (hasTinyAsr) {
            externalNativeBuild {
                cmake { cFlags += "-std=c11" }
            }
        }
    }

    if (hasTinyAsr) {
        externalNativeBuild {
            cmake { path = file("src/main/cpp/CMakeLists.txt") }
        }
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
