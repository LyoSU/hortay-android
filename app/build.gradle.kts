import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.baselineprofile)
    alias(libs.plugins.sqldelight)
    alias(libs.plugins.detekt)
}

val telegramProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// local.properties for developers; -PhortayTelegramApiId/-PhortayTelegramApiHash for build
// servers that can't write that file before Gradle starts (the F-Droid recipe).
val telegramApiId: String = telegramProps.getProperty("telegram.apiId")
    ?: (project.findProperty("hortayTelegramApiId") as? String) ?: "0"
val telegramApiHash: String = telegramProps.getProperty("telegram.apiHash")
    ?: (project.findProperty("hortayTelegramApiHash") as? String) ?: ""

// Release signing. Drop a keystore.properties (gitignored) at the project root
// with: storeFile=, storePassword=, keyAlias=, keyPassword=. Debug builds work
// without it; release/beta packaging fails fast at task-graph time (see
// gradle.taskGraph.whenReady block below).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}

// Distribution channel this build is made for. Decides whether the app updates itself from
// GitHub Releases (only `github`, the APK attached to a release, and the beta) or leaves updates
// to the store that installed it. Passed as -PhortayDistribution=… by release.yml (one build per
// channel) and by the F-Droid recipe; anything built without it — a local or third-party build —
// is `source` and never updates itself. See ARCHITECTURE.md → "Distribution channels".
val hortayDistribution: String =
    (project.findProperty("hortayDistribution") as? String)?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: "source"
val knownDistributions = setOf("github", "play", "fdroid", "source")
require(hortayDistribution in knownDistributions) {
    "hortayDistribution must be one of $knownDistributions, got '$hortayDistribution'"
}
val updateRepo = "LyoSU/hortay-android"

// Git metadata for release + beta builds. Lazy so `git` is forked only when a signing variant is
// configured, and a checkout without .git still configures. versionCode is the commit count: a
// shallow or missing history gives one lower than the installed app's, so the task-graph check
// below refuses to package a published channel unless [gitHistoryComplete].
fun gitOutput(vararg args: String): String = runCatching {
    providers.exec {
        commandLine("git", *args)
        isIgnoreExitValue = true
    }.standardOutput.asText.get().trim()
}.getOrDefault("")
val gitShortSha: String by lazy { gitOutput("rev-parse", "--short", "HEAD").ifEmpty { "unknown" } }
val gitCommitCount: Int by lazy { gitOutput("rev-list", "--count", "HEAD").toIntOrNull() ?: 1 }
val gitHistoryComplete: Boolean by lazy { gitOutput("rev-parse", "--is-shallow-repository") == "false" }

// Fail before any work happens if a release/beta packaging task is queued
// without signing config. AGP would otherwise produce an unsigned APK that
// silently misses upgrade installs / Play Console rejection — far worse than a
// build-time error here. lintRelease, assembleRelease without packaging, and
// debug tasks all stay unaffected.
gradle.taskGraph.whenReady {
    val needsSigning = allTasks.any { task ->
        task.name.matches(Regex("^(package|bundle)(Release|Beta).*"))
    }
    // F-Droid builds unsigned and signs with its own key; every other packaging needs ours.
    if (needsSigning && !keystoreProps.containsKey("storeFile") && hortayDistribution != "fdroid") {
        throw GradleException(
            "Release/Beta packaging requires keystore.properties at the project root.\n" +
                "Expected keys: storeFile, storePassword, keyAlias, keyPassword.\n" +
                "See the keystoreProps block at the top of app/build.gradle.kts and ARCHITECTURE.md (Setup delta) for details."
        )
    }
    val packagingTask = allTasks.firstOrNull { task ->
        task.name.matches(Regex("^(package|bundle)(Release|Beta).*"))
    }
    if (packagingTask != null) {
        val variant = if (packagingTask.name.contains("Beta")) "beta" else "release"
        val childSafety = (project.findProperty("HORTAY_CHILD_SAFETY_POLICY_URL") as? String)?.takeIf { it.isNotBlank() }
        val privacy = (project.findProperty("HORTAY_PRIVACY_POLICY_URL") as? String)?.takeIf { it.isNotBlank() }
        if (childSafety == null) {
            error("HORTAY_CHILD_SAFETY_POLICY_URL must be set in gradle.properties for $variant builds")
        }
        if (privacy == null) {
            error("HORTAY_PRIVACY_POLICY_URL must be set in gradle.properties for $variant builds")
        }
        // Published channels and the beta only: a third-party build from a source archive has no history.
        val published = variant == "beta" || hortayDistribution in setOf("github", "play")
        if (published && !gitHistoryComplete) {
            error("$variant versionCode is the commit count: build it from a full git clone, not a shallow or .git-less copy")
        }
    }
}

