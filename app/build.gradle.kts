plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.hiep.trustmarkwm"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.hiep.trustmarkwm"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Chữ ký cố định: mọi bản build (debug/release, máy nào, CI nào) đều ký bằng cùng 1 key
    // => cài đè lên nhau được, không phải gỡ app. Có thể ghi đè bằng biến môi trường (GitHub Secrets).
    signingConfigs {
        create("fixed") {
            storeFile = file(System.getenv("KEYSTORE_FILE") ?: "keystore/trustmarkwm.p12")
            storeType = "pkcs12"
            storePassword = System.getenv("KEYSTORE_PASSWORD") ?: "KzaaGHvg7lSh1kBMXib4YAlL"
            keyAlias = System.getenv("KEY_ALIAS") ?: "trustmarkwm"
            keyPassword = System.getenv("KEY_PASSWORD") ?: "KzaaGHvg7lSh1kBMXib4YAlL"
        }
    }
    buildTypes {
        debug { signingConfig = signingConfigs.getByName("fixed") }
        release {
            signingConfig = signingConfigs.getByName("fixed")
            isMinifyEnabled = false
        }
    }
    lint { checkReleaseBuilds = false; abortOnError = false }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.microsoft.onnxruntime:onnxruntime-android:1.23.2")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.core:core-ktx:1.15.0")
    testImplementation("junit:junit:4.13.2")
}
