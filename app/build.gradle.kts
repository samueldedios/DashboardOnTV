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
        // Al publicar, GitHub Actions pasa el número: 0.7.103 o 0.7.103-dev. Siempre crece, en las dos ramas.
        val number = providers.gradleProperty("numero").orNull
        versionCode = number?.toInt() ?: 7
        versionName = "0.7" + (number?.let { ".$it" } ?: "") + providers.gradleProperty("sufijo").getOrElse("")
        buildConfigField("String", "RELEASES", "\"${providers.gradleProperty("publicaciones")
            .getOrElse("https://api.github.com/repos/samueldedios/DashboardOnTV/releases")}\"")
    }
    buildFeatures.buildConfig = true
    // La versión release sale sin firmar: la firma GitHub Actions, fuera de Gradle.
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions.unitTests.isIncludeAndroidResources = true
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("org.java-websocket:Java-WebSocket:1.6.0")
    // Reproduce el video de las cámaras (RTSP).
    implementation("androidx.media3:media3-exoplayer:1.6.1")
    implementation("androidx.media3:media3-exoplayer-rtsp:1.6.1")
    implementation("io.nayuki:qrcodegen:1.8.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
