plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}
android {
    namespace = "com.samueldedios.dashboardontv"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.samueldedios.dashboardontv"
        minSdk = 23
        targetSdk = 35
        versionCode = 6
        versionName = "0.6"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.java-websocket:Java-WebSocket:1.6.0")
    implementation("io.nayuki:qrcodegen:1.8.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
