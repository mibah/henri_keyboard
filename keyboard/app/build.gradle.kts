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
        versionCode = 9
        versionName = "0.7"
    }

    // NUR AUF DEM TESTBRANCH, vor dem Merge entfernen (zusammen mit src/debug):
    // Die Test-APK ist eine eigene App und lässt das installierte Henri unberührt.
    buildTypes {
        getByName("debug") {
            applicationIdSuffix = ".test"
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
    testImplementation("junit:junit:4.13.2") // nur für die Tests am Rechner, nicht Teil der App
}
