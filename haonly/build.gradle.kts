import org.gradle.api.tasks.Sync
plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val sharedSources=layout.buildDirectory.dir("generated/sharedHa")
val copySharedHa=tasks.register<Sync>("copySharedHa"){
    from(rootProject.file("app/src/main/java/local/y700/sensevoice")){
        include("HaNameCatalog.kt","HaIntent.kt","HaTransport.kt","NameMatcher.kt","AreaControl.kt","VoiceRetry.kt","AuthVault.kt")
        into("local/y700/sensevoice")
    }
    into(sharedSources)
}
android {
    namespace="local.y700.sensevoice"
    compileSdk=35
    defaultConfig { applicationId="local.y700.havoice"; minSdk=26; targetSdk=34; versionCode=4; versionName="1.0.3" }
    sourceSets.getByName("main").java.srcDir(sharedSources)
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17; targetCompatibility=JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget="17" }
}
tasks.named("preBuild").configure{ dependsOn(copySharedHa) }
dependencies { implementation("com.squareup.okhttp3:okhttp:4.12.0"); testImplementation("junit:junit:4.13.2") }
