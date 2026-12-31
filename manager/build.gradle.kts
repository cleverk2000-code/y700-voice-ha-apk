plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "local.y700.manager"
    compileSdk = 35
    defaultConfig {
        applicationId = "local.y700.manager"
        minSdk = 28
        targetSdk = 35
        versionCode = 2
        versionName = "1.0.1"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("androidx.core:core:1.13.1")
}
