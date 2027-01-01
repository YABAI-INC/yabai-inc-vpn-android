plugins {
    alias(libs.plugins.android)
    alias(libs.plugins.compose)
}

android {
    namespace = "com.yabaiinc.vpn"
    compileSdk { version = release(37) { minorApiLevel = 1 } }
    buildToolsVersion = "37.0.0"
    defaultConfig {
        applicationId = "com.yabaiinc.vpn"
        minSdk = 26
        targetSdk = 36
        versionCode = 10
        versionName = "0.4.5"
    }
    // The key for releases never belongs into the repository. Without one, the result can be tried
    // out, but not published.
    val keys = System.getenv("RELEASE_KEYSTORE")
    if (keys != null) signingConfigs.create("release") {
        storeFile = file(keys)
        storePassword = System.getenv("RELEASE_PASSWORD")
        keyAlias = System.getenv("RELEASE_ALIAS")
        keyPassword = System.getenv("RELEASE_PASSWORD")
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            signingConfig = signingConfigs.getByName(if (keys != null) "release" else "debug")
        }
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    // A list of our libraries that only Google can read.
    dependenciesInfo { includeInApk = false; includeInBundle = false }
    packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1,*.version}" }
}

kotlin { jvmToolchain(21) }

dependencies {
    implementation(project(":core"))
    implementation(libs.coroutines.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.material3)
    implementation(libs.activity.compose)
    testImplementation(libs.junit)
    testImplementation(libs.serialization)
}

// The tests read these themselves.
tasks.withType<Test>().configureEach { inputs.files(fileTree("src/main"), fileTree("../core/src/main")) }
