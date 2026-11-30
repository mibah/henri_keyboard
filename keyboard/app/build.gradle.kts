plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "de.henri.keyboard"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.henri.keyboard"
        minSdk = 21
        targetSdk = 35
        versionCode = 8
        versionName = "0.6"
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
    testImplementation("junit:junit:4.13.2") // nur für die Tests am Rechner, nicht Teil der App
}
