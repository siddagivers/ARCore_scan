plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "io.arcorescan"
    compileSdk = 35
    defaultConfig {
        applicationId = "io.arcorescan"
        minSdk = 26
        targetSdk = 35
        versionCode = 5
        versionName = "0.1.4"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.ar:core:1.57.0")
    implementation("androidx.core:core:1.13.1")
    testImplementation("junit:junit:4.13.2")
}
