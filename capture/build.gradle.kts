plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "local.y700.capture"
    compileSdk = 35
    defaultConfig {
        applicationId = "local.y700.capture"
        minSdk = 30
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