android {
    namespace = "dev.lyo.hortay"
    // Same NDK as :libwebm. Without a version here AGP looks for its own default NDK
    // to strip the merged native libs, does not find it ("missing strip tool ...
    // Packaging it as is") and ships libhortaywebm.so with ~7 MB of debug sections.
    ndkVersion = "27.2.12479018"
    // compileSdk 37.2 is forced by the Compose UI line in the Compose BOM: Compose 1.13
    // (BOM 2026.11.01, with material3 1.5.0 pinned in libs.versions.toml for M3
    // Expressive) declares minCompileSdk 37.2 in its AAR metadata, so
    // checkDebugAarMetadata fails on 37.0. targetSdk stays at 36 — runtime behaviour we
    // tested + Play certified — bumping just the compile-time API surface is the
    // canonical Google-recommended way to opt into a new compose track without flipping
    // app behaviour at runtime. Only :app consumes Compose; the library modules stay on 37.
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.lyo.hortay"
        minSdk = 26
        targetSdk = 36
        // Sentinel only. The real versionCode for release + beta is wired in
        // androidComponents.onVariants below, derived from `git rev-list --count`
        // so we never trip Play Console's "this versionCode is already used"
        // error from a forgotten manual bump. Debug installs keep this 1 — they
        // never go through Play.
        versionCode = 1
        // Manual by default (bump on a semver-worthy release). CI's release.yml
        // overrides it from the git tag via -PhortayVersionName=X.Y.Z so the tag is
        // the single source of truth for a published version; local builds keep the
        // literal below.
        versionName = (project.findProperty("hortayVersionName") as? String)
            ?.takeIf { it.isNotBlank() } ?: "0.18.0"

        buildConfigField("int", "TELEGRAM_API_ID", telegramApiId)
        buildConfigField("String", "TELEGRAM_API_HASH", "\"$telegramApiHash\"")

        // CSAE-compliance URLs. Values come from gradle.properties so they can be
        // updated without touching the build script. Both are string constants baked
        // into the APK/AAB at compile time; no runtime network fetch.
        val childSafetyProp = (project.findProperty("HORTAY_CHILD_SAFETY_POLICY_URL") as? String)?.takeIf { it.isNotBlank() }
        val privacyProp = (project.findProperty("HORTAY_PRIVACY_POLICY_URL") as? String)?.takeIf { it.isNotBlank() }
        buildConfigField("String", "CHILD_SAFETY_POLICY_URL", "\"${childSafetyProp ?: "https://dev.lyo.hortay/child-safety"}\"")
        buildConfigField("String", "PRIVACY_POLICY_URL", "\"${privacyProp ?: "https://dev.lyo.hortay/privacy"}\"")

        // Self-update wiring. Empty UPDATE_MANIFEST_URL = the updater is off; the per-variant
        // block in androidComponents below fills it in for the channels that update themselves.
        buildConfigField("String", "DISTRIBUTION", "\"$hortayDistribution\"")
        buildConfigField("String", "UPDATE_MANIFEST_URL", "\"\"")
        buildConfigField("String", "UPDATE_RELEASES_URL", "\"https://github.com/$updateRepo/releases\"")
    }

    // The Play-only "dependency metadata" block is an encrypted blob only Google can read.
    // F-Droid's scanner rejects APKs that carry it, and it breaks reproducible-build checks.
    // Kept in the AAB, where Play Console uses it for SDK insights.
    dependenciesInfo {
        includeInApk = false
        includeInBundle = true
    }

    signingConfigs {
        if (keystoreProps.containsKey("storeFile")) {
            create("release") {
                storeFile = file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
            // Real Android devices are arm64-v8a only. Skipping x86_64 in release
            // halves the APK by dropping the redundant ~24 MB libtdjni.so copy.
            ndk {
                abiFilters.clear()
                abiFilters += "arm64-v8a"
                // Bundle full debug symbols (function names + line numbers) for
                // libtdjni.so into the .aab so Play Console's crash reporter can
                // symbolicate native stack frames. Stripped from the user-facing
                // APK by Play during dynamic delivery — adds ~tens of MB to the
                // bundle on the developer side, zero impact on download size.
                debugSymbolLevel = "FULL"
            }
        }
        // Debug lives at dev.lyo.hortay.debug so it installs next to the Play build and
        // the beta — a clean third app for first-run / sign-in work on a phone whose
        // beta is already signed in. Same suffix scheme as beta below.
        debug {
            isDebuggable = true
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            // x86_64 lets a debug build run on an emulator, but only with a local TDLib built
            // for it (ABIS="arm64-v8a x86_64" scripts/build-tdlib-host.sh): the pin file
            // builds arm64-v8a alone. The other native modules are arm64-only.
            ndk {
                abiFilters.clear()
                abiFilters += listOf("arm64-v8a", "x86_64")
            }
        }
        // Beta channel for tester sideload distribution. Inherits release (R8 +
        // resource shrink + arm64-only + release signing key) so testers exercise
        // production-shaped code, but lives at dev.lyo.hortay.beta so it installs
        // alongside any prod build. versionCode + SHA in versionName are wired up
        // in the androidComponents block below so each commit produces a unique
        // installable artifact (testers get in-place updates, no uninstall dance).
        create("beta") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            applicationIdSuffix = ".beta"
            versionNameSuffix = "-beta"
        }
        // Build type for Macrobenchmark / Baseline Profile generation. Same as release
        // (minified, R8-optimized) so the profile maps to real production code, but
        // signed with debug keys and marked profileable so the benchmark tooling can
        // attach. We don't ship this — it's only consumed by the :baselineprofile module.
        create("benchmark") {
            initWith(buildTypes.getByName("release"))
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName("debug")
            isDebuggable = false
            isProfileable = true
            ndk {
                abiFilters.clear()
                abiFilters += "arm64-v8a"
            }
        }
    }

    // Bundle the generated baseline profile into release builds. The :baselineprofile
    // module produces it from a Macrobenchmark cold-start scenario; AGP picks the
    // result up here and ART's profileinstaller bakes it into the install image so
    // the hot startup path runs as AOT-compiled code from the very first launch.
    baselineProfile {
        mergeIntoMain = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    // Bytecode target, not a toolchain: any JDK >= 17 builds it. F-Droid's buildserver
    // (Debian trixie) ships no JDK 17, and jvmToolchain(17) would refuse its JDK 21.
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // JVM unit tests run against stubbed Android framework classes; without this, any
        // production code path they exercise that touches android.util.Log (etc.) throws
        // "not mocked". Returning defaults makes those calls no-ops in tests instead.
        unitTests.isReturnDefaultValues = true
    }

    packaging {
        resources.excludes += setOf(
            "/META-INF/{AL2.0,LGPL2.1}",
            "/META-INF/DEPENDENCIES",
        )
    }

    // Keep only the locales the app ships (must mirror res/xml/locales_config.xml and
    // the values-<lang> dirs). The language bundle split is disabled below, so without
    // this every dependency's ~80 locales would be packaged into the base APK.
    // "in" is the legacy resource qualifier for Indonesian (locales_config says "id");
    // both are listed so the filter matches whichever form AGP/aapt2 normalises to.
    androidResources {
        localeFilters += listOf(
            "en", "uk", "ru", "es", "de", "fr", "it", "pt-rBR", "pl", "tr", "in", "id", "fa", "ar",
        )
    }

    bundle {
        language {
            // In-app language picker (LocaleStore) must be able to switch to ANY
            // shipped locale on API 26-32, where the platform per-app locale
            // mechanism (which would trigger Play on-demand language delivery)
            // is not in play. Disabling the language split ships all 13 locales
            // in the base APK — string resources only, ~tens of KB per locale.
            enableSplit = false
        }
    }
}

// Compose Compiler reports + stability config. Reports land under
// app/build/compose_compiler/ on every Kotlin compile that runs the Compose
// plugin; skippability regressions surface as "unstable" verdicts in
// <module>-classes.txt and as "restartable" without "skippable" in
// <module>-composables.txt (see ARCHITECTURE.md → Verifying rules). Stability config
// tells the compiler about external types whose JVM signature doesn't reveal
// their de-facto immutability — see compose_stability.conf at the repo root.
composeCompiler {
    reportsDestination = layout.buildDirectory.dir("compose_compiler")
    metricsDestination = layout.buildDirectory.dir("compose_compiler")
    stabilityConfigurationFiles.add(
        rootProject.layout.projectDirectory.file("compose_stability.conf")
    )
}

// Detekt — opt-in static analysis. Deliberately NOT wired into `check` /
// `assemble` (heavy on dev hardware; per ARCHITECTURE.md → Verifying rules the gate
// is `lintRelease` for translations + Compose Compiler reports for stability).
// Invoke as `./gradlew :app:detekt`; CI adds it explicitly. The Compose ruleset
// from nlopez/compose-rules is loaded via the `detektPlugins(...)` configuration
// below; it surfaces Modifier ordering, stable-param checks, lambda parameter
// naming/position and other Compose-specific smells that vanilla detekt misses.
detekt {
    buildUponDefaultConfig = true
    parallel = true
    config.setFrom(rootProject.file("config/detekt/detekt.yml"))
    baseline = rootProject.file("config/detekt/baseline.xml")
    // Skip the SQLDelight-generated DAO sources and the build/ tree — neither is
    // hand-authored. Detekt's default source-set discovery includes Kotlin under
    // src/main and src/test; we add the SQLDelight output dir to the exclusion
    // list via the task config below to avoid noise on every regenerated DAO.
}

tasks.withType<io.gitlab.arturbosch.detekt.Detekt>().configureEach {
    jvmTarget = "17"
    // Exclude SQLDelight-generated sources + build outputs from analysis.
    exclude("**/build/**", "**/generated/**", "**/sqldelight/**")
    reports {
        html.required.set(true)
        xml.required.set(true)
        sarif.required.set(false)
        md.required.set(false)
        txt.required.set(false)
    }
}
tasks.withType<io.gitlab.arturbosch.detekt.DetektCreateBaselineTask>().configureEach {
    jvmTarget = "17"
}

// Anonymous web-mode database. Schema files live under
// app/src/main/sqldelight/dev/lyo/hortay/data/web/db/*.sq; SQLDelight generates
// typed DAO sources at build time. Migrations sit alongside as `<n>.sqm`.
//
// Why a separate database (not bundled into TDLib's storage): TDLib persists its
// own MTProto state under `cache/td/` — opaque to us, owned by the daemon.
// Web-mode reads public preview HTML and has zero overlap with TDLib's data
// model. Sharing storage would also fight TDLib's vacuum/optimize cadence.
sqldelight {
    databases {
        create("WebDatabase") {
            packageName.set("dev.lyo.hortay.data.web.db")
            // Verify each migration round-trips schema → migration → schema. Catches
            // accidental column type changes that SQLite would silently accept.
            verifyMigrations.set(true)
            // Generate suspend functions on the queries that must run inside a
            // transaction — keeps callers from accidentally hopping threads
            // mid-write.
            generateAsync.set(false)
            // Persisted baseline schema snapshots (one .db file per version) live
            // under the source set so a diff in a PR shows the schema change next
            // to the migration that produced it. The `generateWebDatabaseSchema`
            // task writes the next snapshot; `verifyWebDatabaseMigration` replays
            // each .sqm against the previous snapshot and asserts the resulting
            // schema matches. Without this directory configured, the verify task
            // fails with "Verifying a migration requires a database file" and
            // the migration pipeline is plumbed but never actually exercised.
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
        }
        // Post-archive database. Stores snapshots of edited and deleted channel
        // posts so users can review changes. Schema files live under
        // app/src/main/sqldelight-archive/dev/lyo/hortay/data/archive/db/*.sq.
        // Kept separate from web.db — unrelated data model, different lifecycle
        // (archive is wiped on logout via AppGraph.runLogoutCleanup; web cache is
        // cleared on demand).
        //
        create("ArchiveDatabase") {
            packageName.set("dev.lyo.hortay.data.archive.db")
            // Dedicated source root keeps WebDatabase's generator from picking up
            // archive .sq files (SQLDelight 2.3 generates ALL .sq files in srcDirs
            // for every database that lists that root — there is no per-database
            // package filter). Schema files live at:
            //   src/main/sqldelight-archive/dev/lyo/hortay/data/archive/db/*.sq
            // The package subdirectory path is required by the SQLDelight generator.
            srcDirs.setFrom("src/main/sqldelight-archive")
            schemaOutputDirectory.set(file("src/main/sqldelight-archive/dev/lyo/hortay/data/archive/db/schemas"))
        }
    }
}

androidComponents {
    onVariants { variant ->
        val isBeta = variant.buildType == "beta"
        val isRelease = variant.buildType == "release"
        variant.outputs.forEach { output ->
            if (isBeta || isRelease) {
                // Per-commit versionCode for both signed channels:
                //   • Beta — keeps Android happy with in-place updates between
                //     consecutive testing builds (otherwise testers would need to
                //     uninstall to switch betas).
                //   • Release — sidesteps Play Console's "versionCode already in
                //     use" rejection. Each release commit produces a unique,
                //     monotonically-increasing code without manual bumps in
                //     defaultConfig. Trade-off: you must commit before
                //     `bundleRelease`. A no-op rebuild on the same SHA would
                //     otherwise produce a code Play already saw.
                // Beta and release live at separate package suffixes
                // (.beta vs no suffix), so they don't compete for the same
                // Play track even though they share the same number.
                output.versionCode.set(gitCommitCount)
            }
            if (isBeta) {
                val base = output.versionName.orNull ?: "0.0.0"
                output.versionName.set("$base-$gitShortSha")
            }
            val versionName = output.versionName.orNull ?: "unversioned"
            output.outputFileName.set("hortay-$versionName-${variant.name}.apk")
        }

        // Self-update: the beta always comes from GitHub (its rolling `beta` pre-release); a
        // release only when built for the `github` channel. Play and F-Droid builds update
        // through their store, a `source` build not at all — they get neither the manifest URL
        // nor REQUEST_INSTALL_PACKAGES (Play restricts that permission, F-Droid forbids
        // self-updating builds).
        // Debug only: -PhortayUpdateManifestUrl=http://… points the updater at a local manifest
        // (and -PhortayDebugVersionCode=N gives the build a code to update from/to), so the whole
        // flow can be exercised against `python3 -m http.server` + `adb reverse`.
        val debugManifestUrl = (project.findProperty("hortayUpdateManifestUrl") as? String)?.takeIf { it.isNotBlank() }
        val manifestUrl = when {
            isBeta -> "https://github.com/$updateRepo/releases/download/beta/update.json"
            isRelease && hortayDistribution == "github" ->
                "https://github.com/$updateRepo/releases/latest/download/update.json"
            variant.buildType == "debug" -> debugManifestUrl
            else -> null
        }
        if (variant.buildType == "debug") {
            (project.findProperty("hortayDebugVersionCode") as? String)?.toIntOrNull()?.let { code ->
                variant.outputs.forEach { it.versionCode.set(code) }
            }
        }
        if (manifestUrl != null) {
            variant.buildConfigFields?.put(
                "UPDATE_MANIFEST_URL",
                com.android.build.api.variant.BuildConfigField("String", "\"$manifestUrl\"", "self-update manifest"),
            )
            variant.sources.manifests.addStaticManifestFile("src/selfUpdate/AndroidManifest.xml")
        }
        if (isBeta) {
            variant.buildConfigFields?.put(
                "DISTRIBUTION",
                com.android.build.api.variant.BuildConfigField("String", "\"github\"", "beta is GitHub-only"),
            )
        }

        // User-facing "What's new": the fastlane changelog of this versionCode, one file per
        // store locale, copied into assets/whatsnew/. The same files feed F-Droid, Play release
        // notes and the update manifest (scripts/release/make-update-manifest.py). Beta and debug
        // builds sit between releases, so they show the draft for the next one.
        val whatsNew = tasks.register<WhatsNewAssetsTask>("generate${variant.name.replaceFirstChar { it.uppercase() }}WhatsNew") {
            // Set only when present: a release commit has moved every draft out, so
            // fastlane/changelog-next/ no longer exists, and Gradle rejects a missing
            // @InputDirectory even when it is @Optional.
            rootProject.layout.projectDirectory.dir("fastlane/metadata/android")
                .takeIf { it.asFile.isDirectory }?.let { metadataDir.set(it) }
            rootProject.layout.projectDirectory.dir("fastlane/changelog-next")
                .takeIf { it.asFile.isDirectory }?.let { draftDir.set(it) }
            versionCode.set(if (isBeta || isRelease) gitCommitCount else 0)
            preferDraft.set(!isRelease)
        }
        variant.sources.assets?.addGeneratedSourceDirectory(whatsNew, WhatsNewAssetsTask::outputDir)
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.work.runtime)
    // Home-screen widget (ui/widget): unread count + newest headlines, pushed by the app.
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.splashscreen)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.androidx.graphics.shapes)

    // androidx.navigation3 — back-stack-as-state navigation + NavDisplay. Shared-element /
    // container-transform comes from compose-animation (BOM-managed). lifecycle-viewmodel-navigation3
    // gives each entry its own ViewModelStore.
    implementation(libs.androidx.navigation3.runtime)
    implementation(libs.androidx.navigation3.ui)
    implementation(libs.androidx.lifecycle.viewmodel.navigation3)

    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.leakcanary.android)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    implementation(libs.coil.compose)
    implementation(libs.haze)
    implementation(libs.haze.blur)
    implementation(libs.coil.network.okhttp)
    implementation(libs.coil.gif)
    implementation(libs.coil.video)

    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.common)
    // URL media (guest-mode WebM / video) streams through the shared web OkHttp client so it
    // honours the user's proxy — DefaultHttpDataSource (HttpURLConnection) would bypass it.
    implementation(libs.media3.datasource.okhttp)
    // Background playback of the inline audio session: lock-screen / notification controls
    // and headset buttons through a mediaPlayback foreground service (ui/media/PlaybackService).
    implementation(libs.media3.session)

    implementation(libs.kotlinx.collections.immutable)

    implementation(libs.lottie.compose)

    // LaTeX math renderer for rich-message inline / block math (RichInline.Math /
    // RichBlock.Math). Pure-Java jLaTeXMath port drawing to android.graphics.Canvas —
    // no WebView / JS, fully offline. See the version-catalog comment for the license
    // (GPL-2.0-or-later + Classpath Exception → GPL-3.0-compatible) and the ~2.1 MB
    // size trade-off. The greek font artifact adds \alpha..\omega glyph coverage.
    implementation(libs.jlatexmath)
    implementation(libs.jlatexmath.font.greek)

    // Anonymous web-mode pipeline: HTTP fetch + HTML parse for t.me/s/<channel>.
    // OkHttp is already pulled transitively by coil-network-okhttp, but we declare
    // it explicitly so the web client doesn't depend on Coil's internal version
    // pinning. Jsoup parses Telegram's public channel preview pages — the only
    // way to read public channels without an authenticated TDLib session.
    implementation(libs.okhttp)
    implementation(libs.jsoup)

    // Custom Tabs for external links in the Safety section (child safety + privacy
    // policy). Uses the system browser in a modal overlay, stays within the app
    // visually without forking into a separate WebView activity.
    implementation(libs.androidx.browser)

    // Post-archive feature: text-diff computation for edit-history snapshots, and
    // protobuf serialisation for compact on-disk post snapshots.
    implementation(libs.java.diff.utils)
    implementation(libs.kotlinx.serialization.protobuf)

    // SQLDelight: typed DAO + Flow integration for the web.db database. Android
    // driver is the runtime; coroutines-extensions adds the asFlow() bridge so a
    // SELECT returns a Flow that re-emits whenever any of its source tables change
    // (queries are reference-counted internally, so observers cost nothing while
    // unsubscribed). All web.db columns are raw INTEGER/TEXT — no Kotlin-typed
    // mappings — so the primitive-adapters artifact would only add dead classes.
    implementation(libs.sqldelight.android.driver)
    implementation(libs.sqldelight.coroutines.extensions)

    implementation(project(":libtdlib"))
    implementation(project(":libwebm"))
    implementation(project(":libembed"))
    implementation(project(":libasr"))

    // Runtime installer for the AOT baseline profile bundled by AGP's
    // baselineProfile {} block above. Without it, the profile sits in the APK but
    // is never applied to ART's compilation database.
    implementation(libs.androidx.profileinstaller)
    "baselineProfile"(project(":baselineprofile"))

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.kotlinx.coroutines.test)
    // SQLite driver for JVM unit tests (archive DB schema + migration tests — Task 8).
    testImplementation(libs.sqldelight.sqlite.driver)

    // Compose-specific detekt rules (nlopez/compose-rules). Loaded into detekt's
    // own classpath only — never reaches the APK.
    detektPlugins(libs.detekt.rules.compose)
}

