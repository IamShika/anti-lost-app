plugins {
    id("com.android.application")
}

android {
    namespace = "app.antilost"
    compileSdk = 36

    defaultConfig {
        applicationId = "app.antilost"
        minSdk = 28 // Android 9
        targetSdk = 36
        // Each cloud build gets a higher number, so a new APK installs over the old one.
        versionCode = System.getenv("GITHUB_RUN_NUMBER")?.toInt() ?: 1
        versionName = "0.0.${versionCode}"
    }

    signingConfigs {
        create("release") {
            // The key comes from GitHub Secrets; the same key every build, so updates install.
            storeFile = file(System.getenv("KEYSTORE_PATH") ?: "release.jks")
            storePassword = System.getenv("KEYSTORE_PASSWORD")?.trim()
            keyAlias = "antilost"
            keyPassword = System.getenv("KEYSTORE_PASSWORD")?.trim()
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(platform("com.google.firebase:firebase-bom:35.2.0"))
    implementation("com.google.firebase:firebase-auth")
    implementation("com.google.firebase:firebase-firestore")
}
