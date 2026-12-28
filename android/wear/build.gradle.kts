plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.github.shekohex.whisperpp.wear"
    compileSdk = 37

    defaultConfig {
        // Stejné id i podpis jako appka v telefonu: jen tak jí hodinky smějí poslat zprávu.
        applicationId = "com.github.shekohex.whisperpp"
        minSdk = 33
        targetSdk = 36
        versionCode = (project.findProperty("versionCode")?.toString()?.toInt()) ?: 1
        versionName = (project.findProperty("versionName")?.toString()) ?: "dev"
    }

    signingConfigs {
        create("release") {
            storeFile = file(project.findProperty("signingStoreFile") ?: "../app/release.jks")
            storePassword = project.findProperty("signingStorePassword") as String?
            keyAlias = project.findProperty("signingKeyAlias") as String?
            keyPassword = project.findProperty("signingKeyPassword") as String?
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        buildConfig = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    // Schválně nic dalšího: čím menší appka, tím dřív po stisku nahrává.
    implementation(libs.play.services.wearable)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.okhttp.mockwebserver)
}