tasks.withType<Test>().configureEach {
    useJUnitPlatform()
}

/**
 * Copies `fastlane/metadata/android/<locale>/changelogs/<N>.txt` into `whatsnew/<locale>.txt`
 * and writes `whatsnew/version.txt` with N. N is this [versionCode] when a changelog for it
 * exists; otherwise a [preferDraft] build (beta, debug) takes `fastlane/changelog-next/` and a
 * release takes the newest changelog below its code. Nothing found: an empty dir, and the app
 * simply has no "What's new" to show.
 */
abstract class WhatsNewAssetsTask : DefaultTask() {
    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val metadataDir: DirectoryProperty

    @get:InputDirectory
    @get:Optional
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val draftDir: DirectoryProperty

    @get:Input
    abstract val versionCode: Property<Int>

    @get:Input
    abstract val preferDraft: Property<Boolean>

    @get:OutputDirectory
    abstract val outputDir: DirectoryProperty

    @TaskAction
    fun copy() {
        val out = outputDir.get().asFile.resolve("whatsnew")
        out.deleteRecursively()
        out.mkdirs()
        val code = versionCode.get()
        val released: Map<String, List<Pair<Int, java.io.File>>> =
            metadataDir.orNull?.asFile?.listFiles().orEmpty().filter { it.isDirectory }.associate { locale ->
                locale.name to locale.resolve("changelogs").listFiles().orEmpty()
                    .mapNotNull { f -> f.nameWithoutExtension.toIntOrNull()?.let { it to f } }
            }
        val drafts = draftDir.orNull?.asFile?.listFiles().orEmpty().filter { it.extension == "txt" }
        val exact = code > 0 && released.values.any { list -> list.any { it.first == code } }
        when {
            exact -> released.forEach { (locale, files) ->
                files.firstOrNull { it.first == code }?.second?.copyTo(out.resolve("$locale.txt"), overwrite = true)
            }
            preferDraft.get() && drafts.isNotEmpty() -> drafts.forEach { it.copyTo(out.resolve(it.name), overwrite = true) }
            else -> {
                val newest = released.values.flatten().map { it.first }.filter { it <= code }.maxOrNull() ?: return
                released.forEach { (locale, files) ->
                    files.firstOrNull { it.first == newest }?.second?.copyTo(out.resolve("$locale.txt"), overwrite = true)
                }
                out.resolve("version.txt").writeText(newest.toString())
                return
            }
        }
        out.resolve("version.txt").writeText(code.toString())
    }
}
