plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

fun cfg(name: String): String =
    System.getenv(name) ?: (project.findProperty(name) as String?) ?: ""

android {
    namespace = "com.mn3m.phonelink"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mn3m.phonelink"
        minSdk = 26
        targetSdk = 34
        versionCode = (System.getenv("PL_VERSION_CODE") ?: "1").toInt()
        versionName = "1.0." + (System.getenv("PL_VERSION_CODE") ?: "1")
        // Settings come from the build environment, never from the repository.
        buildConfigField("String", "API_BASE", "\"${cfg("PL_API_BASE")}\"")
        buildConfigField("String", "SIGN_KEY", "\"${cfg("PL_SIGN_KEY")}\"")
        buildConfigField("String", "FB_API_KEY", "\"${cfg("PL_FB_API_KEY")}\"")
        buildConfigField("String", "FB_APP_ID", "\"${cfg("PL_FB_APP_ID")}\"")
        buildConfigField("String", "FB_PROJECT_ID", "\"${cfg("PL_FB_PROJECT_ID")}\"")
        buildConfigField("String", "FB_SENDER_ID", "\"${cfg("PL_FB_SENDER_ID")}\"")
    }

    val ksPath = System.getenv("PL_KEYSTORE")
    if (ksPath != null) {
        signingConfigs {
            create("release") {
                storeFile = file(ksPath)
                storePassword = System.getenv("PL_KS_PASS")
                keyAlias = "phonelink"
                keyPassword = System.getenv("PL_KS_PASS")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            if (ksPath != null) signingConfig = signingConfigs.getByName("release")
        }
    }
    buildFeatures { buildConfig = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.google.firebase:firebase-messaging:24.0.1")
}
