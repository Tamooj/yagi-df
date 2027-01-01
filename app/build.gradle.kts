plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "io.github.tamooj.yagidf"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.tamooj.yagidf"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "0.0.1-sensorcheck"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_21
        targetCompatibility = JavaVersion.VERSION_21
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.usb.serial)      // tinySA over USB (CDC serial)
    // Development telemetry to the desktop (see devlog/README.md). To be restricted to debug builds later.
    implementation(project(":devlog"))
}
