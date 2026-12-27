plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "dev.zanderp.opencfmoto"

    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    // Slim is the default ship shape: one ABI + R8. Opt out with -PslimApk=false (fat debug/CI).
    // -Pabi=armeabi-v7a ships the 32-bit ARM APK for phones whose Android is still 32-bit.
    val slimApk = (project.findProperty("slimApk") as String?)?.equals("false", ignoreCase = true) != true
    val abiFilter = (project.findProperty("abi") as String?)?.trim().orEmpty()

    // One app, two shapes. Test (default): own id, so it lives next to the official app and updates the old
    // TFT test app. -Pofficial=true: the official id, so it updates Voge Pocket 3.x and keeps the riders' data.
    val official = (project.findProperty("official") as String?)?.equals("true", ignoreCase = true) == true

    defaultConfig {
        applicationId = if (official) "it.vogepocket.app" else "it.vogepocket.tft"
        manifestPlaceholders["appLabel"] = if (official) "Plancia" else "Plancia Prova"
        manifestPlaceholders["appIcon"] = if (official) "@mipmap/ic_launcher" else "@mipmap/ic_prova"
        manifestPlaceholders["appIconRound"] = if (official) "@mipmap/ic_launcher_round" else "@mipmap/ic_prova_round"
        minSdk = 29
        targetSdk = 36
        versionCode = 25
        versionName = if (official) "4.0" else "4.0 prova 12"

        // Default OpenRouteService key used when the rider hasn't entered their own. Supply it via
        // `-PorsApiKey=...`, an `orsApiKey` in gradle.properties, or the ORS_API_KEY env var so the
        // key isn't hardcoded in source. Empty → routing falls back to the OSRM demo, then beeline.
        val orsDefaultKey = (project.findProperty("orsApiKey") as String?)
            ?: System.getenv("ORS_API_KEY")
            ?: ""
        buildConfigField("String", "ORS_API_KEY", "\"$orsDefaultKey\"")

        // Anonymous telemetry Worker base URL (no trailing slash). Empty disables uploads.
        // RideScreen AA builds get it from the TELEMETRY_URL repo variable (our own Worker in
        // telemetry/, see .github/workflows/telemetry.yml); local builds send nothing unless
        // -PtelemetryUrl=https://….workers.dev or the TELEMETRY_URL env var is given.
        val telemetryUrl = (project.findProperty("telemetryUrl") as String?)
            ?: System.getenv("TELEMETRY_URL")
            ?: ""
        buildConfigField("String", "TELEMETRY_URL", "\"$telemetryUrl\"")

        val sourceUrl = (project.findProperty("sourceUrl") as String?)?.trim().orEmpty()
        buildConfigField("String", "SOURCE_URL", "\"$sourceUrl\"")

        // Short git hash for Share Logs triage (configuration-cache safe).
        val gitHash = providers.exec {
            commandLine("git", "rev-parse", "--short", "HEAD")
            workingDir(rootProject.projectDir)
            isIgnoreExitValue = true
        }.standardOutput.asText.map { text ->
            val t = text.trim()
            if (t.matches(Regex("[0-9a-f]{4,40}"))) t else "unknown"
        }.orElse("unknown")
        // Tag of the pre-release this build is published as ("" for other builds), set by CI (-PbuildTag).
        val buildTag = ((project.findProperty("buildTag") as String?) ?: "").filter { it.isLetterOrDigit() || it in "._-" }
        buildConfigField("String", "BUILD_TAG", "\"$buildTag\"")
        buildConfigField("String", "GIT_HASH", "\"${gitHash.get()}\"")
        // Test-only: -PsimIp=<PC ip> bakes the dash/DVR simulators into a build (release included,
        // where run-as can't set them). Empty in every real build, so the simulator stays off.
        val simIp = (project.findProperty("simIp") as String?)?.trim().orEmpty()
        buildConfigField("String", "SIM_IP", "\"$simIp\"")
        manifestPlaceholders["netConfig"] = if (simIp.isEmpty()) "@xml/network_security_config" else "@xml/network_security_config_sim"
        if (simIp.isNotEmpty()) sourceSets.getByName("main").res.srcDir("src/sim/res")

    }

    // One flavour ("github", the name the source folders keep). No self-update and no donations here.
    flavorDimensions += "store"
    productFlavors {
        create("github") {
            dimension = "store"
            isDefault = true
            buildConfigField("String", "STORE", "\"github\"")
            buildConfigField("boolean", "SELF_UPDATE", "false")
            buildConfigField("boolean", "EXTERNAL_DONATIONS", "false")
            if (slimApk || abiFilter.isNotEmpty()) {
                ndk { abiFilters += listOf(abiFilter.ifEmpty { "arm64-v8a" }) }
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = slimApk
            isShrinkResources = slimApk
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = null   // signed outside GitHub: the key never leaves its owner
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }

    buildFeatures {
        buildConfig = true
    }

    // Wireless Android Auto needs the packaged aa_privkey (same as prior releases).
    lint {
        disable += "PackagedPrivateKey"
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation(project(":pocket"))
    implementation(libs.androidx.activity.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.androidx.constraintlayout)
    implementation(libs.androidx.core.ktx)
    implementation(libs.material)
    implementation(libs.mlkit.barcodescanner)
    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)
    implementation(libs.jmdns)
    implementation(libs.protobuf.java)
    implementation(libs.conscrypt.android)
    implementation(libs.media3.transformer)
    implementation(libs.media3.effect)
    implementation(libs.media3.common)
    // Compile-time OkHttp for MapLibre cellular pin (MapLibre brings it as runtime only).
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
