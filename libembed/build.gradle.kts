plugins {
    // AGP 9 compiles Kotlin built-in (same as :libwebm); EmbedNative.kt needs nothing more.
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.lyo.hortay.embed"
    compileSdk = 37
    ndkVersion = "27.2.12479018"

    defaultConfig {
        minSdk = 26

        ndk {
            // arm64-v8a only, as :libwebm and the release abiFilters. 32-bit devices lack
            // libhortayembed.so; EmbedNative.isAvailable reports it and smart grouping stays off.
            abiFilters += listOf("arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                // Static libc++ keeps libc++_shared.so out of the APK (the CMakeLists also forces
                // -O2 in debug variants: an unoptimised ggml is an order of magnitude slower).
                arguments += listOf("-DANDROID_STL=c++_static")
                cppFlags += "-std=c++17"
            }
        }
        consumerProguardFiles("consumer-rules.pro")
    }

    externalNativeBuild {
        // Builds the pinned third_party/llama.cpp submodule from source via add_subdirectory —
        // no download during the build (see the CMakeLists header and scripts/llama-version.txt).
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
