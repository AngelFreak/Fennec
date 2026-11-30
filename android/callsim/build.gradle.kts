// A stand-in for Signal or WhatsApp in a call, for testing call recording on a
// real phone without a SIM card or accounts (callsim/README.md). Never shipped.
plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.fennec.callsim"
    compileSdk = libs.versions.compileSdk.get().toInt()
    defaultConfig {
        applicationId = "io.github.fennec.callsim"
        minSdk = libs.versions.minSdk.get().toInt()
        targetSdk = libs.versions.targetSdk.get().toInt()
        versionCode = 1
        versionName = "1"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
