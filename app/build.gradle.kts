plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "vn.tdh.quet3d"
    compileSdk = 34

    defaultConfig {
        applicationId = "vn.tdh.quet3d"
        minSdk = 29
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        ndk { abiFilters += listOf("arm64-v8a") }
    }

    signingConfigs {
        create("rel") {
            storeFile = file("../quet3d.jks")
            storePassword = "quet3d123"
            keyAlias = "quet3d"
            keyPassword = "quet3d123"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("rel")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    testOptions { unitTests.isReturnDefaultValues = true }
}

dependencies {
    implementation("com.google.ar:core:1.44.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}
