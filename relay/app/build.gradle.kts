plugins { id("com.android.application") }

android {
    namespace = "com.yarrd.relay"
    compileSdk = 34
    defaultConfig {
        applicationId = "com.yarrd.relay"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildTypes { release { isMinifyEnabled = false } }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
