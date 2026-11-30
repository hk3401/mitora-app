plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "kr.co.hkai.mitora"
    compileSdk = 34
    defaultConfig {
        applicationId = "kr.co.hkai.mitora"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "1.4.0"
    }
    // 같은 키로 서명해야 새 버전을 지우지 않고 덮어 설치할 수 있습니다.
    // (Play 스토어 배포 시에는 별도 보관하는 정식 키로 바꾸세요)
    signingConfigs {
        create("mitora") {
            storeFile = file("mitora-app.keystore")
            storePassword = "mitora-app-2026"
            keyAlias = "mitora"
            keyPassword = "mitora-app-2026"
        }
    }
    buildTypes {
        getByName("debug") { signingConfig = signingConfigs.getByName("mitora") }
        getByName("release") {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("mitora")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.gms:play-services-code-scanner:16.1.0")
}
