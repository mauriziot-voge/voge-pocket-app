// Voge Pocket as a library: its own screens (assets/www) and the Java code behind them.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "it.vogepocket.app"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }
    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    lint {
        abortOnError = false
    }
}
