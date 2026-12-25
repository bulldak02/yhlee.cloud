plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "cloud.yhlee.ledger"
    compileSdk = 34

    defaultConfig {
        applicationId = "cloud.yhlee.ledger"
        minSdk = 26
        targetSdk = 34
        versionCode = 37
        versionName = "2.1.23"
    }

    signingConfigs {
        create("release") {
            val secretFile = rootProject.file(".keystore_pass")
            val pass = System.getenv("KEYSTORE_PASS")?.trim()?.takeIf { it.isNotEmpty() }
                ?: secretFile.takeIf { it.exists() }?.readText()?.trim()?.takeIf { it.isNotEmpty() }
                ?: error("KEYSTORE_PASS 환경변수 또는 .keystore_pass 파일이 필요합니다.")
            storeFile = rootProject.file("release.keystore")
            storePassword = pass
            keyAlias = "ledger"
            keyPassword = pass
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.security:security-crypto:1.1.0-alpha06")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
}
