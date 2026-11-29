plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "org.drinkless.tdlib"
    compileSdk = 37

    defaultConfig {
        minSdk = 26

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    lint {
        // AGP 9.3's BidirectionalTextDetector crashes with a NoSuchMethodError
        // inside its JavaDoc parser while walking the huge vendored TDLib
        // bindings (Client.java / TdApi.java) — an upstream lint bug, and the
        // failure message itself suggests disabling the check. BidiSpoofing
        // hunts RTL-override characters smuggled into source text; the vendored
        // machine-generated upstream bindings are not hand-reviewed code where
        // that attack applies. Scoped to this module only — :app keeps the check.
        disable += "BidiSpoofing"
    }
}

dependencies {
    // TdApi.java is post-processed by AddIntDef.php to sprinkle @IntDef/@LongDef
    // annotations from androidx.annotation. They're SOURCE-retention only, so
    // compileOnly is enough — no runtime jar shipped.
    compileOnly("androidx.annotation:annotation:1.11.0")
}
